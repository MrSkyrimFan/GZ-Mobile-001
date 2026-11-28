package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProCompositeTileTest {
    private val red = id(1)
    private val green = id(2)
    private val group = id(3)

    @Test fun isolatesOverlappingChildrenBeforeApplyingGroupOpacity() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Subject",
            listOf(ProLayerNode.Layer(red), ProLayerNode.Layer(green)))))
        val output = ProCompositeTile(1, 1).apply { set(0, 0f, 0f, 1f, 1f) }
        ProGroupTileCompositor.composite(tree, output,
            style = { ProTileStyle(opacity = if (it == group) .5f else 1f) }) { id, tile ->
            if (id == red) tile.set(0, 1f, 0f, 0f, .5f)
            else tile.set(0, 0f, 1f, 0f, .5f)
        }
        assertArrayEquals(floatArrayOf(.125f, .25f, .625f, 1f), output.premultiplied(0), .000001f)
    }

    @Test fun clippingUsesBaseContributionWithoutChangingUncoveredPixels() {
        val upper = id(4)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(red), ProLayerNode.Layer(upper, clippingBase = red)))
        val output = ProCompositeTile(2, 1)
        ProGroupTileCompositor.composite(tree, output, style = { ProTileStyle() }) { id, tile ->
            if (id == red) tile.set(0, 1f, 0f, 0f, .5f)
            else for (i in 0..1) tile.set(i, 0f, 0f, 1f, .75f)
        }
        assertArrayEquals(floatArrayOf(.3125f, 0f, .375f, .6875f), output.premultiplied(0), .000001f)
        assertArrayEquals(FloatArray(4), output.premultiplied(1), .000001f)
    }

    @Test fun groupMaskGatesTheCompositeOnceAndSupportsLinearHighlights() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Soft edge", listOf(ProLayerNode.Layer(red)))))
        val output = ProCompositeTile(3, 1)
        ProGroupTileCompositor.composite(tree, output, style = {
            if (it == group) ProTileStyle(opacity = .5f, coverage = floatArrayOf(0f, .5f, 1f))
            else ProTileStyle()
        }) { _, tile ->
            for (i in 0..2) tile.set(i, 2f, -.5f, 0f, .8f)
        }
        assertArrayEquals(FloatArray(4), output.premultiplied(0), .000001f)
        assertArrayEquals(floatArrayOf(.4f, -.1f, 0f, .2f), output.premultiplied(1), .000001f)
        assertArrayEquals(floatArrayOf(.8f, -.2f, 0f, .4f), output.premultiplied(2), .000001f)
    }

    @Test fun multiplyReadsOnlyTheBackdropInTheCurrentIsolationGroup() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Isolated", listOf(ProLayerNode.Layer(red)))))
        val output = ProCompositeTile(1, 1).apply { set(0, 0f, 0f, 1f, 1f) }
        ProGroupTileCompositor.composite(tree, output, style = {
            ProTileStyle(blend = if (it == red) ProTileBlend.MULTIPLY else ProTileBlend.NORMAL)
        }) { _, tile -> tile.set(0, 1f, 0f, 0f, .5f) }
        assertArrayEquals(floatArrayOf(.5f, 0f, .5f, 1f), output.premultiplied(0), .000001f)
    }

    @Test fun tileLimitAndCancellationAreCheckedBeforeWorkIsPublished() {
        assertThrows(IllegalArgumentException::class.java) { ProCompositeTile(129, 1) }
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(red)))
        val output = ProCompositeTile(1, 1)
        assertThrows(InterruptedException::class.java) {
            ProGroupTileCompositor.composite(tree, output, style = { ProTileStyle() },
                checkActive = { throw InterruptedException() }) { _, tile -> tile.set(0, 1f, 0f, 0f, 1f) }
        }
        assertArrayEquals(FloatArray(4), output.premultiplied(0), .000001f)
    }

    private fun id(value: Int) = "00000000-0000-0000-0000-" + value.toString().padStart(12, '0')
}
