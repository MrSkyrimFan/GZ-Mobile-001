package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProGroupCacheParityTest {
    @Test fun ownedMasksKeepWarmProxyFinalParityAndReleaseCachesAcrossDocumentChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owned = mutableListOf<Uri>()
        try {
            val photoUri = source(context, owned, Color.BLUE)
            val clipUri = source(context, owned, Color.GREEN)
            val originalBytes = owned.associateWith { bytes(context, it) }
            fun identity(uri: Uri): ProMaskSourceRef {
                val opened = ProMaskSource.open(context, uri, SOURCE.edge, SOURCE.pixelCount)
                opened.bitmap.recycle()
                return opened.source
            }
            val photoIdentity = identity(photoUri)
            val clipIdentity = identity(clipUri)
            val firstStroke = ProMaskStroke(listOf(ProMaskPoint(.75f, .125f)), .0625f, 0)
            val secondStroke = ProMaskStroke(listOf(ProMaskPoint(.125f, .125f)), .0625f, 0)
            val maskA = ProPaintedMask(id(3), id(1), id(2), photoIdentity,
                coverage = ProMaskCoverage(listOf(firstStroke)))
            val photoA = ProLayer(photoUri.toString(), name = "Owned blue photo", scale = .5f,
                sourceSize = SOURCE, sourcePlacement = ProSourcePlacement(id(2), .5f, .5f, .5f),
                layerId = id(1), paintedMask = maskA, originalIdentity = photoIdentity)
            val photoB = photoA.copy(paintedMask = maskA.copy(
                coverage = ProMaskCoverage(listOf(firstStroke, secondStroke))))
            val clip = ProLayer(clipUri.toString(), name = "Green Group clip",
                x = .5f, y = .8125f, scale = .25f, sourceSize = SOURCE,
                sourcePlacement = ProSourcePlacement(id(5), .5f, .8125f, .25f),
                layerId = id(4), originalIdentity = clipIdentity)
            val groupId = id(6)
            val compositionMask = ProGroupMask(id(7), groupId, NATIVE, selection = ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 1.0)),
                ProSelectionOperation(ProSelectionCombine.SUBTRACT,
                    ProSelectionShape.Rectangle(.75, .75, 1.0, 1.0))
            )))
            val effectMask = ProGroupMask(id(8), groupId, NATIVE,
                coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, 0))))
            val invert = ProEffectInstance(id(9), ProPixelEffect.INVERT, maskId = effectMask.id,
                groupMask = effectMask)
            val shadow = ProEffectInstance(id(10), ProPixelEffect.NONE,
                amount = ProGroupShadow.amount(16), groupShadow = true)
            val effectOwner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId)
            val group = ProLayerNode.Group(groupId, "Owned mask stack",
                listOf(ProLayerNode.Layer(requireNotNull(photoA.layerId))), opacity = .5f,
                mask = compositionMask, effectStack = ProEffectStack(effectOwner, listOf(shadow, invert)))
            val tree = ProLayerTree(listOf(group,
                ProLayerNode.Layer(requireNotNull(clip.layerId), clippingBase = groupId)))
            val baseline = ProDocument(listOf(photoA, clip), background = ProBackground.TRANSPARENT,
                canvasSize = NATIVE, layerTree = tree)
            val changedPhoto = baseline.copy(layers = listOf(photoB, clip))
            val reversed = baseline.withLayerTree(ProLayerTree(listOf(
                group.copy(effectStack = ProEffectStack(effectOwner, listOf(invert, shadow))),
                ProLayerNode.Layer(requireNotNull(clip.layerId), clippingBase = groupId)
            )))
            assertTrue(ProMath.valid(baseline))
            assertTrue(ProMath.valid(changedPhoto))
            assertTrue(ProMath.valid(reversed))
            val nativeWarm = mutableMapOf<String, IntArray>()

            for (side in listOf(NATIVE.width, NATIVE.width / 2)) {
                val label = "$side px"
                val renderer = ProRaster.MaskStrokePreview(context, baseline, 0, side, side)
                var retained = emptyMap<Int, Bitmap>()
                fun warm(layer: ProLayer, addedHole: Boolean): IntArray =
                    renderer.render(layer, inspection = null) {}.useBitmap {
                        assertSamples(it, addedHole, shadowIsWhite = true)
                        pixels(it)
                    }
                try {
                    val a = warm(photoA, addedHole = false)
                    retained = retainedImages(renderer)
                    assertEquals("$label both prepared sources", setOf(0, 1), retained.keys)
                    assertTrue(retained.values.all { !it.isRecycled })
                    val b = warm(photoB, addedHole = true)
                    assertFalse("$label draft must change actual pixels", a.contentEquals(b))
                    assertRetained(label, retained, renderer)
                    val backToA = warm(photoA, addedHole = false)
                    assertArrayEquals("$label A/B/A coverage replay", a, backToA)
                    assertRetained(label, retained, renderer)

                    for ((document, expected) in listOf(baseline to a, changedPhoto to b)) {
                        ProRaster.renderBoundSources(context, document, side, side, preview = true).useBitmap {
                            assertArrayEquals("$label warm and fresh preview", expected, pixels(it))
                        }
                    }

                    val stopped = CancellationException("Cancel warmed Group composition")
                    var checks = 0
                    val caught = assertThrows(CancellationException::class.java) {
                        renderer.render(photoB, inspection = null) {
                            if (++checks == 8) throw stopped
                        }.recycle()
                    }
                    assertSame(stopped, caught)
                    assertEquals(8, checks)
                    assertRetained("$label canceled cache remains owned", retained, renderer)
                    assertArrayEquals("$label render after cancellation", a, warm(photoA, addedHole = false))
                    if (side == NATIVE.width) {
                        nativeWarm["A"] = a
                        nativeWarm["B"] = b
                    }
                } finally {
                    renderer.close()
                    assertTrue("$label close releases every retained image", retained.values.all { it.isRecycled })
                    assertTrue("$label close clears ownership", retainedImages(renderer).isEmpty())
                }

                // A different effect order is a different immutable document and cache lifetime.
                val next = ProRaster.MaskStrokePreview(context, reversed, 0, side, side)
                var replacement = emptyMap<Int, Bitmap>()
                try {
                    next.render(photoA, inspection = null) {}.useBitmap {
                        assertSamples(it, addedHole = false, shadowIsWhite = false)
                        val actual = pixels(it)
                        if (side == NATIVE.width) nativeWarm["reversed"] = actual
                        ProRaster.renderBoundSources(context, reversed, side, side, preview = true).useBitmap { fresh ->
                            assertArrayEquals("$label new document fresh preview", actual, pixels(fresh))
                        }
                    }
                    replacement = retainedImages(next)
                    assertEquals(setOf(0, 1), replacement.keys)
                    replacement.forEach { (index, image) ->
                        assertNotSame("$label new owner source $index", retained.getValue(index), image)
                        assertFalse(image.isRecycled)
                    }
                } finally {
                    next.close()
                    assertTrue("$label replacement close", replacement.values.all { it.isRecycled })
                    assertTrue(retainedImages(next).isEmpty())
                }
            }

            for ((label, document, addedHole) in listOf(
                Triple("A", baseline, false), Triple("B", changedPhoto, true), Triple("reversed", reversed, false)
            )) {
                ProRaster.renderOutput(context, document, NATIVE, preview = false).useBitmap { finalImage ->
                    assertSamples(finalImage, addedHole, shadowIsWhite = label != "reversed")
                    assertArrayEquals("$label warm native and final", nativeWarm.getValue(label), pixels(finalImage))
                    val png = ByteArrayOutputStream().use { output ->
                        assertTrue(finalImage.compress(Bitmap.CompressFormat.PNG, 100, output))
                        output.toByteArray()
                    }
                    requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size)).useBitmap { decoded ->
                        assertArrayEquals("$label independently decoded PNG", nativeWarm.getValue(label), pixels(decoded))
                        assertSamples(decoded, addedHole, shadowIsWhite = label != "reversed")
                    }
                }
            }
            assertEquals(compositionMask, (baseline.layerTree!!.node(groupId) as ProLayerNode.Group).mask)
            assertEquals(maskA, baseline.layers.first().paintedMask)
            for ((uri, original) in originalBytes) assertArrayEquals("Original $uri", original, bytes(context, uri))
        } finally {
            owned.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun brushCacheBoundsDecodesAndRetainsIndependentPreviewFinalPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owned = mutableListOf<Uri>()
        val sourceSize = ProPixelSize(1024, 1024)
        val canvasSize = ProPixelSize(640, 640)
        val cacheByteLimit = 8L * 1024 * 1024
        val colors = listOf(Color.BLACK, Color.RED, Color.GREEN, Color.BLUE,
            Color.WHITE, Color.YELLOW, Color.CYAN, Color.MAGENTA)
        try {
            val identities = mutableListOf<ProMaskSourceRef>()
            val photos = colors.mapIndexed { index, color ->
                val uri = source(context, owned, color, sourceSize)
                assertEquals(sourceSize, ProImageGeometry.sourceSize(context.contentResolver, uri))
                val opened = ProMaskSource.open(context, uri, sourceSize.edge, sourceSize.pixelCount)
                opened.bitmap.useBitmap {
                    assertEquals(1024, it.width)
                    assertEquals(1024, it.height)
                    assertEquals(color, it.getPixel(512, 512))
                }
                identities += opened.source
                ProImageGeometry.recordImport(
                    ProLayer(uri.toString(), name = "Cache photo ${index + 1}", layerId = id(100 + index),
                        originalIdentity = opened.source,
                        mask = if (index < 4) null else ProSelection(ProSelectionKind.RECTANGLE,
                            centerX = .25f, width = .5f, height = 1f)),
                    sourceSize, placementId = id(120 + index))
            }
            val originalBytes = owned.associateWith { bytes(context, it) }
            val drawing = ProLayer("", name = "Middle drawing", kind = ProLayerKind.DRAWING, layerId = id(140))
            val drawingIndex = 4
            val layers = photos.take(4) + drawing + photos.drop(4)
            val group = ProLayerNode.Group(id(141), "Bounded brush sources",
                layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) })
            val baseline = ProDocument(layers, background = ProBackground.TRANSPARENT,
                canvasSize = canvasSize, layerTree = ProLayerTree(listOf(group)))
            val reordered = baseline.withLayerTree(ProLayerTree(listOf(group.copy(
                children = group.children.dropLast(2) + group.children.takeLast(2).reversed()
            ))))
            val strokeA = InkStroke(listOf(BrushPoint(.125f, .5f), BrushPoint(.875f, .5f)),
                color = Color.RED, thickness = .125f, opacity = 1f)
            val strokeB = strokeA.copy(color = Color.YELLOW)
            fun committed(document: ProDocument, stroke: InkStroke) = document.copy(
                layers = document.layers.mapIndexed { index, layer ->
                    if (index == drawingIndex) layer.withBrushStroke(stroke) else layer
                })
            val paintedA = committed(baseline, strokeA)
            val paintedB = committed(baseline, strokeB)
            val paintedReordered = committed(reordered, strokeA)
            for (document in listOf(baseline, reordered, paintedA, paintedB, paintedReordered)) {
                assertTrue(ProMath.valid(document))
            }
            for (document in listOf(baseline, paintedReordered)) {
                assertEquals(document, ProStore.decode(ProStore.encode(document)))
            }
            val photoColors = photos.mapIndexed { index, layer -> requireNotNull(layer.layerId) to colors[index] }.toMap()
            val photoIndices = layers.indices.filter { it != drawingIndex }.toSet()
            val nativeWarm = mutableMapOf<String, IntArray>()

            fun assertBrushSamples(image: Bitmap, strokeColor: Int, topColor: Int) {
                assertTrue(image.width == 640 || image.width == 320)
                assertEquals(image.width, image.height)
                // Interior witnesses: the left-half masks occlude the stroke; the right
                // half exposes the middle drawing and the blue lower photo independently.
                assertEquals("Upper photo occludes the brush", topColor, image.getPixel(image.width / 4, image.height / 2))
                assertEquals("Middle brush over the lower photo", strokeColor,
                    image.getPixel(image.width * 3 / 4, image.height / 2))
                assertEquals("Lower photo outside the brush", Color.BLUE,
                    image.getPixel(image.width * 3 / 4, image.height / 4))
                assertEquals("Upper photo outside the brush", topColor,
                    image.getPixel(image.width / 4, image.height / 4))
            }

            fun assertPreparedSources(label: String, renderer: ProRaster.BrushPreview,
                document: ProDocument, expectedSide: Int): Map<Int, Bitmap> {
                val actual = retainedImages(renderer)
                assertEquals("$label all eight photo sources", photoIndices, actual.keys)
                val decoded = retainedDecodedSizes(renderer)
                assertEquals(actual.keys, decoded.keys)
                var allocation = 0L
                for ((index, image) in actual) {
                    assertFalse(image.isRecycled)
                    assertEquals(Bitmap.Config.ARGB_8888, image.config)
                    assertEquals(expectedSide, image.width)
                    assertEquals(expectedSide, image.height)
                    assertEquals(ProPixelSize(expectedSide, expectedSide), decoded.getValue(index))
                    allocation += image.allocationByteCount.toLong()
                    val color = photoColors.getValue(requireNotNull(document.layers[index].layerId))
                    assertTrue("$label unchanged decoded source $index", pixels(image).all { it == color })
                }
                assertTrue("$label real retained allocation $allocation", allocation <= cacheByteLimit)
                assertEquals(expectedSide.toLong() * expectedSide * 4 * photos.size, allocation)
                return actual
            }

            for (side in listOf(640, 320)) {
                val label = "$side px brush"
                val (edge, decodePixels) = ProRaster.imageDecodeBudget(photos.first(), side, side, preview = true)
                val ordinarySide = if (side == 640) 832 else 416
                val retainedSide = if (side == 640) 512 else 416
                assertEquals(ordinarySide, edge)
                assertEquals(if (side == 640) 819_200L else 250_000L, decodePixels)
                assertEquals(262_144L, cacheByteLimit / 4 / photos.size)
                // Observe a real ordinary decode independently of the bounded preview cache.
                ProMaskSource.open(context, owned.first(), edge, decodePixels, identities.first()).bitmap.useBitmap {
                    assertEquals(ordinarySide, it.width)
                    assertEquals(ordinarySide, it.height)
                    assertEquals(Color.BLACK, it.getPixel(ordinarySide / 2, ordinarySide / 2))
                }
                if (side == 640) assertTrue(retainedSide < ordinarySide)
                val renderer = ProRaster.BrushPreview(context.contentResolver, baseline, drawingIndex, side, side, context)
                var retained = emptyMap<Int, Bitmap>()
                fun warm(stroke: InkStroke): IntArray = renderer.render(stroke) {}.useBitmap {
                    assertBrushSamples(it, stroke.color, Color.MAGENTA)
                    pixels(it)
                }
                try {
                    val a = warm(strokeA)
                    retained = assertPreparedSources(label, renderer, baseline, retainedSide)
                    val b = warm(strokeB)
                    assertFalse("$label actual brush pixels change", a.contentEquals(b))
                    assertRetained(label, retained, renderer)
                    assertPreparedSources(label, renderer, baseline, retainedSide)
                    assertArrayEquals("$label warm A/B/A", a, warm(strokeA))
                    assertRetained(label, retained, renderer)
                    assertPreparedSources(label, renderer, baseline, retainedSide)

                    for ((document, expected) in listOf(paintedA to a, paintedB to b)) {
                        ProRaster.renderBoundSources(context, document, side, side, preview = true).useBitmap {
                            assertArrayEquals("$label bounded and ordinary preview", expected, pixels(it))
                        }
                    }
                    val stopped = CancellationException("Cancel bounded brush cache")
                    var checks = 0
                    val caught = assertThrows(CancellationException::class.java) {
                        renderer.render(strokeB) { if (++checks == 8) throw stopped }.recycle()
                    }
                    assertSame(stopped, caught)
                    assertEquals(8, checks)
                    assertRetained("$label canceled cache", retained, renderer)
                    assertPreparedSources("$label canceled cache", renderer, baseline, retainedSide)
                    assertArrayEquals("$label reuse after cancellation", a, warm(strokeA))
                    assertRetained("$label recovered cache", retained, renderer)
                    assertPreparedSources("$label recovered cache", renderer, baseline, retainedSide)
                    if (side == 640) {
                        nativeWarm["A"] = a
                        nativeWarm["B"] = b
                    }
                } finally {
                    renderer.close()
                    assertTrue("$label recycles every retained source", retained.values.all { it.isRecycled })
                    assertTrue(retainedImages(renderer).isEmpty())
                }

                // Reordering changes the immutable source owner and requires a fresh cache.
                val next = ProRaster.BrushPreview(context.contentResolver, reordered, drawingIndex, side, side, context)
                var replacement = emptyMap<Int, Bitmap>()
                try {
                    next.render(strokeA) {}.useBitmap {
                        assertBrushSamples(it, Color.RED, Color.CYAN)
                        val actual = pixels(it)
                        if (side == 640) nativeWarm["reordered"] = actual
                        ProRaster.renderBoundSources(context, paintedReordered, side, side, preview = true).useBitmap { fresh ->
                            assertArrayEquals("$label reordered ordinary preview", actual, pixels(fresh))
                        }
                    }
                    replacement = assertPreparedSources("$label new owner", next, reordered, retainedSide)
                    replacement.forEach { (index, image) ->
                        assertNotSame("$label new source $index", retained.getValue(index), image)
                    }
                } finally {
                    next.close()
                    assertTrue(replacement.values.all { it.isRecycled })
                    assertTrue(retainedImages(next).isEmpty())
                }
            }

            for ((label, document) in listOf("A" to paintedA, "B" to paintedB, "reordered" to paintedReordered)) {
                ProRaster.renderOutput(context, document, canvasSize, preview = false).useBitmap { finalImage ->
                    val strokeColor = if (label == "B") Color.YELLOW else Color.RED
                    val topColor = if (label == "reordered") Color.CYAN else Color.MAGENTA
                    assertBrushSamples(finalImage, strokeColor, topColor)
                    assertArrayEquals("$label native warm and final", nativeWarm.getValue(label), pixels(finalImage))
                    val png = ByteArrayOutputStream().use { output ->
                        assertTrue(finalImage.compress(Bitmap.CompressFormat.PNG, 100, output))
                        output.toByteArray()
                    }
                    requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size)).useBitmap { decoded ->
                        assertBrushSamples(decoded, strokeColor, topColor)
                        assertArrayEquals("$label independent PNG", nativeWarm.getValue(label), pixels(decoded))
                    }
                }
            }
            assertTrue(baseline.layers[drawingIndex].edits.creative.strokes.isEmpty())
            assertEquals(group, baseline.layerTree!!.node(group.id))
            for ((uri, original) in originalBytes) assertArrayEquals("Original $uri", original, bytes(context, uri))
        } finally {
            owned.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    // Geometry is authored on a 128 px artboard: blue photo [32,96), shadow offset (16,16),
    // green clip [48,80) x [88,120). Every witness is strictly inside a known constant region.
    private fun assertSamples(image: Bitmap, addedHole: Boolean, shadowIsWhite: Boolean) {
        assertTrue(image.width == 128 || image.width == 64)
        assertEquals(image.width, image.height)
        fun at(x: Int, y: Int) = image.getPixel(x * image.width / 128, y * image.height / 128)
        fun faded(color: Int) = (color and 0x00ffffff) or (128 shl 24)
        assertEquals("Outside all contributions", Color.TRANSPARENT, at(20, 20))
        assertEquals("Persistent photo-mask hole", Color.TRANSPARENT, at(80, 40))
        assertEquals("Changing photo-mask coverage", if (addedHole) Color.TRANSPARENT else faded(Color.YELLOW), at(40, 40))
        assertEquals("Independent effect-mask hole keeps blue", faded(Color.BLUE), at(64, 64))
        assertEquals("Group Invert affects covered photo", faded(Color.YELLOW), at(40, 64))
        assertEquals("Ordered expanding-effect halo",
            faded(if (shadowIsWhite) Color.WHITE else Color.BLACK), at(104, 64))
        assertEquals("Clip recolors existing halo only", faded(Color.GREEN), at(64, 104))
        assertEquals("Independent Group mask removes lower-right halo", Color.TRANSPARENT, at(100, 104))
        assertEquals("Clip overhang cannot add alpha", Color.TRANSPARENT, at(64, 116))
        assertEquals("Beyond expanding effect", Color.TRANSPARENT, at(116, 64))
    }

    private fun source(context: Context, owned: MutableList<Uri>, color: Int,
        size: ProPixelSize = SOURCE): Uri {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-cache-" + UUID.randomUUID().toString().take(8) + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        owned += uri
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).useBitmap { bitmap ->
            bitmap.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun bytes(context: Context, uri: Uri): ByteArray =
        requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }

    // Observe real private owners without a production hook or timing-based inference.
    private fun retainedImages(renderer: Any): Map<Int, Bitmap> {
        fun field(owner: Any, name: String): Any =
            requireNotNull(owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner))
        val images = field(renderer, "images")
        val retained = field(images, "retained") as Map<*, *>
        return retained.entries.associate { (index, image) ->
            (index as Int) to (field(requireNotNull(image), "bitmap") as Bitmap)
        }
    }

    private fun retainedDecodedSizes(renderer: ProRaster.BrushPreview): Map<Int, ProPixelSize> {
        fun field(owner: Any, name: String): Any =
            requireNotNull(owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner))
        val retained = field(field(renderer, "images"), "retained") as Map<*, *>
        return retained.entries.associate { (index, image) ->
            (index as Int) to (field(requireNotNull(image), "decodedSize") as ProPixelSize)
        }
    }

    private fun assertRetained(label: String, expected: Map<Int, Bitmap>, renderer: Any) {
        val actual = retainedImages(renderer)
        assertEquals(label, expected.keys, actual.keys)
        expected.forEach { (index, bitmap) ->
            assertSame("$label source $index", bitmap, actual.getValue(index))
            assertFalse("$label source $index remains live", bitmap.isRecycled)
        }
    }

    private fun pixels(image: Bitmap): IntArray = IntArray(image.width * image.height).also {
        image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
    }
    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try { block(this) } finally { recycle() }
    private fun id(value: Int): String = "f031cace-0000-4000-8000-" + value.toString().padStart(12, '0')
    private companion object {
        val SOURCE = ProPixelSize(64, 64)
        val NATIVE = ProPixelSize(128, 128)
    }
}
