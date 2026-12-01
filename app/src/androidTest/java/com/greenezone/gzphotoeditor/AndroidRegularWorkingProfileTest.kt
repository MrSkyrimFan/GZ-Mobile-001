package com.greenezone.gzphotoeditor

import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularWorkingProfileTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun assignAndConvertUseRealHistoryProofAndManagedTiffAfterNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = sampleSrgbTiff()
        val captured = PrecisionTiff16Reader.read(bytes.inputStream())
        val assigned = EditDocument(precisionProfile =
            RegularProfileEdits(assignedSource = RegularWorkingProfile.DISPLAY_P3))
        val converted = EditDocument(precisionProfile =
            RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3))
        val sentinel = byteArrayOf(31, 62, 100, 33)

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.tiff("profile-source", bytes)
            val assignOutput = fixture.tiff("profile-assigned", sentinel)
            val convertOutput = fixture.tiff("profile-converted", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(input)
                val original = editor.awaitRegular { it.uri == input && it.precision == captured.identity }
                assertEquals(RegularPrecisionFormat.TIFF16, original.precisionFormat)
                assertEquals(EditDocument(), original.document)
                selectTool("Color profile")
                chooseProfile("Assign Display P3")
                val afterAssign = editor.awaitRegular { it.ownerId == original.ownerId && it.document == assigned }
                assertEquals(listOf(EditDocument()), afterAssign.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == EditDocument() }
                editor.redo()
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == assigned }

                selectTool("Proof")
                compose.onNodeWithText("sRGB", substring = false).assertIsEnabled().performClick()
                compose.onNodeWithText("Mark clipping", substring = false).assertIsEnabled().performClick()
                editor.waitText("Output proof · sRGB")
                editor.sendTiff("Display P3", assignOutput) {
                    assertArrayEquals(sentinel, fixture.read(assignOutput))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(assigned, request.edits)
                    assertEquals(captured.identity, request.precision)
                }
                editor.waitText("16-bit TIFF · Display P3", substring = true)
                val assignedFrame = PrecisionTiff16Reader.read(fixture.read(assignOutput).inputStream())
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, assignedFrame.info.colorSpace)
                for (x in 0..1) for (channel in 0..3) {
                    assertEquals(captured.sample(x, 0, channel), assignedFrame.sample(x, 0, channel))
                }

                selectTool("Color profile")
                chooseProfile("Use source profile")
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == EditDocument() }
                compose.onNodeWithText("Convert working", substring = false).assertIsDisplayed().performClick()
                chooseProfile("Convert to Display P3")
                val afterConvert = editor.awaitRegular { it.ownerId == original.ownerId && it.document == converted }
                assertEquals(assigned, afterConvert.history.undo[afterConvert.history.undo.size - 2])
                editor.saveProject(PROJECT)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(converted, project.content.document)
                editor.awaitRegular { it.savedRef == project.project && it.document == converted && it.clean == converted }
            }

            fixture.withEditor(compose) { editor ->
                val resumed = editor.awaitRegular { it.savedRef != null && it.uri == input && it.document == converted }
                assertEquals(captured.identity, resumed.precision)
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular { it.savedRef != null && it.uri == input && it.document == converted &&
                    it.ownerId != resumed.ownerId }
                assertEquals(captured.identity, reopened.precision)
                selectTool("Color profile")
                editor.waitText("Source · sRGB   Interpreted · sRGB   Working · Display P3")
                editor.sendTiff("Display P3", convertOutput) {
                    assertArrayEquals(sentinel, fixture.read(convertOutput))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(converted, request.edits)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, request.tiffColorSpace)
                }
                editor.waitText("16-bit TIFF · Display P3", substring = true)
                val convertedFrame = PrecisionTiff16Reader.read(fixture.read(convertOutput).inputStream())
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, convertedFrame.info.colorSpace)
                assertNotEquals(captured.sample(0, 0, 0), convertedFrame.sample(0, 0, 0))
                assertEquals(captured.sample(0, 0, 3), convertedFrame.sample(0, 0, 3))
            }
            assertArrayEquals(bytes, fixture.read(input))
        }
    }

    @Test fun proofMarksOnlyTheSelectedGamutLimitsAndKeepsTheExactManagedTiff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 96
        val height = 32
        val space = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val source = ByteArrayOutputStream().also { output ->
            val patches = listOf(
                floatArrayOf(.25f, .25f, .25f),
                floatArrayOf(.97f, .45f, .35f),
                floatArrayOf(.20f, .80f, .05f)
            )
            PrecisionTiff16.writeLinearRgb(width, height, output, space, PrecisionWorkingProfiles.bytes(space)) { _, row ->
                for (x in 0 until width) patches[x / (width / 3)].copyInto(row, x * 3)
            }
        }.toByteArray()
        val sentinel = byteArrayOf(12, 48, 93)
        // Independent W3C Display P3 → XYZ D65 → sRGB. The center patch exceeds red 1
        // (1.08697) and the right patch falls below blue 0 (-.01192). Each clips one limit.
        val display = intArrayOf(Color.rgb(137, 137, 137), Color.rgb(255, 175, 155), Color.rgb(72, 234, 0))
        val warning = Color.rgb(255, 0, 204)
        val captured = PrecisionTiff16Reader.read(source.inputStream()).identity
        fun assertChart(vararg marked: Int) {
            val preview = compose.onNodeWithContentDescription(
                "Photo editing canvas. Tap to hide or show tools.", substring = false
            ).assertIsDisplayed().captureToImage().toPixelMap()
            val fittedWidth = minOf(preview.width.toFloat(), preview.height * width.toFloat() / height)
            val left = (preview.width - fittedWidth) / 2f
            for (patch in display.indices) {
                val x = (left + (patch + .5f) * fittedWidth / 3f).toInt()
                val actual = preview[x, preview.height / 2].toArgb()
                if (patch in marked) assertEquals("Warning patch $patch", warning, actual)
                else {
                    val expected = display[patch]
                    assertEquals("Opaque patch $patch", 255, Color.alpha(actual))
                    assertEquals("Red patch $patch", Color.red(expected).toDouble(), Color.red(actual).toDouble(), 2.0)
                    assertEquals("Green patch $patch", Color.green(expected).toDouble(), Color.green(actual).toDouble(), 2.0)
                    assertEquals("Blue patch $patch", Color.blue(expected).toDouble(), Color.blue(actual).toDouble(), 2.0)
                }
            }
        }
        fun proofChoice(label: String) {
            compose.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performClick()
        }

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.tiff("proof-gamut-chart", source)
            val output = fixture.tiff("proof-gamut-export", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(input)
                val baseline = editor.awaitRegular { it.uri == input && it.precision == captured }
                selectTool("Proof")
                proofChoice("Display P3")
                proofChoice("Mark clipping")
                editor.waitText("Output proof · Display P3")
                assertChart()

                proofChoice("sRGB")
                editor.waitText("Output proof · sRGB")
                assertChart(1, 2)
                proofChoice("Warnings · Both limits")
                proofChoice("Above target white")
                editor.waitText("Output proof · sRGB")
                assertChart(1)
                proofChoice("Warnings · Above target white")
                proofChoice("Below target black")
                editor.waitText("Output proof · sRGB")
                assertChart(2)

                editor.sendTiff("Display P3", output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(captured, request.precision)
                    assertEquals(EditDocument(), request.edits)
                    assertEquals(space, request.tiffColorSpace)
                }
                editor.waitText("Saved 96 × 32 · 16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val exported = fixture.read(output)
                assertArrayEquals(source, exported)
                val frame = PrecisionTiff16Reader.read(exported.inputStream())
                assertEquals(space, frame.info.colorSpace)
                val encoded = arrayOf(intArrayOf(35_199, 35_199, 35_199), intArrayOf(64_663, 45_967, 41_039),
                    intArrayOf(31_754, 59_396, 16_240))
                for (patch in encoded.indices) {
                    assertArrayEquals(encoded[patch], IntArray(3) { frame.sample(16 + patch * 32, 16, it) })
                }
                proofChoice("Off")
                compose.onNodeWithTag("regular-output-proof-state").assertDoesNotExist()
                assertEquals(baseline, editor.awaitRegular { it.ownerId == baseline.ownerId && it.uri == input })
            }
            assertArrayEquals(source, fixture.read(input))
        }
    }

    private fun selectTool(label: String) {
        val tools = compose.onNodeWithTag("regular-develop-tools")
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        // The durable TIFF owner can appear before the visible Develop controls finish mounting.
        compose.waitUntil(15_000) { tools.isDisplayed() }
        val match = hasText(label, substring = false)
        tools.performScrollToNode(match)
        val tool = compose.onNode(match and isEnabled())
        compose.waitUntil((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)) { tool.isDisplayed() }
        tool.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun chooseProfile(label: String) {
        compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText(label))
        compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()
    }

    private fun sampleSrgbTiff(): ByteArray = ByteArrayOutputStream().also { output ->
        val profile = PrecisionTiff16.ColorSpace.SRGB
        PrecisionTiff16.writeLinearRgb(2, 2, output, profile, PrecisionWorkingProfiles.bytes(profile),
            hasAlpha = true) { _, row ->
            floatArrayOf(.40f, .15f, .07f, .36f, .99f, .02f, 0f, .81f).copyInto(row)
        }
    }.toByteArray()

    private companion object {
        const val PROJECT = "Profile conversion fixture"
    }
}
