package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

internal const val REGULAR_MANUAL_FRINGE = .012
private const val MAX_WARP_DERIVATIVE = .9

/** Brown–Conrady coefficients in the calibrated normalized camera coordinate system. */
internal data class RegularLensCalibration(
    val focalX: Double = .5,
    val focalY: Double = .5,
    val centerX: Double = .5,
    val centerY: Double = .5,
    val radial1: Double = 0.0,
    val radial2: Double = 0.0,
    val radial3: Double = 0.0,
    val tangent1: Double = 0.0,
    val tangent2: Double = 0.0,
    val redRadial: Double = 0.0,
    val blueRadial: Double = 0.0,
    val shading1: Double = 0.0,
    val shading2: Double = 0.0,
    val shading3: Double = 0.0,
    private val manualVignette: Float = 0f
) {
    private val maxNormalizedX: Double get() = max(centerX, 1.0 - centerX) / focalX
    private val maxNormalizedY: Double get() = max(centerY, 1.0 - centerY) / focalY

    init {
        require(focalX in .25..4.0 && focalY in .25..4.0 && centerX in .2.. .8 && centerY in .2.. .8)
        require(listOf(radial1, radial2, radial3, tangent1, tangent2, redRadial, blueRadial,
            shading1, shading2, shading3).all { it.isFinite() && abs(it) <= 1.0 })
        require(manualVignette in -1f..1f)
        val x = maxNormalizedX
        val y = maxNormalizedY
        val r2 = x * x + y * y
        val r4 = r2 * r2
        val r6 = r4 * r2
        require(warpDerivativeBound(x, y, r2) <= MAX_WARP_DERIVATIVE) {
            "This calibration folds or strongly stretches the image."
        }
        val maximumShading = abs(shading1) * r2 + abs(shading2) * r4 + abs(shading3) * r6 +
            abs(manualVignette) * .5
        require(maximumShading <= .75) {
            "This shading calibration exceeds the declared correction range."
        }
    }

    // Conservative bound for the inverse warp over the full artboard.
    private fun warpDerivativeBound(x: Double, y: Double, radiusSquared: Double): Double {
        val r4 = radiusSquared * radiusSquared
        val r6 = r4 * radiusSquared
        return 3 * radiusSquared * (abs(radial1) + max(abs(redRadial), abs(blueRadial))) +
            5 * r4 * abs(radial2) + 7 * r6 * abs(radial3) +
            (6 * x + 6 * y) * (abs(tangent1) + abs(tangent2))
    }

    internal val manualFringeLimit: Double
        get() = minOf(REGULAR_MANUAL_FRINGE, remainingRadialCorrection(),
            1.0 - max(abs(redRadial), abs(blueRadial)))

    internal fun withManualFringe(red: Float, blue: Float): RegularLensCalibration {
        val limit = manualFringeLimit
        return copy(redRadial = redRadial + red * limit, blueRadial = blueRadial + blue * limit)
    }

    private fun remainingRadialCorrection(): Double {
        val x = maxNormalizedX
        val y = maxNormalizedY
        val radiusSquared = x * x + y * y
        return ((MAX_WARP_DERIVATIVE - warpDerivativeBound(x, y, radiusSquared) - 1e-12) /
            (3 * radiusSquared)).coerceAtLeast(0.0)
    }

    internal val manualDistortionAvailable: Boolean
        get() = remainingRadialCorrection() > 0.0 && abs(radial1) < 1.0

    internal fun withManualDistortion(distortion: Float, red: Float, blue: Float): RegularLensCalibration {
        val radial = distortion * minOf(.08, 1.0 - abs(radial1))
        val fringeLimit = minOf(REGULAR_MANUAL_FRINGE, 1.0 - max(abs(redRadial), abs(blueRadial)))
        val redDelta = red * fringeLimit
        val blueDelta = blue * fringeLimit
        val total = abs(radial) + max(abs(redDelta), abs(blueDelta))
        if (total == 0.0) return this
        // Distortion and fringe share the same conservative full-artboard warp bound.
        val fraction = minOf(1.0, remainingRadialCorrection() / total)
        return copy(radial1 = radial1 + radial * fraction,
            redRadial = redRadial + redDelta * fraction, blueRadial = blueRadial + blueDelta * fraction)
    }

    internal fun withManualVignette(amount: Float): RegularLensCalibration = copy(manualVignette = amount)

    internal val quadraticShading: Double
        get() {
            if (manualVignette == 0f) return shading1
            val x = maxNormalizedX
            val y = maxNormalizedY
            // Evaluate the manual gain against the farthest image boundary in camera coordinates.
            return shading1 + (manualVignette * .5) / (x * x + y * y)
        }

    internal val neutral: Boolean
        get() = radial1 == 0.0 && radial2 == 0.0 && radial3 == 0.0 && tangent1 == 0.0 &&
            tangent2 == 0.0 && redRadial == 0.0 && blueRadial == 0.0 &&
            shading1 == 0.0 && shading2 == 0.0 && shading3 == 0.0 && manualVignette == 0f

    internal fun sourceRowWindow(height: Int): Int {
        val x = maxNormalizedX
        val y = maxNormalizedY
        val xSquared = x * x
        val ySquared = y * y
        val radiusSquared = xSquared + ySquared
        // At a fixed output Y, only the X-dependent terms spread the source rows.
        val radialSpread = abs(radial1) * xSquared +
            abs(radial2) * (radiusSquared * radiusSquared - ySquared * ySquared) +
            abs(radial3) * (radiusSquared * radiusSquared * radiusSquared - ySquared * ySquared * ySquared)
        val fringeSpread = (maxOf(0.0, redRadial, blueRadial) - minOf(0.0, redRadial, blueRadial)) * radiusSquared
        val tangentSpread = abs(tangent1) * xSquared + 4 * abs(tangent2) * x * y
        val span = (y * (radialSpread + fringeSpread) + tangentSpread) * focalY * height
        // Include the integer source rows spanned and the extra bilinear neighbor.
        return ceil(span).toInt() + 2
    }
}

/**
 * Pulls undistorted output pixels from the original linear RGB(A) grid. A short source-row cache
 * belongs to one sequential render. A failed or canceled row never updates the destination.
 */
internal class RegularOptics private constructor(
    private val width: Int,
    private val height: Int,
    private val hasAlpha: Boolean,
    private val calibration: RegularLensCalibration,
    private val previewColumns: IntArray?,
    private val useCanon450dWindow: Boolean,
    useCanon40dProjection: Boolean = false,
    private val readSourceRow: (Int, FloatArray) -> Unit
) {
    constructor(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        calibration: RegularLensCalibration,
        readSourceRow: (Int, FloatArray) -> Unit
    ) : this(width, height, hasAlpha, calibration, previewColumns = null,
        useCanon450dWindow = false, readSourceRow = readSourceRow)

    init {
        require(width in 1..MAX_EDGE && height in 1..MAX_EDGE &&
            width.toLong() * height <= MAX_PIXELS)
    }

    private val channels = if (hasAlpha) 4 else 3
    private val quadraticShading = calibration.quadraticShading
    private val sharedRgbCoordinates =
        (useCanon40dProjection || (useCanon450dWindow && previewColumns == null)) && !hasAlpha &&
            calibration.redRadial == 0.0 && calibration.blueRadial == 0.0
    private val rowSize = width * channels
    private val output = FloatArray((previewColumns?.size ?: width) * channels)
    private val sample = DoubleArray(2)
    private val cache = Array(minOf(
        height,
        if (useCanon450dWindow) (CANON_450D_SAMPLE_FLOATS - output.size) / rowSize
        else minOf(MAX_CACHE_ROWS, MAX_CACHE_FLOATS / rowSize),
        maxOf(MIN_CACHE_ROWS, calibration.sourceRowWindow(height))
    )) { FloatArray(rowSize) }
    private val rows = IntArray(cache.size) { -1 }
    private val slotsByRow = if (useCanon450dWindow) IntArray(height) { -1 } else null
    private val use = LongArray(cache.size)
    private var generation = 0L

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        require(y in 0 until height && destination.size >= output.size)
        checkActive()
        val columns = previewColumns
        if (calibration.neutral) {
            val source = sourceRow(y, checkActive)
            if (columns == null) {
                source.copyInto(output)
            } else {
                for (index in columns.indices) {
                    if (index and 31 == 0) checkActive()
                    val offset = columns[index] * channels
                    source.copyInto(output, index * channels, offset, offset + channels)
                }
            }
        } else if (columns == null) {
            warpRow(y, width, checkActive) { it }
        } else {
            warpRow(y, columns.size, checkActive) { columns[it] }
        }
        require(output.all { it.isFinite() }) { "The correction produced a nonfinite sample." }
        checkActive()
        output.copyInto(destination)
    }

    private inline fun warpRow(
        y: Int, columnCount: Int, noinline checkActive: () -> Unit, nativeColumn: (Int) -> Int
    ) {
        val lens = calibration
        val ny = ((y + .5) / height - lens.centerY) / lens.focalY
        for (column in 0 until columnCount) {
            if (column and 31 == 0) checkActive()
            val x = nativeColumn(column)
            val nx = ((x + .5) / width - lens.centerX) / lens.focalX
            val r2 = nx * nx + ny * ny
            val r4 = r2 * r2
            val r6 = r4 * r2
            val common = 1.0 + lens.radial1 * r2 + lens.radial2 * r4 + lens.radial3 * r6
            val tangentX = 2 * lens.tangent1 * nx * ny + lens.tangent2 * (r2 + 2 * nx * nx)
            val tangentY = lens.tangent1 * (r2 + 2 * ny * ny) + 2 * lens.tangent2 * nx * ny
            val greenX = (lens.centerX + lens.focalX * (nx * common + tangentX)) * width - .5
            val greenY = (lens.centerY + lens.focalY * (ny * common + tangentY)) * height - .5
            val shading = 1.0 + quadraticShading * r2 + lens.shading2 * r4 + lens.shading3 * r6
            val offset = column * channels
            if (sharedRgbCoordinates) {
                sampleRgb(greenX, greenY, shading, offset, checkActive)
                continue
            }
            val dx = nx * r2 * lens.focalX * width
            val dy = ny * r2 * lens.focalY * height
            sampleChannel(greenX, greenY, 1, checkActive)
            output[offset + 1] = (sample[0] / shading).toFloat()
            if (hasAlpha) output[offset + 3] = sample[1].toFloat()
            sampleChannel(greenX + dx * lens.redRadial, greenY + dy * lens.redRadial, 0, checkActive)
            output[offset] = (sample[0] / shading).toFloat()
            sampleChannel(greenX + dx * lens.blueRadial, greenY + dy * lens.blueRadial, 2, checkActive)
            output[offset + 2] = (sample[0] / shading).toFloat()
        }
    }

    // With no alpha or channel shift, all three channels use the same four source sites.
    private fun sampleRgb(x: Double, y: Double, shading: Double, outputOffset: Int, checkActive: () -> Unit) {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val dx = x - x0
        val dy = y - y0
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        for (row in 0..1) {
            val sourceY = y0 + row
            val vertical = if (row == 0) 1.0 - dy else dy
            if (sourceY !in 0 until height || vertical == 0.0) continue
            val samples = sourceRow(sourceY, checkActive)
            for (column in 0..1) {
                val sourceX = x0 + column
                val horizontal = if (column == 0) 1.0 - dx else dx
                if (sourceX !in 0 until width || horizontal == 0.0) continue
                val offset = sourceX * channels
                val weight = vertical * horizontal
                red += samples[offset] * weight
                green += samples[offset + 1] * weight
                blue += samples[offset + 2] * weight
            }
        }
        output[outputOffset] = (red / shading).toFloat()
        output[outputOffset + 1] = (green / shading).toFloat()
        output[outputOffset + 2] = (blue / shading).toFloat()
    }

    private fun sampleChannel(x: Double, y: Double, channel: Int, checkActive: () -> Unit) {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val dx = x - x0
        val dy = y - y0
        var weighted = 0.0
        var coverage = 0.0
        for (row in 0..1) {
            val sourceY = y0 + row
            val vertical = if (row == 0) 1.0 - dy else dy
            if (sourceY !in 0 until height || vertical == 0.0) continue
            val samples = sourceRow(sourceY, checkActive)
            for (column in 0..1) {
                val sourceX = x0 + column
                val horizontal = if (column == 0) 1.0 - dx else dx
                if (sourceX !in 0 until width || horizontal == 0.0) continue
                val offset = sourceX * channels
                val contribution = vertical * horizontal * (if (hasAlpha) samples[offset + 3] else 1f)
                coverage += contribution
                weighted += samples[offset + channel] * contribution
            }
        }
        // RGB input keeps the same non-alpha format, with black outside the calibrated frame.
        // For RGBA, keep straight color and the green reference's coverage.
        val color = if (!hasAlpha) weighted else if (coverage == 0.0) 0.0 else weighted / coverage
        sample[0] = color
        sample[1] = coverage.coerceIn(0.0, 1.0)
    }

    private fun sourceRow(y: Int, checkActive: () -> Unit): FloatArray {
        val found = slotsByRow?.get(y) ?: rows.indexOf(y)
        if (found >= 0) {
            use[found] = ++generation
            return cache[found]
        }
        val slot = rows.indexOf(-1).takeIf { it >= 0 } ?: use.indices.minBy { use[it] }
        val evicted = rows[slot]
        if (evicted >= 0) slotsByRow?.set(evicted, -1)
        rows[slot] = -1
        val row = cache[slot]
        row.fill(Float.NaN)
        checkActive()
        readSourceRow(y, row)
        require(row.all { it.isFinite() }) { "Optical correction requires a complete finite source row." }
        if (hasAlpha) require((3 until row.size step channels).all { row[it] in 0f..1f })
        checkActive()
        rows[slot] = y
        slotsByRow?.set(y, slot)
        use[slot] = ++generation
        return row
    }

    companion object {
        private const val MAX_EDGE = 5600
        private const val MAX_PIXELS = 24_000_000L
        private const val MIN_CACHE_ROWS = 12
        private const val MAX_CACHE_ROWS = 64
        // Retain the previous worst-case sample payload of twelve maximum-width RGBA rows.
        private const val MAX_CACHE_FLOATS = MIN_CACHE_ROWS * MAX_EDGE * 4
        // Both Canon optical paths budget the source window and their own output row together.
        private const val CANON_450D_SAMPLE_FLOATS = 8 * 1024 * 1024 / 4

        fun forProjectedRgbPreview(
            width: Int, height: Int, previewWidth: Int, calibration: RegularLensCalibration,
            readSourceRow: (Int, FloatArray) -> Unit
        ): RegularOptics {
            require(previewWidth in 1..minOf(width, PrecisionPng16.MAX_EDGE))
            val columns = IntArray(previewWidth) { (2 * it + 1) * width / (2 * previewWidth) }
            return RegularOptics(width, height, false, calibration, columns,
                useCanon450dWindow = false, readSourceRow = readSourceRow)
        }

        fun forCanon40dProjectedPreview(
            previewWidth: Int, calibration: RegularLensCalibration, readSourceRow: (Int, FloatArray) -> Unit
        ): RegularOptics {
            val camera = CanonCr2Layout.EOS_40D
            val width = camera.outputWidth
            require(previewWidth in 1..minOf(width, PrecisionPng16.MAX_EDGE))
            val columns = IntArray(previewWidth) { (2 * it + 1) * width / (2 * previewWidth) }
            return RegularOptics(width, camera.outputHeight, false, calibration, columns,
                useCanon450dWindow = false, useCanon40dProjection = true, readSourceRow = readSourceRow)
        }

        fun forCanon450dProjectedPreview(
            previewWidth: Int, calibration: RegularLensCalibration, readSourceRow: (Int, FloatArray) -> Unit
        ): RegularOptics {
            require(previewWidth in 1..PrecisionPng16.MAX_EDGE)
            val camera = CanonCr2Layout.EOS_450D
            val columns = IntArray(previewWidth) { (2 * it + 1) * camera.outputWidth / (2 * previewWidth) }
            return forCanon450d(calibration, columns, readSourceRow)
        }

        fun forCanon450dNativeDelivery(
            calibration: RegularLensCalibration, readSourceRow: (Int, FloatArray) -> Unit
        ): RegularOptics = forCanon450d(calibration, null, readSourceRow)

        private fun forCanon450d(
            calibration: RegularLensCalibration, previewColumns: IntArray?, readSourceRow: (Int, FloatArray) -> Unit
        ): RegularOptics {
            val camera = CanonCr2Layout.EOS_450D
            return RegularOptics(camera.outputWidth, camera.outputHeight, false, calibration, previewColumns,
                useCanon450dWindow = true, readSourceRow = readSourceRow)
        }
    }
}

/**
 * One instance per calibrated 500D or 30D SDR preview. Gather the nonzero bilinear taps
 * on the original optical grid, develop each required site once per destination row,
 * then accumulate in the same upper-left to lower-right order as sampleChannel.
 * The caller first checks the immutable source and bounds its linear transform.
 * A destination row needs at most four taps per pixel, even at the image boundary.
 */
internal class Canon500dSparseOptics private constructor(
    layout: CanonCr2Layout,
    private val previewWidth: Int,
    private val calibration: RegularLensCalibration,
    private val readLinear: (Int, IntArray, FloatArray, () -> Unit) -> Unit
) {
    constructor(
        previewWidth: Int, calibration: RegularLensCalibration,
        readLinear: (Int, IntArray, FloatArray, () -> Unit) -> Unit
    ) : this(CanonCr2Layout.EOS_500D, previewWidth, calibration, readLinear)

    private val width = layout.outputWidth
    private val height = layout.outputHeight

    init {
        require(previewWidth in 1..minOf(width, DngSensor.MAX_EDGE, PrecisionPng16.MAX_EDGE))
        require(accepts(calibration, height))
    }

    // Only the 30D factory binds a concrete synchronous reader. The arrays
    // never leave this render or reach a caller-supplied column reader.
    private class Batch(count: Int) {
        val columns = IntArray(count)
        val samples = FloatArray(3 * count)
    }

    private val batches30d = if (layout == CanonCr2Layout.EOS_30D) {
        arrayOfNulls<Batch>(DngSensor.MAX_EDGE + 1)
    } else null

    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val taps = IntArray(4 * previewWidth)
    private val weights = DoubleArray(taps.size)
    private val sorted = LongArray(taps.size)
    private val sites = IntArray(taps.size)
    private val rgb = FloatArray(3 * taps.size)
    private val output = FloatArray(3 * previewWidth)

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && destination.size >= output.size)
        check(busy.compareAndSet(false, true))
        try {
            checkActive()
            val size = gather(y, checkActive)
            checkActive()
            java.util.Arrays.sort(sorted, 0, size)
            checkActive()
            var unique = 0
            for (i in 0 until size) {
                if (i and 63 == 0) checkActive()
                val site = (sorted[i] / taps.size).toInt()
                if (unique == 0 || sites[unique - 1] != site) sites[unique++] = site
                taps[(sorted[i] % taps.size).toInt()] = unique - 1
            }
            develop(unique, checkActive)
            for (x in 0 until previewWidth) {
                if (x and 31 == 0) checkActive()
                for (c in 0..2) {
                    var value = 0.0
                    for (slot in 4 * x until 4 * x + 4) {
                        val index = taps[slot]
                        if (index >= 0) value += rgb[index * 3 + c] * weights[slot]
                    }
                    // The admitted lens has unit shading, no shift and no alpha.
                    output[x * 3 + c] = value.toFloat()
                }
            }
            require(output.all { it.isFinite() })
            checkActive()
            output.copyInto(destination)
        } finally {
            busy.set(false)
        }
    }

    private fun gather(y: Int, checkActive: () -> Unit): Int {
        // Every call invalidates all slots, including after a failed or cancelled read.
        taps.fill(-1)
        var size = 0
        val lens = calibration
        val ny = ((y + .5) / height - lens.centerY) / lens.focalY
        for (column in 0 until previewWidth) {
            if (column and 31 == 0) checkActive()
            val x = (2 * column + 1) * width / (2 * previewWidth)
            val nx = ((x + .5) / width - lens.centerX) / lens.focalX
            val r2 = nx * nx + ny * ny
            val common = 1.0 + lens.radial1 * r2
            val sx = (lens.centerX + lens.focalX * (nx * common)) * width - .5
            val sy = (lens.centerY + lens.focalY * (ny * common)) * height - .5
            val x0 = floor(sx).toInt()
            val y0 = floor(sy).toInt()
            val dx = sx - x0
            val dy = sy - y0
            for (v in 0..1) {
                val row = y0 + v
                val vertical = if (v == 0) 1.0 - dy else dy
                if (row !in 0 until height || vertical == 0.0) continue
                for (u in 0..1) {
                    val col = x0 + u
                    val horizontal = if (u == 0) 1.0 - dx else dx
                    if (col !in 0 until width || horizontal == 0.0) continue
                    val slot = column * 4 + v * 2 + u
                    weights[slot] = vertical * horizontal
                    // Native site first, destination tap second. No interpolation uses sort order.
                    sorted[size++] = (row.toLong() * width + col) * taps.size + slot
                }
            }
        }
        return size
    }

    private fun develop(unique: Int, checkActive: () -> Unit) {
        var start = 0
        while (start < unique) {
            checkActive()
            val y = sites[start] / width
            var end = start + 1
            while (end < unique && end - start < DngSensor.MAX_EDGE && sites[end] / width == y) end++
            val batches = batches30d
            if (batches == null) {
                val columns = IntArray(end - start) { sites[start + it] % width }
                val batch = FloatArray(columns.size * 3) { Float.NaN }
                readBatch(y, start, columns, batch, checkActive)
            } else {
                // No padding. A group of up to 1400 columns needs at most three
                // exact lengths (multiples of 256, then 16, then the remainder).
                // A full group stays a single call. At most 36 lengths per render.
                var at = start
                while (at < end) {
                    checkActive()
                    val left = end - at
                    val count = when {
                        left == DngSensor.MAX_EDGE -> left
                        left >= 256 -> left / 256 * 256
                        left >= 16 -> left / 16 * 16
                        else -> left
                    }
                    val scratch = batches[count] ?: Batch(count).also { batches[count] = it }
                    try {
                        for (i in scratch.columns.indices) {
                            if (i and 63 == 0) checkActive()
                            scratch.columns[i] = sites[at + i] % width
                        }
                        scratch.samples.fill(Float.NaN)
                        readBatch(y, at, scratch.columns, scratch.samples, checkActive)
                    } finally {
                        scratch.samples.fill(Float.NaN)
                        scratch.columns.fill(-1)
                    }
                    at += count
                }
            }
            start = end
        }
    }

    private fun readBatch(
        y: Int, start: Int, columns: IntArray, batch: FloatArray, checkActive: () -> Unit
    ) {
        checkActive()
        readLinear(y, columns, batch, checkActive)
        checkActive()
        for (i in columns.indices) {
            if (i and 63 == 0) checkActive()
            check(columns[i] == sites[start + i] % width)
            for (c in 0..2) {
                val value = batch[i * 3 + c]
                require(value.isFinite())
                rgb[(start + i) * 3 + c] = value
            }
        }
    }

    companion object {
        fun forCanon30d(
            previewWidth: Int, calibration: RegularLensCalibration,
            source: RegularRawCameraSource
        ): Canon500dSparseOptics {
            require(source.format == RegularPrecisionFormat.CANON_30D_CR2)
            return Canon500dSparseOptics(CanonCr2Layout.EOS_30D, previewWidth, calibration,
                source::canon30dLinearColumns)
        }

        fun accepts30d(lens: RegularLensCalibration): Boolean =
            accepts(lens, CanonCr2Layout.EOS_30D.outputHeight)

        // Only radial k1 with unit shading and identical RGB coordinates. The calibrated
        // source window bounds vertical fragmentation before any row is attempted.
        fun accepts(lens: RegularLensCalibration): Boolean =
            accepts(lens, CanonCr2Layout.EOS_500D.outputHeight)

        private fun accepts(lens: RegularLensCalibration, height: Int): Boolean =
            lens.radial1 != 0.0 && lens == RegularLensCalibration(
                focalX = lens.focalX, focalY = lens.focalY, centerX = lens.centerX,
                centerY = lens.centerY, radial1 = lens.radial1
            ) && lens.sourceRowWindow(height) <= 64
    }
}
