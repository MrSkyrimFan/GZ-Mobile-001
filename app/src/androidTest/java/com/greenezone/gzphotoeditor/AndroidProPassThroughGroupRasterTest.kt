package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withLayerTree
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPassThroughGroupRasterTest {
    @Test fun groupOpacityAndMaskMixThePremultipliedBackdropExactlyOnce() {
        val size = ProPixelSize(4, 4)
        val groupId = id(9)
        val selection = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0))
        ))
        val mask = ProGroupMask(id(20), groupId, size, selection)
        val group = ProLayerNode.Group(groupId, "Masked pass through",
            listOf(ProLayerNode.Layer(id(2))), opacity = .5f, mask = mask,
            compositing = ProGroupCompositing.PASS_THROUGH)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), group))
        val document = ProDocument(listOf(photo(1, size), photo(2, size)), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree)
        val isolated = document.withLayerTree(requireNotNull(tree.groupCompositing(groupId, ProGroupCompositing.ISOLATED)))
        val older = ProStore.encode(isolated)
        assertEquals(13, JSONObject(older).getInt("version"))
        assertEquals(older, ProStore.encode(requireNotNull(ProStore.decode(older))))

        val wire = ProStore.encode(document)
        assertEquals(23, JSONObject(wire).getInt("version"))
        val restored = requireNotNull(ProStore.decode(wire))
        assertEquals(document, restored)
        val export = ProRaster.renderWithLoader(restored, size.width, size.height, preview = false) { layer, _, _ ->
            Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (layer.layerId == id(1)) Color.argb(128, 255, 0, 0) else Color.BLUE)
            }
        }
        try {
            val bytes = ByteArrayOutputStream().use {
                assertTrue(export.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
            val pixels = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                for (row in 0 until 4) for (column in 0 until 4) {
                    // Half of the before red premultiplied channel (128) and half of opaque blue
                    // (255) give premultiplied channels 64 and 128 at alpha 192, respectively.
                    val expected = if (column < 2) Color.argb(192, 85, 0, 170)
                        else Color.argb(128, 255, 0, 0)
                    assertEquals("pixel ($column, $row)", expected, pixels.getPixel(column, row))
                }
            } finally { pixels.recycle() }
        } finally { export.recycle() }
    }

    @Test fun aClippedSiblingRequiresAnIsolatedGroupAndOldWireStaysCanonical() {
        val size = ProPixelSize(4, 4)
        val group = ProLayerNode.Group(id(9), "Clip base", listOf(ProLayerNode.Layer(id(1))))
        val clipped = ProLayerNode.Layer(id(2), clippingBase = group.id)
        val tree = ProLayerTree(listOf(group, clipped))
        assertFalse(tree.canPassThrough(group.id))
        assertNull(tree.groupCompositing(group.id, ProGroupCompositing.PASS_THROUGH))
        val document = ProDocument(listOf(photo(1, size), photo(2, size)), canvasSize = size, layerTree = tree)
        val before = ProStore.encode(document)
        val mutated = JSONObject(before)
        assertEquals(10, mutated.getInt("version"))
        val groupRecord = mutated.getJSONArray("layerTree").getJSONObject(0)
        assertFalse(groupRecord.has("compositing"))
        assertEquals(before, ProStore.encode(requireNotNull(ProStore.decode(before))))

        // Even an explicitly versioned mask owner cannot reinterpret pass-through backdrop alpha as a clip base.
        groupRecord.put("compositing", "PASS_THROUGH")
        mutated.put("version", 23)
        assertNull(ProStore.decode(mutated.toString()))
        val released = requireNotNull(tree.releaseClippingFrom(clipped.id))
        val direct = requireNotNull(released.groupCompositing(group.id, ProGroupCompositing.PASS_THROUGH))
        assertNull(direct.adjacentClipBase(clipped.id))
        assertNull(direct.clipTo(clipped.id, group.id))
        assertNull(requireNotNull(direct.groupOpacity(group.id, .5f)).ungroup(group.id))
    }

    private fun photo(number: Int, size: ProPixelSize) =
        ProLayer("content://fixture/pass-through/$number", layerId = id(number), sourceSize = size)

    private fun id(number: Int) = "25000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
