package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngRetentionTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun cancelledTruncatedAndUnsupportedDngChoicesKeepTheExactSavedOwnerAndBothHistorySides() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val original = RegularDngTestBytes.supported()
            // Remove one full 16-bit sample, leaving the strip declaration and calibration intact.
            val truncatedBytes = original.copyOf(original.size - 2)
            val unsupportedBytes = RegularDngTestBytes.unsupportedOutputReferred()
            val current = fixture.sensor("current", original)
            val truncated = fixture.sensor("truncated", truncatedBytes)
            val unsupported = fixture.sensor("unsupported", unsupportedBytes)
            val reduced = EditDocument(grade = Grade(exposure = -1f))
            val brightened = EditDocument(grade = Grade(exposure = 1f))

            fixture.withEditor(compose) { editor ->
                editor.openDng(current)
                editor.exposureValue("+0.00")
                editor.setExposure(-1f, "-1.00")
                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(PROJECT, saved.project.name)
                val savedOwner = editor.awaitRegular { it.savedRef == saved.project && it.clean == reduced }
                editor.setExposure(1f, "+1.00")
                editor.undo()
                editor.exposureValue("-1.00")
                val before = editor.awaitRegular {
                    it.ownerId == savedOwner.ownerId && it.document == reduced && it.history.redo == listOf(brightened)
                }
                assertEquals(RegularPrecisionFormat.DNG, before.precisionFormat)
                assertEquals(RegularDngTestBytes.identity, before.precision)
                assertEquals(listOf(EditDocument()), before.history.undo)

                editor.openDng(null)
                editor.exposureValue("-1.00")
                assertEquals(before, editor.awaitRegular { it.savedRef == saved.project })

                editor.openDng(truncated)
                editor.waitText(REJECTED)
                editor.exposureValue("-1.00")
                assertEquals(before, editor.awaitRegular { it.savedRef == saved.project })

                editor.openDng(unsupported)
                editor.waitText(OUTPUT_REFERRED)
                compose.onNodeWithText(OUTPUT_REFERRED, substring = false).assertIsDisplayed()
                editor.exposureValue("-1.00")
                assertEquals(before, editor.awaitRegular { it.savedRef == saved.project })
                assertEquals(saved, ProjectStore.loadNamed(fixture.storage, PROJECT))

                editor.redo()
                editor.exposureValue("+1.00")
                val redone = editor.awaitRegular { it.ownerId == before.ownerId && it.document == brightened }
                assertEquals(before.precision, redone.precision)
                assertEquals(before.savedRef, redone.savedRef)
                assertEquals(reduced, redone.clean)
                assertEquals(listOf(EditDocument(), reduced), redone.history.undo)
                assertTrue(redone.history.redo.isEmpty())
                assertArrayEquals(original, fixture.read(current))
                assertArrayEquals(truncatedBytes, fixture.read(truncated))
                assertArrayEquals(unsupportedBytes, fixture.read(unsupported))
                editor.assertLaunchCounts(dng = 4, ordinary = 0, destination = 0)
            }
        }
    }

    private companion object {
        const val PROJECT = "Retained calibrated DNG"
        const val REJECTED = "This DNG is unsupported or unreadable. Your current work is unchanged."
        const val OUTPUT_REFERRED =
            "This DNG uses output-referred color. Choose a scene-referred DNG for Regular Develop."
    }
}
