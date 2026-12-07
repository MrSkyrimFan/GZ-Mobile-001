package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularHdrDevelopTest {
    @Test
    fun realShiftedPngBracketRecoversClippedHighlightsAndReopensExactNativeValues() {
        val short = bracket(-1.0, 3, -2)
        val reference = bracket(0.0, 0, 0)
        val inputs = listOf(selected("short", -1.0, short), selected("reference", 0.0, reference))
        val prepared = RegularHdrDevelop.prepare(inputs, reference = 1)
        assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), prepared.recipe.crop)
        assertEquals(inputs[1].source.identity.sha256, prepared.recipe.referenceSha256)
        assertEquals(listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0)),
            prepared.recipe.inputs.map { it.offset })
        assertEquals(listOf(sha(short), sha(reference)), prepared.recipe.inputs.map { it.identity.sha256 })
        assertEquals(listOf(short.size.toLong(), reference.size.toLong()),
            prepared.recipe.inputs.map { it.identity.byteLength })

        val saved = encode(prepared)
        val fresh = RegularHdrSource.open(saved.inputStream())
        assertEquals(RegularPrecisionSource.Identity(sha(saved), saved.size.toLong(), 61, 62), fresh.identity)
        val restored = RegularHdrSource.open(saved.inputStream(), fresh.identity)
        val red = FloatArray(61 * 3)
        restored.readLinearRow(28 - 2, red)
        assertEquals(1.25f, red[31 * 3], .00015f)
        assertEquals(1.25f * .85f, red[31 * 3 + 1], .00015f)
        assertTrue(restored.count(RegularHdrMerge.Decision.SINGLE_USABLE) > 0)
        val display = restored.displayProxy(128, 0f, {})
        assertEquals(255, (display.straightArgb[(28 - 2) * 61 + 31] ushr 16) and 255)
        assertEquals(1.25f, red[31 * 3], .00015f)
    }

    @Test
    fun signedAndAboveWhiteNativeValuesSurviveBytesDetectSubstitutionAndCancellation() {
        val short = identity('a')
        val reference = identity('b')
        val grid = RegularHdrMerge.Grid(40, 40, RegularHdrMerge.Space.LINEAR_SRGB)
        val sources = listOf(short to -1.0, reference to 0.0)
        val aligned = sources.map { (identity, stops) ->
            val divisor = if (stops == -1.0) 2f else 1f
            val source = RegularHdrMerge.Source(identity, stops, RegularHdrMerge.Alignment.IDENTITY)
            RegularHdrMerge.Bracket(source, grid) { _, rgb, shadow, peak, _ ->
                for (x in 0 until 40) {
                    rgb[x * 3] = -.25f / divisor
                    rgb[x * 3 + 1] = .5f / divisor
                    rgb[x * 3 + 2] = 1.5f / divisor
                    shadow[x] = .3f
                    peak[x] = .8f
                }
            }
        }
        val recipe = RegularHdrSource.Recipe(RegularHdrAlignment.Crop(0, 0, 40, 40), reference.sha256,
            sources.map { (identity, stops) ->
                RegularHdrSource.Input("content://hdr/" + identity.sha256, identity, stops,
                    RegularHdrAlignment.Offset(0, 0))
            })
        val saved = encode(RegularHdrDevelop.Prepared(recipe, RegularHdrMerge.plan(aligned, reference.sha256)))
        val fresh = RegularHdrSource.open(saved.inputStream())
        val exact = fresh.identity
        val row = FloatArray(120)
        fresh.readLinearRow(17, row)
        assertEquals((-.25f).toRawBits(), row[0].toRawBits())
        assertEquals(.5f.toRawBits(), row[1].toRawBits())
        assertEquals(1.5f.toRawBits(), row[2].toRawBits())
        assertEquals(1_600, fresh.count(RegularHdrMerge.Decision.WEIGHTED))
        val altered = saved.clone()
        val finalSample = saved.size - RegularHdrMerge.Decision.entries.size * 4 - 1
        altered[finalSample] = (altered[finalSample].toInt() xor 1).toByte()
        assertNotEquals(exact.sha256, RegularHdrSource.open(altered.inputStream()).identity.sha256)
        assertThrows(IOException::class.java) { RegularHdrSource.open(altered.inputStream(), exact) }
        assertThrows(EOFException::class.java) { RegularHdrSource.open(saved.copyOf(saved.size - 1).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrSource.open((saved + 1.toByte()).inputStream()) }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            RegularHdrSource.open(saved.inputStream()) { if (++checks == 10) throw CancellationException() }
        }
        assertEquals(10, checks)
    }

    @Test
    fun verifiedHdrRebindChangesOnlyProviderLocationsAndPreservesEveryExactSample() {
        val short = bracket(-1.0, 3, -2)
        val reference = bracket(0.0, 0, 0)
        val inputs = listOf(selected("short", -1.0, short), selected("reference", 0.0, reference))
        for (policy in RegularHdrMerge.MotionProtection.entries) {
            val original = encode(RegularHdrDevelop.prepare(inputs, reference = 1, motionProtection = policy))
            val current = RegularHdrSource.open(original.inputStream())
            val unchanged = ByteArrayOutputStream()
            current.writeWithOriginalLocations(unchanged, current.recipe.inputs.map { it.uri })
            assertTrue(original.contentEquals(unchanged.toByteArray()))

            val locations = listOf("content://receiving-bracket/short", "content://receiving-bracket/reference")
            val relocated = ByteArrayOutputStream()
            current.writeWithOriginalLocations(relocated, locations)
            val exact = relocated.toByteArray()
            val reopened = RegularHdrSource.open(exact.inputStream())
            assertNotEquals(current.identity.sha256, reopened.identity.sha256)
            assertEquals(sha(exact), reopened.identity.sha256)
            assertEquals(locations, reopened.recipe.inputs.map { it.uri })
            assertEquals(current.recipe.inputs, reopened.recipe.inputs.zip(current.recipe.inputs).map { (next, old) ->
                next.copy(uri = old.uri)
            })
            assertEquals(policy, reopened.recipe.motionProtection)
            assertEquals(current.recipe.crop, reopened.recipe.crop)
            assertEquals(current.recipe.referenceSha256, reopened.recipe.referenceSha256)
            val left = FloatArray(current.identity.width * 3)
            val right = FloatArray(left.size)
            for (y in 0 until current.identity.height) {
                current.readLinearRow(y, left)
                reopened.readLinearRow(y, right)
                assertTrue(left.map(Float::toRawBits) == right.map(Float::toRawBits))
            }
            for (decision in RegularHdrMerge.Decision.entries) {
                assertEquals(current.count(decision), reopened.count(decision))
            }
            val invalid = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) {
                current.writeWithOriginalLocations(invalid, listOf(locations.first(), locations.first()))
            }
            assertEquals(0, invalid.size())
            var checks = 0
            assertThrows(CancellationException::class.java) {
                current.writeWithOriginalLocations(ByteArrayOutputStream(), locations) {
                    if (++checks == 6) throw CancellationException()
                }
            }
            assertEquals(6, checks)
        }
    }

    @Test
    fun typedBracketPreservesTwoLocalMotionAreasAndRejectsAnUnknownAreaCount() {
        val inputs = listOf(
            selected("p3-short", -1.0, bracket(-1.0, 3, -2, displayP3Tiff = true)),
            selected("srgb-reference", 0.0, bracket(0.0, 0, 0))
        )
        val initial = RegularHdrDevelop.prepare(inputs, reference = 1)
        val first = RegularHdrMerge.MotionRegion(10, 12, 18, 20, RegularHdrMerge.MotionProtection.STRONG)
        val second = RegularHdrMerge.MotionRegion(38, 40, 45, 47, RegularHdrMerge.MotionProtection.OFF)
        val revised = RegularHdrDevelop.revise(initial.recipe, inputs, RegularHdrMerge.MotionProtection.BALANCED,
            initial.recipe.inputs.map { it.offset }, first, second) {}
        val bytes = encode(revised)
        val source = RegularHdrSource.open(bytes.inputStream())
        assertEquals(7, bytes[5].toInt())
        assertEquals(2, bytes[7].toInt())
        assertEquals(first, source.recipe.motionRegion)
        assertEquals(second, source.recipe.secondaryMotionRegion)
        assertEquals(initial.recipe.inputs, source.recipe.inputs)

        val invalid = bytes.copyOf().also { it[7] = 3 }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrSource.open(invalid.inputStream()) }
    }

    @Test
    fun hdrSpecificIntakeBoundsAndAmbiguousAlignmentFailBeforeAdoption() {
        val bytes = bracket(0.0, 0, 0)
        val admitted = RegularHdrDevelop.openBracket(bytes.inputStream(), bytes.size.toLong(), {})
        assertEquals(sha(bytes), admitted.identity.sha256)
        assertThrows(IOException::class.java) {
            RegularHdrDevelop.openBracket(bytes.inputStream(), bytes.size.toLong() - 1)
        }
        val oversizedPrefix = bytes.copyOf(24)
        oversizedPrefix[16] = 1
        assertThrows(IllegalArgumentException::class.java) {
            RegularHdrDevelop.openBracket(ByteArrayInputStream(oversizedPrefix), oversizedPrefix.size.toLong())
        }
        val flat = RegularHdrAlignment.prepare(64, 64, 0.0) { _, row -> row.fill(.4f) }
        assertThrows(IllegalArgumentException::class.java) { RegularHdrAlignment.align(flat, flat) }
    }

    private fun selected(name: String, stops: Double, bytes: ByteArray) =
        RegularHdrDevelop.Bracket("content://hdr/" + name, stops,
            RegularHdrDevelop.openBracket(bytes.inputStream(), bytes.size.toLong()))

    private fun bracket(stops: Double, dx: Int, dy: Int, displayP3Tiff: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        val exposure = 2.0.pow(stops).toFloat()
        val fillRow: (Int, FloatArray) -> Unit = { y, row ->
            for (x in 0 until 64) {
                val rx = x - dx
                val ry = y - dy
                val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                val red = (if (rx in 30..33 && ry in 26..30) 1.25f else .14f + (hash and 127) * .004f) * exposure
                row[x * 3] = red
                row[x * 3 + 1] = red * .85f
                row[x * 3 + 2] = red * .70f
            }
        }
        if (displayP3Tiff) {
            val profile = PrecisionTiff16.ColorSpace.DISPLAY_P3
            PrecisionTiff16.writeLinearRgb(64, 64, bytes, profile, PrecisionWorkingProfiles.bytes(profile),
                fillRow = fillRow)
        } else {
            PrecisionPng16.writeLinearSrgb(64, 64, bytes, fillRow = fillRow)
        }
        return bytes.toByteArray()
    }

    private fun identity(ch: Char) = RegularPrecisionSource.Identity(ch.toString().repeat(64), 512, 40, 40)

    private fun encode(prepared: RegularHdrDevelop.Prepared): ByteArray {
        val saved = ByteArrayOutputStream()
        RegularHdrSource.write(saved, prepared.recipe, prepared.plan)
        return saved.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
