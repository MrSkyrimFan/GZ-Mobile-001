package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Color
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
        checkJointImageSizeContributors()
        checkExtentRejectsMaskSampleChange(document)
        val artboardMask = ProSelection(ProSelectionKind.RECTANGLE)
        val fixedLayer = document.layers.first().copy(mask = artboardMask)
        val fixed = document.copy(layers = listOf(fixedLayer) + document.layers.drop(1))
        assertFalse(ProCanvasExtent.supportsPhotos(fixed))
        assertTrue(ProCanvasExtent.resizePhotos(fixed, ProPixelSize(96, 80), budget) is ProCanvasExtentChange.Declined)

        val perspective = document.layers.first().copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .25))
        val projected = document.copy(layers = listOf(perspective))
        assertFalse(ProCanvasExtent.supportsPhotos(projected))
        assertTrue(ProCanvasExtent.resizePhotos(projected, ProPixelSize(96, 80), budget) is ProCanvasExtentChange.Declined)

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

    private fun checkExtentRejectsMaskSampleChange(document: ProDocument) {
        val photo = document.layers.first()
        val edge = 10.0625 / 64
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(edge, .25, .75, .75))))
        val mask = requireNotNull(ProCompoundMask.attach(selection, photo, 64, 64))
        val maskedPhoto = photo.copy(compoundMask = mask)
        val masked = document.copy(layers = listOf(maskedPhoto))
        val extent = ProPixelSize(84, 64)
        val roundedPose = maskedPhoto.copy(x = maskedPhoto.x * 64 / extent.width)
        fun coverage(layer: ProLayer, width: Int): Int {
            val projection = requireNotNull(mask.projectionFor(layer, width, 64))
            val pixel = ByteArray(1)
            selection.coverageSampler(projection)(ProSelectionTile(1, 1, 10, 32), pixel) {}
            return pixel.single().toInt() and 255
        }
        assertEquals(255, coverage(maskedPhoto, 64))
        assertEquals(223, coverage(roundedPose, 84))
        assertEquals(ProCanvasExtentChange.Declined("Main's mask would move at these dimensions."),
            ProCanvasExtent.resizePhotos(masked, extent, budget))
        assertEquals(originalSize, masked.canvasSize)
        assertSame(mask, masked.layers.single().compoundMask)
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

    private fun checkJointImageSizeContributors() {
        val size = ProPixelSize(512, 512)
        val next = ProPixelSize(256, 256)
        val photos = (1..3).map { index ->
            ProImageGeometry.recordImport(ProLayer("content://fixture/joint-$index", scale = .5f,
                opacity = 60f / 255).withNewLayerId(), ProPixelSize(1024, 64))
        }
        fun grouped(layers: List<ProLayer>, groupAlpha: Int = 2): ProDocument {
            val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000084", "Faint photos",
                layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }, opacity = groupAlpha / 255f)
            val base = ProDocument(layers = layers, canvasSize = size, background = ProBackground.TRANSPARENT,
                layerTree = ProLayerTree(listOf(group)))
            return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        }
        fun checkEligibility(document: ProDocument, eligible: Boolean) {
            assertEquals(eligible, ProImageSize.canDownsample(document, budget))
            val change = ProImageSize.downsample(document, next, budget)
            if (eligible) assertEquals(ProCanvasExtentChange.Changed(document.copy(canvasSize = next)), change)
            else assertEquals(ProCanvasExtentChange.Declined("Choose a size that reduces sampling of at least one visible photo."), change)
        }
        fun outputAlphas(document: ProDocument): List<Int> {
            val bitmap = ProRaster.renderWithLoader(document, next.width, next.height, preview = false) { _, _, _ ->
                Bitmap.createBitmap(16, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            }
            return try { listOf(96, 128, 160).map { y -> Color.alpha(bitmap.getPixel(128, y)) } }
            finally { bitmap.recycle() }
        }

        // 60 over 60 over 60 is 141. The isolated group at byte 2 retains one alpha level.
        val overlap = grouped(photos)
        val separated = photos.zip(listOf(.375f, .5f, .625f)) { layer, y -> layer.copy(y = y) }
        val disjoint = grouped(separated)
        checkEligibility(overlap, true)
        checkEligibility(disjoint, false)
        assertEquals(listOf(0, 1, 0), outputAlphas(overlap))
        assertEquals(listOf(0, 0, 0), outputAlphas(disjoint))

        // The rotated strips have overlapping bounding boxes while their painted rectangles stay separate.
        checkEligibility(grouped(separated.map { it.copy(rotationDegrees = 45f) }), false)
        checkEligibility(grouped(photos.map { it.copy(rotationDegrees = 45f) }), true)
        val touching = photos.zip(listOf(.46875f, .5f, .53125f)) { layer, y -> layer.copy(y = y) }
        checkEligibility(grouped(touching), false)

        // Advanced pivots separate legacy-coincident strips. Y scale alone can create the opposite result.
        val separatedByPivot = photos.take(2).zip(listOf(0.0, 1.0)) { layer, pivot ->
            layer.copy(advancedPrecision = ProPrecisionTransform(pivotY = pivot))
        }
        val overlappingByScale = touching.map { layer ->
            layer.copy(advancedPrecision = ProPrecisionTransform(scaleY = 4.0))
        }
        val preciseDisjoint = grouped(separatedByPivot)
        val preciseOverlap = grouped(overlappingByScale)
        checkEligibility(preciseDisjoint, false)
        checkEligibility(preciseOverlap, true)
        assertEquals(0, outputAlphas(preciseDisjoint)[1])
        assertEquals(1, outputAlphas(preciseOverlap)[1])

        // Rounded source-over at 53 yields 95 then 128. Truncation yields 127 and loses the group.
        val marginal = photos.map { it.copy(opacity = 53f / 255) }
        checkEligibility(grouped(marginal, groupAlpha = 1), true)
        checkEligibility(grouped(marginal.dropLast(1), groupAlpha = 1), false)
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
