package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

class GifLzwWriterTest {
    @Test
    fun keepsLegacySubBlockBytesAcrossCollisionsWidthGrowthAndDictionaryClears() {
        var state = 0x13579bdf
        val dense = ByteArray(24_000) {
            state = state xor (state shl 13)
            state = state xor (state ushr 17)
            state = state xor (state shl 5)
            (state ushr 11).toByte()
        }
        val sparse = byteArrayOf(0, -1, 0, -1, -128, 0, -128, -1, 1, -1, 0, 0, -1, 0, 1)
        val output = ByteArrayOutputStream()
        val writer = GifEncoder.LzwWriter(output, null)
        writer.write(dense)
        writer.write(sparse)

        // The legacy two-array writer emitted 9–12-bit codes, six dictionary-full clears,
        // and 9,504 collision probes. An independent encoder and decoder checked this digest.
        val bytes = output.toByteArray()
        assertEquals(32_904, bytes.size)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("5b23ba2b6f7c00542ebf210bcbdbe2d66c58441ccdd7a3dd2b5a1929cdceb0d6", sha256)
    }
}
