package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProMaskSourceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver

    @Test fun changedProviderBytesWithSameUriAndSizeCannotSupplyOldMask() {
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "mask-source-" + UUID.randomUUID() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            }
        ))
        try {
            val red = png(Color.RED)
            val blue = png(Color.BLUE)
            val length = maxOf(red.size, blue.size)
            val first = padPng(red, length - red.size)
            val second = padPng(blue, length - blue.size)
            assertEquals(first.size, second.size)
            write(uri, first)
            val original = ProMaskSource.open(context, uri, 80, 3_200)
            try {
                assertEquals(ProPixelSize(80, 40), original.source.size)
                assertEquals(first.size.toLong(), original.source.bytes)
                assertEquals(sha(first), original.source.sha256)
                assertEquals(Color.RED, original.bitmap.getPixel(14, 11))
                val verified = ProMaskSource.open(context, uri, 40, 800, original.source)
                try {
                    assertEquals(original.source, verified.source)
                    assertEquals(40, verified.bitmap.width)
                } finally { verified.bitmap.recycle() }
                write(uri, second)
                assertThrows(ProMaskSource.Changed::class.java) {
                    ProMaskSource.open(context, uri, 80, 3_200, original.source)
                }
                assertArrayEquals(second, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            } finally { original.bitmap.recycle() }
            val replacement = ProMaskSource.open(context, uri, 80, 3_200)
            try {
                assertEquals(ProPixelSize(80, 40), replacement.source.size)
                assertNotEquals(sha(first), replacement.source.sha256)
                assertEquals(sha(second), replacement.source.sha256)
                assertEquals(Color.BLUE, replacement.bitmap.getPixel(14, 11))
            } finally { replacement.bitmap.recycle() }
        } finally { resolver.delete(uri, null, null) }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            bitmap.setPixel(27, 21, Color.WHITE)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private fun padPng(source: ByteArray, extra: Int): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                val tag = "tEXt".toByteArray(Charsets.US_ASCII)
                val value = "Note\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(16 + extra) { 'x'.code.toByte() }
                val check = CRC32().apply { update(tag); update(value) }
                val end = source.size - 12
                out.write(source, 0, end)
                out.writeInt(value.size)
                out.write(tag)
                out.write(value)
                out.writeInt(check.value.toInt())
                out.write(source, end, 12)
                out.flush()
                bytes.toByteArray()
            }
        }

    private fun write(uri: Uri, value: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(value) }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
