package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextBackdrop
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextBackdropRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualCaptionBackgroundIsEditableAndExportsAfterNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = opaquePng()
        val sentinel = byteArrayOf(37, 14, 82, 6)
        val project = "Caption background"
        withOwnedCaptionDocuments(context, original, sentinel) { fixture, source, destination ->
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(source)
                val entry = editor.awaitRegular { it.uri == source }
                textDeck()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("I")
                compose.onNodeWithText("Apply", substring = false).assertIsEnabled().performClick()
                val caption = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == "I" }
                assertEquals(null, caption.document.creative.text.single().backdrop)
                backdropDeck()
                tap("Add text background")
                val added = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.backdrop == TextBackdrop() }
                assertEquals(caption.document, added.history.undo.last())
                assertEquals(caption.history.undo.size + 1, added.history.undo.size)
                chooseRed()
                val colored = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.backdrop == TextBackdrop(PaletteRed) }
                assertEquals(added.document, colored.history.undo.last())
                tap("Background opacity")
                compose.onNodeWithContentDescription("Adjust Background opacity", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(50f)) }
                val styled = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.backdrop == TextBackdrop(PaletteRed, .5f) }
                assertEquals(colored.document, styled.history.undo.last())
                assertEquals(colored.history.undo.size + 1, styled.history.undo.size)
                assertEquals(caption.document.creative.text.single().copy(backdrop = TextBackdrop(PaletteRed, .5f)),
                    styled.document.creative.text.single())
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == colored.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == styled.document }
                editor.saveProject(project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(styled.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.document == styled.document && it.clean == styled.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == source && it.document == saved.document }
                editor.openProject(project)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                    it.uri == source && it.document == cold.document }
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 160 × 160", substring = true)
                val data = fixture.read(destination)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
                try {
                    assertEquals(160, bitmap.width)
                    assertEquals(160, bitmap.height)
                    assertBackdrop(bitmap.getPixel(44, 80), 128)
                    assertEquals(Color.BLACK, bitmap.getPixel(12, 80))
                    assertTrue((69..91).any { x -> (68..92).any { y ->
                        val pixel = bitmap.getPixel(x, y)
                        Color.red(pixel) > 230 && Color.green(pixel) > 230 && Color.blue(pixel) > 230
                    } })
                } finally { bitmap.recycle() }

                textDeck()
                backdropDeck()
                compose.onNodeWithTag("regular-text-background-actions")
                    .performScrollToNode(hasText("Remove text background", substring = false))
                tap("Remove text background")
                val removed = editor.awaitRegular { it.ownerId == reopened.ownerId &&
                    it.document.creative.text.singleOrNull()?.let { text -> text.backdrop == null } == true }
                assertEquals(reopened.document, removed.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == reopened.ownerId && it.document == reopened.document }
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun shiftedSquareCropKeepsIndependentCaptionsInTheNamedOutputFrame() {
        val sourceWidth = 160
        val sourceHeight = 100
        fun sourceColor(x: Int, y: Int) = Color.rgb(x + 24, y + 32, (3 * x + 5 * y) and 255)
        val original = ByteArrayOutputStream().also { bytes ->
            val source = Bitmap.createBitmap(sourceWidth, sourceHeight, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(sourceWidth * sourceHeight) { index ->
                    sourceColor(index % sourceWidth, index / sourceWidth)
                }
                source.setPixels(pixels, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                source.recycle()
            }
        }.toByteArray()
        val first = TextOverlay(content = "I", x = .25f, y = .4f, width = .20f, height = .24f,
            size = .14f, backdrop = TextBackdrop(Color.RED, 1f))
        val second = TextOverlay(content = "H", x = .75f, y = .65f, width = .24f, height = .22f,
            size = .14f, backdrop = TextBackdrop(Color.BLUE, 1f))
        val before = EditDocument(creative = CreativeDocument(text = listOf(first, second)))
        val centered = before.copy(crop = CropRatio.SQUARE, cropFrame = CropFrame(.1875f, 0f, .8125f, 1f),
            cropFrameRatioLocked = true)
        // A 100 × 100 square shifted as far right as possible starts at original x = 60.
        val shifted = centered.copy(cropFrame = CropFrame(.375f, 0f, 1f, 1f))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val baselineName = "Caption crop original"
        val croppedName = "Caption crop right"
        val sentinel = byteArrayOf(19, 23, 91)
        withOwnedCaptionDocuments(context, original, sentinel) { fixture, source, destination ->
            assertTrue(ProjectStore.save(fixture.storage, baselineName, source, before))
            val baseline = requireNotNull(ProjectStore.loadNamed(fixture.storage, baselineName))
            fixture.withEditor(compose) { editor ->
                editor.openProject(baselineName)
                val initial = editor.awaitRegular {
                    it.uri == source && it.savedRef == baseline.project && it.document == before
                }
                val tools = compose.onNodeWithTag("photo-tools")
                compose.waitUntil(15_000) { tools.isDisplayed() }
                tools.performScrollToNode(hasText("Crop", substring = false))
                tap("Crop")
                tap("1:1")
                val preset = editor.awaitRegular { it.ownerId == initial.ownerId && it.document == centered }
                val crop = compose.onNodeWithTag("crop-frame")
                compose.waitUntil(15_000) { crop.isDisplayed() }
                val inset = (16f * context.resources.displayMetrics.density).roundToInt()
                crop.performTouchInput {
                    val scale = minOf((width - 2f * inset) / sourceWidth, (height - 2f * inset) / sourceHeight)
                    down(center)
                    moveTo(center + Offset(sourceWidth * scale * .30f, 0f))
                    up()
                }
                val moved = editor.awaitRegular { it.ownerId == initial.ownerId && it.document == shifted }
                assertEquals(preset.history.undo + centered, moved.history.undo)
                assertTrue(moved.history.redo.isEmpty())
                assertEquals(before.creative, moved.document.creative)
                editor.undo()
                editor.awaitRegular { it.ownerId == initial.ownerId && it.document == centered }
                editor.redo()
                editor.awaitRegular { it.ownerId == initial.ownerId && it.document == shifted && it.history == moved.history }
                tap("Options")
                compose.onNodeWithText("Save project as…", substring = false)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(croppedName)
                tap("Save")
                editor.waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, croppedName))
                assertEquals(croppedName, saved.project.name)
                assertEquals(shifted, saved.content.document)
                editor.awaitRegular { it.ownerId == initial.ownerId && it.savedRef == saved.project && it.clean == shifted }
            }
            assertEquals(baseline, ProjectStore.loadNamed(fixture.storage, baselineName))
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular {
                    it.uri == source && it.savedRef?.name == croppedName && it.document == shifted
                }
                editor.openProject(croppedName, restoredPhoto = true)
                editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == cold.savedRef && it.uri == source && it.document == shifted
                }
                editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 100 × 100", substring = true)
            }
            val bytes = fixture.read(destination)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(100, decoded.width)
                assertEquals(100, decoded.height)
                assertEquals(sourceColor(61, 8), decoded.getPixel(1, 8))
                assertEquals(sourceColor(109, 50), decoded.getPixel(49, 50))
                assertEquals(sourceColor(158, 91), decoded.getPixel(98, 91))
                assertEquals(Color.RED, decoded.getPixel(17, 36))
                assertEquals(Color.BLUE, decoded.getPixel(84, 62))
                // The captions are centered at (25, 40) and (75, 65) on the 100px output.
                // A thin antialiased glyph can have ink coverage without a pure-white pixel.
                val reference = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                try {
                    val font = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        typeface = Typeface.SANS_SERIF
                        textSize = 14f
                        textAlign = Paint.Align.CENTER
                    }
                    val baselineOffset = -(font.ascent() + font.descent()) / 2f
                    Canvas(reference).apply {
                        drawText("I", 25f, 40f + baselineOffset, font)
                        drawText("H", 75f, 65f + baselineOffset, font)
                    }
                    val minimumCoverage = 64
                    fun verifyInk(glyph: String, interior: Rect, onRed: Boolean): String? {
                        val expected = mutableSetOf<Pair<Int, Int>>()
                        val actual = mutableSetOf<Pair<Int, Int>>()
                        for (y in interior.top until interior.bottom) {
                            for (x in interior.left until interior.right) {
                                if (Color.alpha(reference.getPixel(x, y)) >= minimumCoverage) expected.add(x to y)
                                val pixel = decoded.getPixel(x, y)
                                val base = if (onRed) Color.red(pixel) else Color.blue(pixel)
                                val ink = if (onRed) Color.blue(pixel) else Color.red(pixel)
                                val green = Color.green(pixel)
                                if (Color.alpha(pixel) == 255 && base == 255 &&
                                    green >= minimumCoverage && abs(green - ink) <= 1
                                ) {
                                    actual.add(x to y)
                                }
                            }
                        }
                        fun bounds(mask: Set<Pair<Int, Int>>) = if (mask.isEmpty()) Rect() else Rect(
                            mask.minOf { it.first }, mask.minOf { it.second },
                            mask.maxOf { it.first } + 1, mask.maxOf { it.second } + 1
                        )
                        assertTrue("Fixture font has no ink for " + glyph, expected.isNotEmpty())
                        val expectedBounds = bounds(expected)
                        val actualBounds = bounds(actual)
                        val overlap = (-1..1).maxOf { dy ->
                            (-1..1).maxOf { dx -> expected.count { (x, y) -> (x + dx to y + dy) in actual } }
                        }
                        val inPlace = abs(expectedBounds.left - actualBounds.left) <= 1 &&
                            abs(expectedBounds.top - actualBounds.top) <= 1 &&
                            abs(expectedBounds.right - actualBounds.right) <= 1 &&
                            abs(expectedBounds.bottom - actualBounds.bottom) <= 1
                        if (inPlace && overlap * 5 >= maxOf(expected.size, actual.size) * 4) return null
                        return "Crop glyph $glyph has reference bounds $expectedBounds (${expected.size} pixels), " +
                            "actual bounds $actualBounds (${actual.size} pixels) and $overlap matching pixels."
                    }
                    // Inspect pixels inside the opaque portion of each known backdrop.
                    val mismatches = listOfNotNull(
                        verifyInk("I", Rect(17, 30, 33, 50), onRed = true),
                        verifyInk("H", Rect(65, 56, 85, 74), onRed = false)
                    )
                    assertTrue(mismatches.joinToString("\n"), mismatches.isEmpty())
                } finally {
                    reference.recycle()
                }
            } finally {
                decoded.recycle()
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun selectedCollageTileKeepsItsSiblingAndReopensTheActualPublishedBackground() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = opaquePng()
        val project = "One tile caption backdrop"
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("shared-caption-tile-source", original)
            val hash = MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            val source = ProMaskSourceRef(hash, original.size.toLong(), ProPixelSize(160, 160))
            val caption = TextOverlay("I")
            val edit = EditDocument(creative = CreativeDocument(text = listOf(caption)))
            val first = CollagePhoto(uri.toString(), edit, sourceIdentity = source)
            val second = CollagePhoto(uri.toString(), edit, sourceIdentity = source)
            val layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                cornerRadius = 0f, background = CollageBackground.BLACK)
            val before = CollageDocument(listOf(first, second), layout)
            val placed = second.copy(edits = edit.copy(creative = CreativeDocument(
                text = listOf(caption.copy(backdrop = TextBackdrop(PaletteRed)))
            )))
            val after = before.copy(photos = listOf(first, placed))
            assertTrue(CollageStore.save(fixture.storage, project, before))
            mountCollage(fixture) { observed ->
                openCollage(project)
                compose.waitUntil(15_000) { observed.get() == before }
                editSecondTile()
                textDeck()
                backdropDeck()
                tap("Add text background")
                chooseRed()
                assertEquals(before, observed.get())
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(first, observed.get().photos.first())
                openOptions("Save project")
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, project)?.content == after }
            }
            mountCollage(fixture) { observed ->
                openCollage(project)
                compose.waitUntil(15_000) { observed.get() == after }
                assertEquals(first, observed.get().photos.first())
                assertEquals(source, observed.get().photos[1].sourceIdentity)
                val rendered = CollageRaster.renderWithLoader(observed.get(), 320, 160, preview = false) { _, _, _ ->
                    requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
                }
                try {
                    assertEquals(Color.BLACK, rendered.getPixel(44, 80))
                    assertBackdrop(rendered.getPixel(160 + 44, 80), 191)
                    assertEquals(Color.BLACK, rendered.getPixel(160 + 12, 80))
                } finally { rendered.recycle() }
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun rotatedBackdropIsDrawnOnceWithIndependentCoverageInEveryTextLayout() {
        val base = TextOverlay("Caption", width = .6f, height = .4f, rotation = 90f, opacity = 0f)
        val layouts = listOf(base, base.copy(paragraph = TextParagraph(TextDirection.RTL)),
            base.copy(arc = TextArc(65f, .1f)))
        for (layout in layouts) {
            val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.clipRect(0, 9, 200, 91)
                CreativeRaster.drawIntoCanvas(canvas, CreativeDocument(text = listOf(layout)), 200, 100)
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(100, 15))
                CreativeRaster.drawIntoCanvas(canvas, CreativeDocument(text = listOf(
                    layout.copy(backdrop = TextBackdrop(Color.RED, .5f))
                )), 200, 100)
                assertEquals(Color.argb(128, 255, 0, 0), bitmap.getPixel(100, 15))
                assertEquals(Color.argb(128, 255, 0, 0), bitmap.getPixel(100, 80))
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(62, 50))
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(100, 5))
            } finally { bitmap.recycle() }
        }
    }

    private fun withOwnedCaptionDocuments(
        context: Context,
        original: ByteArray,
        sentinel: ByteArray,
        test: (RegularDngWorkspace, Uri, Uri) -> Unit
    ) {
        val app = context.applicationContext
        val root = File(app.filesDir, "regular-hdr-v1")
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), "caption-backdrop-").toFile()
        Closeable { check(folder.deleteRecursively()) { "Could not remove the owned caption fixtures." } }.use {
            RegularDngWorkspace(context).use { fixture ->
                fun seed(name: String, bytes: ByteArray): Uri {
                    val file = File(folder, name)
                    check(file.createNewFile())
                    val uri = FileProvider.getUriForFile(app, app.packageName + ".hdrmerge", file)
                    requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    assertArrayEquals(bytes, fixture.read(uri))
                    return uri
                }

                // Nested PNGs use the resolver as ordinary private documents across Activity recreation.
                val source = seed("original.png", original)
                val destination = seed("output.png", sentinel)
                test(fixture, source, destination)
            }
        }
    }

    private fun textDeck() {
        val tools = compose.onNodeWithTag("photo-tools")
        // The native photo can be readable before the tools finish mounting.
        compose.waitUntil(15_000) { tools.isDisplayed() }
        tools.performScrollToNode(hasText("Text", substring = false))
        tap("Text")
    }

    private fun backdropDeck() {
        compose.onNodeWithTag("regular-text-controls").performScrollToIndex(14)
        tap("Caption background")
    }

    private fun chooseRed() {
        val red = hasText("Red", substring = false)
        compose.onNodeWithTag("regular-text-background-colors").performScrollToNode(red)
        compose.onNode(red and hasAnyAncestor(hasTestTag("regular-text-background-colors")))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tap(text: String) = compose.onNodeWithText(text, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun mountCollage(fixture: RegularDngWorkspace, test: (AtomicReference<CollageDocument>) -> Unit) {
        val initial = CollageDocument()
        val observed = AtomicReference(initial)
        val mounted = mutableStateOf(initial)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CollageWorkspaceScreen(mounted.value, { mounted.value = it; observed.set(it) }, {})
                        }
                    }
                }
            }
            test(observed)
        }
    }

    private fun openCollage(project: String) {
        openOptions("Open project…")
        dialogAction(project)
        dialogAction("Open")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun editSecondTile() {
        compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
        tap("Photos")
        tap("Photo 2")
        compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
        tap("Edit selected")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openOptions(label: String) {
        compose.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun dialogAction(label: String) {
        val item = hasText(label, substring = false) and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(item).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(item).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun opaquePng(): ByteArray = ByteArrayOutputStream().also { output ->
        val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLACK)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally { bitmap.recycle() }
    }.toByteArray()

    private fun assertBackdrop(color: Int, alpha: Int) {
        assertEquals(255, Color.alpha(color))
        assertTrue(abs(Color.red(color) - alpha) <= 1)
        assertTrue(abs(Color.green(color) - (79 * alpha + 127) / 255) <= 1)
        assertTrue(abs(Color.blue(color) - (90 * alpha + 127) / 255) <= 1)
    }

    private companion object {
        val PaletteRed = 0xFFFF4F5A.toInt()
    }
}
