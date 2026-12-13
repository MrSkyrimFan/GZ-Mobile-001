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
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.min

/** Real controls, pointer input, document history, named stores and decoded PNGs. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularEraseInteractionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var context: Context
    private val resolver get() = context.contentResolver
    private val baseColor = Color.rgb(20, 70, 110)
    private val names = mutableListOf<String>()
    private var destination: Uri? = null
    private var observedCollage = CollageDocument()
    private var activePhotoName: String? = null
    private val limitNotice = "Erasing would exceed the drawing limit. Your drawing is unchanged."

    private fun media(label: String): Uri = requireNotNull(resolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, label + System.nanoTime() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    ))

    private fun fixture(
        initial: EditDocument = EditDocument(), collage: Boolean = false, bindCollageSources: Boolean = false,
        paintSource: (Bitmap) -> Unit = {},
        run: (String) -> Unit
    ) = RegularDngWorkspace(InstrumentationRegistry.getInstrumentation().targetContext).use { fixture ->
        val storage = fixture.storage
        context = storage
        val activityContext = object : ContextWrapper(rule.activity) {
            override fun getFilesDir() = storage.filesDir
            override fun getCacheDir() = storage.cacheDir
            override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
        }
        val source = media("gz-erase-source-")
        val output = media("gz-erase-output-")
        destination = output
        val mounted = mutableStateOf(true)
        val projectName = "Erase fixture " + System.nanoTime().toString().takeLast(10)
        names += projectName
        val parent = mutableStateOf(CollageDocument())
        var contentSet = false
        try {
            val bitmap = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(baseColor)
                paintSource(bitmap)
                resolver.openOutputStream(source, "wt")!!.use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            resolver.update(source, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
            val sourceBytes = resolver.openInputStream(source)!!.use { it.readBytes() }
            assertTrue(ProjectStore.save(context, projectName, source, initial))
            val identity = if (bindCollageSources) {
                ProMaskSourceRef(NamedProjectIdentity.version(sourceBytes), sourceBytes.size.toLong(), ProPixelSize(256, 128))
            } else null
            // Same source URI, independent editable documents and stable tile IDs.
            val neighbor = CollagePhoto(source.toString(), EditDocument(creative = CreativeDocument(
                strokes = listOf(InkStroke(listOf(BrushPoint(.1f, .75f), BrushPoint(.9f, .75f)),
                    color = Color.YELLOW, thickness = .05f))
            )), id = "erase-neighbor", sourceIdentity = identity)
            parent.value = CollageDocument(listOf(
                CollagePhoto(source.toString(), initial, id = "erase-selected", sourceIdentity = identity), neighbor
            ), CollageLayout(template = CollageTemplate.STACKED, gap = 0f, margin = 0f,
                cornerRadius = 0f, quality = CollageQuality.STANDARD))
            observedCollage = parent.value
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        val result = when (contract) {
                            is ActivityResultContracts.PickVisualMedia -> source
                            is ActivityResultContracts.StartActivityForResult -> {
                                val intent = input as Intent
                                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                                assertEquals("image/png", intent.type)
                                output
                            }
                            else -> error("Unexpected picker contract")
                        }
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
                    }
                }
            }
            rule.setContent {
                CompositionLocalProvider(LocalContext provides activityContext, LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        if (mounted.value) {
                            if (collage) CollageWorkspaceScreen(parent.value, {
                                parent.value = it
                                observedCollage = it
                            }, {}) else PhotoEditorScreen()
                        }
                    }
                }
            }
            contentSet = true
            if (collage) {
                waitForCollage()
                editSelectedTile()
            } else {
                val options = rule.onNodeWithTag("workspace-options", useUnmergedTree = true)
                rule.waitUntil(15_000) { options.isDisplayed() }
                command("New Photo")
                waitForPhoto()
                reopenPhoto(projectName)
            }
            run(projectName)
            assertArrayEquals("Editing changed the source file", sourceBytes,
                resolver.openInputStream(source)!!.use { it.readBytes() })
        } finally {
            if (contentSet) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            names.forEach { ProjectStore.delete(context, it); CollageStore.delete(context, it) }
            val journal = PendingExportJournal(context.filesDir)
            listOf(ExportWorkspace.PHOTO, ExportWorkspace.COLLAGE).forEach { workspace ->
                journal.read(workspace)?.let(journal::discard)
            }
            resolver.delete(source, null, null)
            resolver.delete(output, null, null)
        }
    }

    private fun photoTools() = rule.onNodeWithTag("photo-tools", useUnmergedTree = true)

    private fun waitForPhoto() = rule.waitUntil(15_000) { photoTools().isDisplayed() }

    private fun waitForCollage() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
    }

    private fun canvas() = rule.onNodeWithContentDescription(
        "Photo editing canvas. Tap to hide or show tools."
    )

    private fun ensureToolsVisible() {
        if (!photoTools().isDisplayed()) canvas().performClick()
        photoTools().assertIsDisplayed()
    }

    private fun command(label: String) {
        rule.onNodeWithTag("workspace-options", useUnmergedTree = true)
            .assertIsDisplayed().assertIsEnabled().performClick()
        rule.onNodeWithText(label, substring = false).performClick()
    }

    private fun tab(name: String) {
        ensureToolsVisible()
        val title = hasText(name)
        photoTools().performScrollToNode(title)
        rule.onNode(hasClickAction() and hasAnyAncestor(hasTestTag("photo-tools")) and hasAnyDescendant(title),
            useUnmergedTree = true).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun ink(erase: Boolean, thickness: Float = .05f) {
        tab("Draw")
        rule.onNodeWithText(if (erase) "Eraser" else "Brush", substring = false).performClick()
        rule.onNodeWithContentDescription("Adjust Brush thickness")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(thickness) }
        canvas().performClick()
        photoTools().assertDoesNotExist()
    }

    private data class Fitted(val left: Float, val top: Float, val width: Float, val height: Float) {
        fun at(x: Float, y: Float) = Offset(left + width * x, top + height * y)
    }

    private fun fitted(node: SemanticsNodeInteraction): Fitted {
        val size = node.fetchSemanticsNode().size
        val scale = min(size.width / 256f, size.height / 128f)
        val width = scale * 256f
        val height = scale * 128f
        return Fitted((size.width - width) / 2f, (size.height - height) / 2f, width, height)
    }

    private fun savePhoto(name: String): SavedProject {
        ensureToolsVisible()
        if (activePhotoName == name) {
            command("Save project")
        } else {
            command("Save project as…")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save", substring = false).performClick()
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Save editable project").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Processing…", substring = false).fetchSemanticsNodes().isEmpty()
        }
        activePhotoName = name
        return ProjectStore.load(context).single { it.name == name }
    }

    private fun reopenPhoto(name: String) {
        ensureToolsVisible()
        command("Open project…")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(name, substring = false).performClick()
        rule.onNodeWithText("Open project", substring = false).performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Project restored").fetchSemanticsNodes().isNotEmpty()
        }
        activePhotoName = name
    }

    private fun exportPng(collage: Boolean = false, inspect: (Bitmap) -> Unit) {
        command("Export image…")
        if (rule.onAllNodesWithText("JPEG · JPG", substring = true).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText("JPEG · JPG", substring = true).performClick()
            rule.onNodeWithText("PNG · Lossless", substring = false).performClick()
        }
        rule.onNodeWithText("Save PNG", substring = false).performClick()
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText(if (collage) "Collage saved" else "Saved ", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val output = resolver.openInputStream(requireNotNull(destination))!!.use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        try { inspect(output) } finally { output.recycle() }
    }

    private fun capacityDocument(count: Int): EditDocument {
        val strokes = mutableListOf<InkStroke>()
        for (y in listOf(.28f, .45f)) {
            strokes += InkStroke(listOf(BrushPoint(.15f, y), BrushPoint(.35f, y), BrushPoint(.55f, y)),
                color = Color.WHITE, thickness = .04f)
        }
        repeat(count - 3) { index ->
            val y = .80f + index * .0005f
            strokes += InkStroke(listOf(BrushPoint(.05f, y), BrushPoint(.08f, y)),
                color = Color.GREEN, thickness = .002f)
        }
        strokes += InkStroke(listOf(BrushPoint(.7f, .68f), BrushPoint(.9f, .68f)),
            color = Color.RED, thickness = .06f)
        return EditDocument(creative = CreativeDocument(strokes = strokes))
    }

    private fun assertCapacityPixels(bitmap: Bitmap) {
        assertEquals(256, bitmap.width)
        assertEquals(128, bitmap.height)
        assertEquals("Rejected erase changed the first stroke", Color.WHITE, bitmap.getPixel(90, 36))
        assertEquals("Unrelated last stroke was omitted", Color.RED, bitmap.getPixel(205, 87))
    }

    @Test fun firstEraseAtCapacityKeepsUntouchedLastStrokeHistoryReopenAndPng() {
        val original = capacityDocument(160)
        fixture(original) { name ->
            ink(erase = true, thickness = .04f)
            val target = canvas()
            val image = fitted(target)
            target.performTouchInput {
                down(image.at(.35f, .28f))
                moveTo(image.at(.39f, .30f))
                up()
            }
            rule.waitForIdle()
            val noticeShown = rule.onAllNodesWithText(limitNotice).fetchSemanticsNodes().isNotEmpty()
            ensureToolsVisible()
            val saved = savePhoto(name)
            assertEquals("Erasing dropped the last unrelated stroke", original.creative.strokes.last(),
                saved.document.creative.strokes.last())
            assertEquals("A refused gesture must preserve the complete document", original, saved.document)
            assertTrue("A capacity refusal needs visible feedback", noticeShown)
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            reopenPhoto(name)
            exportPng(inspect = ::assertCapacityPixels)
        }
    }

    @Test fun laterCapacityRefusalRestoresEarlierEraseAndKeepsDirtyTextAndUndo() {
        val original = capacityDocument(159)
        fixture(original) { name ->
            tab("Text")
            rule.onNodeWithText("+ Add text").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("Keep this draft")
            rule.onNodeWithText("Apply", substring = false).performClick()
            ink(erase = true, thickness = .04f)
            val target = canvas()
            val image = fitted(target)
            target.performTouchInput {
                down(image.at(.35f, .28f))
                moveTo(image.at(.35f, .34f))
            }
            // The first split fits (159 -> 160). A later split must roll back
            // this whole gesture, rather than preserving a partially erased draft.
            rule.waitForIdle()
            target.performTouchInput { moveTo(image.at(.35f, .45f)); up() }
            rule.waitForIdle()
            val noticeShown = rule.onAllNodesWithText(limitNotice).fetchSemanticsNodes().isNotEmpty()
            ensureToolsVisible()
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithText("Unsaved changes").assertIsDisplayed()
            rule.onNodeWithText("Cancel", substring = false).performClick()
            val saved = savePhoto(name)
            assertEquals("Later overflow retained a partial erase", original.creative.strokes,
                saved.document.creative.strokes)
            assertEquals("Keep this draft", saved.document.creative.text.single().content)
            assertTrue("A later capacity refusal needs visible feedback", noticeShown)
            rule.onNodeWithContentDescription("Undo").performClick()
            assertEquals("Rejected erase inserted an Undo checkpoint", original, savePhoto(name).document)
            rule.onNodeWithContentDescription("Redo").performClick()
            assertEquals(saved.document, savePhoto(name).document)
            reopenPhoto(name)
            // Caption is central; the first stroke and last red sentinel remain clear.
            exportPng(inspect = ::assertCapacityPixels)
        }
    }

    private fun drawLongLine() {
        ink(erase = false)
        val target = canvas()
        val image = fitted(target)
        target.performTouchInput {
            down(image.at(.1f, .5f))
            for (i in 1..1000) moveTo(image.at(.1f + .8f * i / 1000f, .5f))
            up()
        }
        rule.waitForIdle()
        ensureToolsVisible()
    }

    private fun eraseLongLine(cancelGesture: Boolean = false) {
        ink(erase = true)
        val target = canvas()
        val image = fitted(target)
        target.performTouchInput {
            down(image.at(.3f, .35f))
            for (i in 1..100) moveTo(image.at(.3f, .35f + .3f * i / 100f))
            if (!cancelGesture) up()
        }
        rule.waitForIdle()
        if (cancelGesture) {
            target.performTouchInput { cancel() }
            rule.waitForIdle()
        }
        ensureToolsVisible()
    }

    private fun assertErasedPixels(bitmap: Bitmap, collage: Boolean = false) {
        val y = if (collage) bitmap.height / 4 else bitmap.height / 2
        assertEquals("The visible middle was not erased", baseColor,
            bitmap.getPixel((bitmap.width * .3f).toInt(), y))
        assertEquals("Erase removed the unrelated left section", Color.WHITE,
            bitmap.getPixel((bitmap.width * .18f).toInt(), y))
        assertEquals("Erase removed the unrelated right section", Color.WHITE,
            bitmap.getPixel((bitmap.width * .7f).toInt(), y))
    }

    private fun waitForVisibleErasedGap() {
        rule.waitUntil(15_000) {
            val node = canvas()
            val image = fitted(node)
            val bitmap = node.captureToImage().asAndroidBitmap()
            try {
                val probe = image.at(.3f, .5f)
                val left = image.at(.18f, .5f)
                val right = image.at(.7f, .5f)
                bitmap.getPixel(probe.x.toInt(), probe.y.toInt()) == baseColor &&
                    bitmap.getPixel(left.x.toInt(), left.y.toInt()) == Color.WHITE &&
                    bitmap.getPixel(right.x.toInt(), right.y.toInt()) == Color.WHITE
            } finally { bitmap.recycle() }
        }
    }

    @Test fun longRegularLineCanBeErasedUndoneReopenedAndExported() = fixture { name ->
        drawLongLine()
        val before = savePhoto(name)
        assertEquals(500, before.document.creative.strokes.single().points.size)
        eraseLongLine()
        waitForVisibleErasedGap()
        val after = savePhoto(name)
        assertNotEquals("Committed Eraser left the long stroke unchanged", before.document, after.document)
        assertTrue(after.document.creative.strokes.size in 1..160)
        assertTrue(after.document.creative.strokes.all { it.points.size <= 500 })
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(before.document, savePhoto(name).document)
        rule.onNodeWithContentDescription("Redo").performClick()
        assertEquals(after.document, savePhoto(name).document)
        reopenPhoto(name)
        exportPng { bitmap ->
            assertEquals(256, bitmap.width)
            assertEquals(128, bitmap.height)
            assertErasedPixels(bitmap)
        }
    }

    private fun editSelectedTile() {
        rule.onNode(hasText("Photos") and hasClickAction()).performClick()
        rule.onNodeWithText("Photo 1", substring = false).performClick()
        rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected"))
        rule.onNodeWithText("Edit selected", substring = false).performClick()
        waitForPhoto()
    }

    private fun finishTile() {
        ensureToolsVisible()
        rule.onNodeWithText("Done", substring = false).performClick()
        waitForCollage()
    }

    private fun saveAndReopenCollage(expected: CollageDocument) {
        val name = "Erase parent " + System.nanoTime().toString().takeLast(10)
        names += name
        command("Save project as…")
        rule.onNode(hasSetTextAction()).performTextInput(name)
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Collage project saved").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(expected, CollageStore.load(context, name))
        command("Open project…")
        rule.onNodeWithText(name, substring = false).performClick()
        rule.onNodeWithText("Open", substring = false).performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Saved collage opened").fetchSemanticsNodes().isNotEmpty()
        }
        rule.runOnIdle { assertEquals(expected, observedCollage) }
    }

    @Test fun selectedTileCapacityRefusalPreservesParentHistoryReopenAndExport() {
        fixture(capacityDocument(160), collage = true) {
            val originalParent = rule.runOnIdle { observedCollage }
            ink(erase = true, thickness = .04f)
            val target = canvas()
            val image = fitted(target)
            target.performTouchInput {
                down(image.at(.35f, .28f))
                moveTo(image.at(.39f, .30f))
                up()
            }
            rule.waitForIdle()
            val noticeShown = rule.onAllNodesWithText(limitNotice).fetchSemanticsNodes().isNotEmpty()
            finishTile()
            rule.runOnIdle {
                assertEquals("Rejected tile erase changed the selected document or its sibling",
                    originalParent, observedCollage)
            }
            assertTrue("Tile capacity refusal needs visible feedback", noticeShown)
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            saveAndReopenCollage(originalParent)
            exportPng(collage = true) { bitmap ->
                assertEquals(1600, bitmap.width)
                assertEquals(1600, bitmap.height)
                assertEquals("Rejected tile erase changed the first stroke", Color.WHITE,
                    bitmap.getPixel((bitmap.width * .35f).toInt(), (bitmap.height * .14f).toInt()))
                assertEquals("Selected tile lost its unrelated red stroke", Color.RED,
                    bitmap.getPixel((bitmap.width * .8f).toInt(), (bitmap.height * .34f).toInt()))
                assertEquals("Sibling acquired selected-tile drawing", baseColor,
                    bitmap.getPixel(bitmap.width / 2, bitmap.height * 3 / 4))
                assertEquals("Sibling's independent yellow stroke disappeared", Color.YELLOW,
                    bitmap.getPixel(bitmap.width / 2, bitmap.height * 7 / 8))
            }
        }
    }

    @Test fun selectedTileEraseAndCanceledGesturesKeepSiblingThroughParentReopenAndPng() = fixture(collage = true) {
        val originalParent = rule.runOnIdle { observedCollage }
        drawLongLine()
        finishTile()
        val healthy = rule.runOnIdle { observedCollage }
        assertEquals(originalParent.photos[1], healthy.photos[1])
        assertEquals(500, healthy.photos[0].edits.creative.strokes.single().points.size)

        editSelectedTile()
        tab("Draw")
        rule.onNodeWithText("Brush", substring = false).performClick()
        fun drawAction(label: String): SemanticsNodeInteraction {
            val action = hasText(label, substring = false) and hasClickAction()
            rule.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
            return rule.onNode(action).assertIsDisplayed().assertIsEnabled()
        }
        fun captureDrawAction(label: String): () -> Boolean {
            lateinit var captured: () -> Boolean
            drawAction(label).performSemanticsAction(SemanticsActions.OnClick) { captured = it }
            return captured
        }
        val staleRemoval = captureDrawAction("Remove last stroke")
        val staleClear = captureDrawAction("Clear drawing")
        val drawCanvas = canvas()
        val drawImage = fitted(drawCanvas)
        drawCanvas.performTouchInput {
            down(drawImage.at(.55f, .2f))
            moveTo(drawImage.at(.76f, .2f))
            up()
        }
        rule.waitForIdle()
        rule.runOnIdle {
            staleRemoval()
            staleClear()
        }
        drawAction("Remove last stroke").performClick()
        finishTile()
        rule.runOnIdle { assertEquals("A held Draw action changed the acknowledged tile", healthy, observedCollage) }

        editSelectedTile()
        ink(erase = false)
        val target = canvas()
        val image = fitted(target)
        target.performTouchInput { down(image.at(.6f, .2f)); moveTo(image.at(.8f, .2f)) }
        rule.waitForIdle()
        target.performTouchInput { cancel() }
        rule.waitForIdle()
        ensureToolsVisible()
        eraseLongLine(cancelGesture = true)
        finishTile()
        rule.runOnIdle { assertEquals("Tile cancellation changed the parent", healthy, observedCollage) }
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { assertEquals("Canceled tile gesture inserted parent history", originalParent, observedCollage) }
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.runOnIdle { assertEquals(healthy, observedCollage) }

        editSelectedTile()
        eraseLongLine()
        waitForVisibleErasedGap()
        finishTile()
        val erased = rule.runOnIdle { observedCollage }
        assertEquals(healthy.photos[1], erased.photos[1])
        assertEquals("erase-selected", erased.photos[0].id)
        assertNotEquals(healthy.photos[0].edits, erased.photos[0].edits)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle { assertEquals(healthy, observedCollage) }
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.runOnIdle { assertEquals(erased, observedCollage) }

        saveAndReopenCollage(erased)
        exportPng(collage = true) { bitmap ->
            assertEquals(1600, bitmap.width)
            assertEquals(1600, bitmap.height)
            assertErasedPixels(bitmap, collage = true)
            assertEquals("Duplicate-source neighbor acquired the selected tile's stroke", baseColor,
                bitmap.getPixel(bitmap.width / 2, bitmap.height * 3 / 4))
            assertEquals("Neighbor's independent yellow line disappeared", Color.YELLOW,
                bitmap.getPixel(bitmap.width / 2, bitmap.height * 7 / 8))
        }
    }

    @Test fun selectedTileMoveKeepsTheStrokeShapeHistoryAndNamedPng() {
        val original = InkStroke(
            listOf(BrushPoint(.15f, .35f), BrushPoint(.5f, .35f), BrushPoint(.85f, .35f)),
            color = Color.WHITE, thickness = .04f
        )
        val unrelated = InkStroke(listOf(BrushPoint(.15f, .2f), BrushPoint(.85f, .2f)),
            color = Color.RED, thickness = .04f)
        val drawing = EditDocument(creative = CreativeDocument(strokes = listOf(original, unrelated)))
        fixture(initial = drawing, collage = true) {
            val before = rule.runOnIdle { observedCollage }
            fun moveStroke(cancelGesture: Boolean) {
                tab("Draw")
                val action = hasText("Move stroke", substring = false) and hasClickAction()
                rule.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
                rule.onNode(action).assertIsDisplayed().assertIsEnabled().performClick()
                rule.onNodeWithText("Touch a stroke and drag it to move.", substring = false).assertIsDisplayed()
                val target = canvas()
                val image = fitted(target)
                fun waitForPosition(translated: Boolean) {
                    rule.waitUntil(15_000) {
                        val drawn = target.captureToImage().asAndroidBitmap()
                        try {
                            val before = image.at(.5f, .35f)
                            val after = image.at(.5f, .6f)
                            drawn.getPixel(before.x.toInt(), before.y.toInt()) ==
                                (if (translated) baseColor else Color.WHITE) &&
                                drawn.getPixel(after.x.toInt(), after.y.toInt()) ==
                                (if (translated) Color.WHITE else baseColor)
                        } finally {
                            drawn.recycle()
                        }
                    }
                }
                target.performTouchInput {
                    down(image.at(.5f, .35f))
                    moveTo(image.at(.5f, .6f))
                }
                waitForPosition(translated = true)
                target.performTouchInput { if (cancelGesture) cancel() else up() }
                if (cancelGesture) waitForPosition(translated = false)
                finishTile()
            }

            moveStroke(cancelGesture = true)
            rule.runOnIdle { assertEquals(before, observedCollage) }
            editSelectedTile()
            moveStroke(cancelGesture = false)
            val after = rule.runOnIdle { observedCollage }
            assertEquals(before.photos[1], after.photos[1])
            assertEquals(before.photos[0].id, after.photos[0].id)
            assertEquals(before.photos[0].uri, after.photos[0].uri)
            val strokes = after.photos[0].edits.creative.strokes
            assertEquals(2, strokes.size)
            val translated = strokes.first()
            assertEquals(original, translated.copy(points = original.points))
            assertEquals(unrelated, strokes.last())
            assertEquals(original.points.size, translated.points.size)
            for ((from, to) in original.points.zip(translated.points)) {
                assertEquals(from.x, to.x, .001f)
                assertEquals(from.y + .25f, to.y, .012f)
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(after, observedCollage) }

            saveAndReopenCollage(after)
            exportPng(collage = true) { bitmap ->
                assertEquals(1600, bitmap.width)
                assertEquals(1600, bitmap.height)
                val x = bitmap.width / 2
                assertEquals(baseColor, bitmap.getPixel(x, (bitmap.height * .175f).toInt()))
                assertEquals(Color.WHITE, bitmap.getPixel(x, (bitmap.height * .3f).toInt()))
                assertEquals(Color.RED, bitmap.getPixel(x, bitmap.height / 10))
                assertEquals(Color.YELLOW, bitmap.getPixel(x, bitmap.height * 7 / 8))
            }
        }
    }

    @Test fun selectedTileResizesAndRotatesOnlyTheChosenStroke() {
        val original = InkStroke(listOf(BrushPoint(.25f, .4f), BrushPoint(.75f, .4f)),
            color = Color.WHITE, thickness = .04f)
        val unrelated = InkStroke(listOf(BrushPoint(.2f, .7f), BrushPoint(.8f, .7f)),
            color = Color.RED, thickness = .04f)
        val drawing = EditDocument(creative = CreativeDocument(strokes = listOf(original, unrelated)))
        fixture(initial = drawing, collage = true, bindCollageSources = true) {
            val before = rule.runOnIdle { observedCollage }
            fun chooseStroke() {
                tab("Draw")
                val action = hasText("Transform stroke", substring = false) and hasClickAction()
                rule.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
                rule.onNode(action).assertIsEnabled().performClick()
                val target = canvas()
                val image = fitted(target)
                target.performTouchInput { click(image.at(.5f, .4f)) }
                rule.onNodeWithTag("regular-ink-size").assertIsDisplayed()
            }

            chooseStroke()
            rule.onNodeWithTag("regular-ink-size").performTextReplacement("50")
            rule.onNodeWithTag("regular-ink-rotation").performTextReplacement("90")
            rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().performClick()
            finishTile()
            rule.runOnIdle { assertEquals(before, observedCollage) }

            editSelectedTile()
            chooseStroke()
            rule.onNodeWithTag("regular-ink-size").performTextReplacement("400")
            rule.onNode(hasText("Apply", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().performClick()
            rule.onNodeWithText("Keep the stroke and brush size within the photo’s limits.")
                .assertIsDisplayed()
            rule.onNodeWithTag("regular-ink-size").performTextReplacement("50")
            rule.onNodeWithTag("regular-ink-rotation").performTextReplacement("90")
            rule.onNode(hasText("Apply", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().performClick()
            rule.waitUntil(15_000) {
                val kept = CollageChildRecoveryStore.read(context).draft?.child
                kept != null && kept.creative.transformInk && kept.edits.creative.strokes.first() != original
            }
            finishTile()
            val after = rule.runOnIdle { observedCollage }
            assertEquals(before.photos[1], after.photos[1])
            val tile = after.photos.first()
            assertEquals(before.photos.first().id, tile.id)
            assertEquals(before.photos.first().sourceIdentity, tile.sourceIdentity)
            val strokes = tile.edits.creative.strokes
            assertEquals(2, strokes.size)
            assertEquals(unrelated, strokes.last())
            val transformed = strokes.first()
            assertEquals(original, transformed.copy(points = original.points, thickness = original.thickness))
            assertEquals(.02f, transformed.thickness, .0001f)
            assertEquals(2, transformed.points.size)
            assertEquals(.5f, transformed.points[0].x, .0001f)
            assertEquals(.15f, transformed.points[0].y, .0001f)
            assertEquals(.5f, transformed.points[1].x, .0001f)
            assertEquals(.65f, transformed.points[1].y, .0001f)

            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(after, observedCollage) }
            saveAndReopenCollage(after)
            exportPng(collage = true) { bitmap ->
                assertEquals(Color.WHITE, bitmap.getPixel(bitmap.width / 2, (bitmap.height * .16f).toInt()))
                assertEquals(baseColor, bitmap.getPixel((bitmap.width * .65f).toInt(),
                    (bitmap.height * .2f).toInt()))
                assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, (bitmap.height * .35f).toInt()))
                assertEquals(Color.YELLOW, bitmap.getPixel(bitmap.width / 2, bitmap.height * 7 / 8))
            }
        }
    }

    @Test fun selectedTileMirrorsOnlyOneStrokeOnEachAxisAcrossCropAndNamedPng() {
        val guide = InkStroke(
            listOf(BrushPoint(.125f, .4375f), BrushPoint(.75f, .4375f), BrushPoint(.75f, .125f),
                BrushPoint(.4375f, .125f), BrushPoint(.4375f, .75f)),
            color = Color.GREEN, thickness = .05f
        )
        val red = InkStroke(
            listOf(BrushPoint(.25f, .25f), BrushPoint(.25f, .625f), BrushPoint(.625f, .625f)),
            color = Color.RED, thickness = .04f
        )
        val legacyErase = InkStroke(listOf(BrushPoint(.9375f, .875f)), thickness = .03f, erase = true)
        val original = EditDocument(
            cropFrame = CropFrame(.0625f, .1875f, .8125f, .9375f),
            creative = CreativeDocument(strokes = listOf(guide, red, legacyErase))
        )
        val horizontal = red.copy(points = listOf(
            BrushPoint(.625f, .25f), BrushPoint(.625f, .625f), BrushPoint(.25f, .625f)
        ))
        val vertical = red.copy(points = listOf(
            BrushPoint(.25f, .625f), BrushPoint(.25f, .25f), BrushPoint(.625f, .25f)
        ))
        fixture(initial = original, collage = true, bindCollageSources = true, paintSource = { bitmap ->
            bitmap.setPixels(IntArray(16 * 16) { Color.MAGENTA }, 0, 16, 40, 32, 16, 16)
        }) {
            val before = rule.runOnIdle { observedCollage }
            val leftRight = rule.onNodeWithText("Mirror left–right", substring = false)
            val upDown = rule.onNodeWithText("Mirror up–down", substring = false)
            val apply = rule.onNode(hasText("Apply", substring = false) and hasAnyAncestor(isDialog()))
            val cancel = rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))

            fun chooseRedStroke() {
                tab("Draw")
                val action = hasText("Transform stroke", substring = false) and hasClickAction()
                rule.onNodeWithTag("regular-draw-actions").performScrollToNode(action)
                rule.onNode(action).assertIsDisplayed().assertIsEnabled().performClick()
                val target = canvas().assertIsDisplayed()
                // Crop (16, 24) to (208, 120) leaves a 192 × 96 image with the fixture's 2:1 aspect.
                val image = fitted(target)
                target.performTouchInput { click(image.at(.25f, .32f)) }
                rule.onNodeWithTag("regular-ink-size").assertIsDisplayed()
            }

            fun selectMirror(option: SemanticsNodeInteraction) {
                option.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick().assertIsSelected()
            }

            fun applyReflection(option: SemanticsNodeInteraction, other: SemanticsNodeInteraction,
                expectedStroke: InkStroke): CollageDocument {
                chooseRedStroke()
                val unselected = SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected) or
                    SemanticsMatcher.expectValue(SemanticsProperties.Selected, false)
                other.performScrollTo().assertIsDisplayed().assertIsEnabled().assert(unselected)
                selectMirror(option)
                apply.assertIsDisplayed().assertIsEnabled().performClick()
                val edited = original.copy(creative = original.creative.copy(
                    strokes = listOf(guide, expectedStroke, legacyErase)
                ))
                rule.waitUntil(15_000) {
                    CollageChildRecoveryStore.read(context).draft?.child?.let {
                        it.edits == edited && it.history.undo.lastOrNull() == original
                    } == true
                }
                rule.runOnIdle { assertEquals(before, observedCollage) }
                finishTile()
                val expected = before.copy(photos = listOf(before.photos.first().copy(edits = edited), before.photos[1]))
                rule.runOnIdle { assertEquals(expected, observedCollage) }
                return expected
            }

            fun assertCropAndSibling(bitmap: Bitmap) {
                assertEquals(1600, bitmap.width)
                assertEquals(1600, bitmap.height)
                val tileHeight = bitmap.height / 2
                // The source marker's center (48, 40) is (1/6, 1/6) after the selected tile's crop.
                assertEquals(Color.MAGENTA, bitmap.getPixel(bitmap.width / 6, tileHeight / 6))
                assertEquals(baseColor, bitmap.getPixel(bitmap.width * 3 / 16, tileHeight * 5 / 16))
                assertEquals(Color.MAGENTA, bitmap.getPixel(bitmap.width * 3 / 16, tileHeight + tileHeight * 5 / 16))
                assertEquals(Color.YELLOW, bitmap.getPixel(bitmap.width / 2, tileHeight + tileHeight * 3 / 4))
            }

            chooseRedStroke()
            selectMirror(leftRight)
            selectMirror(upDown)
            cancel.assertIsDisplayed().performClick()
            finishTile()
            rule.runOnIdle { assertEquals(before, observedCollage) }

            editSelectedTile()
            val horizontallyMirrored = applyReflection(leftRight, upDown, horizontal)
            exportPng(collage = true) { bitmap ->
                assertCropAndSibling(bitmap)
                val y = bitmap.height / 2 * 7 / 16
                assertEquals(Color.RED, bitmap.getPixel(bitmap.width * 5 / 8, y))
                assertEquals(Color.GREEN, bitmap.getPixel(bitmap.width / 4, y))
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(horizontallyMirrored, observedCollage) }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }

            editSelectedTile()
            val verticallyMirrored = applyReflection(upDown, leftRight, vertical)
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(verticallyMirrored, observedCollage) }
            saveAndReopenCollage(verticallyMirrored)
            exportPng(collage = true) { bitmap ->
                assertCropAndSibling(bitmap)
                val x = bitmap.width * 7 / 16
                val tileHeight = bitmap.height / 2
                assertEquals(Color.RED, bitmap.getPixel(x, tileHeight / 4))
                assertEquals(Color.GREEN, bitmap.getPixel(x, tileHeight * 5 / 8))
            }
        }
    }

    @Test fun selectedTileReordersOnlyItsChosenStrokeAndKeepsLegacyEraseOrder() {
        val behind = InkStroke(listOf(BrushPoint(.20f, .45f), BrushPoint(.80f, .45f)),
            color = Color.RED, thickness = .05f)
        val ahead = InkStroke(listOf(BrushPoint(.50f, .24f), BrushPoint(.50f, .66f)),
            color = Color.WHITE, thickness = .05f)
        val legacyErase = InkStroke(listOf(BrushPoint(.94f, .90f)), color = Color.BLACK,
            thickness = .03f, erase = true)
        val initial = EditDocument(creative = CreativeDocument(strokes = listOf(behind, ahead, legacyErase)))
        val reordered = listOf(ahead, behind, legacyErase)

        fixture(initial = initial, collage = true, bindCollageSources = true) {
            val before = rule.runOnIdle { observedCollage }
            val backward = rule.onNodeWithText("Send backward", substring = false)
            val forward = rule.onNodeWithText("Bring forward", substring = false)
            val apply = rule.onNode(hasText("Apply", substring = false) and hasAnyAncestor(isDialog()))
            val cancel = rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))

            fun chooseStroke() {
                tab("Draw")
                val transform = hasText("Transform stroke", substring = false) and hasClickAction()
                rule.onNodeWithTag("regular-draw-actions").performScrollToNode(transform)
                rule.onNode(transform).assertIsEnabled().performClick()
                val target = canvas()
                val image = fitted(target)
                target.performTouchInput { click(image.at(.30f, .45f)) }
                rule.onNodeWithTag("regular-ink-size").assertIsDisplayed()
            }

            chooseStroke()
            backward.performScrollTo().assertIsNotEnabled()
            forward.performScrollTo().assertIsEnabled().performClick().assertIsSelected()
            cancel.assertIsDisplayed().performClick()
            finishTile()
            rule.runOnIdle { assertEquals(before, observedCollage) }

            editSelectedTile()
            chooseStroke()
            forward.performScrollTo().assertIsEnabled().performClick()
            apply.assertIsDisplayed().performClick()
            rule.waitUntil(15_000) {
                CollageChildRecoveryStore.read(context).draft?.child?.edits?.creative?.strokes == reordered
            }
            chooseStroke()
            forward.performScrollTo().assertIsNotEnabled()
            backward.performScrollTo().assertIsEnabled()
            cancel.assertIsDisplayed().performClick()
            finishTile()

            val edited = initial.copy(creative = initial.creative.copy(strokes = reordered))
            val selectedTile = before.photos.first().copy(edits = edited)
            val expected = before.copy(photos = listOf(selectedTile, before.photos[1]))
            rule.runOnIdle { assertEquals(expected, observedCollage) }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(before, observedCollage) }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.runOnIdle { assertEquals(expected, observedCollage) }
            saveAndReopenCollage(expected)
            exportPng(collage = true) { bitmap ->
                val centerX = bitmap.width / 2
                assertEquals(Color.RED, bitmap.getPixel(centerX, (bitmap.height * .225f).toInt()))
                assertEquals(Color.WHITE, bitmap.getPixel(centerX, (bitmap.height * .18f).toInt()))
                assertEquals(Color.YELLOW, bitmap.getPixel(centerX, bitmap.height * 7 / 8))
            }
        }
    }
}
