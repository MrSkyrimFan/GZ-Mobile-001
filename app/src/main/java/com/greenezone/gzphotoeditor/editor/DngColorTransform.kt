package com.greenezone.gzphotoeditor.editor

import kotlin.math.abs

/**
 * Converts white-balanced camera rows to linear D65 RGB. The caller establishes the
 * scene-referred DNG calibration, including the resolved dual-illuminant matrices
 * when present. The same frame supplies its captured neutral and optional D50 forward matrix.
 */
internal class DngColorTransform private constructor(
    val space: Space,
    val sourceWhite: Chromaticity,
    private val cameraToOutput: DoubleArray
) {
    enum class Space { LINEAR_SRGB, LINEAR_DISPLAY_P3 }

    data class Chromaticity(val x: Double, val y: Double)

    internal data class CalibrationSet(
        val colorMatrix: List<Double>,
        val cameraCalibration: List<Double>?,
        val forwardMatrix: List<Double>?
    )

    internal data class DualCalibration(val neutral: DoubleArray, val matrices: CalibrationSet)

    /** A verified calibration can produce rows only from the sensor frame that supplied it. */
    class VerifiedFrame private constructor(
        private val source: DngSensor.Frame,
        private val transform: DngColorTransform
    ) {
        private val crop = source.metadata.defaultCrop
        private val orientation = source.metadata.orientation
        private val transposed = orientation in 5..8
        val width: Int get() = if (transposed) crop.height else crop.width
        val height: Int get() = if (transposed) crop.width else crop.height
        val space: Space get() = transform.space
        val sourceWhite: Chromaticity get() = transform.sourceWhite

        /** Retargets the same immutable sensor frame and its verified calibration. */
        fun inSpace(space: Space): VerifiedFrame = if (this.space == space) this else bind(source, space)

        fun writeLinearRgbRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
            require(y in 0 until height && destination.size >= width * 3) { "Invalid DNG frame row." }
            checkActive()
            val cameraRgb = FloatArray(width * 3)
            // Demosaic, the active area and the crop use native sensor coordinates.
            val firstX = when (orientation) {
                2, 3 -> crop.width - 1
                5, 6 -> y
                7, 8 -> crop.width - 1 - y
                else -> 0
            }
            val firstY = when (orientation) {
                3, 4 -> crop.height - 1 - y
                5, 8 -> 0
                6, 7 -> crop.height - 1
                else -> y
            }
            val stepX = if (transposed) 0 else if (orientation in 2..3) -1 else 1
            val stepY = if (!transposed) 0 else if (orientation in 6..7) -1 else 1
            source.writeCameraRgbLine(crop.left + firstX, crop.top + firstY, width, stepX, stepY,
                cameraRgb, checkActive)
            transform.writeLinearRgbRow(cameraRgb, destination, checkActive)
        }

        companion object {
            internal fun bind(frame: DngSensor.Frame, space: Space): VerifiedFrame {
                val metadata = frame.metadata
                when (val support = metadata.calibrationSupport) {
                    DngSensor.CalibrationSupport.Verified -> Unit
                    is DngSensor.CalibrationSupport.Unsupported -> throw DngSensor.Unsupported(support.reason)
                    is DngSensor.CalibrationSupport.Malformed -> throw DngSensor.Malformed(support.reason)
                }
                val transform = try {
                    val forward = metadata.effectiveForwardMatrix
                    if (forward == null) fromSingleCalibration(xyzToCamera(metadata), metadata.asShotNeutral, space)
                    else fromForwardCalibration(metadata, forward, space)
                } catch (error: IllegalArgumentException) {
                    throw DngSensor.Malformed(error.message ?: "DNG color calibration is not usable.")
                        .also { it.initCause(error) }
                }
                val gain = metadata.baselineExposureGain
                if (gain == 1.0) return VerifiedFrame(frame, transform)
                // Scale the calibrated working RGB without clipping or changing the editable EV control.
                val exposed = DngColorTransform(space, transform.sourceWhite,
                    DoubleArray(transform.cameraToOutput.size) { transform.cameraToOutput[it] * gain })
                return VerifiedFrame(frame, exposed)
            }
        }
    }

    /**
     * Accepts the green-normalized camera values produced by DngSensor.Frame.
     * The output retains finite negative and greater-than-one channel values.
     */
    fun writeLinearRgbRow(
        balancedCameraRgb: FloatArray,
        destination: FloatArray,
        checkActive: () -> Unit = {}
    ) {
        require(balancedCameraRgb.size in 3..DngSensor.MAX_EDGE * 3 && balancedCameraRgb.size % 3 == 0 &&
            destination.size >= balancedCameraRgb.size) { "Invalid DNG color row size." }
        checkActive()
        val row = FloatArray(balancedCameraRgb.size)
        for (pixel in 0 until balancedCameraRgb.size / 3) {
            if (pixel % 64 == 0) checkActive()
            val offset = pixel * 3
            val red = balancedCameraRgb[offset].toDouble()
            val green = balancedCameraRgb[offset + 1].toDouble()
            val blue = balancedCameraRgb[offset + 2].toDouble()
            require(red.isFinite() && green.isFinite() && blue.isFinite()) { "Nonfinite camera sample." }
            for (channel in 0..2) {
                val i = channel * 3
                val value = (cameraToOutput[i] * red + cameraToOutput[i + 1] * green +
                    cameraToOutput[i + 2] * blue).toFloat()
                require(value.isFinite()) { "Camera sample exceeds the supported linear RGB range." }
                row[offset + channel] = value
            }
        }
        checkActive()
        row.copyInto(destination)
    }

    companion object {
        // Bound matrices whose inverse would severely amplify sensor and Float32 rounding.
        private const val MAX_CONDITION = 1_000_000.0

        // ICC.1:2022 Annex E linear Bradford cone-response matrix.
        private val bradford = doubleArrayOf(
            .8951, .2664, -.1614,
            -.7502, 1.7135, .0367,
            .0389, -.0685, 1.0296
        )
        private val inverseBradford = inverse(bradford)
        private val d65 = doubleArrayOf(.3127 / .3290, 1.0, (1.0 - .3127 - .3290) / .3290)
        private val d65Cones = apply(bradford, d65)
        private val d50 = doubleArrayOf(.3457 / .3585, 1.0, (1.0 - .3457 - .3585) / .3585)
        private val identity = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

        // W3C CSS Color 4 XYZ D65 to linear-light RGB matrices.
        private val xyzToSrgb = doubleArrayOf(
            12_831.0 / 3_959, -329.0 / 214, -1_974.0 / 3_959,
            -851_781.0 / 878_810, 1_648_619.0 / 878_810, 36_519.0 / 878_810,
            705.0 / 12_673, -2_585.0 / 12_673, 705.0 / 667
        )
        private val xyzToP3 = doubleArrayOf(
            446_124.0 / 178_915, -333_277.0 / 357_830, -72_051.0 / 178_915,
            -14_852.0 / 17_905, 63_121.0 / 35_810, 423.0 / 17_905,
            11_844.0 / 330_415, -50_337.0 / 660_830, 316_169.0 / 330_415
        )

        /** Adapts existing linear D65 working RGB without reading camera metadata. */
        internal fun workingWhiteAdaptation(space: Space, target: Chromaticity): DoubleArray {
            require(target.x > 0.0 && target.y > 0.0 && target.x + target.y < 1.0)
            val white = doubleArrayOf(target.x / target.y, 1.0, (1.0 - target.x - target.y) / target.y)
            val targetCones = apply(bradford, white)
            val gains = DoubleArray(3) { targetCones[it] / d65Cones[it] }
            require(gains.all { it.isFinite() && it > 0.0 })
            val adaptation = product(inverseBradford, product(diagonal(gains), bradford))
            val xyzToRgb = if (space == Space.LINEAR_SRGB) xyzToSrgb else xyzToP3
            return product(xyzToRgb, product(adaptation, inverse(xyzToRgb)))
        }

        /** Finds the destination white whose existing D65-based transform removes the sampled cast. */
        fun correctionWhiteFromLinearSrgb(redOverGreen: Double, blueOverGreen: Double): Chromaticity? {
            val xyz = apply(inverse(xyzToSrgb), doubleArrayOf(redOverGreen, 1.0, blueOverGreen))
            if (!xyz[1].isFinite() || xyz[1] <= 0.0) return null
            val unitY = DoubleArray(3) { xyz[it] / xyz[1] }
            val observed = apply(bradford, unitY)
            if (observed.any { !it.isFinite() || it <= 0.0 }) return null
            val correctionCones = DoubleArray(3) { d65Cones[it] * d65Cones[it] / observed[it] }
            val target = apply(inverseBradford, correctionCones)
            if (target.any { !it.isFinite() || it <= 0.0 }) return null
            val total = target.sum()
            return Chromaticity(target[0] / total, target[1] / total)
        }

        fun fromVerifiedFrame(frame: DngSensor.Frame, space: Space): VerifiedFrame =
            VerifiedFrame.bind(frame, space)

        /** Adobe DNG 1.7.1.0 Ch. 6: XYZtoCamera = AnalogBalance × CameraCalibration × ColorMatrix. */
        private fun xyzToCamera(metadata: DngSensor.Metadata): List<Double> =
            applyIndividualCalibration(metadata.effectiveColorMatrix, metadata.analogBalance, metadata.effectiveCameraCalibration)

        internal fun resolveDualCalibration(
            first: CalibrationSet,
            firstIlluminant: DngCalibrationIlluminant,
            second: CalibrationSet,
            secondIlluminant: DngCalibrationIlluminant,
            analogBalance: List<Double>?,
            neutral: DoubleArray?,
            whiteXy: DoubleArray?
        ): DualCalibration {
            inverse(first.colorMatrix.toDoubleArray())
            inverse(second.colorMatrix.toDoubleArray())
            first.cameraCalibration?.let { inverse(it.toDoubleArray()) }
            second.cameraCalibration?.let { inverse(it.toDoubleArray()) }
            first.forwardMatrix?.let { normalizedForwardMatrix(it) }
            second.forwardMatrix?.let { normalizedForwardMatrix(it, "ForwardMatrix2") }

            fun at(white: Chromaticity): CalibrationSet {
                val temperature = dngColorTemperature(white.x, white.y)
                val weight = ((1.0 / temperature - firstIlluminant.reciprocalTemperature) /
                    (secondIlluminant.reciprocalTemperature - firstIlluminant.reciprocalTemperature))
                    .coerceIn(0.0, 1.0)
                return CalibrationSet(
                    interpolate(first.colorMatrix, second.colorMatrix, weight),
                    first.cameraCalibration?.let { interpolate(it, requireNotNull(second.cameraCalibration), weight) },
                    first.forwardMatrix?.let { interpolate(it, requireNotNull(second.forwardMatrix), weight) }
                )
            }

            fun checkedInverse(matrices: CalibrationSet): DoubleArray {
                inverse(matrices.colorMatrix.toDoubleArray())
                matrices.cameraCalibration?.let { inverse(it.toDoubleArray()) }
                return inverse(applyIndividualCalibration(matrices.colorMatrix, analogBalance,
                    matrices.cameraCalibration).toDoubleArray())
            }

            if (whiteXy != null) {
                val white = Chromaticity(whiteXy[0], whiteXy[1])
                val matrices = at(white)
                checkedInverse(matrices)
                val resolvedNeutral = neutralFromWhiteXy(white.x, white.y, matrices.colorMatrix,
                    analogBalance, matrices.cameraCalibration)
                return DualCalibration(resolvedNeutral, matrices)
            }

            val cameraNeutral = requireNotNull(neutral)
            fun inferredWhite(matrices: CalibrationSet): Chromaticity {
                val xyz = apply(checkedInverse(matrices), cameraNeutral)
                val sum = xyz.sum()
                require(sum.isFinite() && xyz.all { it.isFinite() && it > 0.0 }) {
                    "Invalid inferred dual DNG white chromaticity."
                }
                return Chromaticity(xyz[0] / sum, xyz[1] / sum)
            }

            // Solve xy = chromaticity(inverse(AB × CC(xy) × CM(xy)) × AsShotNeutral).
            var white = Chromaticity((firstIlluminant.x + secondIlluminant.x) / 2.0,
                (firstIlluminant.y + secondIlluminant.y) / 2.0)
            repeat(64) {
                val matrices = at(white)
                val next = inferredWhite(matrices)
                if (abs(next.x - white.x) <= 1e-8 && abs(next.y - white.y) <= 1e-8) {
                    return DualCalibration(cameraNeutral, matrices)
                }
                white = next
            }
            throw IllegalArgumentException("The dual DNG AsShotNeutral did not converge to a white chromaticity.")
        }

        private fun interpolate(first: List<Double>, second: List<Double>, weight: Double): List<Double> =
            when (weight) {
                0.0 -> first
                1.0 -> second
                else -> List(9) { i -> first[i] * (1.0 - weight) + second[i] * weight }
            }

        internal fun neutralFromWhiteXy(
            x: Double, y: Double, reference: List<Double>, analogBalance: List<Double>?, cameraCalibration: List<Double>?
        ): DoubleArray {
            require(x > 0.0 && y > 0.0 && x + y < 1.0) { "Invalid DNG AsShotWhiteXY chromaticity." }
            val xyz = doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y)
            val camera = applyIndividualCalibration(reference, analogBalance, cameraCalibration)
            val neutral = apply(camera.toDoubleArray(), xyz)
            require(neutral.all { it > 0.0 && it.isFinite() }) { "The captured DNG white is outside this camera calibration." }
            return neutral
        }

        private fun applyIndividualCalibration(
            reference: List<Double>, analog: List<Double>?, camera: List<Double>?
        ): List<Double> {
            if (camera == null && analog == null) return reference
            val matrix = reference.toDoubleArray()
            val individual = if (camera == null) matrix else product(camera.toDoubleArray(), matrix)
            // A diagonal AnalogBalance matrix scales the rows of the individual camera matrix.
            if (analog != null) {
                for (i in individual.indices) individual[i] *= analog[i / 3]
            }
            return individual.toList()
        }

        private fun fromForwardCalibration(
            metadata: DngSensor.Metadata, forward: List<Double>, space: Space
        ): DngColorTransform {
            val neutral = metadata.asShotNeutral.toDoubleArray()
            val white = apply(inverse(xyzToCamera(metadata).toDoubleArray()), neutral)
            val sum = white.sum()
            require(sum.isFinite() && white.all { it.isFinite() && it > 0.0 }) { "Invalid inferred DNG white point." }

            // Adobe DNG 1.7.1.0 Ch. 6: FM × D × inverse(AB × CC), for the effective CC.
            val toReference = inverse(applyIndividualCalibration(identity, metadata.analogBalance,
                metadata.effectiveCameraCalibration).toDoubleArray())
            val referenceNeutral = apply(toReference, neutral)
            require(referenceNeutral.all { it.isFinite() && it > 0.0 }) { "Invalid DNG reference camera white." }
            val referenceBalance = diagonal(DoubleArray(3) { 1.0 / referenceNeutral[it] })
            val undoSensorBalance = diagonal(DoubleArray(3) { neutral[it] / neutral[1] })
            val toXyzD50 = product(normalizedForwardMatrix(forward),
                product(referenceBalance, product(toReference, undoSensorBalance)))
            val xyzToOutput = if (space == Space.LINEAR_SRGB) xyzToSrgb else xyzToP3
            val d50Cones = apply(bradford, d50)
            val adapted = product(inverseBradford,
                product(diagonal(DoubleArray(3) { d65Cones[it] / d50Cones[it] }), bradford))
            val transform = product(xyzToOutput, product(adapted, toXyzD50))
            require(transform.all(Double::isFinite)) { "DNG forward color transform is not finite." }
            return DngColorTransform(space, Chromaticity(white[0] / sum, white[1] / sum), transform)
        }

        private fun normalizedForwardMatrix(forward: List<Double>, field: String = "ForwardMatrix1"): DoubleArray {
            val matrix = forward.toDoubleArray()
            val mappedWhite = apply(matrix, doubleArrayOf(1.0, 1.0, 1.0))
            // Valid rows target D50. Normalize small rational rounding differences only.
            require(mappedWhite.indices.all { abs(mappedWhite[it] - d50[it]) <= .002 }) {
                "DNG $field does not map camera white to D50."
            }
            val normalized = DoubleArray(9) { matrix[it] * (d50[it / 3] / mappedWhite[it / 3]) }
            inverse(normalized) // Apply the same conditioning bound as other DNG transforms.
            return normalized
        }

        /** Low-level matrix path for callers that already established the calibration assumptions. */
        fun fromSingleCalibration(
            colorMatrix1: List<Double>,
            asShotNeutral: List<Double>,
            space: Space
        ): DngColorTransform {
            require(colorMatrix1.size == 9 && colorMatrix1.all(Double::isFinite)) {
                "ColorMatrix1 must contain nine finite values."
            }
            require(asShotNeutral.size == 3 && asShotNeutral.all { it.isFinite() && it > 0.0 }) {
                "AsShotNeutral must contain three positive finite values."
            }
            val neutral = asShotNeutral.toDoubleArray()
            val cameraToXyz = inverse(colorMatrix1.toDoubleArray())
            val white = apply(cameraToXyz, neutral)
            require(white.all { it.isFinite() && it > 0.0 }) { "Invalid inferred DNG white point." }
            val unitWhite = doubleArrayOf(white[0] / white[1], 1.0, white[2] / white[1])
            val sum = unitWhite.sum()
            require(sum.isFinite() && unitWhite.all { it > 0.0 }) { "Invalid normalized DNG white point." }

            // Each row has already received gains nGreen / nChannel. Recover its
            // native values before applying the inverse of the calibrated XYZ-to-camera matrix.
            val undoBalance = DoubleArray(3) { neutral[it] / neutral[1] }
            require(undoBalance.all { it.isFinite() && it > 0.0 }) { "Invalid DNG white-balance gains." }
            val nativeXyz = product(cameraToXyz, diagonal(undoBalance))

            // In the linear Bradford model the intermediate D50 gains cancel for a D65 output.
            val sourceCones = apply(bradford, unitWhite)
            require(sourceCones.all { it.isFinite() && it > 0.0 }) { "Invalid Bradford source white." }
            val coneGains = DoubleArray(3) { d65Cones[it] / sourceCones[it] }
            require(coneGains.all { it.isFinite() && it > 0.0 }) { "Invalid Bradford adaptation gains." }
            val adaptation = product(inverseBradford, product(diagonal(coneGains), bradford))
            val xyzToOutput = when (space) {
                Space.LINEAR_SRGB -> xyzToSrgb
                Space.LINEAR_DISPLAY_P3 -> xyzToP3
            }
            val transform = product(xyzToOutput, product(adaptation, nativeXyz))
            require(transform.all(Double::isFinite)) { "DNG color transform is not finite." }
            return DngColorTransform(space, Chromaticity(unitWhite[0] / sum, unitWhite[1] / sum), transform)
        }

        private fun diagonal(values: DoubleArray): DoubleArray = doubleArrayOf(
            values[0], 0.0, 0.0,
            0.0, values[1], 0.0,
            0.0, 0.0, values[2]
        )

        private fun apply(matrix: DoubleArray, vector: DoubleArray): DoubleArray = DoubleArray(3) { row ->
            val i = row * 3
            matrix[i] * vector[0] + matrix[i + 1] * vector[1] + matrix[i + 2] * vector[2]
        }

        private fun product(left: DoubleArray, right: DoubleArray): DoubleArray = DoubleArray(9) { i ->
            val row = (i / 3) * 3
            val column = i % 3
            left[row] * right[column] + left[row + 1] * right[column + 3] + left[row + 2] * right[column + 6]
        }

        private fun inverse(matrix: DoubleArray): DoubleArray {
            val scale = matrix.maxOf { abs(it) }
            require(scale.isFinite() && scale > 0.0) { "The DNG color matrix is singular." }
            val normalized = DoubleArray(9) { matrix[it] / scale }
            val (a, b, c, d, e) = normalized
            val f = normalized[5]
            val g = normalized[6]
            val h = normalized[7]
            val i = normalized[8]
            val adjugate = doubleArrayOf(
                e * i - f * h, c * h - b * i, b * f - c * e,
                f * g - d * i, a * i - c * g, c * d - a * f,
                d * h - e * g, b * g - a * h, a * e - b * d
            )
            val determinant = a * adjugate[0] + b * adjugate[3] + c * adjugate[6]
            require(determinant.isFinite() && determinant != 0.0) { "The DNG color matrix is singular." }
            val inverseNormalized = DoubleArray(9) { adjugate[it] / determinant }
            val condition = rowSumNorm(normalized) * rowSumNorm(inverseNormalized)
            require(condition.isFinite() && condition <= MAX_CONDITION) {
                "The DNG color matrix is too close to singular."
            }
            return DoubleArray(9) { inverseNormalized[it] / scale }.also {
                require(it.all(Double::isFinite)) { "The inverse DNG color matrix is not finite." }
            }
        }

        private fun rowSumNorm(matrix: DoubleArray): Double = (0..2).maxOf { row ->
            val i = row * 3
            abs(matrix[i]) + abs(matrix[i + 1]) + abs(matrix[i + 2])
        }
    }
}
