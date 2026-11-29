package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifSourceMetadata
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class AndroidGifFidelityTest {
    @Test fun existingGifPassesThroughExactlyAndReverseMovesItsColorsAndFrameHolds() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val resolver = context.contentResolver
        val bytes = instrument.context.assets.open("gif_source_timing.gif").use { it.readBytes() }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz_animated_source_test.gif")
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val original = VideoGifSource.document(context, uri)
            val clip = requireNotNull(original.video)
            assertEquals(18 to 12, GifMath.dimensions(original))
            assertEquals(listOf(70, 130, 310), GifVideoMath.frameDelaysMs(clip))
            assertEquals(2, original.loopCount)
            val copy = ByteArrayOutputStream()
            VideoGifSource.write(context, original, copy)
            assertArrayEquals("Untouched GIF must be byte-identical", bytes, copy.toByteArray())

            val reverse = original.copy(video = clip.copy(reverse = true))
            val rendered = ByteArrayOutputStream()
            VideoGifSource.write(context, reverse, rendered)
            val result = rendered.toByteArray()
            val movie = requireNotNull(Movie.decodeByteArray(result, 0, result.size))
            assertEquals(510, movie.duration())
            val canvas = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
            try {
                fun verify(time: Int, x: Int, color: Int) {
                    movie.setTime(time)
                    movie.draw(Canvas(canvas), 0f, 0f)
                    assertEquals("Color at playback time ${time}ms", color, canvas.getPixel(x, 5))
                }
                verify(35, 12, Color.rgb(29, 163, 137))
                verify(280, 12, Color.rgb(29, 163, 137))
                verify(360, 7, Color.rgb(181, 91, 39))
                verify(475, 2, Color.rgb(71, 103, 141))
            } finally { canvas.recycle() }
            val rotated = reverse.copy(edits = EditDocument(quarterTurns = 1))
            assertEquals(rotated, GifStore.decode(GifStore.encode(rotated)))
            assertEquals(12 to 18, GifMath.dimensions(rotated))
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun partialTransparentFramesRestoreBackgroundAndPreviousBeforeReverseExport() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val resolver = context.contentResolver
        val data = disposalCorpus()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-disposal-" + java.util.UUID.randomUUID() + ".gif")
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        fun pixels(bitmap: Bitmap) = IntArray(12).also { bitmap.getPixels(it, 0, 4, 0, 0, 4, 3) }
        fun frame(vararg changes: Pair<Int, Int>): IntArray = IntArray(12).also { raster ->
            for ((position, color) in changes) raster[position] = color
        }
        val displayed = listOf(
            frame(4 to Color.RED),
            frame(4 to Color.RED, 6 to Color.GREEN),
            frame(4 to Color.RED, 1 to Color.BLUE),
            frame(4 to Color.RED, 11 to Color.GREEN)
        )
        try {
            resolver.openOutputStream(uri, "wt")!!.use { it.write(data) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val native = VideoGifSource.document(context, uri)
            val clip = requireNotNull(native.video)
            assertEquals(4 to 3, GifMath.dimensions(native))
            assertEquals(listOf(60, 80, 100, 120), GifVideoMath.frameDelaysMs(clip))
            assertEquals(2, native.loopCount)
            VideoGifSource.open(context, clip).use { photos ->
                clip.sourceTimesMs.forEachIndexed { index, time ->
                    val bitmap = photos.frame(time, 4)
                    try {
                        assertArrayEquals("Source disposal frame #$index", displayed[index], pixels(bitmap))
                    } finally { bitmap.recycle() }
                }
            }
            val untouched = ByteArrayOutputStream().also { VideoGifSource.write(context, native, it) }.toByteArray()
            assertArrayEquals(data, untouched)
            val recipe = native.copy(video = clip.copy(reverse = true))
            val output = ByteArrayOutputStream().also { VideoGifSource.write(context, recipe, it) }.toByteArray()
            val metadata = GifSourceMetadata.read(output.inputStream(), uri.toString())
            assertEquals(listOf(120, 100, 80, 60), GifVideoMath.frameDelaysMs(metadata))
            assertEquals(360L, metadata.durationMs)
            assertEquals(2, metadata.loopCount)
            val movie = requireNotNull(Movie.decodeByteArray(output, 0, output.size))
            val raster = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
            try {
                metadata.sourceTimesMs.forEachIndexed { index, time ->
                    raster.eraseColor(Color.TRANSPARENT)
                    movie.setTime(time.toInt() + 20)
                    movie.draw(Canvas(raster), 0f, 0f)
                    assertArrayEquals("Reverse output disposal frame #$index", displayed.reversed()[index], pixels(raster))
                }
            } finally { raster.recycle() }
            assertArrayEquals(data, resolver.openInputStream(uri)!!.use { it.readBytes() })
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun malformedFrameBoundsAndGraphicsControlTerminatorCannotEnterTheTimeline() {
        val data = disposalCorpus()
        val descriptor = data.indexOf(0x2c.toByte())
        val control = data.indices.first { data[it] == 0x21.toByte() && data[it + 1] == 0xf9.toByte() }
        val overflow = data.copyOf().apply { this[descriptor + 1] = 1 }
        val empty = data.copyOf().apply { this[descriptor + 5] = 0 }
        val terminator = data.copyOf().apply { this[control + 7] = 1 }
        for (input in listOf(overflow, empty, terminator)) {
            assertThrows(IllegalArgumentException::class.java) {
                GifSourceMetadata.read(input.inputStream(), "content://fixture/malformed")
            }
            assertThrows(IllegalArgumentException::class.java) {
                GifSourceMetadata.indexedStream(input.inputStream()).readBytes()
            }
        }
    }

    private fun disposalCorpus(): ByteArray {
        val out = ByteArrayOutputStream()
        fun bytes(vararg values: Int) = values.forEach(out::write)
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        bytes(4, 0, 3, 0, 0xf1, 0, 0)
        bytes(0, 0, 0, 255, 0, 0, 0, 255, 0, 0, 0, 255)
        bytes(0x21, 0xff, 11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        bytes(3, 1, 2, 0, 0)
        fun image(x: Int, y: Int, w: Int, h: Int, dispose: Int, delay: Int, indexes: IntArray) {
            bytes(0x21, 0xf9, 4, (dispose shl 2) or 1, delay, 0, 0, 0)
            bytes(0x2c, x, 0, y, 0, w, 0, h, 0, 0)
            val codes = indexes.flatMap { listOf(4, it) } + 5
            val packed = ByteArray((codes.size * 3 + 7) / 8)
            codes.forEachIndexed { index, code ->
                for (bit in 0..2) if (code and (1 shl bit) != 0) {
                    val at = index * 3 + bit
                    packed[at / 8] = (packed[at / 8].toInt() or (1 shl (at % 8))).toByte()
                }
            }
            bytes(2, packed.size)
            out.write(packed)
            bytes(0)
        }
        image(0, 0, 4, 3, 1, 6, IntArray(12).also { it[4] = 1 })
        image(2, 1, 1, 1, 2, 8, intArrayOf(2))
        image(1, 0, 1, 1, 3, 10, intArrayOf(3))
        image(3, 2, 1, 1, 1, 12, intArrayOf(2))
        bytes(0x3b)
        return out.toByteArray()
    }

    @Test fun androidDecoderSelectsTheExactFrameEvenWithZeroAndOneTickDelays() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val data = assets.open("gif_source_timing.gif").use { it.readBytes() }
        val controls = data.indices.filter { i ->
            i + 7 < data.size && data[i] == 0x21.toByte() && data[i+1] == 0xf9.toByte() && data[i+2] == 4.toByte()
        }
        assertEquals(3, controls.size)
        data[controls[0] + 4] = 0
        data[controls[1] + 4] = 1
        val bytes = GifSourceMetadata.indexedStream(data.inputStream()).readBytes()
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(300, movie.duration())
        val frame = Bitmap.createBitmap(18, 12, Bitmap.Config.ARGB_8888)
        try {
            for ((index, expected) in listOf(2 to Color.rgb(71,103,141), 7 to Color.rgb(181,91,39),
                12 to Color.rgb(29,163,137)).withIndex()) {
                movie.setTime(GifSourceMetadata.decoderTime(index))
                movie.draw(Canvas(frame), 0f, 0f)
                assertEquals(expected.second, frame.getPixel(expected.first, 5))
            }
        } finally { frame.recycle() }
    }

    @Test fun repeatedGifColorsMatchTheUncachedRasterIncludingAlpha() {
        val size = 96
        val sourcePixels = IntArray(size * size) { index ->
            // Exercise repeated colors as well as cache collisions.
            index * -1640531527
        }
        val source = Bitmap.createBitmap(sourcePixels, size, size, Bitmap.Config.ARGB_8888)
        try {
            val edits = EditDocument(grade = Grade(exposure = .35f, saturation = -1f))
            val cache = requireNotNull(ImagePipeline.GifColors.forGrade(edits.grade))
            val uncached = ImagePipeline.render(source, edits)
            try {
                repeat(2) {
                    val cached = ImagePipeline.render(source, edits, cache, null)
                    try {
                        val expected = IntArray(sourcePixels.size)
                        val actual = IntArray(sourcePixels.size)
                        uncached.getPixels(expected, 0, size, 0, 0, size, size)
                        cached.getPixels(actual, 0, size, 0, 0, size, size)
                        assertArrayEquals(expected, actual)
                    } finally {
                        cached.recycle()
                    }
                }
            } finally {
                uncached.recycle()
            }
            assertNull(ImagePipeline.GifColors.forGrade(edits.grade.copy(grain = .4f)))
            assertNull(ImagePipeline.GifColors.forGrade(edits.grade.copy(vignette = .4f)))
            // Detail-aware entries now support texture; retain full raster equivalence.
            val textured = edits.copy(grade = edits.grade.copy(texture = .4f))
            val texturedCache = requireNotNull(ImagePipeline.GifColors.forGrade(textured.grade))
            val expectedTexture = ImagePipeline.render(source, textured)
            val actualTexture = ImagePipeline.render(source, textured, texturedCache, null)
            try {
                val expected = IntArray(sourcePixels.size)
                val actual = IntArray(sourcePixels.size)
                expectedTexture.getPixels(expected, 0, size, 0, 0, size, size)
                actualTexture.getPixels(actual, 0, size, 0, 0, size, size)
                assertArrayEquals("Texture cache must preserve every raster pixel", expected, actual)
            } finally {
                expectedTexture.recycle()
                actualTexture.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun slowedLongHoldReopensWithTheSameDurationAndColorBoundary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        // Audit 2's 66-byte red-then-blue source with original holds of 327680 ms and 100 ms.
        val input = Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAP8AAAAA/yH5BAQAgAAALAAAAAABAAEAAAICRAEAIfkEBAoAAAAsAAAAAAEAAQAAAgJMAQA7"
        )
        val media = mutableListOf<Uri>()
        fun publish(name: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            media.add(uri)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
            return uri
        }
        try {
            val source = VideoGifSource.document(context, publish("gz-long-hold-source.gif", input))
            val clip = requireNotNull(source.video)
            assertEquals(listOf(327680, 100), GifVideoMath.frameDelaysMs(clip))
            val edited = source.copy(video = clip.copy(speedPercent = 50))
            val output = ByteArrayOutputStream().also { VideoGifSource.write(context, edited, it) }.toByteArray()

            val reopened = VideoGifSource.document(context, publish("gz-long-hold-output.gif", output))
            val reopenedClip = requireNotNull(reopened.video)
            val colorBoundaryMs = 655360
            assertEquals(655560L, reopenedClip.durationMs)
            val delays = GifVideoMath.frameDelaysMs(reopenedClip)
            assertEquals(colorBoundaryMs, delays.dropLast(1).sum())
            assertEquals(200, delays.last())

            val decoded = requireNotNull(Movie.decodeByteArray(output, 0, output.size))
            assertEquals(655560, decoded.duration())
            val image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                // Android Movie selects the outgoing frame at an exact cumulative delay.
                decoded.setTime(colorBoundaryMs - 1)
                decoded.draw(Canvas(image), 0f, 0f)
                assertEquals(Color.RED, image.getPixel(0, 0))
                decoded.setTime(colorBoundaryMs + 1)
                decoded.draw(Canvas(image), 0f, 0f)
                assertEquals(Color.BLUE, image.getPixel(0, 0))
            } finally {
                image.recycle()
            }
            VideoGifSource.open(context, reopenedClip).use { reader ->
                for ((time, color) in listOf(colorBoundaryMs - 1 to Color.RED, colorBoundaryMs to Color.BLUE)) {
                    val frame = reader.frame(time.toLong(), edge = 1)
                    try {
                        assertEquals("Reopened frame at ${time} ms", color, frame.getPixel(0, 0))
                    } finally {
                        frame.recycle()
                    }
                }
            }
        } finally {
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun delaySplitsAtUnsignedSixteenBitBoundariesKeepTheirTotal() {
        val uri = "content://gz-test/long-hold"
        val document = GifDocument(video = GifVideoClip(uri, durationMs = 200, width = 1, height = 1, isGif = true))
        for (ticks in listOf(65534, 65535, 65536, 65537, 131069, 131070, 131071, 131072)) {
            val output = ByteArrayOutputStream()
            GifEncoder.writeFrames(output, document, 1, ticks * 10) {
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            }
            val clip = GifSourceMetadata.read(output.toByteArray().inputStream(), uri)
            assertEquals("Delay total for $ticks ticks", ticks * 10L, clip.durationMs)
            assertTrue(GifVideoMath.frameDelaysMs(clip).all { it in 20..655350 })
        }
    }
}
