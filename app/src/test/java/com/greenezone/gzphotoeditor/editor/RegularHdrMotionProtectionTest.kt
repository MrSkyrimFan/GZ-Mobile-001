package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class RegularHdrMotionProtectionTest {
    @Test fun strongProtectionChangesOnlyDisputedUsablePixelsAndRetainsTheReference() {
        val balanced = plan(RegularHdrMerge.MotionProtection.BALANCED)
        val strong = plan(RegularHdrMerge.MotionProtection.STRONG)
        assertEquals(RegularHdrMerge.MotionProtection.STRONG, strong.motionProtection)
        balanced.mergeRows { _, row, decisions, sources ->
            assertEquals(.42f, row[0], .000001f)
            assertEquals(RegularHdrMerge.Decision.WEIGHTED, decisions[0])
            assertEquals(-1, sources[0])
            assertEquals(.30f, row[3], .000001f)
        }
        strong.mergeRows { _, row, decisions, sources ->
            assertEquals(.40f, row[0], .000001f)
            assertEquals(RegularHdrMerge.Decision.MOTION_REFERENCE, decisions[0])
            assertEquals(strong.lineage.referenceIndex, sources[0])
            assertEquals(.30f, row[3], .000001f)
            assertEquals(RegularHdrMerge.Decision.WEIGHTED, decisions[1])
            assertEquals(-1, sources[1])
        }
    }

    @Test fun defaultKeepsV1AndStrongHasStrictSeparateHeaderAndBoundPolicy() {
        val balanced = RegularHdrMerge.MotionProtection.BALANCED
        val strong = RegularHdrMerge.MotionProtection.STRONG
        val v1 = wire(balanced, RegularHdrMerge.plan(brackets(), anchor.sha256))
        assertEquals(1, ByteBuffer.wrap(v1).getShort(4).toInt())
        assertArrayEquals(v1, wire(balanced, plan(balanced)))
        assertEquals(balanced, RegularHdrSource.open(v1.inputStream()).recipe.motionProtection)

        val v2 = wire(strong, plan(strong))
        assertEquals(2, ByteBuffer.wrap(v2).getShort(4).toInt())
        assertEquals(1, v2[6].toInt())
        val restored = RegularHdrSource.open(v2.inputStream())
        assertEquals(strong, restored.recipe.motionProtection)
        assertEquals(edge, restored.count(RegularHdrMerge.Decision.MOTION_REFERENCE))
        assertThrows(IllegalArgumentException::class.java) { wire(strong, plan(balanced)) }
        val unknownPolicy = v2.copyOf().apply { this[6] = 2 }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrSource.open(unknownPolicy.inputStream()) }

        val off = RegularHdrMerge.MotionProtection.OFF
        val v3 = wire(off, plan(off))
        assertEquals(3, ByteBuffer.wrap(v3).getShort(4).toInt())
        val unprotected = RegularHdrSource.open(v3.inputStream())
        assertEquals(off, unprotected.recipe.motionProtection)
        assertEquals(0, unprotected.count(RegularHdrMerge.Decision.MOTION_REFERENCE))
        val row = FloatArray(edge * 3)
        unprotected.readLinearRow(0, row)
        assertEquals(.42f, row[0], .000001f)
        assertEquals(.30f, row[3], .000001f)
    }

    private val edge = RegularHdrAlignment.MIN_EDGE
    private val short = RegularPrecisionSource.Identity("1".repeat(64), 256, edge, edge)
    private val anchor = RegularPrecisionSource.Identity("2".repeat(64), 257, edge, edge)

    private fun plan(policy: RegularHdrMerge.MotionProtection) = RegularHdrMerge.plan(brackets(), anchor.sha256, policy)

    private fun brackets(): List<RegularHdrMerge.Bracket> {
        val grid = RegularHdrMerge.Grid(edge, edge, RegularHdrMerge.Space.LINEAR_SRGB)
        fun bracket(identity: RegularPrecisionSource.Identity, stops: Double, contested: Float, steady: Float) =
            RegularHdrMerge.Bracket(RegularHdrMerge.Source(identity, stops, RegularHdrMerge.Alignment(1.0, 0.0, 0.0,
                0.0, 1.0, 0.0)), grid) { _, rgb, shadow, peak, _ ->
                for (x in 0 until edge) {
                    val value = if (x == 0) contested else steady
                    shadow[x] = value
                    peak[x] = value
                    rgb.fill(value, x * 3, x * 3 + 3)
                }
            }
        return listOf(bracket(anchor, 0.0, .40f, .30f), bracket(short, -1.0, .22f, .15f))
    }

    private fun wire(policy: RegularHdrMerge.MotionProtection, plan: RegularHdrMerge.Plan): ByteArray {
        val crop = RegularHdrAlignment.Crop(0, 0, edge, edge)
        val zero = RegularHdrAlignment.Offset(0, 0)
        val inputs = listOf(RegularHdrSource.Input("content://hdr/short", short, -1.0, zero),
            RegularHdrSource.Input("content://hdr/anchor", anchor, 0.0, zero))
        val recipe = RegularHdrSource.Recipe(crop, anchor.sha256, inputs, policy)
        return ByteArrayOutputStream().also { RegularHdrSource.write(it, recipe, plan) }.toByteArray()
    }
}
