package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditedVideoPreviewReader
import com.greenezone.gzphotoeditor.editor.GifAspect
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifFramePixels
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifSourceMetadata
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.editor.supportsBorrowedGifArgb
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifBorrowedArgbParityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test
    fun originalPortraitBorrowedArgbMatchesEveryBitmapPixelAndReusesItsPlane() = withSource { document ->
        val clip = checkNotNull(document.video)
        assertEquals(1080 to 1920, GifMath.dimensions(document))
        val expectedPixels = IntArray(1080 * 1920)
        var borrowedPlane: IntArray? = null
        val samples = listOf(clip.sourceTimesMs[0], clip.sourceTimesMs[1], clip.sourceTimesMs[25])
        EditedVideoPreviewReader.open(context, clip, filterDownscaling = true) {}.use { bitmapReader ->
            EditedVideoPreviewReader.open(context, clip, filterDownscaling = true) {}.use { directReader ->
                for (time in samples) {
                    val expected = bitmapReader.frame(time, 1920)
                    val actual = directReader.frameForExport(time, 1920)
                    try {
                        check(actual is GifFramePixels.BorrowedArgb) { "Original SDR frame should use borrowed ARGB" }
                        assertEquals(expected.width to expected.height, actual.width to actual.height)
                        expected.getPixels(expectedPixels, 0, actual.width, 0, 0, actual.width, actual.height)
                        assertArrayEquals("exact SDR pixels at ${time}ms", expectedPixels, actual.pixels)
                        assertTrue(actual.pixels.all { (it ushr 24) == 255 })
                        val prior = borrowedPlane
                        if (prior != null) assertSame(prior, actual.pixels)
                        borrowedPlane = actual.pixels
                    } finally {
                        expected.recycle()
                        actual.release()
                    }
                }
                val reduced = directReader.frameForExport(samples.last(), 320)
                val expected = bitmapReader.frame(samples.last(), 320)
                try {
                    check(reduced is GifFramePixels.OwnedBitmap) { "Filtered reduction must use a Bitmap" }
                    assertEquals(expected.width to expected.height, reduced.bitmap.width to reduced.bitmap.height)
                    assertArrayEquals(pixels(expected), pixels(reduced.bitmap))
                } finally {
                    expected.recycle()
                    reduced.release()
                }
            }
        }
    }

    @Test
    fun actualWriterKeepsWholeGifBytesAndAllDecodedFramesIncludingRepeatedPts() = withSource { document ->
        val clip = withARepeatedPicture(checkNotNull(document.video))
        val recipe = document.copy(video = clip)
        val times = GifVideoMath.frameTimesMs(clip)
        val physical = times.map { sourceIndex(clip, it) }
        assertTrue(physical.distinct().size in 2 until physical.size)
        assertTrue(supportsBorrowedGifArgb(recipe))

        val legacy = encode(recipe, borrowed = false)
        val direct = encode(recipe, borrowed = true)
        assertEquals(0, legacy.borrowedFrames)
        assertEquals(times.size, direct.borrowedFrames)
        assertEquals(times.indices.map { it + 1 to times.size }, legacy.progress)
        assertEquals(legacy.progress, direct.progress)
        assertArrayEquals(legacy.bytes, direct.bytes)
        val header = direct.bytes.inputStream().use { GifSourceMetadata.read(it, "content://test/direct") }
        assertEquals(1080 to 1920, header.width to header.height)
        assertEquals(times.size, header.sourceTimesMs.size)
        assertEquals(GifVideoMath.frameDelaysMs(clip).sum().toLong(), header.durationMs)

        assertDecodedFrames(legacy.bytes, direct.bytes, physical)
    }

    @Test
    fun distinctFramesKeepExactGifBytesAcrossPrefetchAndCancellation() = withSource { document ->
        val original = checkNotNull(document.video)
        val clip = original.copy(endMs = original.sourceTimesMs[6])
        val recipe = document.copy(video = clip)
        val times = GifVideoMath.frameTimesMs(clip)
        val sourceIndices = times.map { sourceIndex(clip, it) }
        assertTrue(sourceIndices.size >= 4)
        assertTrue(sourceIndices.zipWithNext().all { (a, b) -> b > a })
        assertTrue(supportsBorrowedGifArgb(recipe))

        val serial = encode(recipe, borrowed = true, prefetch = false)
        val prefetched = encode(recipe, borrowed = true)
        assertEquals(times.size, serial.borrowedFrames)
        assertEquals(serial.borrowedFrames, prefetched.borrowedFrames)
        assertEquals(times.indices.map { it + 1 to times.size }, prefetched.progress)
        assertEquals(serial.progress, prefetched.progress)
        assertArrayEquals(serial.bytes, prefetched.bytes)
        assertDecodedFrames(serial.bytes, prefetched.bytes, sourceIndices)

        val cancelled = AtomicBoolean()
        val visited = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            VideoGifSource.writeWithArgbPreference(context, recipe, ByteArrayOutputStream(),
                preferBorrowedArgb = true, allowPrefetch = true,
                cancel = { if (cancelled.get()) throw CancellationException("Stop after acquiring the first frame") },
                onProgress = { current, _ ->
                    visited += current
                    cancelled.set(true)
                })
        }
        assertEquals(listOf(1), visited)
        val retried = encode(recipe, borrowed = true)
        assertArrayEquals(serial.bytes, retried.bytes)
    }

    @Test
    fun correctedWidescreenCanBorrowExactArgbAndKeepEveryGifByte() = withSource("gif_aspect_anamorphic.mp4") { doc ->
        val clip = checkNotNull(doc.video)
        assertTrue(clip.hasCorrectedGeometry)
        val recipe = doc.copy(video = clip.copy(endMs = clip.sourceTimesMs[minOf(5, clip.sourceTimesMs.lastIndex)]))
        val timed = GifVideoMath.frameTimesMs(checkNotNull(recipe.video))
        assertTrue(timed.distinct().size >= 2)
        assertTrue(supportsBorrowedGifArgb(recipe))
        val bitmap = encode(recipe, borrowed = false)
        val direct = encode(recipe, borrowed = true)
        assertEquals(0, bitmap.borrowedFrames)
        assertEquals(timed.size, direct.borrowedFrames)
        assertEquals(bitmap.progress, direct.progress)
        assertArrayEquals(bitmap.bytes, direct.bytes)
        val metadata = GifSourceMetadata.read(direct.bytes.inputStream(), "content://test/wide-borrowed")
        assertEquals(256 to 144, metadata.width to metadata.height)
        assertEquals(timed.size, metadata.sourceTimesMs.size)
        assertEquals(GifVideoMath.frameDelaysMs(checkNotNull(recipe.video)), GifVideoMath.frameDelaysMs(metadata))
        assertDecodedFrames(bitmap.bytes, direct.bytes, timed.map { sourceIndex(clip, it) })
    }

    @Test
    fun editedOrResizedCompositionRetainsItsBitmapWriterBytes() = withSource { document ->
        val clip = checkNotNull(document.video)
        val recipe = document.copy(video = clip.copy(endMs = clip.sourceTimesMs[4]), size = GifSize.SMALL,
            edits = document.edits.copy(quarterTurns = 1), aspect = GifAspect.SQUARE)
        assertFalse(supportsBorrowedGifArgb(recipe))
        val ordinary = encode(recipe, borrowed = false)
        val attempted = encode(recipe, borrowed = true)
        assertEquals(0, ordinary.borrowedFrames)
        assertEquals(0, attempted.borrowedFrames)
        assertEquals(ordinary.progress, attempted.progress)
        assertArrayEquals(ordinary.bytes, attempted.bytes)
    }

    private fun withARepeatedPicture(clip: GifVideoClip): GifVideoClip {
        // The fixture has millisecond-rounded 30 fps timestamps. An independently selected
        // fixed rate trim can hold one physical picture over two requested output times.
        for (start in clip.sourceTimesMs.drop(12).take(12)) {
            for (offset in 0L..2L) {
                for (span in 97L..134L) {
                    val from = start + offset
                    val candidate = clip.copy(startMs = from, endMs = from + span, fps = 30)
                    val indexes = GifVideoMath.frameTimesMs(candidate).map { sourceIndex(clip, it) }
                    if (indexes.distinct().size in 2 until indexes.size) return candidate
                }
            }
        }
        error("The moving portrait fixture did not provide a repeated-PTS test trim")
    }

    private fun sourceIndex(clip: GifVideoClip, atMs: Long): Int {
        val query = clip.sourceTimesMs.binarySearch(atMs)
        return if (query >= 0) query else (-query - 2).coerceAtLeast(0)
    }

    private data class Encoded(
        val bytes: ByteArray, val borrowedFrames: Int, val progress: List<Pair<Int, Int>>
    )

    private fun encode(document: GifDocument, borrowed: Boolean, prefetch: Boolean = true): Encoded {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Pair<Int, Int>>()
        val count = VideoGifSource.writeWithArgbPreference(context, document, output, preferBorrowedArgb = borrowed, allowPrefetch = prefetch,
            onProgress = { completed, total -> progress += completed to total })
        return Encoded(output.toByteArray(), count, progress)
    }

    @Suppress("DEPRECATION")
    private fun assertDecodedFrames(expected: ByteArray, actual: ByteArray, physicalIds: List<Int>) {
        val reference = GifSourceMetadata.indexedStream(expected.inputStream()).use { requireNotNull(Movie.decodeStream(it)) }
        val candidate = GifSourceMetadata.indexedStream(actual.inputStream()).use { requireNotNull(Movie.decodeStream(it)) }
        assertEquals(reference.width() to reference.height(), candidate.width() to candidate.height())
        val width = reference.width()
        val height = reference.height()
        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val first = IntArray(width * height)
        val second = IntArray(width * height)
        val digests = mutableMapOf<Int, Long>()
        try {
            for ((index, physicalId) in physicalIds.withIndex()) {
                frame.eraseColor(0)
                reference.setTime(GifSourceMetadata.decoderTime(index))
                reference.draw(canvas, 0f, 0f)
                frame.getPixels(first, 0, width, 0, 0, width, height)
                frame.eraseColor(0)
                candidate.setTime(GifSourceMetadata.decoderTime(index))
                candidate.draw(canvas, 0f, 0f)
                frame.getPixels(second, 0, width, 0, 0, width, height)
                assertArrayEquals("independent GIF decode at frame $index", first, second)
                val checksum = CRC32()
                for (pixel in second) {
                    checksum.update(pixel ushr 16)
                    checksum.update(pixel ushr 8)
                    checksum.update(pixel)
                }
                val prior = digests.put(physicalId, checksum.value)
                if (prior != null) assertEquals(prior, checksum.value)
            }
            assertTrue("the moving fixture must retain distinguishable physical frames",
                digests.values.distinct().size > 1)
        } finally { frame.recycle() }
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun withSource(asset: String = "gif_portrait_motion_fixture.mp4", run: (GifDocument) -> Unit) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-borrowed-argb-" + java.util.UUID.randomUUID() + ".mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri: Uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
                instrumentation.context.assets.open(asset).use { it.copyTo(output) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            run(VideoGifSource.document(context, uri))
        } finally { resolver.delete(uri, null, null) }
    }
}
