package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularArcTextRaster
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextArcRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realTextDeckArcAndBaselineStayEditableAcrossUndoAndNamedReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val photo = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                photo.eraseColor(Color.rgb(23, 42, 66))
                assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { photo.recycle() }
        }.toByteArray()

        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("editable-arc", original)
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                openTextTool()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(CAPTION)
                tap("Apply")
                val plain = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == CAPTION }
                assertNull(plain.document.creative.text.single().arc)

                selectPath()
                tap("Arc path")
                val added = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.arc == TextArc() }
                assertEquals(plain.document, added.history.undo.last())
                setProgress("Arc angle", -105f)
                val curved = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.arc == TextArc(-105f) }
                tap("Baseline")
                setProgress("Path baseline", .25f)
                val shifted = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.arc == TextArc(-105f, .25f) }
                assertEquals(curved.document, shifted.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == curved.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == shifted.document }
                editor.saveProject(PROJECT)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(shifted.document, project.content.document)
                editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.uri == input && it.savedRef == project.project &&
                        it.document == shifted.document && it.clean == shifted.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular {
                    it.uri == input && it.savedRef != null && it.document.creative.text.singleOrNull()?.arc == TextArc(-105f, .25f)
                }
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular { it.ownerId != restored.ownerId && it.uri == input &&
                    it.document.creative.text.singleOrNull()?.arc == TextArc(-105f, .25f) }
                assertEquals(CAPTION, reopened.document.creative.text.single().content)
                openTextTool()
                selectPath()
                tap("Straight text")
                val straight = editor.awaitRegular { it.ownerId == reopened.ownerId &&
                    it.document.creative.text.singleOrNull()?.arc == null }
                assertEquals(CAPTION, straight.document.creative.text.single().content)
                assertEquals(reopened.document, straight.history.undo.last())
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun mixedArabicArcKeepsJoiningAndVisualOrderThroughNamedReopenAndPng() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val font = TextFont.NOTO_NASKH_ARABIC_2_021
        val caption = TextOverlay(content = ARC_ARABIC + ARC_GAP + ARC_LATIN, height = .85f, size = .125f,
            font = font, arc = TextArc())
        val original = ByteArrayOutputStream().also { bytes ->
            val photo = Bitmap.createBitmap(ARC_WIDTH, ARC_HEIGHT, Bitmap.Config.ARGB_8888)
            try {
                photo.eraseColor(Color.BLACK)
                assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                photo.recycle()
            }
        }.toByteArray()
        val projectName = "Mixed Arabic arc"
        val sentinel = byteArrayOf(36, 24, 12)
        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("mixed-arc-original", original)
            val output = fixture.png("mixed-arc-export", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                openTextTool()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption.content)
                tap("Apply")
                val added = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull()?.content == caption.content
                }
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(0)
                tap("Font")
                compose.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.indexOf(font))
                tap(font.label)
                editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull()?.font == font
                }
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(3)
                tap("Size")
                setProgress("Size", caption.size)
                editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull()?.size == caption.size
                }
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(5)
                tap("Height")
                setProgress("Height", caption.height)
                val straight = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull() == caption.copy(arc = null)
                }
                selectPath()
                tap("Arc path")
                val expected = added.document.copy(creative = added.document.creative.copy(text = listOf(caption)))
                val curved = editor.awaitRegular { it.ownerId == entry.ownerId && it.document == expected }
                assertEquals(straight.history.undo + straight.document, curved.history.undo)
                assertTrue(curved.history.redo.isEmpty())
                editor.saveProject(projectName, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.uri == input && it.savedRef == named.project &&
                        it.document == expected && it.clean == expected
                }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular {
                    it.ownerId == saved.ownerId && it.uri == input && it.savedRef == saved.savedRef &&
                        it.document == saved.document
                }
                editor.openProject(projectName, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.uri == input && it.savedRef == cold.savedRef &&
                        it.document == cold.document && it.clean == cold.document
                }
                assertEquals(caption, reopened.document.creative.text.single())
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved ${ARC_WIDTH} × ${ARC_HEIGHT}", substring = true)
            }
            val bytes = fixture.read(output)
            val photo = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(ARC_WIDTH, photo.width)
                assertEquals(ARC_HEIGHT, photo.height)
                assertEquals(Color.BLACK, photo.getPixel(16, 16))
                assertMixedArcInk(photo, caption)
            } finally {
                photo.recycle()
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    private fun assertMixedArcInk(photo: Bitmap, caption: TextOverlay) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = RegularBundledTypeface.get(caption.font, isBold = false, isItalic = false)
            textSize = caption.size * ARC_HEIGHT
            color = Color.WHITE
        }
        fun advance(text: String, rtl: Boolean): Float =
            paint.getRunAdvance(text, 0, text.length, 0, text.length, rtl, text.length)

        assertArabicDrawItems(caption.content, paint)
        val latinAdvance = advance(ARC_LATIN, rtl = false)
        val arabicAdvance = advance(ARC_ARABIC, rtl = true)
        val width = latinAdvance + advance(ARC_GAP, rtl = true) + arabicAdvance
        val chord = caption.width * ARC_WIDTH * .86
        // This fixture is a centered 90-degree Arc with no baseline shift, tracking or outline.
        val radius = chord / sqrt(2.0)
        val rise = radius * (1.0 - cos(PI / 4.0))
        val metrics = paint.fontMetrics
        assertTrue("The independent reference must fit without shrinking glyphs", width < radius * PI / 2)
        assertTrue("The independent reference must fit without shrinking the Arc",
            rise + metrics.bottom - metrics.top + maxOf(latinAdvance, arabicAdvance) <
                caption.height * ARC_HEIGHT * .94)
        val centerBaseline = caption.y * ARC_HEIGHT - (metrics.ascent + metrics.descent) / 2.0

        fun reference(text: String, rtl: Boolean, distance: Double): Set<Int> {
            val line = StaticLayout.Builder.obtain(text, 0, text.length, paint, 256)
                .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
                .setIncludePad(false)
                .build()
            assertEquals(1, line.lineCount)
            val angle = distance / radius
            val image = Bitmap.createBitmap(ARC_WIDTH, ARC_HEIGHT, Bitmap.Config.ARGB_8888)
            return try {
                image.eraseColor(Color.BLACK)
                Canvas(image).apply {
                    translate((caption.x * ARC_WIDTH + radius * sin(angle)).toFloat(),
                        (centerBaseline + radius * (1.0 - cos(angle)) - rise / 2.0).toFloat())
                    rotate((angle * 180.0 / PI).toFloat())
                    translate(-(line.getLineLeft(0) + line.getLineRight(0)) / 2f, -line.getLineBaseline(0).toFloat())
                    line.draw(this)
                }
                arcInk(image)
            } finally {
                image.recycle()
            }
        }

        // First strong Arabic sets an RTL paragraph. The isolated Latin glyph belongs to the left
        // of the shaped Arabic word. Lay out the two whole tokens with Android's independent shaper.
        val left = reference(ARC_LATIN, rtl = false, distance = (-width + latinAdvance) / 2.0)
        val rightDistance = (width - arabicAdvance) / 2.0
        val joined = reference(ARC_ARABIC, rtl = true, distance = rightDistance)
        val separated = reference("ل\u200Cا", rtl = true, distance = rightDistance)
        val actual = arcInk(photo)
        assertTrue("The two reference glyph masks must occupy separate left and right regions",
            left.size > 50 && joined.size > 50 && left.maxOf { it % ARC_WIDTH } < joined.minOf { it % ARC_WIDTH })
        val expected = left + joined
        val latinMatched = left.count { nearArcInk(it, actual) }
        val arabicMatched = joined.count { nearArcInk(it, actual) }
        val observedMatched = actual.count { nearArcInk(it, expected) }
        assertTrue("Latin glyph on the left tangent: $latinMatched/${left.size}", latinMatched >= .9 * left.size)
        assertTrue("Joined Arabic on the right tangent: $arabicMatched/${joined.size}",
            arabicMatched >= .9 * joined.size)
        assertTrue("Observed ink matching the ordered references: $observedMatched/${actual.size}",
            observedMatched >= .9 * actual.size)

        val joinedOnly = joined.filterNot { nearArcInk(it, separated, radius = 2) }
        val separatedOnly = separated.filterNot { nearArcInk(it, joined, radius = 2) }
        assertTrue("Distinct joined/separated reference pixels: ${joinedOnly.size}/${separatedOnly.size}",
            joinedOnly.size >= 20 && separatedOnly.size >= 20)
        val joinedEvidence = joinedOnly.count { nearArcInk(it, actual) }
        val separatedEvidence = separatedOnly.count { nearArcInk(it, actual) }
        assertTrue("Required joined ink: $joinedEvidence/${joinedOnly.size}",
            joinedEvidence >= .85 * joinedOnly.size)
        assertTrue("Unexpected separated lam and alef ink: $separatedEvidence/${separatedOnly.size}",
            separatedEvidence <= .1 * separatedOnly.size)
    }

    private fun assertArabicDrawItems(joined: String, paint: Paint) {
        val rasterPaint = Paint(paint).apply { fontFeatureSettings = "'liga' 0, 'clig' 0, 'dlig' 0" }
        val joinedItems = RegularArcTextRaster.clusters(joined, rasterPaint).filter { it.start < ARC_ARABIC.length }
        assertEquals("Lam and alef must share one RTL draw item: $joinedItems",
            listOf(0 until ARC_ARABIC.length), joinedItems.filter { it.rtl }.map { it.start until it.end })
        assertEquals(1, joinedItems.size)

        val separated = "ل\u200Cا" + ARC_GAP + ARC_LATIN
        val separatedItems = RegularArcTextRaster.clusters(separated, rasterPaint)
            .filter { it.rtl && it.start < 3 }
        val lam = separatedItems.indexOfFirst { 0 in it.start until it.end }
        val alef = separatedItems.indexOfFirst { 2 in it.start until it.end }
        assertTrue("ZWNJ must keep the two Arabic letters in separate visual-order items: $separatedItems",
            alef >= 0 && lam > alef)
    }

    private fun arcInk(photo: Bitmap): Set<Int> {
        val pixels = IntArray(ARC_WIDTH * ARC_HEIGHT)
        photo.getPixels(pixels, 0, ARC_WIDTH, 0, 0, ARC_WIDTH, ARC_HEIGHT)
        return pixels.indices.filterTo(mutableSetOf()) { Color.red(pixels[it]) >= 180 }
    }

    private fun nearArcInk(pixel: Int, ink: Set<Int>, radius: Int = 1): Boolean {
        val x = pixel % ARC_WIDTH
        val y = pixel / ARC_WIDTH
        // One pixel covers raster rounding. Negative probes are isolated by an extra pixel.
        return (maxOf(0, y - radius)..minOf(ARC_HEIGHT - 1, y + radius)).any { row ->
            (maxOf(0, x - radius)..minOf(ARC_WIDTH - 1, x + radius)).any { column ->
                row * ARC_WIDTH + column in ink
            }
        }
    }

    private fun openTextTool() {
        val title = hasText("Text")
        compose.onNodeWithTag("photo-tools", useUnmergedTree = true).performScrollToNode(title)
        compose.onNode(hasClickAction() and hasAnyAncestor(hasTestTag("photo-tools")) and hasAnyDescendant(title),
            useUnmergedTree = true).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun selectPath() {
        compose.onNodeWithTag("regular-text-controls").performScrollToIndex(12)
        tap("Path")
    }

    private fun tap(label: String) = compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()

    private fun setProgress(label: String, value: Float) {
        compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
    }

    private companion object {
        const val CAPTION = "Editable arc"
        const val PROJECT = "Native arc text fixture"
        const val ARC_WIDTH = 640
        const val ARC_HEIGHT = 400
        const val ARC_ARABIC = "لا"
        const val ARC_GAP = "       "
        const val ARC_LATIN = "W"
    }
}
