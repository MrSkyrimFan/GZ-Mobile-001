package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProGroupScratchBudgetTest {
    @Test fun inactiveClipsAndGroupsPermitNativePngWhileASecondLiveScratchStillExceedsTheCap() {
        val document = scene()
        val bytesPerCanvas = LARGE.pixelCount * 4
        assertTrue(bytesPerCanvas < 32L * 1024 * 1024)
        assertTrue(2 * bytesPerCanvas > 32L * 1024 * 1024)

        val load = LayerInputs()
        val nativeBefore = Debug.getNativeHeapAllocatedSize()
        val start = SystemClock.elapsedRealtime()
        val preview = render(document, LARGE, preview = true, events = load)
        val previewMs = SystemClock.elapsedRealtime() - start
        val nativeAfterPreview = Debug.getNativeHeapAllocatedSize()
        val previewPixel = try {
            assertEquals(LARGE.width, preview.width)
            assertEquals(LARGE.height, preview.height)
            assertEquals(0, preview.getPixel(5, 5))
            preview.getPixel(LARGE.width / 2, LARGE.height / 2).also { sample ->
                assertRgba(GREEN, sample)
            }
        } finally {
            preview.recycle()
        }
        assertEquals(listOf(id(1)), load.acquiredIds)
        assertTrue(load.bitmaps.all { it.isRecycled })

        val export = LayerInputs()
        val exportStart = SystemClock.elapsedRealtime()
        val rendered = render(document, LARGE, preview = false, events = export)
        val exportMs = SystemClock.elapsedRealtime() - exportStart
        val outputBytes = rendered.allocationByteCount
        val png = try {
            assertEquals(previewPixel, rendered.getPixel(LARGE.width / 2, LARGE.height / 2))
            ByteArrayOutputStream().use { encoded ->
                check(rendered.compress(Bitmap.CompressFormat.PNG, 100, encoded))
                encoded.toByteArray()
            }
        } finally {
            rendered.recycle()
        }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            assertEquals(LARGE.width, decoded.width)
            assertEquals(LARGE.height, decoded.height)
            assertEquals(0, decoded.getPixel(5, 5))
            assertRgba(GREEN, decoded.getPixel(decoded.width / 2, decoded.height / 2))
        } finally {
            decoded.recycle()
        }
        assertEquals(listOf(id(1)), export.acquiredIds)
        assertTrue(export.bitmaps.all { it.isRecycled })
        Log.i("GZProScratchProof", "artboard=${LARGE.width}x${LARGE.height} outputBytes=$outputBytes " +
            "canvasBytes=$bytesPerCanvas previewMs=$previewMs finalMs=$exportMs pngBytes=${png.size} " +
            "nativeBefore=$nativeBefore nativeAfterPreview=$nativeAfterPreview loads=1/1")

        val liveClip = document.copy(layers = document.layers.map { layer ->
            if (layer.layerId == id(2)) layer.copy(visible = true) else layer
        })
        for (opacity in listOf(1f, .001f)) {
            val requested = liveClip.copy(layers = liveClip.layers.map { layer ->
                if (layer.layerId == id(2)) layer.copy(opacity = opacity) else layer
            })
            val rejected = LayerInputs()
            val failure = assertThrows(IllegalArgumentException::class.java) {
                render(requested, LARGE, preview = false, events = rejected).recycle()
            }
            assertEquals("This group composition exceeds the current rendering budget.", failure.message)
            assertTrue(rejected.acquiredIds.isEmpty())
            assertTrue(rejected.bitmaps.isEmpty())
        }

        val smaller = ProPixelSize(1200, 720)
        val admitted = LayerInputs()
        val activeOutput = render(liveClip, smaller, preview = false, events = admitted)
        try {
            assertRgba(Color.argb(128, 0, 0, 255),
                activeOutput.getPixel(smaller.width / 2, smaller.height / 2))
            assertEquals(0, activeOutput.getPixel(5, 5))
        } finally {
            activeOutput.recycle()
        }
        assertEquals(listOf(id(1), id(2)), admitted.acquiredIds)
        assertTrue(admitted.bitmaps.all { it.isRecycled })
    }

    private fun scene(): ProDocument {
        fun photo(i: Int, opacity: Float = 1f, visible: Boolean = true) = ProLayer(
            uri = "content://scratch-reference/photo/$i", layerId = id(i), opacity = opacity,
            visible = visible, scale = .5f, sourceSize = SOURCE
        )
        fun leaf(i: Int, clip: Int? = null) = ProLayerNode.Layer(id(i), clippingBase = clip?.let(::id))
        val eligible = ProLayerNode.Group(id(10), "Visible contribution", listOf(leaf(1)))
        val nested = ProLayerNode.Group(id(12), "Nested isolation", listOf(leaf(4)))
        val zeroGroup = ProLayerNode.Group(id(11), "Zero opacity", listOf(nested, leaf(5, 12)), opacity = 0f)
        val hiddenGroup = ProLayerNode.Group(id(13), "Hidden group", listOf(leaf(6)), visible = false)
        val tree = ProLayerTree(listOf(
            eligible, leaf(2, 10), leaf(3, 10), zeroGroup, hiddenGroup, leaf(7, 13), leaf(8), leaf(9, 8)
        ))
        return ProDocument(layers = listOf(
            photo(1), photo(2, visible = false), photo(3, opacity = 0f), photo(4), photo(5),
            photo(6), photo(7), photo(8, opacity = 0f), photo(9)
        ), background = ProBackground.TRANSPARENT, layerTree = tree, canvasSize = LARGE)
    }

    private fun render(document: ProDocument, size: ProPixelSize, preview: Boolean, events: LayerInputs): Bitmap =
        ProRaster.renderWithLoader(document, size.width, size.height, preview) { layer, _, _ ->
            events.load(layer)
        }

    private class LayerInputs {
        val acquiredIds = mutableListOf<String>()
        val bitmaps = mutableListOf<Bitmap>()

        fun load(layer: ProLayer): Bitmap {
            val layerId = requireNotNull(layer.layerId)
            acquiredIds += layerId
            return Bitmap.createBitmap(SOURCE.width, SOURCE.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(if (layerId == id(1)) GREEN else Color.BLUE)
                bitmaps += bitmap
            }
        }
    }

    private fun assertRgba(expected: Int, actual: Int) {
        assertEquals(Color.alpha(expected), Color.alpha(actual))
        assertTrue("Expected red ${Color.red(expected)}, got ${Color.red(actual)}",
            abs(Color.red(expected) - Color.red(actual)) <= 1)
        assertTrue("Expected green ${Color.green(expected)}, got ${Color.green(actual)}",
            abs(Color.green(expected) - Color.green(actual)) <= 1)
        assertTrue("Expected blue ${Color.blue(expected)}, got ${Color.blue(actual)}",
            abs(Color.blue(expected) - Color.blue(actual)) <= 1)
    }

    private companion object {
        val LARGE = ProPixelSize(3000, 1800)
        val SOURCE = ProPixelSize(64, 64)
        val GREEN = Color.argb(128, 16, 200, 32)

        fun id(value: Int): String =
            "d0390000-0000-4000-8000-" + value.toString().padStart(12, '0')
    }
}
