package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularDetailTest {
    @Test fun luminanceDenoisingMovesIsolatedNoiseTowardLocallyFlatLight() {
        val source = FloatArray(5 * 5 * 3) { if (it / 3 == 12) .22f else .20f }
        val neutral = row(source, 5, 5, 2, edits = RegularDetailEdits())
        assertArrayEquals(source.copyOfRange(30, 45), neutral, 0f)
        val reduced = row(source, 5, 5, 2, edits = RegularDetailEdits(luminanceNoise = 1f))
        assertTrue(reduced[6] in 0.2001f..0.2100f)
        assertEquals(reduced[6], reduced[7], 0f)
        assertEquals(reduced[6], reduced[8], 0f)

        val step = FloatArray(8 * 3) { if (it / 3 < 4) .12f else .70f }
        val preserved = row(step, 8, 1, 0, edits = RegularDetailEdits(luminanceNoise = 1f))
        assertTrue(preserved[9] in 0.12f..0.125f)
        assertTrue(preserved[12] in 0.692f..0.70f)
    }

    @Test fun chromaDenoisingRetainsLinearLuminanceAndSignedUnclippedChannels() {
        val source = FloatArray(7 * 3) { .21f }
        source[9] = .25f
        source[10] = (.21 - .04 * .212639 / .715169).toFloat()
        val output = row(source, 7, 1, 0, edits = RegularDetailEdits(colorNoise = 1f))
        assertTrue(output[9] in 0.212f..0.24f)
        assertEquals(.21, output[9] * .212639 + output[10] * .715169 + output[11] * .072192, 2e-6)
        val flat = floatArrayOf(1.5f, -.05f, .75f, 1.5f, -.05f, .75f)
        assertArrayEquals(flat, row(flat, 2, 1, 0,
            edits = RegularDetailEdits(luminanceNoise = 1f, colorNoise = 1f, sharpen = 1f)), 0f)
    }

    @Test fun localSharpenHasKnownLinearEdgeGainAndKeepsStraightAlpha() {
        val source = floatArrayOf(9f, 0f, 8f, 0f, .2f, .2f, .2f, .5f, .3f, .3f, .3f, 1f)
        val output = row(source, 3, 1, 0, true, RegularDetailEdits(sharpen = 1f))
        val low = (.2 - (.1 * .72 / (.5 + .72) - .0015) * .65).toFloat()
        val high = (.3 + (.1 * .72 * .5 / (1 + .72 * .5) - .0015) * .65).toFloat()
        assertArrayEquals(floatArrayOf(9f, 0f, 8f, 0f, low, low, low, .5f, high, high, high, 1f),
            output, 1e-7f)
    }

    @Test fun cancelledWorkDoesNotPublishPartialRowsAndRetriesAfterCacheReplacement() {
        val result = FloatArray(12) { -9f }
        var fail = true
        val detail = RegularDetail(4, 21, false, RegularDetailEdits(sharpen = .5f),
            PrecisionTiff16.ColorSpace.DISPLAY_P3) { y, values ->
            values.fill(y / 16f)
            if (fail && y == 10) throw IOException("cancelled source row")
        }
        assertThrows(IOException::class.java) { detail.writeRow(10, result) }
        assertArrayEquals(FloatArray(12) { -9f }, result, 0f)
        fail = false
        detail.writeRow(17, result)
        detail.writeRow(10, result)
        assertArrayEquals(FloatArray(12) { .625f }, result, 1e-6f)
    }

    @Test fun detailCodecKeepsLegacyPayloadsAndRejectsUnownedOrNoncanonicalChanges() {
        val neutral = EditDocument()
        val lens = neutral.copy(precisionLens = RegularLensEdits(edgeLight = .25f))
        val detail = lens.copy(precisionDetail = RegularDetailEdits(.7f, .45f, .23f))
        val neutralWire = EditDocumentCodec.encode(neutral)
        val lensWire = EditDocumentCodec.encode(lens)
        val detailWire = EditDocumentCodec.encode(detail)
        assertTrue(neutralWire.lineSequence().any { it == "version=1" })
        assertTrue(lensWire.lineSequence().any { it == "version=3" })
        assertTrue(detailWire.lineSequence().any { it == "version=4" })
        assertEquals(neutral, EditDocumentCodec.decode(neutralWire))
        assertEquals(lens, EditDocumentCodec.decode(lensWire))
        assertEquals(detail, EditDocumentCodec.decode(detailWire))
        assertNull(EditDocumentCodec.decode(detailWire.replace("version=4", "version=3")))
        assertNull(EditDocumentCodec.decode(detailWire.replace(detail.precisionDetail.wire(), "0,0,0")))
        assertNull(EditDocumentCodec.decode(detailWire.replace(detail.precisionLens.wire(), "0,0,0,0")))
        assertThrows(IllegalArgumentException::class.java) { EditDocumentCodec.encode(detail.copy(mirrored = true)) }
        assertThrows(IllegalArgumentException::class.java) { RegularDetailEdits(sharpen = -0f) }
    }

    @Test fun signedTextureMovesTheMidFrequencyBandWithoutChangingAlphaOrSharpen() {
        // IEC sRGB inverse transfer for codes 49152 and 32768, before detail.
        val inside = .5225393823471771f
        val outside = .2140482022981852f
        val alpha = 32_769f / 65_535f
        val source = FloatArray(5 * 5 * 4)
        for (y in 0..4) for (x in 0..4) {
            val offset = (y * 5 + x) * 4
            val transparent = x == 1 && y == 1
            val gray = when {
                transparent -> 1f
                x in 1..3 && y in 1..3 -> inside
                else -> outside
            }
            source.fill(gray, offset, offset + 3)
            source[offset + 3] = when {
                transparent -> 0f
                x == 2 && y == 2 -> alpha
                else -> 1f
            }
        }
        // The center sees 7 + alpha inner coverage, and 16 opaque outer samples.
        // Their weighted means and the midtone envelope give the independent linear reference.
        for ((edits, expected) in listOf(
            RegularDetailEdits() to inside,
            RegularDetailEdits(sharpen = 1f) to inside,
            RegularDetailEdits(texture = 1f) to .7056071388276345f,
            RegularDetailEdits(texture = -1f) to .33947162586671975f
        )) {
            val result = row(source, 5, 5, 2, alpha = true, edits = edits)
            assertArrayEquals(floatArrayOf(expected, expected, expected, alpha), result.copyOfRange(8, 12), 2e-7f)
            assertEquals(alpha, result[11], 0f)
        }
        val transparent = row(source, 5, 5, 1, alpha = true, edits = RegularDetailEdits(texture = -1f))
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 0f), transparent.copyOfRange(4, 8), 0f)
    }

    @Test fun fullWidthTextureRoundTripsThroughTheBoundedDevelopLookWire() {
        val negativeBand = RegularPrecisionGradeRgb(-1f, -1f, -1f)
        val curve = RegularPrecisionCurveEdits(.2f, .45f, .8f)
        val legacyDetail = RegularDetailEdits(1f, 1f, 1f)
        val legacy = EditDocument(
            grade = Grade(exposure = -.12345679f),
            precisionDetail = legacyDetail,
            precisionTone = RegularPrecisionToneEdits(
                highlightsEv = -.75f, shadowsEv = -.75f, contrast = -1f,
                colorGrade = RegularPrecisionColorGradeEdits(shadows = negativeBand, midtones = negativeBand),
                whitesEv = -.75f, blacksEv = -.75f, gamma = -1f
            ),
            precisionCurve = curve,
            precisionSaturation = RegularPrecisionSaturationEdits(-1f),
            precisionComponentCurves = RegularPrecisionChannelCurvesEdits(curve, curve, curve),
            precisionColorMixer = RegularPrecisionColorMixerEdits(List(ColorBand.entries.size) { ColorMix(-1f, -1f, -1f) })
        )
        val textured = legacy.copy(precisionDetail = legacyDetail.copy(texture = -1f))
        val name = "Texture"
        val look = RegularDevelopLook.capture(name, RegularWorkingProfile.SRGB, textured)
        val legacyLook = RegularDevelopLook.capture(name, RegularWorkingProfile.SRGB, legacy)
        assertEquals("1065353216,1065353216,1065353216", legacyDetail.wire())
        assertEquals(legacyDetail.wire() + ",-1082130432", textured.precisionDetail.wire())
        assertEquals(legacyLook.recipe().replace(
            "precision.detail=${legacyDetail.wire()}", "precision.detail=${textured.precisionDetail.wire()}"
        ), look.recipe())
        assertTrue(legacyLook.recipe().length in 2339..2350)
        assertTrue(look.recipe().length in 2351..2362)
        assertEquals(legacy, EditDocumentCodec.decode(legacyLook.recipe()))
        assertEquals(textured, EditDocumentCodec.decode(look.recipe()))
        assertEquals(textured, look.applyTo(EditDocument()))
        assertTrue(ProPrecisionBridge.supportsLinkedFinish(textured))
        assertEquals(textured.precisionDetail, ProPrecisionBridge.layerColorRecipe(textured)?.precisionDetail)
        assertNull(RegularDetailEdits.read(legacyDetail.wire() + ",0"))
        assertNull(RegularDetailEdits.read(legacyDetail.wire() + ",-2147483648"))
        assertThrows(IllegalArgumentException::class.java) { legacyDetail.copy(texture = 1.01f) }

        val library = (0 until 20).map { index ->
            val fullName = "青".repeat(26) + index.toString().padStart(2, '0')
            RegularDevelopLook.capture(fullName, RegularWorkingProfile.SRGB, textured)
        }
        val bytes = RegularDevelopLooks.encode(library)
        assertTrue(bytes.size <= 49 * 1024)
        val reopened = RegularDevelopLooks.decode(bytes)
        assertEquals(library, reopened)
        assertArrayEquals(bytes, RegularDevelopLooks.encode(reopened))
    }

    private fun row(
        source: FloatArray, width: Int, height: Int, y: Int, alpha: Boolean = false, edits: RegularDetailEdits
    ): FloatArray {
        val stride = width * if (alpha) 4 else 3
        val effect = RegularDetail(width, height, alpha, edits, PrecisionTiff16.ColorSpace.SRGB) { line, out ->
            source.copyInto(out, startIndex = line * stride, endIndex = (line + 1) * stride)
        }
        return FloatArray(stride).also { effect.writeRow(y, it) }
    }
}
