package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Movie
import android.graphics.Rect
import android.media.MediaExtractor
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifEncoder
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AndroidGifAspectTest {
    @get:Rule val rule = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    @Test fun squareAndAnamorphicSourcesProduceTheSameRoundMarkerAndDisplayCanvas() {
        withFixtures { folder ->
            val square = loadFixture(folder, "gif_aspect_square.mp4")
            val anamorphic = loadFixture(folder, "gif_aspect_anamorphic.mp4")
            assertEquals(256, square.video!!.width)
            assertEquals(180, anamorphic.video!!.width)
            assertEquals(144, anamorphic.video!!.height)

            for (document in listOf(square, anamorphic)) {
                val clip = requireNotNull(document.video)
                assertEquals(256 to 144, GifMath.dimensions(document))
                val edit = document.copy(size = GifSize.SMALL)
                assertEquals(320 to 180, GifMath.dimensions(edit))
                val expectedDimensions = 256 to 144
                VideoGifSource.open(context, clip).use { decoder ->
                    assertRaster(decoder.frame(0, 480), expectedDimensions)
                }
                EditedVideoPreviewReader.open(context, clip) {}.use { decoder ->
                    assertRaster(decoder.frame(0, 480), expectedDimensions)
                }
                val savedRecipe = GifStore.encode(edit)
                assertEquals(edit, GifStore.decode(savedRecipe))

                val exported = ByteArrayOutputStream().also { VideoGifSource.write(context, edit, it) }.toByteArray()
                val independent = requireNotNull(Movie.decodeByteArray(exported, 0, exported.size))
                assertEquals(320, independent.width())
                assertEquals(180, independent.height())
                val image = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
                try {
                    val centers = listOf(0, independent.duration() / 2, independent.duration() - 1).map { time ->
                        independent.setTime(time)
                        independent.draw(Canvas(image), 0f, 0f)
                        val marker = marker(image)
                        assertTrue("Round GIF marker at $time ms: $marker", abs(marker.width() - marker.height()) <= 3)
                        assertTrue("Expected marker size at $time ms: $marker", marker.height() in 65..75)
                        marker.centerX()
                    }
                    assertTrue("Expected moving marker: $centers",
                        centers[0] + 25 < centers[1] && centers[1] + 25 < centers[2])
                } finally {
                    image.recycle()
                }

                val reopened = VideoGifSource.document(context,
                    publish(folder, "gz-aspect-reopened.gif", exported))
                assertEquals(320 to 180, GifMath.dimensions(reopened))
                assertEquals(24, GifVideoMath.frameCount(reopened.video!!))
                VideoGifSource.open(context, reopened.video!!).use { decoder ->
                    assertRaster(decoder.frame(0, 480), 320 to 180)
                }
            }

            val older = JSONObject(GifStore.encode(anamorphic.copy(size = GifSize.SMALL))).apply {
                put("version", 4)
                getJSONObject("video").remove("displayWidth")
                getJSONObject("video").remove("displayHeight")
            }
            assertEquals(320 to 256, GifMath.dimensions(requireNotNull(GifStore.decode(older.toString()))))
        }
    }

    @Test fun animatedGifPixelAspectUsesDisplayGeometryAndKeepsUntouchedSourceBytes() {
        withFixtures { folder ->
            val recipe = GifDocument(video = GifVideoClip("content://gz.example/coded", 400, width = 32, height = 24),
                size = GifSize.SOURCE, forever = false)
            assertEquals(32 to 24, GifMath.dimensions(recipe))
            val coded = ByteArrayOutputStream().also { sink ->
                GifEncoder.writeFrames(sink, recipe, 2, 200) { index ->
                    Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.BLACK)
                        val left = if (index == 0) 3f else 15f
                        Canvas(this).drawRect(left, 4f, left + 4f, 12f, Paint().apply { color = Color.WHITE })
                    }
                }
            }.toByteArray()
            assertEquals(0, coded[12].toInt())
            val source = coded.copyOf().apply { this[12] = 113 }
            val uri = publish(folder, "anamorphic.gif", source)
            val document = VideoGifSource.document(context, uri)
            val clip = requireNotNull(document.video)
            assertEquals(32 to 24, clip.width to clip.height)
            assertEquals(64 to 24, GifMath.dimensions(document))
            assertEquals(listOf(0L, 200L), clip.sourceTimesMs)
            assertEquals(document, GifStore.decode(GifStore.encode(document)))
            EditedVideoPreviewReader.open(context, clip) {}.use { reader ->
                assertEquals(Rect(6, 4, 14, 12), assertRaster(reader.frame(0, 480), 64 to 24))
                assertEquals(Rect(30, 4, 38, 12), assertRaster(reader.frame(200, 480), 64 to 24))
            }

            val untouched = ByteArrayOutputStream().also { VideoGifSource.write(context, document, it) }.toByteArray()
            assertArrayEquals(source, untouched)
            val edited = document.copy(video = clip.copy(reverse = true))
            val exported = ByteArrayOutputStream().also { VideoGifSource.write(context, edited, it) }.toByteArray()
            assertEquals(0, exported[12].toInt())
            val independent = requireNotNull(Movie.decodeByteArray(exported, 0, exported.size))
            assertEquals(64 to 24, independent.width() to independent.height())
            assertEquals(400, independent.duration())
            for ((time, expected) in listOf(100 to Rect(30, 4, 38, 12), 300 to Rect(6, 4, 14, 12))) {
                val frame = Bitmap.createBitmap(64, 24, Bitmap.Config.ARGB_8888)
                independent.setTime(time)
                independent.draw(Canvas(frame), 0f, 0f)
                assertEquals(expected, assertRaster(frame, 64 to 24))
            }
            assertArrayEquals(source, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        }
    }

    @Test fun nativeSquarePlaybackAndCorrectedAnamorphicPlaybackKeepVisibleMotion() {
        withFixtures { folder ->
            val square = loadFixture(folder, "gif_aspect_square.mp4")
            val anamorphic = loadFixture(folder, "gif_aspect_anamorphic.mp4")
            val source = mutableStateOf<GifDocument?>(square)
            Closeable {
                rule.runOnIdle { source.value = null }
                rule.waitForIdle()
            }.use {
                rule.setContent {
                    source.value?.let { active ->
                        key(active.video!!.uri) {
                            VideoGifScreen(active, { source.value = it }, {}, {}, {})
                        }
                    }
                }
                waitFrame(1)
                assertRoundPreviewMarker()
                rule.onNodeWithText("Play").performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithTag("gif-native-video").fetchSemanticsNodes().isNotEmpty()
                }
                rule.waitUntil(15_000) { rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }

                rule.runOnIdle { source.value = anamorphic }
                waitFrame(1)
                val first = assertRoundPreviewMarker()
                rule.onNodeWithText("Play").performClick()
                rule.waitUntil(15_000) { rule.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }
                waitFrame(24)
                val last = assertRoundPreviewMarker()
                assertTrue("Expected anamorphic marker to move across the canvas", last.centerX() > first.centerX() + 25)
            }
        }
    }

    @Test fun absentOptionalAspectAndTrackRotationHaveDeterministicGeometry() {
        withFixtures { folder ->
            val square = fixtureBytes("gif_aspect_square.mp4")
            "free".toByteArray(Charsets.US_ASCII).copyInto(square, atomTag(square, "pasp"))
            val fallback = loadFixture(folder, "gz-square-without-pasp.mp4", square)
            assertEquals(256 to 144, GifMath.dimensions(fallback))
            assertFalse(fallback.video!!.hasCorrectedGeometry)

            val sideways = fixtureBytes("gif_aspect_anamorphic.mp4")
            setTrackMatrix(sideways,
                intArrayOf(0, 1 shl 16, 0, -(1 shl 16), 0, 0, 144 shl 16, 0, 1 shl 30))
            val rotated = loadFixture(folder, "gz-anamorphic-rotated.mp4", sideways)
            assertEquals(144 to 256, GifMath.dimensions(rotated))
            assertEquals(180 to 320, GifMath.dimensions(rotated.copy(size = GifSize.SMALL)))
            val clip = requireNotNull(rotated.video)
            VideoGifSource.open(context, clip).use { reader ->
                assertRaster(reader.frame(0, 480), 144 to 256)
            }
            EditedVideoPreviewReader.open(context, clip) {}.use { reader ->
                assertRaster(reader.frame(0, 480), 144 to 256)
            }
            // Export filters the decoded planes before executing the track rotation.
            // This exercises the transposed row scan at a smaller output size.
            EditedVideoPreviewReader.open(context, clip, filterDownscaling = true) {}.use { reader ->
                assertRaster(reader.frame(0, 128), 72 to 128)
            }

            // Rotate the same compressed samples in the opposite direction.
            setTrackMatrix(sideways,
                intArrayOf(0, -(1 shl 16), 0, 1 shl 16, 0, 0, 0, 180 shl 16, 1 shl 30))
            val counterClockwise = loadFixture(folder, "gz-anamorphic-270.mp4", sideways)
            assertEquals(144 to 256, GifMath.dimensions(counterClockwise))
            val oppositeClip = requireNotNull(counterClockwise.video)
            assertEquals(GifVideoMath.frameTimesMs(clip), GifVideoMath.frameTimesMs(oppositeClip))
            assertEquals(GifVideoMath.frameDelaysMs(clip), GifVideoMath.frameDelaysMs(oppositeClip))
            val lastTime = GifVideoMath.frameTimesMs(oppositeClip).last()
            VideoGifSource.open(context, oppositeClip).use { reader ->
                assertCounterClockwiseMotion(assertRaster(reader.frame(0, 480), 144 to 256),
                    assertRaster(reader.frame(lastTime, 480), 144 to 256), 144, 256)
            }
            EditedVideoPreviewReader.open(context, oppositeClip) {}.use { reader ->
                assertCounterClockwiseMotion(assertRaster(reader.frame(0, 480), 144 to 256),
                    assertRaster(reader.frame(lastTime, 480), 144 to 256), 144, 256)
            }

            val exported = counterClockwise.copy(size = GifSize.SMALL)
            val bytes = ByteArrayOutputStream().also { VideoGifSource.write(context, exported, it) }.toByteArray()
            val independent = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(180, independent.width())
            assertEquals(320, independent.height())
            assertEquals(2_000, independent.duration())
            val canvas = Bitmap.createBitmap(180, 320, Bitmap.Config.ARGB_8888)
            try {
                independent.setTime(0)
                independent.draw(Canvas(canvas), 0f, 0f)
                val first = marker(canvas)
                independent.setTime(independent.duration() - 1)
                independent.draw(Canvas(canvas), 0f, 0f)
                assertCounterClockwiseMotion(first, marker(canvas), 180, 320)
            } finally {
                canvas.recycle()
            }
            assertArrayEquals(sideways,
                requireNotNull(resolver.openInputStream(Uri.parse(oppositeClip.uri))).use { it.readBytes() })
        }
    }

    private fun setTrackMatrix(bytes: ByteArray, matrix: IntArray) {
        val header = atomTag(bytes, "tkhd") + 4
        assertEquals(0, bytes[header].toInt())
        val transform = ByteBuffer.wrap(bytes).apply { position(header + 40) }
        matrix.forEach { transform.putInt(it) }
    }

    private fun assertCounterClockwiseMotion(first: Rect, last: Rect, width: Int, height: Int) {
        // The source circle goes from x=72 to x=164 at y=72 in its 256 x 144 display raster.
        assertEquals("First marker x", width / 2.0, first.centerX().toDouble(), 3.0)
        assertEquals("Last marker x", width / 2.0, last.centerX().toDouble(), 3.0)
        assertEquals("First marker y", 184.0 * height / 256, first.centerY().toDouble(), 3.0)
        assertEquals("Last marker y", 92.0 * height / 256, last.centerY().toDouble(), 3.0)
    }

    private fun atomTag(bytes: ByteArray, type: String): Int {
        val name = type.toByteArray(Charsets.US_ASCII)
        return (4..bytes.size - name.size).single { start ->
            name.indices.all { offset -> bytes[start + offset] == name[offset] }
        }
    }

    private fun fixtureBytes(asset: String): ByteArray =
        instrumentation.context.assets.open(asset).use { it.readBytes() }

    private fun loadFixture(folder: File, asset: String, bytes: ByteArray = fixtureBytes(asset)): GifDocument {
        val uri = publish(folder, asset, bytes)
        val probe = MediaExtractor()
        try {
            probe.setDataSource(context, uri, null)
            val format = probe.getTrackFormat(0)
            Log.i("GzGifAspect", "API ${Build.VERSION.SDK_INT}, $asset track: $format")
        } finally {
            probe.release()
        }
        val result = VideoGifSource.document(context, uri)
        Log.i("GzGifAspect", "$asset display raster: ${GifMath.dimensions(result)}")
        return result
    }

    private fun waitFrame(frame: Int) {
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("gif-frame") and hasContentDescription("GIF preview, frame $frame"))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertRoundPreviewMarker(): Rect {
        val image = rule.onNodeWithTag("gif-frame").captureToImage().asAndroidBitmap()
        val bounds = marker(image)
        assertTrue("Round preview marker: $bounds",
            abs(bounds.width() - bounds.height()) <= maxOf(3, bounds.height() / 12))
        return bounds
    }

    private fun assertRaster(bitmap: Bitmap, expected: Pair<Int, Int>): Rect =
        try {
            assertEquals(expected, bitmap.width to bitmap.height)
            val bounds = marker(bitmap)
            assertTrue("Round decoded marker: $bounds", abs(bounds.width() - bounds.height()) <= 3)
            bounds
        } finally {
            bitmap.recycle()
        }

    private fun marker(bitmap: Bitmap): Rect {
        val row = IntArray(bitmap.width)
        var left = bitmap.width
        var right = -1
        var top = bitmap.height
        var bottom = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for ((x, pixel) in row.withIndex()) {
                val red = pixel ushr 16 and 255
                val green = pixel ushr 8 and 255
                val blue = pixel and 255
                if (red + green + blue <= 450) continue
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        assertTrue("Expected a visible marker", left <= right && top <= bottom)
        return Rect(left, top, right + 1, bottom + 1)
    }

    private fun withFixtures(test: (File) -> Unit) {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), "gif-aspect-").toFile()
        Closeable { check(folder.deleteRecursively()) { "Could not remove the owned GIF aspect fixtures." } }.use {
            test(folder)
        }
    }

    private fun publish(folder: File, name: String, bytes: ByteArray): Uri {
        val file = File.createTempFile("gz-aspect-", "-$name", folder)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".nativework", file)
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        return uri
    }
}
