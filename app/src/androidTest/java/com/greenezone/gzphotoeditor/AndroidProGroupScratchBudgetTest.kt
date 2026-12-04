package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProCubicContour
import com.greenezone.gzphotoeditor.editor.ProCubicNode
import com.greenezone.gzphotoeditor.editor.ProCubicPath
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGeometryPoint
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPrecisionTransform
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProVectorStyle
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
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

    @Test fun boundedIsolatedPhotoGroupKeepsOrderedMaskedPixelsAtTranslatedSeams() {
        val size = ProPixelSize(4000, 3000)
        val lowerId = id(41)
        val upperId = id(42)
        val groupId = id(43)
        val sources = listOf(lowerId, upperId)
        fun photo(layerId: String, blend: ProBlend = ProBlend.NORMAL) = ProImageGeometry.recordImport(
            ProLayer("content://scratch-reference/bounded-group/$layerId", layerId = layerId, scale = .25f, blend = blend),
            SOURCE
        )
        val lower = photo(lowerId)
        val upper = photo(upperId, ProBlend.MULTIPLY)
        val mask = ProGroupMask(id(44), groupId, size, selection = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, 0.0, .58, 1.0))
        )))
        val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
        val invert = ProEffectInstance(id(45), ProPixelEffect.INVERT)
        val threshold = ProEffectInstance(id(46), ProPixelEffect.THRESHOLD, amount = .65f)
        val group = ProLayerNode.Group(groupId, "Bounded live isolation", sources.map { ProLayerNode.Layer(it) },
            opacity = .5f, mask = mask, effectStack = ProEffectStack(owner, listOf(invert, threshold)))
        fun document(groupNode: ProLayerNode.Group) = ProDocument(
            layers = listOf(lower, upper), background = ProBackground.TRANSPARENT, canvasSize = size,
            layerTree = ProLayerTree(listOf(groupNode))
        )
        val normal = document(group)
        val projected = normal.copy(layers = listOf(
            lower.copy(advancedPrecision = ProPrecisionTransform(perspectiveX = .25)),
            upper
        ))
        assertTrue(ProRaster.supportsProjectedGroupMaskComposition(normal, size))
        assertFalse(ProRaster.supportsProjectedGroupMaskComposition(projected, size))
        assertTrue(ProRaster.supportsProjectedGroupMaskComposition(projected, ProPixelSize(1200, 900)))
        val reversed = document(group.copy(effectStack = ProEffectStack(owner, listOf(threshold, invert))))
        val baseColor = Color.rgb(128, 128, 128)
        val upperPixels = IntArray(SOURCE.pixelCount.toInt()) { index ->
            val gray = if (index % SOURCE.width < SOURCE.width / 2) 64 else 128
            Color.argb(128, gray, gray, gray)
        }
        fun newInputs() = LayerInputs(mapOf(lowerId to baseColor))
        fun renderGroup(target: ProDocument, inputs: LayerInputs, cancel: (() -> Unit)? = null): Bitmap =
            ProRaster.renderWithLoader(target, size.width, size.height, preview = false, cancel = cancel) { layer, _, _ ->
                inputs.load(layer).also { pixels ->
                    if (layer.layerId == upperId) {
                        pixels.setPixels(upperPixels, 0, SOURCE.width, 0, 0, SOURCE.width, SOURCE.height)
                    }
                }
            }
        fun assertReleased(inputs: LayerInputs) {
            assertEquals(sources, inputs.acquiredIds)
            assertEquals(sources.size, inputs.bitmaps.size)
            assertTrue(inputs.bitmaps.all { it.isRecycled })
        }
        fun decodedPng(target: ProDocument, inputs: LayerInputs): Bitmap {
            val rendered = renderGroup(target, inputs)
            val png = try {
                assertEquals(48_000_000, rendered.allocationByteCount)
                ByteArrayOutputStream().use { stream ->
                    check(rendered.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                }
            } finally {
                rendered.recycle()
            }
            return requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        }

        // Source rectangle [1625,2375) × [1125,1875), plus one pixel on each side.
        // Its local 512 × 32 effect and mask tiles cross these artboard coordinates.
        val xSeam = 1624 + 512
        val ySeam = 1124 + 32
        val black = Color.argb(128, 0, 0, 0)
        val white = Color.argb(128, 255, 255, 255)
        val forwardInputs = newInputs()
        val before = Debug.getNativeHeapAllocatedSize()
        val start = SystemClock.elapsedRealtime()
        val forward = decodedPng(normal, forwardInputs)
        val forwardMs = SystemClock.elapsedRealtime() - start
        try {
            assertEquals(size.width to size.height, forward.width to forward.height)
            for (x in xSeam - 1..xSeam) for (y in ySeam - 1..ySeam) {
                // Multiply leaves gray ~96 here, then invert raises it to ~159, below threshold .65.
                assertRgba(black, forward.getPixel(x, y))
            }
            // Multiply leaves gray ~80 on the other source half. Inversion crosses the threshold.
            assertRgba(white, forward.getPixel(1850, 1350))
            assertRgba(black, forward.getPixel(2319, 1350))
            assertRgba(Color.TRANSPARENT, forward.getPixel(2320, 1350))
            assertRgba(Color.TRANSPARENT, forward.getPixel(1624, 1350))
            assertRgba(Color.TRANSPARENT, forward.getPixel(10, 10))
        } finally {
            forward.recycle()
        }
        assertReleased(forwardInputs)

        val reversedInputs = newInputs()
        val reverse = decodedPng(reversed, reversedInputs)
        try {
            for (x in xSeam - 1..xSeam) for (y in ySeam - 1..ySeam) {
                assertRgba(white, reverse.getPixel(x, y))
            }
            assertRgba(Color.TRANSPARENT, reverse.getPixel(2320, 1350))
        } finally {
            reverse.recycle()
        }
        assertReleased(reversedInputs)

        val canceled = newInputs()
        val stop = CancellationException("Cancel the bounded live group after both inputs are acquired.")
        assertSame(stop, assertThrows(CancellationException::class.java) {
            renderGroup(normal, canceled) { if (canceled.bitmaps.size == sources.size) throw stop }.recycle()
        })
        assertReleased(canceled)

        val bevel = ProEffectInstance(id(47), ProPixelEffect.NONE, groupInsetBevel = true)
        val spatial = document(group.copy(effectStack = ProEffectStack(owner, listOf(bevel))))
        val clip = photo(id(48))
        val clipped = normal.copy(layers = normal.layers + clip,
            layerTree = ProLayerTree(listOf(group, ProLayerNode.Layer(requireNotNull(clip.layerId), clippingBase = groupId))))
        for (fallback in listOf(spatial, clipped)) {
            val denied = newInputs()
            val failure = assertThrows(IllegalArgumentException::class.java) { renderGroup(fallback, denied).recycle() }
            assertEquals("This group composition exceeds the current rendering budget.", failure.message)
            assertTrue(denied.acquiredIds.isEmpty())
            assertTrue(denied.bitmaps.isEmpty())
        }
        Log.i("GZProScratchProof", "boundedIsolation=4000x3000 scratchGeometry=752x752 " +
            "pngRoundTripMs=$forwardMs sampledNativeBefore=$before sampledNativeAfter=${Debug.getNativeHeapAllocatedSize()}")
    }

    @Test fun passesTwelveMegapixelMixedStackAndReleasesCanceledInputs() {
        val nativeSize = ProPixelSize(4000, 3000)
        val previewSize = ProPixelSize(1000, 750)
        val photoIds = listOf(id(21), id(22), id(23))
        val photoColors = photoIds.zip(listOf(Color.RED, Color.BLUE, Color.GREEN)).toMap()
        val photos = photoIds.map { layerId ->
            ProLayer("content://scratch-reference/mixed/$layerId", sourceSize = SOURCE, layerId = layerId)
        }
        val contour = ProCubicContour(id(26), true, listOf(
            ProCubicNode(id(27), ProGeometryPoint(.1, .1)),
            ProCubicNode(id(28), ProGeometryPoint(.9, .1)),
            ProCubicNode(id(29), ProGeometryPoint(.9, .9)),
            ProCubicNode(id(30), ProGeometryPoint(.1, .9))
        ))
        val path = ProCubicPath(id(25), id(24), SOURCE, listOf(contour),
            ProVectorStyle(fillArgb = Color.YELLOW))
        val shape = ProLayer("", kind = ProLayerKind.SHAPE, x = .25f, y = 1f / 3f,
            scale = .5f, layerId = id(24), cubicPath = path)
        val group = ProLayerNode.Group(id(31), "Active photo and shape",
            (photoIds.drop(1) + id(24)).map { ProLayerNode.Layer(it) },
            compositing = ProGroupCompositing.PASS_THROUGH)
        val document = ProDocument(listOf(
            photos[0], photos[1].copy(scale = .5f, opacity = .5f),
            photos[2].copy(x = .75f, y = .75f, scale = .22f, blend = ProBlend.MULTIPLY), shape
        ), background = ProBackground.TRANSPARENT, canvasSize = nativeSize,
            layerTree = ProLayerTree(listOf(ProLayerNode.Layer(photoIds[0]), group)))
        val witnesses = listOf(
            Triple(100, 100, Color.TRANSPARENT), Triple(3200, 1500, Color.RED),
            Triple(2000, 1500, Color.rgb(127, 0, 128)), Triple(3000, 2250, Color.BLACK),
            Triple(1000, 1000, Color.YELLOW)
        )
        val runtime = Runtime.getRuntime()
        val footprint = mutableListOf<String>()
        fun measure(stage: String) {
            footprint += "$stage.native=${Debug.getNativeHeapAllocatedSize()} " +
                "$stage.managed=${runtime.totalMemory() - runtime.freeMemory()}"
        }
        fun renderTier(size: ProPixelSize, preview: Boolean, inputs: LayerInputs,
            cancel: (() -> Unit)? = null): Bitmap =
            ProRaster.renderWithLoader(document, size.width, size.height, preview, cancel) { layer, edge, pixels ->
                assertTrue(edge in 96..(if (preview) 2048 else 5600))
                assertEquals(if (preview) 1_500_000L else 12_000_000L, pixels)
                inputs.load(layer)
            }
        fun assertReleased(inputs: LayerInputs) {
            assertEquals(photoIds, inputs.acquiredIds)
            assertEquals(photoIds.size, inputs.bitmaps.size)
            assertTrue(inputs.bitmaps.all { it.isRecycled })
        }

        measure("before")
        val previewInputs = LayerInputs(photoColors)
        val previewStart = SystemClock.elapsedRealtime()
        val preview = renderTier(previewSize, preview = true, inputs = previewInputs)
        val previewMs = SystemClock.elapsedRealtime() - previewStart
        val previewPixels = try {
            measure("livePreview")
            assertEquals(previewSize.width, preview.width)
            assertEquals(previewSize.height, preview.height)
            assertEquals(3_000_000, preview.allocationByteCount)
            witnesses.map { (x, y, expected) ->
                preview.getPixel(x / 4, y / 4).also { assertRgba(expected, it) }
            }
        } finally {
            preview.recycle()
        }
        assertReleased(previewInputs)

        val canceledInputs = LayerInputs(photoColors)
        var checksAfterLastSource = 0
        assertThrows(CancellationException::class.java) {
            renderTier(nativeSize, preview = false, inputs = canceledInputs) {
                if (canceledInputs.bitmaps.size == photoIds.size && ++checksAfterLastSource == 4) {
                    throw CancellationException("Cancel after all mixed-stack inputs opened")
                }
            }.recycle()
        }
        assertReleased(canceledInputs)
        measure("afterCancel")

        val nativeInputs = LayerInputs(photoColors)
        val nativeStart = SystemClock.elapsedRealtime()
        val rendered = renderTier(nativeSize, preview = false, inputs = nativeInputs)
        val nativeMs = SystemClock.elapsedRealtime() - nativeStart
        val png = try {
            measure("liveNative")
            assertEquals(nativeSize.width, rendered.width)
            assertEquals(nativeSize.height, rendered.height)
            assertEquals(48_000_000, rendered.allocationByteCount)
            ByteArrayOutputStream().use { buffer ->
                assertTrue(rendered.compress(Bitmap.CompressFormat.PNG, 100, buffer))
                buffer.toByteArray()
            }
        } finally {
            rendered.recycle()
        }
        assertReleased(nativeInputs)
        assertTrue("Unexpected PNG size ${png.size}", png.size in 1..1_048_576)
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            measure("liveDecodedPng")
            assertEquals(nativeSize.width, decoded.width)
            assertEquals(nativeSize.height, decoded.height)
            witnesses.forEachIndexed { index, (x, y, expected) ->
                val pixel = decoded.getPixel(x, y)
                assertRgba(expected, pixel)
                assertEquals(previewPixels[index], pixel)
            }
        } finally {
            decoded.recycle()
        }

        val requiresBackdrop = document.copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Layer(photoIds[0]), group.copy(opacity = .5f)
        )))
        val rejected = LayerInputs(photoColors)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            render(requiresBackdrop, nativeSize, preview = false, events = rejected).recycle()
        }
        assertEquals("This group composition exceeds the current rendering budget.", failure.message)
        assertTrue(rejected.acquiredIds.isEmpty())
        assertTrue(rejected.bitmaps.isEmpty())
        measure("afterRefusal")
        Log.i("GZProScratchProof", "mixed12mp=4000x3000 preview=1000x750 " +
            "previewArgbBytes=3000000 nativeArgbBytes=48000000 pngBytes=${png.size} " +
            "previewMs=$previewMs nativeMs=$nativeMs managedMax=${runtime.maxMemory()} " +
            "recycledLoads=3/3/3 refusedLoads=0 samples=${footprint.joinToString(" ")}")
    }

    @Test fun rendersTwentyFourMegapixelsWithBoundedSourcesAndStableEffectTileSeams() {
        val width = 6000
        val height = 4000
        val backingId = id(41)
        val tileId = id(42)
        val backingSize = ProPixelSize(32, 32)
        val tileSize = ProPixelSize(1024, 256)
        val backing = ProLayer("content://scratch-reference/24mp/backing", y = .55f, scale = .125f,
            sourceSize = backingSize, layerId = backingId)
        val patterned = ProLayer("content://scratch-reference/24mp/pattern",
            scale = tileSize.width.toFloat() / width, aspect = 4f, sourceSize = tileSize, layerId = tileId,
            effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.LAYER_CONTENT, tileId),
                listOf(ProEffectInstance(id(43), ProPixelEffect.INVERT))))
        val group = ProLayerNode.Group(id(44), "Tiled photo over backing",
            listOf(ProLayerNode.Layer(backingId), ProLayerNode.Layer(tileId)),
            compositing = ProGroupCompositing.PASS_THROUGH)
        val document = ProDocument(listOf(backing, patterned), background = ProBackground.TRANSPARENT,
            canvasSize = ProPixelSize(3000, 2000), layerTree = ProLayerTree(listOf(group)))

        fun raster(inputs: MutableList<Bitmap>, cancel: (() -> Unit)? = null): Bitmap =
            // The 6000×4000 target is internal renderer evidence. The document stays within the product export size.
            ProRaster.renderWithLoader(document, width, height, preview = false, cancel = cancel) { layer, _, _ ->
                val size = requireNotNull(layer.sourceSize)
                Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    inputs += bitmap
                    when (layer.layerId) {
                        backingId -> bitmap.eraseColor(Color.GREEN)
                        tileId -> {
                            val canvas = Canvas(bitmap)
                            val paint = Paint()
                            paint.color = Color.RED
                            canvas.drawRect(0f, 0f, 512f, 128f, paint)
                            paint.color = Color.BLUE
                            canvas.drawRect(512f, 0f, 1024f, 128f, paint)
                            paint.color = Color.argb(128, 0, 255, 0)
                            canvas.drawRect(0f, 128f, 512f, 256f, paint)
                        }
                        else -> error("Unexpected input ${layer.layerId}")
                    }
                }
            }

        val runtime = Runtime.getRuntime()
        fun heapSample(stage: String): String =
            "$stage.managed=${runtime.totalMemory() - runtime.freeMemory()} " +
                "$stage.native=${Debug.getNativeHeapAllocatedSize()}"
        val before = heapSample("before")
        val inputs = mutableListOf<Bitmap>()
        val started = SystemClock.elapsedRealtime()
        val output = raster(inputs)
        val elapsedMs = SystemClock.elapsedRealtime() - started
        val live = heapSample("liveOutput")
        val outputBytes = try {
            assertEquals(width, output.width)
            assertEquals(height, output.height)
            assertEquals(Bitmap.Config.ARGB_8888, output.config)
            assertTrue(output.hasAlpha())
            assertEquals(96_000_000, output.allocationByteCount)

            // At unit scale the pattern starts at (2488, 1872). Source tiles are 512×32.
            val xSeam = 2488 + 512
            val ySeam = 1872 + 4 * 32
            assertRgba(Color.CYAN, output.getPixel(xSeam - 1, 1900))
            assertRgba(Color.YELLOW, output.getPixel(xSeam, 1900))
            assertRgba(Color.CYAN, output.getPixel(2700, ySeam - 1))
            assertRgba(Color.argb(128, 255, 0, 255), output.getPixel(2700, ySeam))
            assertRgba(Color.rgb(128, 127, 128), output.getPixel(xSeam - 1, ySeam))
            assertRgba(Color.GREEN, output.getPixel(xSeam, ySeam))
            assertEquals(Color.TRANSPARENT, output.getPixel(3300, ySeam))
            assertEquals(Color.TRANSPARENT, output.getPixel(200, 200))
            output.allocationByteCount
        } finally {
            output.recycle()
        }
        val after = heapSample("afterRecycle")
        assertEquals(2, inputs.size)
        assertTrue(inputs.all { it.isRecycled })

        val cancelInputs = mutableListOf<Bitmap>()
        val stop = CancellationException("Cancel 24 MP raster after acquiring both bounded sources")
        assertSame(stop, assertThrows(CancellationException::class.java) {
            raster(cancelInputs) {
                if (cancelInputs.size == 2) throw stop
            }.recycle()
        })
        assertEquals(2, cancelInputs.size)
        assertTrue(cancelInputs.all { it.isRecycled })
        Log.i("GZProScratchProof", "internalRaster=${width}x${height} argbBytes=$outputBytes elapsedMs=$elapsedMs " +
            "recycledInputs=2/2 $before $live $after ${heapSample("afterCancel")}")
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

    private class LayerInputs(private val colors: Map<String, Int> = emptyMap()) {
        val acquiredIds = mutableListOf<String>()
        val bitmaps = mutableListOf<Bitmap>()

        fun load(layer: ProLayer): Bitmap {
            val layerId = requireNotNull(layer.layerId)
            acquiredIds += layerId
            return Bitmap.createBitmap(SOURCE.width, SOURCE.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(colors[layerId] ?: if (layerId == id(1)) GREEN else Color.BLUE)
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
