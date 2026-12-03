package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPinnedWorkingProfileRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun pinningDisplayP3DevelopsBeforeDeliveryConversionAndSurvivesNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val icc = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        val original = independentlyPackedDisplayP3Png16(icc)
        val sentinel = byteArrayOf(33, 61, 14)
        val red = RegularPrecisionChannelCurvesEdits(red = RegularPrecisionCurveEdits(quarter = .5f))

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.png("working-profile-source", original)
            val automaticOutput = fixture.png("working-profile-auto", sentinel)
            val fixedSrgbOutput = fixture.png("working-profile-fixed-srgb", sentinel)
            val fixedP3Output = fixture.pngInDownloads("working-profile-fixed-p3", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)

            fun verifyPicker(destination: Uri, owner: NativeRegularState, p3: Boolean) {
                val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(owner.ownerId, pending.nativeOwnerId)
                assertEquals(input, request.source)
                assertEquals(owner.precision, request.precision)
                assertEquals(owner.document, request.edits)
                assertEquals(p3, request.displayP3Png)
                assertArrayEquals(sentinel, fixture.read(destination))
            }

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(input)
                val source = editor.awaitRegular { it.uri == input && it.precision != null }
                editor.exposureValue("+0.00")
                openTool("RGB curves")
                press("25% input")
                compose.onNodeWithContentDescription("Adjust 25% output", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(.5f)) }
                val curved = editor.awaitRegular {
                    it.ownerId == source.ownerId && it.document.precisionComponentCurves == red
                }
                assertTrue(curved.document.precisionProfile.isNeutral)
                editor.sendExport(automaticOutput) { verifyPicker(automaticOutput, curved, p3 = false) }
                editor.waitText(SrgbSaved)
                assertSamples(AutomaticSrgb, independentlyReadProfilePng16(fixture.read(automaticOutput)))

                openTool("Color profile")
                editor.waitText(AutomaticProfileSummary)
                val staleAssign = requireNotNull(profileChoice("Assign sRGB").assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                touch("Convert working")
                profileChoice("Automatic working").assertIsSelected()
                compose.runOnIdle { staleAssign() }
                editor.waitText(AutomaticProfileSummary)
                touch("Assign source")
                profileChoice("Use source profile").assertIsSelected()
                compose.runOnIdle { staleAssign() }
                editor.waitText(AutomaticProfileSummary)
                assertEquals(curved, editor.awaitRegular { it.ownerId == source.ownerId })

                touch("Convert working")
                profileChoice(PinP3).assertIsEnabled().performTouchInput { click(center) }
                val fixed = curved.document.copy(
                    precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3)
                )
                val pinned = editor.awaitRegular {
                    it.ownerId == source.ownerId && it.precision == source.precision && it.document == fixed
                }
                assertEquals(curved.history.undo + curved.document, pinned.history.undo)
                editor.waitText(FixedProfileSummary)
                editor.undo()
                editor.awaitRegular { it.ownerId == source.ownerId && it.document == curved.document }
                editor.waitText(AutomaticProfileSummary)
                editor.redo()
                editor.awaitRegular { it.ownerId == source.ownerId && it.document == fixed }

                editor.saveProject(Project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, Project))
                assertEquals(fixed, named.content.document)
                editor.awaitRegular { it.ownerId == pinned.ownerId && it.savedRef == named.project }
                editor.openProject(Project, scrollToCommand = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != source.ownerId && it.uri == input && it.precision == source.precision &&
                        it.savedRef == named.project && it.document == fixed
                }
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                compose.waitUntil(15_000) { options.isDisplayed() }
                openTool("Color profile")
                editor.waitText(FixedProfileSummary)
                press("Convert working")
                profileChoice(PinP3).assertIsSelected()

                editor.sendExport(fixedSrgbOutput) { verifyPicker(fixedSrgbOutput, reopened, p3 = false) }
                editor.waitText(SrgbSaved)
                assertSamples(FixedSrgb, independentlyReadProfilePng16(fixture.read(fixedSrgbOutput)))

                compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled().performClick()
                compose.onNodeWithTag("workspace-command-export_display_p3_png").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performClick()
                editor.deliverPngExport(fixedP3Output) { verifyPicker(fixedP3Output, reopened, p3 = true) }
                editor.waitText("Saved 3 × 2 · 16-bit PNG · Display P3 • Original unchanged")
                assertSamples(FixedP3, independentlyReadProfilePng16(fixture.read(fixedP3Output), icc))
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertArrayEquals(original, fixture.read(input))
            }
        }
    }

    private fun openTool(label: String) {
        compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText(label, substring = false))
        press(label)
    }

    private fun press(label: String) {
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun touch(label: String) {
        compose.onNodeWithText(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun profileChoice(label: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("regular-working-profile-targets")
            .performScrollToNode(hasText(label, substring = false))
        return compose.onNodeWithText(label, substring = false).assertIsDisplayed()
    }

    private fun assertSamples(expected: IntArray, actual: IntArray) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            if (i % 4 == 3) assertEquals("straight alpha sample $i", expected[i], actual[i])
            else assertEquals("unsigned RGB sample $i", expected[i].toDouble(), actual[i].toDouble(), 1.0)
        }
    }

    private companion object {
        const val Project = "Fixed Display P3 development"
        const val PinP3 = "Use Display P3 for development"
        const val SrgbSaved = "Saved 3 × 2 · 16-bit PNG • Original unchanged"
        const val AutomaticProfileSummary = "Source · Display P3   Interpreted · Display P3   Working · Automatic"
        const val FixedProfileSummary = "Source · Display P3   Interpreted · Display P3   Working · Display P3"

        // Independent linear red-channel Hermite and IEC transfer. The sRGB results
        // compose the W3C D65 matrices. Automatic converts before the curve, fixed after.
        val AutomaticSrgb = intArrayOf(
            48471, 21313, 8087, 12345, 65535, 0, 23230, 54001, 45435, 30500, 30500, 65535,
            0, 45694, 0, 0, 0, 20402, 43523, 32768, 65535, 30313, 31654, 20221
        )
        val FixedSrgb = intArrayOf(
            51880, 21062, 7745, 12345, 65535, 0, 23230, 54001, 48013, 29654, 30109, 65535,
            0, 45694, 0, 0, 0, 20396, 43522, 32768, 65535, 30313, 31654, 20221
        )
        val FixedP3 = intArrayOf(
            48192, 23000, 12000, 12345, 62000, 6550, 24000, 54001, 45435, 30500, 30500, 65535,
            20000, 45000, 12000, 0, 2009, 20000, 42000, 32768, 65535, 32768, 32770, 20221
        )
    }
}
