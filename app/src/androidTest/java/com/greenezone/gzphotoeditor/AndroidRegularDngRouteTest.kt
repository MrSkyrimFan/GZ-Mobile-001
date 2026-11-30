package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualDngOpenExposureHistoryAndPng16ExportSurviveNamedReopen() =
        verifyCalibratedDngRoute(RegularDngTestBytes.supported(), RegularDngTestBytes.identity)

    @Test fun actualLosslessJpegDngOpensExportsExactPng16AndReopensWithItsCompressedIdentity() =
        verifyCalibratedDngRoute(RegularDngTestBytes.losslessJpeg(), RegularDngTestBytes.losslessJpegIdentity)

    @Test fun actualDngUsesCapturedAnalogBalanceAndMatchingIndividualCalibrationThroughNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.individualCalibration(),
            RegularDngTestBytes.individualCalibrationIdentity,
            // In this TIFF both CM's diagonal and AsShotNeutral are (1/2, 1, 3/4).
            // Independently expand AB × CC × CM, then Bradford and sRGB at -1 EV.
            intArrayOf(20_486, 30_328, 45_707)
        )

    @Test fun actualDngUsesForwardMatrixWhiteThroughExactNamedReopenAndNativePng() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.forwardMatrix(),
            RegularDngTestBytes.forwardMatrixIdentity,
            // Use this TIFF's captured neutral for reference-white ratios,
            // then apply its diagonal D50 matrix and Bradford adaptation.
            intArrayOf(29_385, 32_571, 50_114)
        )

    @Test fun actualLinearizedDngDevelopsStoredCodesIntoVerifiedPng16AndReopensItsSource() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.linearizedSensor(),
            RegularDngTestBytes.linearizationIdentity,
            // Normalized green = (450 - 64)/(1024 - 64). The fixture neutral is
            // proportional to camera RGB, so Bradford maps it to gray at sRGB D65.
            // A -1 EV step multiplies by .5 before the sRGB transfer and rounding.
            intArrayOf(31_830, 31_830, 31_830)
        )

    @Test fun actualDngAppliesSignedBlackAxesThroughPng16AndRejectsMalformedReplacement() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.blackDeltas(),
            RegularDngTestBytes.blackDeltasIdentity,
            // The brightest black phase is 110 + 15.5 + 4.5 = 130.
            // Each Bayer site stores its own black plus a channel signal in the
            // captured neutral ratios. D65 gray before the transfer is 386 / 894 / 2.
            intArrayOf(32898, 32898, 32898),
            malformedReplacement = RegularDngTestBytes.invalidBlackDeltas()
        )

    @Test fun actualPackedTwelveBitStripsUseRowPaddingAndDefaultWhiteThroughNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedTwelve(),
            RegularDngTestBytes.packedTwelveIdentity,
            // The independently packed sensor uses black 64, a G residual of
            // 1,250 and a neutral-proportional mosaic. Default white is 4,095.
            // D65 gray at -1 EV is 1250 / (4095 - 64) / 2 before the sRGB transfer.
            intArrayOf(28_195, 28_195, 28_195)
        )

    @Test fun actualPackedFourteenBitTileUsesDefaultWhiteAndRejectsShortReplacement() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedFourteen(),
            RegularDngTestBytes.packedFourteenIdentity,
            // The full physical tile uses black 128 and a G residual of 3,000.
            // D65 gray at -1 EV is 3000 / (16383 - 128) / 2, with default white from 14 bits.
            intArrayOf(22_012, 22_012, 22_012),
            malformedReplacement = RegularDngTestBytes.invalidPackedTile()
        )

    @Test fun actualDngWithCapturedWhiteChromaticityRetainsCalibratedPngAndNamedIdentity() {
        val source = whiteChromaticityDng(1, 3, 1, 3)
        val identity = RegularPrecisionSource.Identity(
            "e2e3511b7b41ccaabc59b6eb56dc0062644106c3f970219d5bddf2c33f1d4518", 498L, 3, 4
        )
        // CIE x=y=1/3 gives unit XYZ. The existing camera matrix's diagonal maps
        // that to neutral (1/2, 1, 3/4), so the independent reference RGB16 stays exact.
        verifyCalibratedDngRoute(source, identity, malformedReplacement = whiteChromaticityDng(9, 10, 1, 2))
    }

    private fun whiteChromaticityDng(xn: Int, xd: Int, yn: Int, yd: Int): ByteArray =
        RegularDngTestBytes.supported().apply {
            val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(50_728, tiff.getShort(250).toInt() and 65_535)
            assertEquals(408, tiff.getInt(258))
            tiff.putShort(250, 50_729.toShort()).putInt(254, 2)
            tiff.position(408)
            tiff.putInt(xn).putInt(xd).putInt(yn).putInt(yd)
        }

    @Test fun actualDngGainMapSurvivesNamedReopenAndKeepsMalformedReplacementOut() {
        val input = dngWithActiveGain(.5f)
        val identity = RegularPrecisionSource.Identity(
            "994b1be8d868e34f5fec181c49c99d4972e7b31ef622a72c791656440511403d", 892L, 3, 4
        )
        // Native camera RGB is (.25, .5, .75) before the .5 gain. Calibrate with
        // the fixture matrix and captured white, then apply another .5 at -1 EV.
        verifyCalibratedDngRoute(input, identity, intArrayOf(18_529, 25_941, 36_393),
            malformedReplacement = dngWithActiveGain(Float.NaN))
    }

    private fun dngWithActiveGain(gain: Float): ByteArray {
        val original = RegularDngTestBytes.supported()
        val tiff = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val originalDirectory = tiff.getInt(4)
        val fields = tiff.getShort(originalDirectory).toInt()
        val newDirectory = original.size
        val newField = newDirectory + 2 + fields * 12
        val payload = newField + 12 + 4
        val listLength = 100
        val enlarged = original.copyOf(payload + listLength)
        original.copyInto(enlarged, newDirectory + 2, originalDirectory + 2, originalDirectory + 2 + fields * 12)
        val data = ByteBuffer.wrap(enlarged).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(4, newDirectory).putShort(newDirectory, (fields + 1).toShort())
        data.position(newField)
        data.putShort(51_009.toShort()).putShort(7).putInt(listLength).putInt(payload).putInt(0)
        data.order(ByteOrder.BIG_ENDIAN)
        data.putInt(1).putInt(9).putInt(0x01030000).putInt(0).putInt(80)
        data.putInt(0).putInt(0).putInt(4).putInt(3)
        data.putInt(0).putInt(1).putInt(1).putInt(1)
        data.putInt(1).putInt(1).putDouble(1.0).putDouble(1.0).putDouble(0.0).putDouble(0.0)
        data.putInt(1).putFloat(gain)
        check(!data.hasRemaining())
        return enlarged
    }

    private fun verifyCalibratedDngRoute(
        sourceBytes: ByteArray,
        identity: RegularPrecisionSource.Identity,
        minusOneEv: IntArray = RegularDngTestBytes.standardMinusOneEv,
        malformedReplacement: ByteArray? = null
    ) {
        assertEquals(identity.byteLength, sourceBytes.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(sourceBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("source", sourceBytes)
            val ordinaryBytes = RegularDngTestBytes.regularPng()
            val ordinary = fixture.png("ordinary", ordinaryBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("output", sentinel)
            val initial = EditDocument()
            val reduced = EditDocument(grade = Grade(exposure = -1f))

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(initial, opened.document)
                assertTrue(opened.history.undo.isEmpty())

                editor.setExposure(-1f, "-1.00")
                editor.undo()
                editor.exposureValue("+0.00")
                editor.redo()
                editor.exposureValue("-1.00")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == reduced }
                assertEquals(listOf(initial), edited.history.undo)
                assertTrue(edited.history.redo.isEmpty())
                assertEquals(identity, edited.precision)

                editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                val nativePng = fixture.read(output)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(nativePng, minusOneEv)
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(sourceBytes, fixture.read(source))

                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(source, saved.content.image)
                assertEquals(reduced, saved.content.document)
                val manifest = requireNotNull(saved.content.linkedWork)
                val savedState = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> requireNotNull(result.value.regular)
                        is NativeWorkResult.Failed -> error("Named DNG manifest could not be loaded: " + result.reason)
                    }
                }
                assertEquals(RegularPrecisionFormat.DNG, savedState.precisionFormat)
                assertEquals(identity, savedState.precision)
                assertEquals(saved.project, savedState.savedRef)
                assertEquals(reduced, savedState.clean)
                assertEquals(listOf(initial), savedState.history.undo)
                val savedWorking = editor.awaitRegular { it.savedRef == saved.project && it.clean == reduced }

                if (malformedReplacement != null) {
                    val bad = fixture.sensor("malformed", malformedReplacement)
                    editor.openDng(bad)
                    editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(savedWorking, editor.awaitRegular { it.ownerId == savedWorking.ownerId })
                    assertArrayEquals(malformedReplacement, fixture.read(bad))
                    assertArrayEquals(sourceBytes, fixture.read(source))
                    assertArrayEquals(nativePng, fixture.read(output))
                }

                editor.openOrdinary(ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val other = editor.awaitRegular { it.uri == ordinary }
                assertNull(other.precision)
                assertEquals(initial, other.document)
                editor.openProject(PROJECT)
                editor.exposureValue("-1.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val reopened = editor.awaitRegular {
                    it.savedRef == saved.project && it.uri == source && it.precision == identity
                }
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertNotEquals(savedWorking.ownerId, reopened.ownerId)
                assertNotEquals(other.ownerId, reopened.ownerId)
                assertEquals(reduced, reopened.document)
                assertEquals(reduced, reopened.clean)
                assertEquals(listOf(initial), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(ordinaryBytes, fixture.read(ordinary))
                assertArrayEquals(nativePng, fixture.read(output))
                editor.assertLaunchCounts(dng = if (malformedReplacement == null) 1 else 2, ordinary = 1, destination = 1)
            }
        }
    }

    private companion object {
        const val PROJECT = "Named calibrated DNG fixture"
    }
}
