package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Rect
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Base64

/** Wider legacy framing corpus; the actual adopt/relink UI keeps its separate mounted receipts. */
@RunWith(AndroidJUnit4::class)
class GifLegacyCorpusTest {
    @Test fun legacyCopiesKeepWidePortraitAndNarrowGeometryIntentAndOriginals() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val sourceRoot = File(target.filesDir, "collage-package-sources-v1").also { it.mkdirs() }
        val root = Files.createTempDirectory(sourceRoot.toPath(), "v4-").toFile()
        val storage = object : ContextWrapper(target) {
            override fun getFilesDir() = File(root, "records").also { it.mkdirs() }
            override fun getCacheDir() = File(root, "cache").also { it.mkdirs() }
        }
        val original = instrumentation.context.assets.open("gif_aspect_anamorphic.mp4").use { it.readBytes() }
        val cases = listOf(
            Case("wide", 0, false, 256, 144, 320, 180, 320, 256),
            Case("portrait", 90, false, 144, 256, 180, 320, 256, 320),
            Case("opposite", 270, false, 144, 256, 180, 320, 256, 320),
            Case("narrow", 0, true, 128, 144, 284, 320, 320, 256)
        )
        try {
            for ((index, case) in cases.withIndex()) {
                val input = fixture(original, case)
                val file = File(root, "source-$index.mp4").apply { writeBytes(input) }
                val uri = FileProvider.getUriForFile(target, target.packageName + ".nativework", file)
                val inspected = VideoGifSource.inspect(storage, uri)
                assertEquals(case.label, case.width to case.height,
                    requireNotNull(inspected.displayWidth) to requireNotNull(inspected.displayHeight))
                assertEquals(24, inspected.sourceTimesMs.size)
                assertEquals(2_000L, inspected.durationMs)
                val legacy = GifDocument(size = GifSize.SMALL, fit = GifFit.FILL, forever = false,
                    repeatCount = 3, video = inspected.copy(displayWidth = null, displayHeight = null))
                val legacyName = "Legacy $index"
                val oldBytes = legacyPayload(legacy).toByteArray(Charsets.UTF_8)
                projectFile(storage, legacyName).writeBytes(oldBytes)
                val old = requireNotNull(GifStore.loadNamed(storage, legacyName))
                assertEquals(legacy, old.content)
                assertEquals(case.oldWidth to case.oldHeight, GifMath.dimensions(old.content))
                val corrected = requireNotNull(correctedLegacyGifFraming(old.content, inspected))
                assertEquals(legacy.copy(video = inspected), corrected)
                assertEquals(case.outputWidth to case.outputHeight, GifMath.dimensions(corrected))
                assertEquals(GifVideoMath.frameTimesMs(requireNotNull(legacy.video)),
                    GifVideoMath.frameTimesMs(requireNotNull(corrected.video)))
                assertEquals(GifVideoMath.frameDelaysMs(requireNotNull(legacy.video)),
                    GifVideoMath.frameDelaysMs(requireNotNull(corrected.video)))

                // The old record is not rewritten when comparing, adopting or reopening a separate copy.
                previewGifFraming(storage, legacy, corrected, 0, checkActive = {}).use { views ->
                    assertEquals(case.oldWidth to case.oldHeight, views.before.width to views.before.height)
                    assertEquals(case.outputWidth to case.outputHeight, views.after.width to views.after.height)
                    checkMarker(views.after, case, last = false)
                }
                assertTrue(GifStore.save(storage, "Copy $index", corrected))
                val copy = requireNotNull(GifStore.loadNamed(storage, "Copy $index"))
                assertNotEquals(old.project.id, copy.project.id)
                assertEquals(corrected, copy.content)
                assertArrayEquals(oldBytes, projectFile(storage, legacyName).readBytes())
                assertEquals(old, GifStore.loadNamed(storage, legacyName))
                val encoded = ByteArrayOutputStream().also { VideoGifSource.write(storage, copy.content, it) }.toByteArray()
                val decoded = requireNotNull(Movie.decodeByteArray(encoded, 0, encoded.size))
                assertEquals(case.outputWidth to case.outputHeight, decoded.width() to decoded.height())
                assertEquals(2_000, decoded.duration())
                val bitmap = Bitmap.createBitmap(decoded.width(), decoded.height(), Bitmap.Config.ARGB_8888)
                try {
                    for ((time, last) in listOf(0 to false, 1_999 to true)) {
                        bitmap.eraseColor(Color.TRANSPARENT)
                        decoded.setTime(time)
                        decoded.draw(Canvas(bitmap), 0f, 0f)
                        checkMarker(bitmap, case, last)
                    }
                } finally { bitmap.recycle() }

                // Explicit crop/aspect/rotation intent survives the same v4 -> corrected-copy path.
                val aspect = if (index % 2 == 0) GifAspect.SQUARE else GifAspect.PORTRAIT
                val authored = legacy.copy(aspect = aspect,
                    edits = EditDocument(quarterTurns = 1, crop = CropRatio.FREE,
                        cropFrame = CropFrame(.125f, .25f, .875f, .75f)),
                    video = requireNotNull(legacy.video).copy(startMs = 200, endMs = 1_800,
                        fps = 12, speedPercent = 50, reverse = true))
                val authoredPayload = legacyPayload(authored)
                val readAuthored = requireNotNull(GifStore.decode(authoredPayload))
                assertEquals(authored, readAuthored)
                val adopted = requireNotNull(correctedLegacyGifFraming(readAuthored, inspected))
                assertEquals(authored.edits, adopted.edits)
                assertEquals(authored.aspect, adopted.aspect)
                assertEquals(authored.fit, adopted.fit)
                assertEquals(authored.repeatCount, adopted.repeatCount)
                assertEquals(requireNotNull(authored.video).copy(
                    displayWidth = inspected.displayWidth, displayHeight = inspected.displayHeight), adopted.video)
                val dimensions = if (aspect == GifAspect.SQUARE) 320 to 320 else 256 to 320
                assertEquals(dimensions, GifMath.dimensions(authored))
                assertEquals(dimensions, GifMath.dimensions(adopted))
                assertEquals(adopted, GifStore.decode(GifStore.encode(adopted)))
                previewGifFraming(storage, readAuthored, adopted, 0, checkActive = {}).use { views ->
                    assertEquals(dimensions, views.before.width to views.before.height)
                    assertEquals(dimensions, views.after.width to views.after.height)
                }

                // Geometry is never guessed from a missing source or a differently bound inspection.
                assertTrue(file.delete())
                assertTrue(runCatching { inspectLegacyGifFraming(storage, legacy) }.isFailure)
                val moved = File(root, "moved-$index.mp4").apply { writeBytes(input) }
                val replacement = FileProvider.getUriForFile(target, target.packageName + ".nativework", moved)
                val reinspection = VideoGifSource.inspect(storage, replacement)
                assertNull(correctedLegacyGifFraming(legacy, reinspection))
                val rebound = legacy.copy(video = requireNotNull(legacy.video).copy(uri = replacement.toString()))
                val movedCopy = requireNotNull(correctedLegacyGifFraming(rebound, reinspection))
                assertEquals(corrected.copy(video = requireNotNull(corrected.video).copy(
                    uri = replacement.toString())), movedCopy)
                assertArrayEquals(input, moved.readBytes())
                assertArrayEquals(oldBytes, projectFile(storage, legacyName).readBytes())
                assertEquals(old, GifStore.loadNamed(storage, legacyName))
                assertEquals(copy, GifStore.loadNamed(storage, "Copy $index"))
            }
        } finally { check(root.deleteRecursively()) }
    }

    private data class Case(val label: String, val rotation: Int, val narrow: Boolean,
        val width: Int, val height: Int, val outputWidth: Int, val outputHeight: Int,
        val oldWidth: Int, val oldHeight: Int)

    private fun fixture(original: ByteArray, case: Case): ByteArray {
        val bytes = original.copyOf()
        val data = ByteBuffer.wrap(bytes)
        assertEquals(0x746b6864, data.getInt(160))
        assertEquals(0x70617370, data.getInt(605))
        assertEquals(64, data.getInt(609))
        assertEquals(45, data.getInt(613))
        if (case.narrow) {
            // Both container and SPS extended-SAR change 64:45 -> 32:45; encoded samples stay intact.
            assertEquals(0x61766343, data.getInt(547))
            assertEquals(0x010000b4, data.getInt(570))
            data.putInt(609, 32)
            data.putInt(570, 0x008000b4)
            assertEquals(256 shl 16, data.getInt(240))
            data.putInt(240, 128 shl 16)
        }
        val matrix = when (case.rotation) {
            90 -> intArrayOf(0, 1 shl 16, 0, -(1 shl 16), 0, 0, 144 shl 16, 0, 1 shl 30)
            270 -> intArrayOf(0, -(1 shl 16), 0, 1 shl 16, 0, 0, 0, 180 shl 16, 1 shl 30)
            else -> null
        }
        matrix?.let { data.position(204); it.forEach { value -> data.putInt(value) } }
        return bytes
    }

    private fun legacyPayload(document: GifDocument): String =
        JSONObject(GifStore.encode(document)).apply {
            put("version", 4)
            getJSONObject("video").remove("displayWidth")
            getJSONObject("video").remove("displayHeight")
        }.toString()

    private fun projectFile(context: ContextWrapper, name: String): File {
        require(name.length <= 28)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(File(context.filesDir, "gz_gif_projects").also { it.mkdirs() }, "$encoded.gzgif")
    }

    private fun checkMarker(bitmap: Bitmap, case: Case, last: Boolean) {
        val bounds = marker(bitmap)
        // Generated artwork: a 56 px white circle moves from (72,72) to (164,72)
        // in its 256 x 144 display raster. Narrow SAR halves x; rotations exchange axes.
        val sourceX = if (last) 164.0 else 72.0
        val center = when (case.rotation) {
            90 -> 72.0 to sourceX
            270 -> 72.0 to (256.0 - sourceX)
            else -> (if (case.narrow) sourceX / 2 else sourceX) to 72.0
        }
        val sx = bitmap.width.toDouble() / case.width
        val sy = bitmap.height.toDouble() / case.height
        assertEquals("${case.label} marker x", center.first * sx, bounds.exactCenterX().toDouble(), 3.0)
        assertEquals("${case.label} marker y", center.second * sy, bounds.exactCenterY().toDouble(), 3.0)
        assertEquals("${case.label} marker width", (if (case.narrow) 28.0 else 56.0) * sx,
            bounds.width().toDouble(), 4.0)
        assertEquals("${case.label} marker height", 56.0 * sy, bounds.height().toDouble(), 4.0)
    }

    private fun marker(bitmap: Bitmap): Rect {
        var left = bitmap.width
        var top = bitmap.height
        var right = -1
        var bottom = -1
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            row.forEachIndexed { x, pixel ->
                if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 450) {
                    left = minOf(left, x); top = minOf(top, y)
                    right = maxOf(right, x); bottom = maxOf(bottom, y)
                }
            }
        }
        assertTrue("Expected visible source artwork", left <= right && top <= bottom)
        return Rect(left, top, right + 1, bottom + 1)
    }
}
