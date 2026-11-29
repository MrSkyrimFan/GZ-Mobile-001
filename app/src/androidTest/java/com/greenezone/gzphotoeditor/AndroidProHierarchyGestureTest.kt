package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProHierarchyGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val blue: Uri, val red: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var singlePickers = 0
        var multiplePickers = 0
        var destinations = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val group get() = requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
    }

    @Test fun groupsAdjacentPhotosAndPersistsOpacityLockAndUngroupHistory() = withWork { work, owned ->
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
        waitForEditableCanvas()
        val start = snapshot(work)
        assertEquals(listOf(work.blue.toString(), work.red.toString()), start.document.layers.map { it.uri })
        val ids = start.document.layers.map { requireNotNull(it.layerId) }

        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsOn()
        tapTag("pro-layer-0")
        rule.onNodeWithTag("pro-layer-0").assertIsOn()
        assertEquals(start.document, snapshot(work).document)
        assertEquals(start.session.history, snapshot(work).session.history)
        tapTag("pro-group-create")
        waitForGroup(work) { it.name == "Group" }
        val created = snapshot(work)
        val groupId = created.group.id
        assertEquals(ids, requireNotNull(created.document.layerTree).paintOrder)
        assertEquals(ids, created.group.children.map { it.id })
        assertEquals(start.document.layers, created.document.layers)
        assertEquals(1f, created.group.opacity, 0f)
        assertCheckpoint(start, created)
        rule.onNodeWithTag("pro-group-$groupId").performScrollTo().assertIsSelected()

        tapTag("pro-group-opacity")
        waitForGroup(work) { it.opacity in 0.45f..0.55f }
        val opacity = snapshot(work)
        assertTrue("Physical midpoint must commit a half-opacity group", opacity.group.opacity in 0.45f..0.55f)
        assertEquals(created.document.layers, opacity.document.layers)
        assertCheckpoint(created, opacity)

        tapTag("pro-group-rename")
        rule.onNode(hasText("Rename group", substring = false) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        val nameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        nameField.performTextClearance()
        nameField.performTextInput("Quiet stack")
        tapDialogSave()
        waitForGroup(work) { it.name == "Quiet stack" }
        val renamed = snapshot(work)
        assertEquals(groupId, renamed.group.id)
        assertEquals(opacity.group.opacity, renamed.group.opacity, 0f)
        assertCheckpoint(opacity, renamed)

        tapTag("pro-group-lock")
        waitForGroup(work) { it.locked }
        val locked = snapshot(work)
        assertCheckpoint(renamed, locked)
        assertTrue(ids.none(requireNotNull(locked.document.layerTree)::canEdit))
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        rule.onNode(hasText("Locked by group", substring = true) and hasAnyAncestor(hasTestTag("pro-layer-1")),
            useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val hidden = rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
            .assertIsDisplayed().assertIsNotEnabled()
        hidden.performTouchInput { click(center) }
        val afterLockedAttempt = snapshot(work)
        assertEquals(locked.document, afterLockedAttempt.document)
        assertEquals(locked.session.history, afterLockedAttempt.session.history)
        assertEquals(locked.session.contentRevision, afterLockedAttempt.session.contentRevision)

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(locked.document, saved.content.document)
        assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
        val alpha = (locked.group.opacity * 255).roundToInt()
        val beforeOpen = exportPng(work, owned, chooseFormat = true)
        assertAllPixels(Color.argb(alpha, 255, 0, 0), beforeOpen)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertEquals(locked.group, snapshot(work).group)
        assertArrayEquals(beforeOpen, exportPng(work, owned, chooseFormat = true))

        rule.openProTool("Layers")
        tapTag("pro-group-$groupId")
        tapTag("pro-group-lock")
        waitForGroup(work) { !it.locked }
        val unlocked = snapshot(work)
        assertEquals(groupId, unlocked.group.id)
        tapTag("pro-group-ungroup")
        rule.waitUntil(15_000) {
            val tree = work.document.value.layerTree
            tree == null || tree.roots.none { it is ProLayerNode.Group }
        }
        val ungrouped = snapshot(work)
        assertEquals(unlocked.document.layers, ungrouped.document.layers)
        assertCheckpoint(unlocked, ungrouped)
        rule.onAllNodesWithTag("pro-group-$groupId").assertCountEquals(0)
        assertAllPixels(Color.RED, exportPng(work, owned, chooseFormat = false))

        rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == unlocked.document }
        val undone = snapshot(work)
        assertEquals(unlocked.group, undone.group)
        assertEquals(unlocked.session.history.undo, undone.session.history.undo)
        assertEquals(listOf(ungrouped.document), undone.session.history.redo.map { it.document })
        assertArrayEquals(beforeOpen, exportPng(work, owned, chooseFormat = false))

        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))
        rule.runOnIdle {
            assertEquals(1, work.singlePickers)
            assertEquals(1, work.multiplePickers)
            assertEquals(4, work.destinations)
        }
    }

    @Test fun actualClipAndIndividualLockKeepTheBaseEdgeAndOneHistoryPerAction() =
        withWork(bluePixel = Color.argb(128, 0, 0, 255)) { work, owned ->
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tapText("+ Add layer", scroll = true)
            tapText("Add Photo", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
            waitForEditableCanvas()
            tapTag("pro-layer-1")
            val original = snapshot(work)
            val lowerId = requireNotNull(original.document.layers.first().layerId)
            val upperId = requireNotNull(original.document.layers.last().layerId)
            fun upper() = work.document.value.layerTree?.node(upperId) as? ProLayerNode.Layer

            tapTag("pro-layer-clip")
            rule.waitUntil(15_000) { upper()?.clippingBase == lowerId }
            val clipped = snapshot(work)
            assertCheckpoint(original, clipped)
            assertEquals(original.document.layers, clipped.document.layers)
            assertAllPixels(Color.argb(128, 255, 0, 0), exportPng(work, owned, chooseFormat = true))

            tapTag("pro-layer-lock")
            rule.waitUntil(15_000) { upper()?.locked == true }
            val locked = snapshot(work)
            assertCheckpoint(clipped, locked)
            val release = rule.onNodeWithTag("pro-layer-clip").performScrollTo()
                .assertIsDisplayed().assertIsNotEnabled()
            release.performTouchInput { click(center) }
            assertEquals(locked.document, snapshot(work).document)
            assertEquals(locked.session.history, snapshot(work).session.history)

            tapTag("pro-layer-lock")
            rule.waitUntil(15_000) { upper()?.locked == false }
            val unlocked = snapshot(work)
            assertCheckpoint(locked, unlocked)
            tapTag("pro-layer-clip")
            rule.waitUntil(15_000) { upper() != null && upper()?.clippingBase == null }
            val released = snapshot(work)
            assertCheckpoint(unlocked, released)
            assertEquals(original.document.layers, released.document.layers)
            assertAllPixels(Color.RED, exportPng(work, owned, chooseFormat = false))
        }

    @Test fun groupMaskPaintsThroughTheCanvasAndPersistsIndependentExportPixels() = withWork { work, owned ->
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
        waitForEditableCanvas()
        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        tapTag("pro-layer-0")
        tapTag("pro-group-create")
        waitForGroup(work) { it.name == "Group" }
        val before = snapshot(work)

        rule.openProTool("Mask")
        tapTag("pro-group-mask-create")
        waitForGroup(work) { it.mask != null }
        val created = snapshot(work)
        assertCheckpoint(before, created)
        tapTag("pro-group-mask-paint")
        rule.onNodeWithTag("pro-canvas").performTouchInput {
            val distance = minOf(width, height) * .20f
            swipe(center.copy(x = center.x - distance), center.copy(x = center.x + distance), 350)
        }
        waitForGroup(work) { it.mask?.coverage?.strokes?.size == 1 }
        val painted = snapshot(work)
        assertCheckpoint(created, painted)
        assertEquals(created.document.layers, painted.document.layers)
        assertEquals(created.group.mask?.id, painted.group.mask?.id)

        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(0, Color.alpha(pixels[32 * 64 + 32]))
        assertEquals(Color.RED, pixels[9 * 64 + 32])
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(painted.document, saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == painted.document }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
    }

    @Test fun subjectGuidesBecomeAnEditableMaskAndSurviveNativeSaveAndExport() =
        withWork(splitPhoto = true) { work, owned ->
            val sourceBytes = bytes(work.blue)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
            waitForEditableCanvas()
            rule.openProTool("Subject")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-subject-keep") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tapTag("pro-subject-keep")
            fun guide(fraction: Float) {
                rule.onNodeWithTag("pro-canvas").performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center.copy(x = center.x + edge * fraction))
                }
            }
            guide(-.25f)
            tapTag("pro-subject-remove")
            guide(.25f)
            tapTag("pro-subject-run")
            rule.waitUntil(20_000) {
                rule.onAllNodes(hasTestTag("pro-subject-apply") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val before = snapshot(work)
            assertNull(before.document.layers.single().paintedMask)
            tapTag("pro-subject-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.singleOrNull()?.paintedMask?.subject != null
            }
            val applied = snapshot(work)
            val appliedMask = requireNotNull(applied.document.layers.single().paintedMask)
            val matte = requireNotNull(appliedMask.subject)
            assertEquals(2, matte.guidance.hints.size)
            assertTrue(appliedMask.coverage.strokes.isEmpty())
            assertEquals(before.document.layers.single().layerId, appliedMask.layerId)
            assertCheckpoint(before, applied)
            assertArrayEquals(sourceBytes, bytes(work.blue))
            val pixels = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.BLUE, pixels[32 * 64 + 16])
            assertEquals(0, Color.alpha(pixels[32 * 64 + 48]))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            tapDialogSave()
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(applied.document, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == applied.document }
            waitForEditableCanvas()
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        }

    @Test fun orderedEffectsChangeActualExportPixelsAndRetainStableInstances() =
        withWork(bluePixel = Color.rgb(140, 140, 140)) { work, owned ->
            val original = bytes(work.blue)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
            waitForEditableCanvas()
            rule.openProTool("Effects")
            tapTag("pro-ordered-effects-open")
            tapTag("pro-effects-add")
            tapTag("pro-effects-add-invert")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 1 }
            val first = snapshot(work).document.layers.single().effectStack!!.effects.single()
            tapTag("pro-effects-add")
            tapTag("pro-effects-add-threshold")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 2 }
            val beforeAmount = snapshot(work)
            val second = beforeAmount.document.layers.single().effectStack!!.effects.last()
            assertEquals(first.id, beforeAmount.document.layers.single().effectStack!!.effects.first().id)
            rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsEnabled().performTouchInput {
                click(center.copy(x = width * .75f))
            }
            rule.waitUntil(15_000) {
                val stack = work.document.value.layers.single().effectStack
                val value = stack?.effects?.lastOrNull()?.amount
                value != null && value in .65f.. .85f
            }
            val amount = snapshot(work)
            assertCheckpoint(beforeAmount, amount)
            assertAllPixels(Color.BLACK, exportPng(work, owned, chooseFormat = true))

            tapTag("pro-effects-move-up")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.map { it.id } == listOf(second.id, first.id)
            }
            val moved = snapshot(work)
            assertCheckpoint(amount, moved)
            assertAllPixels(Color.WHITE, exportPng(work, owned, chooseFormat = false))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            tapDialogSave()
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(moved.document, saved.content.document)
            assertArrayEquals(original, bytes(work.blue))
        }

    @Test fun explicitCanvasSavesReopensAndExportsBeforeAddingAnyLayer() = withWork { work, owned ->
        val source = bytes(work.blue)
        option("New Canvas")
        rule.waitUntil(15_000) { work.document.value.canvasSize != null }
        assertTrue(snapshot(work).document.layers.isEmpty())
        rule.openProTool("Canvas")
        tapTag("pro-blank-canvas-size")
        rule.onNodeWithTag("pro-canvas-width").performTextReplacement("80")
        rule.onNodeWithTag("pro-canvas-height").performTextReplacement("40")
        tapText("Apply canvas size")
        rule.waitUntil(15_000) {
            work.document.value.canvasSize == com.greenezone.gzphotoeditor.editor.ProPixelSize(80, 40)
        }
        tapText("Transparent", scroll = true)
        rule.waitUntil(15_000) {
            work.document.value.background == com.greenezone.gzphotoeditor.editor.ProBackground.TRANSPARENT
        }
        val document = snapshot(work).document
        assertTrue(document.layers.isEmpty())
        val v16 = org.json.JSONObject(ProStore.encode(document))
        assertEquals(16, v16.getInt("version"))
        assertEquals(document, ProStore.decode(v16.toString()))
        val bad = org.json.JSONObject(v16.toString())
        bad.getJSONObject("canvasSize").put("width", 0)
        assertNull(ProStore.decode(bad.toString()))

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(document, saved.content.document)
        val pixels = exportPng(work, owned, chooseFormat = true, expectedWidth = 80, expectedHeight = 40)
        assertArrayEquals(IntArray(80 * 40), pixels)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == document }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedWidth = 80, expectedHeight = 40))
        assertArrayEquals(source, bytes(work.blue))
    }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertTrue(after.session.history.redo.isEmpty())
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun waitForGroup(work: Work, predicate: (ProLayerNode.Group) -> Boolean) {
        rule.waitUntil(15_000) {
            val group = work.document.value.layerTree?.roots?.singleOrNull() as? ProLayerNode.Group
            group != null && predicate(group)
        }
    }

    private fun waitForEditableCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapDialogSave() {
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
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

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, expectedWidth: Int = 64, expectedHeight: Int = 64
    ): IntArray {
        val uri = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = uri }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(uri)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported $expectedWidth × $expectedHeight.", substring = true)
        val image = requireNotNull(resolver.openInputStream(uri)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(expectedWidth, image.width)
            assertEquals(expectedHeight, image.height)
            return IntArray(image.width * image.height).also {
                image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
            }
        } finally {
            image.recycle()
        }
    }

    private fun assertAllPixels(expected: Int, actual: IntArray) {
        assertArrayEquals(IntArray(64 * 64) { expected }, actual)
    }

    private fun withWork(
        bluePixel: Int = Color.BLUE, splitPhoto: Boolean = false, test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-group-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val blue = photo("blue", bluePixel, if (splitPhoto) Color.RED else null).also { owned += it }
            val red = photo("red", Color.RED).also { owned += it }
            val current = Work(context, blue, red, "Groups " + System.nanoTime().toString().takeLast(12))
            val picker = picker(current)
            fixture = current
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = current.document.value, onDocument = { current.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = current.session.value, onSession = { current.session.value = it }
                            )
                        }
                    }
                }
            }
            test(current, owned)
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun photo(role: String, pixel: Int, secondPixel: Int? = null): Uri = media(role) { out ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(pixel)
            if (secondPixel != null) {
                val paint = android.graphics.Paint().apply { color = secondPixel }
                android.graphics.Canvas(bitmap).drawRect(32f, 0f, 64f, 64f, paint)
            }
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        } finally {
            bitmap.recycle()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-hierarchy-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (problem: Throwable) {
            resolver.delete(uri, null, null)
            throw problem
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val result = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.singlePickers++
                        Intent().setData(work.blue)
                    }
                    is ActivityResultContracts.PickMultipleVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.multiplePickers++
                        Intent().apply { clipData = ClipData.newRawUri("Photo", work.red) }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.destinations++
                        Intent().setData(requireNotNull(work.output))
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, result)
            }
        }
    }

    private companion object {
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
