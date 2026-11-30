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
        val result = ProGroupTileCompositor.composite(tree, output,
            style = { ProTileStyle(opacity = if (it == group) .5f else 1f) }) { id, tile ->
            if (id == red) tile.set(0, 1f, 0f, 0f, .5f)
            else tile.set(0, 0f, 1f, 0f, .5f)
        }
        assertArrayEquals(floatArrayOf(.125f, .25f, .625f, 1f), result.premultiplied(0), .000001f)
    }

    @Test fun clippingUsesBaseContributionWithoutChangingUncoveredPixels() {
        val upper = id(4)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(red), ProLayerNode.Layer(upper, clippingBase = red)))
        val output = ProCompositeTile(2, 1)
        val result = ProGroupTileCompositor.composite(tree, output, style = { ProTileStyle() }) { id, tile ->
            if (id == red) tile.set(0, 1f, 0f, 0f, .5f)
            else for (i in 0..1) tile.set(i, 0f, 0f, 1f, .75f)
        }
        assertArrayEquals(floatArrayOf(.125f, 0f, .375f, .5f), result.premultiplied(0), .000001f)
        assertArrayEquals(FloatArray(4), result.premultiplied(1), .000001f)
    }

    @Test fun consecutiveClipsShareGroupCoverageWithIndependentBlendsAndOpacity() {
        val blue = id(4)
        val tree = ProLayerTree(listOf(
            ProLayerNode.Group(group, "Half", listOf(ProLayerNode.Layer(red)), opacity = .5f),
            ProLayerNode.Layer(green, clippingBase = group),
            ProLayerNode.Layer(blue, clippingBase = group)
        ))
        val result = ProGroupTileCompositor.composite(tree, ProCompositeTile(1, 1),
            style = { if (it == blue) ProTileStyle(blend = ProTileBlend.MULTIPLY) else ProTileStyle() }
        ) { id, tile ->
            when (id) {
                red -> tile.set(0, .8f, .4f, 0f, .5f)
                green -> tile.set(0, 0f, 1f, 1f, .5f)
                blue -> tile.set(0, 1f, 1f, .2f, .5f)
            }
        }
        // Straight base RGB (.8,.4,0) -> (.4,.7,.5) -> (.4,.7,.3); final alpha .25.
        assertArrayEquals(floatArrayOf(.1f, .175f, .075f, .25f), result.premultiplied(0), .000001f)
    }

    @Test fun groupMaskGatesTheCompositeOnceAndSupportsLinearHighlights() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Soft edge", listOf(ProLayerNode.Layer(red)))))
        val output = ProCompositeTile(3, 1)
        val result = ProGroupTileCompositor.composite(tree, output, style = {
            if (it == group) ProTileStyle(opacity = .5f, coverage = floatArrayOf(0f, .5f, 1f))
            else ProTileStyle()
        }) { _, tile ->
            for (i in 0..2) tile.set(i, 2f, -.5f, 0f, .8f)
        }
        assertArrayEquals(FloatArray(4), result.premultiplied(0), .000001f)
        assertArrayEquals(floatArrayOf(.4f, -.1f, 0f, .2f), result.premultiplied(1), .000001f)
        assertArrayEquals(floatArrayOf(.8f, -.2f, 0f, .4f), result.premultiplied(2), .000001f)
    }

    @Test fun multiplyReadsOnlyTheBackdropInTheCurrentIsolationGroup() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Isolated", listOf(ProLayerNode.Layer(red)))))
        val output = ProCompositeTile(1, 1).apply { set(0, 0f, 0f, 1f, 1f) }
        val result = ProGroupTileCompositor.composite(tree, output, style = {
            ProTileStyle(blend = if (it == red) ProTileBlend.MULTIPLY else ProTileBlend.NORMAL)
        }) { _, tile -> tile.set(0, 1f, 0f, 0f, .5f) }
        assertArrayEquals(floatArrayOf(.5f, 0f, .5f, 1f), result.premultiplied(0), .000001f)
    }

    @Test fun aFailedLaterContributionCannotPublishAPartiallyChangedBackdrop() {
        assertThrows(IllegalArgumentException::class.java) { ProCompositeTile(129, 1) }
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(red), ProLayerNode.Layer(green)))
        val output = ProCompositeTile(1, 1).apply { set(0, 0f, 0f, 1f, 1f) }
        assertThrows(InterruptedException::class.java) {
            ProGroupTileCompositor.composite(tree, output, style = { ProTileStyle() }) { id, tile ->
                if (id == green) throw InterruptedException()
                tile.set(0, 1f, 0f, 0f, 1f)
            }
        }
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), output.premultiplied(0), .000001f)
    }

    @Test fun passThroughMultiplyUsesLiveBackdropAndInterpolatesItsChangeOnce() {
        val tree = ProLayerTree(listOf(ProLayerNode.Group(group, "Pass-through",
            listOf(ProLayerNode.Layer(red)), opacity = .6f, compositing = ProGroupCompositing.PASS_THROUGH)))
        val backdrop = ProCompositeTile(3, 1).apply {
            for (i in 0..2) set(i, .2f, .6f, .8f, .5f)
        }
        val output = ProGroupTileCompositor.composite(tree, backdrop, style = { node ->
            if (node == group) ProTileStyle(coverage = floatArrayOf(0f, .5f, 1f))
            else ProTileStyle(blend = ProTileBlend.MULTIPLY)
        }) { _, tile ->
            for (i in 0..2) tile.set(i, .8f, .3f, .25f, .5f)
        }
        // A .5-alpha Multiply child over this .5-alpha backdrop gives (.29,.27,.3125,.75)
        // in premultiplied linear units. Group weights 0/.3/.6 mix only the backdrop change.
        assertArrayEquals(floatArrayOf(.1f, .3f, .4f, .5f), output.premultiplied(0), .000001f)
        assertArrayEquals(floatArrayOf(.157f, .291f, .37375f, .575f), output.premultiplied(1), .000001f)
        assertArrayEquals(floatArrayOf(.214f, .282f, .3475f, .65f), output.premultiplied(2), .000001f)
        assertArrayEquals(floatArrayOf(.1f, .3f, .4f, .5f), backdrop.premultiplied(2), .000001f)
    }

    @Test fun nestedPassThroughWithNoOuterMaskKeepsTheRealBackdropAndCancellationKeepsInput() {
        val innerId = id(6)
        val inner = ProLayerNode.Group(innerId, "Inner", listOf(ProLayerNode.Layer(red)), opacity = .5f,
            compositing = ProGroupCompositing.PASS_THROUGH)
        val groupNode = ProLayerNode.Group(group, "Outer", listOf(inner, ProLayerNode.Layer(green)),
            compositing = ProGroupCompositing.PASS_THROUGH)
        val tree = ProLayerTree(listOf(groupNode))
        val backdrop = ProCompositeTile(1, 1).apply { set(0, 0f, 1f, 1f, 1f) }
        val styles: (String) -> ProTileStyle = {
            ProTileStyle(blend = if (it == red) ProTileBlend.MULTIPLY else ProTileBlend.NORMAL)
        }
        val output = ProGroupTileCompositor.composite(tree, backdrop, styles) { id, tile ->
            if (id == red) tile.set(0, 1f, 0f, 1f, 1f)
            else tile.set(0, .5f, 0f, 0f, .5f)
        }
        assertArrayEquals(floatArrayOf(.25f, .25f, .5f, 1f), output.premultiplied(0), .000001f)
        assertThrows(InterruptedException::class.java) {
            ProGroupTileCompositor.composite(tree, backdrop, styles) { id, tile ->
                if (id == green) throw InterruptedException()
                tile.set(0, 1f, 0f, 1f, 1f)
            }
        }
        assertArrayEquals(floatArrayOf(0f, 1f, 1f, 1f), backdrop.premultiplied(0), .000001f)
    }

    @Test fun hiddenGroupsSkipEveryChildAndTheWholeClippingRunWithoutAffectingBackdrop() {
        val pass = id(4)
        val clipped = id(5)
        val otherClip = id(6)
        val neighbor = id(7)
        val tree = ProLayerTree(listOf(
            ProLayerNode.Group(pass, "Hidden pass through", listOf(ProLayerNode.Layer(red)),
                compositing = ProGroupCompositing.PASS_THROUGH, visible = false),
            ProLayerNode.Group(group, "Hidden isolated", listOf(ProLayerNode.Layer(green)), visible = false),
            ProLayerNode.Layer(clipped, clippingBase = group), ProLayerNode.Layer(otherClip, clippingBase = group),
            ProLayerNode.Layer(neighbor)
        ))
        val painted = mutableListOf<String>()
        val backdrop = ProCompositeTile(2, 1).apply {
            set(0, 1f, 0f, 1f, 1f)
            set(1, 0f, 1f, 0f, .5f)
        }
        val result = ProGroupTileCompositor.composite(tree, backdrop, style = { ProTileStyle() }) { id, tile ->
            painted += id
            tile.set(0, 1f, 1f, 0f, 1f)
        }
        org.junit.Assert.assertEquals(listOf(neighbor), painted)
        assertArrayEquals(floatArrayOf(1f, 1f, 0f, 1f), result.premultiplied(0), 0f)
        assertArrayEquals(floatArrayOf(0f, .5f, 0f, .5f), result.premultiplied(1), 0f)
        assertArrayEquals(floatArrayOf(1f, 0f, 1f, 1f), backdrop.premultiplied(0), 0f)
    }

    private fun id(value: Int) = "00000000-0000-0000-0000-" + value.toString().padStart(12, '0')
}
