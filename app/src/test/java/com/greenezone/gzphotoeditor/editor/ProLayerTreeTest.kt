package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProLayerTreeTest {
    private fun id(index: Int) = "00000000-0000-0000-0000-" + index.toString(16).padStart(12, '0')
    private fun layer(index: Int) = ProLayerNode.Layer(id(index))

    @Test fun adjacentGroupingAndUngroupingRetainOrderAndIds() {
        val original = ProLayerTree(listOf(layer(1), layer(2), layer(3), layer(4)))
        val grouped = requireNotNull(original.group(setOf(id(3), id(2)), id(5), "Portrait"))
        val detached = grouped.roots[1] as ProLayerNode.Group
        assertEquals(listOf(id(2), id(3)), detached.children.map(ProLayerNode::id))
        assertEquals(original.paintOrder, grouped.paintOrder)
        assertEquals(original.roots, requireNotNull(grouped.ungroup(id(5))).roots)
        assertNull(original.group(setOf(id(1), id(3)), id(5), "Nonadjacent"))
    }

    @Test fun editsStayInOneSiblingListAndInheritGroupLock() {
        val locked = ProLayerNode.Group(id(4), "Locked",
            listOf(ProLayerNode.Group(id(5), "Inner", listOf(layer(1), layer(2)))), locked = true)
        val tree = ProLayerTree(listOf(locked, layer(3)))
        assertFalse(tree.canEdit(id(1)))
        assertFalse(tree.canEdit(id(5)))
        assertTrue(tree.canEdit(id(3)))
        assertNull(tree.group(setOf(id(1), id(3)), id(6), "Moved"))
        assertNull(tree.move(id(2), -1))
        assertNull(tree.ungroup(id(4)))
    }

    @Test fun clippingStaysWithItsExactAdjacentBaseThroughValidMoves() {
        val initial = ProLayerTree((1..4).map(::layer))
        val clipped = requireNotNull(requireNotNull(initial.clipTo(id(2), id(1))).clipTo(id(3), id(1)))
        assertNull(clipped.move(id(1), 1))
        assertNull(clipped.move(id(4), -1))
        assertNull(clipped.group(setOf(id(2), id(3)), id(5), "Without base"))
        val reordered = requireNotNull(clipped.move(id(3), -1))
        assertEquals(listOf(id(1), id(3), id(2), id(4)), reordered.paintOrder)
        assertEquals(id(1), (reordered.roots[1] as ProLayerNode.Layer).clippingBase)
        val grouped = requireNotNull(clipped.group(setOf(id(1), id(2), id(3)), id(5), "With base"))
        assertEquals(clipped.paintOrder, grouped.paintOrder)
        assertNull(grouped.clipTo(id(4), id(1)))
    }

    @Test fun rejectsInvalidIdentityAndExcessNestingBeforePublishingTree() {
        assertThrows(IllegalArgumentException::class.java) {
            ProLayerTree(listOf(layer(1), ProLayerNode.Group(id(1), "Duplicate", listOf(layer(2)))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProLayerTree((1..13).map(::layer))
        }
        var child: ProLayerNode = layer(1)
        repeat(5) { child = ProLayerNode.Group(id(it + 5), "Nested", listOf(child)) }
        assertThrows(IllegalArgumentException::class.java) { ProLayerTree(listOf(child)) }
        assertTrue(ProLayerTree(emptyList()).paintOrder.isEmpty())
    }

    @Test fun ownsInputListsAndDoesNotReorderOtherGroups() {
        val children = mutableListOf<ProLayerNode>(layer(1), layer(2))
        val root = mutableListOf<ProLayerNode>(ProLayerNode.Group(id(3), "First", children), layer(4))
        val tree = ProLayerTree(root)
        root.clear()
        children.clear()
        val moved = requireNotNull(tree.move(id(1), 1))
        assertEquals(listOf(id(2), id(1), id(4)), moved.paintOrder)
        assertEquals(listOf(id(1), id(2), id(4)), tree.paintOrder)
        assertEquals(layer(4), moved.roots[1])
    }
}
