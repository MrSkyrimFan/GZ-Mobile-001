package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.editor.RegularStickerUsage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCustomStickerStoreTest {
    @Test fun staticWebpRetainedBeforeAdoptionIsHiddenAndRetirementPreservesExactBytesAndAlpha() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "custom-webp-").toFile()
        val storeContext = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        val store = RegularCustomStickerStore(storeContext)
        val webp = acquireFixture(context, "image/webp")
        val opaque = acquireFixture(context, "image/png")
        try {
            val rgba = encode(transparent = true, webp = true)
            write(context, webp, rgba)
            write(context, opaque, encode(transparent = false, webp = false))
            assertThrows(IOException::class.java) { store.prepare(opaque) {} }

            val sha = MessageDigest.getInstance("SHA-256").digest(rgba)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val ref = RegularStickerRef("custom-rgba-v1", sha)
            store.prepare(webp) {}.use { staged ->
                assertEquals(ref, staged.choice.ref)
                assertEquals(96, staged.choice.width)
                assertEquals(48, staged.choice.height)
                store.retain(staged) {}
                assertTrue(store.list().isEmpty())
                assertEquals(ref, store.show(staged).ref)
                assertEquals(listOf(ref), store.list().map { it.ref })
            }
            store.prepare(webp) {}.use { repeated ->
                store.retain(repeated) {}
                assertEquals(ref, store.show(repeated).ref)
            }
            val copied = requireNotNull(root.resolve("regular-custom-stickers-v1").listFiles())
                .filter { it.name.endsWith(".art") }
            assertEquals(1, copied.size)
            assertArrayEquals(rgba, copied.single().readBytes())
            assertArrayEquals(rgba, requireNotNull(context.contentResolver.openInputStream(webp)).use { it.readBytes() })

            assertTrue(store.retire(ref))
            val relaunched = RegularCustomStickerStore(storeContext)
            assertTrue(relaunched.list().isEmpty())
            write(context, webp, byteArrayOf(39, 2, 14))
            val kept = relaunched.bitmap(ref, sha, thumbnail = false) {}
            assertEquals(96, kept.width)
            assertEquals(48, kept.height)
            assertEquals(0, Color.alpha(kept.getPixel(0, 0)))
            assertTrue(Color.green(kept.getPixel(45, 25)) > 150)
            assertArrayEquals(rgba, copied.single().readBytes())
            assertThrows(IllegalArgumentException::class.java) {
                relaunched.bitmap(ref, "0".repeat(64), thumbnail = false) {}
            }
        } finally {
            listOf(webp, opaque).forEach { context.contentResolver.delete(it, null, null) }
            root.deleteRecursively()
        }
    }

    @Test fun favoritesAndRecentRestoreByStableReferenceWithoutRepublishingArtwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "sticker-usage-test-" + UUID.randomUUID()
        val scoped = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                super.getSharedPreferences(key, mode)
        }
        try {
            val left = RegularStickerRef("fluent-3d-v1", "1f951")
            val right = RegularStickerRef("custom-rgba-v1", "a".repeat(64))
            val state = RegularStickerUsage(scoped)
            state.toggleFavorite(left)
            state.toggleFavorite(right)
            state.notePlacement(left)
            state.notePlacement(right)
            state.notePlacement(left)
            val recreated = RegularStickerUsage(scoped)
            assertEquals(setOf(left, right), recreated.load().favorites)
            assertEquals(listOf(left, right), recreated.load().recent)
            recreated.toggleFavorite(left)
            assertEquals(setOf(right), state.load().favorites)
            assertEquals(listOf(left, right), state.load().recent)
        } finally { context.deleteSharedPreferences(key) }
    }

    private fun encode(transparent: Boolean, webp: Boolean): ByteArray {
        val image = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(96 * 48) { i ->
                if (!transparent || i % 96 in 12..82 && i / 96 in 8..40) Color.rgb(22, 205, 90) else Color.TRANSPARENT
            }
            image.setPixels(pixels, 0, 96, 0, 0, 96, 48)
            val format = if (!webp) Bitmap.CompressFormat.PNG else if (Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            return ByteArrayOutputStream().also { assertTrue(image.compress(format, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun acquireFixture(context: Context, mime: String): Uri = requireNotNull(context.contentResolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-custom-" + UUID.randomUUID() + "." + mime.substringAfter('/'))
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    ))

    private fun write(context: Context, uri: Uri, bytes: ByteArray) {
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }
}
