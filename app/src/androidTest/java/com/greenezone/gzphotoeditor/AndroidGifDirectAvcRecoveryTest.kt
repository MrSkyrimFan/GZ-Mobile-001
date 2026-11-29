package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.media.MediaCodecList
import android.media.MediaFormat
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifFramePixels
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifDirectAvcRecoveryTest {
    @Test fun compatibleSoftwareRestartReseeksAndRetainsExactPixelsAndBorrowedFrames() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val software = "c2.android.avc.decoder"
        val hasPlatformDecoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any {
            !it.isAlias && !it.isEncoder && it.isSoftwareOnly && it.canonicalName == software &&
                it.supportedTypes.any { type -> type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }
        val resolver = context.contentResolver
        for ((asset, reverse) in listOf("gif_portrait_motion_fixture.mp4" to false,
                "gif_phone_60fps_bframes.mp4" to true)) {
            val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-gif-avc-recovery-" + asset)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            try {
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    instrument.context.assets.open(asset).use { it.copyTo(output) }
                }
                assertEquals(1, resolver.update(uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
                val clip = requireNotNull(VideoGifSource.document(context, uri).video).copy(reverse = reverse)
                val edge = if (reverse) 1280 else 1920
                val source = clip.sourceTimesMs
                val selected = listOf(source.first(), source[source.size / 2], source.last())
                val times = if (reverse) selected.asReversed() else selected
                val expected = EditedVideoPreviewReader.open(context, clip, prefetchReverseFrames = reverse,
                    filterDownscaling = true) {}.use { reader ->
                    times.map { time -> reader.frame(time, edge).let { image ->
                        try { bitmapHash(image) } finally { image.recycle() }
                    } }
                }

                val cache = EditedVideoPreviewReader.ReversePreviewWindow()
                EditedVideoPreviewReader.open(context, clip, prefetchReverseFrames = reverse,
                    reversePreviewWindow = cache, filterDownscaling = true) {}.use { reader ->
                    val warm = reader.frame(times.first(), edge)
                    try { assertEquals(expected.first(), bitmapHash(warm)) } finally { warm.recycle() }
                    if (reverse) assertTrue(cache.contains(source.indexOf(times.first())))
                    val initial = reader.decoderName
                    val changed = reader.trySoftwareAvc()
                    if (android.os.Build.VERSION.SDK_INT == 35 && hasPlatformDecoder && initial != software)
                        assertTrue("Compatible software restart must be available for " + asset, changed)
                    if (changed) {
                        assertEquals(software, reader.decoderName)
                        if (reverse) assertFalse(cache.contains(source.indexOf(times.first())))
                    }
                    assertFalse("The same reader must attempt the alternative at most once", reader.trySoftwareAvc())
                    for ((index, time) in times.withIndex()) {
                        val direct = reader.frameForExport(time, edge)
                        try {
                            val digest = when (direct) {
                                is GifFramePixels.BorrowedArgb -> argbHash(direct.width, direct.height) { y, row ->
                                    direct.pixels.copyInto(row, 0, y * direct.width, (y + 1) * direct.width)
                                }
                                is GifFramePixels.OwnedBitmap -> bitmapHash(direct.bitmap)
                            }
                            if (!reverse) assertTrue(direct is GifFramePixels.BorrowedArgb)
                            assertEquals("Exact pixels after reseek at " + time, expected[index], digest)
                        } finally { direct.release() }
                    }
                    Log.i("GzGifAvcRecovery", "asset=" + asset + " reverse=" + reverse +
                        " initial=" + initial + " final=" + reader.decoderName + " changed=" + changed + " exact=3")
                }
            } finally { resolver.delete(uri, null, null) }
        }
    }

    private fun bitmapHash(image: Bitmap) = argbHash(image.width, image.height) { y, row ->
        image.getPixels(row, 0, row.size, 0, y, row.size, 1)
    }

    private fun argbHash(width: Int, height: Int, pixels: (Int, IntArray) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val row = IntArray(width)
        val bytes = ByteBuffer.allocate(width * Int.SIZE_BYTES)
        for (y in 0 until height) {
            pixels(y, row)
            bytes.clear()
            for (pixel in row) bytes.putInt(pixel)
            digest.update(bytes.array())
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
