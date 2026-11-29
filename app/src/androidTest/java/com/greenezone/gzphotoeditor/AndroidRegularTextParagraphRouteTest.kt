package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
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
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.TextAlignment
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextParagraph
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTextParagraphRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realTextParagraphStaysEditableThroughUndoAndNamedColdReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(360, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(22, 39, 66))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val paragraph = TextParagraph(TextDirection.RTL, 1.75f)

        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("editable-paragraph", original)
            lateinit var savedState: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                selectText()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(CAPTION)
                tap("Apply")
                val plain = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == CAPTION }
                assertNull(plain.document.creative.text.single().paragraph)

                selectParagraph()
                compose.onNodeWithTag("regular-text-paragraph-directions")
                    .performScrollToNode(hasText("Right to left", substring = false))
                tap("Right to left")
                val rtl = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(TextDirection.RTL) }
                assertEquals(plain.document, rtl.history.undo.last())
                compose.onNodeWithContentDescription("Adjust Line spacing", substring = false)
                    .assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1.75f)) }
                val spaced = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == paragraph }
                assertEquals(rtl.document, spaced.history.undo.last())

                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(2)
                tap("Style")
                tap("Start")
                val styled = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.align == TextAlignment.LEFT }
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == spaced.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == styled.document }
                editor.saveProject(PROJECT)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(PROJECT, project.project.name)
                assertEquals(styled.document, project.content.document)
                savedState = editor.awaitRegular {
                    it.ownerId == entry.ownerId && it.uri == input && it.savedRef == project.project &&
                        it.document == styled.document && it.clean == styled.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val restored = editor.awaitRegular {
                    it.ownerId == savedState.ownerId && it.uri == input && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular {
                    it.ownerId != restored.ownerId && it.uri == input && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                val text = reopened.document.creative.text.single()
                assertEquals(CAPTION, text.content)
                assertEquals(TextAlignment.LEFT, text.align)
                selectText()
                selectParagraph()
                tap("Basic layout")
                val basic = editor.awaitRegular { it.ownerId == reopened.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == null }
                assertEquals(text.copy(paragraph = null), basic.document.creative.text.single())
                assertEquals(reopened.document, basic.history.undo.last())
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun realJustificationIsEditableAndExportsItsNamedReopenedCaption() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(22, 39, 66))
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val caption = "BOX  BOX BOX HEAVIER HEAVIER ALIGNED BOX\nA\tC"
        val projectName = "Justified caption fixture"
        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("justify-photo", original)
            val sentinel = byteArrayOf(12, 35, 48, 91)
            val naturalOutput = fixture.png("justify-natural", sentinel)
            val justifiedOutput = fixture.png("justify-retained", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val owner = editor.awaitRegular { it.uri == input }
                selectText()
                tap("+ Add text")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption)
                tap("Apply")
                val typed = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.content == caption }
                assertNull(typed.document.creative.text.single().paragraph)
                tap("Typewriter")
                editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.font?.family == "monospace" }
                selectParagraph()
                paragraphChoice("Left to right")
                val natural = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(TextDirection.LTR) }
                paragraphChoice("Natural")
                assertEquals(natural, editor.awaitRegular { it.ownerId == owner.ownerId })
                editor.sendOrdinaryPng(naturalOutput) { assertArrayEquals(sentinel, fixture.read(naturalOutput)) }
                editor.waitText("Saved 640 × 400", substring = true)
                val unmodified = natural.document.creative.text.single()
                val desired = requireNotNull(unmodified.paragraph).copy(justified = true)

                paragraphChoice("Justify")
                val formatted = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == desired }
                assertEquals(unmodified.copy(paragraph = desired), formatted.document.creative.text.single())
                assertEquals(natural.document.copy(creative = formatted.document.creative), formatted.document)
                assertEquals(natural.history.undo + natural.document, formatted.history.undo)
                paragraphChoice("Justify")
                assertEquals(formatted, editor.awaitRegular { it.ownerId == owner.ownerId })
                editor.undo()
                editor.awaitRegular { it.ownerId == owner.ownerId && it.document == natural.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == owner.ownerId && it.document == formatted.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(input, named.content.image)
                assertEquals(formatted.document, named.content.document)
                assertTrue(EditDocumentCodec.encode(named.content.document).lineSequence().contains("version=12"))
                saved = editor.awaitRegular { it.ownerId == owner.ownerId &&
                    it.savedRef == named.project && it.clean == formatted.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == input &&
                    it.savedRef == saved.savedRef && it.document == saved.document }
                editor.openProject(projectName)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == input &&
                    it.savedRef == cold.savedRef && it.document == cold.document && it.clean == cold.clean }
                assertTrue(reopened.document.creative.text.single().paragraph?.justified == true)
                editor.sendOrdinaryPng(justifiedOutput) { assertArrayEquals(sentinel, fixture.read(justifiedOutput)) }
                editor.waitText("Saved 640 × 400", substring = true)
            }
            val naturalBytes = fixture.read(naturalOutput)
            val justifiedBytes = fixture.read(justifiedOutput)
            val natural = requireNotNull(BitmapFactory.decodeByteArray(naturalBytes, 0, naturalBytes.size))
            val justified = requireNotNull(BitmapFactory.decodeByteArray(justifiedBytes, 0, justifiedBytes.size))
            try {
                assertEquals(640, justified.width)
                assertEquals(400, justified.height)
                assertEquals(natural.getPixel(20, 20), justified.getPixel(20, 20))
                val ordinaryInk = firstCaptionInk(natural)
                val fullInk = firstCaptionInk(justified)
                assertTrue("Expected wrapping to expand ink width: $ordinaryInk versus $fullInk",
                    fullInk.last - fullInk.first > ordinaryInk.last - ordinaryInk.first + 5)
            } finally {
                natural.recycle()
                justified.recycle()
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    private fun paragraphChoice(label: String) {
        compose.onNodeWithTag("regular-text-paragraph-directions").performScrollToNode(hasText(label, substring = false))
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun firstCaptionInk(bitmap: Bitmap): IntRange {
        val row = IntArray(bitmap.width)
        var left = bitmap.width
        var right = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            val first = row.indexOfFirst { Color.red(it) > 170 }
            if (first < 0) {
                if (right >= 0) break
            } else {
                left = minOf(left, first)
                right = maxOf(right, row.indexOfLast { Color.red(it) > 170 })
            }
        }
        assertTrue("There must be rendered ink on the first caption line.", right > left)
        return left..right
    }

    private fun selectText() {
        compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
        tap("Text")
    }

    private fun selectParagraph() {
        compose.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
        tap("Paragraph")
    }

    private fun tap(label: String) =
        compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()

    private companion object {
        const val CAPTION = "Café 42 مرحبا\nالعربية café 42\n日本語 con acento"
        const val PROJECT = "Multilingual paragraph"
    }
}
