package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Alignment
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Bracket
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Decision
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Grid
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Source
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Space
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularHdrMergeTest {
    @Test fun recoversBrightHighlightsAndDarkColorWithoutClampingWorkingRgb() {
        val grid = grid(3)
        val short = frame('a', -2.0, grid, listOf(
            pixel(.40f, .20f, .10f, .20f, .40f),
            gray(0f),
            pixel(-.0375f, .10f, .15f, .09f, .15f)
        ))
        val reference = frame('b', 0.0, grid, listOf(
            gray(1f),
            gray(.0008f),
            pixel(-.15f, .40f, .60f, .20f, .60f)
        ))
        val long = frame('c', 2.0, grid, listOf(
            gray(1f),
            pixel(.004f, .003f, .002f, .003f, .004f),
            pixel(-.60f, 1.60f, 2.40f, .40f, .80f)
        ))
        val merged = merge(listOf(reference, long, short), reference)
        assertArrayEquals(floatArrayOf(1.6f, .8f, .4f, .001f, .00075f, .0005f, -.15f, .4f, .6f),
            merged.rows.single().rgb, 0.000001f)
        assertEquals(listOf(Decision.SINGLE_USABLE, Decision.SINGLE_USABLE, Decision.WEIGHTED),
            merged.rows.single().decisions)
        assertArrayEquals(intArrayOf(0, 2, -1), merged.rows.single().indices)
        assertEquals(2, merged.summary.count(Decision.SINGLE_USABLE))
        assertEquals(1, merged.summary.count(Decision.WEIGHTED))
        assertEquals(listOf(short.source, reference.source, long.source), merged.summary.lineage.sources)
        assertEquals(1, merged.summary.lineage.referenceIndex)
    }

    @Test fun blendsKnownLinearValuesUsingCaptureWeightsAndNormalizesToZeroStops() {
        val grid = grid(2, space = Space.LINEAR_DISPLAY_P3)
        val shortSample = pixel(.10f, .225f, .05f, .25f, .50f)
        val short = frame('a', -1.0, grid, listOf(shortSample, shortSample))
        val long = frame('b', 1.0, grid, listOf(
            // Midpoint between 1/1024 and 1/16 gives half the shadow weight.
            pixel(.44f, .92f, .20f, 65f / 2_048f, .80f),
            // Midpoint between 7/8 and clipping gives half the highlight weight.
            pixel(.44f, .92f, .20f, .40f, 15f / 16f)
        ))
        val merged = merge(listOf(long, short), long)
        // Zero-stop estimates (.20,.45,.10) and (.22,.46,.10) with weights 1 and 1/2.
        assertArrayEquals(floatArrayOf(.20666667f, .45333333f, .10f, .20666667f, .45333333f, .10f),
            merged.rows.single().rgb, .0000001f)
        assertArrayEquals(intArrayOf(-1, -1), merged.rows.single().indices)
        assertEquals(listOf(Decision.WEIGHTED, Decision.WEIGHTED), merged.rows.single().decisions)
        assertEquals(Space.LINEAR_DISPLAY_P3, merged.summary.lineage.grid.space)
        assertEquals(long.source, merged.summary.lineage.sources[merged.summary.lineage.referenceIndex])
    }

    @Test fun disagreementUsesTheReliableReferenceOrOneDeterministicAlternate() {
        val grid = grid(3)
        val shift = Alignment(1.0, 0.0, 1.0, 0.0, 1.0, 0.0)
        val short = frame('a', -1.0, grid, listOf(gray(.35f), gray(.325f), gray(.10f)), shift)
        val reference = frame('b', 0.0, grid, listOf(gray(.30f), gray(1f), gray(.20f)))
        val long = frame('c', 2.0, grid, listOf(gray(.80f), gray(.80f), gray(.80f)))
        val merged = merge(listOf(long, short, reference), reference)
        val row = merged.rows.single()
        // Reference wins the first conflict. When clipped, the nearest equally
        // weighted exposure wins the second conflict. A static sample still blends.
        assertArrayEquals(floatArrayOf(.30f, .30f, .30f, .65f, .65f, .65f, .20f, .20f, .20f),
            row.rgb, .000001f)
        assertEquals(listOf(Decision.MOTION_REFERENCE, Decision.MOTION_ALTERNATE, Decision.WEIGHTED), row.decisions)
        assertArrayEquals(intArrayOf(1, 0, -1), row.indices)
        assertEquals(shift, merged.summary.lineage.sources[0].sourceToGrid)
        assertEquals(1, merged.summary.count(Decision.MOTION_REFERENCE))
        assertEquals(1, merged.summary.count(Decision.MOTION_ALTERNATE))
        val reversed = merge(listOf(reference, short, long), reference).rows.single()
        assertArrayEquals(row.rgb, reversed.rgb, 0f)
        assertArrayEquals(row.indices, reversed.indices)
        assertEquals(row.decisions, reversed.decisions)
    }

    @Test fun reportsWhenTheBracketCannotReconstructAPixel() {
        val grid = grid(3)
        val short = frame('a', -2.0, grid, listOf(gray(1f), gray(.0001f), gray(0f)))
        val reference = frame('b', 0.0, grid, listOf(gray(1f), gray(.0002f), gray(1f)))
        val long = frame('c', 2.0, grid, listOf(gray(1f), gray(.0008f), gray(1f)))
        val merged = merge(listOf(short, reference, long), reference)
        assertArrayEquals(floatArrayOf(4f, 4f, 4f, .0002f, .0002f, .0002f, 1f, 1f, 1f),
            merged.rows.single().rgb, .00000001f)
        val expected = listOf(Decision.ALL_HIGHLIGHTS_CLIPPED, Decision.ALL_SHADOWS_UNDEREXPOSED,
            Decision.EXPOSURE_GAP)
        assertEquals(expected, merged.rows.single().decisions)
        assertArrayEquals(intArrayOf(0, 2, 1), merged.rows.single().indices)
        expected.forEach { assertEquals(1, merged.summary.count(it)) }
    }

    @Test fun rejectsInvalidLimitsGeometrySourceIdentityAndAnIncompleteReaderRow() {
        val grid = grid(1, 2)
        val short = frame('a', -1.0, grid, listOf(gray(.13f)))
        val long = frame('b', 1.0, grid, listOf(gray(.50f)))
        val reference = short.source.identity.sha256
        assertThrows(IllegalArgumentException::class.java) { Grid(0, 1, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) { Grid(5_000, 5_000, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) { Grid(8_193, 1, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) { Alignment(1.0, 2.0, 0.0, 1.0, 2.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrMerge.plan(listOf(short), reference) }
        assertThrows(IllegalArgumentException::class.java) {
            RegularHdrMerge.plan(listOf(short, short.copy(source = short.source.copy(exposureStops = 0.0))), reference)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularHdrMerge.plan(listOf(short, long), "c".repeat(64))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularHdrMerge.plan(listOf(short, long.copy(grid = grid.copy(space = Space.LINEAR_DISPLAY_P3))), reference)
        }
        for (stops in listOf(-1.0, 12.0, Double.NaN, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                RegularHdrMerge.plan(listOf(short, long.copy(source = long.source.copy(exposureStops = stops))),
                    reference)
            }
        }

        val incomplete = long.copy(rows = RegularHdrMerge.Rows { y, rgb, shadow, peak, check ->
            if (y == 0) long.rows.read(y, rgb, shadow, peak, check)
        })
        val offered = mutableListOf<Int>()
        assertThrows(IllegalArgumentException::class.java) {
            RegularHdrMerge.plan(listOf(short, incomplete), reference).mergeRows { y, _, _, _ -> offered += y }
        }
        assertEquals(listOf(0), offered)
        val badQuality = long.copy(rows = RegularHdrMerge.Rows { y, rgb, shadow, peak, check ->
            long.rows.read(y, rgb, shadow, peak, check)
            shadow[0] = 0.9f
            peak[0] = 0.8f
        })
        assertThrows(IllegalArgumentException::class.java) { merge(listOf(short, badQuality), short) }
        val badRgb = long.copy(rows = RegularHdrMerge.Rows { y, rgb, shadow, peak, check ->
            long.rows.read(y, rgb, shadow, peak, check)
            rgb[1] = Float.POSITIVE_INFINITY
        })
        assertThrows(IllegalArgumentException::class.java) { merge(listOf(short, badRgb), short) }
    }

    @Test fun cancellationStopsWithinAnInputRowAndLeavesNoCompletionReceipt() {
        val grid = grid(2, 3)
        val short = frame('a', -1.0, grid, listOf(gray(.13f), gray(.13f)))
        val long = frame('b', 1.0, grid, listOf(gray(.50f), gray(.50f)))
        var cancel = false
        val stagedRows = mutableListOf<Int>()
        val cancelDuringDecode = long.copy(rows = RegularHdrMerge.Rows { y, rgb, shadow, peak, check ->
            if (y == 1) cancel = true
            check()
            long.rows.read(y, rgb, shadow, peak, check)
        })
        val plan = RegularHdrMerge.plan(listOf(short, cancelDuringDecode), short.source.identity.sha256)
        assertThrows(CancellationException::class.java) {
            plan.mergeRows(checkActive = { if (cancel) throw CancellationException("Fixture cancellation") }) {
                    y, _, _, _ -> stagedRows += y
            }
        }
        assertEquals(listOf(0), stagedRows)
    }

    @Test fun keepsVerifiedPngIdentitiesWithTheNativeLinearRows() {
        val grid = grid(1)
        val low = png(25_465)
        val high = png(35_199)
        val short = verifiedPng(low, -1.0, grid)
        val baseline = verifiedPng(high, 0.0, grid)
        val merged = merge(listOf(baseline, short), baseline)
        // The independent sRGB inverse maps the 16-bit codes to about .12499874
        // and .25000363. Their zero-stop estimates average to about .25000055.
        assertArrayEquals(floatArrayOf(.25000055f, .25000055f, .25000055f), merged.rows.single().rgb, .0000001f)
        assertEquals(listOf(Decision.WEIGHTED), merged.rows.single().decisions)
        assertEquals(listOf(sha256(low), sha256(high)), merged.summary.lineage.sources.map { it.identity.sha256 })
        assertEquals(listOf(low.size.toLong(), high.size.toLong()),
            merged.summary.lineage.sources.map { it.identity.byteLength })
    }

    private data class Sample(val red: Float, val green: Float, val blue: Float, val shadow: Float, val peak: Float)
    private data class OutputRow(val rgb: FloatArray, val decisions: List<Decision>, val indices: IntArray)
    private data class Output(val rows: List<OutputRow>, val summary: RegularHdrMerge.Summary)

    private fun pixel(r: Float, g: Float, b: Float, shadow: Float, peak: Float) = Sample(r, g, b, shadow, peak)
    private fun gray(value: Float) = pixel(value, value, value, value, value)
    private fun grid(width: Int, height: Int = 1, space: Space = Space.LINEAR_SRGB) = Grid(width, height, space)

    private fun frame(
        id: Char,
        stops: Double,
        grid: Grid,
        samples: List<Sample>,
        alignment: Alignment = Alignment.IDENTITY
    ): Bracket {
        val identity = RegularPrecisionSource.Identity(id.toString().repeat(64), 512, grid.width, grid.height)
        return Bracket(Source(identity, stops, alignment), grid) { _, rgb, shadow, peak, _ ->
            samples.forEachIndexed { x, sample ->
                rgb[x * 3] = sample.red
                rgb[x * 3 + 1] = sample.green
                rgb[x * 3 + 2] = sample.blue
                shadow[x] = sample.shadow
                peak[x] = sample.peak
            }
        }
    }

    private fun merge(brackets: List<Bracket>, reference: Bracket): Output {
        val rows = mutableListOf<OutputRow>()
        val summary = RegularHdrMerge.plan(brackets, reference.source.identity.sha256)
            .mergeRows { y, rgb, decisions, indices ->
                assertEquals(rows.size, y)
                rows += OutputRow(rgb.copyOf(), decisions.toList(), indices.copyOf())
            }
        return Output(rows, summary)
    }

    private fun verifiedPng(bytes: ByteArray, stops: Double, grid: Grid): Bracket {
        val source = RegularPrecisionSource.open(bytes.inputStream())
        return Bracket(Source(source.identity, stops, Alignment.IDENTITY), grid) { y, rgb, shadow, peak, check ->
            source.frame.writeLinearSrgbRow(y, rgb, check)
            shadow[0] = rgb[0]
            peak[0] = rgb[0]
        }
    }

    private fun png(grayCode: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { png ->
            png.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(1)
                it.writeInt(1)
                it.write(byteArrayOf(16, 2, 0, 0, 0))
            }
            chunk(png, "IHDR", header.toByteArray())
            chunk(png, "sRGB", byteArrayOf(0))
            val compressed = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(compressed)).use { pixels ->
                pixels.writeByte(0)
                repeat(3) { pixels.writeShort(grayCode) }
            }
            chunk(png, "IDAT", compressed.toByteArray())
            chunk(png, "IEND", byteArrayOf())
        }
        return bytes.toByteArray()
    }

    private fun chunk(png: DataOutputStream, name: String, value: ByteArray) {
        val type = name.toByteArray(Charsets.US_ASCII)
        png.writeInt(value.size)
        png.write(type)
        png.write(value)
        png.writeInt(CRC32().apply {
            update(type)
            update(value)
        }.value.toInt())
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
