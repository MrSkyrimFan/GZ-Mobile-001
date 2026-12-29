package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Test

class Canon30dPreviewTest {
    private val variant = RegularRawCameraCapability.CANON_EOS_30D_LOSSLESS_12
    private val profile = RegularLensProfile(
        "ab".repeat(32), 3504, 2336, 1600.0, 1600.0, 1752.0, 1168.0, .0078125, 0.0, 0.0, 0.0, 0.0
    )
    private val lens = profile.calibration(3504, 2336)

    private fun open() = generated().inputStream().use {
        RegularRawCameraSource.open(it, variant, null) {}
    }

    @Test fun calibratedPreviewMatchesNativeSites() {
        val source = open()
        check(source.supportsCanon30dProjection {} && !source.supportsCanon500dProjection {})
        check(source.identity.sha256 == "e55f458cf2dbb95e8237d4c8813e420bd39006f0e5104ebcdbf423b0866e19eb")
        val rows = source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
        check(!rows.hasAlpha)
        val native = RegularOptics(3504, 2336, false, lens, rows.read)
        val full = FloatArray(3504 * 3)
        val sparse = Canon500dSparseOptics.forCanon30d(1400, lens, source)
        val actual = FloatArray(1400 * 3)
        for (y in intArrayOf(0, 255, 256, 1168, 2335, 255)) {
            native.writeRow(y, full)
            sparse.writeRow(y, actual) {}
            for (x in 0 until 1400) for (c in 0..2) {
                val site = (2 * x + 1) * 3504 / 2800
                check(actual[3 * x + c].toRawBits() == full[3 * site + c].toRawBits()) {
                    "Native mismatch at x=$site y=$y channel=$c"
                }
            }
        }

        // One projected site takes at most four taps. A full warp alone visits
        // ceil(3504 / 32) checkpoints. No wall-clock or exact call count.
        val exposure = EditDocument(grade = Grade(exposure = .5f))
        check(profile.matchesSource(source.format, source.identity) && Canon500dSparseOptics.accepts30d(lens))
        val calibrated = exposure.copy(precisionLens = RegularLensEdits(calibrationProfile = profile))
        fun pixel(document: EditDocument, projected: Boolean): Int {
            var checks = 0
            val proxy = source.developedProxy(1, document, { checks++ })
            check(proxy.width == 1 && proxy.height == 1)
            check(checks > 0 && (checks < 110) == projected) { "Unexpected preview work: $checks checks" }
            return proxy.straightArgb.single()
        }
        val expected = RegularLinearRows(false) { y, rgb -> native.writeRow(y, rgb) }
            .toPrecisionSdrProxy(3504, 2336, 1, .5f, {}).straightArgb.single()
        check(pixel(calibrated, true) == expected)
        val other = profile.copy(radial2 = -.002)
        check(!Canon500dSparseOptics.accepts30d(other.calibration(3504, 2336)))
        pixel(exposure.copy(precisionLens = RegularLensEdits(calibrationProfile = other)), false)
        pixel(EditDocument(), false)
        pixel(exposure, false)
    }

    @Test fun seamUsesFixedLevelsAfterInterpolation() {
        val source = open()
        // Native (1713,255) starts at absolute RGGB site (1797,274).
        // These four neighborhoods cross the physical slice boundary in both CFA rows.
        val means = arrayOf(
            doubleArrayOf(1226.5, 1394.0, 2049.0, 1106.0, 1663.25, 2051.5),
            doubleArrayOf(1226.5, 1722.25, 2049.0, 1106.0, 2053.0, 2051.5)
        )
        val gains = doubleArrayOf(2009.0 / 1024, 1.0, 1783.0 / 1024)
        val transform = DngColorTransform.fromSingleCalibration(
            variant.xyzToCameraReference(), listOf(1024.0 / 2009, 1.0, 1024.0 / 1783),
            DngColorTransform.Space.LINEAR_SRGB
        )
        for ((i, sites) in means.withIndex()) {
            val balanced = FloatArray(6) { ((sites[it] - 127) / 3271 * gains[it % 3]).toFloat() }
            val expected = FloatArray(6)
            transform.writeLinearRgbRow(balanced, expected)
            val actual = FloatArray(6) { Float.NaN }
            source.canon30dLinearColumns(255 + i, intArrayOf(1713, 1714), actual) {}
            check(actual.contentEquals(expected)) { "Wrong slice or level at y=${255 + i}" }
        }
    }

    @Test fun cancelledAndRejectedBatchesDoNotPublish() {
        val source = open()
        val stop = CancellationException("stop")
        val scratch = FloatArray(65 * 3) { Float.NaN }
        val columns = IntArray(65) { 1682 + it }
        val duplicate = columns.copyOf().also { it[32] = it[31] }
        check(runCatching { source.canon30dLinearColumns(255, duplicate, scratch) {} }
            .exceptionOrNull() is IllegalArgumentException)
        val failed = runCatching {
            source.canon30dLinearColumns(255, columns, scratch) {
                if (scratch[0].isFinite() && scratch.last().isNaN()) throw stop
            }
        }.exceptionOrNull()
        check(failed === stop && scratch.all { it.toRawBits() == Float.NaN.toRawBits() })
        source.canon30dLinearColumns(255, columns, scratch) {}
        check(scratch.all { it.isFinite() })

        val optics = Canon500dSparseOptics.forCanon30d(257, lens, source)
        val good = FloatArray(257 * 3)
        var calls = 0
        optics.writeRow(255, good) { calls++ }
        val target = FloatArray(good.size) { -99f }
        for (cut in intArrayOf(1, calls / 2, calls)) {
            var seen = 0
            val error = runCatching { optics.writeRow(255, target) { if (++seen == cut) throw stop } }
            check(error.exceptionOrNull() === stop && target.all { it == -99f })
        }
        optics.writeRow(255, target) {}
        check(target.contentEquals(good) && good.any { it > 0f })
    }

    // Two 1798-column slices. Each JPEG line holds two sensor rows from one slice.
    // Predictor 1 restarts every line. All differences fit category 10, code 00.
    private fun generated(): ByteArray {
        val strip = 4096
        val bytes = ByteArray(strip + 60 + 2359 * 2 + 2360 * 1798 * 3)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun shorts(at: Int, vararg values: Int) {
            values.forEachIndexed { i, value -> b.putShort(at + i * 2, value.toShort()) }
        }
        fun field(at: Int, tag: Int, type: Int, count: Int, value: Int) {
            shorts(at, tag, type)
            b.putInt(at + 4, count).putInt(at + 8, value)
        }
        b.putInt(0, 0x002a4949).putInt(4, 16).putInt(8, 0x00025243).putInt(12, 2304)
        shorts(16, 3)
        field(18, 271, 2, 6, 80)
        field(30, 272, 2, 14, 96)
        field(42, 34665, 4, 1, 128)
        "Canon".encodeToByteArray().copyInto(bytes, 80)
        "Canon EOS 30D".encodeToByteArray().copyInto(bytes, 96)
        shorts(128, 1)
        field(130, 37500, 7, 1856, 256)
        shorts(256, 2)
        field(258, 224, 3, 17, 320)
        field(270, 0x4001, 3, 796, 512)
        shorts(320, 34, 3596, 2360, 1, 1, 84, 19, 3587, 2354)
        shorts(512, 1)
        shorts(638, 2009, 1024, 1024, 1783)
        shorts(2304, 4)
        field(2306, 259, 3, 1, 6)
        field(2318, 273, 4, 1, strip)
        field(2330, 279, 4, 1, bytes.size - strip)
        field(2342, 0xc640, 3, 3, 2400)
        shorts(2400, 1, 1798, 1798)

        b.position(strip)
        fun emit(vararg octets: Int) { for (octet in octets) b.put(octet.toByte()) }
        emit(255, 216, 255, 196, 0, 20, 0)
        for (length in 1..16) emit(if (length == 2) 1 else 0)
        emit(10, 255, 195, 0, 14, 12, 9, 56, 7, 6, 2, 1, 17, 0, 2, 17, 0)
        emit(255, 221, 0, 4, 7, 6, 255, 218, 0, 10, 2, 1, 0, 2, 0, 1, 0, 0)
        for (line in 0 until 2360) {
            if (line > 0) emit(255, 208 + (line - 1) % 8)
            val previous = intArrayOf(2048, 2048)
            val slice = line / 1180
            for (pair in 0 until 1798) {
                val row = pair / 899
                var packed = 0
                for (channel in 0..1) {
                    val value = if (pair % 2 == 0) 1347 + channel * 47 + row * 83 - slice * 241
                        else 2048 + channel + slice * 5
                    val d = value - previous[channel]
                    previous[channel] = value
                    check(kotlin.math.abs(d) in 512..1023)
                    packed = (packed shl 12) or (if (d < 0) d + 1023 else d)
                }
                // Both upper octets contain a zero code bit. No byte stuffing is needed.
                check((packed and 255) != 255)
                b.put((packed ushr 16).toByte()).put((packed ushr 8).toByte()).put(packed.toByte())
            }
        }
        emit(255, 217)
        check(!b.hasRemaining())
        return bytes
    }
}
