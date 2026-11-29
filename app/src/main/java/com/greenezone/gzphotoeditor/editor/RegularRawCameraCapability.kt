package com.greenezone.gzphotoeditor.editor

/** Only explicitly verified camera and sensor encodings can enter the native RAW routes. */
internal enum class RegularRawCameraCapability(
    val camera: String,
    val makeTag: String,
    val modelTag: String,
    val format: RegularPrecisionFormat,
    val sensorWidth: Int,
    val sensorHeight: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val width: Int,
    val height: Int,
    val whiteLevel: Int,
    mosaic: String,
    val sampleSha256: String
) {
    NIKON_D1H_UNCOMPRESSED_12(
        "Nikon D1H", "NIKON CORPORATION", "NIKON D1H", RegularPrecisionFormat.NIKON_D1H_NEF,
        2012, 1324, 6, 6, 2000, 1312, 4095, "BGGR",
        "d110b80a8b10a3a67b5cd1c15ef33f1a6397557b73d5d3f4e565739f0c072571"
    ),
    NIKON_D2H_UNCOMPRESSED_12(
        "Nikon D2H", "NIKON CORPORATION", "NIKON D2H", RegularPrecisionFormat.NIKON_D2H_NEF,
        2496, 1648, 16, 8, 2464, 1632, 4095, "GBRG",
        "27927b15a7145ceae6236b30472b533875d42e7bb2d8bf6f38e3a1babd80cd5b"
    ),
    CANON_EOS_350D_LOSSLESS_12(
        "Canon EOS 350D", "Canon", "Canon EOS 350D DIGITAL", RegularPrecisionFormat.CANON_350D_CR2,
        Canon350DCr2Sensor.SENSOR_WIDTH, Canon350DCr2Sensor.SENSOR_HEIGHT,
        Canon350DCr2Sensor.CROP_LEFT, Canon350DCr2Sensor.CROP_TOP,
        Canon350DCr2Sensor.WIDTH, Canon350DCr2Sensor.HEIGHT, 4095, "RGGB",
        "8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38"
    );

    val rowBytes: Int = sensorWidth * 3 / 2
    val blackLevel: Int get() = if (this == CANON_EOS_350D_LOSSLESS_12) 255 else 0
    private val colors = LongArray(4) { "RGB".indexOf(mosaic[it]).toLong() }

    fun matchesCfa(pattern: LongArray): Boolean = colors.contentEquals(pattern)

    fun colorAt(x: Int, y: Int): Int = colors[(y and 1) * 2 + (x and 1)].toInt()

    fun matchesDimensions(width: Int, height: Int): Boolean = width == this.width && height == this.height

    fun acceptsIdentity(source: RegularPrecisionSource.Identity): Boolean {
        if (!matchesDimensions(source.width, source.height)) return false
        val sourceBytes = if (this == CANON_EOS_350D_LOSSLESS_12)
            Canon350DCr2Sensor.MIN_BYTES.toLong()..Canon350DCr2Sensor.MAX_BYTES.toLong()
        else (rowBytes.toLong() * sensorHeight + 8)..NikonPackedNefSensor.MAX_BYTES.toLong()
        return source.byteLength in sourceBytes
    }

    // XYZ-to-camera reference records from unrestricted dcraw 9.28.
    // See docs/REGULAR_RAW_CAMERA_VARIANTS.md for rights and reference custody.
    fun xyzToCameraReference(): List<Double> = when (this) {
        NIKON_D1H_UNCOMPRESSED_12 -> listOf(
            .7577, -.2166, -.0926,
            -.7454, 1.5592, .1934,
            -.2377, .2808, .8606
        )
        NIKON_D2H_UNCOMPRESSED_12 -> listOf(
            .5710, -.0901, -.0615,
            -.8594, 1.6617, .2024,
            -.2975, .4120, .6830
        )
        CANON_EOS_350D_LOSSLESS_12 -> listOf(
            .6018, -.0617, -.0965,
            -.8645, 1.5881, .2975,
            -.1530, .1719, .7642
        )
    }

    companion object {
        fun forFormat(format: RegularPrecisionFormat): RegularRawCameraCapability? =
            entries.firstOrNull { it.format == format }
    }
}

/** Bilinear sampling keeps original CFA phase and uses sensor neighbors outside the nominal crop. */
internal inline fun RegularRawCameraCapability.writeCameraRow(
    y: Int, left: Int, count: Int, target: FloatArray, redGain: Double, blueGain: Double,
    sample: (Int, Int) -> Int, checkActive: () -> Unit
) {
    require(y in 0 until height && count in 1..width && left in 0..width - count && target.size == count * 3)
    val sensorY = y + cropTop
    val black = blackLevel
    val range = (whiteLevel - black).toDouble()
    checkActive()
    for (column in 0 until count) {
        if ((column and 63) == 0) checkActive()
        val x = column + left + cropLeft
        val center = sample(x, sensorY).toDouble()
        val across = (sample(x - 1, sensorY) + sample(x + 1, sensorY)) / 2.0
        val along = (sample(x, sensorY - 1) + sample(x, sensorY + 1)) / 2.0
        val red: Double
        val green: Double
        val blue: Double
        val channel = colorAt(x, sensorY)
        if (channel != 1) {
            val diagonals = (sample(x - 1, sensorY - 1) + sample(x + 1, sensorY - 1) +
                sample(x - 1, sensorY + 1) + sample(x + 1, sensorY + 1)) / 4.0
            green = (across + along) / 2.0
            red = if (channel == 0) center else diagonals
            blue = if (channel == 0) diagonals else center
        } else {
            val redAcross = colorAt(x xor 1, sensorY) == 0
            green = center
            red = if (redAcross) across else along
            blue = if (redAcross) along else across
        }
        target[column * 3] = ((red - black) / range * redGain).toFloat()
        target[column * 3 + 1] = ((green - black) / range).toFloat()
        target[column * 3 + 2] = ((blue - black) / range * blueGain).toFloat()
    }
    checkActive()
}
