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
        CanonCr2Layout.EOS_350D.sensorWidth, CanonCr2Layout.EOS_350D.sensorHeight,
        CanonCr2Layout.EOS_350D.cropLeft, CanonCr2Layout.EOS_350D.cropTop,
        CanonCr2Layout.EOS_350D.outputWidth, CanonCr2Layout.EOS_350D.outputHeight, 4095, "RGGB",
        "8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38"
    ),
    CANON_EOS_400D_LOSSLESS_12(
        "Canon EOS 400D", "Canon", "Canon EOS 400D DIGITAL", RegularPrecisionFormat.CANON_400D_CR2,
        CanonCr2Layout.EOS_400D.sensorWidth, CanonCr2Layout.EOS_400D.sensorHeight,
        CanonCr2Layout.EOS_400D.cropLeft, CanonCr2Layout.EOS_400D.cropTop,
        CanonCr2Layout.EOS_400D.outputWidth, CanonCr2Layout.EOS_400D.outputHeight, 3726, "RGGB",
        "0e752ddaf81795885efc6443c78e5fee4d5f8f00c8d979ef20e235424f98d595"
    ),
    CANON_EOS_450D_LOSSLESS_14(
        "Canon EOS 450D", "Canon", "Canon EOS 450D", RegularPrecisionFormat.CANON_450D_CR2,
        CanonCr2Layout.EOS_450D.sensorWidth, CanonCr2Layout.EOS_450D.sensorHeight,
        CanonCr2Layout.EOS_450D.cropLeft, CanonCr2Layout.EOS_450D.cropTop,
        CanonCr2Layout.EOS_450D.outputWidth, CanonCr2Layout.EOS_450D.outputHeight, 15319, "RGGB",
        "e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a"
    ),
    CANON_EOS_40D_LOSSLESS_14(
        "Canon EOS 40D", "Canon", "Canon EOS 40D", RegularPrecisionFormat.CANON_40D_CR2,
        CanonCr2Layout.EOS_40D.sensorWidth, CanonCr2Layout.EOS_40D.sensorHeight,
        CanonCr2Layout.EOS_40D.cropLeft, CanonCr2Layout.EOS_40D.cropTop,
        CanonCr2Layout.EOS_40D.outputWidth, CanonCr2Layout.EOS_40D.outputHeight, 16_224, "RGGB",
        "775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be"
    ),
    CANON_EOS_30D_LOSSLESS_12(
        "Canon EOS 30D", "Canon", "Canon EOS 30D", RegularPrecisionFormat.CANON_30D_CR2,
        CanonCr2Layout.EOS_30D.sensorWidth, CanonCr2Layout.EOS_30D.sensorHeight,
        CanonCr2Layout.EOS_30D.cropLeft, CanonCr2Layout.EOS_30D.cropTop,
        CanonCr2Layout.EOS_30D.outputWidth, CanonCr2Layout.EOS_30D.outputHeight, 3398, "RGGB",
        "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f"
    ),
    CANON_EOS_1000D_LOSSLESS_12(
        "Canon EOS 1000D", "Canon", "Canon EOS 1000D", RegularPrecisionFormat.CANON_1000D_CR2,
        CanonCr2Layout.EOS_1000D.sensorWidth, CanonCr2Layout.EOS_1000D.sensorHeight,
        CanonCr2Layout.EOS_1000D.cropLeft, CanonCr2Layout.EOS_1000D.cropTop,
        CanonCr2Layout.EOS_1000D.outputWidth, CanonCr2Layout.EOS_1000D.outputHeight, 3651, "RGGB",
        "08b0843a7968315b68bd3c71a96c952ebf275d5b5eba4b6094ae8b103522584c"
    ),
    CANON_EOS_20D_LOSSLESS_12(
        "Canon EOS 20D", "Canon", "Canon EOS 20D", RegularPrecisionFormat.CANON_20D_CR2,
        CanonCr2Layout.EOS_20D.sensorWidth, CanonCr2Layout.EOS_20D.sensorHeight,
        CanonCr2Layout.EOS_20D.cropLeft, CanonCr2Layout.EOS_20D.cropTop,
        CanonCr2Layout.EOS_20D.outputWidth, CanonCr2Layout.EOS_20D.outputHeight, 4095, "RGGB",
        "db78660d48589130d99e0bc621424851eb0f84df052634fb5bc89c7a02fe7033"
    ),
    CANON_EOS_500D_LOSSLESS_14(
        "Canon EOS 500D", "Canon", "Canon EOS 500D", RegularPrecisionFormat.CANON_500D_CR2,
        CanonCr2Layout.EOS_500D.sensorWidth, CanonCr2Layout.EOS_500D.sensorHeight,
        CanonCr2Layout.EOS_500D.cropLeft, CanonCr2Layout.EOS_500D.cropTop,
        CanonCr2Layout.EOS_500D.outputWidth, CanonCr2Layout.EOS_500D.outputHeight, 14_000, "RGGB",
        "0b57eb8b0dece6f63d4ea61660279488121c9a0aa250113852fa84c051c6da3e"
    ),
    SONY_A7S_III_UNCOMPRESSED_14(
        "Sony A7S III", "SONY", "ILCE-7SM3", RegularPrecisionFormat.SONY_A7S_III_ARW,
        4288, 2848, 12, 8, 4240, 2832, 16383, "RGGB",
        "876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1"
    );

    val rowBytes: Int = sensorWidth * 3 / 2
    val blackLevel: Int get() = when (this) {
        CANON_EOS_350D_LOSSLESS_12, CANON_EOS_400D_LOSSLESS_12 -> 255
        CANON_EOS_40D_LOSSLESS_14 -> 1021
        CANON_EOS_30D_LOSSLESS_12 -> 127
        CANON_EOS_20D_LOSSLESS_12 -> 126
        else -> 0
    }
    val canonLayout: CanonCr2Layout? get() = when (this) {
        CANON_EOS_350D_LOSSLESS_12 -> CanonCr2Layout.EOS_350D
        CANON_EOS_400D_LOSSLESS_12 -> CanonCr2Layout.EOS_400D
        CANON_EOS_450D_LOSSLESS_14 -> CanonCr2Layout.EOS_450D
        CANON_EOS_40D_LOSSLESS_14 -> CanonCr2Layout.EOS_40D
        CANON_EOS_30D_LOSSLESS_12 -> CanonCr2Layout.EOS_30D
        CANON_EOS_1000D_LOSSLESS_12 -> CanonCr2Layout.EOS_1000D
        CANON_EOS_20D_LOSSLESS_12 -> CanonCr2Layout.EOS_20D
        CANON_EOS_500D_LOSSLESS_14 -> CanonCr2Layout.EOS_500D
        else -> null
    }
    private val colors = LongArray(4) { "RGB".indexOf(mosaic[it]).toLong() }

    fun matchesCfa(pattern: LongArray): Boolean = colors.contentEquals(pattern)

    fun colorAt(x: Int, y: Int): Int = colors[(y and 1) * 2 + (x and 1)].toInt()

    fun matchesCameraTags(make: String?, model: String?): Boolean =
        make == makeTag && (canonLayout?.acceptsModel(model) ?: (model == modelTag))

    fun matchesDimensions(width: Int, height: Int): Boolean = width == this.width && height == this.height

    fun acceptsIdentity(source: RegularPrecisionSource.Identity): Boolean {
        if (!matchesDimensions(source.width, source.height)) return false
        // Camera variants can share an output crop. Known originals still retain their camera identity.
        if (entries.any { it != this && it.sampleSha256 == source.sha256 }) return false
        val canon = canonLayout
        val sourceBytes = when {
            canon != null -> CanonCr2Sensor.MIN_BYTES.toLong()..canon.sourceLimit.toLong()
            this == SONY_A7S_III_UNCOMPRESSED_14 ->
                (2L * sensorWidth * sensorHeight + 8)..SonyTaggedArwSensor.MAX_BYTES.toLong()
            else -> (rowBytes.toLong() * sensorHeight + 8)..NikonPackedNefSensor.MAX_BYTES.toLong()
        }
        return source.byteLength in sourceBytes
    }

    // XYZ-to-camera reference records from dcraw 9.28 and the pinned Sony LibRaw matrix.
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
        CANON_EOS_400D_LOSSLESS_12 -> listOf(
            .7054, -.1501, -.0990,
            -.8156, 1.5544, .2812,
            -.1278, .1414, .7796
        )
        CANON_EOS_450D_LOSSLESS_14 -> listOf(
            .5784, -.0262, -.0821,
            -.7539, 1.5064, .2672,
            -.1982, .2681, .7427
        )
        CANON_EOS_40D_LOSSLESS_14 -> listOf(
            .6071, -.0747, -.0856,
            -.7653, 1.5365, .2441,
            -.2025, .2553, .7315
        )
        CANON_EOS_30D_LOSSLESS_12 -> listOf(
            .6257, -.0303, -.1000,
            -.7880, 1.5621, .2396,
            -.1714, .1904, .7046
        )
        CANON_EOS_1000D_LOSSLESS_12 -> listOf(
            .6771, -.1139, -.0977,
            -.7818, 1.5123, .2928,
            -.1244, .1437, .7533
        )
        CANON_EOS_20D_LOSSLESS_12 -> listOf(
            .6599, -.0537, -.0891,
            -.8071, 1.5783, .2424,
            -.1983, .2234, .7462
        )
        CANON_EOS_500D_LOSSLESS_14 -> listOf(
            .4763, .0712, -.0646,
            -.6821, 1.4399, .2640,
            -.1921, .3276, .6561
        )
        SONY_A7S_III_UNCOMPRESSED_14 -> listOf(
            .6912, -.2127, -.0469,
            -.4470, 1.2175, .2587,
            -.0398, .1478, .6492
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
    val black = blackLevel
    val range = (whiteLevel - black).toDouble()
    writeDemosaicedCameraRow(y, left, count, target, redGain, blueGain,
        { x, row -> sample(x, row).toDouble() }, { (it - black) / range }, checkActive)
}

internal inline fun RegularRawCameraCapability.writeDemosaicedCameraRow(
    y: Int, left: Int, count: Int, target: FloatArray, redGain: Double, blueGain: Double,
    sample: (Int, Int) -> Double, normalize: (Double) -> Double, checkActive: () -> Unit,
    columns: IntArray? = null
) {
    require(y in 0 until height && count in 1..width && left in 0..width - count && target.size == count * 3)
    require(columns == null || columns.size == count)
    val sensorY = y + cropTop
    checkActive()
    for (column in 0 until count) {
        if ((column and 63) == 0) checkActive()
        val x = (columns?.get(column) ?: (column + left)) + cropLeft
        val center = sample(x, sensorY)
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
        target[column * 3] = (normalize(red) * redGain).toFloat()
        target[column * 3 + 1] = normalize(green).toFloat()
        target[column * 3 + 2] = (normalize(blue) * blueGain).toFloat()
    }
    checkActive()
}

internal fun RegularPrecisionFormat.supportsRawSizedDelivery(): Boolean =
    this == RegularPrecisionFormat.DNG || RegularRawCameraCapability.forFormat(this) != null
