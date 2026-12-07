package com.greenezone.gzphotoeditor

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProArrangementAction
import com.greenezone.gzphotoeditor.editor.ProArrangementResult
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProLayerArrangement
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withLayerTree
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProArrangementGroupTest {
    @Test fun anIsolatedSiblingGroupMovesAsOneAndNestedOwnersRemainProtected() {
        val groupId = id(10)
        val tree = ProLayerTree(listOf(
            ProLayerNode.Group(groupId, "Two shapes", listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2)))),
            ProLayerNode.Layer(id(3))
        ))
        val original = ProDocument(listOf(shape(1, .25f, .5f, Color.RED),
            shape(2, .4f, .56f, Color.BLUE), shape(3, .75f, .25f, Color.GREEN)),
            background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(128, 128), layerTree = tree)
        val owners = setOf(groupId, id(3))
        val result = ProLayerArrangement.arrange(original, owners, ProArrangementAction.TOP, {}) { probe, size, cancel ->
            ProRaster.renderWithLoader(probe, size.width, size.height, preview = false, cancel = cancel) { _, _, _ ->
                error("The fixture contains only native shape layers")
            }
        } as ProArrangementResult.Applied
        val moved = result.document
        assertEquals(tree, moved.layerTree)
        assertEquals(original.layers.last(), moved.layers.last())
        assertEquals(.25f, moved.layers.first().y, .00001f)
        val firstDelta = moved.layers[0].y - original.layers[0].y
        val secondDelta = moved.layers[1].y - original.layers[1].y
        assertEquals(firstDelta, secondDelta, .00001f)
        assertEquals(original.layers.map { it.x }, moved.layers.map { it.x })

        assertNotNull(ProLayerArrangement.unavailable(original, setOf(id(1), id(3))))
        val locked = original.withLayerTree(requireNotNull(tree.lock(id(2), true)))
        assertNotNull(ProLayerArrangement.unavailable(locked, owners))
        val direct = original.withLayerTree(requireNotNull(tree.groupCompositing(groupId, ProGroupCompositing.PASS_THROUGH)))
        assertNotNull(ProLayerArrangement.unavailable(direct, owners))

        val fixed = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(0.0, .4, 1.0, 1.0))))
        val mask = ProGroupMask(id(30), groupId, requireNotNull(original.canvasSize), selection = fixed)
        val clipped = original.withLayerTree(requireNotNull(tree.groupMask(groupId, mask)))
        assertNull(ProLayerArrangement.unavailable(clipped, owners))
        val refused = ProLayerArrangement.arrange(clipped, owners, ProArrangementAction.TOP, {}) { probe, size, cancel ->
            ProRaster.renderWithLoader(probe, size.width, size.height, preview = false, cancel = cancel) { _, _, _ ->
                error("The fixture contains only native shape layers")
            }
        }
        assertTrue(refused is ProArrangementResult.Declined)
        assertEquals(mask, (clipped.layerTree?.node(groupId) as ProLayerNode.Group).mask)
        assertEquals(original.layers, clipped.layers)

        val outerId = id(11)
        val outer = ProLayerNode.Group(outerId, "Outer clipping mask", requireNotNull(clipped.layerTree).roots,
            mask = ProGroupMask(id(31), outerId, requireNotNull(original.canvasSize), selection = fixed))
        val nested = original.withLayerTree(ProLayerTree(listOf(outer)))
        assertNotNull(ProLayerArrangement.unavailable(nested, owners))
    }

    @Test fun plainGroupRotationDeclinesWhenItWouldExceedScratchBudget() {
        val source = ProPixelSize(128, 128)
        val large = ProPixelSize(3072, 3072)
        val small = ProPixelSize(2048, 2048)
        val group = ProLayerNode.Group(id(40), "Two photos",
            listOf(ProLayerNode.Layer(id(41)), ProLayerNode.Layer(id(42))))
        val photos = listOf(.375f, .625f).mapIndexed { index, x ->
            val layerId = id(41 + index)
            ProImageGeometry.recordImport(
                ProLayer("content://group-budget/photo/$index", name = "Photo $index", x = x, y = .5f,
                    scale = .25f, layerId = layerId),
                source, placementId = id(51 + index)
            )
        }
        val original = ProDocument(photos, canvasSize = large, layerTree = ProLayerTree(listOf(group)))
        assertTrue(ProMath.valid(original))
        assertTrue(ProRaster.supportsGroupComposition(original, large))
        val turned = original.copy(layers = photos.map { it.copy(x = .5f, y = it.x, rotationDegrees = 90f) })
        assertTrue(ProMath.valid(turned))
        assertFalse(ProRaster.supportsGroupComposition(turned, large))
        val refusal = ProLayerArrangement.transformGroup(original, group.id, 0, 0, 100, 90)
        assertEquals(ProArrangementResult.Declined("This group transform exceeds the current rendering budget."), refusal)
        val smallResult = ProLayerArrangement.transformGroup(original.copy(canvasSize = small), group.id, 0, 0, 100, 90)
        assertTrue(smallResult is ProArrangementResult.Applied)
        assertEquals(turned.layers, (smallResult as ProArrangementResult.Applied).document.layers)
        assertTrue(ProRaster.supportsGroupComposition(smallResult.document, small))
        assertEquals(photos, original.layers)
    }

    private fun shape(index: Int, x: Float, y: Float, color: Int) =
        ProLayer("", EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(width = .125f, height = .125f, color = color, filled = true)
        ))), name = "Shape $index", x = x, y = y, kind = ProLayerKind.SHAPE, layerId = id(index))

    private fun id(number: Int) = "65000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
