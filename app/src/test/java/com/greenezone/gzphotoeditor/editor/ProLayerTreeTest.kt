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

    @Test fun groupMovementSwapsCompleteSiblingClipUnitsWithoutReparenting() {
        val group = ProLayerNode.Group(id(20), "Masked", listOf(layer(1), layer(2)),
            opacity = .5f, mask = ProGroupMask(id(21), id(20), ProPixelSize(64, 64)))
        val groupClip = layer(3).copy(clippingBase = group.id)
        val neighbor = layer(4)
        val neighborClip = layer(5).copy(clippingBase = neighbor.id)
        val parent = ProLayerNode.Group(id(22), "Parent", listOf(group, groupClip, neighbor, neighborClip))
        val tree = ProLayerTree(listOf(parent, layer(6), layer(7)))
        assertNull(tree.moveGroupStack(group.id, -1))
        val moved = requireNotNull(tree.moveGroupStack(group.id, 1))
        val updated = moved.node(parent.id) as ProLayerNode.Group
        assertEquals(listOf(neighbor, neighborClip, group, groupClip), updated.children)
        assertEquals(listOf(id(4), id(5), id(1), id(2), id(3), id(6), id(7)), moved.paintOrder)
        assertEquals(group, moved.node(group.id))
        assertEquals(groupClip, moved.node(groupClip.id))
        assertEquals(neighborClip, moved.node(neighborClip.id))
        assertNull(moved.moveGroupStack(group.id, 1))
        assertEquals(tree, moved.moveGroupStack(group.id, -1))
        assertNull(moved.moveGroupStack(neighbor.id, -1))

        val ordinary = requireNotNull(moved.move(id(7), -1))
        assertEquals(updated, ordinary.node(parent.id))
        assertEquals(listOf(id(4), id(5), id(1), id(2), id(3), id(7), id(6)), ordinary.paintOrder)
    }

    @Test fun groupMovementRefusesLocksAnywhereInEitherUnit() {
        val group = ProLayerNode.Group(id(20), "Main", listOf(layer(1)))
        val groupClip = layer(2).copy(clippingBase = group.id)
        val nested = ProLayerNode.Group(id(21), "Nested", listOf(layer(3)))
        val neighbor = ProLayerNode.Group(id(22), "Other", listOf(nested), compositing = ProGroupCompositing.PASS_THROUGH)
        val tree = ProLayerTree(listOf(group, groupClip, neighbor))
        val moved = requireNotNull(tree.moveGroupStack(group.id, 1))
        assertEquals(listOf(neighbor, group, groupClip), moved.roots)
        for (locked in listOf(group.id, id(1), groupClip.id, neighbor.id, nested.id, id(3))) {
            val variant = requireNotNull(tree.lock(locked, true))
            assertNull(variant.moveGroupStack(group.id, 1))
        }
        val base = layer(4)
        val lockedClip = layer(5).copy(clippingBase = base.id, locked = true)
        val withLockedPrevious = ProLayerTree(listOf(base, lockedClip, group, groupClip))
        assertNull(withLockedPrevious.moveGroupStack(group.id, -1))
        assertNull(tree.moveGroupStack(group.id, 2))
    }

    @Test fun adjacentLeafMovesThroughEitherGroupEdgeWithoutChangingPaintOrderOrStableOwners() {
        val lower = layer(1)
        val upper = layer(4)
        val mask = ProGroupMask(id(21), id(20), ProPixelSize(64, 64))
        val child = layer(2)
        val childClip = layer(3).copy(clippingBase = child.id)
        val group = ProLayerNode.Group(id(20), "Masked", listOf(child, childClip), opacity = .5f, mask = mask)
        val ancestor = ProLayerNode.Group(id(22), "Outer", listOf(lower, group, upper))
        val untouched = layer(5)
        val original = ProLayerTree(listOf(ancestor, untouched))

        val moveLower = ProLayerParentMove(lower.id, group.id, ProLayerParentDirection.INTO_ABOVE)
        val insertedBottom = requireNotNull(original.reparentLayer(moveLower))
        val leaveOuter = ProLayerParentMove(lower.id, ancestor.id, ProLayerParentDirection.OUT_BELOW)
        assertEquals(listOf(moveLower, leaveOuter), original.parentMoves(lower.id))
        val leftOuter = requireNotNull(original.reparentLayer(leaveOuter))
        assertEquals(listOf(lower, ancestor.copy(children = listOf(group, upper)), untouched), leftOuter.roots)
        assertEquals(original.paintOrder, leftOuter.paintOrder)
        assertEquals(original.paintOrder, insertedBottom.paintOrder)
        assertEquals(ancestor.copy(children = listOf(group.copy(children = listOf(lower, child, childClip)), upper)),
            insertedBottom.node(ancestor.id))
        assertTrue(insertedBottom.node(lower.id) === lower)
        assertTrue(insertedBottom.node(childClip.id) === childClip)
        assertEquals(untouched, insertedBottom.roots.last())
        val leaveBelow = ProLayerParentMove(lower.id, group.id, ProLayerParentDirection.OUT_BELOW)
        assertEquals(original, insertedBottom.reparentLayer(leaveBelow))
        assertNull(insertedBottom.reparentLayer(leaveBelow.copy(layerId = child.id)))

        val moveUpper = ProLayerParentMove(upper.id, group.id, ProLayerParentDirection.INTO_BELOW)
        val insertedTop = requireNotNull(original.reparentLayer(moveUpper))
        assertEquals(original.paintOrder, insertedTop.paintOrder)
        assertEquals(group.copy(children = listOf(child, childClip, upper)), insertedTop.node(group.id))
        assertEquals(mask, (insertedTop.node(group.id) as ProLayerNode.Group).mask)
        val leaveAbove = moveUpper.copy(direction = ProLayerParentDirection.OUT_ABOVE)
        assertEquals(original, insertedTop.reparentLayer(leaveAbove))
        assertNull(insertedTop.reparentLayer(leaveBelow.copy(layerId = upper.id)))
        assertNull(original.reparentLayer(moveUpper.copy(direction = ProLayerParentDirection.INTO_ABOVE)))
    }

    @Test fun groupEdgeMovesRefuseHiddenLocksClipDependenciesAndDeparturesThatWouldEmptyTheGroup() {
        val moving = layer(1)
        val child = layer(2)
        val group = ProLayerNode.Group(id(20), "Group", listOf(child))
        val direct = ProLayerParentMove(moving.id, group.id, ProLayerParentDirection.INTO_ABOVE)
        val impossibleCases = listOf(
            listOf(moving, group.copy(visible = false)),
            listOf(moving, group.copy(compositing = ProGroupCompositing.PASS_THROUGH)),
            listOf(moving, group.copy(children = listOf(child.copy(locked = true)))),
            listOf(moving, group.copy(locked = true)),
            listOf(moving.copy(locked = true), group),
            listOf(moving, layer(3).copy(clippingBase = moving.id), group),
            listOf(moving, group, layer(3).copy(clippingBase = group.id)),
            listOf(layer(3), moving.copy(clippingBase = id(3)), group),
            listOf(ProLayerNode.Group(id(21), "Hidden outer", listOf(moving, group), visible = false))
        )
        for (nodes in impossibleCases) {
            val tree = ProLayerTree(nodes)
            assertNull(tree.reparentLayer(direct))
            assertFalse(direct in tree.parentMoves(moving.id))
            assertEquals(nodes, tree.roots)
        }
        val oneChild = ProLayerTree(listOf(moving, group))
        val leave = ProLayerParentMove(child.id, group.id, ProLayerParentDirection.OUT_BELOW)
        assertNull(oneChild.reparentLayer(leave))
        assertTrue(oneChild.parentMoves(child.id).isEmpty())
        val clippingGroup = group.copy(children = listOf(moving, child))
        val outsideClip = layer(3).copy(clippingBase = group.id)
        assertNull(ProLayerTree(listOf(clippingGroup, outsideClip))
            .reparentLayer(direct.copy(direction = ProLayerParentDirection.OUT_BELOW)))
    }

    @Test fun adjustmentCannotCrossOrReceiveAChangedGroupBackdropThroughTheDocumentRoutes() {
        val moving = layer(1)
        val child = layer(2)
        val group = ProLayerNode.Group(id(20), "Folder", listOf(child))
        val tree = ProLayerTree(listOf(moving, group))
        fun document(lowerKind: ProLayerKind, upperKind: ProLayerKind) = ProDocument(listOf(
            ProLayer("", name = "First", layerId = moving.id, kind = lowerKind),
            ProLayer("", name = "Second", layerId = child.id, kind = upperKind)
        ), layerTree = tree)
        assertEquals(1, document(ProLayerKind.SHAPE, ProLayerKind.SHAPE).layerParentMoves(moving.id).size)
        assertTrue(document(ProLayerKind.ADJUSTMENT, ProLayerKind.SHAPE).layerParentMoves(moving.id).isEmpty())
        assertTrue(document(ProLayerKind.SHAPE, ProLayerKind.ADJUSTMENT).layerParentMoves(moving.id).isEmpty())
    }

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

    @Test fun adjacentClipBaseUsesStableSameScopeOwnershipForLeavesAndGroups() {
        val middle = ProLayerNode.Group(id(8), "Nested", listOf(layer(4), layer(5)))
        val initial = ProLayerTree(listOf(layer(1), layer(2).copy(clippingBase = id(1)), layer(3), middle, layer(6)))
        assertNull(initial.adjacentClipBase(id(1)))
        assertNull(initial.adjacentClipBase(id(4)))
        assertNull(initial.adjacentClipBase(id(8)))
        assertNull(initial.adjacentClipBase(id(99)))
        assertEquals(id(1), initial.adjacentClipBase(id(2)))
        assertEquals(id(1), initial.adjacentClipBase(id(3)))
        assertEquals(id(4), initial.adjacentClipBase(id(5)))
        assertEquals(id(8), initial.adjacentClipBase(id(6)))

        assertNull(initial.clipTo(id(3), id(2)))
        assertNull(initial.clipTo(id(4), id(3)))
        val amended = requireNotNull(initial.clipTo(id(3), initial.adjacentClipBase(id(3))))
        assertEquals(layer(3).copy(clippingBase = id(1)), amended.node(id(3)))
        assertEquals(initial.paintOrder, amended.paintOrder)
        assertEquals(middle, amended.node(id(8)))
        assertEquals(layer(1), amended.node(id(1)))
        assertNull(amended.releaseClippingFrom(id(1)))
        assertNull(amended.releaseClippingFrom(id(8)))
        assertNull(amended.releaseClippingFrom(id(99)))
    }

    @Test fun ownLeafLockCanBeClearedButAncestorLockBlocksBothCommands() {
        val parent = ProLayerNode.Group(id(5), "Parent", listOf(layer(1), layer(2).copy(clippingBase = id(1))))
        val original = ProLayerTree(listOf(parent, layer(3)))
        val ownLock = requireNotNull(original.lock(id(2), true))
        assertFalse(ownLock.canEdit(id(2)))
        assertTrue(ownLock.canChangeLock(id(2)))
        assertTrue(ownLock.canEdit(id(1)))
        assertTrue(ownLock.canEdit(id(5)))
        assertNull(ownLock.adjacentClipBase(id(2)))
        assertNull(ownLock.releaseClippingFrom(id(2)))
        assertNull(ownLock.clipTo(id(2), id(1)))
        assertNull(ownLock.move(id(2), -1))
        assertEquals(original.paintOrder, ownLock.paintOrder)
        assertEquals(original, ownLock.lock(id(2), false))

        val inherited = requireNotNull(ownLock.lock(id(5), true))
        assertFalse(inherited.canEdit(id(2)))
        assertFalse(inherited.canChangeLock(id(2)))
        assertNull(inherited.lock(id(2), false))
        assertNull(inherited.adjacentClipBase(id(2)))
        assertNull(inherited.releaseClippingFrom(id(2)))
        assertEquals(ownLock, inherited.lock(id(5), false))
        assertEquals(layer(3), inherited.node(id(3)))

        val lockedBase = requireNotNull(original.lock(id(1), true))
        assertEquals(id(1), lockedBase.adjacentClipBase(id(2)))
        val released = requireNotNull(lockedBase.releaseClippingFrom(id(2)))
        assertEquals(lockedBase.node(id(1)), released.node(id(1)))
        assertEquals(layer(2), released.node(id(2)))
    }

    @Test fun releaseClearsOnlyTheUnlockedSuffixAndKeepsOtherGroupsAndRunsExact() {
        val edited = ProLayerNode.Group(id(8), "Edited", listOf(layer(1),
            layer(2).copy(clippingBase = id(1)), layer(3).copy(clippingBase = id(1)),
            layer(4).copy(clippingBase = id(1)), layer(5), layer(6).copy(clippingBase = id(5))), opacity = .5f)
        val untouched = ProLayerNode.Group(id(10), "Other", listOf(layer(7), layer(9).copy(clippingBase = id(7))))
        val initial = ProLayerTree(listOf(edited, untouched, layer(11).copy(clippingBase = id(10))))
        val blocked = requireNotNull(initial.lock(id(4), true))
        assertNull(blocked.releaseClippingFrom(id(3)))
        assertEquals(layer(3).copy(clippingBase = id(1)), blocked.node(id(3)))
        assertEquals(layer(4).copy(locked = true, clippingBase = id(1)), blocked.node(id(4)))

        val released = requireNotNull(initial.releaseClippingFrom(id(3)))
        assertEquals(initial.paintOrder, released.paintOrder)
        assertEquals(edited.copy(children = listOf(layer(1), layer(2).copy(clippingBase = id(1)),
            layer(3), layer(4), layer(5), layer(6).copy(clippingBase = id(5)))), released.node(id(8)))
        assertEquals(untouched, released.node(id(10)))
        assertEquals(initial.node(id(11)), released.node(id(11)))
        assertNull(released.releaseClippingFrom(id(3)))
        assertEquals(id(3), released.adjacentClipBase(id(4)))
    }

    @Test fun isolatedInvertCannotEscapeItsGroupOrBeDiscardedByTopologyEdits() {
        val child = ProLayerNode.Group(id(20), "Edited", listOf(layer(1)))
        val neighbor = ProLayerNode.Group(id(21), "Neighbor", listOf(layer(2)))
        val parent = ProLayerNode.Group(id(22), "Parent", listOf(child, neighbor))
        val tree = ProLayerTree(listOf(parent, layer(3)))
        val invert = ProEffectInstance(id(23), ProPixelEffect.INVERT, enabled = false)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, child.id), listOf(invert))
        assertNull(tree.groupEffectStack(neighbor.id, stack))
        assertNull(tree.lock(parent.id, true)?.groupEffectStack(child.id, stack))
        val revised = requireNotNull(tree.groupEffectStack(child.id, stack))
        assertEquals(neighbor, revised.node(neighbor.id))
        assertEquals(stack, (revised.node(child.id) as ProLayerNode.Group).effectStack)
        assertFalse(revised.canPassThrough(child.id))
        assertNull(revised.groupCompositing(child.id, ProGroupCompositing.PASS_THROUGH))
        assertNull(revised.ungroup(child.id))
        val restored = requireNotNull(revised.groupEffectStack(child.id, null))
        assertEquals(tree, restored)
        assertTrue(restored.canPassThrough(child.id))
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
