package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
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
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCubicStrokeGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val size = ProPixelSize(128, 128)
    private val ink = 0xffff2996.toInt()

    @Test
    fun actualStrokeEditsCapJoinAndDashGeometryThenReopensToEditPhase() {
        val activity = rule.activity
        val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-cubic-stroke-").toFile()
        val files = File(directory, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = directory
        }
        val initial = document()
        val sourcePath = requireNotNull(initial.layers.single().cubicPath)
        val live = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val named = "Cubic strokes " + System.nanoTime().toString().takeLast(8)
        var ownedOutput: Uri? = null
        var composed = false
        try {
            val output = output().also { ownedOutput = it }
            val picker = destination(output)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            val originalPixels = render(context, initial)
            assertEquals(0, originalPixels.at(13, 32))
            assertEquals(ink, originalPixels.at(99, 29))
            val legacy = ProStore.encode(initial)
            assertEquals(18, JSONObject(legacy).getInt("version"))
            assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
            rule.openProTool("Shapes")

            tap("pro-cubic-stroke-style")
            rule.onNodeWithTag("pro-cubic-stroke-preview").assertExists()
            progress("pro-cubic-stroke-width", 12f)
            tap("pro-cubic-stroke-cancel")
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertTrue(session.value.history.undo.isEmpty())
            }

            tap("pro-cubic-stroke-style")
            choice("join", "round")
            val replacement = initial.copy(background = ProBackground.BLACK)
            rule.runOnIdle { live.value = replacement }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("pro-cubic-stroke-panel").fetchSemanticsNodes().isEmpty() &&
                    rule.onAllNodesWithTag("pro-cubic-stroke-style").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle {
                assertEquals(replacement, live.value)
                assertTrue(session.value.history.undo.isEmpty())
                live.value = initial
            }

            tap("pro-cubic-stroke-style")
            choice("cap", "round")
            choice("join", "bevel")
            tap("pro-cubic-stroke-apply")
            rule.waitUntil(15_000) { live.value.layers.single().cubicPath?.style?.stroke?.join == ProVectorJoin.BEVEL }
            val solid = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                live.value
            }
            val solidPath = requireNotNull(solid.layers.single().cubicPath)
            assertEquals(sourcePath.contours, solidPath.contours)
            assertEquals(sourcePath.id, solidPath.id)
            assertEquals(sourcePath.layerId, solidPath.layerId)
            assertEquals(ProVectorStroke(ink, 8.0, ProVectorCap.ROUND, ProVectorJoin.BEVEL), solidPath.style.stroke)
            val solidPixels = render(context, solid)
            assertEquals(ink, solidPixels.at(13, 32))
            assertEquals(0, solidPixels.at(99, 29))
            assertEquals(ink, solidPixels.at(96, 31))

            tap("pro-cubic-stroke-style")
            tap("pro-cubic-stroke-dashed")
            progress("pro-cubic-stroke-dash-1", 36f)
            progress("pro-cubic-stroke-gap-1", 12f)
            tap("pro-cubic-stroke-apply")
            val pattern = ProVectorDash(listOf(36.0, 12.0))
            rule.waitUntil(15_000) { live.value.layers.single().cubicPath?.style?.stroke?.dash == pattern }
            val dashed = rule.runOnIdle {
                assertEquals(2, session.value.history.undo.size)
                live.value
            }
            history("Undo")
            rule.waitUntil(15_000) { live.value == solid }
            history("Redo")
            rule.waitUntil(15_000) { live.value == dashed }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 128 × 128.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val bitmap = requireNotNull(activity.contentResolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try {
                val png = pixels(bitmap)
                assertArrayEquals(render(context, dashed), png)
                assertEquals(ink, png.at(13, 32))
                assertEquals(ink, png.at(47, 32))
                assertEquals(0, png.at(58, 32))
                assertEquals(ink, png.at(66, 32))
            } finally { bitmap.recycle() }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(dashed, saved.content.document)
            assertEquals(18, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(named, scroll = true)
            rule.waitUntil(15_000) { live.value == dashed && session.value.saveTarget.savedRef == saved.project }
            rule.openProTool("Shapes")
            tap("pro-cubic-stroke-style")
            val previousUndo = rule.runOnIdle { session.value.history.undo.size }
            progress("pro-cubic-stroke-phase", 6f)
            tap("pro-cubic-stroke-apply")
            val offset = ProVectorDash(listOf(36.0, 12.0), 6.0)
            rule.waitUntil(15_000) { live.value.layers.single().cubicPath?.style?.stroke?.dash == offset }
            val shifted = rule.runOnIdle {
                assertEquals(previousUndo + 1, session.value.history.undo.size)
                live.value
            }
            val shiftedPath = requireNotNull(shifted.layers.single().cubicPath)
            assertEquals(sourcePath.contours, shiftedPath.contours)
            val shiftedPixels = render(context, shifted)
            assertEquals(0, shiftedPixels.at(52, 32))
            assertEquals(ink, shiftedPixels.at(58, 32))
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, named)
            ownedOutput?.let { activity.contentResolver.delete(it, null, null) }
            directory.deleteRecursively()
        }
    }

    @Test
    fun actualStrokeAuthorsAndRemovesDashPairsAndReopensTheCadence() {
        val activity = rule.activity
        val parent = File(activity.filesDir, "collage-package-sources-v1")
        check(parent.mkdirs() || parent.isDirectory)
        val directory = Files.createTempDirectory(parent.toPath(), "stroke-dash-pairs-").toFile()
        val files = File(directory, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = directory
        }
        val pngFile = File.createTempFile("gz-dash-pairs-", ".png", directory)
        pngFile.writeBytes(byteArrayOf(18, 28, 38))
        val output = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", pngFile)
        val picker = destination(output)
        val initial = document()
        val source = requireNotNull(initial.layers.single().cubicPath)
        val live = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val named = "Dash pairs " + System.nanoTime().toString().takeLast(8)
        var composed = false
        try {
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            val add = "pro-cubic-stroke-add-dash-pair"
            val remove = "pro-cubic-stroke-remove-dash-pair"
            fun currentDash() = live.value.layers.singleOrNull()?.cubicPath?.style?.stroke?.dash

            rule.openProTool("Shapes")
            tap("pro-cubic-stroke-style")
            tap("pro-cubic-stroke-dashed")
            rule.onNodeWithTag(remove).performScrollTo().assertIsNotEnabled()
            repeat(3) { tap(add) }
            rule.onNodeWithTag("pro-cubic-stroke-gap-4").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag(add).performScrollTo().assertIsNotEnabled()
            tap(remove)
            rule.onNodeWithTag("pro-cubic-stroke-gap-4").assertDoesNotExist()
            tap("pro-cubic-stroke-cancel")
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertTrue(session.value.history.undo.isEmpty())
            }

            tap("pro-cubic-stroke-style")
            tap("pro-cubic-stroke-dashed")
            tap(add)
            progress("pro-cubic-stroke-dash-1", 22f)
            progress("pro-cubic-stroke-gap-1", 10f)
            progress("pro-cubic-stroke-dash-2", 8f)
            progress("pro-cubic-stroke-gap-2", 18f)
            tap("pro-cubic-stroke-apply")
            val pattern = ProVectorDash(listOf(22.0, 10.0, 8.0, 18.0))
            rule.waitUntil(15_000) { currentDash() == pattern }
            val authored = rule.runOnIdle {
                val path = requireNotNull(live.value.layers.single().cubicPath)
                val stroke = requireNotNull(source.style.stroke).copy(dash = pattern)
                assertEquals(source.withStyle(source.style.copy(stroke = stroke)), path)
                assertEquals(1, session.value.history.undo.size)
                live.value
            }
            val wire = ProStore.encode(authored)
            assertEquals(18, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            history("Undo")
            rule.waitUntil(15_000) { live.value == initial }
            history("Redo")
            rule.waitUntil(15_000) { live.value == authored }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(named)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == named }
            val saved = requireNotNull(ProStore.loadNamed(context, named))
            assertEquals(authored, saved.content.document)
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(named, scroll = true)
            rule.waitUntil(15_000) { live.value == authored && session.value.saveTarget.savedRef == saved.project }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            val end = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
            val journal = PendingExportJournal(context.filesDir)
            rule.waitUntil(15_000) {
                pngFile.readBytes().takeLast(end.size) == end && journal.read(ExportWorkspace.PRO) == null
            }
            waitText("Exported 128 × 128.", substring = true)
            val bitmap = requireNotNull(activity.contentResolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
            try {
                val png = pixels(bitmap)
                // The horizontal stroke begins at x=16. On intervals are [16,38), [48,56), and [74,96).
                for (x in listOf(28, 52, 84)) assertEquals("Missing dash at x=$x", ink, png.at(x, 32))
                for (x in listOf(10, 43, 63)) assertEquals("Unexpected ink at x=$x", 0, png.at(x, 32))
            } finally {
                bitmap.recycle()
            }

            rule.openProTool("Shapes")
            tap("pro-cubic-stroke-style")
            rule.onNodeWithTag("pro-cubic-stroke-dash-2").performScrollTo().assertIsDisplayed()
            progress("pro-cubic-stroke-phase", 45f)
            tap(remove)
            rule.onNodeWithTag(remove).performScrollTo().assertIsNotEnabled()
            rule.onNodeWithTag("pro-cubic-stroke-dash-2").assertDoesNotExist()
            val beforeRemoval = rule.runOnIdle { session.value.history.undo.size }
            tap("pro-cubic-stroke-apply")
            rule.waitUntil(15_000) { currentDash() == ProVectorDash(listOf(22.0, 10.0), 13.0) }
            rule.runOnIdle { assertEquals(beforeRemoval + 1, session.value.history.undo.size) }
            history("Undo")
            rule.waitUntil(15_000) { live.value == authored }
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, named)
            check(directory.deleteRecursively())
        }
    }

    private fun document(): ProDocument {
        val layer = id(1)
        val contour = ProCubicContour(id(3), false, listOf(
            ProCubicNode(id(4), ProGeometryPoint(.125, .25)),
            ProCubicNode(id(5), ProGeometryPoint(.75, .25)),
            ProCubicNode(id(6), ProGeometryPoint(.75, .75))
        ))
        val path = ProCubicPath(id(2), layer, size, listOf(contour),
            ProVectorStyle(stroke = ProVectorStroke(ink, 8.0)))
        val shape = ProLayer("", name = "Corner", scale = (1.0 / .65).toFloat(),
            kind = ProLayerKind.SHAPE, layerId = layer, cubicPath = path)
        return ProDocument(listOf(shape), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun IntArray.at(x: Int, y: Int): Int = this[y * this@AndroidProCubicStrokeGestureTest.size.width + x]

    private fun pixels(bitmap: Bitmap): IntArray =
        IntArray(size.pixelCount.toInt()).also {
            assertEquals(size.width, bitmap.width)
            assertEquals(size.height, bitmap.height)
            bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
        }

    private fun render(context: Context, document: ProDocument): IntArray {
        val bitmap = ProRaster.renderOutput(context, document, size, preview = false)
        return try { pixels(bitmap) } finally { bitmap.recycle() }
    }

    private fun choice(group: String, choice: String) {
        rule.onNodeWithTag("pro-cubic-stroke-$group-choices").performScrollTo().assertIsDisplayed()
        val tag = "pro-cubic-stroke-$group-$choice"
        tap(tag)
        rule.onNodeWithTag(tag).assertIsSelected()
    }

    private fun progress(tag: String, value: Float) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun history(label: String) {
        rule.onNodeWithContentDescription(label, substring = false).assertIsEnabled()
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

    private fun waitText(label: String, substring: Boolean = false) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun output(): Uri {
        val resolver = rule.activity.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-cubic-style-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(byteArrayOf(18, 28, 38)) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun destination(uri: Uri) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private fun id(value: Int): String = "c7150000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
