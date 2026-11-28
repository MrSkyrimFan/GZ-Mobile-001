package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.ADD
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.REPLACE
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.SUBTRACT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSavedSelectionsTest {
    private val rectangle = ProSelectionShape.Rectangle(.25, .25, .75, .75)
    private val hole = ProSelectionShape.Ellipse(.4, .4, .6, .6)
    private val authored = ProCompoundSelection(listOf(
        ProSelectionOperation(REPLACE, rectangle), ProSelectionOperation(SUBTRACT, hole)
    ))

    @Test fun saveRenameReplaceAndDeleteKeepStableOrderAndUnrelatedRecipesExact() {
        val empty = ProSavedSelections()
        val first = requireNotNull(empty.save(id(1), "Subject", authored))
        val second = requireNotNull(first.save(id(2), "Sky", rectangularRecipe()))
        val baseline = requireNotNull(second.save(id(3), "Foreground", ProCompoundSelection()))
        assertEquals(listOf(id(1), id(2), id(3)), baseline.channels.map { it.id })
        assertSame(authored, baseline.recall(id(1)))
        assertEquals(0, empty.channels.size)
        assertEquals(1, first.channels.size)
        assertEquals(2, second.channels.size)

        val renamed = requireNotNull(baseline.rename(id(2), "Upper sky"))
        val recalled = requireNotNull(renamed.recall(id(2)))
        val edited = ProCompoundSelection(recalled.operations + ProSelectionOperation(ADD, hole))
        val replaced = requireNotNull(renamed.replace(id(2), edited))
        assertEquals(baseline.channels.map { it.id }, replaced.channels.map { it.id })
        assertSame(baseline.channels[0], replaced.channels[0])
        assertSame(baseline.channels[2], replaced.channels[2])
        assertEquals("Sky", baseline.channels[1].name)
        assertEquals(rectangularRecipe(), baseline.recall(id(2)))
        assertEquals("Upper sky", replaced.channels[1].name)
        assertSame(edited, replaced.recall(id(2)))

        val deleted = requireNotNull(replaced.delete(id(2)))
        assertEquals(listOf(baseline.channels[0], baseline.channels[2]), deleted.channels)
        assertNull(deleted.recall(id(2)))
        assertEquals(3, replaced.channels.size)
        assertEquals(2, edited.operations.size)
    }

    @Test fun namesAreCanonicalUnicodeVisibleAndUniqueRegardlessOfCaseOrPadding() {
        val empty = ProSavedSelections()
        val baseline = requireNotNull(empty.save(id(1), "  Cafe\u0301  ", authored))
        assertEquals("Café", baseline.channels.single().name)
        assertNull(baseline.save(id(2), "  CAFÉ  ", authored))
        assertNull(baseline.save(id(2), "Cafe\u0301", authored))
        val two = requireNotNull(baseline.save(id(2), "Sky behind subject", authored))
        assertNull(two.rename(id(2), "CAFÉ"))
        assertSame(two, two.rename(id(1), "  Café "))
        val recased = requireNotNull(two.rename(id(1), "CAFÉ"))
        assertEquals("CAFÉ", recased.channels.first().name)
        assertSame(two.channels.last(), recased.channels.last())

        val invalid = listOf("", "  ", "A\nB", "\tSky", "\u200B", "\uD800",
            "X".repeat(ProSavedSelections.MAX_NAME_CODE_POINTS + 1))
        for (name in invalid) {
            assertNull(two.save(id(3), name, authored))
            assertNull(two.rename(id(2), name))
        }
        val supplementary = "\uD83D\uDCF7".repeat(ProSavedSelections.MAX_NAME_CODE_POINTS)
        assertEquals(supplementary, requireNotNull(two.save(id(3), supplementary, authored)).channels.last().name)
        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelectionChannel(id(4), " Cafe\u0301 ", authored)
        }
        assertEquals(listOf("Café", "Sky behind subject"), two.channels.map { it.name })
    }

    @Test fun unknownDuplicateAndNoncanonicalIdsCannotBeUsedAsMutationTargets() {
        val initial = requireNotNull(ProSavedSelections().save(id(1), "Subject", authored))
        assertNull(initial.save(id(1), "Different name", authored))
        assertNull(initial.recall(id(31)))
        assertNull(initial.rename(id(31), "Unknown"))
        assertNull(initial.replace(id(31), authored))
        assertNull(initial.delete(id(31)))
        assertNull(initial.save("00000000-0000-0000-0000-000000000000", "Nil UUID", authored))
        assertNull(initial.save(id(31).uppercase(), "Uppercase UUID", authored))
        assertNull(initial.save("31", "Short ID", authored))
        assertSame(initial, initial.replace(id(1), ProCompoundSelection(authored.operations)))
        assertEquals(listOf(ProSavedSelectionChannel(id(1), "Subject", authored)), initial.channels)

        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelections(initial.channels + ProSavedSelectionChannel(id(1), "Same ID", authored))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelections(initial.channels + ProSavedSelectionChannel(id(2), "sUbJeCt", authored))
        }
    }

    @Test fun channelsAndRecalledVectorRecipesOwnTheirInputLists() {
        val vertices = mutableListOf(ProSelectionPoint(.1, .1), ProSelectionPoint(.8, .4), ProSelectionPoint(.25, .8))
        val contour = ProSelectionShape.Lasso(vertices)
        val steps = mutableListOf(ProSelectionOperation(REPLACE, contour))
        val recipe = ProCompoundSelection(steps)
        val channel = ProSavedSelectionChannel(id(1), "Contour", recipe)
        val mutable = mutableListOf(channel)
        val channels = ProSavedSelections(mutable)
        vertices.clear()
        steps.clear()
        mutable.clear()
        assertEquals(listOf(channel), channels.channels)
        assertEquals(listOf(ProSelectionOperation(REPLACE, contour)), channels.recall(id(1))?.operations)
        assertEquals(3, contour.points.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (channels.channels as MutableList<ProSavedSelectionChannel>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (recipe.operations as MutableList<ProSelectionOperation>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (contour.points as MutableList<ProSelectionPoint>).clear()
        }
    }

    @Test fun fullChannelCohortAdmitsOneReplacementSlotAfterDelete() {
        var document = ProSavedSelections()
        val limit = ProSavedSelections.MAX_CHANNELS
        for (number in 1..limit) {
            document = requireNotNull(document.save(id(number), "Channel $number", ProCompoundSelection()))
        }
        val baseline = document
        assertEquals(limit, baseline.channels.size)
        assertNull(baseline.save(id(limit + 1), "Extra", authored))
        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelections(baseline.channels + ProSavedSelectionChannel(id(limit + 1), "Extra", authored))
        }

        val freed = requireNotNull(baseline.delete(id(2)))
        val grown = requireNotNull(freed.save(id(limit + 1), "New", authored))
        assertEquals(baseline.channels.filter { it.id != id(2) }.map { it.id } + id(limit + 1),
            grown.channels.map { it.id })
        assertEquals(limit, baseline.channels.size)
        assertNotSame(baseline, grown)
    }

    @Test fun aggregateOperationBudgetRejectsAddAndReplaceWithoutTouchingTheCohort() {
        val atLimit = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) {
            ProSelectionOperation(ADD, rectangle)
        })
        val count = ProSavedSelections.MAX_TOTAL_OPERATIONS / ProCompoundSelection.MAX_OPERATIONS
        val full = ProSavedSelections(List(count) { ProSavedSelectionChannel(id(it + 1), "Layer $it", atLimit) })
        val withEmpty = requireNotNull(full.save(id(count + 1), "Spare", ProCompoundSelection()))
        assertEquals(ProSavedSelections.MAX_TOTAL_OPERATIONS, withEmpty.channels.sumOf { it.selection.operations.size })
        assertNull(withEmpty.save(id(count + 2), "Extra", rectangularRecipe()))
        assertNull(withEmpty.replace(id(count + 1), rectangularRecipe()))
        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelections(full.channels + ProSavedSelectionChannel(id(count + 1), "Extra", rectangularRecipe()))
        }
        assertEquals(0, requireNotNull(withEmpty.recall(id(count + 1))).operations.size)
        val reduced = requireNotNull(withEmpty.replace(id(2), rectangularRecipe()))
        val admitted = requireNotNull(reduced.replace(id(count + 1), authored))
        assertEquals(withEmpty.channels.map { it.id }, admitted.channels.map { it.id })
        assertSame(withEmpty.channels[0], admitted.channels[0])
        assertEquals(authored, admitted.recall(id(count + 1)))
    }

    @Test fun aggregatePointBudgetCountsEveryLassoAcrossChannelsAndRejectsTheNextPoint() {
        val maxPoints = ProCompoundSelection.MAX_TOTAL_LASSO_POINTS
        val recipe = lassoRecipe(maxPoints)
        val count = ProSavedSelections.MAX_TOTAL_LASSO_POINTS / maxPoints
        val full = ProSavedSelections(List(count) { ProSavedSelectionChannel(id(it + 1), "Contour $it", recipe) })
        val withEmpty = requireNotNull(full.save(id(count + 1), "Spare", ProCompoundSelection()))
        assertNull(withEmpty.save(id(count + 2), "Extra contour", lassoRecipe(3)))
        assertNull(withEmpty.replace(id(count + 1), lassoRecipe(3)))
        assertThrows(IllegalArgumentException::class.java) {
            ProSavedSelections(full.channels + ProSavedSelectionChannel(id(count + 1), "Extra", lassoRecipe(3)))
        }

        val reduced = requireNotNull(withEmpty.replace(id(2), lassoRecipe(maxPoints - 3)))
        val exact = requireNotNull(reduced.replace(id(count + 1), lassoRecipe(3)))
        assertEquals(ProSavedSelections.MAX_TOTAL_LASSO_POINTS, exact.channels.sumOf { channel ->
            channel.selection.operations.sumOf { (it.shape as ProSelectionShape.Lasso).points.size }
        })
        assertNull(exact.replace(id(count + 1), lassoRecipe(4)))
        assertSame(recipe, full.recall(id(2)))
        assertEquals(exact, ProSavedSelections(exact.channels))
        assertEquals(exact.hashCode(), ProSavedSelections(exact.channels).hashCode())
    }

    private fun rectangularRecipe() = ProCompoundSelection(listOf(ProSelectionOperation(REPLACE, rectangle)))

    private fun lassoRecipe(count: Int): ProCompoundSelection {
        val limit = ProCompoundSelection.MAX_LASSO_POINTS
        val sizes = List(count / limit) { limit } + listOf(count % limit).filter { it != 0 }
        return ProCompoundSelection(sizes.map { size ->
            val points = List(size) { index -> ProSelectionPoint(index.toDouble() / size, if (index % 2 == 0) .25 else .75) }
            ProSelectionOperation(ADD, ProSelectionShape.Lasso(points))
        })
    }

    private fun id(value: Int) = "10000000-0000-0000-0000-" + value.toString(16).padStart(12, '0')
}
