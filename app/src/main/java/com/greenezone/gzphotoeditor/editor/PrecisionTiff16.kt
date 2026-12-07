package com.greenezone.gzphotoeditor.editor

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Bounded classic TIFF 6.0 with an embedded ICC.1 v4 RGB display profile. */
internal object PrecisionTiff16 {
    const val MAX_EDGE = PrecisionPng16.MAX_EDGE
    const val MAX_PIXELS = PrecisionPng16.MAX_PIXELS
    const val MAX_PROFILE_BYTES = 64 * 1024

    private const val TARGET_STRIP_BYTES = 64 * 1024
    private const val TIFF_BYTE = 1
    private const val TIFF_SHORT = 3
    private const val TIFF_LONG = 4
    private const val TIFF_RATIONAL = 5
    private const val TIFF_UNDEFINED = 7
    private const val MAX_SAMPLE = 65_535

    enum class ColorSpace { SRGB, DISPLAY_P3 }

    data class Info(
        val width: Int,
        val height: Int,
        val hasAlpha: Boolean,
        val colorSpace: ColorSpace,
        val stripCount: Int,
        val byteCount: Long
    )

    /**
     * Consumes complete interleaved RGB or straight RGBA Float32 rows in the declared linear
     * gamut. RGB receives exposure and SDR transfer encoding. Alpha is normalized coverage.
     * The caller owns the stream and may publish the staged result after this call succeeds.
     */
    fun writeLinearRgb(
        width: Int,
        height: Int,
        destination: OutputStream,
        colorSpace: ColorSpace,
        iccProfile: ByteArray,
        hasAlpha: Boolean = false,
        exposureEv: Float = 0f,
        cancelCheck: () -> Unit = {},
        fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearRgb(
        width, height, destination, colorSpace, iccProfile, hasAlpha, exposureEv, cancelCheck,
        RegularPrecisionFormat.PNG16, fillRow
    )

    internal fun writeLinearRgb(
        width: Int, height: Int, destination: OutputStream, colorSpace: ColorSpace, iccProfile: ByteArray,
        hasAlpha: Boolean, exposureEv: Float, cancelCheck: () -> Unit,
        sourceFormat: RegularPrecisionFormat, fillRow: (Int, FloatArray) -> Unit
    ): Info = writeLinearRgb(width, height, destination, colorSpace, iccProfile, hasAlpha, exposureEv,
        cancelCheck, sourceFormat, null, fillRow)

    internal fun writeLinearRgb(
        width: Int, height: Int, destination: OutputStream, colorSpace: ColorSpace, iccProfile: ByteArray,
        hasAlpha: Boolean, exposureEv: Float, cancelCheck: () -> Unit,
        sourceFormat: RegularPrecisionFormat, xmpPacket: ByteArray?, fillRow: (Int, FloatArray) -> Unit
    ): Info {
        require(PrecisionPng16.supportsOutputDimensions(width, height, sourceFormat)) {
            "TIFF dimensions exceed the supported range."
        }
        require(exposureEv.isFinite() && exposureEv in -2f..2f) { "Exposure must be from -2 to +2 EV." }
        require(iccProfile.size in 132..MAX_PROFILE_BYTES) { "ICC profile size exceeds the supported range." }
        cancelCheck()
        val profile = iccProfile.copyOf()
        require(workingProfileColorSpace(profile) == colorSpace) {
            "ICC colorants do not match the declared working color space."
        }
        val channels = if (hasAlpha) 4 else 3
        val rowBytes = Math.multiplyExact(width, channels * 2)
        val rowsPerStrip = minOf(height, TARGET_STRIP_BYTES / rowBytes).coerceAtLeast(1)
        val stripCount = (height + rowsPerStrip - 1) / rowsPerStrip
        val header = makeHeader(width, height, channels, rowBytes, rowsPerStrip, stripCount, profile, xmpPacket)
        val byteCount = Math.addExact(header.size, Math.multiplyExact(rowBytes, height)).toLong()
        val factor = 2.0.pow(exposureEv.toDouble())
        val linear = FloatArray(width * channels)
        val encoded = ByteBuffer.allocate(rowBytes).order(ByteOrder.LITTLE_ENDIAN)
        cancelCheck()
        destination.write(header)
        for (y in 0 until height) {
            cancelCheck()
            linear.fill(Float.NaN)
            fillRow(y, linear)
            encoded.clear()
            for (x in 0 until width) {
                if (x % 128 == 0) cancelCheck()
                val offset = x * channels
                for (c in 0..2) encoded.putShort(encodeRgb(linear[offset + c], factor).toShort())
                if (hasAlpha) {
                    val alpha = linear[offset + 3]
                    require(alpha in 0f..1f) { "TIFF alpha must be straight coverage from 0 to 1." }
                    encoded.putShort((alpha.toDouble() * MAX_SAMPLE).roundToInt().toShort())
                }
            }
            cancelCheck()
            destination.write(encoded.array())
        }
        cancelCheck()
        return Info(width, height, hasAlpha, colorSpace, stripCount, byteCount)
    }

    private fun encodeRgb(linear: Float, factor: Double): Int {
        require(linear.isFinite()) { "The linear source did not supply a complete finite TIFF RGB row." }
        // Same IEC sRGB SDR transfer as PrecisionPng16. Display P3 also uses this transfer.
        val clipped = (linear * factor).coerceIn(0.0, 1.0)
        val encoded = if (clipped <= .0031308) clipped * 12.92
            else 1.055 * clipped.pow(1.0 / 2.4) - .055
        return (encoded * MAX_SAMPLE).roundToInt().coerceIn(0, MAX_SAMPLE)
    }

    private fun makeHeader(
        width: Int,
        height: Int,
        channels: Int,
        rowBytes: Int,
        rowsPerStrip: Int,
        stripCount: Int,
        profile: ByteArray,
        xmpPacket: ByteArray?
    ): ByteArray {
        require(xmpPacket == null || xmpPacket.size in 5..RegularCatalogXmp.MAX_BYTES)
        val entryCount = (if (channels == 4) 17 else 16) + if (xmpPacket == null) 0 else 1
        var next = 8 + 2 + entryCount * 12 + 4
        fun reserve(count: Int): Int = next.also { next = Math.addExact(next, count) }
        val bits = reserve(channels * 2)
        val formats = reserve(channels * 2)
        val resolution = reserve(8)
        val offsets = if (stripCount == 1) null else reserve(Math.multiplyExact(stripCount, 4))
        val lengths = if (stripCount == 1) null else reserve(Math.multiplyExact(stripCount, 4))
        val profileOffset = reserve(profile.size)
        val xmpOffset = xmpPacket?.let { reserve((it.size + 1) and -2) }
        val pixels = next
        val header = ByteBuffer.allocate(pixels).order(ByteOrder.LITTLE_ENDIAN)

        fun entry(tag: Int, type: Int, count: Int, value: Int) {
            header.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
        }

        header.put(0x49).put(0x49).putShort(42).putInt(8)
        header.putShort(entryCount.toShort())
        entry(256, TIFF_LONG, 1, width)
        entry(257, TIFF_LONG, 1, height)
        entry(258, TIFF_SHORT, channels, bits)
        entry(259, TIFF_SHORT, 1, 1) // Uncompressed.
        entry(262, TIFF_SHORT, 1, 2) // RGB.
        entry(273, TIFF_LONG, stripCount, offsets ?: pixels)
        entry(274, TIFF_SHORT, 1, 1) // Top-left.
        entry(277, TIFF_SHORT, 1, channels)
        entry(278, TIFF_LONG, 1, rowsPerStrip)
        entry(279, TIFF_LONG, stripCount, lengths ?: Math.multiplyExact(rowBytes, height))
        entry(282, TIFF_RATIONAL, 1, resolution)
        entry(283, TIFF_RATIONAL, 1, resolution)
        entry(284, TIFF_SHORT, 1, 1) // Contiguous samples.
        entry(296, TIFF_SHORT, 1, 1) // No absolute physical resolution.
        if (channels == 4) entry(338, TIFF_SHORT, 1, 2) // Unassociated alpha.
        entry(339, TIFF_SHORT, channels, formats) // Unsigned integer.
        if (xmpPacket != null) entry(700, TIFF_BYTE, xmpPacket.size, requireNotNull(xmpOffset))
        entry(34_675, TIFF_UNDEFINED, profile.size, profileOffset)
        header.putInt(0) // No next IFD.

        for (channel in 0 until channels) {
            header.putShort(bits + channel * 2, 16)
            header.putShort(formats + channel * 2, 1)
        }
        header.putInt(resolution, 1).putInt(resolution + 4, 1)
        if (offsets != null && lengths != null) {
            for (index in 0 until stripCount) {
                val row = Math.multiplyExact(index, rowsPerStrip)
                val length = Math.multiplyExact(minOf(rowsPerStrip, height - row), rowBytes)
                val address = Math.addExact(pixels, Math.multiplyExact(row, rowBytes))
                header.putInt(offsets + index * 4, address)
                header.putInt(lengths + index * 4, length)
            }
        }
        header.position(profileOffset)
        header.put(profile)
        if (xmpPacket != null) header.put(xmpPacket)
        return header.array()
    }

    private data class Tag(val offset: Int, val size: Int)

    private val colorantTags = listOf("rXYZ", "gXYZ", "bXYZ")
    private val curveTags = listOf("rTRC", "gTRC", "bTRC")
    private val workingTags = colorantTags + curveTags + listOf("wtpt", "chad", "desc", "cprt")
    private val d50 = doubleArrayOf(.9642, 1.0, .8249)
    private val chromaticAdaptation = doubleArrayOf(
        1.047930, .022947, -.050192, .029628, .990434, -.017074, -.009243, .015055, .751874
    )
    private val srgbColorants = listOf(
        doubleArrayOf(.436066, .222493, .013924),
        doubleArrayOf(.385152, .716887, .097081),
        doubleArrayOf(.143078, .060620, .714099)
    )
    private val displayP3Colorants = listOf(
        doubleArrayOf(.515146, .241200, -.001050),
        doubleArrayOf(.292010, .692223, .041878),
        doubleArrayOf(.157139, .066577, .784276)
    )
    private val srgbCurve = doubleArrayOf(2.4, 1.0 / 1.055, .055 / 1.055, 1.0 / 12.92, .04045)

    /** Validates and identifies the supported working profile used by TIFF import and export. */
    internal fun workingProfileColorSpace(profile: ByteArray): ColorSpace {
        require(profile.size in 132..MAX_PROFILE_BYTES) { "ICC profile size exceeds the supported range." }
        // ICC data is big endian even when embedded in a little-endian TIFF.
        val data = ByteBuffer.wrap(profile).order(ByteOrder.BIG_ENDIAN)
        val version = data.getInt(8)
        require(profile.size % 4 == 0 && data.getInt(0) == profile.size && data.signature(36) == "acsp") {
            "Invalid ICC profile signature or size."
        }
        require(version ushr 24 == 4 && ((version ushr 20) and 15) <= 4 &&
            ((version ushr 16) and 15) <= 9 && (version and 65_535) == 0 &&
            data.signature(12) == "mntr" && data.signature(16) == "RGB " && data.signature(20) == "XYZ ") {
            "The TIFF requires an ICC v4 RGB display profile with XYZ PCS."
        }
        val flags = data.getInt(44)
        require(flags == 1 || flags == 3) { "The ICC profile must identify itself as embedded." }
        require(data.getInt(64) in 0..3 && (100 until 128).all { profile[it] == 0.toByte() }) {
            "Invalid ICC rendering intent or reserved header field."
        }
        try {
            LocalDateTime.of(data.word(24), data.word(26), data.word(28), data.word(30), data.word(32), data.word(34))
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("Invalid ICC creation date.")
        }
        require(data.closeTo(68, d50, .00005)) { "The ICC PCS illuminant must be D50." }
        verifyProfileId(profile)

        val count = data.getInt(128)
        require(count == workingTags.size) { "The ICC profile must contain the supported RGB matrix and TRCs." }
        val tableEnd = 132 + count * 12
        require(tableEnd <= profile.size) { "Truncated ICC tag table." }
        val tags = buildMap {
            repeat(count) { index ->
                val entry = 132 + index * 12
                val name = data.signature(entry)
                val offset = data.getInt(entry + 4)
                val size = data.getInt(entry + 8)
                require(name in workingTags && name !in this) { "Unsupported or duplicate ICC tag." }
                require(offset >= tableEnd && offset % 4 == 0 && size >= 8 && offset <= profile.size - size) {
                    "ICC tag range exceeds the profile."
                }
                require(data.getInt(offset + 4) == 0) { "Invalid ICC tag reserved field." }
                put(name, Tag(offset, size))
            }
        }
        // Multiple TRC entries may reference the same complete data element.
        var end = tableEnd
        for (tag in tags.values.distinct().sortedBy { it.offset }) {
            require(tag.offset >= end) { "ICC tag elements overlap." }
            end = tag.offset + tag.size
        }
        require((end + 3) / 4 * 4 == profile.size) { "ICC profile contains undeclared trailing data." }

        fun matchesColorants(colorants: List<DoubleArray>): Boolean =
            colorantTags.indices.all { i -> data.matchesXyz(tags.getValue(colorantTags[i]), colorants[i], .001) }
        val colorSpace = when {
            matchesColorants(srgbColorants) -> ColorSpace.SRGB
            matchesColorants(displayP3Colorants) -> ColorSpace.DISPLAY_P3
            else -> throw IllegalArgumentException("ICC colorants do not match a supported working color space.")
        }
        for (name in curveTags) data.requireSrgbCurve(tags.getValue(name))
        require(data.matchesXyz(tags.getValue("wtpt"), d50, .00005)) { "The ICC media white point must be D50." }
        val adaptation = tags.getValue("chad")
        require(adaptation.size == 44 && data.signature(adaptation.offset) == "sf32" &&
            data.closeTo(adaptation.offset + 8, chromaticAdaptation, .001)) {
            "ICC chromatic adaptation does not match the working D65 white."
        }
        data.requireLocalizedText(tags.getValue("desc"))
        data.requireLocalizedText(tags.getValue("cprt"))
        return colorSpace
    }

    private fun verifyProfileId(profile: ByteArray) {
        val id = profile.copyOfRange(84, 100)
        if (id.all { it == 0.toByte() }) return
        val canonical = profile.copyOf()
        canonical.fill(0, 44, 48)
        canonical.fill(0, 64, 68)
        canonical.fill(0, 84, 100)
        // ICC.1 §7.2.18 defines these MD5 bytes as the profile identifier.
        require(MessageDigest.getInstance("MD5").digest(canonical).contentEquals(id)) { "ICC profile ID does not match." }
    }

    private fun ByteBuffer.matchesXyz(tag: Tag, expected: DoubleArray, tolerance: Double): Boolean =
        tag.size == 20 && signature(tag.offset) == "XYZ " && closeTo(tag.offset + 8, expected, tolerance)

    private fun ByteBuffer.requireSrgbCurve(tag: Tag) {
        require((tag.size == 32 || tag.size == 40) && signature(tag.offset) == "para") {
            "Unsupported ICC RGB transfer curve."
        }
        val function = word(tag.offset + 8)
        require((function == 3 && tag.size == 32 || function == 4 && tag.size == 40) &&
            word(tag.offset + 10) == 0 && closeTo(tag.offset + 12, srgbCurve, 2.0 / 65_536) &&
            (function != 4 || getInt(tag.offset + 32) == 0 && getInt(tag.offset + 36) == 0)) {
            "ICC transfer curve differs from the sRGB encoding used for TIFF output."
        }
    }

    private fun ByteBuffer.requireLocalizedText(tag: Tag) {
        require(tag.size >= 28 && signature(tag.offset) == "mluc") { "Invalid ICC localized text." }
        val count = getInt(tag.offset + 8)
        require(count in 1..16 && getInt(tag.offset + 12) == 12 && 16 + count * 12 <= tag.size) {
            "Invalid ICC localized text records."
        }
        repeat(count) { index ->
            val entry = tag.offset + 16 + index * 12
            val byteCount = getInt(entry + 4)
            val offset = getInt(entry + 8)
            require(byteCount > 0 && byteCount % 2 == 0 && offset >= 16 + count * 12 &&
                offset % 2 == 0 && offset <= tag.size - byteCount) { "Invalid ICC localized text range." }
        }
    }

    private fun ByteBuffer.signature(offset: Int): String = String(array(), offset, 4, Charsets.US_ASCII)

    private fun ByteBuffer.word(offset: Int): Int = getShort(offset).toInt() and 65_535

    private fun ByteBuffer.closeTo(offset: Int, expected: DoubleArray, tolerance: Double): Boolean =
        expected.indices.all { i -> abs(getInt(offset + i * 4) / 65_536.0 - expected[i]) <= tolerance }
}
