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
        val fading = grouped.copy(layerTree = ProLayerTree(listOf(group.copy(opacity = .5f))))
        for (unsupported in listOf(hidden, fading)) {
            val downsampled = ProImageSize.downsample(unsupported, ProPixelSize(16, 16), budget)
            assertTrue(downsampled is ProCanvasExtentChange.Declined)
            assertTrue((downsampled as ProCanvasExtentChange.Declined).reason.contains("visible, fully opaque groups"))
            assertEquals(originalSize, unsupported.canvasSize)
        }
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
