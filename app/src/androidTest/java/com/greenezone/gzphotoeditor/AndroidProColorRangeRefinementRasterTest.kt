package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProColorRangeRefinementRasterTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(64, 64)

    @Test fun sourceCoverageProjectionPaintAndOriginalAlphaStayIndependentThroughNamedPng() {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "sampled-refine-${UUID.randomUUID()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }))
        val name = "Sampled edge " + UUID.randomUUID().toString().take(10)
        try {
            val photo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                val source = IntArray(64 * 64) { index ->
                    when (index % 64) {
                        31 -> Color.argb(128, 255, 0, 0)
                        33 -> 0
                        else -> Color.RED
                    }
                }
                photo.setPixels(source, 0, 64, 0, 0, 64, 64)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    check(photo.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { photo.recycle() }
            fun originalBytes() = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val original = originalBytes()
            val opened = ProMaskSource.open(context, uri, 64, 4096)
            opened.bitmap.recycle()
            val layer = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = "Original stripe", layerId = UUID.randomUUID().toString()), size
            )
            val bits = ByteArray(512)
            for (y in 8..55) for (x in 16..31) {
                val index = y * 64 + x
                bits[index / 8] = (bits[index / 8].toInt() or (1 shl (index % 8))).toByte()
            }
            val binary = ProColorRangeMask(size, ProColorRangeSettings(),
                listOf(ProColorRangePick(16, 8, ProColorRangeOperation.ADD)), bits)
            val mask = ProPaintedMask(UUID.randomUUID().toString(), requireNotNull(layer.layerId),
                requireNotNull(layer.nativePlacementId), opened.source,
                coverage = ProMaskCoverage(listOf(ProMaskStroke(
                    listOf(ProMaskPoint(30.5f / 64, 32.5f / 64)), .012f, 40))),
                colorRange = binary
            )
            val namedRanges = requireNotNull(ProSavedColorRanges().add(UUID.randomUUID().toString(),
                "Original samples", layer, opened.source, binary))
            fun document(refinement: ProColorRangeRefinement?) = ProDocument(
                listOf(layer.copy(paintedMask = mask.copy(colorRangeRefinement = refinement))),
                background = ProBackground.TRANSPARENT, canvasSize = size, savedColorRanges = namedRanges
            )
            fun alphas(bitmap: Bitmap, vararg pairs: Pair<Int, Int>) {
                for ((x, expected) in pairs) {
                    val actual = Color.alpha(bitmap.getPixel(x, 32))
                    if (expected == 0 || expected == 255) assertEquals("alpha at x=$x", expected, actual)
                    else assertTrue("alpha at x=$x expected $expected, got $actual", abs(expected - actual) <= 1)
                }
            }

            val neutral = document(null)
            val originalWire = ProStore.encode(neutral)
            assertEquals(55, JSONObject(originalWire).getInt("version"))
            val before = ProRaster.renderBoundSources(context, neutral, 64, 64, preview = true)
            try { alphas(before, 30 to 40, 31 to 128, 32 to 0, 33 to 0, 34 to 0) }
            finally { before.recycle() }

            val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
            val softened = document(feather)
            val savedWire = ProStore.encode(softened)
            assertEquals(56, JSONObject(savedWire).getInt("version"))
            assertEquals(softened, ProStore.decode(savedWire))
            assertNull(ProStore.decode(JSONObject(savedWire).put("version", 55).toString()))
            assertNull(ProStore.decode(JSONObject(originalWire).put("version", 56).toString()))
            val preview = ProRaster.renderBoundSources(context, softened, 64, 64, preview = true)
            try { alphas(preview, 28 to 255, 30 to 40, 31 to 96, 32 to 64, 33 to 0, 34 to 0) }
            finally { preview.recycle() }

            val softenedLayer = softened.layers.single()
            val disabled = softened.copy(layers = listOf(
                softenedLayer.copy(paintedMask = requireNotNull(softenedLayer.paintedMask).copy(enabled = false))
            ))
            val disabledArtwork = ProRaster.renderBoundSources(context, disabled, 64, 64, preview = true)
            try { alphas(disabledArtwork, 30 to 255, 31 to 128, 32 to 255, 33 to 0, 34 to 255) }
            finally { disabledArtwork.recycle() }
            val disabledMaskView = ProRaster.renderBoundSources(context, disabled, 64, 64, preview = true,
                inspection = ProRaster.MaskInspection(requireNotNull(softenedLayer.layerId), overlay = false))
            try {
                assertEquals(Color.rgb(40, 40, 40), disabledMaskView.getPixel(30, 32))
                assertEquals(Color.rgb(191, 191, 191), disabledMaskView.getPixel(31, 32))
                assertEquals(Color.rgb(64, 64, 64), disabledMaskView.getPixel(32, 32))
                assertEquals(Color.BLACK, disabledMaskView.getPixel(33, 32))
            } finally { disabledMaskView.recycle() }

            assertTrue(ProStore.save(context, name, softened))
            val reopened = requireNotNull(ProStore.loadNamed(context, name)).content.document
            val reopenedMask = requireNotNull(reopened.layers.single().paintedMask)
            assertEquals(feather, reopenedMask.colorRangeRefinement)
            assertEquals(mask.coverage, reopenedMask.coverage)
            assertArrayEquals(bits, requireNotNull(reopenedMask.colorRange).copyCoverage())
            assertEquals(namedRanges, reopened.savedColorRanges)
            assertEquals(originalWire, ProStore.encode(reopened.copy(layers = listOf(
                reopened.layers.single().copy(paintedMask = reopenedMask.copy(colorRangeRefinement = null))
            ))))
            val png = ProRaster.renderOutput(context, reopened, size, preview = false)
            try {
                val bytes = ByteArrayOutputStream().use {
                    check(png.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try { alphas(decoded, 28 to 255, 30 to 40, 31 to 96, 32 to 64, 33 to 0, 34 to 0) }
                finally { decoded.recycle() }
            } finally { png.recycle() }

            val grow = document(ProColorRangeRefinement(ProColorRangeRefinementOperation.GROW, 3))
            val grown = ProRaster.renderOutput(context, grow, size, preview = false)
            try { alphas(grown, 30 to 40, 31 to 128, 32 to 255, 33 to 0, 34 to 255, 35 to 0) }
            finally { grown.recycle() }
            assertArrayEquals(original, originalBytes())
        } finally {
            ProStore.delete(context, name)
            resolver.delete(uri, null, null)
        }
    }
}
