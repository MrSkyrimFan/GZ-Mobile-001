package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

/** Develops registered camera RAW rows while keeping the exact original as the immutable owner. */
internal class RegularRawCameraSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    override val format: RegularPrecisionFormat,
    private val writeCameraRow: (Int, Int, Int, FloatArray, () -> Unit) -> Unit,
    private val writePreviewCameraRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)?,
    private val write40dProjectedCameraRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)?,
    private val write30dProjectedCameraRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)?,
    private val srgb: DngColorTransform,
    private val displayP3: DngColorTransform
) : RegularDevelopSource {
    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows {
        val transform = when (colorSpace) {
            PrecisionTiff16.ColorSpace.SRGB -> srgb
            PrecisionTiff16.ColorSpace.DISPLAY_P3 -> displayP3
        }
        return rawCameraLinearRows(identity.width, transform, checkActive, writeCameraRow)
    }

    /**
     * open binds both readers to the same fully decoded, private sensor. Every JPEG code
     * was checked at 14 bits, every site has 0 <= black < white, and gains are at most 8.
     * Thus each balanced input is bounded by 16383 * 8, including the interpolated sites.
     * Check the actual fixed sRGB transform on its three unit vectors. Limiting each
     * coefficient to Float.MAX_VALUE / (4 * 131072) leaves headroom for three products
     * and rounding on every omitted site. No source reads or failed-transform retries.
     */
    internal fun supportsCanon500dProjection(checkActive: () -> Unit): Boolean {
        val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        val geometry = CanonCr2Layout.EOS_500D
        if (format != camera.format || camera.canonLayout != geometry ||
            writePreviewCameraRow == null || srgb.space != DngColorTransform.Space.LINEAR_SRGB ||
            identity.assignedSourceProfile != null || !camera.matchesDimensions(identity.width, identity.height) ||
            identity.width != geometry.outputWidth || identity.height != geometry.outputHeight ||
            geometry.bitsPerSample != 14 || geometry.cropLeft < 1 || geometry.cropTop < 1 ||
            geometry.cropLeft + identity.width >= geometry.sensorWidth ||
            geometry.cropTop + identity.height >= geometry.sensorHeight ||
            geometry.fullSlices * geometry.sliceWidth + geometry.lastSliceWidth != geometry.sensorWidth) return false
        return boundedProjectionTransform(checkActive)
    }

    // The private 30D sensor has already validated all 12-bit sites. Fixed-level
    // normalization follows raw interpolation. Even |4095 - black| * 8 / range
    // fits the same conservative transform bound as the 14-bit case above.
    internal fun supportsCanon30dProjection(checkActive: () -> Unit): Boolean {
        val camera = RegularRawCameraCapability.CANON_EOS_30D_LOSSLESS_12
        val geometry = CanonCr2Layout.EOS_30D
        if (format != camera.format || camera.canonLayout != geometry ||
            write30dProjectedCameraRow == null || srgb.space != DngColorTransform.Space.LINEAR_SRGB ||
            identity.assignedSourceProfile != null || !camera.matchesDimensions(identity.width, identity.height) ||
            identity.width != geometry.outputWidth || identity.height != geometry.outputHeight ||
            geometry.bitsPerSample != 12 || camera.blackLevel !in 0 until camera.whiteLevel ||
            camera.whiteLevel > 4095 || geometry.cropLeft < 1 || geometry.cropTop < 1 ||
            geometry.cropLeft + identity.width >= geometry.sensorWidth ||
            geometry.cropTop + identity.height >= geometry.sensorHeight ||
            geometry.fullSlices * geometry.sliceWidth + geometry.lastSliceWidth != geometry.sensorWidth) return false
        return boundedProjectionTransform(checkActive)
    }

    private fun boundedProjectionTransform(checkActive: () -> Unit): Boolean {
        checkActive()
        val basis = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val coefficients = FloatArray(9) { Float.NaN }
        srgb.writeLinearRgbRow(basis, coefficients, checkActive)
        checkActive()
        require(coefficients.all { it.isFinite() })
        return coefficients.all { kotlin.math.abs(it) <= Float.MAX_VALUE / 524288f }
    }

    /** Develop one exclusive batch of strictly increasing native image columns. */
    internal fun canon500dLinearColumns(
        y: Int, columns: IntArray, destination: FloatArray, checkActive: () -> Unit
    ) {
        require(format == RegularPrecisionFormat.CANON_500D_CR2)
        linearColumns(y, columns, destination, checkActive, writePreviewCameraRow)
    }

    internal fun canon30dLinearColumns(
        y: Int, columns: IntArray, destination: FloatArray, checkActive: () -> Unit
    ) {
        require(format == RegularPrecisionFormat.CANON_30D_CR2)
        linearColumns(y, columns, destination, checkActive, write30dProjectedCameraRow)
    }

    private fun linearColumns(
        y: Int, columns: IntArray, destination: FloatArray, checkActive: () -> Unit,
        readColumns: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)?
    ) {
        require(y in 0 until identity.height && columns.size in 1..minOf(identity.width, DngSensor.MAX_EDGE))
        require(destination.size == columns.size * 3)
        checkActive()
        for (i in columns.indices) {
            if (i and 63 == 0) checkActive()
            require(columns[i] in 0 until identity.width && (i == 0 || columns[i] > columns[i - 1]))
        }
        val writer = checkNotNull(readColumns)
        // Only the exclusive, unpublished batch from Canon500dSparseOptics.develop is valid here.
        require(destination.all { it.toRawBits() == Float.NaN.toRawBits() })
        checkActive()
        try {
            writer(y, columns, destination, checkActive)
            checkActive()
            // The transform reads every component and stages an independent finite row
            // before its final cancellation check and sole copy into this same batch.
            srgb.writeLinearRgbRow(destination, destination, checkActive)
        } catch (failure: Throwable) {
            destination.fill(Float.NaN)
            throw failure
        }
    }

    fun canon450dOpticalRows(checkActive: () -> Unit): RegularLinearRows {
        require(format == RegularPrecisionFormat.CANON_450D_CR2)
        return rawCameraLinearRows(identity.width, srgb, checkActive, writeCameraRow,
            previewWriter = checkNotNull(writePreviewCameraRow))
    }

    fun canon40dOpticalRows(checkActive: () -> Unit): RegularLinearRows {
        require(format == RegularPrecisionFormat.CANON_40D_CR2)
        return rawCameraLinearRows(identity.width, srgb, checkActive, writeCameraRow,
            previewWriter = checkNotNull(write40dProjectedCameraRow))
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info {
        val rows = linearRows(PrecisionTiff16.ColorSpace.SRGB, cancelCheck)
        return PrecisionPng16.writeLinearSrgb(
            identity.width, identity.height, destination, false, exposureEv, cancelCheck, format, rows.read
        )
    }

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace, exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionTiff16.Info {
        val rows = linearRows(colorSpace, cancelCheck)
        return PrecisionTiff16.writeLinearRgb(
            identity.width, identity.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
            hasAlpha = false, exposureEv = exposureEv, cancelCheck = cancelCheck, sourceFormat = format,
            fillRow = rows.read
        )
    }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy =
        displayProxies(maxEdge, floatArrayOf(exposureEv), cancelCheck).single()

    fun neutralAndEditedProxies(
        maxEdge: Int, exposureEv: Float, checkActive: () -> Unit
    ): Pair<PrecisionPng16.DisplayProxy, PrecisionPng16.DisplayProxy> {
        val proxies = displayProxies(maxEdge, floatArrayOf(0f, exposureEv), checkActive)
        return proxies[0] to proxies[1]
    }

    private fun displayProxies(
        maxEdge: Int, exposures: FloatArray, checkActive: () -> Unit
    ): List<PrecisionPng16.DisplayProxy> {
        require(maxEdge in 1..PrecisionPng16.MAX_EDGE && exposures.all { it in -2f..2f })
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val longer = maxOf(nativeWidth, nativeHeight)
        val width = precisionPreviewSide(nativeWidth, longer, maxEdge)
        val height = precisionPreviewSide(nativeHeight, longer, maxEdge)
        val sampleColumns = IntArray(width) { (2 * it + 1) * nativeWidth / (2 * width) }
        val previewWriter = writePreviewCameraRow
        val row = FloatArray((if (previewWriter == null) nativeWidth else width) * 3)
        val outputs = List(exposures.size) { IntArray(width * height) }
        val gains = DoubleArray(exposures.size) { 2.0.pow(exposures[it].toDouble()) }
        val rows = if (previewWriter == null) {
            linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive)
        } else {
            // The preview already samples these native columns. Develop those exact sites and their neighbors.
            val camera = FloatArray(width * 3)
            RegularLinearRows(false) { y, target ->
                previewWriter(y, sampleColumns, camera, checkActive)
                srgb.writeLinearRgbRow(camera, target, checkActive)
            }
        }
        for (y in 0 until height) {
            checkActive()
            rows.read((2 * y + 1) * nativeHeight / (2 * height), row)
            for (outputIndex in outputs.indices) {
                val pixels = outputs[outputIndex]
                val scale = gains[outputIndex]
                for (x in 0 until width) {
                    if (x and 127 == 0) checkActive()
                    val i = (if (previewWriter == null) sampleColumns[x] else x) * 3
                    val r = display(row[i], scale)
                    val g = display(row[i + 1], scale)
                    val b = display(row[i + 2], scale)
                    pixels[y * width + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        checkActive()
        return outputs.map { PrecisionPng16.DisplayProxy(width, height, it) }
    }

    private fun display(sample: Float, scale: Double): Int {
        val linear = (sample * scale).coerceIn(0.0, 1.0)
        val value = if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1.0 / 2.4) - .055
        return (value * 255).roundToInt()
    }

    companion object {
        fun open(
            source: InputStream, variant: RegularRawCameraCapability,
            expected: RegularPrecisionSource.Identity?, checkActive: () -> Unit
        ): RegularRawCameraSource {
            val identity: RegularPrecisionSource.Identity
            val neutral: List<Double>
            val writeRow: (Int, Int, Int, FloatArray, () -> Unit) -> Unit
            var writePreviewRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)? = null
            var write40dProjectedRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)? = null
            var write30dProjectedRow: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)? = null
            val canon = variant.canonLayout
            if (canon != null) {
                val sensor = CanonCr2Sensor.open(source, canon, expected, checkActive)
                identity = RegularPrecisionSource.Identity(sensor.sha256, sensor.byteLength, variant.width, variant.height)
                neutral = sensor.asShotNeutral
                writeRow = sensor::writeCameraRow
                if (canon == CanonCr2Layout.EOS_40D || canon == CanonCr2Layout.EOS_450D ||
                    canon == CanonCr2Layout.EOS_500D) {
                    writePreviewRow = sensor::writePreviewCameraRow
                }
                if (canon == CanonCr2Layout.EOS_40D) {
                    write40dProjectedRow = sensor::write40dProjectedCameraRow
                }
                if (canon == CanonCr2Layout.EOS_30D) {
                    // Separate from writePreviewRow. Uncalibrated display and full delivery
                    // keep their existing row readers. Use the exact crop and slice mapping.
                    val black = variant.blackLevel
                    val range = (variant.whiteLevel - black).toDouble()
                    val redGain = 1.0 / sensor.asShotNeutral[0]
                    val blueGain = 1.0 / sensor.asShotNeutral[2]
                    write30dProjectedRow = { y, columns, target, active ->
                        variant.writeDemosaicedCameraRow(
                            y, 0, columns.size, target, redGain, blueGain,
                            { x, row -> sensor.rawSample(x, row).toDouble() },
                            { (it - black) / range }, active, columns = columns
                        )
                    }
                }
            } else if (variant == RegularRawCameraCapability.SONY_A7S_III_UNCOMPRESSED_14) {
                val sensor = SonyTaggedArwSensor.open(source, variant, expected, checkActive)
                identity = RegularPrecisionSource.Identity(sensor.sha256, sensor.byteLength, variant.width, variant.height)
                neutral = sensor.asShotNeutral
                writeRow = sensor::writeCameraRow
                writePreviewRow = sensor::writePreviewCameraRow
            } else {
                val sensor = NikonPackedNefSensor.open(source, variant, checkActive)
                identity = RegularPrecisionSource.Identity(sensor.sha256, sensor.byteLength, variant.width, variant.height)
                if (expected != null && expected != identity)
                    throw IOException("The NEF source no longer matches the opened photo.")
                neutral = sensor.asShotNeutral
                writeRow = sensor::writeCameraRow
            }
            checkActive()
            val coefficients = variant.xyzToCameraReference()
            val srgb: DngColorTransform
            val displayP3: DngColorTransform
            try {
                srgb = DngColorTransform.fromSingleCalibration(coefficients, neutral, DngColorTransform.Space.LINEAR_SRGB)
                displayP3 = DngColorTransform.fromSingleCalibration(coefficients, neutral, DngColorTransform.Space.LINEAR_DISPLAY_P3)
            } catch (failure: IllegalArgumentException) {
                throw IOException("The ${variant.camera} white balance is outside the supported calibration.", failure)
            }
            return RegularRawCameraSource(
                identity, variant.format, writeRow, writePreviewRow, write40dProjectedRow,
                write30dProjectedRow, srgb, displayP3
            )
        }
    }
}

/** Develop full native rows in the same bounded pieces for interpolated previews and delivery. */
internal fun rawCameraLinearRows(
    width: Int, transform: DngColorTransform, checkActive: () -> Unit,
    nativeWriter: (Int, Int, Int, FloatArray, () -> Unit) -> Unit,
    previewWriter: ((Int, IntArray, FloatArray, () -> Unit) -> Unit)? = null
): RegularLinearRows {
    val pieces = (width + DngSensor.MAX_EDGE - 1) / DngSensor.MAX_EDGE
    val span = width / pieces
    check(span * pieces == width)
    // Optical interpolation still needs every native source column. Reuse the exact sites
    // with the preview sampler's precomputed Canon slice offsets and calibrated values.
    val previewColumns = previewWriter?.let {
        Array(pieces) { piece -> IntArray(span) { column -> piece * span + column } }
    }
    val camera = FloatArray(span * 3)
    val output = FloatArray(camera.size)
    return RegularLinearRows(false) { y, destination ->
        require(destination.size >= width * 3)
        for (piece in 0 until pieces) {
            val start = piece * span
            if (previewWriter != null && previewColumns != null) {
                previewWriter(y, previewColumns[piece], camera, checkActive)
            } else {
                nativeWriter(y, start, span, camera, checkActive)
            }
            transform.writeLinearRgbRow(camera, output, checkActive)
            output.copyInto(destination, start * 3)
        }
    }
}
