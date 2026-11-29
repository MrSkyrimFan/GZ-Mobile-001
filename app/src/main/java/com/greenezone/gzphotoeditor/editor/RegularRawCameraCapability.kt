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
    );

    val rowBytes: Int = sensorWidth * 3 / 2
    private val colors = LongArray(4) { "RGB".indexOf(mosaic[it]).toLong() }

    fun matchesCfa(pattern: LongArray): Boolean = colors.contentEquals(pattern)

    fun colorAt(x: Int, y: Int): Int = colors[(y and 1) * 2 + (x and 1)].toInt()

    fun matchesDimensions(width: Int, height: Int): Boolean = width == this.width && height == this.height

    fun acceptsIdentity(source: RegularPrecisionSource.Identity): Boolean {
        val rasterBytes = rowBytes.toLong() * sensorHeight
        return matchesDimensions(source.width, source.height) &&
            source.byteLength in (rasterBytes + 8)..NikonPackedNefSensor.MAX_BYTES.toLong()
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
    }

    companion object {
        fun forFormat(format: RegularPrecisionFormat): RegularRawCameraCapability? =
            entries.firstOrNull { it.format == format }
    }
}
