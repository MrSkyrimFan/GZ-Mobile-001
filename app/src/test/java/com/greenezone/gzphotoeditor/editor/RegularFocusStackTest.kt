package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Alignment
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Decision
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Grid
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Image
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Rows
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Source
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.SourceIdentity
import com.greenezone.gzphotoeditor.editor.RegularFocusStack.Space
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularFocusStackTest {
    @Test fun selectsKnownSharpHorizontalAndVerticalPatchesAcrossTheScanlineRing() {
        val grid = Grid(14, 9, Space.LINEAR_SRGB)
        val shift = Alignment(1.0, 0.0, -2.0, 0.0, 1.0, 1.0)
        val near = image('a', grid, shift) { x, y ->
            if (x < 7) stripe(x, .25f, .75f) else stripe(y, .45f, .55f)
        }
        val far = image('b', grid) { x, y ->
            if (x < 7) stripe(x, .45f, .55f) else stripe(y, .25f, .75f)
        }
        val stack = merge(listOf(far, near), far)
        assertEquals(grid, stack.summary.lineage.grid)
        assertEquals(listOf(near.source, far.source), stack.summary.lineage.sources)
        assertEquals(shift, stack.summary.lineage.sources[0].sourceToGrid)
        assertEquals(1, stack.summary.lineage.referenceIndex)

        // Away from the split, the second derivative magnitudes are 1.0 vs
        // .2 on the corresponding axis. Both low-pass means equal .5.
        for (y in 2..6) {
            assertPixel(stack, 2, y, 0, Decision.SHARPEST, gray(.25f))
            assertPixel(stack, 3, y, 0, Decision.SHARPEST, gray(.75f))
            assertPixel(stack, 11, y, 1, Decision.SHARPEST, stripe(y, .25f, .75f))
        }
        assertTrue(stack.summary.count(Decision.SHARPEST) >= 15)
        assertEquals(grid.width * grid.height, Decision.entries.sumOf(stack.summary::count))
    }

    @Test fun preservesSignedHdrAndStraightAlphaOfTheChosenSource() {
        val grid = Grid(8, 5, Space.LINEAR_DISPLAY_P3)
        fun color(value: Float) = Pixel(value - .70f, value, value + .75f, .5f)
        val sharp = image('a', grid) { x, _ -> color(if (x % 2 == 0) .25f else .75f) }
        val blurred = image('b', grid) { x, _ -> color(if (x % 2 == 0) .45f else .55f) }
        val stack = merge(listOf(sharp, blurred), blurred)
        assertPixel(stack, 2, 2, 0, Decision.SHARPEST, Pixel(-.45f, .25f, 1f, .5f))
        assertPixel(stack, 3, 2, 0, Decision.SHARPEST, color(.75f))
        assertEquals(Space.LINEAR_DISPLAY_P3, stack.summary.lineage.grid.space)
        assertEquals(color(.75f).blue.toRawBits(), stack.rows[2].rgba[3 * 4 + 2].toRawBits())
    }

    @Test fun flatPatchesAndEqualFocusSelectTheReferenceDeterministically() {
        val grid = Grid(8, 5, Space.LINEAR_SRGB)
        val flatA = image('b', grid) { _, _ -> gray(.4f) }
        val flatB = image('a', grid) { _, _ -> gray(.6f) }
        val flat = merge(listOf(flatA, flatB), flatA)
        assertEquals(40, flat.summary.count(Decision.LOW_TEXTURE_REFERENCE))
        assertPixel(flat, 3, 2, 1, Decision.LOW_TEXTURE_REFERENCE, gray(.4f))

        val phaseA = image('b', grid) { x, _ -> stripe(x, .25f, .75f) }
        val phaseB = image('a', grid) { x, _ -> stripe(x, .75f, .25f) }
        val tied = merge(listOf(phaseA, phaseB), phaseA)
        val reordered = merge(listOf(phaseB, phaseA), phaseA)
        assertEquals(40, tied.summary.count(Decision.AMBIGUOUS_REFERENCE))
        assertPixel(tied, 3, 2, 1, Decision.AMBIGUOUS_REFERENCE, gray(.75f))
        for (row in tied.rows.indices) {
            assertArrayEquals(tied.rows[row].rgba, reordered.rows[row].rgba, 0f)
            assertArrayEquals(tied.rows[row].indices, reordered.rows[row].indices)
            assertEquals(tied.rows[row].decisions, reordered.rows[row].decisions)
        }
    }

    @Test fun reportsMaterialBrightnessAndCoverageConflictWithoutBlendingThePixel() {
        val grid = Grid(8, 5, Space.LINEAR_SRGB)
        val reference = image('b', grid) { _, _ -> gray(.25f, .5f) }
        val changedContent = image('a', grid) { x, _ -> stripe(x, .60f, 1f, .5f) }
        val content = merge(listOf(changedContent, reference), reference)
        assertPixel(content, 3, 2, 1, Decision.CONTENT_CONFLICT_REFERENCE, gray(.25f, .5f))

        val changedCoverage = image('a', grid) { x, _ -> stripe(x, 0f, 1f, .75f) }
        val coverage = merge(listOf(reference, changedCoverage), reference)
        assertEquals(40, coverage.summary.count(Decision.COVERAGE_CONFLICT_REFERENCE))
        assertPixel(coverage, 3, 2, 1, Decision.COVERAGE_CONFLICT_REFERENCE, gray(.25f, .5f))
    }

    @Test fun ignoresHiddenRgbAndCoverageEdgesAsFocusEvidence() {
        val grid = Grid(8, 5, Space.LINEAR_SRGB)
        val hidden = Pixel(-0f, 1.25f, -.25f, 0f)
        val reference = image('b', grid) { x, _ -> if (x < 4) hidden else gray(.5f) }
        val alternate = image('a', grid) { x, _ ->
            if (x < 4) stripe(x, -1f, 2f, 0f) else gray(.5f)
        }
        val merged = merge(listOf(reference, alternate), reference)
        assertPixel(merged, 2, 2, 1, Decision.LOW_TEXTURE_REFERENCE, hidden)
        assertPixel(merged, 4, 2, 1, Decision.LOW_TEXTURE_REFERENCE, gray(.5f))
        assertEquals(hidden.red.toRawBits(), merged.rows[2].rgba[2 * 4].toRawBits())
        assertEquals(40, merged.summary.count(Decision.LOW_TEXTURE_REFERENCE))
    }

    @Test fun rejectsInvalidIdentityGridAndAReaderThatLeavesAnOldSample() {
        val grid = Grid(5, 6, Space.LINEAR_SRGB)
        val first = image('a', grid) { _, _ -> gray(.2f) }
        val second = image('b', grid) { _, _ -> gray(.2f) }
        val ref = first.source.identity.sha256
        assertThrows(IllegalArgumentException::class.java) { SourceIdentity("a".repeat(63), 6, 5, 6) }
        assertThrows(IllegalArgumentException::class.java) { SourceIdentity("a".repeat(64), 0, 5, 6) }
        assertThrows(IllegalArgumentException::class.java) { Grid(0, 5, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) { Grid(5_000, 5_000, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) { Grid(8_193, 1, Space.LINEAR_SRGB) }
        assertThrows(IllegalArgumentException::class.java) {
            Alignment(1.0, 2.0, 0.0, 1.0, 2.0, 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) { RegularFocusStack.plan(listOf(first), ref) }
        assertThrows(IllegalArgumentException::class.java) { RegularFocusStack.plan(listOf(first, first), ref) }
        assertThrows(IllegalArgumentException::class.java) {
            RegularFocusStack.plan(listOf(first, second), "c".repeat(64))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularFocusStack.plan(listOf(first, second.copy(grid = grid.copy(space = Space.LINEAR_DISPLAY_P3))), ref)
        }
        val incomplete = second.copy(rows = Rows { y, rgba, check ->
            if (y != 3) second.rows.read(y, rgba, check)
        })
        val stored = mutableListOf<Int>()
        assertThrows(IllegalArgumentException::class.java) {
            RegularFocusStack.plan(listOf(first, incomplete), ref).mergeRows { y, _, _, _ -> stored += y }
        }
        assertEquals(listOf(0), stored)
        val invalidAlpha = second.copy(rows = Rows { y, rgba, check ->
            second.rows.read(y, rgba, check)
            rgba[3] = 1.5f
        })
        assertThrows(IllegalArgumentException::class.java) { merge(listOf(first, invalidAlpha), first) }
    }

    @Test fun readsEachSourceRowOnceAndCancelsDuringLookaheadWithoutPublishingTheNextRow() {
        val grid = Grid(5, 7, Space.LINEAR_SRGB)
        val first = image('a', grid) { x, _ -> stripe(x, .25f, .75f) }
        val second = image('b', grid) { x, _ -> stripe(x, .45f, .55f) }
        val firstReads = mutableListOf<Int>()
        val secondReads = mutableListOf<Int>()
        val trackedFirst = first.copy(rows = Rows { y, rgba, check ->
            firstReads += y
            first.rows.read(y, rgba, check)
        })
        var cancel = false
        var arm = false
        val trackedSecond = second.copy(rows = Rows { y, rgba, check ->
            secondReads += y
            if (arm && y == 3) cancel = true
            check()
            second.rows.read(y, rgba, check)
        })

        val plan = RegularFocusStack.plan(listOf(trackedFirst, trackedSecond), first.source.identity.sha256)
        plan.mergeRows { _, _, _, _ -> }
        assertEquals((0..6).toList(), firstReads)
        assertEquals((0..6).toList(), secondReads)
        firstReads.clear()
        secondReads.clear()

        arm = true
        val stagedRows = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            plan.mergeRows(checkActive = { if (cancel) throw CancellationException("Fixture canceled") }) {
                    y, _, _, _ -> stagedRows += y
            }
        }
        assertEquals(listOf(0), stagedRows)
        assertEquals((0..3).toList(), firstReads)
        assertEquals((0..3).toList(), secondReads)
    }

    private data class Pixel(val red: Float, val green: Float, val blue: Float, val alpha: Float)
    private data class Row(val rgba: FloatArray, val decisions: List<Decision>, val indices: IntArray)
    private data class Output(val rows: List<Row>, val summary: RegularFocusStack.Summary)

    private fun gray(value: Float, alpha: Float = 1f) = Pixel(value, value, value, alpha)

    private fun stripe(position: Int, even: Float, odd: Float, alpha: Float = 1f): Pixel =
        gray(if (position % 2 == 0) even else odd, alpha)

    private fun image(
        hashCharacter: Char,
        grid: Grid,
        alignment: Alignment = Alignment.IDENTITY,
        pixel: (x: Int, y: Int) -> Pixel
    ): Image {
        val identity = SourceIdentity(hashCharacter.toString().repeat(64), 512L, grid.width, grid.height)
        return Image(Source(identity, alignment), grid) { y, rgba, _ ->
            for (x in 0 until grid.width) {
                val value = pixel(x, y)
                rgba[x * 4] = value.red
                rgba[x * 4 + 1] = value.green
                rgba[x * 4 + 2] = value.blue
                rgba[x * 4 + 3] = value.alpha
            }
        }
    }

    private fun merge(images: List<Image>, reference: Image): Output {
        val rows = mutableListOf<Row>()
        val summary = RegularFocusStack.plan(images, reference.source.identity.sha256)
            .mergeRows { y, rgba, decisions, indices ->
                assertEquals(rows.size, y)
                rows += Row(rgba.copyOf(), decisions.toList(), indices.copyOf())
            }
        return Output(rows, summary)
    }

    private fun assertPixel(output: Output, x: Int, y: Int, index: Int, decision: Decision, expected: Pixel) {
        val row = output.rows[y]
        assertEquals(index, row.indices[x])
        assertEquals(decision, row.decisions[x])
        assertArrayEquals(floatArrayOf(expected.red, expected.green, expected.blue, expected.alpha),
            row.rgba.copyOfRange(x * 4, x * 4 + 4), 0f)
    }
}
