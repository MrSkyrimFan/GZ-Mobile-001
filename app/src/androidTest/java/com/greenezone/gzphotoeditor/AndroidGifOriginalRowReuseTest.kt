package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import java.util.UUID
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifOriginalRowReuseTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun originalReusePreservesEveryPixelAcrossLumaAndChromaChanges() {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "gz-original-rows-${UUID.randomUUID()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            writeVideo(uri)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null))

            val clip = VideoGifSource.inspect(context, uri)
            assertEquals(WIDTH to HEIGHT, clip.width to clip.height)
            assertEquals(listOf(0L, 100L, 200L), clip.sourceTimesMs)
            compare(clip, HEIGHT, expectReuse = true)
            compare(clip, HEIGHT / 2, expectReuse = false)
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    private fun compare(clip: GifVideoClip, edge: Int, expectReuse: Boolean) {
        EditedVideoPreviewReader.open(context, clip, filterDownscaling = true, bulkSampleRows = false) {}.use { scalar ->
            EditedVideoPreviewReader.open(context, clip, filterDownscaling = true) {}.use { optimized ->
                var priorReuse = 0
                for (time in clip.sourceTimesMs) {
                    val expected = scalar.frame(time, edge)
                    try {
                        val actual = optimized.frame(time, edge)
                        try {
                            val size = if (expectReuse) WIDTH to HEIGHT else WIDTH / 2 to HEIGHT / 2
                            assertEquals(size, expected.width to expected.height)
                            assertEquals(size, actual.width to actual.height)
                            val oracle = pixels(expected)
                            assertArrayEquals("Every decoded ARGB pixel at time=$time edge=$edge", oracle, pixels(actual))
                            if (expectReuse) {
                                assertFixtureTransitions(oracle)
                                assertTrue("Exact original row count must grow at time=$time",
                                    optimized.identicalRowsReused > priorReuse)
                            } else {
                                assertEquals("Filtered reduction must not reuse original rows", 0,
                                    optimized.identicalRowsReused)
                            }
                            assertEquals("Scalar oracle must never reuse a rendered row", 0, scalar.identicalRowsReused)
                            Log.i("GzGifOriginalRows", "edge=$edge timeMs=$time exactArgbPixels=${oracle.size}" +
                                " reusedRows=${optimized.identicalRowsReused - priorReuse} total=${optimized.identicalRowsReused}")
                            priorReuse = optimized.identicalRowsReused
                        } finally {
                            actual.recycle()
                        }
                    } finally {
                        expected.recycle()
                    }
                }
            }
        }
    }

    private fun assertFixtureTransitions(pixels: IntArray) {
        // Interior samples avoid edge ringing. Input bands separately vary U, V, then Y.
        val gray = pixels[8 * WIDTH + WIDTH / 2]
        val u = pixels[24 * WIDTH + WIDTH / 2]
        val uv = pixels[40 * WIDTH + WIDTH / 2]
        val yuv = pixels[56 * WIDTH + WIDTH / 2]
        assertTrue("U transition must move blue with stable red",
            Color.blue(u) - Color.blue(gray) > 20 && abs(Color.red(u) - Color.red(gray)) < 12)
        assertTrue("V transition must move red with stable blue",
            Color.red(uv) - Color.red(u) > 20 && abs(Color.blue(uv) - Color.blue(u)) < 12)
        assertTrue("Y transition must move all three channels",
            Color.red(yuv) - Color.red(uv) > 25 && Color.green(yuv) - Color.green(uv) > 25 &&
                Color.blue(yuv) - Color.blue(uv) > 25)
    }

    private fun writeVideo(uri: Uri) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val codecName = requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)) {
            "The test device needs a flexible YUV AVC encoder."
        }
        val codec = MediaCodec.createByCodecName(codecName)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            requireNotNull(context.contentResolver.openFileDescriptor(uri, "rwt")).use { file ->
                val muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    encodeFrames(codec, muxer)
                } finally {
                    muxer.release()
                }
            }
        } finally {
            codec.release()
        }
    }

    private fun encodeFrames(codec: MediaCodec, muxer: MediaMuxer) {
        val outputInfo = MediaCodec.BufferInfo()
        var submitted = 0
        var track = -1
        var encoded = 0
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (submitted <= FRAMES) {
                val input = codec.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    val timeUs = submitted * 100_000L
                    if (submitted == FRAMES) {
                        codec.queueInputBuffer(input, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        fillFrame(requireNotNull(codec.getInputImage(input)), submitted)
                        codec.queueInputBuffer(input, 0, WIDTH * HEIGHT * 3 / 2, timeUs, 0)
                    }
                    submitted++
                }
            }
            when (val output = codec.dequeueOutputBuffer(outputInfo, 10_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(track < 0)
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                MediaCodec.INFO_TRY_AGAIN_LATER, MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> {
                    check(output >= 0)
                    val endOfStream = outputInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (outputInfo.size > 0 && outputInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val data = requireNotNull(codec.getOutputBuffer(output))
                            data.position(outputInfo.offset)
                            data.limit(outputInfo.offset + outputInfo.size)
                            muxer.writeSampleData(track, data, outputInfo)
                            encoded++
                        }
                    } finally {
                        codec.releaseOutputBuffer(output, false)
                    }
                    if (endOfStream) {
                        assertEquals(FRAMES, encoded)
                        muxer.stop()
                        return
                    }
                }
            }
        }
        error("Timed out encoding the three-frame row fixture.")
    }

    private fun fillFrame(image: Image, frame: Int) {
        assertEquals(3, image.planes.size)
        fillPlane(image.planes[0], WIDTH, HEIGHT) { x, y -> 84 + yBands[y / 16] + x / 32 * 8 + frame * 4 }
        fillPlane(image.planes[1], WIDTH / 2, HEIGHT / 2) { _, y -> 128 + uBands[y / 8] }
        fillPlane(image.planes[2], WIDTH / 2, HEIGHT / 2) { _, y -> 128 + vBands[y / 8] }
    }

    private fun fillPlane(plane: Image.Plane, width: Int, height: Int, sample: (Int, Int) -> Int) {
        val bytes = plane.buffer
        val origin = bytes.position()
        for (row in 0 until height) {
            val start = origin + row * plane.rowStride
            for (column in 0 until width) {
                bytes.put(start + column * plane.pixelStride, sample(column, row).toByte())
            }
        }
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private companion object {
        const val WIDTH = 96
        const val HEIGHT = 128
        const val FRAMES = 3
        val yBands = intArrayOf(0, 0, 0, 55, 55, 55, 26, 26)
        val uBands = intArrayOf(0, 24, 24, 24, -20, -20, -20, 18)
        val vBands = intArrayOf(0, 0, 24, 24, 24, -21, -21, -21)
    }
}
