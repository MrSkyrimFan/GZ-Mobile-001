package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Preview/export tests with real opaque continuous tones and moving transparency,
 * not only a small three-color GIF asset. No network and no bundled media codecs.
 */
@RunWith(AndroidJUnit4::class)
class AndroidGifColorQualityTest {
    private fun document(transparent: Boolean): GifDocument = GifDocument(
        video = GifVideoClip(
            uri = "content://qa/synthetic-gif-source",
            durationMs = 400L, width = 64, height = 32,
            isGif = transparent
        ),
        size = GifSize.SOURCE,
        aspect = GifAspect.SOURCE,
        forever = false
    )

    @Test fun opaqueMultiColorGradientStaysWithinPaletteErrorBudget() {
        fun source(): Bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 32) for (x in 0 until 64) {
                setPixel(x, y, Color.rgb(
                    x * 255 / 63, y * 255 / 31,
                    (x + y) * 255 / 94
                ))
            }
        }
        val out = ByteArrayOutputStream()
        GifEncoder.writeFrames(out, document(false), 2, 200, loader = { source() })
        val raw = out.toByteArray()
        val movie = requireNotNull(Movie.decodeByteArray(raw, 0, raw.size))
        assertEquals(64, movie.width())
        assertEquals(32, movie.height())
        assertEquals(400, movie.duration())
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            movie.setTime(50)
            movie.draw(canvas, 0f, 0f)
            var totalError = 0
            var samples = 0
            for (y in 2 until 32 step 5) for (x in 2 until 64 step 7) {
                val actual = bitmap.getPixel(x, y)
                totalError += abs(Color.red(actual) - x * 255 / 63)
                totalError += abs(Color.green(actual) - y * 255 / 31)
                totalError += abs(Color.blue(actual) - (x + y) * 255 / 94)
                samples += 3
            }
            assertTrue("GIF RGB error ${totalError.toDouble() / samples} too large",
                totalError.toDouble() / samples < 25.0)

            // A held video frame must not flicker simply because it repeats in the timeline.
            val firstPixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(firstPixels, 0, 64, 0, 0, 64, 32)
            movie.setTime(250)
            movie.draw(canvas, 0f, 0f)
            val secondPixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(secondPixels, 0, 64, 0, 0, 64, 32)
            assertArrayEquals("Repeated source frames must remain visually identical",
                firstPixels, secondPixels)
        } finally { bitmap.recycle() }
    }

    @Test fun sharedAutomaticDiffusionReopensAndKeepsIndependentFrameErrors() {
        val frameCount = 64
        val firstMiddleVisit = 61
        val secondMiddleVisit = 62
        val delay = 100
        val base = document(true)
        val clip = requireNotNull(base.video).copy(durationMs = frameCount * delay.toLong(),
            endMs = frameCount * delay.toLong(), sourceTimesMs = List(frameCount) { it * delay.toLong() })
        val automatic = GifEncodingPalette(GifPaletteStyle.ADAPTIVE, sharedTable = true)
        val original = base.copy(video = clip, encodingPalette = automatic)
        val diffused = original.copy(encodingPalette = automatic.copy(diffusionDither = true))
        val encoded = GifStore.encode(diffused)
        assertEquals(28, JSONObject(encoded).getInt("version"))
        assertEquals(diffused, GifStore.decode(encoded))
        assertNull(GifStore.decode(JSONObject(encoded).put("version", 27).toString()))
        assertEquals(27, JSONObject(GifStore.encode(original)).getInt("version"))

        fun write(value: GifDocument): ByteArray = ByteArrayOutputStream().also { output ->
            GifEncoder.writeFrames(output, value, frameCount, delay) { index ->
                // The uniform 32-visit sample omits consecutive visits 61 and 62.
                // Only the two exact colors contribute to the learned table.
                val middle = index == firstMiddleVisit || index == secondMiddleVisit
                val red = if (middle) 46 else if (index % 2 == 0) 16 else 80
                Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.rgb(red, 0, 0))
                    if (middle) setPixel(2, 0, Color.TRANSPARENT)
                }
            }
        }.toByteArray()

        val plainBytes = write(original)
        val ditheredBytes = write(diffused)
        assertArrayEquals(plainBytes.copyOfRange(13, 13 + 768), ditheredBytes.copyOfRange(13, 13 + 768))
        assertFalse(plainBytes.contentEquals(ditheredBytes))
        val plain = requireNotNull(Movie.decodeByteArray(plainBytes, 0, plainBytes.size))
        val dithered = requireNotNull(Movie.decodeByteArray(ditheredBytes, 0, ditheredBytes.size))
        val duration = frameCount * delay
        assertEquals(duration, plain.duration())
        assertEquals(duration, dithered.duration())
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            fun draw(movie: Movie, index: Int) {
                bitmap.eraseColor(Color.TRANSPARENT)
                movie.setTime(index * delay + delay / 2)
                movie.draw(Canvas(bitmap), 0f, 0f)
            }
            fun samples(movie: Movie, index: Int, y: Int): IntArray {
                draw(movie, index)
                return IntArray(8) { x ->
                    val pixel = bitmap.getPixel(x, y)
                    if (Color.alpha(pixel) == 0) -1 else Color.red(pixel)
                }
            }
            // Calculated from the two learned levels, the 8-code bin centers,
            // and the standard 7/16, 3/16, 5/16, 1/16 error weights.
            val first = intArrayOf(16, 80, -1, 16, 80, 16, 80, 16)
            val second = intArrayOf(80, 16, 80, 16, 80, 16, 80, 16)
            for (visit in listOf(firstMiddleVisit, secondMiddleVisit)) {
                assertArrayEquals(intArrayOf(16, 16, -1, 16, 16, 16, 16, 16), samples(plain, visit, 0))
                assertArrayEquals(first, samples(dithered, visit, 0))
                assertArrayEquals(second, samples(dithered, visit, 1))
            }
            draw(plain, secondMiddleVisit)
            assertEquals(Color.rgb(16, 0, 0), bitmap.getPixel(40, 0))
            draw(dithered, secondMiddleVisit)
            // Carrying errors from the preceding frame would select red 16 here.
            assertEquals(Color.rgb(80, 0, 0), bitmap.getPixel(40, 0))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun changingColorCountsAndLateTransparencyKeepThePaletteValid() {
        val palette = GifPalette(257, null, reserveTransparency = false)
        val indices = ByteArray(257)
        // Alternate sparse and quantized frames on the same encoder instance.
        for (distinct in listOf(256, 257, 255, 256, 1)) {
            for (lateAlpha in listOf(false, true)) {
                val colors = IntArray(257) { index ->
                    val value = index % distinct
                    Color.rgb(value and 255, (value * 17) and 255, value ushr 8)
                }
                if (lateAlpha) colors[256] = Color.TRANSPARENT
                val bitmap = Bitmap.createBitmap(colors, 257, 1, Bitmap.Config.ARGB_8888)
                try {
                    palette.index(bitmap, indices)
                    assertEquals(lateAlpha, palette.transparent)
                    for (i in colors.indices) {
                        val index = indices[i].toInt() and 255
                        if (colors[i] == Color.TRANSPARENT) assertEquals(0, index)
                        else {
                            if (lateAlpha) assertTrue(index != 0)
                            val rgb = colors[i] and 0xffffff
                            val actual = palette.colors[index]
                            if (distinct <= (if (lateAlpha) 255 else 256)) assertEquals(rgb, actual)
                            else {
                                assertTrue(abs(Color.red(rgb) - Color.red(actual)) <= 8)
                                assertTrue(abs(Color.green(rgb) - Color.green(actual)) <= 8)
                                assertTrue(abs(Color.blue(rgb) - Color.blue(actual)) <= 8)
                            }
                        }
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    @Test fun sameSizeTransparentPhotoExportsWithItsPreviewBackground() {
        val doc = GifDocument(frames = listOf("content://qa/first", "content://qa/second"),
            size = GifSize.SMALL)
        val (w, h) = GifMath.dimensions(doc)
        fun photo() = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixel(w / 2, h / 2, Color.RED)
        }
        val out = ByteArrayOutputStream()
        GifEncoder.write(out, doc) { photo() }
        val raw = out.toByteArray()
        val movie = requireNotNull(Movie.decodeByteArray(raw, 0, raw.size))
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            movie.setTime(50)
            movie.draw(Canvas(bitmap), 0f, 0f)
            assertEquals(Color.BLACK, bitmap.getPixel(0, 0))
            assertEquals(Color.RED, bitmap.getPixel(w / 2, h / 2))
        } finally { bitmap.recycle() }
    }

    @Test fun movingObjectOverTransparentBackgroundLeavesNoGhostedPreviousFrame() {
        val out = ByteArrayOutputStream()
        GifEncoder.writeFrames(out, document(true), 2, 200, loader = { position ->
            Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.TRANSPARENT)
                val left = if (position == 0) 6 else 38
                for (y in 8 until 24) for (x in left until left + 16) {
                    setPixel(x, y, Color.RED)
                }
            }
        })
        val bytes = out.toByteArray()
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(400, movie.duration())
        val result = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            movie.setTime(50)
            movie.draw(canvas, 0f, 0f)
            assertEquals(Color.RED, result.getPixel(14, 16))
            assertEquals(0, Color.alpha(result.getPixel(46, 16)))
            // Movie.draw() blends the decoded frame over its caller-owned canvas.
            // Clear that *external* canvas first; otherwise our previous painted
            // output remains even if GIF disposal correctly cleared decoder pixels.
            result.eraseColor(Color.TRANSPARENT)
            movie.setTime(250)
            movie.draw(canvas, 0f, 0f)
            assertEquals(Color.RED, result.getPixel(46, 16))
            assertEquals("Old position must return to transparency, not black or red",
                0, Color.alpha(result.getPixel(14, 16)))
        } finally { result.recycle() }
    }
}
