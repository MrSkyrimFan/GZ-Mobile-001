package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.withLayerTree
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProGroupRasterTest {
    @Test fun groupedOverlapReceivesOpacityOnceBeforeMeetingItsBackdrop() {
        val layers = listOf(layer(1), layer(2, opacity = .5f), layer(3, opacity = .5f))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)),
            ProLayerNode.Group(id(4), "Group", listOf(
                ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))
            ), opacity = .5f)))
        val output = render(document(layers).withLayerTree(tree)) { photo, _, _ ->
            when (photo.layerId) {
                id(1) -> Color.BLUE
                id(2) -> Color.RED
                else -> Color.GREEN
            }
        }
        try {
            val sample = output.getPixel(16, 16)
            assertChannel(255, Color.alpha(sample))
            // The red/green group contributes (.125, .25, 0), and blue is attenuated to .625.
            assertChannel(32, Color.red(sample))
            assertChannel(64, Color.green(sample))
            assertChannel(159, Color.blue(sample))
        } finally { output.recycle() }
    }

    @Test fun clippingUsesOwnedBaseAlphaAndNeverPaintsOutsideTheBase() {
        val layers = listOf(layer(1), layer(2, opacity = .75f))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2), clippingBase = id(1))))
        val output = render(document(layers).withLayerTree(tree)) { photo, x, _ ->
            if (photo.layerId == id(2)) Color.BLUE
            else if (x < 16) Color.argb(128, 255, 0, 0) else Color.TRANSPARENT
        }
        try {
            val covered = output.getPixel(9, 16)
            assertChannel(176, Color.alpha(covered))
            // Red premultiplied 80, blue premultiplied 96, alpha 176.
            assertChannel(116, Color.red(covered))
            assertChannel(139, Color.blue(covered))
            assertEquals(Color.TRANSPARENT, output.getPixel(24, 16))
        } finally { output.recycle() }
    }

    @Test fun aTransparentBaseCannotInheritAnotherGroupsCoverage() {
        val layers = listOf(layer(1), layer(2))
        val tree = ProLayerTree(listOf(ProLayerNode.Group(id(3), "Half opaque",
            listOf(ProLayerNode.Layer(id(1))), opacity = .5f),
            ProLayerNode.Layer(id(2), clippingBase = id(3))))
        val output = render(document(layers).withLayerTree(tree)) { photo, _, y ->
            if (photo.layerId == id(1)) {
                if (y < 16) Color.RED else Color.TRANSPARENT
            } else Color.GREEN
        }
        try {
            assertChannel(192, Color.alpha(output.getPixel(16, 8)))
            assertEquals(Color.TRANSPARENT, output.getPixel(16, 24))
        } finally { output.recycle() }
    }

    private fun render(document: ProDocument, sample: (ProLayer, Int, Int) -> Int): Bitmap =
        ProRaster.renderWithLoader(document, 32, 32, preview = true) { layer, _, _ ->
            Bitmap.createBitmap(IntArray(32 * 32) { sample(layer, it % 32, it / 32) },
                32, 32, Bitmap.Config.ARGB_8888)
        }

    private fun document(layers: List<ProLayer>) =
        ProDocument(layers = layers, background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(32, 32))

    private fun layer(index: Int, opacity: Float = 1f) =
        ProLayer("content://fixture/" + index, name = "Picture " + index,
            opacity = opacity, sourceSize = ProPixelSize(32, 32), layerId = id(index))

    private fun assertChannel(expected: Int, actual: Int) {
        assertTrue("Expected channel $expected, got $actual", abs(expected - actual) <= 2)
    }

    private fun id(index: Int) = "00000000-0000-0000-0000-" + index.toString().padStart(12, '0')
}
