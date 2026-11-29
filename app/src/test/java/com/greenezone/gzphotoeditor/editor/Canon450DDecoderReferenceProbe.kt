package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Canon450DDecoderReferenceProbe {
    @Test fun strictNewCameraProbeMatchesEveryIndependentFourteenBitSample() {
        val original = File(requireNotNull(System.getenv("GZ_CANON_REFERENCE"))).readBytes()
        val receipt = File(requireNotNull(System.getenv("GZ_CANON_RECEIPT")))
        assertEquals(17582091, original.size)
        assertEquals("e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a", MessageDigest.getInstance("SHA-256").digest(original).toHexString())
        val model = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val words = (715..720).map { model.getShort(6646 + it * 2).toInt() and 0xffff }
        File(receipt, "color-data-v5.txt").writeText(words.joinToString(",") + "\n")
        assertThrows(DngSensor.Unsupported::class.java) {
            DngLosslessJpeg.decodeStrip(original, 2155028, 15427063, 4312, 2876, 14)
        }
        val before = System.nanoTime()
        val flat = DngLosslessJpeg.decodeStrip(
            original, 2155028, 15427063, 4312, 2876, 14,
            DngLosslessJpeg.ScanLayout(2156, 2876, 2, 14, 1, 0)
        )
        val millis = (System.nanoTime() - before) / 1_000_000.0
        assertEquals(4312 * 2876, flat.size)
        fun sample(x: Int, y: Int): Int {
            val slice = x / 1440
            val width = if (slice < 2) 1440 else 1432
            return flat[slice * 1440 * 2876 + y * width + x % 1440].toInt() and 0xffff
        }
        val witnesses = arrayOf(intArrayOf(0, 0, 4223), intArrayOf(32, 23, 1753), intArrayOf(33, 23, 1571), intArrayOf(32, 24, 1353), intArrayOf(1000, 500, 1551), intArrayOf(1439, 1, 1034), intArrayOf(1440, 1, 1044), intArrayOf(1439, 1000, 2334), intArrayOf(1440, 1000, 1723), intArrayOf(4303, 2870, 1895), intArrayOf(4311, 2875, 13041))
        for ((x, y, value) in witnesses) assertEquals("Bayer sample ($x, $y)", value, sample(x, y))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteArray(4312 * 2)
        for (y in 0 until 2876) {
            for (x in 0 until 4312) {
                val value = sample(x, y)
                row[x * 2] = (value ushr 8).toByte()
                row[x * 2 + 1] = value.toByte()
            }
            digest.update(row)
        }
        val sha = digest.digest().toHexString()
        File(receipt, "app-decoded-bayer.txt").writeText(sha + "\n")
        File(receipt, "jvm-sensor-decode-ms.txt").writeText(millis.toString() + "\n")
        assertEquals("9c4b8c80682d7f9d87888cb5c8c4a9bb96135e61cfd79f33e2404a3bbae0c32a", sha)
    }
}
