package com.greenezone.gzphotoeditor

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.net.Uri
import android.util.Half
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularOutputProof
import com.greenezone.gzphotoeditor.editor.RegularProofWarningRange
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.developedP3Bitmap
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class AndroidRegularWidePreviewTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun nativeWideBitmapRetainsP3MidtonesGamutAndPremultipliedCoverage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = RegularTiffSource.open(p3Tiff().inputStream())
        val colorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        fun encode(linear: Double) = if (linear <= .0031308) (12.92 * linear).toFloat()
            else (1.055 * linear.pow(1.0 / 2.4) - .055).toFloat()

        val wide = source.developedP3Bitmap(4, EditDocument(), null, context.cacheDir) {}
        try {
            assertEquals(Bitmap.Config.RGBA_F16, wide.config)
            assertEquals(colorSpace, wide.colorSpace)
            assertTrue(wide.hasAlpha())
            assertTrue(wide.isPremultiplied)
            assertEquals(3, wide.width)
            assertEquals(4, wide.height)
            val middle = wide.getColor(0, 0)
            assertEquals(colorSpace, middle.colorSpace)
            assertEquals(encode(.18), middle.red(), .0015f)
            assertEquals(encode(.45), middle.green(), .0015f)
            assertEquals(encode(.06), middle.blue(), .0015f)
            assertEquals(.5f, middle.alpha(), .0015f)
            val raw = ByteBuffer.allocate(wide.byteCount).order(ByteOrder.nativeOrder())
            wide.copyPixelsToBuffer(raw)
            assertEquals(encode(.18) * .5f, Half.toFloat(raw.getShort(0)), .0015f)
            assertEquals(encode(.45) * .5f, Half.toFloat(raw.getShort(2)), .0015f)
            assertEquals(.5f, Half.toFloat(raw.getShort(6)), .0015f)

            val green = wide.getColor(1, 0)
            assertEquals(0f, green.red(), .0001f)
            assertEquals(1f, green.green(), .0001f)
            assertEquals(0f, green.blue(), .0001f)
            val toLinearSrgb = ColorSpace.connect(colorSpace, ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB))
            val outside = toLinearSrgb.transform(floatArrayOf(green.red(), green.green(), green.blue()))
            assertTrue(outside[0] < -.2f && outside[1] > 1.03f && outside[2] < -.06f)
            assertEquals(0f, wide.getColor(2, 0).alpha(), 0f)
            assertEquals(0f, Half.toFloat(raw.getShort(16)), 0f)
        } finally {
            wide.recycle()
        }

        val proof = RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, markClipped = true)
        val expectedMarker = Color.valueOf(0xffff00cc.toInt()).convert(colorSpace)
        fun assertMarker(color: Color) {
            assertEquals(expectedMarker.red(), color.red(), .002f)
            assertEquals(expectedMarker.green(), color.green(), .002f)
            assertEquals(expectedMarker.blue(), color.blue(), .002f)
        }

        val simulated = source.developedP3Bitmap(4, EditDocument(), proof, context.cacheDir) {}
        try {
            assertMarker(simulated.getColor(1, 0))
            assertEquals(0f, simulated.getColor(2, 0).alpha(), 0f)
        } finally {
            simulated.recycle()
        }

        val working = RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, workingRange = true)
        val inRange = source.developedP3Bitmap(4, EditDocument(), working, context.cacheDir) {}
        try {
            val saturated = inRange.getColor(1, 0)
            assertEquals(0f, saturated.red(), .0001f)
            assertEquals(1f, saturated.green(), .0001f)
            assertEquals(0f, saturated.blue(), .0001f)
        } finally {
            inRange.recycle()
        }

        val exposed = EditDocument(grade = Grade(exposure = 2f))
        val clipped = source.developedP3Bitmap(4, exposed, working, context.cacheDir) {}
        try {
            val covered = clipped.getColor(0, 0)
            assertMarker(covered)
            assertEquals(.5f, covered.alpha(), .0015f)
            assertEquals(0f, clipped.getColor(2, 0).alpha(), 0f)
        } finally {
            clipped.recycle()
        }
    }

    @Test fun editorRequestsWideDisplayOrReportsFallbackAndPreservesExactNativeTiffExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = p3Tiff()
        val sentinel = RegularDngTestBytes.destinationSentinel
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.tiff("wide-preview-source", bytes)
            val output = fixture.tiff("wide-preview-output", sentinel)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(source)
                editor.exposureValue("+0.00")
                val active = editor.awaitRegular { it.uri == source }
                val initialWindow = window()
                compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText("Proof"))
                compose.onNodeWithText("Proof").assertIsEnabled().performClick()
                compose.onNodeWithText("Display P3 preview").assertIsDisplayed().performClick()
                val displayStatus = if (initialWindow.capable) "Display P3 SDR preview"
                    else "sRGB preview · Display P3 unavailable"
                editor.waitText(displayStatus)
                compose.onNodeWithTag("regular-display-preview-state").assertTextEquals(displayStatus)
                val requested = window()
                if (initialWindow.capable) {
                    assertTrue(requested.active)
                    assertEquals(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT, requested.mode)
                } else {
                    assertFalse(requested.active)
                    assertEquals(initialWindow.mode, requested.mode)
                }

                compose.onNodeWithText("sRGB", substring = false).assertIsEnabled().performClick()
                editor.waitText("Output proof · sRGB")
                editor.waitText(displayStatus)
                assertEquals(active, editor.awaitRegular { it.ownerId == active.ownerId })
                editor.sendTiff("Display P3", output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("16-bit TIFF", substring = true)
                assertArrayEquals(bytes, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(source))
                assertEquals(active, editor.awaitRegular { it.ownerId == active.ownerId })

                compose.onNodeWithText("Display P3 preview").assertIsEnabled().performClick()
                compose.onNodeWithTag("regular-display-preview-state").assertDoesNotExist()
                assertEquals(initialWindow.mode, window().mode)
            }
        }
    }

    @Test fun selectedWarningLimitChangesTheActualSoftProofWithoutChangingTiffExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = warningTiff()
        val sentinel = RegularDngTestBytes.destinationSentinel
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.tiff("warning-limits-source", bytes)
            val output = fixture.tiff("warning-limits-output", sentinel)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(source)
                editor.exposureValue("+0.00")
                val active = editor.awaitRegular { it.uri == source }
                compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText("Proof"))
                proofAction("Proof")
                proofAction("sRGB")
                editor.waitText("Output proof · sRGB")
                expectPreviewBands(SIMULATED)

                proofAction("Mark clipping")
                expectPreviewBands(expectedBands(0, 1, 2))
                selectWarningLimit("Both limits", "Above target white")
                expectPreviewBands(expectedBands(1, 2))
                selectWarningLimit("Above target white", "Below target black")
                expectPreviewBands(expectedBands(0, 2))

                proofAction("Mark clipping")
                expectPreviewBands(SIMULATED)
                proofAction("Mark clipping")
                compose.onNodeWithText("Warnings · Below target black", substring = false).assertExists()
                expectPreviewBands(expectedBands(0, 2))

                proofAction("Display P3")
                editor.waitText("Output proof · Display P3")
                // Every native P3 channel is in range. Display conversion to the current
                // sRGB screen cannot create a warning in a target that accepted the pixel.
                expectPreviewBands(SIMULATED)
                compose.onNodeWithText("Warnings · Below target black", substring = false).assertExists()
                proofAction("sRGB")
                expectPreviewBands(expectedBands(0, 2))
                assertEquals(active, editor.awaitRegular { it.ownerId == active.ownerId })

                editor.sendTiff("Display P3", output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("16-bit TIFF", substring = true)
                assertArrayEquals(bytes, fixture.read(output))
                assertArrayEquals(bytes, fixture.read(source))
                assertEquals(active, editor.awaitRegular { it.ownerId == active.ownerId })
            }
        }
    }

    @Test fun workingRangeSeparatesDevelopmentExcursionsFromOutputGamutAndPreservesDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceBytes = warningTiff()
        val sentinel = RegularDngTestBytes.destinationSentinel
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.tiff("working-range-source", sourceBytes)
            val markedOutput = fixture.tiff("working-range-marked", sentinel)
            val ordinaryOutput = fixture.tiff("working-range-off", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source }
                fun selectTool(label: String) {
                    compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText(label, substring = false))
                    proofAction(label)
                }
                fun workingRangeClick(): () -> Boolean = requireNotNull(
                    compose.onNodeWithText("Working range", substring = false).assertIsDisplayed().assertIsEnabled()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action
                )
                selectTool("Proof")
                val staleWorkingRange = workingRangeClick()
                val developTools = compose.onNodeWithTag("regular-develop-tools")
                compose.onNodeWithContentDescription("Collapse tools").assertIsEnabled().performTouchInput { click() }
                developTools.assertDoesNotExist()
                compose.onNodeWithContentDescription("Expand tools").assertIsEnabled().performTouchInput { click() }
                selectTool("Proof")
                val proofState = compose.onNodeWithTag("regular-output-proof-state")
                compose.runOnIdle { assertTrue(staleWorkingRange()) }
                proofState.assertDoesNotExist()

                val currentWorkingRange = workingRangeClick()
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                val toggleChrome = requireNotNull(canvas.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.runOnIdle {
                    assertTrue(toggleChrome())
                    assertTrue(currentWorkingRange())
                }
                developTools.assertDoesNotExist()
                canvas.assertIsDisplayed().performTouchInput { click() }
                selectTool("Proof")
                proofState.assertDoesNotExist()

                proofAction("Working range")
                editor.waitText("Working range · sRGB")
                expectPreviewBands(expectedBands(0, 1, 2))
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })

                selectTool("Color profile")
                proofAction("Convert working")
                val profile = "Use Display P3 for development"
                compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText(profile))
                proofAction(profile)
                val developed = editor.awaitRegular { it.ownerId == opened.ownerId &&
                    it.document.precisionProfile.convertedTo == RegularWorkingProfile.DISPLAY_P3 }
                assertEquals(listOf(opened.document), developed.history.undo)
                selectTool("Proof")
                editor.waitText("Working range · Display P3")
                expectPreviewBands(SIMULATED)
                proofAction("sRGB")
                proofAction("Mark clipping")
                editor.waitText("Output proof · sRGB")
                expectPreviewBands(expectedBands(0, 1, 2))
                proofAction("Working range")
                editor.waitText("Working range · Display P3")
                expectPreviewBands(SIMULATED)

                selectTool("Exposure")
                editor.setExposure(1f, "+1.00")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId &&
                    it.document.grade.exposure == 1f }
                assertEquals(listOf(opened.document, developed.document), exposed.history.undo)
                selectTool("Proof")
                editor.waitText("Working range · Display P3")
                val raised = intArrayOf(Color.rgb(0, 222, 0), Color.rgb(145, 255, 166),
                    Color.rgb(0, 255, 0), Color.rgb(188, 188, 188))
                val aboveWhite = raised.copyOf().apply {
                    this[1] = WARNING
                    this[2] = WARNING
                }
                expectPreviewBands(aboveWhite)
                selectWarningLimit("Both limits", "Below working black")
                expectPreviewBands(raised)
                selectWarningLimit("Below working black", "Above working white")
                expectPreviewBands(aboveWhite)
                assertEquals(exposed, editor.awaitRegular { it.ownerId == opened.ownerId })

                fun export(destination: Uri): ByteArray {
                    editor.sendTiff("Display P3", destination) {
                        assertArrayEquals(sentinel, fixture.read(destination))
                        val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                        assertEquals(opened.precision, request.precision)
                        assertEquals(exposed.document, request.edits)
                        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, request.tiffColorSpace)
                    }
                    editor.waitText("Saved 16 × 16 · 16-bit TIFF · Display P3", substring = true)
                    compose.waitUntil(15_000) {
                        journal.read(ExportWorkspace.PHOTO) == null && !fixture.read(destination).contentEquals(sentinel)
                    }
                    return fixture.read(destination)
                }

                val marked = export(markedOutput)
                proofAction("Off")
                compose.onNodeWithTag("regular-output-proof-state").assertDoesNotExist()
                expectPreviewBands(raised)
                assertArrayEquals(marked, export(ordinaryOutput))
                assertWorkingRangeDelivery(marked)
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertEquals(exposed, editor.awaitRegular { it.ownerId == opened.ownerId })
            }
        }
    }

    @Test fun wideRendererUsesTheSameTargetWarningLimitsBeforeTheDisplayOetf() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = RegularTiffSource.open(warningTiff().inputStream())
        val display = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val marker = Color.valueOf(WARNING).convert(display)
        val proof = RegularOutputProof(PrecisionTiff16.ColorSpace.SRGB, markClipped = true,
            warningRange = RegularProofWarningRange.ABOVE_WHITE)
        val bitmap = source.developedP3Bitmap(16, EditDocument(), proof, context.cacheDir) {}
        try {
            fun isMarker(at: Int): Boolean {
                val color = bitmap.getColor(at, 2)
                return abs(color.red() - marker.red()) < .002f && abs(color.green() - marker.green()) < .002f &&
                    abs(color.blue() - marker.blue()) < .002f
            }
            assertEquals(listOf(false, true, true, false), listOf(2, 6, 10, 14).map(::isMarker))
            assertEquals(1f, bitmap.getColor(6, 2).alpha(), 0f)
        } finally {
            bitmap.recycle()
        }
    }

    private fun proofAction(label: String) {
        val action = compose.onNodeWithText(label, substring = false)
        if (!action.isDisplayed()) action.performScrollTo()
        action.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
    }

    private fun selectWarningLimit(current: String, next: String) {
        proofAction("Warnings · $current")
        compose.onNodeWithText(current, substring = false).assertIsSelected()
        proofAction(next)
    }

    private fun expectPreviewBands(expected: IntArray) {
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        var observed = "Canvas not sampled."
        try {
            compose.waitUntil(15_000) {
                val node = canvas.fetchSemanticsNode()
                val side = minOf(node.size.width, node.size.height).toFloat()
                val clip = node.boundsInRoot
                val left = node.positionInRoot.x + (node.size.width - side) / 2f - clip.left
                val top = node.positionInRoot.y + (node.size.height - side) / 2f - clip.top
                val image = canvas.captureToImage()
                val pixels = image.toPixelMap()
                val y = (top + side * .25f).roundToInt()
                val xs = (0..3).map { (left + side * (it + .5f) / 4f).roundToInt() }
                observed = "viewport=${node.size}@${node.positionInRoot}, clip=$clip, sampled=($xs,$y)"
                if (y !in 0 until image.height || xs.any { it !in 0 until image.width }) {
                    return@waitUntil false
                }
                val actual = xs.map { pixels[it, y].toArgb() }
                observed += ", colors=${actual.map { it.toUInt().toString(16) }}"
                expected.indices.all { withinDisplayCode(actual[it], expected[it]) }
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Expected soft-proof bands ${expected.map { it.toUInt().toString(16) }}: $observed", timeout)
        }
    }

    private fun withinDisplayCode(color: Int, expected: Int): Boolean =
        Color.alpha(color) == 255 && abs(Color.red(color) - Color.red(expected)) <= 2 &&
            abs(Color.green(color) - Color.green(expected)) <= 2 && abs(Color.blue(color) - Color.blue(expected)) <= 2

    private fun expectedBands(vararg warningBands: Int): IntArray = IntArray(SIMULATED.size) { index ->
        if (index in warningBands) WARNING else SIMULATED[index]
    }

    private fun assertWorkingRangeDelivery(bytes: ByteArray) {
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun short(offset: Int) = data.getShort(offset).toInt() and 0xffff
        assertEquals(0x4949, short(0))
        assertEquals(42, short(2))
        val ifd = data.getInt(4)
        val fields = (0 until short(ifd)).associate { index ->
            val entry = ifd + 2 + 12 * index
            short(entry) to entry
        }
        fun value(tag: Int) = data.getInt(fields.getValue(tag) + 8)
        assertEquals(16, value(256))
        assertEquals(16, value(257))
        assertEquals(16 * 16 * 6, value(279))
        val depths = value(258)
        assertArrayEquals(intArrayOf(16, 16, 16), IntArray(3) { short(depths + 2 * it) })
        val icc = value(34675)
        val profile = bytes.copyOfRange(icc, icc + data.getInt(fields.getValue(34675) + 4))
        val hash = MessageDigest.getInstance("SHA-256").digest(profile).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", hash)

        // Independently invert the input transfer, multiply by two for +1 EV,
        // clamp to the output bound, and apply the TIFF output transfer.
        val expected = listOf(
            intArrayOf(0, 55_987, 0), intArrayOf(52_279, 65_535, 48_192),
            intArrayOf(0, 65_535, 0), intArrayOf(48_192, 48_192, 48_192)
        )
        val strip = value(273)
        expected.forEachIndexed { band, rgb ->
            val at = strip + (8 * 16 + 4 * band + 2) * 6
            for (channel in rgb.indices) {
                val actual = short(at + 2 * channel)
                val tolerance = if (rgb[channel] in 1..65_534) 1 else 0
                assertEquals("band ${band + 1}, channel ${channel + 1}", rgb[channel].toDouble(), actual.toDouble(),
                    tolerance.toDouble())
            }
        }
    }

    private fun warningTiff(): ByteArray {
        val destination = ByteArrayOutputStream()
        val profile = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val samples = floatArrayOf(0f, .35f, 0f, .3f, 1f, .25f, 0f, 1f, 0f, .25f, .25f, .25f)
        PrecisionTiff16.writeLinearRgb(16, 16, destination, profile, PrecisionWorkingProfiles.bytes(profile), hasAlpha = false) {
            _, row ->
            for (x in 0 until 16) {
                val start = (x / 4) * 3
                samples.copyInto(row, x * 3, start, start + 3)
            }
        }
        return destination.toByteArray()
    }

    private companion object {
        val WARNING = Color.rgb(255, 0, 204)
        // Independently multiply the W3C P3→XYZ→linear sRGB matrices, clamp and
        // encode one 8-bit sRGB display pixel per source band. Signs are below only,
        // above only, both, and inside, respectively.
        val SIMULATED = intArrayOf(Color.rgb(0, 163, 0), Color.rgb(105, 255, 121),
            Color.rgb(0, 255, 0), Color.rgb(137, 137, 137))
    }

    private data class WindowState(val capable: Boolean, val mode: Int, val active: Boolean)

    private fun window(): WindowState = compose.runOnIdle {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MainActivity>().single()
        val window = activity.window
        val decor = window.decorView
        val supported = activity.resources.configuration.isScreenWideColorGamut &&
            decor.isHardwareAccelerated && decor.display?.isWideColorGamut == true
        WindowState(supported, window.colorMode, window.isWideColorGamut)
    }

    private fun p3Tiff(): ByteArray {
        val destination = ByteArrayOutputStream()
        val profile = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val samples = floatArrayOf(
            .18f, .45f, .06f, .5f,
            0f, 1f, 0f, 1f,
            .4f, 1f, .1f, 0f
        )
        PrecisionTiff16.writeLinearRgb(3, 4, destination, profile, PrecisionWorkingProfiles.bytes(profile), hasAlpha = true) {
            _, row -> samples.copyInto(row)
        }
        return destination.toByteArray()
    }
}
