package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.media.MediaCodecList
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifCodecRouteDiagnosticTest {
    @Test fun designatedSoftwareDecoderSuppliesTheSameExactYuvArgbFrames() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val alternate = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.single {
            !it.isEncoder && !it.isAlias && it.isSoftwareOnly && it.canonicalName == "c2.android.avc.decoder"
        }.canonicalName
        val resolver = context.contentResolver
        val cohorts = listOf(
            Triple("gif_portrait_motion_fixture.mp4", 1920, false),
            Triple("gif_phone_60fps_bframes.mp4", 1280, false),
            Triple("gif_phone_60fps_bframes.mp4", 1280, true),
            Triple("gif_aspect_anamorphic.mp4", 1920, false)
        )
        for ((asset, edge, reverse) in cohorts) {
            val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-exact-codec-" + asset)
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
                val natural = listOf(clip.sourceTimesMs.first(), clip.sourceTimesMs[clip.sourceTimesMs.size / 2],
                    clip.sourceTimesMs.last()).distinct()
                assertEquals(3, natural.size)
                val times = if (reverse) natural.asReversed() else natural
                fun collect(codec: String?): Map<Long, String> {
                    val completed = linkedMapOf<Long, String>()
                    var name = codec ?: "preferred"
                    val start = SystemClock.elapsedRealtime()
                    try {
                        EditedVideoPreviewReader.open(context, clip, prefetchReverseFrames = reverse,
                            filterDownscaling = true, diagnosticCodec = codec) {}.use { reader ->
                            name = reader.diagnosticCodecName
                            if (codec != null) assertEquals(codec, name)
                            for (time in times) {
                                val image = reader.frame(time, edge)
                                try {
                                    assertEquals(clip.frameSize(edge), image.width to image.height)
                                    completed[time] = pixels(image)
                                } finally { image.recycle() }
                            }
                        }
                    } catch (failure: IOException) {
                        Log.w("GzGifCodecDiag", "route failure asset=" + asset + " reverse=" + reverse +
                            " codec=" + name + " decoded=" + completed.keys + " message=" + failure.message)
                    }
                    Log.i("GzGifCodecDiag", "route asset=" + asset + " reverse=" + reverse +
                        " codec=" + name + " elapsedMs=" + (SystemClock.elapsedRealtime() - start) +
                        " hashes=" + completed)
                    return completed
                }
                val preferred = collect(null)
                val tested = collect(alternate)
                assertEquals("Android 15 software route must supply every requested picture", times, tested.keys.toList())
                for ((time, checksum) in preferred) {
                    assertEquals("Exact same ARGB at " + asset + ":" + time + ", reverse=" + reverse,
                        checksum, tested[time])
                }
            } finally { resolver.delete(uri, null, null) }
        }
    }

    private fun pixels(bitmap: Bitmap): String {
        val result = MessageDigest.getInstance("SHA-256")
        val row = IntArray(bitmap.width)
        val bytes = ByteBuffer.allocate(bitmap.width * Int.SIZE_BYTES)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            bytes.clear()
            for (pixel in row) bytes.putInt(pixel)
            result.update(bytes.array())
        }
        return result.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
