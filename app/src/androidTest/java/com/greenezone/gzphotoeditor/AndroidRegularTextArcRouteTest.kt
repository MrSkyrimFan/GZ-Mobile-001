package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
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
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.TextArc
import java.io.ByteArrayOutputStream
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
    }
}
