package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Base64
import java.util.zip.InflaterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionChannelCurvesRecipeTest {
    private val liftRed = RegularPrecisionCurveEdits(.5f, .5f, .75f)
    private val lowerBlueToe = RegularPrecisionCurveEdits(.125f, .5f, .75f)

    @Test fun v21KeepsTheExactPriorV16ThroughV20WireAndAcceptsTheSelectedCanonicalSuffix() {
        val straighten = EditDocument(
            grade = Grade(exposure = -.25f),
            precisionLens = RegularLensEdits(redShift = .15f),
            precisionDetail = RegularDetailEdits(sharpen = .3f),
            precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3),
            precisionPerspective = RegularPerspectiveEdits(vertical = .25f, horizontal = -.5f, straighten = 12f)
        )
        val whiteBalance = straighten.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(.2f, -.4f))
        val tone = whiteBalance.copy(precisionTone = RegularPrecisionToneEdits(-.75f, .75f))
        val master = tone.copy(precisionCurve = liftRed)
        val saturation = master.copy(precisionSaturation = RegularPrecisionSaturationEdits(.5f))
        val variants = listOf(straighten, whiteBalance, tone, master, saturation)
        val field = "precision.componentCurves=1056964608,1056964608,1061158912|-|1040187392,1056964608,1061158912"
        for ((index, old) in variants.withIndex()) {
            val version = 16 + index
            val oldWire = EditDocumentCodec.encode(old)
            assertTrue(oldWire.lineSequence().contains("version=$version"))
            val newer = old.copy(precisionComponentCurves = RegularPrecisionChannelCurvesEdits(red = liftRed, blue = lowerBlueToe))
            val wire = EditDocumentCodec.encode(newer)
            assertTrue(wire.lineSequence().contains("version=21"))
            assertTrue(wire.lineSequence().contains(field))
            assertEquals(oldWire, wire.replace("\n$field", "").replace("version=21", "version=$version"))
            assertEquals(old, EditDocumentCodec.decode(oldWire))
            assertEquals(newer, EditDocumentCodec.decode(wire))
            assertEquals(newer, EditDocumentCodec.decodeSelectedRecipe(PREFIX + wire, PREFIX.length))
            assertNull(EditDocumentCodec.decodeSelectedRecipe(PREFIX + wire + "\n", PREFIX.length))
            assertNull(EditDocumentCodec.decode(wire.replace("version=21", "version=$version")))
            assertNull(EditDocumentCodec.decode(oldWire.replace("version=$version", "version=21")))
        }
    }

    @Test fun componentOnlyRecipeRejectsMalformedNeutralSlotsAndOrdinaryEditsWithoutThrowing() {
        val edit = EditDocument(precisionComponentCurves = RegularPrecisionChannelCurvesEdits(red = liftRed))
        val wire = EditDocumentCodec.encode(edit)
        val field = "precision.componentCurves=1056964608,1056964608,1061158912|-|-"
        assertTrue(wire.lineSequence().contains(field))
        assertEquals(edit, EditDocumentCodec.decode(wire))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "$field\n$field")))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "precision.componentCurves=-|-|-")))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "precision.componentCurves=-||-")))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "precision.componentCurves=-|-|-|-")))
        assertNull(EditDocumentCodec.decode(wire.replace(field, "precision.componentCurves=1048576000,1056964608,1061158912|-|-")))
        assertNull(EditDocumentCodec.decode(wire.replace("version=21", "version=1")))
        assertTrue(wire.lineSequence().contains("control.Contrast=0.0"))
        val forged = wire.replace("control.Contrast=0.0", "control.Contrast=0.4")
        assertNull(EditDocumentCodec.decode(forged))
        assertNull(EditDocumentCodec.decodeSelectedRecipe(PREFIX + forged, PREFIX.length))
        val legacy = EditDocument(grade = Grade(redCurve = CurvePoints(listOf(0f, .5f, .5f, .75f, 1f))))
        val stock = EditDocumentCodec.encode(legacy)
        assertTrue(stock.lineSequence().contains("version=1"))
        assertEquals(legacy, EditDocumentCodec.decode(stock))
        assertThrows(IllegalArgumentException::class.java) { EditDocumentCodec.encode(edit.copy(grade = legacy.grade)) }
    }

    @Test fun exactNativePipelineAppliesMasterThenComponentsThenSaturationBeforePreviewAndExport() {
        val sourceBytes = Base64.getDecoder().decode(STOCK_PNG)
        val source = sourceBytes.inputStream().use { RegularPrecisionSource.open(it) }
        assertEquals("073c2f94886a1e4e22aeb680172812b19ac490435d0f231b55815c252fd0b66f", source.identity.sha256)
        assertEquals(2, source.identity.width)
        assertEquals(1, source.identity.height)
        val recipe = EditDocument(
            precisionCurve = liftRed,
            precisionComponentCurves = RegularPrecisionChannelCurvesEdits(red = liftRed),
            precisionSaturation = RegularPrecisionSaturationEdits(.5f)
        )

        // Independently derived from stored gray 24576: IEC inverse gives .1160198376,
        // Master maps it to .2897501886, component Red reaches its .5 plateau,
        // then 1.5× chroma around D65 Y=.3344574995 changes all three RGB channels.
        val output = source.withDevelopedRows(PrecisionTiff16.ColorSpace.SRGB, recipe, {}, null) { rows, w, h ->
            assertTrue(rows.hasAlpha)
            assertEquals(2, w)
            assertEquals(1, h)
            FloatArray(w * 4).also { rows.read(0, it) }
        }
        assertArrayEquals(floatArrayOf(.5827712417f, .2673965394f, .2673965394f, .4999923706f),
            output.copyOfRange(0, 4), .0000002f)
        val encodedPng = ByteArrayOutputStream().also { source.writeDevelopedPng(it, recipe) {} }.toByteArray()
        assertArrayEquals(intArrayOf(51605, 36302, 36302, 32767, 50000, 60000, 7000, 0), rgbaSamples(encodedPng))
        val preview = source.developedProxy(2, recipe, {})
        assertEquals(2, preview.width)
        assertEquals(1, preview.height)
        assertEquals(0x7FC98D8D, preview.straightArgb[0])
        assertEquals(0, preview.straightArgb[1] ushr 24)
        val original = ByteArrayOutputStream().also { source.writeDevelopedPng(it, EditDocument()) {} }.toByteArray()
        assertArrayEquals(intArrayOf(24576, 24576, 24576, 32767, 50000, 60000, 7000, 0), rgbaSamples(original))
    }

    private fun rgbaSamples(png: ByteArray): IntArray {
        val compressed = ByteArrayOutputStream()
        DataInputStream(png.inputStream()).use { input ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), input.readLong())
            while (true) {
                val size = input.readInt()
                require(size in 0..4_096)
                val kind = ByteArray(4).also(input::readFully).decodeToString()
                val body = ByteArray(size).also(input::readFully)
                input.readInt()
                if (kind == "IDAT") compressed.write(body)
                if (kind == "IEND") break
            }
            assertEquals(-1, input.read())
        }
        return DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { data ->
            assertEquals(0, data.readUnsignedByte())
            IntArray(8) { data.readUnsignedShort() }.also { assertEquals(-1, data.read()) }
        }
    }

    private companion object {
        const val PREFIX = "Y29udGVudDovL2ZpeHR1cmUvcmF3LnBuZw\n"
        const val STOCK_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABEAYAAACksqPJAAAAAXNSR0IArs4c6QAAABdJREFUeJxjSGAAwfr/hwNeJUhHMDAAAC7WBW8LS5BnAAAAAElFTkSuQmCC"
    }
}
