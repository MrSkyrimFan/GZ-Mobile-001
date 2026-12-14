package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.DeflaterOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPsdPixelMaskTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val artboard = ProPixelSize(32, 32)
    private val planeSize = ProPixelSize(16, 16)

    @Test
    fun externalRawAndPackBitsKeepSeparateStraightChannelsAndRejectUnknownMaskSemantics() {
        for (packed in listOf(false, true)) {
            val bytes = external(packedMask = packed, flags = if (packed) 2 else 0)
            val project = ProPsdCodec.read(ByteArrayInputStream(bytes))
            val layer = project.layers.single()
            val mask = requireNotNull(layer.userMask)
            assertEquals(planeSize, mask.plane.size)
            assertEquals(255, mask.plane.outside)
            assertEquals(!packed, mask.enabled)
            assertEquals(8, layer.x)
            assertEquals(8, layer.y)
            assertArrayEquals(expectedMask(), mask.plane.copySamples())
            assertEquals(0, layer.pixels.copyPlane(-1)?.first()?.toInt())
            assertEquals(7, layer.pixels.copyPlane(0)?.first()?.toInt())
            assertEquals(11, layer.pixels.copyPlane(1)?.first()?.toInt())
            assertEquals(13, layer.pixels.copyPlane(2)?.first()?.toInt())
            val emitted = ByteArrayOutputStream().also { ProPsdCodec.write(project, it) }.toByteArray()
            val reread = ProPsdCodec.read(ByteArrayInputStream(emitted))
            assertEquals(project.layers, reread.layers)
            assertEquals(project.composite, reread.composite)
        }
        for (outside in listOf(0, 255)) {
            val partial = ProPsdCodec.read(ByteArrayInputStream(externalSubrectangle(outside = outside)))
            val layer = partial.layers.single()
            val mask = requireNotNull(layer.userMask)
            assertEquals(planeSize, mask.plane.size)
            assertEquals(outside, mask.plane.outside)
            assertArrayEquals(expectedExpandedMask(outside), mask.plane.copySamples())
            assertTrue(partial.notes.any { it.layerId == layer.id && it.detail.contains("full layer bounds") })
            val exported = ByteArrayOutputStream().also { ProPsdCodec.write(partial, it) }.toByteArray()
            val raw = AndroidProPsdGroupFixture.rawLayerHeaders(exported, includeRasterSamples = true).single()
            assertEquals(listOf(8, 8, 24, 24, outside, 0), raw.maskHeader)
            assertEquals(expectedExpandedMask(outside).map { it.toInt() and 255 }, raw.maskSamples)
        }
        for (unsupported in listOf(external(flags = 1), external(flags = 4), external(flags = 16),
            external(maskLeft = 9), external(maskTop = 9), external(maskChannel = -3), external(extraMaskBytes = 16),
            externalSubrectangle(flags = 1), externalSubrectangle(outside = 128))) {
            assertThrows(ProPsdRejected::class.java) { ProPsdCodec.read(ByteArrayInputStream(unsupported)) }
        }
    }

    @Test
    fun normalPsdPickerKeepsMaskEditableAndSeparateFromProtectedSourceThroughPngAndNamedReopen() {
        val inputBytes = externalSubrectangle(flags = 2)
        val originalPsd = ProPsdCodec.read(ByteArrayInputStream(inputBytes))
        val owned = mutableListOf<Uri>()
        val named = "PSD mask " + System.nanoTime().toString().takeLast(8)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        var nativeFolder: String? = null
        var composed = false
        try {
            val source = download("source.psd", ProPsdCodec.MIME, inputBytes).also(owned::add)
            val output = download("out.png", "image/png", byteArrayOf(11, 23, 37)).also(owned::add)
            val layered = download("out.psd", ProPsdCodec.MIME, byteArrayOf(11, 23, 41)).also(owned::add)
            val picker = FixturePicker(source, output, psdDestination = layered)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            option("Import PSD…")
            waitText("PSD import details")
            waitText("The separate PSD pixel mask remains editable", substring = true)
            waitText("The pixel mask uses full layer bounds in native work and PSD export.", substring = true)
            tapText("Done")
            val imported = rule.runOnIdle { live.value }
            val layer = imported.layers.single()
            val uri = Uri.parse(layer.uri)
            assertTrue(ProOraSourceStore.requireSource(context, uri))
            nativeFolder = uri.pathSegments[1]
            val initialMask = checkNotNull(layer.paintedMask)
            val plane = checkNotNull(initialMask.importedPixelMask)
            assertFalse(initialMask.enabled)
            assertEquals(layer.layerId, initialMask.layerId)
            assertEquals(layer.nativePlacementId, initialMask.placementId)
            assertArrayEquals(expectedExpandedMask(), plane.copySamples())
            val frozen = read(uri)
            assertEquals(initialMask.source.sha256, NativeWorkFiles.digest(frozen))
            val rawLayer = ProPsdPng.decode(ProOraPngCodec.inspect(frozen, checkActive = {}), checkActive = {})
            assertEquals(originalPsd.layers.single().pixels, rawLayer)
            assertEquals(192, alpha(imported, 16, 16))
            assertEquals(192, alpha(imported, 9, 16))
            val oldHistory = rule.runOnIdle { session.value.history.undo.size }

            rule.openProTool("Mask")
            waitText("Imported PSD pixel mask")
            tapTag("pro-mask-toggle")
            rule.waitUntil(15_000) { live.value.layers.single().paintedMask?.enabled == true }
            val enabled = rule.runOnIdle { live.value }
            assertEquals(initialMask.copy(enabled = true), enabled.layers.single().paintedMask)
            assertEquals(96, alpha(enabled, 16, 16))
            assertEquals(0, alpha(enabled, 9, 16))
            assertEquals(192, alpha(enabled, 21, 16))
            assertEquals(192, alpha(enabled, 9, 9))
            assertEquals(0, alpha(enabled, 9, 10))
            assertEquals(0, alpha(enabled, 9, 21))
            assertEquals(192, alpha(enabled, 9, 22))

            tapTag("pro-mask-target-mask")
            tapTag("pro-mask-brush-mode-reveal")
            rule.onNodeWithTag("pro-mask-brush-radius").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
            rule.onNodeWithTag("pro-canvas").performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value.layers.single().paintedMask?.coverage?.strokes?.size == 1 }
            val edited = rule.runOnIdle {
                assertEquals(oldHistory + 2, session.value.history.undo.size)
                live.value
            }
            val updatedMask = checkNotNull(edited.layers.single().paintedMask)
            assertEquals(plane, updatedMask.importedPixelMask)
            assertEquals(initialMask.id, updatedMask.id)
            assertEquals(initialMask.source, updatedMask.source)
            assertEquals(192, alpha(edited, 16, 16))
            assertEquals(0, alpha(edited, 9, 16))

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 32 × 32.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val decoded = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try {
                assertEquals(192, Color.alpha(decoded.getPixel(16, 16)))
                assertEquals(0, Color.alpha(decoded.getPixel(9, 16)))
            } finally { decoded.recycle() }

            val wire = ProStore.encode(edited)
            assertEquals(32, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 31).toString()))
            val invalid = JSONObject(wire)
            invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
                .getJSONObject("importedPixelMask").put("outside", 128)
            assertNull(ProStore.decode(invalid.toString()))
            val resampled = edited.copy(layers = listOf(edited.layers.single().copy(scale = .6f)))
            val unsupported = assertThrows(ProPsdRejected::class.java) {
                ProPsdNativeBridge.prepareExport(context, resampled, "Pixel mask")
            }
            assertTrue(unsupported.message.orEmpty().contains("whole-pixel placement"))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == named }
            val written = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(edited, written.content.document)
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(named, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == written.project }
            assertEquals(192, alpha(live.value, 16, 16))
            option("Export PSD…")
            waitText("Export PSD")
            waitText("separate editable pixel mask", substring = true)
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val psd = read(layered)
            val header = AndroidProPsdGroupFixture.rawLayerHeaders(psd, includeRasterSamples = true).single()
            assertEquals(listOf(8, 8, 24, 24, 255, 0), header.maskHeader)
            assertEquals(258, header.maskChannelSize)
            val samples = requireNotNull(header.maskSamples)
            assertEquals(255, samples[1 * 16 + 1])
            assertEquals(0, samples[2 * 16 + 1])
            assertEquals(255, samples[8 * 16 + 8])
            assertEquals(0, samples[13 * 16 + 1])
            assertEquals(255, samples[14 * 16 + 1])
            assertEquals(192, Color.alpha(AndroidProPsdGroupFixture.rawCompositePixel(psd, 9, 9)))
            assertEquals(0, Color.alpha(AndroidProPsdGroupFixture.rawCompositePixel(psd, 9, 10)))
            assertEquals(192, Color.alpha(AndroidProPsdGroupFixture.rawCompositePixel(psd, 16, 16)))
            val reimported = ProPsdCodec.read(ByteArrayInputStream(psd)).layers.single()
            assertEquals(layer.layerId, reimported.nativeId)
            assertEquals(rawLayer, reimported.pixels)
            assertArrayEquals(frozen, read(uri))
            assertArrayEquals(inputBytes, read(source))
            assertEquals(1, picker.imports)
            assertEquals(1, picker.psdDestinations)
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, named)
            nativeFolder?.let(::removeOwnedFolder)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun actualZipPsdPickerKeepsEditableMaskAndRejectsTruncatedOriginalWithoutLosingNamedWork() {
        val fixture = external(layerCompression = 3, maskCompression = 2, mergedCompression = 3)
        val broken = fixture.copyOf(fixture.size - 1)
        val owned = mutableListOf<Uri>()
        val named = "ZIP mask " + System.nanoTime().toString().takeLast(8)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        var active = false
        var nativeFolder: String? = null
        try {
            val source = download("zip-mask.psd", ProPsdCodec.MIME, fixture).also(owned::add)
            val invalid = download("broken-zip-mask.psd", ProPsdCodec.MIME, broken).also(owned::add)
            val output = download("zip-mask.png", "image/png", byteArrayOf(13, 17, 19)).also(owned::add)
            val picker = FixturePicker(source, output)
            rule.setContent {
                if (mounted.value) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            active = true
            option("Import PSD…")
            waitText("PSD import details")
            waitText("The separate PSD pixel mask remains editable", substring = true)
            tapText("Done")
            val imported = rule.runOnIdle { live.value }
            val layer = imported.layers.single()
            val uri = Uri.parse(layer.uri)
            assertTrue(ProOraSourceStore.requireSource(context, uri))
            nativeFolder = uri.pathSegments[1]
            val protected = read(uri)
            val mask = requireNotNull(layer.paintedMask)
            assertTrue(mask.enabled)
            assertArrayEquals(expectedMask(), requireNotNull(mask.importedPixelMask).copySamples())
            assertEquals(NativeWorkFiles.digest(protected), mask.source.sha256)
            val samples = ProPsdPng.decode(ProOraPngCodec.inspect(protected, checkActive = {}), checkActive = {})
            assertEquals(0x00070b0d, packed(samples, 0, 0))
            assertEquals(0xc0d74710.toInt(), packed(samples, 0, 1))
            assertEquals(96, alpha(imported, 16, 16))
            assertEquals(0, alpha(imported, 9, 16))
            assertEquals(192, alpha(imported, 21, 16))

            rule.openProTool("Mask")
            waitText("Imported PSD pixel mask")
            tapTag("pro-mask-toggle")
            rule.waitUntil(15_000) { live.value.layers.single().paintedMask?.enabled == false }
            assertEquals(192, alpha(live.value, 16, 16))
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == imported }
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(imported, saved.content.document)
            val beforeRefusal = rule.runOnIdle {
                picker.psd = invalid
                session.value
            }
            option("Import PSD…")
            waitText("ZIP channel data is truncated. Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(imported, live.value)
                assertEquals(beforeRefusal.history, session.value.history)
                assertEquals(beforeRefusal.contentRevision, session.value.contentRevision)
                assertEquals(beforeRefusal.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeRefusal.saveTarget, session.value.saveTarget)
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 32 × 32.", substring = true)
            val png = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try {
                assertEquals(96, Color.alpha(png.getPixel(16, 16)))
                assertEquals(0, Color.alpha(png.getPixel(9, 16)))
                assertEquals(192, Color.alpha(png.getPixel(21, 16)))
            } finally { png.recycle() }
            assertEquals(2, picker.imports)
            assertArrayEquals(fixture, read(source))
            assertArrayEquals(broken, read(invalid))
            assertArrayEquals(protected, read(uri))
            assertEquals(saved, ProStore.loadNamed(context, named))
        } finally {
            if (active) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, named)
            nativeFolder?.let(::removeOwnedFolder)
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun outboundKeepsUnmaskedStraightPixelsAndEditableMaskWithVerifiedProviderRetry() {
        val external = external(packedMask = true)
        val original = ProPsdCodec.read(ByteArrayInputStream(external)).layers.single()
        val owned = mutableListOf<Uri>()
        val journal = PendingExportJournal(context.filesDir)
        val transfer = ProOraExportTransfer(context)
        val mounted = mutableStateOf(true)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true))
        var batch: ProOraSourceStore.Batch? = null
        var stage: ProOraExportStage? = null
        var pendingId: String? = null
        var composed = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val input = download("original.psd", ProPsdCodec.MIME, external).also(owned::add)
            val sentinel = byteArrayOf(19, 29, 39, 49)
            val output = download("masked-export.psd", ProPsdCodec.MIME, sentinel).also(owned::add)
            val importPlan = ProPsdNativeBridge.prepareImport(
                ProPsdCodec.read(ByteArrayInputStream(external)), "Source mask"
            )
            val staged = ProOraSourceStore(context).stage(importPlan.assets) {}
            batch = staged
            val imported = importPlan.materialize(context, staged.uris)
            val layer = imported.layers.single()
            val frame = Uri.parse(layer.uri)
            val originalColorBytes = read(frame)
            val painted = requireNotNull(layer.paintedMask)
            val reveal = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .25f, 255)
            val edit = layer.copy(opacity = 170f / 255f,
                paintedMask = painted.copy(coverage = ProMaskCoverage(listOf(reveal))))
            val edited = imported.copy(layers = listOf(edit))
            val layerId = requireNotNull(layer.layerId)

            val opaqueBackdrop = edited.copy(background = ProBackground.WHITE, layers = listOf(edit.copy(
                blend = ProBlend.MULTIPLY, paintedMask = edit.paintedMask?.copy(enabled = false))))
            val disabled = ProPsdNativeBridge.prepareExport(context, opaqueBackdrop, "Disabled pixel mask", layerId).document
            assertEquals(2, disabled.layers.size)
            assertEquals(Color.WHITE, packed(disabled.layers.first().pixels, 0, 0))
            val retained = disabled.layers.last()
            assertEquals(ProBlend.MULTIPLY, retained.blend)
            assertEquals(170, retained.opacity)
            assertEquals(original.pixels, retained.pixels)
            val disabledMask = requireNotNull(retained.userMask)
            assertFalse(disabledMask.enabled)
            assertEquals(255, disabledMask.plane.outside)
            assertEquals(255, disabledMask.plane.copySamples()[8 * 16 + 8].toInt() and 255)
            assertEquals(255, Color.alpha(packed(disabled.composite, 9, 16)))
            assertTrue(Color.red(packed(disabled.composite, 9, 16)) in 232..238)
            assertEquals(Color.WHITE, packed(disabled.composite, 0, 0))

            val child = ProLayerNode.Group("ea000000-0000-4000-8000-000000000001", "Pass-through",
                listOf(ProLayerNode.Layer(layerId)), compositing = ProGroupCompositing.PASS_THROUGH)
            val parent = ProLayerNode.Group("ea000000-0000-4000-8000-000000000002", "Partial group",
                listOf(child), opacity = .6f)
            val group = edited.withLayerTree(ProLayerTree(listOf(parent)))
            val supported = ProPsdNativeBridge.prepareExport(context, group, "Nested pass-through").document
            val groupBytes = ByteArrayOutputStream().also { ProPsdCodec.write(supported, it) }.toByteArray()
            val reopened = ProPsdCodec.read(ByteArrayInputStream(groupBytes))
            val isolated = reopened.roots.filterIsInstance<ProPsdFolder>().single()
            val passThrough = isolated.children.single() as ProPsdFolder
            val nestedLayer = passThrough.children.single() as ProPsdLayer
            assertEquals(parent.id, isolated.nativeId)
            assertEquals(ProGroupCompositing.ISOLATED, isolated.compositing)
            assertEquals(153, isolated.opacity)
            assertEquals(child.id, passThrough.nativeId)
            assertEquals(ProGroupCompositing.PASS_THROUGH, passThrough.compositing)
            assertEquals(255, passThrough.opacity)
            assertEquals(layerId, nestedLayer.nativeId)
            assertEquals(170, nestedLayer.opacity)
            assertEquals(original.pixels, nestedLayer.pixels)
            val nestedMask = requireNotNull(nestedLayer.userMask)
            assertTrue(nestedMask.enabled)
            assertEquals(disabledMask.plane, nestedMask.plane)

            val partialChild = child.copy(opacity = .6f)
            val partialGroup = edited.withLayerTree(ProLayerTree(listOf(parent.copy(
                children = listOf(partialChild)
            ))))
            val partialExport = ProPsdNativeBridge.prepareExport(context, partialGroup, "Partial pass-through").document
            val partialBytes = ByteArrayOutputStream().also { ProPsdCodec.write(partialExport, it) }.toByteArray()
            val partialReopened = ProPsdCodec.read(ByteArrayInputStream(partialBytes))
            val partialIsolated = partialReopened.roots.filterIsInstance<ProPsdFolder>().single()
            val partialPass = partialIsolated.children.single() as ProPsdFolder
            val partialLayer = partialPass.children.single() as ProPsdLayer
            assertEquals(parent.id, partialIsolated.nativeId)
            assertEquals(ProGroupCompositing.ISOLATED, partialIsolated.compositing)
            assertEquals(153, partialIsolated.opacity)
            assertEquals(child.id, partialPass.nativeId)
            assertEquals(ProGroupCompositing.PASS_THROUGH, partialPass.compositing)
            assertEquals(153, partialPass.opacity)
            assertEquals(layerId, partialLayer.nativeId)
            assertEquals(170, partialLayer.opacity)
            assertEquals(original.pixels, partialLayer.pixels)
            assertEquals(nestedMask, partialLayer.userMask)

            val lockedGroup = edited.withLayerTree(ProLayerTree(listOf(parent.copy(
                children = listOf(partialChild.copy(locked = true))
            ))))
            val rejectedGroup = assertThrows(ProPsdRejected::class.java) {
                ProPsdNativeBridge.prepareExport(context, lockedGroup, "Locked pass-through")
            }
            assertEquals("PSD group Pass-through requires no group lock.", rejectedGroup.message)
            val rejectedOpacity = assertThrows(ProPsdRejected::class.java) {
                ProPsdNativeBridge.prepareExport(context, edited.copy(layers = listOf(edit.copy(opacity = .7f))),
                    "Unsupported opacity")
            }
            assertTrue(rejectedOpacity.message.orEmpty().contains("exactly"))
            val nearInteger = assertThrows(ProPsdRejected::class.java) {
                ProPsdNativeBridge.prepareExport(context, edited.copy(layers = listOf(edit.copy(x = .50001f))),
                    "Subpixel placement")
            }
            assertTrue(nearInteger.message.orEmpty().contains("whole-pixel placement"))

            val picker = FixturePicker(input, output, psdDestination = frame)
            live.value = edited.copy(layers = listOf(edit.copy(x = .51f)))
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme {
                        ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                    }
                }
            }
            composed = true
            option("Export PSD…")
            waitText("needs whole-pixel placement", substring = true)
            assertEquals(0, rule.runOnIdle { picker.psdDestinations })
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(sentinel, read(output))
            assertArrayEquals(originalColorBytes, read(frame))

            rule.runOnIdle { live.value = edited }
            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithTag("pro-psd-review").assertExists()
            waitText("separate editable pixel mask", substring = true)
            tapText("Choose destination…")
            waitText("Resume export")
            waitText("Export cannot overwrite an original image.", substring = true)
            val failed = requireNotNull(journal.read(ExportWorkspace.PRO))
            pendingId = failed.id
            val request = requireNotNull(ProOraPreparedExport.decode(failed))
            stage = request.stage
            assertEquals(PendingExportPhase.RETRY, failed.phase)
            assertEquals(edited, PendingProExportRecipe.recoverProject(failed)?.document)
            val stagedFile = transfer.verify(request.stage)
            val written = stagedFile.readBytes()
            assertEquals(request.stage.sha256, NativeWorkFiles.digest(written))
            assertArrayEquals(sentinel, read(output))
            assertArrayEquals(originalColorBytes, read(frame))

            rule.runOnIdle { picker.psdDestination = output }
            tapText("Retry export")
            waitText("PSD document exported.", substring = true)
            assertEquals(2, rule.runOnIdle { picker.psdDestinations })
            assertNull(journal.read(ExportWorkspace.PRO))
            assertFalse(stagedFile.exists())
            assertArrayEquals(written, read(output))
            assertArrayEquals(originalColorBytes, read(frame))
            assertArrayEquals(external, read(input))

            val exported = ProPsdCodec.read(ByteArrayInputStream(written))
            val result = exported.layers.single()
            assertEquals(layerId, result.nativeId)
            assertEquals(8, result.x)
            assertEquals(8, result.y)
            assertEquals(170, result.opacity)
            assertEquals(ProBlend.NORMAL, result.blend)
            assertEquals(original.pixels, result.pixels)
            assertEquals(0x00070b0d, packed(result.pixels, 0, 0))
            assertEquals(192, Color.alpha(packed(result.pixels, 8, 8)))
            val mask = requireNotNull(result.userMask)
            assertTrue(mask.enabled)
            assertEquals(255, mask.plane.outside)
            val samples = mask.plane.copySamples()
            assertEquals(255, samples[8 * 16 + 8].toInt() and 255)
            assertEquals(128, samples[1 * 16 + 6].toInt() and 255)
            assertEquals(0, samples[8 * 16 + 1].toInt() and 255)
            val reducedLayer = edit.copy(paintedMask = requireNotNull(edit.paintedMask).copy(density = 128))
            val reduced = ProPsdNativeBridge.prepareExport(context, edited.copy(layers = listOf(reducedLayer)),
                "Reduced photo mask", layerId).document
            val reducedBytes = ByteArrayOutputStream().also { ProPsdCodec.write(reduced, it) }.toByteArray()
            val reopenedReduced = ProPsdCodec.read(ByteArrayInputStream(reducedBytes))
            val reducedLeaf = reopenedReduced.layers.single()
            assertEquals(original.pixels, reducedLeaf.pixels)
            val reducedMask = requireNotNull(reducedLeaf.userMask)
            assertEquals(128, reducedMask.density)
            val reducedPlane = reducedMask.plane.copySamples()
            assertEquals(255, reducedPlane[8 * 16 + 8].toInt() and 255)
            assertEquals(128, reducedPlane[1 * 16 + 6].toInt() and 255)
            assertEquals(0, reducedPlane[8 * 16 + 1].toInt() and 255)
            assertTrue(Color.alpha(packed(reopenedReduced.composite, 9, 16)) in 63..65)
            assertArrayEquals(originalColorBytes, read(frame))

            val throughPaint = packed(exported.composite, 16, 16)
            val partial = packed(exported.composite, 14, 9)
            val hidden = packed(exported.composite, 9, 16)
            assertTrue(Color.alpha(throughPaint) in 127..129)
            assertTrue(Color.alpha(partial) in 63..65)
            assertEquals(0x00ffffff, hidden)
            assertTrue(Color.red(throughPaint) in 233..237)
            assertTrue(Color.red(partial) in 243..247)
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            journal.read(ExportWorkspace.PRO)?.takeIf { it.id == pendingId }?.let { journal.discard(it) }
            stage?.let(transfer::discard)
            batch?.discardUnadopted()
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun packed(pixels: ProPsdPixels, x: Int, y: Int): Int =
        IntArray(pixels.size.width).also { pixels.copyArgbRow(y, it) }[x]

    private fun expectedMask(): ByteArray = ByteArray(256) { index ->
        when (index % 16) {
            in 0..3 -> 0
            in 4..11 -> 128.toByte()
            else -> -1
        }
    }

    private fun expectedExpandedMask(outside: Int = 255): ByteArray = ByteArray(256) { index ->
        val x = index % 16
        val y = index / 16
        when {
            x !in 1..11 || y !in 2..13 -> outside.toByte()
            x <= 3 -> 0
            else -> 128.toByte()
        }
    }

    private fun externalSubrectangle(flags: Int = 0, outside: Int = 255): ByteArray =
        external(flags = flags, maskLeft = 9, maskTop = 10, maskWidth = 11, maskHeight = 12,
            maskOutside = outside, maskCompression = 2)

    /** Independent literal section/channel fixture from the PSD file tables. */
    private fun external(
        packedMask: Boolean = false,
        flags: Int = 0,
        maskLeft: Int = 8,
        maskTop: Int = 8,
        maskWidth: Int = 16,
        maskHeight: Int = 16,
        maskOutside: Int = 255,
        maskChannel: Int = -2,
        extraMaskBytes: Int = 0,
        layerCompression: Int = 0,
        maskCompression: Int = 0,
        mergedCompression: Int = 0
    ): ByteArray = data {
        fun sourceColor(x: Int, y: Int): Int =
            if (x == 0 && y == 0) 0x00070b0d else 0xc0d74710.toInt()
        val fullMask = expectedMask()
        val maskRight = maskLeft + maskWidth
        val maskBottom = maskTop + maskHeight
        val maskSamples = ByteArray(maskWidth * maskHeight) { index ->
            val x = maskLeft + index % maskWidth - 8
            val y = maskTop + index / maskWidth - 8
            if (x in 0 until 16 && y in 0 until 16) fullMask[y * 16 + x] else maskOutside.toByte()
        }
        val shifts = listOf(16, 8, 0, 24)
        val channelIds = listOf(0, 1, 2, -1)
        val channels = shifts.map { shift ->
            data {
                val samples = ByteArray(256) { index -> (sourceColor(index % 16, index / 16) ushr shift).toByte() }
                writeShort(layerCompression)
                write(psdFixturePlane(samples, 16, layerCompression))
            }
        } + listOf(data {
            if (packedMask) {
                check(maskLeft == 8 && maskTop == 8 && maskWidth == 16 && maskHeight == 16)
                writeShort(1)
                repeat(16) { writeShort(6) }
                repeat(16) { write(byteArrayOf(-3, 0, -7, 128.toByte(), -3, -1)) }
            } else {
                writeShort(maskCompression)
                write(psdFixturePlane(maskSamples, maskWidth, maskCompression))
            }
        })
        val extra = data {
            writeInt(20 + extraMaskBytes)
            writeInt(maskTop)
            writeInt(maskLeft)
            writeInt(maskBottom)
            writeInt(maskRight)
            writeByte(maskOutside)
            writeByte(flags)
            writeShort(0)
            write(ByteArray(extraMaskBytes))
            writeInt(0)
            val name = "Cutout".toByteArray(Charsets.US_ASCII)
            writeByte(name.size)
            write(name)
            writeByte(0)
            writeBytes("8BIM")
            writeBytes("lyid")
            writeInt(4)
            writeInt(97)
        }
        val layer = data {
            writeShort(-1)
            writeInt(8)
            writeInt(8)
            writeInt(24)
            writeInt(24)
            writeShort(channels.size)
            (channelIds + maskChannel).forEachIndexed { index, id ->
                writeShort(id)
                writeInt(channels[index].size)
            }
            writeBytes("8BIMnorm")
            writeByte(255)
            writeByte(0)
            writeByte(8)
            writeByte(0)
            writeInt(extra.size)
            write(extra)
            channels.forEach { write(it) }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        writeBytes("8BPS")
        writeShort(1)
        write(ByteArray(6))
        writeShort(4)
        writeInt(32)
        writeInt(32)
        writeShort(8)
        writeShort(3)
        writeInt(0)
        writeInt(0)
        writeInt(layer.size + 8)
        writeInt(layer.size)
        write(layer)
        writeInt(0)
        writeShort(mergedCompression)
        val preview = ByteArray(32 * 32 * shifts.size) { index ->
            val shift = shifts[index / (32 * 32)]
            val y = index / 32 % 32
            val x = index % 32
            val color = if (x in 8..23 && y in 8..23) sourceColor(x - 8, y - 8) else 0
            val mask = when {
                flags and 2 != 0 -> 255
                x in maskLeft until maskRight && y in maskTop until maskBottom ->
                    maskSamples[(y - maskTop) * maskWidth + x - maskLeft].toInt() and 255
                else -> maskOutside
            }
            (if (shift == 24) ((color ushr 24) * mask + 127) / 255 else color ushr shift).toByte()
        }
        write(psdFixturePlane(preview, 32, mergedCompression))
    }

    private fun psdFixturePlane(samples: ByteArray, row: Int, compression: Int): ByteArray {
        if (compression == 0) return samples
        val input = if (compression == 2) samples else ByteArray(samples.size) { index ->
            if (index % row == 0) samples[index] else (samples[index] - samples[index - 1]).toByte()
        }
        return ByteArrayOutputStream().also { output ->
            DeflaterOutputStream(output).use { it.write(input) }
        }.toByteArray()
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use(write) }.toByteArray()

    private fun alpha(document: ProDocument, x: Int, y: Int): Int {
        val bitmap = ProRaster.renderBoundSources(context, document, artboard.width, artboard.height, preview = false)
        return try { Color.alpha(bitmap.getPixel(x, y)) } finally { bitmap.recycle() }
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun waitText(label: String, substring: Boolean = false) = rule.waitUntil(16_000) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun download(name: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-psd-mask-" + System.nanoTime() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun removeOwnedFolder(id: String) {
        check(UUID.fromString(id).toString() == id)
        val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
        val folder = File(vault, id).canonicalFile
        check(folder.parentFile == vault && folder.name == id)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) file.delete()
        }
        folder.delete()
    }

    private inner class FixturePicker(
        var psd: Uri,
        private val png: Uri,
        var psdDestination: Uri? = null
    ) : ActivityResultRegistryOwner {
        var imports = 0
        var psdDestinations = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val intent = contract.createIntent(context, input)
                val chosen = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(ProPsdCodec.MIME in requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)))
                        imports++
                        psd
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        if (intent.type == ProPsdCodec.MIME) {
                            psdDestinations++
                            requireNotNull(psdDestination)
                        } else {
                            assertEquals("image/png", intent.type)
                            png
                        }
                    }
                    else -> error("Unexpected provider route " + contract)
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(chosen))
            }
        }
    }
}
