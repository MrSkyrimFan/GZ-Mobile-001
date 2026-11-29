package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionColorMixerRecipeTest {
    private val redLight = RegularPrecisionColorMixerEdits.NEUTRAL.withBand(ColorBand.RED, ColorMix(luminance = 1f))

    @Test fun v22PreservesEarlierV16ThroughV21AndAcceptsOnlyTheExactSelectedSuffix() {
        val straighten = EditDocument(
            grade = Grade(exposure = -.25f),
            precisionLens = RegularLensEdits(redShift = .15f),
            precisionDetail = RegularDetailEdits(sharpen = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .25f, horizontal = -.5f, straighten = 12f)
        )
        val whiteBalance = straighten.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(.2f, -.4f))
        val tone = whiteBalance.copy(precisionTone = RegularPrecisionToneEdits(-.75f, .75f))
        val master = tone.copy(precisionCurve = RegularPrecisionCurveEdits(.5f, .5f, .75f))
        val saturation = master.copy(precisionSaturation = RegularPrecisionSaturationEdits(.5f))
        val components = saturation.copy(precisionComponentCurves =
            RegularPrecisionChannelCurvesEdits(blue = RegularPrecisionCurveEdits(.125f, .5f, .75f)))
        val mixer = "precision.colorMixer=" + "00000000000000003f800000" + "0".repeat(7 * 24)
        for ((index, prior) in listOf(straighten, whiteBalance, tone, master, saturation, components).withIndex()) {
            val version = 16 + index
            val old = EditDocumentCodec.encode(prior)
            assertTrue(old.lineSequence().contains("version=$version"))
            val document = prior.copy(precisionColorMixer = redLight)
            val wire = EditDocumentCodec.encode(document)
            assertTrue(wire.lineSequence().contains("version=22"))
            assertTrue(wire.lineSequence().contains(mixer))
            assertEquals(old, wire.replace("\n$mixer", "").replace("version=22", "version=$version"))
            assertEquals(prior, EditDocumentCodec.decode(old))
            assertEquals(document, EditDocumentCodec.decode(wire))
            assertEquals(document, EditDocumentCodec.decodeSelectedRecipe(PREFIX + wire, PREFIX.length))
            assertNull(EditDocumentCodec.decodeSelectedRecipe(PREFIX + wire + "\n", PREFIX.length))
            assertNull(EditDocumentCodec.decode(wire.replace("version=22", "version=$version")))
            assertNull(EditDocumentCodec.decode(old.replace("version=$version", "version=22")))
        }
    }

    @Test fun mixerOnlyWireRejectsInvalidRecordsAndUnverifiedStyleScopeBeforeReencoding() {
        val edit = EditDocument(precisionColorMixer = redLight)
        val wire = EditDocumentCodec.encode(edit)
        val field = wire.lineSequence().single { it.startsWith("precision.colorMixer=") }
        val key = "precision.colorMixer="
        assertEquals(edit, EditDocumentCodec.decode(wire))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "$field\n$field")))
        assertNull(EditDocumentCodec.decode(wire.replace(field, key + "0".repeat(192))))
        assertNull(EditDocumentCodec.decode(wire.replace(field, key + "f".repeat(192))))
        assertNull(EditDocumentCodec.decode(wire.replace(field, key + "0".repeat(191))))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "$field\nprecision.unrecognized=1")))
        assertTrue(wire.lineSequence().contains("control.Contrast=0.0"))
        val forged = wire.replace("control.Contrast=0.0", "control.Contrast=0.4")
        assertNull(EditDocumentCodec.decode(forged))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(PREFIX + forged, PREFIX.length))
        assertThrows(IllegalArgumentException::class.java) {
            EditDocumentCodec.encode(edit.copy(grade = Grade(contrast = .4f)))
        }
    }

    @Test fun developedRowsUseGlobalSaturationThenTheMixerAndAutoToneKeepsMeteringBeforeBoth() {
        val input = Base64.getDecoder().decode(RED_PNG)
        val source = input.inputStream().use { RegularPrecisionSource.open(it) }
        val original = EditDocument()
        val mixed = original.copy(precisionColorMixer = redLight)
        val gray = original.copy(precisionSaturation = RegularPrecisionSaturationEdits(-1f))
        val grayThenMixer = gray.copy(precisionColorMixer = redLight)

        // IEC decoding of (24000,14000,14000) gives first RGB (0.11040965, .03751031, .03751031).
        // The mixer alone doubles that pure red ray; an achromatic preceding row bypasses it.
        assertArrayEquals(floatArrayOf(.22081931f, .07502061f, .07502061f, 1f),
            row(source, mixed).copyOfRange(0, 4), .0000001f)
        val grays = row(source, gray)
        assertArrayEquals(floatArrayOf(.05301155f, .05301155f, .05301155f, 1f), grays.copyOfRange(0, 4), .0000001f)
        assertArrayEquals(grays, row(source, grayThenMixer), 0f)

        val cache = File(System.getProperty("java.io.tmpdir"))
        val before = requireNotNull(source.recommendAutoTone(original, cache) {})
        val preserved = source.recommendAutoTone(mixed, cache) {}
        assertEquals(.45f, before.exposure, 0f)
        assertEquals(before, preserved)
        val afterMixer = requireNotNull(source.withDevelopedRows(
            PrecisionTiff16.ColorSpace.SRGB, mixed, {}, null
        ) { rows, width, height -> RegularPrecisionAutoTone.estimate(width, height, rows) })
        assertNotEquals(before, afterMixer)
    }

    private fun row(source: RegularPrecisionSource, document: EditDocument) =
        source.withDevelopedRows(PrecisionTiff16.ColorSpace.SRGB, document, {}, null) { rows, w, h ->
            assertTrue(rows.hasAlpha)
            assertEquals(8, w)
            assertEquals(4, h)
            FloatArray(w * 4).also { rows.read(0, it) }
        }

    private companion object {
        const val PREFIX = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        const val RED_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAEEAYAAADjXaKzAAAAAXNSR0IArs4c6QAAAQ9JREFUeAEBBAH7/gBdwDawNrD//5RwVfBV8P//lHBV8FXw//+UcFXwVfD//5RwVfBV8P//lHBV8FXw///qYMNQw1D//6QQPoA+gAAAAF3ANrA2sP//lHBV8FXw//+UcFXwVfD//5RwVfBV8P//lHBV8FXw//+UcFXwVfD//+pgw1DDUP//pBA+gD6AAAAAXcA2sDaw//+UcFXwVfD//5RwVfBV8P//lHBV8FXw//+UcFXwVfD//5RwVfBV8P//6mDDUMNQ//+kED6APoAAAABdwDawNrD//5RwVfBV8P//lHBV8FXw//+UcFXwVfD//5RwVfBV8P//lHBV8FXw///qYMNQw1D//6QQPoA+gAAAs8ShBSoYEwMAAAAASUVORK5CYII="
    }
}
