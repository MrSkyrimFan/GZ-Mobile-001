package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Original ICC.1 v4.3 matrix/TRC profiles for embedding with Regular's SDR RGB samples. */
internal object PrecisionWorkingProfiles {
    private val d50 = intArrayOf(63_190, 65_536, 54_061)

    // ICC D50 and D65 Bradford adaptation in signed s15Fixed16, rounded from the public matrices.
    private val d65ToD50 = intArrayOf(68_674, 1_502, -3_291, 1_939, 64_912, -1_119, -606, 988, 49_262)
    private val srgbColumns = listOf(
        intArrayOf(28_576, 14_581, 912),
        intArrayOf(25_239, 46_983, 6_361),
        intArrayOf(9_375, 3_972, 46_788)
    )
    private val displayP3Columns = listOf(
        intArrayOf(33_759, 15_807, -69),
        intArrayOf(19_135, 45_366, 2_745),
        intArrayOf(10_296, 4_363, 51_385)
    )

    // ICC parametric type 3, in the order g, a, b, c, d for the IEC sRGB inverse transfer.
    private val srgbCurve = intArrayOf(157_286, 62_119, 3_417, 5_072, 2_651)
    private val srgb = profile("GZ Editor Pro sRGB", srgbColumns)
    private val displayP3 = profile("GZ Editor Pro Display P3", displayP3Columns)

    fun bytes(colorSpace: PrecisionTiff16.ColorSpace): ByteArray = when (colorSpace) {
        PrecisionTiff16.ColorSpace.SRGB -> srgb.copyOf()
        PrecisionTiff16.ColorSpace.DISPLAY_P3 -> displayP3.copyOf()
    }

    private fun profile(description: String, columns: List<IntArray>): ByteArray {
        val transfer = fixedData("para", srgbCurve, function = 3)
        val tags = listOf(
            "desc" to localized(description),
            "cprt" to localized("Copyright 2026 Greenezone Software LLC"),
            "wtpt" to fixedData("XYZ ", d50),
            "chad" to fixedData("sf32", d65ToD50),
            "rXYZ" to fixedData("XYZ ", columns[0]),
            "gXYZ" to fixedData("XYZ ", columns[1]),
            "bXYZ" to fixedData("XYZ ", columns[2]),
            "rTRC" to transfer,
            "gTRC" to transfer,
            "bTRC" to transfer
        )
        // The three channels intentionally point to the same encoded transfer data.
        val offsets = mutableMapOf<ByteArray, Int>()
        var next = 132 + 12 * tags.size
        for ((_, data) in tags) {
            if (data in offsets) continue
            offsets[data] = next
            next += (data.size + 3) / 4 * 4
        }

        val output = ByteBuffer.allocate(next)
        output.putInt(next)
        output.position(8)
        output.putInt(0x04300000) // ICC.1 v4.3, display class, RGB data and XYZ PCS.
        output.putSignature("mntr").putSignature("RGB ").putSignature("XYZ ")
        output.putShort(2026).putShort(11).putShort(28).putShort(0).putShort(0).putShort(0)
        output.putSignature("acsp")
        output.position(68)
        d50.forEach { output.putInt(it) }
        output.position(128)
        output.putInt(tags.size)
        for ((signature, data) in tags) {
            output.putSignature(signature).putInt(offsets.getValue(data)).putInt(data.size)
        }
        for ((data, offset) in offsets) {
            output.position(offset)
            output.put(data)
        }

        // ICC.1 §7.2.18 computes the identifier with flags, intent and the ID itself zeroed.
        val id = MessageDigest.getInstance("MD5").digest(output.array())
        output.position(84)
        output.put(id)
        output.putInt(44, 1) // Embedded, usable independently.
        output.putInt(64, 1) // Media-relative colorimetric rendering.
        return output.array()
    }

    private fun fixedData(signature: String, values: IntArray, function: Int? = null): ByteArray {
        val header = if (function == null) 8 else 12
        val data = ByteBuffer.allocate(header + values.size * 4)
        data.putSignature(signature).putInt(0)
        if (function != null) data.putShort(function.toShort()).putShort(0)
        values.forEach { data.putInt(it) }
        return data.array()
    }

    private fun localized(value: String): ByteArray {
        val text = value.toByteArray(Charsets.UTF_16BE)
        return ByteBuffer.allocate(28 + text.size)
            .putSignature("mluc").putInt(0).putInt(1).putInt(12)
            .putSignature("enUS").putInt(text.size).putInt(28).put(text).array()
    }

    private fun ByteBuffer.putSignature(value: String): ByteBuffer = put(value.toByteArray(Charsets.US_ASCII))
}
