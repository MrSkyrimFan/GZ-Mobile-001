package com.greenezone.gzphotoeditor

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.util.Half
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularOutputProof
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.developedP3Bitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.pow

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
        val simulated = source.developedP3Bitmap(4, EditDocument(), proof, context.cacheDir) {}
        try {
            val expectedMarker = Color.valueOf(0xffff00cc.toInt()).convert(colorSpace)
            val displayedMarker = simulated.getColor(1, 0)
            assertEquals(expectedMarker.red(), displayedMarker.red(), .002f)
            assertEquals(expectedMarker.green(), displayedMarker.green(), .002f)
            assertEquals(expectedMarker.blue(), displayedMarker.blue(), .002f)
            assertEquals(0f, simulated.getColor(2, 0).alpha(), 0f)
        } finally {
            simulated.recycle()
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
