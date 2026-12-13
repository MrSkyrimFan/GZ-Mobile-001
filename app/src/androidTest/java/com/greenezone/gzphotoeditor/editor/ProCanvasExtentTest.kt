package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ProCanvasExtentTest {
    private val originalSize = ProPixelSize(64, 64)
    private val budget = 10_000_000L

    @Test
    fun extentChangesOnlyCurrentBoundsAndKeepsOriginalLayerAndCanvasCustody() {
        val original = composition()
        for (size in listOf(ProPixelSize(96, 80), ProPixelSize(56, 54))) {
            val changed = (ProCanvasExtent.resize(original, size, budget) as ProCanvasExtentChange.Changed).document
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
        assertSame(ProCanvasExtentChange.Unchanged, ProCanvasExtent.resize(document, originalSize, budget))
        val clipped = ProCanvasExtent.resize(document, ProPixelSize(40, 64), budget) as ProCanvasExtentChange.Declined
        assertTrue(clipped.reason.contains("Neighbor"))
        assertEquals(ProPixelSize(64, 64), document.canvasSize)
        assertBounds(ProMath.bounds(document.layers[0], 64, 64), 0f, 8f, 48f, 56f)
        val exceeded = ProCanvasExtent.resize(document, ProPixelSize(96, 80), 5_000L) as ProCanvasExtentChange.Declined
        assertTrue(exceeded.reason.contains("full-size export"))
        val largerSource = document.copy(layers = listOf(document.layers[0].copy(sourceSize = ProPixelSize(2048, 2048))))
        val sampled = ProCanvasExtent.resize(largerSource, ProPixelSize(200, 64), budget) as ProCanvasExtentChange.Declined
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
        assertTrue(ProCanvasExtent.resize(fixed, ProPixelSize(96, 80), budget) is ProCanvasExtentChange.Declined)

        val mask = ProGroupMask("8e200000-0000-4000-8000-000000000078", group.id, originalSize)
        val masked = document.copy(layerTree = ProLayerTree(listOf(group.copy(mask = mask))))
        assertFalse(ProCanvasExtent.supportsPhotos(masked))
        assertTrue(ProCanvasExtent.resize(masked, ProPixelSize(96, 80), budget) is ProCanvasExtentChange.Declined)
        assertTrue(ProImageSize.downsample(masked, ProPixelSize(16, 16), budget) is ProCanvasExtentChange.Declined)

        val largeCanvas = ProPixelSize(2_048, 2_048)
        val largerGroup = group.copy(children = listOf(ProLayerNode.Layer(requireNotNull(document.layers[0].layerId))))
        val original = ProDocument(canvasSize = largeCanvas, background = ProBackground.TRANSPARENT)
        val rotated = document.layers.first().copy(rotationDegrees = 90f)
        val costly = original.copy(layers = listOf(rotated), sourceCanvasSetup = ProCanvasSetup.from(original),
            layerTree = ProLayerTree(listOf(largerGroup)))
        assertTrue(ProRaster.supportsGroupComposition(costly, largeCanvas))
        val oversized = ProCanvasExtent.resize(costly, ProPixelSize(3_000, 3_000), budget)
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
            ProCanvasExtent.resize(masked, extent, budget))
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


    @Test
    fun featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction() {
        val sourceSize = ProPixelSize(256, 256)
        val next = ProPixelSize(128, 128)
        val samplingRefusal = ProCanvasExtentChange.Declined(
            "Choose a size that reduces sampling of at least one visible photo.")
        val imported = ProImageGeometry.recordImport(
            ProLayer("content://fixture/feather-root", name = "Feather root").withNewLayerId(), sourceSize)
        fun document(photo: ProLayer, size: ProPixelSize = sourceSize): ProDocument {
            val base = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        }
        fun attached(
            kind: ProSelectionKind, feather: Float = .05f, diameter: Float = .5f,
            photo: ProLayer = imported, center: Float = .5f
        ): ProLayer = photo.copy(mask = ProToolMath.applySelection(ProSelection(
            kind, centerX = center, centerY = center, width = diameter, height = diameter,
            feather = feather), photo, 1f))
        fun changed(work: ProDocument, target: ProPixelSize = next) {
            assertTrue("The admitted fixture must be a valid native document", ProMath.valid(work))
            val result = ProImageSize.downsample(work, target, budget)
            assertTrue(result.toString(), result is ProCanvasExtentChange.Changed)
            val resized = (result as ProCanvasExtentChange.Changed).document
            assertEquals(work.copy(canvasSize = target), resized)
            assertSame(work.layers, resized.layers)
            assertSame(work.layerTree, resized.layerTree)
            assertSame(work.sourceCanvasSetup, resized.sourceCanvasSetup)
        }
        fun refused(
            label: String, work: ProDocument, target: ProPixelSize = next,
            limit: Long = budget, reason: String? = null
        ) {
            assertTrue("$label must test a valid unsupported document", ProMath.valid(work))
            val previousSize = work.canvasSize
            val previousLayers = work.layers
            val result = ProImageSize.downsample(work, target, limit)
            assertTrue("$label: $result", result is ProCanvasExtentChange.Declined)
            if (reason != null) assertTrue("$label: $result",
                (result as ProCanvasExtentChange.Declined).reason.contains(reason))
            assertEquals(previousSize, work.canvasSize)
            assertSame(previousLayers, work.layers)
        }
        // Independent literal contours and Android's native blur kernel, without Pro's
        // projected path or coverage helper. The test may rasterize a small reference;
        // menu eligibility must stay bounded and must never decode the source.
        fun peakCoverage(kind: ProSelectionKind, edge: Int, diameter: Float, feather: Float): Int {
            val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            try {
                val margin = edge * (.5f - diameter / 2f)
                val bounds = RectF(margin, margin, edge - margin, edge - margin)
                val path = Path().apply {
                    if (kind == ProSelectionKind.RECTANGLE) addRect(bounds, Path.Direction.CW)
                    else addOval(bounds, Path.Direction.CW)
                }
                Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    maskFilter = BlurMaskFilter(feather * edge, BlurMaskFilter.Blur.NORMAL)
                })
                val pixels = IntArray(edge * edge)
                bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge)
                return pixels.maxOf { Color.alpha(it) }
            } finally { bitmap.recycle() }
        }
        // Match the native opaque-photo / DST_IN / layer-opacity sequence independently.
        // Android backends may quantize a layer alpha differently from rounded /255.
        fun nativeAlpha(coverage: Int, opacity: Int): Int {
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            val mask = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                mask.eraseColor(Color.argb(coverage, 255, 255, 255))
                val canvas = Canvas(bitmap)
                val saved = canvas.saveLayer(0f, 0f, 1f, 1f,
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = opacity })
                try {
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(mask, 0f, 0f, Paint().apply { blendMode = BlendMode.DST_IN })
                } finally { canvas.restoreToCount(saved) }
                return Color.alpha(bitmap.getPixel(0, 0))
            } finally {
                mask.recycle()
                bitmap.recycle()
            }
        }
        fun renderedPeak(work: ProDocument, edge: Int): Int {
            val output = ProRaster.renderWithLoader(work, edge, edge, preview = false) { _, _, _ ->
                Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            }
            return try {
                val pixels = IntArray(edge * edge)
                output.getPixels(pixels, 0, edge, 0, 0, edge, edge)
                pixels.maxOf { Color.alpha(it) }
            } finally { output.recycle() }
        }
        fun sampleSize(photo: ProLayer, edge: Int): ProPixelSize {
            val (limit, pixels) = ProRaster.imageDecodeBudget(photo, edge, edge, preview = false)
            val original = requireNotNull(photo.sourceSize)
            val (width, height) = ImagePipeline.decodeSize(original.width, original.height, limit, pixels)
            return ProPixelSize(width, height)
        }

        for (kind in listOf(ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE)) {
            val photo = attached(kind)
            val work = document(photo)
            assertEquals(sourceSize, sampleSize(photo, 256))
            assertEquals(ProPixelSize(166, 166), sampleSize(photo, 128))
            changed(work)
            val leaf = ProLayerNode.Layer(requireNotNull(photo.layerId))
            changed(work.copy(layerTree = ProLayerTree(listOf(leaf))))
            assertSame(ProCanvasExtentChange.Unchanged, ProImageSize.resize(work, sourceSize, budget))

            val small = attached(kind, feather = .1f, diameter = 1f / 32)
            val peaks = listOf(256, 128).map { peakCoverage(kind, it, 1f / 32, .1f) }
            assertTrue("A small blurred $kind must retain partial native coverage: $peaks",
                peaks.all { it in 1..127 })
            val firstVisibleOpacity = (1..255).first { opacity ->
                peaks.all { (it * opacity + 127) / 255 > 0 && nativeAlpha(it, opacity) > 0 }
            }
            assertTrue(firstVisibleOpacity in 2..255)
            val silent = document(small.copy(opacity = (firstVisibleOpacity - 1) / 255f))
            val visible = document(small.copy(opacity = firstVisibleOpacity / 255f))
            assertTrue(ProMath.valid(silent))
            assertTrue(ProMath.valid(visible))
            val silentAlphas = peaks.map { nativeAlpha(it, firstVisibleOpacity - 1) }
            val visibleAlphas = peaks.map { nativeAlpha(it, firstVisibleOpacity) }
            assertTrue("At least one output must fail the prior byte coverage/opacity guard",
                peaks.indices.any { silentAlphas[it] == 0 || (peaks[it] * (firstVisibleOpacity - 1) + 127) / 255 == 0 })
            assertTrue("Both outputs must retain the next opacity byte", visibleAlphas.all { it > 0 })
            assertTrue(peaks.all { (it * firstVisibleOpacity + 127) / 255 > 0 })
            for ((index, edge) in listOf(256, 128).withIndex()) {
                assertEquals("Native $kind coverage before the opacity boundary at $edge",
                    silentAlphas[index], renderedPeak(silent, edge))
                assertEquals("Native $kind coverage at the opacity boundary at $edge",
                    visibleAlphas[index], renderedPeak(visible, edge))
            }
            assertEquals(samplingRefusal, ProImageSize.downsample(silent, next, budget))
            changed(visible)

            // The maximum legal softness can make the minimum legal contour empty
            // at both native raster scales, even with full layer opacity.
            val empty = attached(kind, feather = .2f, diameter = .005f)
            assertEquals(listOf(0, 0), listOf(256, 128).map { peakCoverage(kind, it, .005f, .2f) })
            assertTrue(ProMath.valid(document(empty)))
            assertEquals(samplingRefusal, ProImageSize.downsample(document(empty), next, budget))
            val outside = attached(kind, feather = .005f, diameter = .005f,
                photo = imported.copy(x = .375f, y = .375f, scale = .75f), center = .95f)
            assertTrue(sampleSize(outside, 128).pixelCount < sampleSize(outside, 256).pixelCount)
            assertTrue(ProMath.valid(document(outside)))
            assertEquals(samplingRefusal, ProImageSize.downsample(document(outside), next, budget))
            for (silentPhoto in listOf(photo.copy(visible = false), photo.copy(opacity = 0f),
                    photo.copy(opacity = .001f))) {
                assertTrue(ProMath.valid(document(silentPhoto)))
                assertEquals(samplingRefusal, ProImageSize.downsample(document(silentPhoto), next, budget))
            }
            val floor = document(photo, ProPixelSize(64, 64))
            assertTrue(ProMath.valid(floor))
            assertEquals(ProPixelSize(96, 96), sampleSize(photo, 64))
            assertEquals(ProPixelSize(96, 96), sampleSize(photo, 32))
            assertEquals(samplingRefusal, ProImageSize.downsample(floor, ProPixelSize(32, 32), budget))
            refused("Nonproportional reduction", work, ProPixelSize(128, 96), reason = "width-to-height ratio")
            refused("Export pixel budget", work, limit = next.pixelCount - 1, reason = "full-size export limit")
            refused("No source placement", document(photo.copy(sourcePlacement = null)))
            refused("No source dimensions", document(photo.copy(sourceSize = null)))
            refused("Unattached mask", document(photo.copy(mask = requireNotNull(photo.mask).copy(anchor = null))))
            // Hard inversion now has its own native exterior admission; an enclosed photo remains refused.
            changed(document(photo.copy(mask = requireNotNull(photo.mask).copy(feather = 0f, inverted = true))))
            val hardEmptyPhoto = attached(kind, feather = 0f, diameter = 1f,
                photo = imported.copy(scale = .5f)).let {
                it.copy(mask = requireNotNull(it.mask).copy(inverted = true))
            }
            val hardEmptyWork = document(hardEmptyPhoto)
            assertEquals(ProPixelSize(166, 166), sampleSize(hardEmptyPhoto, 256))
            assertEquals(ProPixelSize(96, 96), sampleSize(hardEmptyPhoto, 128))
            assertEquals(0, renderedPeak(hardEmptyWork, 256))
            assertEquals(0, renderedPeak(hardEmptyWork, 128))
            refused("Enclosed hard inverted mask", hardEmptyWork, reason = "visible photo")
            val lasso = requireNotNull(photo.mask).copy(kind = ProSelectionKind.LASSO,
                points = listOf(BrushPoint(.25f, .25f), BrushPoint(.75f, .25f), BrushPoint(.5f, .75f)))
            refused("Freehand mask", document(photo.copy(mask = lasso)))
            refused("Rotated photo", document(photo.copy(rotationDegrees = 15f)))
            refused("Rotated mask anchor", document(photo.copy(mask = requireNotNull(photo.mask).copy(
                anchor = requireNotNull(photo.mask!!.anchor).copy(rotation = 15f)))))
            refused("Affine precision", document(photo.copy(advancedPrecision = ProPrecisionTransform(scaleX = 1.25))))
            refused("Photo perspective", document(photo.copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .125))))
            refused("Non-Normal blend", document(photo.copy(blend = ProBlend.MULTIPLY)))
            val precise = photo.copy(precisionPng16 = ProPrecisionPngRef(
                ProMaskSourceRef("a".repeat(64), 1024L, sourceSize), RegularWorkingProfile.SRGB))
            refused("Native precision source", document(precise))
            val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000095", "Feather owner", listOf(leaf))
            refused("Group-owned feather", work.copy(layerTree = ProLayerTree(listOf(group))))
            val sibling = ProImageGeometry.recordImport(
                ProLayer("content://fixture/feather-sibling").withNewLayerId(), sourceSize)
            val pair = work.copy(layers = listOf(photo, sibling), layerTree = ProLayerTree(listOf(
                leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId)))))
            refused("Additional root photo", pair)
            refused("Clipping run", pair.copy(layerTree = ProLayerTree(listOf(
                leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId), clippingBase = photo.layerId)))))
        }
    }


    @Test
    fun invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction() {
        val sourceSize = ProPixelSize(256, 256)
        val grids = listOf(sourceSize, ProPixelSize(128, 128))
        val next = grids.last()
        val samplingRefusal = ProCanvasExtentChange.Declined(
            "Choose a size that reduces sampling of at least one visible photo.")
        val imported = ProImageGeometry.recordImport(
            ProLayer("content://fixture/inverted-feather-root", name = "Concealed source").withNewLayerId(), sourceSize)
        fun document(photo: ProLayer, size: ProPixelSize = sourceSize): ProDocument {
            val base = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        }
        fun attached(
            kind: ProSelectionKind, photo: ProLayer = imported, diameter: Float = .5f,
            feather: Float = .05f, aspect: Float = 1f
        ): ProLayer = photo.copy(mask = ProToolMath.applySelection(ProSelection(
            kind, centerX = .5f, centerY = .5f, width = diameter, height = diameter,
            inverted = true, feather = feather), photo, aspect))
        fun sample(photo: ProLayer, size: ProPixelSize): ProPixelSize {
            val (edge, pixels) = ProRaster.imageDecodeBudget(photo, size.width, size.height, preview = false)
            val source = requireNotNull(photo.sourceSize)
            val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
            return ProPixelSize(width, height)
        }
        fun changed(work: ProDocument, target: ProPixelSize = next) {
            assertTrue("Admitted inverse fixture must be native-valid", ProMath.valid(work))
            assertTrue(sample(work.layers.single(), target).pixelCount <
                sample(work.layers.single(), requireNotNull(work.canvasSize)).pixelCount)
            val result = ProImageSize.downsample(work, target, budget)
            assertTrue(result.toString(), result is ProCanvasExtentChange.Changed)
            val resized = (result as ProCanvasExtentChange.Changed).document
            assertEquals(work.copy(canvasSize = target), resized)
            assertSame(work.layers, resized.layers)
            assertSame(work.layerTree, resized.layerTree)
            assertSame(work.sourceCanvasSetup, resized.sourceCanvasSetup)
        }
        fun refused(
            label: String, work: ProDocument, target: ProPixelSize = next,
            limit: Long = budget, sampling: Boolean = false
        ) {
            assertTrue("$label must be a valid unsupported document", ProMath.valid(work))
            val size = work.canvasSize
            val layers = work.layers
            val tree = work.layerTree
            val result = ProImageSize.downsample(work, target, limit)
            assertTrue("$label: $result", result is ProCanvasExtentChange.Declined)
            if (sampling) assertEquals(label, samplingRefusal, result)
            assertEquals(size, work.canvasSize)
            assertSame(layers, work.layers)
            assertSame(tree, work.layerTree)
        }
        fun alphas(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (index in it.indices) it[index] = Color.alpha(it[index])
        }

        // Independent inverse reference: subtract the blurred literal contour from
        // white using native DST_OUT. Never complement bytes from a positive mask.
        fun inverseCoverage(kind: ProSelectionKind, size: ProPixelSize, diameter: Float, feather: Float): IntArray {
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                val bounds = RectF(size.width * (.5f - diameter / 2f), size.height * (.5f - diameter / 2f),
                    size.width * (.5f + diameter / 2f), size.height * (.5f + diameter / 2f))
                val path = Path().apply {
                    if (kind == ProSelectionKind.RECTANGLE) addRect(bounds, Path.Direction.CW)
                    else addOval(bounds, Path.Direction.CW)
                }
                Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    blendMode = BlendMode.DST_OUT
                    maskFilter = BlurMaskFilter(feather * minOf(size.width, size.height), BlurMaskFilter.Blur.NORMAL)
                })
                return alphas(bitmap)
            } finally { bitmap.recycle() }
        }
        fun reference(coverage: IntArray, size: ProPixelSize, photo: RectF, opacity: Int): IntArray {
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                val mask = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    val opaquePhoto = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    try {
                        opaquePhoto.eraseColor(Color.WHITE)
                        mask.setPixels(IntArray(coverage.size) { Color.argb(coverage[it], 255, 255, 255) },
                            0, size.width, 0, 0, size.width, size.height)
                        val canvas = Canvas(bitmap)
                        val saved = canvas.saveLayer(0f, 0f, size.width.toFloat(), size.height.toFloat(),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = opacity })
                        try {
                            canvas.drawBitmap(opaquePhoto, null, photo, Paint(Paint.FILTER_BITMAP_FLAG))
                            canvas.drawBitmap(mask, 0f, 0f, Paint().apply { blendMode = BlendMode.DST_IN })
                        } finally { canvas.restoreToCount(saved) }
                        return alphas(bitmap)
                    } finally { opaquePhoto.recycle() }
                } finally { mask.recycle() }
            } finally { bitmap.recycle() }
        }
        fun nativeAlpha(coverage: Int, opacity: Int): Int =
            reference(intArrayOf(coverage), ProPixelSize(1, 1), RectF(0f, 0f, 1f, 1f), opacity).single()
        fun photoBounds(size: ProPixelSize, scale: Float): RectF {
            // These fixtures are centered square photos; this literal fit is independent
            // of Pro's geometry, projection, coverage bands and eligibility witness.
            val side = minOf(size.width, size.height) * scale
            return RectF((size.width - side) / 2f, (size.height - side) / 2f,
                (size.width + side) / 2f, (size.height + side) / 2f)
        }
        fun render(work: ProDocument, size: ProPixelSize): IntArray {
            val seen = mutableListOf<ProPixelSize>()
            val output = ProRaster.renderWithLoader(work.copy(canvasSize = size), size.width, size.height,
                preview = false) { layer, edge, pixels ->
                val source = requireNotNull(layer.sourceSize)
                val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
                seen += ProPixelSize(width, height)
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(Color.WHITE)
                    image
                } catch (problem: Throwable) {
                    image.recycle()
                    throw problem
                }
            }
            return try {
                assertEquals(listOf(sample(work.layers.single(), size)), seen)
                alphas(output)
            } finally { output.recycle() }
        }
        fun compareNative(
            work: ProDocument, size: ProPixelSize, coverage: IntArray, bounds: RectF,
            points: List<Pair<Int, Int>>
        ): IntArray {
            assertTrue("Native comparison fixture must be valid", ProMath.valid(work))
            assertTrue("Native output grid must be valid", ProMath.valid(work.copy(canvasSize = size)))
            val photo = work.layers.single()
            val opacity = (photo.opacity * 255f).roundToInt()
            val expected = reference(coverage, size, bounds, opacity)
            val actual = render(work, size)
            assertArrayEquals("Independent inverse photo-mask output at $size", expected, actual)
            // A8 is the implementation being checked, not the oracle. The known
            // coordinates below have full opaque photo footprints on each grid.
            ProRaster.FeatherCoverage(photo, size.width, size.height).use { feather ->
                val row = IntArray(size.width)
                for (y in points.map { it.second }.distinct()) {
                    feather.readRow(y, row)
                    for ((x, _) in points.filter { it.second == y }) {
                        val index = y * size.width + x
                        assertEquals("A8 versus independent ARGB inverse at $x,$y on $size", coverage[index], row[x])
                        assertEquals("Native opacity at $x,$y on $size", nativeAlpha(row[x], opacity), actual[index])
                    }
                }
            }
            return actual
        }
        fun corners(first: Int, last: Int) = listOf(first to first, last to first, first to last, last to last)

        for (kind in listOf(ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE)) {
            val photo = attached(kind)
            val mask = requireNotNull(photo.mask)
            val work = document(photo)
            assertEquals(sourceSize, sample(photo, grids.first()))
            assertEquals(ProPixelSize(166, 166), sample(photo, next))
            for (size in grids) {
                val coverage = inverseCoverage(kind, size, .5f, .05f)
                val points = corners(0, size.width - 1)
                val pixels = compareNative(work, size, coverage, photoBounds(size, 1f), points)
                assertEquals("Concealed center on $size", 0, pixels[size.height / 2 * size.width + size.width / 2])
                assertTrue("Native exterior on $size", points.any { (x, y) -> pixels[y * size.width + x] > 0 })
            }
            changed(work)
            val leaf = ProLayerNode.Layer(requireNotNull(photo.layerId))
            changed(work.copy(layerTree = ProLayerTree(listOf(leaf))))

            val inset = imported.copy(scale = .5f)
            val soft = attached(kind, photo = inset, diameter = 1f, feather = .2f)
            val softMasks = grids.map { inverseCoverage(kind, it, 1f, .2f) }
            val fullPeaks = grids.indices.map { index ->
                reference(softMasks[index], grids[index], photoBounds(grids[index], .5f), 255).maxOrNull()!!
            }
            assertEquals(ProPixelSize(166, 166), sample(soft, grids.first()))
            assertEquals(ProPixelSize(96, 96), sample(soft, next))
            assertTrue("Native residual exterior must be positive and partial for $kind: $fullPeaks",
                fullPeaks.all { it in 1..127 })
            for ((index, size) in grids.withIndex()) {
                val pixels = compareNative(document(soft), size, softMasks[index], photoBounds(size, .5f),
                    corners(size.width / 4, size.width * 3 / 4 - 1))
                assertEquals("Actual full-opacity residual exterior at $size", fullPeaks[index], requireNotNull(pixels.maxOrNull()))
            }
            changed(document(soft))
            val boundary = (1..255).first { opacity ->
                fullPeaks.all { (it * opacity + 127) / 255 > 0 && nativeAlpha(it, opacity) > 0 }
            }
            assertTrue("A nonzero opacity byte below the boundary must exist", boundary > 1)
            for (opacity in listOf(1, boundary - 1, boundary).distinct()) {
                val faded = document(soft.copy(opacity = opacity / 255f))
                assertTrue(ProMath.valid(faded))
                assertEquals(opacity, (faded.layers.single().opacity * 255f).roundToInt())
                val peaks = grids.indices.map { index ->
                    val size = grids[index]
                    val points = corners(size.width / 4, size.width * 3 / 4 - 1)
                    val pixels = compareNative(faded, size, softMasks[index], photoBounds(size, .5f), points)
                    if (opacity == boundary) {
                        assertTrue("A fully contained native witness must survive at $size",
                            points.any { (x, y) -> pixels[y * size.width + x] > 0 })
                    }
                    pixels.maxOrNull()!!
                }
                if (opacity == boundary) {
                    assertTrue(peaks.all { it > 0 })
                    changed(faded)
                } else {
                    if (opacity == 1) assertEquals("Residual coverage must die after nonzero layer opacity",
                        listOf(0, 0), peaks)
                    assertTrue("At least one grid must fail the prior native/arithmetic opacity boundary",
                        peaks.indices.any { peaks[it] == 0 || (fullPeaks[it] * opacity + 127) / 255 == 0 })
                    refused("Native opacity boundary", faded, sampling = true)
                }
            }
            val empty = attached(kind, photo = inset, diameter = 1f, feather = .005f)
            val emptyWork = document(empty)
            assertTrue(sample(empty, next).pixelCount < sample(empty, sourceSize).pixelCount)
            for (size in grids) {
                val coverage = inverseCoverage(kind, size, 1f, .005f)
                val pixels = compareNative(emptyWork, size, coverage, photoBounds(size, .5f),
                    corners(size.width / 4, size.width * 3 / 4 - 1))
                assertTrue("The enclosing inverse contour must have no native exterior at $size", pixels.all { it == 0 })
            }
            refused("Empty native exterior despite decode reduction", emptyWork, sampling = true)
            for (silent in listOf(photo.copy(visible = false), photo.copy(opacity = 0f), photo.copy(opacity = .001f))) {
                refused("Hidden or zero-byte photo", document(silent), sampling = true)
            }
            changed(document(photo.copy(mask = mask.copy(feather = 0f))))
            val hardEmptyPhoto = attached(kind, photo = imported.copy(scale = .5f), diameter = 1f, feather = 0f)
            val hardEmptyWork = document(hardEmptyPhoto)
            assertEquals(ProPixelSize(166, 166), sample(hardEmptyPhoto, sourceSize))
            assertEquals(ProPixelSize(96, 96), sample(hardEmptyPhoto, next))
            for (size in grids) assertTrue("An enclosing hard contour leaves no native exterior",
                render(hardEmptyWork, size).all { it == 0 })
            refused("Enclosed hard inverted contour", hardEmptyWork, sampling = true)
            refused("Missing attachment", document(photo.copy(mask = mask.copy(anchor = null))))
            refused("Missing source dimensions", document(photo.copy(sourceSize = null)))
            refused("Missing placement", document(photo.copy(sourcePlacement = null)))
            refused("Nonproportional size", work, ProPixelSize(128, 96))
            refused("Pixel budget", work, limit = next.pixelCount - 1)
            refused("Rotated photo", document(photo.copy(rotationDegrees = 15f)))
            refused("Rotated attachment", document(photo.copy(mask = mask.copy(
                anchor = requireNotNull(mask.anchor).copy(rotation = 15f)))))
            refused("Precise photo", document(photo.copy(advancedPrecision = ProPrecisionTransform(scaleX = 1.25))))
            refused("Photo perspective", document(photo.copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .125))))
            refused("Non-Normal photo", document(photo.copy(blend = ProBlend.MULTIPLY)))
            refused("Native precision source", document(photo.copy(precisionPng16 = ProPrecisionPngRef(
                ProMaskSourceRef("b".repeat(64), 1024L, sourceSize), RegularWorkingProfile.SRGB))))
            val lasso = mask.copy(kind = ProSelectionKind.LASSO,
                points = listOf(BrushPoint(.25f, .25f), BrushPoint(.75f, .25f), BrushPoint(.5f, .75f)))
            refused("Freehand inverse", document(photo.copy(mask = lasso)))
            val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000096", "Inverse owner", listOf(leaf))
            refused("Group-owned inverse", work.copy(layerTree = ProLayerTree(listOf(group))))
            val sibling = ProImageGeometry.recordImport(
                ProLayer("content://fixture/inverse-sibling").withNewLayerId(), sourceSize)
            val pair = work.copy(layers = listOf(photo, sibling), layerTree = ProLayerTree(listOf(
                leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId)))))
            refused("Additional root photo", pair)
            refused("Clipping run", pair.copy(layerTree = ProLayerTree(listOf(
                leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId), clippingBase = photo.layerId)))))
        }

        // A valid wide canvas has real decode reduction but loses its last whole
        // photo pixel on the proposed grid. The refusal is not a decode-floor fixture.
        val wideBefore = ProPixelSize(256, 4)
        val wideNext = ProPixelSize(128, 2)
        val narrow = attached(ProSelectionKind.RECTANGLE, photo = imported.copy(scale = .5f), aspect = 64f)
        val narrowWork = document(narrow, wideBefore)
        assertEquals(ProPixelSize(166, 166), sample(narrow, wideBefore))
        assertEquals(ProPixelSize(96, 96), sample(narrow, wideNext))
        assertEquals(RectF(127f, 1f, 129f, 3f), photoBounds(wideBefore, .5f))
        assertEquals(RectF(63.5f, .5f, 64.5f, 1.5f), photoBounds(wideNext, .5f))
        val narrowPoints = listOf(127 to 1, 128 to 1, 127 to 2, 128 to 2)
        val previousNarrow = compareNative(narrowWork, wideBefore,
            inverseCoverage(ProSelectionKind.RECTANGLE, wideBefore, .5f, .05f), photoBounds(wideBefore, .5f), narrowPoints)
        assertTrue(narrowPoints.any { (x, y) -> previousNarrow[y * 256 + x] > 0 })
        refused("No full photo pixel on the proposed grid", narrowWork, wideNext, sampling = true)

        // Exterior confined to fractional photo pixels is deliberately conservative.
        // Integer contour bounds put prior full pixel 1 outside [2, 254] and the
        // proposed full pixel 1 inside [1, 127]. Native fringe coverage is measured.
        val edgeScale = 255f / 256f
        val edgeDiameter = 252f / 256f
        val edgePhoto = attached(ProSelectionKind.RECTANGLE, photo = imported.copy(scale = edgeScale),
            diameter = edgeDiameter, feather = .0001f)
        assertTrue(ProMath.valid(document(edgePhoto)))
        assertEquals(sourceSize, sample(edgePhoto, grids[0]))
        assertEquals(ProPixelSize(166, 166), sample(edgePhoto, grids[1]))
        val edgeMasks = grids.map { inverseCoverage(ProSelectionKind.RECTANGLE, it, edgeDiameter, .0001f) }
        val edgeFull = grids.indices.map { index ->
            reference(edgeMasks[index], grids[index], photoBounds(grids[index], edgeScale), 255)
        }
        fun referencePeak(pixels: IntArray, width: Int, includes: (Int, Int) -> Boolean): Triple<Int, Int, Int> {
            var bestIndex = -1
            var bestAlpha = -1
            for (index in pixels.indices) {
                if (includes(index % width, index / width) && pixels[index] > bestAlpha) {
                    bestIndex = index
                    bestAlpha = pixels[index]
                }
            }
            check(bestIndex >= 0)
            return Triple(bestIndex % width, bestIndex / width, bestAlpha)
        }
        // Scan only these already allocated small test references. The literal photo
        // bounds define complete pixels independently of the production corner witness.
        val priorFullPeak = referencePeak(edgeFull[0], 256) { x, y -> x in 1..254 && y in 1..254 }
        val proposedFringePeak = referencePeak(edgeFull[1], 128) { x, y -> x == 0 || x == 127 || y == 0 || y == 127 }
        val proposedFullPeak = referencePeak(edgeFull[1], 128) { x, y -> x in 1..126 && y in 1..126 }
        val priorCorners = corners(1, 254).map { (x, y) -> edgeFull[0][y * 256 + x] }
        val proposedCorners = corners(1, 126).map { (x, y) -> edgeFull[1][y * 128 + x] }
        val nativeSamples = mutableMapOf<Int, Int>()
        fun fringeAlpha(coverage: Int, opacity: Int): Int = if (coverage == 0) 0 else {
            nativeSamples.getOrPut(coverage * 256 + opacity) { nativeAlpha(coverage, opacity) }
        }
        val edgeOpacity = (1..255).firstOrNull { opacity ->
            (priorFullPeak.third * opacity + 127) / 255 > 0 &&
                fringeAlpha(priorFullPeak.third, opacity) > 0 &&
                priorCorners.any { (it * opacity + 127) / 255 > 0 && fringeAlpha(it, opacity) > 0 } &&
                fringeAlpha(proposedFringePeak.third, opacity) > 0 &&
                fringeAlpha(proposedFullPeak.third, opacity) == 0
        }
        val edgeDiagnostic = if (edgeOpacity == null) {
            val bytes = priorCorners + proposedCorners +
                listOf(priorFullPeak.third, proposedFringePeak.third, proposedFullPeak.third)
            // Reuse scalar samples, skip zero coverage, and probe each distinct byte once.
            val firstPositive = bytes.distinct().associateWith { coverage ->
                if (coverage == 0) null else (1..255).firstOrNull { fringeAlpha(coverage, it) > 0 }
            }
            val fringeIndex = proposedFringePeak.second * 128 + proposedFringePeak.first
            val photoOnlyFringe = reference(IntArray(128 * 128) { 255 }, grids[1],
                photoBounds(grids[1], edgeScale), 255)[fringeIndex]
            " photoScale=255/256 maskDiameter=252/256 feather=.0001" +
                " priorFullPeak(x,y,a)=" + priorFullPeak + " proposedFringePeak(x,y,a)=" + proposedFringePeak +
                " proposedFullPeak(x,y,a)=" + proposedFullPeak +
                " priorCorners=" + priorCorners + " proposedCorners=" + proposedCorners +
                " fringeMask=" + edgeMasks[1][fringeIndex] + " fringePhoto=" + photoOnlyFringe +
                " nativeFirst=" + firstPositive +
                " priorArithmeticFirst=" + priorCorners.map { if (it == 0) null else (128 + it - 1) / it }
        } else ""
        assertNotNull("The literal fractional fringe must separate native edge pixels from full photo pixels" +
            edgeDiagnostic, edgeOpacity)
        val fringe = document(edgePhoto.copy(opacity = requireNotNull(edgeOpacity) / 255f))
        for ((index, size) in grids.withIndex()) {
            val pixels = compareNative(fringe, size, edgeMasks[index], photoBounds(size, edgeScale),
                corners(1, size.width - 2))
            if (index == 0) assertTrue(corners(1, 254).any { (x, y) -> pixels[y * 256 + x] > 0 })
            else {
                val witness = proposedFringePeak.second * 128 + proposedFringePeak.first
                assertTrue("Actual native fractional exterior remains visible", pixels[witness] > 0)
                assertTrue("Every fully contained proposed photo pixel must be noncontributing",
                    (1..126).all { y -> (1..126).all { x -> pixels[y * 128 + x] == 0 } })
                assertTrue(corners(1, 126).all { (x, y) -> pixels[y * 128 + x] == 0 })
            }
        }
        refused("Only fractional exterior on the proposed grid", fringe, sampling = true)
    }

    @Test
    fun imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap() {
        val sourceSize = ProPixelSize(256, 256)
        val half = ProPixelSize(128, 128)
        val cap = sourceSize.pixelCount
        val samplingReason = "Choose a size that reduces sampling of at least one visible photo."
        fun photo(
            kind: ProSelectionKind, source: ProPixelSize = sourceSize, scale: Float = .75f,
            diameter: Float = .5f, feather: Float = .05f, aspect: Float = 1f
        ): ProLayer {
            val imported = ProImageGeometry.recordImport(
                ProLayer("content://fixture/menu-source", name = "Menu source", scale = scale).withNewLayerId(), source)
            return imported.copy(mask = ProToolMath.applySelection(ProSelection(
                kind, centerX = .5f, centerY = .5f, width = diameter, height = diameter,
                inverted = true, feather = feather), imported, aspect))
        }
        fun document(layer: ProLayer, size: ProPixelSize = sourceSize): ProDocument {
            val base = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
            return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        }
        fun sample(layer: ProLayer, size: ProPixelSize): ProPixelSize {
            val (edge, pixels) = ProRaster.imageDecodeBudget(layer, size.width, size.height, preview = false)
            val source = requireNotNull(layer.sourceSize)
            val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
            return ProPixelSize(width, height)
        }
        fun legal(work: ProDocument, target: ProPixelSize, limit: Long) {
            assertTrue(ProMath.valid(work))
            val result = ProImageSize.downsample(work, target, limit)
            assertTrue(result.toString(), result is ProCanvasExtentChange.Changed)
            val resized = (result as ProCanvasExtentChange.Changed).document
            assertEquals(work.copy(canvasSize = target), resized)
            assertSame(work.layers, resized.layers)
            assertSame(work.layerTree, resized.layerTree)
            assertSame(work.sourceCanvasSetup, resized.sourceCanvasSetup)
        }
        fun oldProbesFail(work: ProDocument, smallest: ProPixelSize, larger: ProPixelSize, limit: Long) {
            assertTrue(ProMath.valid(work))
            assertTrue(ProImageSize.downsample(work, smallest, limit) is ProCanvasExtentChange.Declined)
            assertTrue(ProImageSize.resize(work, larger, limit) is ProCanvasExtentChange.Declined)
        }
        fun unavailable(
            label: String, work: ProDocument, target: ProPixelSize = half,
            limit: Long = cap, reason: String = samplingReason
        ) {
            assertTrue("$label must be a valid document", ProMath.valid(work))
            val before = work.copy()
            assertFalse(label, ProImageSize.canResize(work, limit))
            val result = ProImageSize.downsample(work, target, limit)
            assertTrue("$label: $result", result is ProCanvasExtentChange.Declined)
            assertTrue("$label: $result", (result as ProCanvasExtentChange.Declined).reason.contains(reason))
            assertEquals(before, work)
        }
        fun nativePeak(work: ProDocument, size: ProPixelSize): Int {
            assertTrue("Native menu fixture must be valid", ProMath.valid(work))
            require(size.width <= 256 && size.height <= 256)
            val output = ProRaster.renderWithLoader(work.copy(canvasSize = size), size.width, size.height,
                preview = false) { layer, edge, pixels ->
                val source = requireNotNull(layer.sourceSize)
                val (width, height) = ImagePipeline.decodeSize(source.width, source.height, edge, pixels)
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(Color.WHITE)
                    image
                } catch (problem: Throwable) {
                    image.recycle()
                    throw problem
                }
            }
            return try {
                val colors = IntArray(size.pixelCount.toInt())
                output.getPixels(colors, 0, size.width, 0, 0, size.width, size.height)
                colors.maxOf { Color.alpha(it) }
            } finally { output.recycle() }
        }

        for (kind in listOf(ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE)) {
            val layer = photo(kind)
            val work = document(layer)
            oldProbesFail(work, ProPixelSize(1, 1), ProPixelSize(257, 257), cap)
            assertEquals(ProPixelSize(250, 250), sample(layer, sourceSize))
            assertEquals(ProPixelSize(125, 125), sample(layer, half))
            assertTrue(nativePeak(work, sourceSize) > 0)
            assertTrue(nativePeak(work, half) > 0)
            legal(work, half, cap)
            assertTrue("A legal capped $kind intermediate must remain reachable", ProImageSize.canResize(work, cap))
            val rooted = work.copy(layerTree = ProLayerTree(listOf(
                ProLayerNode.Layer(requireNotNull(layer.layerId)))))
            assertTrue(ProMath.valid(rooted))
            legal(rooted, half, cap)
            assertTrue(ProImageSize.canResize(rooted, cap))

            val empty = document(photo(kind, scale = .5f, diameter = 1f, feather = .005f))
            assertTrue(sample(empty.layers.single(), half).pixelCount < sample(empty.layers.single(), sourceSize).pixelCount)
            assertEquals(0, nativePeak(empty, sourceSize))
            unavailable("Empty inverse exterior", empty)
            val soft = document(photo(kind, scale = .5f, diameter = 1f, feather = .2f))
            assertTrue(nativePeak(soft, sourceSize) > 0)
            val quantized = soft.copy(layers = listOf(soft.layers.single().copy(opacity = 1f / 255f)))
            assertEquals(1, (quantized.layers.single().opacity * 255f).roundToInt())
            assertEquals(0, nativePeak(quantized, sourceSize))
            unavailable("Native coverage disappears after nonzero opacity", quantized)
        }

        val ratioSize = ProPixelSize(256, 128)
        val ratioLayer = photo(ProSelectionKind.RECTANGLE, aspect = 2f)
        val ratioWork = document(ratioLayer, ratioSize)
        oldProbesFail(ratioWork, ProPixelSize(2, 1), ProPixelSize(258, 129), ratioSize.pixelCount)
        legal(ratioWork, ProPixelSize(128, 64), ratioSize.pixelCount)
        assertTrue(ProImageSize.canResize(ratioWork, ratioSize.pixelCount))
        assertEquals(ProCanvasExtentChange.Declined("Keep the current width-to-height ratio."),
            ProImageSize.downsample(ratioWork, ProPixelSize(128, 65), ratioSize.pixelCount))

        // This is the actual large-canvas/small-source condition. Menu checks use
        // bounded native coverage; this guard never creates a 4096px output bitmap.
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val memoryClass = (context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass
        val deviceBudget = GeometryMath.safeExportPixels(memoryClass)
        val largeSize = ProPixelSize(4096, 4096)
        val largeLayer = photo(ProSelectionKind.ELLIPSE)
        val largeWork = document(largeLayer, largeSize)
        val effective = largeSize.within(ProMath.MAX_EXPORT_EDGE, deviceBudget)
        val midpoint = ProPixelSize(effective.width / 2, effective.height / 2)
        android.util.Log.i("GZProMenuGuard",
            "memoryClass=$memoryClass budget=$deviceBudget effective=$effective midpoint=$midpoint")
        assertEquals(sourceSize, largeLayer.sourceSize)
        assertEquals(sourceSize, sample(largeLayer, effective))
        assertEquals("A canvas-only midpoint still decodes the complete source", sourceSize, sample(largeLayer, midpoint))
        assertEquals(ProPixelSize(125, 125), sample(largeLayer, half))
        oldProbesFail(largeWork, ProPixelSize(1, 1), ProPixelSize(4097, 4097), deviceBudget)
        legal(largeWork, half, deviceBudget)
        assertTrue("The real 4096/256 source-aware menu case must be reachable",
            ProImageSize.canResize(largeWork, deviceBudget))

        val ordinary = photo(ProSelectionKind.RECTANGLE)
        val work = document(ordinary)
        val invalid = work.copy(layers = listOf(ordinary.copy(opacity = Float.NaN)))
        assertFalse(ProMath.valid(invalid))
        assertFalse("Invalid opacity must not reach native opacity conversion", ProImageSize.canResize(invalid, cap))
        for (limit in listOf(0L, -1L)) {
            unavailable("Nonpositive budget", work, limit = limit, reason = "full-size export limit")
        }
        val native = document(photo(ProSelectionKind.RECTANGLE, source = ProPixelSize(96, 96)))
        assertEquals(ProPixelSize(96, 96), sample(native.layers.single(), sourceSize))
        assertEquals(ProPixelSize(96, 96), sample(native.layers.single(), half))
        unavailable("No actual decode decrease", native)
        unavailable("Hidden source", document(ordinary.copy(visible = false)))
        unavailable("Zero-byte source opacity", document(ordinary.copy(opacity = .001f)))

        val compositionReason = "eligible native photo composition"
        val hardWork = document(ordinary.copy(mask = ordinary.mask!!.copy(feather = 0f)))
        oldProbesFail(hardWork, ProPixelSize(1, 1), ProPixelSize(257, 257), cap)
        legal(hardWork, half, cap)
        assertTrue("The eligible hard inverse also reaches the capped menu", ProImageSize.canResize(hardWork, cap))
        val hardEmptyWork = document(photo(ProSelectionKind.RECTANGLE, scale = .5f, diameter = 1f, feather = 0f))
        assertEquals(ProPixelSize(166, 166), sample(hardEmptyWork.layers.single(), sourceSize))
        assertEquals(ProPixelSize(96, 96), sample(hardEmptyWork.layers.single(), half))
        assertEquals(0, nativePeak(hardEmptyWork, sourceSize))
        assertEquals(0, nativePeak(hardEmptyWork, half))
        unavailable("Enclosed hard inverted mask", hardEmptyWork)
        unavailable("Missing attachment", document(ordinary.copy(mask = ordinary.mask!!.copy(anchor = null))),
            reason = compositionReason)
        val leaf = ProLayerNode.Layer(requireNotNull(ordinary.layerId))
        val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000097", "Menu owner", listOf(leaf))
        unavailable("Unsupported Group owner", work.copy(layerTree = ProLayerTree(listOf(group))),
            reason = compositionReason)

        val wideSize = ProPixelSize(256, 4)
        val narrow = photo(ProSelectionKind.RECTANGLE, scale = .5f, aspect = 64f)
        val narrowWork = document(narrow, wideSize)
        assertEquals(ProPixelSize(166, 166), sample(narrow, wideSize))
        assertEquals(ProPixelSize(125, 125), sample(narrow, ProPixelSize(192, 3)))
        assertEquals(ProPixelSize(96, 96), sample(narrow, ProPixelSize(128, 2)))
        // Every smaller exact-ratio multiplier has a square photo under two pixels
        // wide, centered on an integer x. No complete horizontal pixel fits.
        for (multiplier in 1..3) {
            val side = multiplier * .5f
            val center = multiplier * 32f
            assertEquals(kotlin.math.ceil(center - side / 2f).toInt(), kotlin.math.floor(center + side / 2f).toInt())
        }
        unavailable("No complete pixel in a reduced proportional view", narrowWork,
            ProPixelSize(128, 2), wideSize.pixelCount)
    }


    @Test
    fun hardInvertedRootReductionRequiresNativeExteriorAndARealDecodeReduction() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val sourceSize = ProPixelSize(256, 256)
        val next = ProPixelSize(128, 128)
        val grids = listOf(sourceSize, next)
        val cap = sourceSize.pixelCount
        val samplingReason = "Choose a size that reduces sampling of at least one visible photo."
        val compositionReason = "eligible native photo composition"
        val uri = requireNotNull(resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                    "gz-hard-" + java.util.UUID.randomUUID().toString().take(8) + ".png")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }))
        try {
            val original = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            try {
                original.eraseColor(Color.WHITE)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    check(original.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { original.recycle() }
            resolver.update(uri, android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
            fun sourceBytes() = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val originalBytes = sourceBytes()
            assertTrue(originalBytes.size.toLong() in 1..ProMaskSource.MAX_BYTES)
            assertEquals(sourceSize, ProImageGeometry.sourceSize(resolver, uri))
            val opened = ProMaskSource.open(context, uri, sourceSize.edge, sourceSize.pixelCount)
            val identity = opened.source
            try {
                assertEquals(sourceSize, ProPixelSize(opened.bitmap.width, opened.bitmap.height))
                assertEquals(Color.WHITE, opened.bitmap.getPixel(128, 128))
            } finally { opened.bitmap.recycle() }
            val imported = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = "Hard inverse", x = .375f, y = .5f, scale = .75f,
                    opacity = 128f / 255f, originalIdentity = identity).withNewLayerId(), sourceSize)

            fun document(photo: ProLayer, size: ProPixelSize = sourceSize): ProDocument {
                val base = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
                return base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
            }
            fun attached(
                kind: ProSelectionKind, photo: ProLayer = imported,
                centerX: Float = .5f, centerY: Float = .5f,
                width: Float = .5f, height: Float = .5f, aspect: Float = 1f
            ): ProLayer = photo.copy(mask = ProToolMath.applySelection(ProSelection(
                kind, centerX = centerX, centerY = centerY, width = width, height = height,
                inverted = true, feather = 0f), photo, aspect))
            fun colors(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
            fun render(work: ProDocument, size: ProPixelSize): Pair<ProPixelSize, IntArray> {
                assertTrue("Rendered hard fixture must be native-valid", ProMath.valid(work))
                assertTrue(ProMath.valid(work.copy(canvasSize = size)))
                var sampled: ProPixelSize? = null
                val output = ProRaster.renderWithLoader(work.copy(canvasSize = size), size.width, size.height,
                    preview = false) { layer, edge, pixels ->
                    assertEquals(uri.toString(), layer.uri)
                    assertEquals(identity, layer.originalIdentity)
                    assertNull("This fixture has exactly one decoded photo", sampled)
                    val image = ProMaskSource.open(context, android.net.Uri.parse(layer.uri),
                        edge, pixels, layer.originalIdentity).bitmap
                    try {
                        sampled = ProPixelSize(image.width, image.height)
                        image
                    } catch (problem: Throwable) {
                        image.recycle()
                        throw problem
                    }
                }
                return try { requireNotNull(sampled) to colors(output) } finally { output.recycle() }
            }
            // Independent hard-native operation: literal full-grid path, clipOutPath and
            // direct photo Paint alpha. No Feather, alpha complement, or opacity save-layer.
            fun reference(
                kind: ProSelectionKind, size: ProPixelSize, photo: RectF, contour: RectF, opacity: Int
            ): IntArray {
                val output = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    output.eraseColor(Color.TRANSPARENT)
                    val opaque = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    try {
                        opaque.eraseColor(Color.WHITE)
                        val path = Path().apply {
                            if (kind == ProSelectionKind.RECTANGLE) addRect(contour, Path.Direction.CW)
                            else addOval(contour, Path.Direction.CW)
                        }
                        val canvas = Canvas(output)
                        val saved = canvas.save()
                        try {
                            canvas.clipOutPath(path)
                            canvas.drawBitmap(opaque, null, photo,
                                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                    alpha = opacity
                                    blendMode = BlendMode.SRC_OVER
                                })
                        } finally { canvas.restoreToCount(saved) }
                        return colors(output)
                    } finally { opaque.recycle() }
                } finally { output.recycle() }
            }
            fun compare(
                label: String, work: ProDocument, size: ProPixelSize,
                photo: RectF, contour: RectF, expectedDecode: ProPixelSize
            ): IntArray {
                val layer = work.layers.single()
                val opacity = (layer.opacity * 255f).roundToInt()
                val actual = render(work, size)
                val expected = reference(requireNotNull(layer.mask).kind, size, photo, contour, opacity)
                android.util.Log.i("GZHardGuard",
                    "$label grid=$size decoded=" + actual.first + " photo=$photo opacity=$opacity nativePeak=" +
                        actual.second.maxOf { Color.alpha(it) })
                assertEquals("$label actual source decode on $size", expectedDecode, actual.first)
                assertArrayEquals("$label independent native hard clipping on $size", expected, actual.second)
                return actual.second
            }
            fun changed(work: ProDocument, target: ProPixelSize = next, limit: Long = cap) {
                assertTrue("Admitted hard fixture must be valid", ProMath.valid(work))
                val result = ProImageSize.downsample(work, target, limit)
                assertTrue(result.toString(), result is ProCanvasExtentChange.Changed)
                val resized = (result as ProCanvasExtentChange.Changed).document
                assertEquals(work.copy(canvasSize = target), resized)
                assertSame(work.layers, resized.layers)
                assertSame(work.layerTree, resized.layerTree)
                assertSame(work.sourceCanvasSetup, resized.sourceCanvasSetup)
            }
            fun refused(
                label: String, work: ProDocument, target: ProPixelSize = next,
                limit: Long = cap, reason: String = samplingReason
            ) {
                assertTrue("$label must reach its intended guard as a valid document", ProMath.valid(work))
                val before = work.copy()
                val result = ProImageSize.downsample(work, target, limit)
                assertTrue("$label: $result", result is ProCanvasExtentChange.Declined)
                assertTrue("$label: $result", (result as ProCanvasExtentChange.Declined).reason.contains(reason))
                assertEquals(before, work)
                assertSame(before.layers, work.layers)
                assertSame(before.layerTree, work.layerTree)
            }
            fun mainPhoto(size: ProPixelSize) = RectF(0f, size.height / 8f,
                size.width * .75f, size.height * .875f)
            fun insetContour(size: ProPixelSize) = RectF(size.width * .25f, size.height * .25f,
                size.width * .75f, size.height * .75f)
            fun decodedSize(size: ProPixelSize) = if (size == sourceSize) ProPixelSize(250, 250)
                else ProPixelSize(125, 125)

            for (kind in listOf(ProSelectionKind.RECTANGLE, ProSelectionKind.ELLIPSE)) {
                val photo = attached(kind)
                val mask = requireNotNull(photo.mask)
                val work = document(photo)
                for (size in grids) {
                    val pixels = compare("$kind hard exterior", work, size,
                        mainPhoto(size), insetContour(size), decodedSize(size))
                    fun at(x: Int, y: Int) = pixels[(y * size.height / 128) * size.width + x * size.width / 128]
                    assertEquals(128, Color.alpha(at(12, 64)))
                    assertEquals(Color.TRANSPARENT, at(64, 64))
                    assertEquals(if (kind == ProSelectionKind.ELLIPSE) 128 else 0, Color.alpha(at(38, 38)))
                    assertEquals(Color.TRANSPARENT, at(100, 64))
                }
                changed(work)
                val leaf = ProLayerNode.Layer(requireNotNull(photo.layerId))
                val rooted = work.copy(layerTree = ProLayerTree(listOf(leaf)))
                changed(rooted)
                assertSame(ProCanvasExtentChange.Unchanged, ProImageSize.resize(work, sourceSize, cap))

                // Both original menu probes fail at this exact cap; the intermediate is legal.
                assertTrue(ProImageSize.downsample(work, ProPixelSize(1, 1), cap) is ProCanvasExtentChange.Declined)
                assertTrue(ProImageSize.resize(work, ProPixelSize(257, 257), cap) is ProCanvasExtentChange.Declined)
                assertTrue("A capped hard $kind reduction must be reachable", ProImageSize.canResize(work, cap))
                assertTrue(ProImageSize.canResize(rooted, cap))

                val low = document(photo.copy(opacity = 1f / 255f))
                assertEquals(1, (low.layers.single().opacity * 255f).roundToInt())
                val lowAlphas = grids.map { size ->
                    val pixels = compare("$kind direct byte-one opacity", low, size,
                        mainPhoto(size), insetContour(size), decodedSize(size))
                    val alpha = Color.alpha(pixels[(size.height / 2) * size.width + size.width * 3 / 32])
                    assertTrue(alpha in 0..1)
                    assertEquals("The fully covered exterior reaches the native peak", alpha,
                        pixels.maxOf { Color.alpha(it) })
                    alpha
                }
                android.util.Log.i("GZHardGuard", "$kind direct byte-one witnesses=$lowAlphas")
                if (lowAlphas.all { it > 0 }) changed(low)
                else refused("Native direct opacity has no witness on both grids", low)
                val roundedZero = document(photo.copy(opacity = .49f / 255f))
                assertEquals(0, (roundedZero.layers.single().opacity * 255f).roundToInt())
                for (size in grids) {
                    assertTrue(compare("$kind rounded-zero opacity", roundedZero, size,
                        mainPhoto(size), insetContour(size), decodedSize(size)).all { Color.alpha(it) == 0 })
                }
                refused("Rounded-zero direct opacity", roundedZero)
                assertFalse(ProImageSize.canResize(roundedZero, cap))

                val enclosed = document(attached(kind, photo = imported.copy(x = .5f, scale = .5f),
                    width = 1f, height = 1f))
                for (size in grids) {
                    val frame = RectF(size.width * .25f, size.height * .25f,
                        size.width * .75f, size.height * .75f)
                    val contour = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
                    val expectedDecode = if (size == sourceSize) ProPixelSize(166, 166) else ProPixelSize(96, 96)
                    assertTrue(compare("$kind enclosed despite actual decode reduction", enclosed, size,
                        frame, contour, expectedDecode).all { it == Color.TRANSPARENT })
                }
                refused("Enclosed hard inverse has no native exterior", enclosed)
                assertFalse(ProImageSize.canResize(enclosed, cap))

                val floorSize = ProPixelSize(64, 64)
                val floorNext = ProPixelSize(32, 32)
                val floorWork = document(photo, floorSize)
                for (size in listOf(floorSize, floorNext)) {
                    assertTrue(compare("$kind unchanged decode floor", floorWork, size,
                        mainPhoto(size), insetContour(size), ProPixelSize(96, 96)).any { Color.alpha(it) > 0 })
                }
                refused("No actual source decode decrease", floorWork, floorNext, floorSize.pixelCount)
                assertFalse(ProImageSize.canResize(floorWork, floorSize.pixelCount))

                for (silent in listOf(photo.copy(visible = false), photo.copy(opacity = 0f))) {
                    refused("Hidden or zero-opacity photo", document(silent))
                    assertFalse(ProImageSize.canResize(document(silent), cap))
                }
                refused("Nonproportional hard reduction", work, ProPixelSize(128, 96),
                    reason = "width-to-height ratio")
                refused("Hard output pixel budget", work, limit = next.pixelCount - 1,
                    reason = "full-size export limit")
                for (limit in listOf(0L, -1L)) {
                    refused("Nonpositive hard budget", work, limit = limit, reason = "full-size export limit")
                    assertFalse(ProImageSize.canResize(work, limit))
                }
                refused("Unattached hard mask", document(photo.copy(mask = mask.copy(anchor = null))),
                    reason = compositionReason)
                refused("Missing source dimensions", document(photo.copy(sourceSize = null, originalIdentity = null)),
                    reason = compositionReason)
                refused("Missing source placement", document(photo.copy(sourcePlacement = null, originalIdentity = null)),
                    reason = compositionReason)
                refused("Rotated hard photo", document(photo.copy(rotationDegrees = 15f)),
                    reason = compositionReason)
                refused("Rotated hard attachment", document(photo.copy(mask = mask.copy(
                    anchor = requireNotNull(mask.anchor).copy(rotation = 15f)))), reason = compositionReason)
                refused("Affine hard pose", document(photo.copy(advancedPrecision = ProPrecisionTransform(scaleX = 1.25))),
                    reason = compositionReason)
                refused("Perspective hard pose", document(photo.copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .125))),
                    reason = compositionReason)
                refused("Non-Normal hard photo", document(photo.copy(blend = ProBlend.MULTIPLY)),
                    reason = compositionReason)
                // A legacy pixel effect on IMAGE is invalid native data, not an eligible photo scope.
                val invalidEffect = document(photo.copy(effect = ProPixelEffect.INVERT))
                assertFalse("Legacy IMAGE effect must remain invalid", ProMath.valid(invalidEffect))
                val invalidEffectBefore = invalidEffect.copy()
                val invalidEffectResult = ProImageSize.downsample(invalidEffect, next, cap)
                assertTrue(invalidEffectResult.toString(), invalidEffectResult is ProCanvasExtentChange.Declined)
                assertTrue((invalidEffectResult as ProCanvasExtentChange.Declined).reason.contains(compositionReason))
                assertEquals(invalidEffectBefore, invalidEffect)
                assertSame(invalidEffectBefore.layers, invalidEffect.layers)
                assertSame(invalidEffectBefore.layerTree, invalidEffect.layerTree)
                assertSame(invalidEffectBefore.sourceCanvasSetup, invalidEffect.sourceCanvasSetup)
                refused("Precision source model", document(photo.copy(
                    precisionPng16 = ProPrecisionPngRef(identity, RegularWorkingProfile.SRGB))),
                    reason = compositionReason)
                val lasso = mask.copy(kind = ProSelectionKind.LASSO,
                    points = listOf(BrushPoint(.25f, .25f), BrushPoint(.75f, .25f), BrushPoint(.5f, .75f)))
                refused("Hard Freehand outside the admitted scope", document(photo.copy(mask = lasso)),
                    reason = compositionReason)
                val group = ProLayerNode.Group("8e200000-0000-4000-8000-000000000098", "Hard owner", listOf(leaf))
                refused("Group-owned hard inverse", work.copy(layerTree = ProLayerTree(listOf(group))),
                    reason = compositionReason)
                val sibling = ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Hard sibling",
                    originalIdentity = identity).withNewLayerId(), sourceSize)
                val pair = work.copy(layers = listOf(photo, sibling), layerTree = ProLayerTree(listOf(
                    leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId)))))
                refused("Additional root owner", pair, reason = compositionReason)
                // This valid clipping graph fails the single-root scope before any native probe.
                refused("Clipping graph outside the single-root scope", pair.copy(layerTree = ProLayerTree(listOf(
                    leaf, ProLayerNode.Layer(requireNotNull(sibling.layerId), clippingBase = photo.layerId)))),
                    reason = compositionReason)

                // The cutout is far left: the prior tiny photo is visibly outside it.
                // A centered hard cutout would hide that photo before the target-cell test.
                val wideSize = ProPixelSize(256, 4)
                val wideNext = ProPixelSize(128, 2)
                val narrow = attached(kind, photo = imported.copy(x = .5f, scale = .5f, opacity = 1f),
                    centerX = .1f, width = .1f, aspect = 64f)
                val narrowWork = document(narrow, wideSize)
                val priorFrame = RectF(127f, 1f, 129f, 3f)
                val targetFrame = RectF(63.5f, .5f, 64.5f, 1.5f)
                val prior = compare("$kind prior whole-cell exterior", narrowWork, wideSize, priorFrame,
                    RectF(12.8f, 1f, 38.4f, 3f), ProPixelSize(166, 166))
                for ((x, y) in listOf(127 to 1, 128 to 1, 127 to 2, 128 to 2)) {
                    assertTrue("Prior full photo cell $x,$y is visible", Color.alpha(prior[y * 256 + x]) > 0)
                }
                val proposed = compare("$kind fractional target exterior", narrowWork, wideNext, targetFrame,
                    RectF(6.4f, .5f, 19.2f, 1.5f), ProPixelSize(96, 96))
                val targetPeak = proposed.maxOf { Color.alpha(it) }
                android.util.Log.i("GZHardGuard", "$kind fractional target peak=$targetPeak frame=$targetFrame")
                assertTrue("Fractional photo coverage is real even without a whole target cell", targetPeak > 0)
                assertEquals(kotlin.math.ceil(targetFrame.left).toInt(), kotlin.math.floor(targetFrame.right).toInt())
                assertEquals(kotlin.math.ceil(targetFrame.top).toInt(), kotlin.math.floor(targetFrame.bottom).toInt())
                refused("No complete target photo pixel despite actual decode reduction", narrowWork, wideNext,
                    wideSize.pixelCount)
                assertFalse(ProImageSize.canResize(narrowWork, wideSize.pixelCount))
            }
            assertArrayEquals("The ordinary PNG remains byte-for-byte original", originalBytes, sourceBytes())
        } finally { resolver.delete(uri, null, null) }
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
