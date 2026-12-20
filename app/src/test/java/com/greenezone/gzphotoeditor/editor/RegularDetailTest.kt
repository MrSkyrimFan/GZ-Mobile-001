package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun expandedDevelopLookRecipesRoundTripAtTheFullLibrarySize() {
        val negativeBand = RegularPrecisionGradeRgb(-.5f, -.5f, -.5f)
        val curve = RegularPrecisionCurveEdits(.2f, .45f, .8f)
        val document = EditDocument(
            grade = Grade(exposure = -1f),
            precisionTone = RegularPrecisionToneEdits(
                highlightsEv = -.5f, shadowsEv = -.5f, contrast = -.5f,
                colorGrade = RegularPrecisionColorGradeEdits(negativeBand, negativeBand, negativeBand),
                whitesEv = -.5f, blacksEv = -.5f, gamma = -.5f
            ),
            precisionCurve = curve,
            precisionComponentCurves = RegularPrecisionChannelCurvesEdits(curve, curve, curve),
            precisionSaturation = RegularPrecisionSaturationEdits(-.5f),
            precisionColorMixer = RegularPrecisionColorMixerEdits(
                List(ColorBand.entries.size) { index ->
                    if (index == ColorBand.RED.ordinal) ColorMix(hue = -.5f) else ColorMix()
                }
            )
        )
        val base = RegularDevelopLook.capture("Combined", RegularWorkingProfile.SRGB, document)
        assertEquals(2_321, base.recipe().length)
        val baseBytes = RegularDevelopLooks.encode(listOf(base))
        assertEquals(6, baseBytes[5].toInt())
        assertTrue(baseBytes.size < 50_176)
        val validation = RegularDevelopLooks.recoveryValidation
        assertEquals(50_720L, validation.maxBytes)
        assertTrue(validation.isValid(baseBytes))
        RegularDevelopLooks.validateRecoveryPayload(baseBytes)
        assertEquals(document, RegularDevelopLooks.decode(baseBytes).single().applyTo(EditDocument()))
        val unknownFlags = singleDevelopLookWire(6, base, flags = 8)
        assertFalse(validation.isValid(unknownFlags))
        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.validateRecoveryPayload(unknownFlags)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.validateRecoveryPayload(singleDevelopLookWire(6, base, flags = 6))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.validateRecoveryPayload(baseBytes.copyOf(6))
        }

        val withExtras = document.copy(
            precisionDetail = RegularDetailEdits(.5f, .5f, .5f, texture = -.5f),
            precisionWhiteBalance = RegularWhiteBalanceEdits(-.5f, -.5f)
        )
        val library = List(20) { index ->
            val name = "青".repeat(27) + ('一' + index)
            RegularDevelopLook.capture(name, RegularWorkingProfile.SRGB, withExtras)
        }
        assertTrue(library.all { it.recipe().length == 2_430 })
        val expandedBytes = RegularDevelopLooks.encode(library)
        assertEquals(6, expandedBytes[5].toInt())
        // Every name consumes 84 modified UTF-8 bytes and all 20 records are present.
        assertEquals(50_480, expandedBytes.size)
        assertTrue(validation.isValid(expandedBytes))
        RegularDevelopLooks.validateRecoveryPayload(expandedBytes)
        val reopened = RegularDevelopLooks.decode(expandedBytes)
        assertEquals(library, reopened)
        assertTrue(reopened.all { it.applyTo(EditDocument()) == withExtras })
        assertArrayEquals(expandedBytes, RegularDevelopLooks.encode(reopened))
        assertThrows(IllegalArgumentException::class.java) { RegularDevelopLooks.encode(library + base) }

        val prior = RegularDevelopLook.capture(
            "Existing RAW", RegularWorkingProfile.SRGB,
            EditDocument(grade = Grade(exposure = .5f)), raw = true
        )
        val priorBytes = singleDevelopLookWire(5, prior, flags = 4)
        val storedPrior = RegularDevelopLooks.decode(priorBytes).single()
        val mixed = RegularDevelopLooks.encode(listOf(storedPrior, library.first()))
        assertEquals(6, mixed[5].toInt())
        val reopenedMixed = RegularDevelopLooks.decode(mixed)
        assertEquals(listOf(prior, library.first()), reopenedMixed)
        assertArrayEquals(priorBytes, RegularDevelopLooks.encode(listOf(reopenedMixed.first())))
    }

    @Test fun developLookLibraryPreservesCanonicalV1ThroughV5AndRejectsNoncanonicalV6() {
        val profile = RegularWorkingProfile.SRGB
        val base = EditDocument(grade = Grade(exposure = .5f))
        val basic = RegularDevelopLook.capture("Basic", profile, base)
        val detail = RegularDevelopLook.capture(
            "Detail", profile, base.copy(precisionDetail = RegularDetailEdits(sharpen = .5f))
        )
        val whiteBalance = RegularDevelopLook.capture(
            "White balance", profile, base.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(.5f, 0f))
        )
        val explicit = RegularDevelopLook.capture(
            "Clear Detail", profile, base, setOf(RegularCatalogAdjustments.Scope.DETAIL)
        )
        val raw = RegularDevelopLook.capture("RAW", profile, base, raw = true)
        val oldFormats = listOf(basic to 0, detail to 0, whiteBalance to 0, explicit to 1, raw to 4)
        for ((index, case) in oldFormats.withIndex()) {
            val (look, flags) = case
            val bytes = singleDevelopLookWire(index + 1, look, flags)
            assertTrue(RegularDevelopLooks.recoveryValidation.isValid(bytes))
            RegularDevelopLooks.validateRecoveryPayload(bytes)
            assertArrayEquals(bytes, RegularDevelopLooks.encode(listOf(look)))
            assertEquals(listOf(look), RegularDevelopLooks.decode(bytes))
        }

        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.validateRecoveryPayload(singleDevelopLookWire(6, basic, flags = 0))
        }
        val legacyBytes = singleDevelopLookWire(1, basic, flags = 0)
        val oversizedBody = legacyBytes.copyOfRange(0, legacyBytes.size - 32).copyOf(50_177 - 32)
        val oversizedLegacy = oversizedBody + MessageDigest.getInstance("SHA-256").digest(oversizedBody)
        assertFalse(RegularDevelopLooks.recoveryValidation.isValid(oversizedLegacy))
        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.validateRecoveryPayload(oversizedLegacy)
        }
        assertThrows(IOException::class.java) {
            RegularDevelopLooks.decode(singleDevelopLookWire(7, basic, flags = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularDevelopLooks.decode(ByteArray(50_721))
        }
    }

    private fun singleDevelopLookWire(version: Int, look: RegularDevelopLook, flags: Int): ByteArray {
        val stream = ByteArrayOutputStream()
        DataOutputStream(stream).use { output ->
            output.writeInt(0x475a444c)
            output.writeShort(version)
            output.writeShort(1)
            output.writeUTF(look.name)
            output.writeByte(1) // These looks use unmodified sRGB.
            output.writeByte(0)
            output.writeByte(0)
            if (version >= 4) output.writeByte(flags)
            output.writeUTF(look.recipe())
        }
        val body = stream.toByteArray()
        return body + MessageDigest.getInstance("SHA-256").digest(body)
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
