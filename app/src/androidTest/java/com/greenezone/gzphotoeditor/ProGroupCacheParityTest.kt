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

    private fun source(context: Context, owned: MutableList<Uri>, color: Int): Uri {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-cache-" + UUID.randomUUID().toString().take(8) + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        owned += uri
        Bitmap.createBitmap(SOURCE.width, SOURCE.height, Bitmap.Config.ARGB_8888).useBitmap { bitmap ->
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
    private fun retainedImages(renderer: ProRaster.MaskStrokePreview): Map<Int, Bitmap> {
        fun field(owner: Any, name: String): Any =
            requireNotNull(owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner))
        val images = field(renderer, "images")
        val retained = field(images, "retained") as Map<*, *>
        return retained.entries.associate { (index, image) ->
            (index as Int) to (field(requireNotNull(image), "bitmap") as Bitmap)
        }
    }

    private fun assertRetained(label: String, expected: Map<Int, Bitmap>, renderer: ProRaster.MaskStrokePreview) {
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
