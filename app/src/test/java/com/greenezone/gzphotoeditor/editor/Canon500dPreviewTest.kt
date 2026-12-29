package com.greenezone.gzphotoeditor.editor

import org.junit.Test

/** Exercise the production optical kernels with generated opaque linear camera rows only. */
class Canon500dPreviewTest {
    private val camera = CanonCr2Layout.EOS_500D
    private val width = camera.outputWidth
    private val height = camera.outputHeight

    private fun linear(x: Int, y: Int, c: Int): Float =
        ((x * 13 + y * 41 + (x % 19) * (y % 31) + c * 103) % 521 - 97) / 256f

    private fun full(lens: RegularLensCalibration, y: Int): FloatArray {
        val optics = RegularOptics(width, height, false, lens) { row, rgb ->
            for (x in 0 until width) for (c in 0..2) rgb[3 * x + c] = linear(x, row, c)
        }
        return FloatArray(3 * width).also { optics.writeRow(y, it) }
    }

    private fun sameSamples(actual: FloatArray, expected: FloatArray) {
        val edge = actual.size / 3
        for (x in 0 until edge) {
            val site = ((x + .5) * width / edge).toInt()
            for (c in 0..2) check(actual[3 * x + c].toRawBits() == expected[3 * site + c].toRawBits()) {
                "Different calibrated sample at x=$x channel=$c edge=$edge"
            }
        }
    }

    @Test fun calibratedCoverageMatchesFullRows() {
        val variant = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        check(variant.canonLayout == camera && variant.matchesDimensions(4752, 3168))
        for (k in listOf(-.003, .0025)) {
            val lens = RegularLensCalibration(focalX = .46, focalY = .54, centerX = .47, centerY = .49, radial1 = k)
            check(Canon500dSparseOptics.accepts(lens))
            for (y in listOf(0, 7, 1584, height - 1)) {
                val expected = full(lens, y)
                for (edge in listOf(1, 127, 1400)) {
                    val unique = hashSetOf<Int>()
                    val sparse = Canon500dSparseOptics(edge, lens) { row, columns, batch, active ->
                        active()
                        check(row in 0 until height && columns.size in 1..1400)
                        check(batch.size == columns.size * 3 && batch.all { it.toRawBits() == Float.NaN.toRawBits() })
                        for ((i, x) in columns.withIndex()) {
                            check(x in 0 until width && (i == 0 || columns[i - 1] < x))
                            check(unique.add(row * width + x))
                            for (c in 0..2) batch[3 * i + c] = linear(x, row, c)
                        }
                    }
                    val actual = FloatArray(edge * 3) { Float.NaN }
                    sparse.writeRow(y, actual) {}
                    check(unique.size <= 4 * edge)
                    if (y == 1584) check(unique.isNotEmpty())
                    sameSamples(actual, expected)
                }
            }
        }
    }

    @Test fun unsupportedGeometryKeepsFullRows() {
        val narrow = RegularLensCalibration(radial1 = 62.0 / 1584.0)
        check(narrow.sourceRowWindow(height) == 64 && Canon500dSparseOptics.accepts(narrow))
        val wider = narrow.copy(radial1 = 62.01 / 1584.0)
        check(wider.sourceRowWindow(height) == 65)
        val plain = RegularLensCalibration()
        val unchanged = full(plain, 240)
        for (lens in listOf(wider, narrow.copy(radial2 = -.002), narrow.copy(tangent2 = .001),
                narrow.copy(redRadial = .001), narrow.copy(shading1 = .01), narrow.withManualVignette(.1f))) {
            check(!Canon500dSparseOptics.accepts(lens))
            var invoked = false
            val failure = runCatching {
                Canon500dSparseOptics(120, lens) { _, _, _, _ -> invoked = true }
            }.exceptionOrNull()
            check(failure is IllegalArgumentException && !invoked)
            val row = full(lens, 240)
            check(row.all { it.isFinite() } && !row.contentEquals(unchanged))
        }
        check(!Canon500dSparseOptics.accepts(plain))
        for (edge in listOf(0, 1401)) {
            check(runCatching { Canon500dSparseOptics(edge, narrow) { _, _, _, _ -> error("read") } }
                .exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun cancelledBatchesStayPrivate() {
        val lens = RegularLensCalibration(radial1 = -.004)
        val stop = java.util.concurrent.CancellationException("cancel")
        val fault = IllegalStateException("failed batch")
        val target = FloatArray(257 * 3) { -99f }
        val original = target.copyOf()
        var mode = 0
        var armed = false
        val sparse = Canon500dSparseOptics(257, lens) { row, columns, batch, _ ->
            for ((i, x) in columns.withIndex()) for (c in 0..2) batch[3 * i + c] = linear(x, row, c)
            when (mode) {
                0 -> armed = true
                1 -> throw fault
                2 -> batch[0] = Float.NaN
                3 -> columns[0] = -1
            }
        }
        for (bad in 0..3) {
            mode = bad
            armed = false
            val failure = runCatching { sparse.writeRow(250, target) { if (armed) throw stop } }.exceptionOrNull()
            when (bad) {
                0 -> check(failure === stop)
                1 -> check(failure === fault)
                2 -> check(failure is IllegalArgumentException)
                3 -> check(failure is IllegalStateException)
            }
            check(target.contentEquals(original))
        }
        mode = 4
        for (y in listOf(250, 251, 0, 250)) {
            sparse.writeRow(y, target) {}
            sameSamples(target, full(lens, y))
        }
    }
}
