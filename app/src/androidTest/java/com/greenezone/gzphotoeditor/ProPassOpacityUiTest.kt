package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ProPassOpacityUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas get() = rule.onNodeWithTag("pro-canvas")

    private class Work {
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val mounted = mutableStateOf(true)
        var output: Uri? = null
        var outputPickers = 0
    }

    @Test
    fun passThroughWireKeepsTheExactIsolatedContractAndReportsUnknownSteps() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pass-action-codec-").toFile()
        try {
            val library = ProActionLibrary(folder)
            val old = library.save("Old isolated", ProGroupOpacityActionPattern(.5f))
            val oldPath = File(folder, "pro-actions-v1/" + old.id + ".json")
            val oldBytes = oldPath.readBytes()
            val oldWire = """{"version":4,"id":"${old.id}","name":"Old isolated","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608}]}"""
            assertArrayEquals(oldWire.toByteArray(), oldBytes)
            assertEquals(ProGroupCompositing.ISOLATED,
                (ProActionCodec.decode(JSONObject(oldWire), old.id).pattern as ProGroupOpacityActionPattern).compositing)

            val pass = library.save("Pass opacity 50",
                ProGroupOpacityActionPattern(.5f, ProGroupCompositing.PASS_THROUGH))
            val passPath = File(folder, "pro-actions-v1/" + pass.id + ".json")
            val passWire = """{"version":13,"id":"${pass.id}","name":"Pass opacity 50","steps":[{"type":"setPassThroughGroupOpacity","opacityBits":1056964608}]}"""
            assertEquals(passWire, passPath.readText())
            assertEquals(pass, ProActionCodec.decode(JSONObject(passWire), pass.id))
            assertEquals(passWire, ProActionCodec.encode(pass).toString())

            fun rejected(wire: JSONObject) {
                assertTrue(runCatching { ProActionCodec.decode(wire, pass.id) }.isFailure)
            }
            rejected(JSONObject(passWire).put("version", 4))
            rejected(JSONObject(passWire).put("version", 12))
            rejected(JSONObject(passWire).apply {
                getJSONArray("steps").getJSONObject(0).put("type", "setIsolatedGroupOpacity")
            })
            rejected(JSONObject(passWire).apply {
                getJSONArray("steps").getJSONObject(0).put("opacityBits", Float.NaN.toRawBits())
            })
            rejected(JSONObject(passWire).apply {
                getJSONArray("steps").getJSONObject(0).put("opacityBits", (-0f).toRawBits())
            })
            rejected(JSONObject(passWire).apply {
                getJSONArray("steps").getJSONObject(0).put("compositing", "ISOLATED")
            })
            rejected(JSONObject(passWire).apply {
                getJSONArray("steps").put(getJSONArray("steps").getJSONObject(0))
            })
            passPath.writeText(JSONObject(passWire).put("version", 14).toString())
            val wrongStep = library.read().single { it.id == pass.id } as ProActionLibraryEntry.Unavailable
            assertEquals("Step 1 · Photo visibility: This saved action contains an unsupported step.", wrongStep.reason)
            passPath.writeText(JSONObject(passWire).put("version", Int.MAX_VALUE).toString())
            val future = library.read().single { it.id == pass.id } as ProActionLibraryEntry.Unavailable
            assertEquals("This saved action uses a newer or unsupported version.", future.reason)
            assertArrayEquals(oldBytes, oldPath.readBytes())
            passPath.writeText(passWire)
            assertEquals(setOf(old, pass), library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .map { it.action }.toSet())
        } finally {
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedPassThroughOpacityReplaysAcrossNamedNestedGroupsWithOneUndo() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pass-opacity-ui-").toFile()
        val storage = object : ContextWrapper(context) { override fun getFilesDir() = folder }
        var mediaFolder: File? = null
        val library = ProActionLibrary(folder)
        val work = Work()
        try {
            // Use the same ordinary picker root as the existing Pass Through gesture fixture.
            val sourceRoot = File(context.filesDir, "collage-package-sources-v1")
            check(sourceRoot.isDirectory || sourceRoot.mkdirs())
            val sourceFolder = Files.createTempDirectory(sourceRoot.toPath(), "pass-src-").toFile()
            mediaFolder = sourceFolder
            val size = ProPixelSize(64, 64)
            val donorUri = source(sourceFolder, "donor", Color.rgb(160, 32, 16))
            val targetUri = source(sourceFolder, "target", Color.rgb(64, 64, 64))
            val donorBytes = bytes(donorUri)
            val targetBytes = bytes(targetUri)
            val donorPhoto = photo(1, "Donor original", donorUri)
            val donorInvert = adjustment(2, "Donor invert")
            val donorGroup = ProLayerNode.Group(id(101), "Pass opacity donor",
                listOf(ProLayerNode.Layer(id(2))), opacity = .5f, compositing = ProGroupCompositing.PASS_THROUGH)
            val donor = ProDocument(listOf(donorPhoto, donorInvert), canvasSize = size,
                background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), donorGroup)))

            val backdrop = photo(3, "Target original", targetUri)
            val leftInvert = adjustment(4, "Left inversion")
            val rightInvert = adjustment(5, "Nested inversion")
            val untouchedPhoto = photo(6, "Hidden original", donorUri)
            fun region(maskId: Int, groupId: Int, left: Double, right: Double) =
                ProGroupMask(id(maskId), id(groupId), size, ProCompoundSelection(listOf(
                    ProSelectionOperation(ProSelectionCombine.REPLACE,
                        ProSelectionShape.Rectangle(left, .25, right, .75)))))
            val left = ProLayerNode.Group(id(102), "Left pass", listOf(ProLayerNode.Layer(id(4))),
                mask = region(201, 102, 0.0, .5), compositing = ProGroupCompositing.PASS_THROUGH)
            val inner = ProLayerNode.Group(id(105), "Nested pass", listOf(ProLayerNode.Layer(id(5))),
                compositing = ProGroupCompositing.PASS_THROUGH)
            val right = ProLayerNode.Group(id(103), "Right pass", listOf(inner), opacity = 0f,
                mask = region(202, 103, .5, 1.0), compositing = ProGroupCompositing.PASS_THROUGH)
            val parent = ProLayerNode.Group(id(104), "Independent parent", listOf(left, right),
                compositing = ProGroupCompositing.PASS_THROUGH)
            val hidden = ProLayerNode.Group(id(106), "Untouched group", listOf(ProLayerNode.Layer(id(6))), visible = false)
            val target = ProDocument(listOf(backdrop, leftInvert, rightInvert, untouchedPhoto),
                canvasSize = size, background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(3)), parent, hidden)))
            val expected = target.copy(layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(3)),
                parent.copy(children = listOf(left.copy(opacity = .5f), right.copy(opacity = .5f))), hidden)))
            assertTrue(ProMath.valid(donor))
            assertTrue(ProMath.valid(target))
            assertTrue(ProMath.valid(expected))
            assertTrue(ProStore.save(storage, "Pass opacity donor", donor))
            assertTrue(ProStore.save(storage, "Pass opacity target", target))
            val originalDonor = requireNotNull(ProStore.loadNamed(storage, "Pass opacity donor"))
            val originalTarget = requireNotNull(ProStore.loadNamed(storage, "Pass opacity target"))
            val isolated = library.save("Old isolated", ProGroupOpacityActionPattern(.5f))
            val isolatedFile = File(folder, "pro-actions-v1/" + isolated.id + ".json")
            val isolatedBytes = isolatedFile.readBytes()
            val picker = picker(work)
            rule.setContent {
                if (work.mounted.value) CompositionLocalProvider(LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(document = work.document.value,
                            onDocument = { work.document.value = it }, onBack = {}, onSwitch = {},
                            session = work.session.value, onSession = { work.session.value = it })
                    }
                }
            }

            openNamed(work, "Pass opacity donor", donor)
            rule.openProTool("Layers")
            tag("pro-group-" + donorGroup.id)
            rule.openProTool("Effects")
            tag("pro-effect-actions-open")
            waitText("Group · Pass opacity donor")
            rule.onNodeWithTag("pro-effect-action-save-open").assertIsNotEnabled()
            waitText("Save Pass through group opacity…")
            tag("pro-group-opacity-action-save-open")
            waitText("Pass through group opacity · 50%")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Pass opacity 50")
            touch("Save action")
            waitText("This Pass through group already uses this opacity.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == "Pass opacity 50" }.action
            assertEquals(ProGroupOpacityActionPattern(.5f, ProGroupCompositing.PASS_THROUGH), action.pattern)
            val actionFile = File(folder, "pro-actions-v1/" + action.id + ".json")
            val actionBytes = actionFile.readBytes()
            assertEquals(13, JSONObject(actionBytes.toString(Charsets.UTF_8)).getInt("version"))
            assertEquals(donor, rule.runOnIdle { work.document.value })
            touch("Close")

            openNamed(work, "Pass opacity target", target)
            rule.waitUntil(18_000) {
                canvasPixel(.25f, .5f) == Color.rgb(191, 191, 191) &&
                    canvasPixel(.75f, .5f) == Color.rgb(64, 64, 64)
            }
            val before = rule.runOnIdle { work.session.value }
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-group-" + left.id)
            tag("pro-group-" + right.id)
            fun review() {
                tag("pro-effect-actions-multi")
                tag("pro-effect-action-" + action.id)
                waitText("Pass through group opacity · 50%")
                waitText("Set opacity on 2 of 2 selected Pass through groups.")
                waitText("Left pass · 100% → 50%")
                waitText("Right pass · 0% → 50%")
                rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
            }
            review()
            tag("pro-effect-action-" + isolated.id)
            waitText("Left pass must use Isolated compositing for saved actions.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            assertEquals(target to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            tag("pro-effect-action-" + action.id)
            val retiredApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply")
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            touch("Close")
            rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
            rule.runOnIdle { assertTrue(retiredApply()) }
            assertEquals(target to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            review()
            tag("pro-effect-action-apply", scroll = false)
            rule.waitUntil(18_000) {
                work.document.value == expected &&
                    work.session.value.history.undo.size == before.history.undo.size + 1
            }
            val applied = rule.runOnIdle { work.session.value }
            assertEquals(target, applied.history.undo.last().document)
            assertTrue(applied.history.redo.isEmpty())
            assertEquals(before.contentRevision + 1, applied.contentRevision)
            assertEquals(before.sourceRevision, applied.sourceRevision)
            assertEquals(target.layers, work.document.value.layers)
            assertEquals(inner, work.document.value.layerTree?.node(inner.id))
            assertEquals(hidden, work.document.value.layerTree?.node(hidden.id))
            assertEquals(left.mask, (work.document.value.layerTree?.node(left.id) as ProLayerNode.Group).mask)
            assertEquals(right.mask, (work.document.value.layerTree?.node(right.id) as ProLayerNode.Group).mask)
            rule.waitUntil(18_000) {
                canvasPixel(.25f, .5f) == Color.rgb(128, 128, 128) &&
                    canvasPixel(.75f, .5f) == Color.rgb(128, 128, 128) &&
                    canvasPixel(.25f, .9f) == Color.rgb(64, 64, 64)
            }
            history("Undo")
            rule.waitUntil(18_000) {
                work.document.value == target && work.session.value.history.undo == before.history.undo &&
                    work.session.value.history.redo.lastOrNull()?.document == expected
            }
            rule.waitUntil(18_000) {
                canvasPixel(.25f, .5f) == Color.rgb(191, 191, 191) &&
                    canvasPixel(.75f, .5f) == Color.rgb(64, 64, 64)
            }
            history("Redo")
            rule.waitUntil(18_000) {
                work.document.value == expected && work.session.value.history.undo == applied.history.undo &&
                    work.session.value.history.redo.isEmpty()
            }

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Pass opacity result")
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, "Pass opacity result"))
            assertEquals(expected, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            openNamed(work, "Pass opacity result", expected)
            rule.waitUntil(18_000) { work.session.value.saveTarget.savedRef == saved.project }
            val outputFile = File(sourceFolder, "output.png").apply { writeBytes(byteArrayOf(7, 19, 41)) }
            val output = uri(outputFile)
            rule.runOnIdle { work.output = output }
            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            waitText("Exported 64 × 64. Original media unchanged.")
            assertEquals(1, work.outputPickers)
            assertNull(PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO))
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                // Each masked pass-through group interpolates the existing gray64 backdrop
                // toward its inverted gray191 contribution once, with opacity128/255.
                // The half-open mask band is exact at the native 64px artboard grid.
                for (y in 0 until 64) for (x in 0 until 64) {
                    val gray = if (y in 16 until 48) 128 else 64
                    assertEquals("Independent output at ($x,$y)", Color.rgb(gray, gray, gray), decoded.getPixel(x, y))
                }
            } finally { decoded.recycle() }
            assertEquals(originalDonor, ProStore.loadNamed(storage, "Pass opacity donor"))
            assertEquals(originalTarget, ProStore.loadNamed(storage, "Pass opacity target"))
            assertArrayEquals(donorBytes, bytes(donorUri))
            assertArrayEquals(targetBytes, bytes(targetUri))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            assertArrayEquals(isolatedBytes, isolatedFile.readBytes())
        } finally {
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            try { check(folder.deleteRecursively()) }
            finally { mediaFolder?.let { check(it.deleteRecursively()) } }
        }
    }

    private fun source(folder: File, name: String, color: Int): Uri {
        val file = File(folder, "$name.png")
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        return uri(file)
    }

    private fun uri(file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".nativework", file)

    private fun photo(number: Int, name: String, uri: Uri): ProLayer {
        val original = bytes(uri)
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        val size = ProPixelSize(64, 64)
        return ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, layerId = id(number)), size)
            .copy(originalIdentity = ProMaskSourceRef(digest, original.size.toLong(), size))
    }

    private fun adjustment(number: Int, name: String) =
        ProLayer("", name = name, kind = ProLayerKind.ADJUSTMENT, effect = ProPixelEffect.INVERT, layerId = id(number))

    private fun openNamed(work: Work, name: String, expected: ProDocument) {
        option("Open project…")
        touch(name, scroll = true)
        rule.waitUntil(18_000) { work.document.value == expected }
    }

    private fun canvasPixel(x: Float, y: Float): Int {
        val pixels = canvas.captureToImage().toPixelMap()
        val edge = minOf(pixels.width, pixels.height).toFloat()
        val column = (pixels.width / 2f + (x - .5f) * edge).toInt().coerceIn(0, pixels.width - 1)
        val row = (pixels.height / 2f + (y - .5f) * edge).toInt().coerceIn(0, pixels.height - 1)
        return pixels[column, row].toArgb()
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun history(label: String) = rule.onNodeWithContentDescription(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String, scroll: Boolean = true) {
        val node = rule.onNodeWithTag(value)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(value: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(value, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) = rule.waitUntil(18_000) {
        rule.onAllNodesWithText(value, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                work.outputPickers++
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(requireNotNull(work.output)))
            }
        }
    }

    private fun id(number: Int) = "92000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
