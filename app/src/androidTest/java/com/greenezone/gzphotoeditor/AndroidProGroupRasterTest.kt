package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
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
            assertChannel(128, Color.alpha(covered))
            // The clip changes color inside the unchanged 50% base coverage.
            assertChannel(64, Color.red(covered))
            assertChannel(191, Color.blue(covered))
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
            assertChannel(128, Color.alpha(output.getPixel(16, 8)))
            assertChannel(255, Color.green(output.getPixel(16, 8)))
            assertEquals(Color.TRANSPARENT, output.getPixel(16, 24))
        } finally { output.recycle() }
    }

    @Test fun aClippingRunUsesEachLayerBlendWithinTheUnchangedBaseOnEveryBand() {
        val layers = listOf(layer(1), layer(2, opacity = .5f), layer(3, opacity = .5f).copy(
            blend = com.greenezone.gzphotoeditor.editor.ProBlend.MULTIPLY))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)),
            ProLayerNode.Layer(id(2), clippingBase = id(1)), ProLayerNode.Layer(id(3), clippingBase = id(1))))
        val width = 128
        val height = 288
        val size = ProPixelSize(width, height)
        val scaled = layers.map { it.copy(sourceSize = size, aspect = size.aspect) }
        val output = ProRaster.renderWithLoader(document(scaled).copy(canvasSize = size).withLayerTree(tree),
            width, height, preview = true) { photo, _, _ ->
            Bitmap.createBitmap(IntArray(width * height) { pixel ->
                when (photo.layerId) {
                    id(1) -> if (pixel % width < 64) Color.argb(128, 204, 102, 0) else Color.TRANSPARENT
                    id(2) -> Color.CYAN
                    else -> Color.rgb(255, 255, 51)
                }
            }, width, height, Bitmap.Config.ARGB_8888)
        }
        try {
            for (y in 0 until height) {
                val sample = output.getPixel(35, y)
                assertChannel(128, Color.alpha(sample))
                assertChannel(102, Color.red(sample))
                assertChannel(179, Color.green(sample))
                assertChannel(77, Color.blue(sample))
                assertEquals(Color.TRANSPARENT, output.getPixel(96, y))
            }
        } finally { output.recycle() }
    }

    @Test fun unavailableInvisibleGroupAndClipMediaCannotBlockVisibleSiblings() {
        val hidden = layer(1)
        val invisibleBase = layer(2).copy(visible = false)
        val invisibleClip = layer(3)
        val visible = layer(4)
        val tree = ProLayerTree(listOf(
            ProLayerNode.Group(id(5), "Hidden", listOf(ProLayerNode.Layer(id(1))), opacity = 0f),
            ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3), clippingBase = id(2)),
            ProLayerNode.Layer(id(4))
        ))
        val output = render(document(listOf(hidden, invisibleBase, invisibleClip, visible)).withLayerTree(tree)) {
            photo, _, _ ->
            check(photo.layerId == id(4)) { "An invisible source must not be decoded." }
            Color.BLUE
        }
        try {
            assertEquals(Color.BLUE, output.getPixel(16, 16))
        } finally { output.recycle() }
    }

    @Test fun isolatedGroupBevelUsesChildAlphaAcrossBothSidesOfATileSeamAndKeepsMaskCoverage() {
        val width = 1024
        val height = 256
        val size = ProPixelSize(width, height)
        val child = layer(1).copy(aspect = size.aspect, sourceSize = size)
        val groupId = id(10)
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val bevel = ProEffectInstance(id(11), ProPixelEffect.NONE, amount = 0f, groupInsetBevel = true)
        val invert = ProEffectInstance(id(12), ProPixelEffect.INVERT)
        val mask = ProGroupMask(id(13), groupId, size,
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, 0.0, .75, 1.0)))))
        val group = ProLayerNode.Group(groupId, "Tile seam", listOf(ProLayerNode.Layer(id(1))), mask = mask)
        val document = ProDocument(listOf(child), background = ProBackground.TRANSPARENT, canvasSize = size)
        val source = IntArray(width * height) { pixel ->
            val x = pixel % width
            val y = pixel / width
            val edge = if (y < height / 2) 511 else 512
            when {
                x < edge -> Color.TRANSPARENT
                x in 600..650 -> Color.argb(128, 64, 64, 64)
                else -> Color.rgb(64, 64, 64)
            }
        }
        val cases = listOf(
            Triple(listOf(bevel, invert), 124, 191),
            Triple(listOf(invert, bevel), 213, 191),
            Triple(listOf(bevel.copy(amount = 1f), invert), 124, 141)
        )
        for ((effects, expected, nextPixel) in cases) {
            val tree = ProLayerTree(listOf(group.copy(effectStack = ProEffectStack(owner, effects))))
            val rendered = ProRaster.renderWithLoader(document.withLayerTree(tree), width, height, preview = false) { _, _, _ ->
                Bitmap.createBitmap(source, width, height, Bitmap.Config.ARGB_8888)
            }
            try {
                val shade = Color.rgb(expected, expected, expected)
                // At both edges the light taps see full alpha and the opposite taps see none.
                assertEquals(shade, rendered.getPixel(511, 64))
                assertEquals(shade, rendered.getPixel(512, 192))
                assertEquals(Color.TRANSPARENT, rendered.getPixel(510, 64))
                assertEquals(Color.TRANSPARENT, rendered.getPixel(511, 192))
                // Three of four opposite taps reach transparency at radius 3, while none do at radius 1.
                assertEquals(Color.rgb(nextPixel, nextPixel, nextPixel), rendered.getPixel(513, 192))
                assertEquals(Color.rgb(191, 191, 191), rendered.getPixel(580, 192))
                assertEquals(128, Color.alpha(rendered.getPixel(620, 192)))
                assertEquals(Color.TRANSPARENT, rendered.getPixel(900, 192))
            } finally { rendered.recycle() }
        }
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
