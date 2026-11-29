package com.greenezone.gzphotoeditor.editor

/** Only an explicitly verified camera and sensor encoding can enter the native RAW route. */
internal enum class RegularRawCameraCapability(
    val camera: String,
    val makeTag: String,
    val modelTag: String,
    val sensorWidth: Int,
    val sensorHeight: Int,
    val inset: Int,
    val whiteLevel: Int,
    val sampleSha256: String
) {
    NIKON_D1H_UNCOMPRESSED_12(
        "Nikon D1H", "NIKON CORPORATION", "NIKON D1H", 2012, 1324, 6, 4095,
        "d110b80a8b10a3a67b5cd1c15ef33f1a6397557b73d5d3f4e565739f0c072571"
    );

    val width: Int get() = sensorWidth - 2 * inset
    val height: Int get() = sensorHeight - 2 * inset

    fun matchesDimensions(width: Int, height: Int): Boolean = width == this.width && height == this.height

    fun acceptsIdentity(source: RegularPrecisionSource.Identity): Boolean {
        val rasterBytes = sensorWidth.toLong() * sensorHeight * 12 / 8
        return matchesDimensions(source.width, source.height) &&
            source.byteLength in (rasterBytes + 8)..NikonD1hNefSensor.MAX_BYTES.toLong()
    }

    // The Nikon D1H XYZ-to-camera reference record from unrestricted dcraw 9.28.
    // See docs/REGULAR_RAW_CAMERA_VARIANTS.md for rights and reference custody.
    fun xyzToCameraReference(): List<Double> = listOf(
        .7577, -.2166, -.0926,
        -.7454, 1.5592, .1934,
        -.2377, .2808, .8606
    )
}
