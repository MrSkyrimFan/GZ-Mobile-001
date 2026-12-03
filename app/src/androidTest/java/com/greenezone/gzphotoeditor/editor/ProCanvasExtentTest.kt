package com.greenezone.gzphotoeditor.editor

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProCanvasExtentTest {
    private val originalSize = ProPixelSize(64, 64)
    private val budget = 10_000_000L

    @Test
    fun extentChangesOnlyCurrentBoundsAndKeepsOriginalLayerAndCanvasCustody() {
        val original = composition()
        for (size in listOf(ProPixelSize(96, 80), ProPixelSize(56, 54))) {
            val changed = (ProCanvasExtent.resizePhotos(original, size, budget) as ProCanvasExtentChange.Changed).document
            assertEquals(size, changed.canvasSize)
            assertSame(original.sourceCanvasSetup, changed.sourceCanvasSetup)
            assertEquals(ProBackground.TRANSPARENT, changed.background)
            for ((index, current) in changed.layers.withIndex()) {
                val previous = original.layers[index]
                assertSame(previous.sourcePlacement, current.sourcePlacement)
                assertEquals(previous, current.copy(x = previous.x, y = previous.y, scale = previous.scale))
            }
            val primary = ProMath.bounds(changed.layers[0], size.width, size.height)
            assertBounds(primary, 0f, 8f, 48f, 56f)
            val neighbor = ProMath.bounds(changed.layers[1], size.width, size.height)
            assertBounds(neighbor, 48f, 44f, 60f, 52f)
            assertEquals(90f, changed.layers.last().rotationDegrees)
            val reset = requireNotNull(ProImageGeometry.reset(changed))
            assertEquals(originalSize, reset.canvasSize)
            assertEquals(original.layers.map { it.sourcePlacement }, reset.layers.map { it.sourcePlacement })
            assertEquals(original.layers.map { it.layerId }, reset.layers.map { it.layerId })
            assertEquals(original.layers.map { it.uri }, reset.layers.map { it.uri })
            assertEquals(0f, reset.layers.last().rotationDegrees)
        }
    }

    @Test
    fun rejectsEveryLayerWhenAnExtentLeavesAnyOwnerOrSourceSamplingUnsupported() {
        val document = composition()
        assertSame(ProCanvasExtentChange.Unchanged, ProCanvasExtent.resizePhotos(document, originalSize, budget))
        val clipped = ProCanvasExtent.resizePhotos(document, ProPixelSize(40, 64), budget) as ProCanvasExtentChange.Declined
        assertTrue(clipped.reason.contains("Neighbor"))
        assertEquals(ProPixelSize(64, 64), document.canvasSize)
        assertBounds(ProMath.bounds(document.layers[0], 64, 64), 0f, 8f, 48f, 56f)
        val exceeded = ProCanvasExtent.resizePhotos(document, ProPixelSize(96, 80), 5_000L) as ProCanvasExtentChange.Declined
        assertTrue(exceeded.reason.contains("full-size export"))
        val largerSource = document.copy(layers = listOf(document.layers[0].copy(sourceSize = ProPixelSize(2048, 2048))))
        val sampled = ProCanvasExtent.resizePhotos(largerSource, ProPixelSize(200, 64), budget) as ProCanvasExtentChange.Declined
        assertTrue(sampled.reason.contains("sampled at a different size"))

        val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000077", "Group",
            document.layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) })
        val grouped = document.copy(layerTree = ProLayerTree(listOf(group)))
        val hidden = grouped.copy(layerTree = ProLayerTree(listOf(group.copy(visible = false))))
        val passThroughFade = grouped.copy(layerTree = ProLayerTree(listOf(group.copy(
            opacity = .5f, compositing = ProGroupCompositing.PASS_THROUGH))))
        val zero = grouped.copy(layerTree = ProLayerTree(listOf(group.copy(opacity = .001f))))
        for (unsupported in listOf(hidden, passThroughFade, zero)) {
            val downsampled = ProImageSize.downsample(unsupported, ProPixelSize(16, 16), budget)
            assertTrue(downsampled is ProCanvasExtentChange.Declined)
            assertTrue((downsampled as ProCanvasExtentChange.Declined).reason.contains("visible groups"))
            assertEquals(originalSize, unsupported.canvasSize)
        }
        checkImageSizeContributors()
        val mask = ProGroupMask("8e200000-0000-4000-8000-000000000078", group.id, originalSize)
        val masked = document.copy(layerTree = ProLayerTree(listOf(group.copy(mask = mask))))
        assertFalse(ProCanvasExtent.supportsPhotos(masked))
        assertTrue(ProCanvasExtent.resizePhotos(masked, ProPixelSize(96, 80), budget) is ProCanvasExtentChange.Declined)
        assertTrue(ProImageSize.downsample(masked, ProPixelSize(16, 16), budget) is ProCanvasExtentChange.Declined)

        val largeCanvas = ProPixelSize(2_048, 2_048)
        val largerGroup = group.copy(children = listOf(ProLayerNode.Layer(requireNotNull(document.layers[0].layerId))))
        val original = ProDocument(canvasSize = largeCanvas, background = ProBackground.TRANSPARENT)
        val rotated = document.layers.first().copy(rotationDegrees = 90f)
        val costly = original.copy(layers = listOf(rotated), sourceCanvasSetup = ProCanvasSetup.from(original),
            layerTree = ProLayerTree(listOf(largerGroup)))
        assertTrue(ProRaster.supportsGroupComposition(costly, largeCanvas))
        val oversized = ProCanvasExtent.resizePhotos(costly, ProPixelSize(3_000, 3_000), budget)
        assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."), oversized)
        assertEquals(largeCanvas, costly.canvasSize)
    }

    private fun checkImageSizeContributors() {
        val size = ProPixelSize(256, 256)
        val next = ProPixelSize(128, 128)
        val big = ProImageGeometry.recordImport(ProLayer("content://fixture/reducing").withNewLayerId(), size)
        val small = ProImageGeometry.recordImport(
            ProLayer("content://fixture/native", x = .875f, y = .875f, scale = .125f).withNewLayerId(), ProPixelSize(16, 16))
        val outerId = "8e200000-0000-4000-8000-000000000080"
        val innerId = "8e200000-0000-4000-8000-000000000081"
        fun composition(photo: ProLayer, innerOpacity: Float, outerOpacity: Float): ProDocument {
            val inner = ProLayerNode.Group(innerId, "Inner", listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))),
                opacity = innerOpacity)
            val outer = ProLayerNode.Group(outerId, "Outer", listOf(inner), opacity = outerOpacity)
            val base = ProDocument(layers = listOf(photo, small), canvasSize = size,
                layerTree = ProLayerTree(listOf(outer, ProLayerNode.Layer(requireNotNull(small.layerId)))))
            return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        }
        // The small sibling is visible and always decodes at 16 × 16. Only the large photo can witness resampling.
        for (silent in listOf(composition(big.copy(visible = false), .5f, .5f),
                composition(big.copy(opacity = .001f), .5f, .5f),
                composition(big.copy(opacity = 4f / 255), .25f, .1f))) {
            assertFalse(ProImageSize.canDownsample(silent, budget))
            val refusal = ProImageSize.downsample(silent, next, budget) as ProCanvasExtentChange.Declined
            assertTrue(refusal.reason.contains("reduces sampling"))
        }
        val visible = composition(big.copy(opacity = .25f), .25f, .5f)
        assertTrue(ProImageSize.canDownsample(visible, budget))
        assertEquals(visible.copy(canvasSize = next),
            (ProImageSize.downsample(visible, next, budget) as ProCanvasExtentChange.Changed).document)
        assertTrue(ProImageSize.downsample(visible, next, 10_000L) is ProCanvasExtentChange.Declined)

        val roots = requireNotNull(visible.layerTree).roots
        val outer = roots.first() as ProLayerNode.Group
        val sibling = roots.last() as ProLayerNode.Layer
        fun withNodes(group: ProLayerNode.Group, leaf: ProLayerNode.Layer = sibling) =
            visible.copy(layerTree = ProLayerTree(listOf(group, leaf)))
        assertTrue(ProImageSize.canDownsample(withNodes(outer.copy(opacity = 1f,
            compositing = ProGroupCompositing.PASS_THROUGH)), budget))
        assertFalse(ProImageSize.canDownsample(withNodes(outer, sibling.copy(clippingBase = outer.id)), budget))
        val effect = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, outer.id), listOf(
            ProEffectInstance("8e200000-0000-4000-8000-000000000082", ProPixelEffect.INVERT)))
        assertFalse(ProImageSize.canDownsample(withNodes(outer.copy(effectStack = effect)), budget))

        val largeSize = ProPixelSize(4096, 4096)
        val large = ProImageGeometry.recordImport(ProLayer("content://fixture/large").withNewLayerId(), largeSize)
        var nodes: List<ProLayerNode> = listOf(ProLayerNode.Layer(requireNotNull(large.layerId)))
        for (id in listOf(outerId, innerId, "8e200000-0000-4000-8000-000000000083")) {
            nodes = listOf(ProLayerNode.Group(id, "Faded", nodes, opacity = .5f))
        }
        val base = ProDocument(layers = listOf(large), canvasSize = largeSize, layerTree = ProLayerTree(nodes))
        val costly = base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        assertEquals(ProCanvasExtentChange.Declined("These dimensions exceed the group rendering budget."),
            ProImageSize.downsample(costly, ProPixelSize(2048, 2048), largeSize.pixelCount))
    }

    private fun composition(): ProDocument {
        val base = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = originalSize)
        val first = ProImageGeometry.recordImport(ProLayer("content://fixture/main", name = "Main", x = .375f,
            scale = .75f, layerId = "8e200000-0000-4000-8000-000000000001"), originalSize)
        val neighbor = ProImageGeometry.recordImport(ProLayer("content://fixture/neighbor", name = "Neighbor",
            x = .84375f, y = .75f, scale = .1875f, rotationDegrees = 90f,
            layerId = "8e200000-0000-4000-8000-000000000002"), ProPixelSize(12, 8))
        return base.copy(layers = listOf(first, neighbor), sourceCanvasSetup = ProCanvasSetup.from(base))
    }

    private fun assertBounds(actual: ProRect, left: Float, top: Float, right: Float, bottom: Float) {
        assertEquals(left, actual.left, .0001f)
        assertEquals(top, actual.top, .0001f)
        assertEquals(right, actual.right, .0001f)
        assertEquals(bottom, actual.bottom, .0001f)
    }
}
