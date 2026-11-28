package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class ProEffectStackTest {
    private val owner = ProEffectOwner(ProEffectScope.LAYER_CONTENT, id(1))
    private val grayscale = ProEffectInstance(id(2), ProPixelEffect.GRAYSCALE, strength = 180, maskId = id(5))
    private val threshold = ProEffectInstance(id(3), ProPixelEffect.THRESHOLD, amount = .73f)
    private val posterize = ProEffectInstance(id(4), ProPixelEffect.POSTERIZE, amount = .2f, enabled = false)

    @Test
    fun stableIdentityTransitionsKeepOrderedSettingsAndPriorVersions() {
        val original = ProEffectStack(owner, listOf(grayscale, threshold))
        val added = checkNotNull(original.append(posterize))
        val newThreshold = threshold.copy(strength = 113, enabled = false)
        val changed = checkNotNull(added.replace(newThreshold))
        val moved = checkNotNull(changed.moveBefore(posterize.id, grayscale.id))
        val end = checkNotNull(moved.moveBefore(posterize.id, null))
        assertEquals(listOf(grayscale, threshold), original.effects)
        assertEquals(listOf(grayscale, threshold, posterize), added.effects)
        assertEquals(listOf(posterize, grayscale, newThreshold), moved.effects)
        assertEquals(listOf(grayscale, newThreshold, posterize), end.effects)
        assertEquals(listOf(grayscale, posterize), end.remove(threshold.id)?.effects)
        assertEquals(owner, end.owner)
        assertSame(end, end.moveBefore(posterize.id, null))
        assertSame(end, end.replace(newThreshold))
    }

    @Test
    fun rejectsAmbiguousIdentityMasksAndUnknownOrMismatchedEdits() {
        val stack = ProEffectStack(owner, listOf(grayscale, threshold))
        assertNull(stack.append(grayscale))
        assertNull(stack.append(posterize.copy(maskId = grayscale.maskId)))
        assertNull(stack.append(posterize.copy(id = checkNotNull(grayscale.maskId))))
        assertNull(stack.replace(threshold.copy(maskId = grayscale.id)))
        assertNull(stack.replace(threshold.copy(kind = ProPixelEffect.INVERT)))
        assertNull(stack.replace(posterize))
        assertNull(stack.remove(id(11)))
        assertNull(stack.moveBefore(grayscale.id, id(11)))
        assertNull(stack.moveBefore(id(11), threshold.id))
        assertEquals(listOf(grayscale, threshold), stack.effects)
        assertNull(stack.samplerFor(owner.copy(scope = ProEffectScope.GROUP_OUTPUT)))
        assertNull(stack.samplerFor(owner.copy(id = id(6))))
        assertNotNull(stack.samplerFor(owner.copy()))
        assertInvalid { ProEffectStack(owner, listOf(grayscale, threshold.copy(maskId = grayscale.maskId))) }
    }

    @Test
    fun stackOwnsItsOrderedSnapshotAndRejectsOverbudgetRecords() {
        val records = MutableList(ProEffectStack.MAX_EFFECTS) { index ->
            grayscale.copy(id = id(100 + index), maskId = null)
        }
        val stack = ProEffectStack(owner, records)
        val saved = records.toList()
        records.reverse()
        records.removeAt(0)
        assertEquals(saved, stack.effects)
        assertNull(stack.append(posterize))
        assertInvalid { ProEffectStack(owner, saved + posterize) }
    }

    @Test
    fun rejectsNoncanonicalIdentitiesNonfiniteControlsAndOversizedTiles() {
        assertInvalid { ProEffectOwner(ProEffectScope.ADJUSTMENT_LAYER, "00000000-0000-0000-0000-000000000000") }
        assertInvalid { grayscale.copy(id = "bad") }
        assertInvalid { grayscale.copy(maskId = grayscale.id) }
        assertInvalid { threshold.copy(amount = Float.NaN) }
        assertInvalid { threshold.copy(amount = Float.POSITIVE_INFINITY) }
        assertInvalid { threshold.copy(amount = -.001f) }
        assertInvalid { threshold.copy(strength = 256) }
        assertInvalid { threshold.copy(kind = ProPixelEffect.NONE) }
        assertInvalid { ProEffectTile(0, 0, 129, 128) }
        assertInvalid { ProEffectTile(Int.MAX_VALUE, 0, 10, 4) }
        assertEquals(16_384, ProEffectTile(5, 7, 128, 128).pixelCount)
    }

    private fun id(value: Int): String = "79000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun assertInvalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid effect stack data")
        } catch (_: IllegalArgumentException) {
            return
        }
    }
}
