package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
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
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPsdDensityTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas = ProPixelSize(32, 32)
    private val planeSize = ProPixelSize(16, 16)
    private var lastAction = "fixture setup"
    private var stateDescription: () -> String = { "no mounted work" }

    @Test
    fun independentDensityRecordsKeepRawPlanesAndRejectUnknownMaskParameters() {
        for (density in listOf(0, 128, 255)) for (enabled in listOf(true, false)) {
            lastAction = "independent density " + density + ", enabled=" + enabled
            val original = external(density = density, enabled = enabled)
            val project = ProPsdCodec.read(ByteArrayInputStream(original))
            val layer = project.layers.single { it.name == CUTOUT }
            val mask = requireNotNull(layer.userMask)
            assertEquals(density, mask.density)
            assertEquals(enabled, mask.enabled)
            assertEquals(planeSize, mask.plane.size)
            assertEquals(255, mask.plane.outside)
            assertArrayEquals(maskSamples(), mask.plane.copySamples())
            assertEquals(listOf(97), project.selectedIds)
            assertEquals(CUTOUT_ID, layer.nativeId)
            for ((channel, expected) in colorPlanes(true)) {
                assertArrayEquals(expected, layer.pixels.copyPlane(channel))
            }
            for (detail in listOf(CLIPPED_NOTE, INTERIOR_NOTE)) {
                assertEquals(1, project.notes.count {
                    it.recordName == CUTOUT && it.layerId == 97 && it.detail == detail
                })
            }
            assertWire(original, density, enabled, canonical = false)
            val written = ByteArrayOutputStream().also { ProPsdCodec.write(project, it) }.toByteArray()
            assertWire(written, density, enabled)
            val reread = ProPsdCodec.read(ByteArrayInputStream(written))
            assertEquals(project.layers, reread.layers)
            assertEquals(project.composite, reread.composite)
        }
        for (enabled in listOf(true, false)) {
            val legacy = external(density = null, enabled = enabled)
            val project = ProPsdCodec.read(ByteArrayInputStream(legacy))
            assertEquals(255, requireNotNull(project.layers.first().userMask).density)
            assertWire(legacy, 255, enabled)
            val written = ByteArrayOutputStream().also { ProPsdCodec.write(project, it) }.toByteArray()
            assertWire(written, 255, enabled)
        }
        val plane = ProImportedPixelMask(planeSize, 255, maskSamples())
        assertEquals(255, ProPsdUserMask(plane, true).density)
        assertThrows(IllegalArgumentException::class.java) { ProPsdUserMask(plane, true, -1) }
        assertThrows(IllegalArgumentException::class.java) { ProPsdUserMask(plane, true, 256) }
        val refused = listOf(
            "parameter flag without density" to external(parameters = 0),
            "unknown parameter bit" to external(parameters = 128),
            "density and feather" to external(parameters = 3, extraMaskBytes = 8),
            "vector density" to external(parameters = 4),
            "density and vector density" to external(parameters = 5, extraMaskBytes = 1),
            "relative mask" to external(maskFlags = 1),
            "inverted mask" to external(maskFlags = 4),
            "real mask channel" to external(maskChannel = -3),
            "extended real mask record" to external(extraMaskBytes = 16),
            "essential vector record" to external(unsupported = "vmsk"),
            "invalid independent clip setting" to external(clippedSetting = 2),
            "invalid interior effect setting" to external(interiorSetting = 2)
        )
        for ((name, bytes) in refused) {
            lastAction = name
            assertThrows(name, ProPsdRejected::class.java) {
                ProPsdCodec.read(ByteArrayInputStream(bytes))
            }
        }
    }

    @Test
    fun populatedPsdImportKeepsDensityEditableThroughHistoryNamedReopenAndOutputs() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val priorName = "PSD prior " + suffix
        val savedName = "PSD density " + suffix
        assertTrue(priorName.length <= 28 && savedName.length <= 28)
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val ownedExports = mutableSetOf<String>()
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val journal = PendingExportJournal(context.filesDir)
        var composed = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val red = media(owned, "prior-red.png", "image/png", solidPng(Color.RED))
            val blue = media(owned, "prior-blue.png", "image/png", solidPng(Color.BLUE))
            val originals = listOf(red, blue).associateWith(::read)
            val base = ProDocument(listOf(
                priorPhoto(1, "Prior red", red, .25f), priorPhoto(2, "Prior blue", blue, .75f)
            ), background = ProBackground.TRANSPARENT, canvasSize = canvas)
            assertTrue(ProStore.save(context, priorName, base))
            val prior = requireNotNull(ProStore.loadNamed(context, priorName))
            assertEquals(priorName, prior.project.name)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val dirty = base.copy(layers = listOf(base.layers[0].copy(opacity = .75f), base.layers[1]))
            val later = base.copy(layers = listOf(base.layers[0].copy(opacity = .5f), base.layers[1]))
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(base, resetDocument = base, selectedLayer = 1, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = base, selectedLayer = 1, saveTarget = target))
            )
            live.value = dirty
            session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 1,
                history = seededHistory, resetDocument = base, entryDocument = base, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
            val goodBytes = external()
            val badBytes = external(unsupported = "vmsk")
            val source = media(owned, "density.psd", ProPsdCodec.MIME, goodBytes)
            val invalid = media(owned, "bad-density.psd", ProPsdCodec.MIME, badBytes)
            val png = media(owned, "density.png", "image/png", byteArrayOf(13, 17, 19))
            val output = media(owned, "density-out.psd", ProPsdCodec.MIME, byteArrayOf(23, 29, 31))
            val picker = FixturePicker(invalid, png, output) {
                journal.read(ExportWorkspace.PRO)?.id?.let(ownedExports::add)
            }
            stateDescription = {
                "layers=" + live.value.layers.map { it.name } +
                    ", selected=" + session.value.selectedLayer +
                    ", undo=" + session.value.history.undo.size +
                    ", redo=" + session.value.history.redo.size +
                    ", target=" + session.value.saveTarget.name +
                    ", density=" + live.value.layers.firstOrNull { it.layerId == CUTOUT_ID }?.paintedMask?.density +
                    ", imports=" + picker.imports
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(
                                document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {},
                                session = session.value, onSession = { session.value = it }
                            )
                        }
                    }
                }
            }
            composed = true
            awaitWorkspace()
            val protected = rule.runOnIdle { session.value }
            assertEquals(seededHistory, protected.history)
            assertEquals(1, protected.selectedLayer)
            fun assertOriginals() {
                assertEquals(prior, ProStore.loadNamed(context, priorName))
                originals.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
                assertArrayEquals(goodBytes, read(source))
                assertArrayEquals(badBytes, read(invalid))
            }

            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("unsupported PSD record vmsk. Current work kept.", substring = true)
            awaitWorkspace()
            rule.runOnIdle {
                assertEquals(dirty, live.value)
                assertEquals(protected, session.value)
                assertEquals(1, picker.imports)
                picker.psd = source
            }
            assertOriginals()

            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val imported = rule.runOnIdle { live.value }
            val sources = imported.layers.map { Uri.parse(it.uri) }
            for (uri in sources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            assertEquals(1, adoptedFolders.size)
            for (note in listOf(CLIPPED_NOTE, INTERIOR_NOTE,
                "The separate PSD pixel mask remains editable in the native Mask tool.")) {
                rule.onNodeWithText(CUTOUT + " — " + note, substring = false)
                    .performScrollTo().assertIsDisplayed()
            }
            tapText("Done")
            awaitWorkspace()
            assertEquals(2, picker.imports)
            assertEquals(listOf(CUTOUT_ID, SIBLING_ID), imported.layers.map { it.layerId })
            assertEquals(listOf(CUTOUT, SIBLING), imported.layers.map { it.name })
            assertEquals(canvas, imported.canvasSize)
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            val cutout = imported.layers[0]
            val sibling = imported.layers[1]
            assertEquals(.25f, cutout.x, 0f)
            assertEquals(.75f, sibling.x, 0f)
            assertEquals(.5f, cutout.y, 0f)
            assertEquals(.5f, sibling.y, 0f)
            val originalMask = requireNotNull(cutout.paintedMask)
            assertEquals(CUTOUT_ID, originalMask.layerId)
            assertEquals(cutout.nativePlacementId, originalMask.placementId)
            assertEquals(128, originalMask.density)
            assertTrue(originalMask.enabled)
            assertTrue(originalMask.coverage.strokes.isEmpty())
            assertEquals(planeSize, requireNotNull(originalMask.importedPixelMask).size)
            assertArrayEquals(maskSamples(), originalMask.importedPixelMask!!.copySamples())
            assertNull(sibling.paintedMask)
            val frozen = sources.associateWith(::read)
            assertEquals(NativeWorkFiles.digest(frozen.getValue(sources[0])), originalMask.source.sha256)
            for ((index, uri) in sources.withIndex()) {
                val raw = ProPsdPng.decode(ProOraPngCodec.inspect(frozen.getValue(uri), checkActive = {}), checkActive = {})
                for ((channel, bytes) in colorPlanes(index == 0)) assertArrayEquals(bytes, raw.copyPlane(channel))
            }
            assertOriginals()

            rule.openProTool("Mask")
            waitText("Imported PSD pixel mask")
            tapMaskChoice("pro-mask-target-mask")
            rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
            tapMaskChoice("pro-mask-density-open")
            rule.onNodeWithTag("pro-mask-density-open").assertIsSelected()
            val beforeDensity = rule.runOnIdle { session.value }
            lastAction = "set editable mask density from 128 to 64"
            rule.onNodeWithTag("pro-mask-density").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(64f)) }
            val edited = imported.copy(layers = listOf(cutout.copy(paintedMask = originalMask.copy(density = 64)), sibling))
            await("density edit committed with one history entry") {
                live.value == edited && session.value.history.undo.size == beforeDensity.history.undo.size + 1
            }
            rule.runOnIdle {
                assertEquals(imported, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeDensity.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeDensity.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeDensity.saveTarget, session.value.saveTarget)
                assertEquals(0, session.value.selectedLayer)
            }
            history("Undo")
            await("Undo restores density 128") { live.value == imported && session.value.history.redo.isNotEmpty() }
            history("Redo")
            await("Redo restores density 64") { live.value == edited && session.value.history.redo.isEmpty() }
            assertEquals(sibling, rule.runOnIdle { live.value.layers[1] })
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }

            option("Save project as…")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performTextReplacement(savedName)
            field.assertTextContains(savedName, substring = false)
            lastAction = "save named density project " + savedName
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("saved target acknowledges exact entered name") { session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(context, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(saved.project, rule.runOnIdle { session.value.saveTarget.savedRef })
            assertEquals(edited, saved.content.document)

            lastAction = "clear mounted state and create fresh composition"
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            awaitWorkspace()
            option("Open project…")
            tapText(savedName, scroll = true)
            await("named Open restores editable density and project identity") {
                live.value == edited && session.value.saveTarget.savedRef == saved.project
            }
            awaitWorkspace()
            assertEquals(originalMask.copy(density = 64), rule.runOnIdle { live.value.layers[0].paintedMask })
            assertEquals(sibling, rule.runOnIdle { live.value.layers[1] })
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            val beforeOutput = rule.runOnIdle { session.value }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 32 × 32.", substring = true)
            await("PNG publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            val decoded = requireNotNull(resolver.openInputStream(png)?.use(BitmapFactory::decodeStream))
            try {
                assertEquals(32, decoded.width)
                assertEquals(32, decoded.height)
                for ((x, alpha) in listOf(1 to 144, 6 to 168, 14 to 192)) {
                    assertEquals(Color.argb(alpha, 255, 0, 0), decoded.getPixel(x, 16))
                }
                assertEquals(Color.BLUE, decoded.getPixel(24, 16))
                assertEquals(0, Color.alpha(decoded.getPixel(0, 8)))
                assertEquals(0, Color.alpha(decoded.getPixel(8, 2)))
                assertEquals(0, Color.alpha(decoded.getPixel(24, 30)))
            } finally { decoded.recycle() }

            option("Export PSD…")
            waitText("Export PSD")
            rule.onNodeWithText(CUTOUT + " — " +
                "PSD keeps the original color pixels, the editable pixel mask and its separate density.", substring = false)
                .performScrollTo().assertIsDisplayed()
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            assertWire(read(output), 64, true)
            assertEquals(1, picker.pngDestinations)
            assertEquals(1, picker.psdDestinations)
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput.history, session.value.history)
                assertEquals(beforeOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()
        } finally {
            // The adopted batch is owned here, after the host and its named references have been retired.
            live.value.layers.filter { it.layerId in setOf(CUTOUT_ID, SIBLING_ID) }.forEach { layer ->
                val uri = Uri.parse(layer.uri)
                if (runCatching { ProOraSourceStore.requireSource(context, uri) }.getOrDefault(false)) {
                    adoptedFolders += uri.pathSegments[1]
                }
            }
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, savedName)
            ProStore.delete(context, priorName)
            journal.read(ExportWorkspace.PRO)?.takeIf { it.id in ownedExports }?.let {
                if (it.mime == ProPsdCodec.MIME) {
                    ProOraPreparedExport.decode(it)?.stage?.let(ProOraExportTransfer(context)::discard)
                }
                journal.discard(it)
            }
            adoptedFolders.forEach(::removeOwnedFolder)
            owned.forEach { resolver.delete(it, null, null) }
            stateDescription = { "fixture retired" }
        }
    }

    private fun colorPlanes(masked: Boolean): Map<Int, ByteArray> = linkedMapOf(
        0 to ByteArray(256) { if (masked) (if (it == 0) 7 else 255).toByte() else 0 },
        1 to ByteArray(256) { if (masked && it == 0) 11 else 0 },
        2 to ByteArray(256) { if (masked) (if (it == 0) 13 else 0).toByte() else -1 },
        -1 to ByteArray(256) { if (masked) (if (it == 0) 0 else 192).toByte() else -1 }
    )

    private fun maskSamples(): ByteArray = ByteArray(256) {
        when (it % 16) { in 0..3 -> 0; in 4..11 -> 128.toByte(); else -> -1 }
    }

    /** Literal expected alpha values, deliberately independent of the production density calculation. */
    private fun alphas(density: Int, enabled: Boolean): List<Int> = when {
        !enabled || density == 0 -> listOf(192, 192, 192)
        density == 64 -> listOf(144, 168, 192)
        density == 128 -> listOf(96, 144, 192)
        density == 255 -> listOf(0, 96, 192)
        else -> error("No literal fixture expectation for density " + density)
    }

    // PSD's merged RGB is matted over white while merged alpha remains separate.
    // The source planes below keep their original straight RGB, including the transparent pixel.
    private fun compositePixel(x: Int, y: Int, density: Int, enabled: Boolean): Int {
        if (y !in 8..23 || x == 0 && y == 8) return 0x00ffffff
        if (x >= 16) return Color.BLUE
        val index = when (x) { in 0..3 -> 0; in 4..11 -> 1; else -> 2 }
        val alpha = alphas(density, enabled)[index]
        val white = when (alpha) { 0 -> 255; 96 -> 159; 144 -> 111; 168 -> 87; 192 -> 63; else -> error("alpha") }
        return Color.argb(alpha, 255, white, white)
    }

    /** Literal PSD sections and planes; no production serializer constructs these external inputs. */
    private fun external(
        density: Int? = 128, enabled: Boolean = true, parameters: Int? = null, maskFlags: Int? = null,
        extraMaskBytes: Int = 0, maskChannel: Int = -2, unsupported: String? = null,
        clippedSetting: Int = 0, interiorSetting: Int = 0
    ): ByteArray {
        val masked = colorPlanes(true) + (maskChannel to maskSamples())
        val sibling = colorPlanes(false)
        val planeSets = listOf(masked, sibling)
        val names = listOf(CUTOUT, SIBLING)
        val identities = listOf(CUTOUT_ID, SIBLING_ID)
        val records = data {
            writeShort(-2)
            for (index in 0..1) {
                val left = index * 16
                writeInt(8); writeInt(left); writeInt(24); writeInt(left + 16)
                writeShort(planeSets[index].size)
                planeSets[index].forEach { (id, samples) -> writeShort(id); writeInt(samples.size + 2) }
                writeBytes("8BIMnorm")
                writeByte(255); writeByte(0); writeByte(8); writeByte(0)
                val extra = data {
                    if (index == 0) {
                        writeInt(20 + extraMaskBytes)
                        writeInt(8); writeInt(0); writeInt(24); writeInt(16)
                        writeByte(255)
                        writeByte(maskFlags ?: ((if (enabled) 0 else 2) or (if (density == null) 0 else 16)))
                        writeByte(parameters ?: if (density == null) 0 else 1)
                        writeByte(density ?: 0)
                        write(ByteArray(extraMaskBytes))
                    } else writeInt(0)
                    writeInt(0)
                    val name = names[index].toByteArray(Charsets.US_ASCII)
                    writeByte(name.size); write(name)
                    repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
                    tag("lyid", data { writeInt(97 + index) })
                    tag("GZid", identities[index].toByteArray(Charsets.US_ASCII))
                    if (index == 0) {
                        tag("clbl", byteArrayOf(clippedSetting.toByte(), 0, 0, 0))
                        tag("infx", byteArrayOf(interiorSetting.toByte(), 0, 0, 0))
                        unsupported?.let { tag(it, byteArrayOf(0, 0, 0, 0)) }
                    }
                }
                writeInt(extra.size); write(extra)
            }
            planeSets.forEach { planes -> planes.values.forEach { writeShort(0); write(it) } }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        val resources = data {
            writeBytes("8BIM"); writeShort(1069); writeShort(0)
            writeInt(6); writeShort(1); writeInt(97)
        }
        return data {
            writeBytes("8BPS"); writeShort(1); write(ByteArray(6)); writeShort(4)
            writeInt(32); writeInt(32); writeShort(8); writeShort(3)
            writeInt(0); writeInt(resources.size); write(resources)
            writeInt(records.size + 8); writeInt(records.size); write(records); writeInt(0)
            writeShort(0)
            for (shift in listOf(16, 8, 0, 24)) {
                repeat(32 * 32) { index ->
                    writeByte(compositePixel(index % 32, index / 32, density ?: 255, enabled) ushr shift)
                }
            }
        }
    }

    private fun DataOutputStream.tag(name: String, payload: ByteArray) {
        require(name.length == 4)
        writeBytes("8BIM"); writeBytes(name); writeInt(payload.size); write(payload)
        if (payload.size % 2 != 0) writeByte(0)
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use(write) }.toByteArray()

    private data class RawLayer(
        val name: String, val bounds: List<Int>, val nativeId: String?,
        val mask: List<Int>?, val lengths: Map<Int, Int>, val planes: Map<Int, ByteArray>
    )

    private data class RawPsd(val layers: List<RawLayer>, val composite: Map<Int, ByteArray>)

    /** Read the canonical raw writer output with ByteBuffer, including all mask parameter bytes. */
    private fun inspect(bytes: ByteArray): RawPsd {
        val input = ByteBuffer.wrap(bytes)
        fun take(count: Int): ByteArray {
            check(count in 0..input.remaining())
            return ByteArray(count).also { input.get(it) }
        }
        fun skip(count: Int) { take(count) }
        fun code(): String = take(4).toString(Charsets.US_ASCII)
        fun u8(): Int = input.get().toInt() and 255
        check(code() == "8BPS" && input.short.toInt() == 1)
        check(take(6).all { it == 0.toByte() })
        check(input.short.toInt() == 4)
        check(input.int == 32 && input.int == 32)
        check(input.short.toInt() == 8 && input.short.toInt() == 3)
        skip(input.int)
        skip(input.int)
        val outerEnd = input.int.let { input.position() + it }
        val infoEnd = input.int.let { input.position() + it }
        check(input.short.toInt() == -2)
        val headers = List(2) {
            val bounds = List(4) { input.int }
            val channelCount = input.short.toInt()
            check(channelCount in 4..5)
            val lengths = linkedMapOf<Int, Int>()
            repeat(channelCount) { check(lengths.put(input.short.toInt(), input.int) == null) }
            check(code() == "8BIM" && code() == "norm")
            check(u8() == 255 && u8() == 0 && u8() == 8 && u8() == 0)
            val extraEnd = input.int.let { input.position() + it }
            val maskSize = input.int
            val mask = when (maskSize) {
                0 -> null
                20 -> List(4) { input.int } + List(4) { u8() }
                else -> error("Unexpected mask record size " + maskSize)
            }
            skip(input.int)
            val nameLength = u8()
            val name = take(nameLength).toString(Charsets.US_ASCII)
            skip((4 - (nameLength + 1) % 4) % 4)
            var nativeId: String? = null
            while (input.position() < extraEnd) {
                check(code() == "8BIM")
                val key = code()
                val payload = take(input.int)
                if (key == "GZid") nativeId = payload.toString(Charsets.US_ASCII)
                if (payload.size % 2 != 0) skip(1)
            }
            check(input.position() == extraEnd)
            RawLayer(name, bounds, nativeId, mask, lengths, emptyMap())
        }
        val layers = headers.map { header ->
            val planes = linkedMapOf<Int, ByteArray>()
            for ((channel, length) in header.lengths) {
                check(length == 258 && input.short.toInt() == 0)
                planes[channel] = take(256)
            }
            header.copy(planes = planes)
        }
        check(input.position() <= infoEnd)
        check(take(infoEnd - input.position()).all { it == 0.toByte() })
        check(input.int == 0)
        check(input.position() == outerEnd && input.short.toInt() == 0)
        val composite = listOf(0, 1, 2, -1).associateWith { take(1024) }
        check(!input.hasRemaining())
        return RawPsd(layers, composite)
    }

    private fun assertWire(bytes: ByteArray, density: Int, enabled: Boolean, canonical: Boolean = true) {
        val raw = inspect(bytes)
        assertEquals(listOf(CUTOUT, SIBLING), raw.layers.map { it.name })
        for ((index, layer) in raw.layers.withIndex()) {
            assertEquals(listOf(8, index * 16, 24, index * 16 + 16), layer.bounds)
            assertEquals(if (index == 0) CUTOUT_ID else SIBLING_ID, layer.nativeId)
            val expected = colorPlanes(index == 0)
            assertEquals(expected.keys + if (index == 0) setOf(-2) else emptySet<Int>(), layer.planes.keys)
            for ((channel, values) in expected) assertArrayEquals(values, layer.planes.getValue(channel))
        }
        val separate = density != 255 || !canonical
        assertEquals(listOf(8, 0, 24, 16, 255,
            (if (enabled) 0 else 2) or (if (separate) 16 else 0),
            if (separate) 1 else 0, if (separate) density else 0), raw.layers[0].mask)
        assertArrayEquals(maskSamples(), raw.layers[0].planes.getValue(-2))
        assertNull(raw.layers[1].mask)
        for ((channel, shift) in listOf(0 to 16, 1 to 8, 2 to 0, -1 to 24)) {
            val expected = ByteArray(1024) { index ->
                (compositePixel(index % 32, index / 32, density, enabled) ushr shift).toByte()
            }
            assertArrayEquals("Composite channel " + channel, expected, raw.composite.getValue(channel))
        }
    }

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun priorPhoto(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .375f,
            layerId = "67000000-0000-4000-8000-" + number.toString().padStart(12, '0')),
            planeSize, placementId = "67000000-0000-4000-8001-" + number.toString().padStart(12, '0'))

    private fun await(label: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (failure: Throwable) {
            throw AssertionError(label + "; last action=" + lastAction + "; " + stateDescription(), failure)
        }
    }

    private fun awaitWorkspace() {
        await("mounted Pro editor and enabled Options") {
            val canvasReady = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            val emptyReady = rule.onAllNodesWithText("Open a photo or create a canvas from Options.", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            (canvasReady || emptyReady) &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options", substring = false).assertIsDisplayed().assertIsEnabled()
    }

    private fun waitText(label: String, substring: Boolean = false) =
        await("visible text: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }

    private fun option(label: String) {
        awaitWorkspace()
        tapText("Options")
        await("enabled option: " + label) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        lastAction = "tap " + label
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapMaskChoice(tag: String) {
        lastAction = "tap " + tag
        val choice = rule.onNodeWithTag(tag)
        choice.onParent().performScrollTo()
        choice.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun history(label: String) {
        lastAction = label
        rule.onNodeWithContentDescription(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pd" + System.nanoTime().toString().takeLast(8) + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun removeOwnedFolder(id: String) {
        check(UUID.fromString(id).toString() == id)
        val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
        val folder = File(vault, id).canonicalFile
        check(folder.parentFile == vault && folder.name == id)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) check(file.delete())
        }
        check(!folder.exists() || folder.delete())
    }

    private inner class FixturePicker(
        var psd: Uri, private val png: Uri, private val psdDestination: Uri, private val onCreate: () -> Unit
    ) : ActivityResultRegistryOwner {
        var imports = 0
        var pngDestinations = 0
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
                        onCreate()
                        if (intent.type == ProPsdCodec.MIME) {
                            psdDestinations++
                            psdDestination
                        } else {
                            assertEquals("image/png", intent.type)
                            pngDestinations++
                            png
                        }
                    }
                    else -> error("Unexpected provider route " + contract)
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(chosen))
            }
        }
    }

    companion object {
        private const val CUTOUT = "Density cutout"
        private const val SIBLING = "Blue sibling"
        private const val CUTOUT_ID = "66000000-0000-4000-8000-000000000001"
        private const val SIBLING_ID = "66000000-0000-4000-8000-000000000002"
        private const val CLIPPED_NOTE = "The independent clipped-layer blend setting remains only in the original PSD."
        private const val INTERIOR_NOTE = "The interior-effects blend setting remains only in the original PSD."
    }
}
