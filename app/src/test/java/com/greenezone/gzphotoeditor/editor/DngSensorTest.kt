package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DngSensorTest {
    @Test fun capturedWhiteChromaticityUsesTheDeclaredCameraAndAnalogMatrices() {
        val xy = fractions(50_729, 5, 1, 4, 1, 2)
        val analog = fractions(50_727, 5, 3, 2, 3, 4, 2, 1)
        val camera = fractions(50_723, 10, 2, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 2)
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val input = fixture(order = order, extraCalibration = listOf(analog, camera), capturedWhiteXy = xy)
            val frame = DngSensor.decode(input.bytes)
            // XYZ = (.5, 1, .5), CM = (.375, 1, .5), CC = (.75, 1, .25), AB = (1.125, .75, .5).
            assertEquals(listOf(1.125, .75, .5), frame.metadata.asShotNeutral)
            val developed = DngColorTransform.VerifiedFrame.bind(frame, DngColorTransform.Space.LINEAR_SRGB)
            assertEquals(.25, developed.sourceWhite.x, .00000001)
            assertEquals(.5, developed.sourceWhite.y, .00000001)
        }
    }

    @Test fun invalidOrAmbiguousCapturedWhiteIsRefused() {
        val invalid = fractions(50_729, 5, 9, 10, 1, 2)
        assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(fixture(capturedWhiteXy = invalid).bytes) }
        val both = fixture(extraCalibration = listOf(fractions(50_729, 5, 1, 4, 1, 2)))
        assertTrue(DngSensor.decode(both.bytes).metadata.calibrationSupport is DngSensor.CalibrationSupport.Malformed)
    }

    @Test fun stageOneBadPixelOperationsSeePreviousRepairsInDeclaredOrder() {
        fun stageOne(first: Int, second: Int, optionalFlags: Int? = null): ByteArray =
            ByteBuffer.allocate(4 + 2 * 44 + if (optionalFlags == null) 0 else 19).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(if (optionalFlags == null) 2 else 3)
                for ((index, column) in listOf(first, second).withIndex()) {
                    if (index == 1 && optionalFlags != null) {
                        putInt(99).putInt(0x01030000).putInt(optionalFlags).putInt(3)
                        put(byteArrayOf(1, 2, 3))
                    }
                    putInt(5).putInt(0x01030000).putInt(2).putInt(28)
                    // One rectangular sensor sample and no explicit point entries.
                    putInt(3).putInt(0).putInt(1).putInt(4).putInt(column).putInt(5).putInt(column + 1)
                }
            }.array()

        val overrides = buildMap {
            for (y in 0 until 9) for (x in 0 until 9) put(x to y, 400)
            put(3 to 3, 1_000)
            put(5 to 3, 800)
        }
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            fun source(operations: ByteArray): ByteArray = fixture(order, overrides = overrides, sensorSide = 11,
                cropSize = longs(50_720, 9, 9), extraRaw = datum(51_008, 7, operations.size, operations)).bytes
            val forwardBytes = source(stageOne(4, 6))
            val originalBytes = forwardBytes.copyOf()
            val forward = DngSensor.decode(forwardBytes)
            val reverse = DngSensor.decode(source(stageOne(6, 4)))
            val empty = DngSensor.decode(source(ByteArray(4)))
            assertEquals(1_000, forward.rawSample(3, 3))
            assertEquals(800, forward.rawSample(5, 3))
            assertEquals((500 - 256) / 768f, forward.linearSample(3, 3), 0.000_001f)
            assertEquals((425 - 256) / 768f, forward.linearSample(5, 3), 0.000_001f)
            assertEquals((438 - 256) / 768f, reverse.linearSample(3, 3), 0.000_001f)
            assertEquals((550 - 256) / 768f, reverse.linearSample(5, 3), 0.000_001f)
            assertEquals((1_000 - 256) / 768f, empty.linearSample(3, 3), 0.000_001f)
            assertEquals((800 - 256) / 768f, empty.linearSample(5, 3), 0.000_001f)
            assertEquals(empty.linearSample(4, 3), forward.linearSample(4, 3), 0f)
            assertArrayEquals(originalBytes, forwardBytes)
            val withOptional = DngSensor.decode(source(stageOne(4, 6, optionalFlags = 1)))
            for (y in 0 until 9) for (x in 0 until 9) {
                assertEquals(forward.linearSample(x, y), withOptional.linearSample(x, y), 0f)
            }
            val unsupportedMessage = "This DNG Stage 1 opcode or version is unsupported."
            val requiredUnknown = assertThrows(DngSensor.Unsupported::class.java) {
                DngSensor.decode(source(stageOne(4, 6, optionalFlags = 2)))
            }
            assertEquals(DngSensor.Unsupported.Reason.REQUIRED_OPCODE, requiredUnknown.reason)
            assertEquals(unsupportedMessage, requiredUnknown.message)

            val optionalWrongVersion = stageOne(4, 6, optionalFlags = 1).also {
                // The second record claims to be FixBadPixelsList with the wrong defining version.
                ByteBuffer.wrap(it).putInt(48, 5).putInt(52, 0x01040000)
            }
            val optionalRefusal = assertThrows(DngSensor.Unsupported::class.java) {
                DngSensor.decode(source(optionalWrongVersion))
            }
            assertEquals(DngSensor.Unsupported.Reason.OTHER, optionalRefusal.reason)
            assertEquals(unsupportedMessage, optionalRefusal.message)

            val requiredWrongVersion = stageOne(4, 6).also {
                // Change only the second required list's defining version, leaving its payload intact.
                ByteBuffer.wrap(it).putInt(52, 0x01040000)
            }
            val requiredRefusal = assertThrows(DngSensor.Unsupported::class.java) {
                DngSensor.decode(source(requiredWrongVersion))
            }
            assertEquals(DngSensor.Unsupported.Reason.REQUIRED_OPCODE, requiredRefusal.reason)
            assertEquals(unsupportedMessage, requiredRefusal.message)
            assertThrows(DngSensor.Malformed::class.java) {
                DngSensor.decode(source(stageOne(4, 6).copyOf(91)))
            }
        }
    }

    @Test fun listedStageOneDefectPreservesStoredSamplesAndRepairsTheBayerPlaneBeforeLinearization() {
        fun opcode(phase: Int, row: Int = 3, column: Int = 3): Entry {
            val payload = ByteBuffer.allocate(40).order(ByteOrder.BIG_ENDIAN)
                .putInt(1).putInt(5).putInt(0x01030000).putInt(0).putInt(20)
                .putInt(phase).putInt(1).putInt(0).putInt(row).putInt(column).array()
            return datum(51_008, 7, payload.size, payload)
        }

        fun constantOpcode(phase: Int, marker: Int = 1_023): Entry {
            val payload = ByteBuffer.allocate(28).order(ByteOrder.BIG_ENDIAN)
                .putInt(1).putInt(4).putInt(0x01030000).putInt(0).putInt(8)
                .putInt(marker).putInt(phase).array()
            return datum(51_008, 7, payload.size, payload)
        }

        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for ((phase, pattern) in listOf("RGGB", "GRBG", "GBRG", "BGGR").withIndex()) {
                val codes = mapOf('R' to 320, 'G' to 512, 'B' to 704)
                val good = buildMap {
                    for (y in 0 until 5) for (x in 0 until 5) {
                        put(x to y, codes.getValue(pattern[(y % 2) * 2 + x % 2]))
                    }
                }
                val defect = good + ((2 to 2) to 1_023)
                val table = shorts(50_712, *IntArray(1_024) { if (it < 512) it / 2 else it - 256 })
                val clean = DngSensor.decode(fixture(order, pattern, overrides = good, extraRaw = table).bytes)
                // This fixture's ActiveArea begins at (1, 1), shifting both stored CFA parity axes.
                val rawPhase = listOf(3, 2, 1, 0)[phase]
                val repaired = DngSensor.decode(fixture(order, pattern, overrides = defect,
                    extraRaw = opcode(rawPhase), additionalRaw = listOf(table)).bytes)
                assertEquals(1_023, repaired.rawSample(2, 2))
                val marked = DngSensor.decode(fixture(order, pattern, overrides = defect,
                    extraRaw = constantOpcode(rawPhase), additionalRaw = listOf(table)).bytes)
                assertEquals(1_023, marked.rawSample(2, 2))
                val mapped = mapOf('R' to 160, 'G' to 256, 'B' to 448).getValue(pattern[0])
                // White is 1024 and the largest of the four black levels is 256.
                assertEquals((mapped - 64) / 768f, repaired.linearSample(2, 2), 0.000_001f)
                for (y in 0 until 5) for (x in 0 until 5) {
                    assertEquals(clean.linearSample(x, y), repaired.linearSample(x, y), 0f)
                    assertEquals(clean.linearSample(x, y), marked.linearSample(x, y), 0f)
                }
            }
        }
        // The 16-bit marker occurs only in the masked border and must leave the active image unchanged.
        val plain = DngSensor.decode(fixture().bytes)
        val withoutActiveMarker = DngSensor.decode(fixture(extraRaw = constantOpcode(3, 65_535)).bytes)
        for (y in 0 until 5) for (x in 0 until 5) {
            assertEquals(plain.linearSample(x, y), withoutActiveMarker.linearSample(x, y), 0f)
        }

        // Rough diagonals leave the vertical and horizontal estimates.
        // Their stored 400/600 endpoints average to 500 before lookup.
        val gradients = buildMap {
            for (y in 0 until 5) for (x in 0 until 5) put(x to y, 400)
            put(2 to 2, 1_023)
            put(2 to 4, 600)
            put(4 to 2, 600)
            put(0 to 0, 0)
            put(4 to 4, 1_023)
            put(4 to 0, 0)
            put(0 to 4, 1_023)
        }
        val table = shorts(50_712, *IntArray(1_024) { if (it < 512) it / 2 else it - 256 })
        val stageOne = DngSensor.decode(fixture(overrides = gradients, extraRaw = opcode(3),
            additionalRaw = listOf(table)).bytes)
        assertEquals(1_023, stageOne.rawSample(2, 2))
        assertEquals((250 - 64) / 768f, stageOne.linearSample(2, 2), 0.000_001f)

        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(extraRaw = opcode(1)).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(extraRaw = opcode(3, row = 1)).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(extraRaw = constantOpcode(1)).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(extraRaw = constantOpcode(3, 65_536)).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            val border = mapOf((0 to 0) to 1_023)
            DngSensor.decode(fixture(overrides = border, extraRaw = constantOpcode(3)).bytes)
        }
    }

    @Test fun dngLensWarpKeepsExactIntegerSamplesForIdentityAndRadialPlanes() {
        fun lens(width: Int, height: Int, vararg radialScales: Double): DngLensWarp {
            val payload = ByteBuffer.allocate(20 + radialScales.size * 6 * Double.SIZE_BYTES)
                .order(ByteOrder.BIG_ENDIAN).putInt(radialScales.size)
            for (scale in radialScales) {
                payload.putDouble(scale)
                repeat(5) { payload.putDouble(0.0) }
            }
            payload.putDouble(.5).putDouble(.5).flip()
            return DngLensWarp.read(payload, width, height, DngLensWarp.Model.RECTILINEAR)
        }

        val threePlanes = FloatArray(15 * 20 * 3)
        threePlanes[(10 * 15 + 4) * 3 + 1] = 1f
        val separate = lens(15, 20, .8, 1.0, 1.1).sampler(threePlanes)
        separate.position(4, 10)
        // An identity green plane must read x=4 even though the other two planes are warped.
        assertEquals(1.0, separate.sample(1), 0.0)

        val oneSet = FloatArray(12 * 16 * 3)
        oneSet[(8 * 12 + 3) * 3] = 1f
        val shared = lens(12, 16, .75).sampler(oneSet)
        shared.position(2, 8)
        // The shared radial scale maps x=2 to exactly x=3, using the original pixel offset.
        assertEquals(1.0, shared.sample(0), 0.0)
    }

    @Test fun gainMapsInterpolateInActiveCoordinatesAndClipAfterEachAppliedOperation() {
        // 5 × 5 active image starts at stored (1,1). Maps use the active origin and pixel centers.
        val broad = gainMap(0, 0, 5, 5, 1, 1, 2, 2, .2, .4, .5f, 1f, 1.5f, 2f)
        val blueOnly = gainMap(1, 1, 5, 5, 2, 2, 1, 1, 0.0, 1.0, .5f)
        val list = gainMapList(broad, blueOnly)
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val file = fixture(order = order, extraRaw = datum(51_009, 7, list.size, list))
            val frame = DngSensor.decode(file.bytes)
            assertEquals(832, frame.rawSample(3, 3))
            assertEquals(.125f, frame.linearSample(0, 0), 0f) // .25 × repeated top-left .5.
            assertEquals(.3125f, frame.linearSample(1, 0), 0f) // .5 × .625.
            assertEquals(.40625f, frame.linearSample(2, 2), 0f) // .25 × (0.5 + .375 + .75).
            assertEquals(.5f, frame.linearSample(4, 4), 0f) // .25 × repeated bottom-right 2.
            assertEquals(.328125f, frame.linearSample(1, 1), 0f) // .75 × .875 × .5.
            assertEquals(.5f, frame.linearSample(3, 3), 0f) // min(.75 × 2, 1) × .5.
        }
    }

    @Test fun linearRawGainMapsUseAbsoluteImagePlanesAndClipBeforeTheNextMap() {
        val broad = gainMap(0, 0, 3, 3, 1, 1, 2, 2, .25, .5,
            1f, 1f, 2f, 2f, 3f, 3f, 4f, 6f, planes = 3, mapPlanes = 2)
        val blueOnly = gainMap(0, 0, 3, 3, 1, 1, 1, 1, 0.0, 1.0, .5f, firstPlane = 2)
        val maps = DngGainMap.read(gainMapList(broad, blueOnly), 0x01030000, 3, 3, 3) {}
        fun result(x: Int, y: Int, plane: Int, input: Double): Double =
            maps.fold(input) { value, map -> map.apply(x, y, plane, value) }

        assertEquals(.125, result(0, 0, 0, .125), 0.0)
        assertEquals(.3125, result(1, 1, 0, .125), 0.0)
        assertEquals(.375, result(1, 1, 1, .125), 0.0)
        assertEquals(.5625, maps[0].apply(1, 1, 2, .1875), 0.0)
        assertEquals(.75, result(2, 2, 1, .125), 0.0)
        // Blue is clipped from 1.125 to 1 before the second opcode halves it.
        assertEquals(.5, result(2, 2, 2, .1875), 0.0)

        val selective = gainMap(0, 0, 3, 3, 1, 1, 1, 1, 0.0, 1.0, 4f, .5f,
            firstPlane = 1, mapPlanes = 2)
        val green = DngGainMap.read(gainMapList(selective), 0x01030000, 3, 3, 3) {}.single()
        assertEquals(.125, green.apply(1, 1, 0, .125), 0.0)
        assertEquals(.0625, green.apply(1, 1, 1, .125), 0.0)
        assertEquals(.1875, green.apply(1, 1, 2, .1875), 0.0)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngGainMap.read(gainMapList(selective), 0x01030000, 3, 3, 1) {}
        }
    }

    @Test fun stageTwoPolynomialKeepsOrderedGainMapsAndSelectiveActiveCoordinates() {
        val half = gainMap(0, 0, 0, 0, 1, 1, 1, 1, 0.0, 1.0, .5f)
        val curve = ByteBuffer.allocate(60).apply {
            putInt(1).putInt(1).putInt(5).putInt(5)
            putInt(0).putInt(1).putInt(2).putInt(2)
            putInt(2).putDouble(.125).putDouble(.5).putDouble(.5)
        }.array()
        val afterGain = gainMapList(half, curve).also { ByteBuffer.wrap(it).putInt(20 + half.size, 8) }
        val beforeGain = gainMapList(curve, half).also { ByteBuffer.wrap(it).putInt(4, 8) }
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            fun decode(ops: ByteArray) = DngSensor.decode(
                fixture(order = order, extraRaw = datum(51_009, 7, ops.size, ops)).bytes
            )
            val applied = decode(afterGain)
            assertEquals(832, applied.rawSample(3, 3))
            assertEquals(.3828125f, applied.linearSample(3, 3), 0f)
            assertEquals(.390625f, decode(beforeGain).linearSample(3, 3), 0f)
            assertEquals(.125f, applied.linearSample(0, 0), 0f)
            assertEquals(.125f, applied.linearSample(2, 2), 0f)
        }
        val damaged = afterGain.copyOf().also { ByteBuffer.wrap(it).putDouble(it.size - Double.SIZE_BYTES, Double.NaN) }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(fixture(extraRaw = datum(51_009, 7, damaged.size, damaged)).bytes)
        }
    }

    @Test fun stageTwoAxisCorrectionsUseExactPitchesPlanesOrderAndClipping() {
        fun axis(values: FloatArray): ByteArray = ByteBuffer.allocate(36 + values.size * 4).apply {
            putInt(1).putInt(1).putInt(5).putInt(5)
            putInt(1).putInt(1).putInt(2).putInt(2)
            putInt(values.size)
            values.forEach { putFloat(it) }
        }.array()
        val payloads = listOf(axis(floatArrayOf(2f, .5f)), axis(floatArrayOf(-.25f, .125f)),
            axis(floatArrayOf(.125f, -.25f)), axis(floatArrayOf(.5f, 2f)))
        val ids = listOf(12, 11, 10, 13)
        val list = ByteBuffer.allocate(4 + payloads.sumOf { 16 + it.size }).apply {
            putInt(payloads.size)
            for ((index, payload) in payloads.withIndex()) {
                putInt(ids[index]).putInt(0x01030000).putInt(0).putInt(payload.size).put(payload)
            }
        }.array()
        fun read(bytes: ByteArray) = DngGainMap.read(bytes, 0x01030000, 5, 5, 3) {}
        val operations = read(list)
        fun sample(x: Int, y: Int, plane: Int = 1): Double =
            operations.fold(.75) { value, operation -> operation.apply(x, y, plane, value) }
        assertEquals(.4375, sample(1, 1), 0.0)
        assertEquals(1.0, sample(3, 1), 0.0)
        assertEquals(0.0, sample(1, 3), 0.0)
        assertEquals(.5, sample(3, 3), 0.0)
        assertEquals(.75, sample(2, 1), 0.0)
        assertEquals(.75, sample(1, 2), 0.0)
        assertEquals(.75, sample(3, 3, plane = 0), 0.0)
        assertEquals(.75, sample(3, 3, plane = 2), 0.0)
        val wrongCount = list.copyOf().also { ByteBuffer.wrap(it).putInt(20 + 32, 3) }
        val invalidSample = list.copyOf().also { ByteBuffer.wrap(it).putFloat(20 + 36, Float.NaN) }
        for (invalid in listOf(wrongCount, invalidSample, list.copyOf(list.size - 1))) {
            assertThrows(DngSensor.Malformed::class.java) { read(invalid) }
        }
    }

    @Test fun stageTwoMapTableRoundsNormalizedInputAndUsesUnsignedEntries() {
        fun list(count: Int, value: (Int) -> Int): ByteArray = ByteBuffer.allocate(56 + count * 2).apply {
            putInt(1).putInt(7).putInt(0x01030000).putInt(0).putInt(36 + count * 2)
            putInt(1).putInt(1).putInt(5).putInt(5)
            putInt(1).putInt(1).putInt(2).putInt(2)
            putInt(count)
            repeat(count) { index -> putShort(value(index).toShort()) }
        }.array()
        fun read(bytes: ByteArray) = DngGainMap.read(bytes, 0x01030000, 5, 5, 3) {}.single()
        val short = list(3) { index -> intArrayOf(19, 40_000, 50_000)[index] }
        val selective = read(short)
        assertEquals(19 / 65_535.0, selective.apply(3, 3, 1, .49 / 65_535), 0.0)
        assertEquals(40_000 / 65_535.0, selective.apply(3, 3, 1, .5 / 65_535), 0.0)
        assertEquals(50_000 / 65_535.0, selective.apply(3, 3, 1, 1.0), 0.0)
        assertEquals(.5, selective.apply(3, 3, 2, .5), 0.0)
        assertEquals(.5, selective.apply(3, 2, 1, .5), 0.0)
        val full = read(list(65_536) { index -> 65_535 - index })
        assertEquals(32_767 / 65_535.0, full.apply(1, 1, 1, .5), 0.0)
        assertEquals(0.0, full.apply(3, 3, 1, 1.0), 0.0)
        val invalid = short.copyOf().also { ByteBuffer.wrap(it).putInt(20 + 32, 65_537) }
        for (bytes in listOf(invalid, short.copyOf(short.size - 1), short + byteArrayOf(0))) {
            assertThrows(DngSensor.Malformed::class.java) { read(bytes) }
        }
    }

    @Test fun gainMapsSkipOnlyUnsupportedOptionalOperationsAndPreserveLegacySamples() {
        val map = gainMap(0, 0, 0, 0, 1, 1, 1, 1, 0.0, 1.0, .5f)
        val payload = gainMapList(map)
        fun field(bytes: ByteArray) = datum(51_009, 7, bytes.size, bytes)
        val belowBlack = mapOf((0 to 0) to 63)
        assertEquals(-1f / 768f, DngSensor.decode(fixture(overrides = belowBlack).bytes).linearSample(0, 0), .0000001f)
        val corrected = DngSensor.decode(fixture(overrides = belowBlack, extraRaw = field(payload)).bytes)
        assertEquals(63, corrected.rawSample(0, 0))
        assertEquals(0f, corrected.linearSample(0, 0), 0f)

        val optional = payload.copyOf().also { ByteBuffer.wrap(it).putInt(4, 99).putInt(12, 1) }
        val skipped = DngSensor.decode(fixture(overrides = belowBlack, extraRaw = field(optional)).bytes)
        assertEquals(-1f / 768f, skipped.linearSample(0, 0), .0000001f)
        val knownOptional = payload.copyOf().also { ByteBuffer.wrap(it).putInt(12, 1) }
        val applied = DngSensor.decode(fixture(overrides = belowBlack, extraRaw = field(knownOptional)).bytes)
        assertEquals(0f, applied.linearSample(0, 0), 0f)
        val wrongVersion = knownOptional.copyOf().also { ByteBuffer.wrap(it).putInt(8, 0x01040000) }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(extraRaw = field(wrongVersion)).bytes)
        }
        for (flags in listOf(0, 2, 5)) {
            val rejected = optional.copyOf().also { ByteBuffer.wrap(it).putInt(12, flags) }
            assertThrows(DngSensor.Unsupported::class.java) {
                DngSensor.decode(fixture(extraRaw = field(rejected)).bytes)
            }
        }
        val zeroPitch = payload.copyOf().also { ByteBuffer.wrap(it).putInt(20 + 24, 0) }
        val nonfinite = payload.copyOf().also { ByteBuffer.wrap(it).putFloat(it.size - 4, Float.NaN) }
        val truncated = optional.copyOf(optional.size - 1)
        for (invalid in listOf(truncated, payload.copyOf(payload.size - 1), payload + byteArrayOf(0), zeroPitch, nonfinite)) {
            assertThrows(DngSensor.Malformed::class.java) {
                DngSensor.decode(fixture(extraRaw = field(invalid)).bytes)
            }
        }
    }

    @Test fun stageTwoRadialVignettePreservesOptionalUnknownVersionAndBayerRules() {
        fun opcode(version: Int, flags: Int, center: Double = .5): ByteArray =
            ByteBuffer.allocate(4 + 16 + 7 * Double.SIZE_BYTES).apply {
                putInt(1).putInt(3).putInt(version).putInt(flags).putInt(7 * Double.SIZE_BYTES)
                putDouble(1.0)
                repeat(4) { putDouble(0.0) }
                putDouble(center).putDouble(.5)
            }.array()
        val understood = 0x01030000
        val newer = 0x01040000
        fun read(bytes: ByteArray, planes: Int = 3) =
            DngGainMap.read(bytes, newer, 3, 4, planes) {}

        for (flags in listOf(0, 1)) {
            val radial = read(opcode(understood, flags)).single()
            for (plane in 0..2) {
                assertEquals(.76, radial.apply(0, 0, plane, .5), 1e-12)
                assertEquals(1.0, radial.apply(0, 0, plane, .75), 0.0)
            }
            assertThrows(DngSensor.Malformed::class.java) {
                read(opcode(understood, flags, Double.NaN))
            }
        }
        assertTrue(read(opcode(newer, 1)).isEmpty())
        assertThrows(DngSensor.Unsupported::class.java) { read(opcode(newer, 0)) }
        assertTrue(read(opcode(understood, 1), planes = 1).isEmpty())
        assertThrows(DngSensor.Unsupported::class.java) { read(opcode(understood, 0), planes = 1) }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngGainMap.readStageThree(opcode(newer, 1), newer, 3, 4) {}
        }
    }

    private fun gainMap(
        top: Int, left: Int, bottom: Int, right: Int, rowPitch: Int, colPitch: Int,
        height: Int, width: Int, origin: Double, spacing: Double, vararg gains: Float,
        firstPlane: Int = 0, planes: Int = 1, mapPlanes: Int = 1
    ): ByteArray = ByteBuffer.allocate(76 + gains.size * 4).apply {
        putInt(top).putInt(left).putInt(bottom).putInt(right)
        putInt(firstPlane).putInt(planes).putInt(rowPitch).putInt(colPitch)
        putInt(height).putInt(width)
        putDouble(spacing).putDouble(spacing).putDouble(origin).putDouble(origin)
        putInt(mapPlanes)
        gains.forEach { putFloat(it) }
    }.array()

    private fun gainMapList(vararg maps: ByteArray): ByteArray =
        ByteBuffer.allocate(4 + maps.sumOf { 16 + it.size }).apply {
            putInt(maps.size)
            maps.forEach { putInt(9).putInt(0x01030000).putInt(0).putInt(it.size).put(it) }
        }.array()

    @Test fun bothByteOrdersAndEveryBayerPhaseDecodeActiveSensorStrips() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (pattern in listOf("RGGB", "GRBG", "GBRG", "BGGR")) {
                val fixture = fixture(order, pattern)
                val frame = DngSensor.decode(fixture.bytes)
                val metadata = frame.metadata
                assertEquals(order, metadata.byteOrder)
                assertEquals("1.7.1.0", metadata.version)
                assertEquals("1.0.0.0", metadata.backwardVersion)
                assertEquals("Independent Bayer", metadata.uniqueCameraModel)
                assertEquals(7, metadata.storedWidth)
                assertEquals(7, metadata.storedHeight)
                assertEquals(DngSensor.ActiveArea(1, 1, 6, 6), metadata.activeArea)
                assertEquals(DngSensor.BayerPattern.valueOf(pattern), metadata.bayer)
                assertEquals(1_024, metadata.whiteLevel)
                assertEquals(listOf(64.0, 128.0, 192.0, 256.0), metadata.blackLevels)
                assertEquals(listOf(.5, 1.0, .75), metadata.asShotNeutral)
                assertEquals(listOf(1.0, -.125, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), metadata.colorMatrix1)
                assertEquals(21, metadata.calibrationIlluminant1)

                val expected = FloatArray(15) { if (it % 3 == 2) 1f else .5f }
                for (y in 0 until 5) {
                    for (x in 0 until 5) {
                        val phase = (y % 2) * 2 + x % 2
                        val normal = when (pattern[phase]) {
                            'R' -> .25f
                            'G' -> .5f
                            else -> .75f
                        }
                        val raw = intArrayOf(64, 128, 192, 256)[phase] + (768 * normal).toInt()
                        assertEquals(raw, frame.rawSample(x, y))
                        assertEquals(normal, frame.linearSample(x, y), 0f)
                    }
                    assertArrayEquals(expected, rgb(frame, y), 1e-7f)
                }
                assertTrue(fixture.stripOffsets[2] < fixture.stripOffsets[0])
            }
        }
    }

    @Test fun reconstructsNonconstantAxialAndDiagonalNeighborsAndPreservesSensorRange() {
        val overrides = mapOf(
            (2 to 1) to 288, (1 to 2) to 416, (3 to 2) to 608, (2 to 3) to 864,
            (1 to 1) to 352, (3 to 1) to 448, (1 to 3) to 832, (3 to 3) to 928
        )
        val frame = DngSensor.decode(fixture(overrides = overrides).bytes)
        // Center R=.25, four axial G average .50, four diagonal B average .50.
        assertArrayEquals(floatArrayOf(.5f, .5f, 2f / 3f), rgb(frame, 2).copyOfRange(6, 9), 1e-7f)

        val limits = DngSensor.decode(fixture(overrides = mapOf((0 to 0) to 63, (1 to 1) to 1_100)).bytes)
        assertEquals(-1f / 768f, limits.linearSample(0, 0), 1e-9f)
        assertEquals(-1f / 384f, rgb(limits, 0)[0], 1e-9f)
        assertEquals(1f, limits.linearSample(1, 1), 0f)
        assertEquals(4f / 3f, rgb(limits, 1)[5], 1e-7f)
        // A corner reconstructs B using its single available diagonal, rather than padding the image.
        assertEquals(4f / 3f, rgb(limits, 0)[2], 1e-7f)
    }

    @Test fun integerDefaultCropRetainsAbsoluteBayerAndBlackPhaseAndNeighbors() {
        val active = DngSensor.ActiveArea(1, 1, 6, 6)
        val expectedCrop = DngSensor.DefaultCrop(1, 1, 3, 2)
        val overrides = buildMap {
            for (y in 0..4) for (x in 0..4) {
                val black = ((y and 1) * 2 + (x and 1) + 1) * 64
                put(x to y, black + 100 + 11 * x * x + 3 * x * y + 17 * y * y)
            }
        }
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val preview = if (order == ByteOrder.BIG_ENDIAN) byteArrayOf(-1, 0, -1) else null
            for (pattern in listOf("RGGB", "GRBG", "GBRG", "BGGR")) {
                val full = DngSensor.decode(fixture(order, pattern, preview, overrides, cropSize = null).bytes)
                val raw = fixture(order, pattern, preview, overrides,
                    extraRaw = fractions(50_719, 5, 3, 3, 5, 5), cropSize = shorts(50_720, 3, 2))
                val crop = DngSensor.decode(raw.bytes)
                assertEquals(active, crop.metadata.activeArea)
                assertEquals(DngSensor.DefaultCrop(0, 0, 5, 5), full.metadata.defaultCrop)
                assertEquals(expectedCrop, crop.metadata.defaultCrop)
                assertEquals(5, crop.width)
                assertEquals(5, crop.height)
                assertEquals(full.rawSample(1, 1), crop.rawSample(1, 1))
                assertEquals(full.metadata.maximumBlackLevel, crop.metadata.maximumBlackLevel, 0.0)
                for (space in DngColorTransform.Space.entries) {
                    val fullColor = DngColorTransform.fromVerifiedFrame(full, space)
                    val cropColor = DngColorTransform.fromVerifiedFrame(crop, space)
                    assertEquals(3, cropColor.width)
                    assertEquals(2, cropColor.height)
                    for (y in 0 until cropColor.height) {
                        val untrimmed = FloatArray(15)
                        val trimmed = FloatArray(9)
                        fullColor.writeLinearRgbRow(1 + y, untrimmed)
                        cropColor.writeLinearRgbRow(y, trimmed)
                        assertArrayEquals(untrimmed.copyOfRange(3, 12), trimmed, 0f)
                    }
                }
                if (pattern == "RGGB") {
                    val span = FloatArray(9)
                    crop.writeCameraRgbSpan(1, 1, 3, span)
                    // R uses the four diagonal samples, including support left/above
                    // the crop. G uses all four axials and B is the native sample.
                    assertArrayEquals(floatArrayOf(159f / 384f, 145f / 768f, 131f / 576f),
                        span.copyOfRange(0, 3), 1e-7f)
                    val sentinel = FloatArray(9) { -7f }
                    var calls = 0
                    assertThrows(CancellationException::class.java) {
                        crop.writeCameraRgbSpan(1, 1, 3, sentinel) {
                            if (++calls == 3) throw CancellationException()
                        }
                    }
                    assertArrayEquals(FloatArray(9) { -7f }, sentinel, 0f)
                }
            }
        }
    }

    @Test fun defaultCropTagsRejectFractionalMalformedAndOutsideRecords() {
        val origin = shorts(50_719, 1, 1)
        val cropped = fixture(extraRaw = origin, cropSize = longs(50_720, 3, 2))
        val malformed = listOf(
            fixture(extraRaw = origin, cropSize = longs(50_720, 5, 2)).bytes,
            fixture(extraRaw = origin, cropSize = longs(50_720, 0, 2)).bytes,
            fixture(extraRaw = origin, cropSize = longs(50_720, -1, 2)).bytes,
            fixture(extraRaw = shorts(50_719, 1), cropSize = longs(50_720, 3, 2)).bytes,
            fixture(extraRaw = fractions(50_719, 5, 1, 0, 1, 1), cropSize = longs(50_720, 3, 2)).bytes,
            fixture(extraRaw = fractions(50_719, 10, 1, 1, 1, 1), cropSize = longs(50_720, 3, 2)).bytes,
            cropped.edit { putInt(cropped.entry(50_720) + 8, cropped.payload(50_719)) }
        )
        malformed.forEach { bytes ->
            assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) }
        }
        val unsupported = listOf(
            fixture(extraRaw = fractions(50_719, 5, 1, 2, 1, 1), cropSize = longs(50_720, 3, 2)).bytes,
            fixture(extraRaw = origin, cropSize = fractions(50_720, 5, 7, 2, 2, 1)).bytes,
            fixture(extraRaw = origin, cropSize = longs(50_720, 1, 2)).bytes,
            fixture(extraRaw = origin, cropSize = null).bytes,
            fixture(extraRaw = origin, cropSize = longs(50_720, 3, 2),
                additionalRaw = listOf(fractions(50_718, 5, 1, 1, 2, 1))).bytes
        )
        unsupported.forEach { bytes ->
            assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(bytes) }
        }
        val rationalSize = DngSensor.decode(fixture(cropSize = fractions(50_720, 5, 9, 3, 4, 2)).bytes)
        assertEquals(DngSensor.DefaultCrop(0, 0, 3, 2), rationalSize.metadata.defaultCrop)
    }

    @Test fun rawSubIfdWinsOverAnUnrelatedEmbeddedPreviewAndOwnsInputBytes() {
        val first = fixture(preview = byteArrayOf(-1, 0, -1))
        val second = fixture(preview = byteArrayOf(0, -1, 0))
        assertFalse(first.bytes.contentEquals(second.bytes))
        val frame = DngSensor.decode(first.bytes)
        val alternative = DngSensor.decode(second.bytes)
        first.bytes.fill(0)
        for (y in 0 until frame.height) {
            assertArrayEquals(rgb(alternative, y), rgb(frame, y), 0f)
        }
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 0).copyOfRange(0, 3), 0f)
    }

    @Test fun interleavedSensorFieldsCannotBeDeclaredOnTheEmbeddedPreview() {
        val preview = byteArrayOf(16, 48, 96)
        val original = DngSensor.decode(fixture(preview = preview).bytes)
        val neutral = DngSensor.decode(fixture(preview = preview,
            extraCalibration = listOf(shorts(50_975, 1), longs(52_547, 1))).bytes)
        assertEquals(original.rawSample(0, 0), neutral.rawSample(0, 0))
        for (tag in listOf(50_975, 52_547)) {
            val misplaced = fixture(preview = preview, extraCalibration = listOf(shorts(tag, 2)))
            assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(misplaced.bytes) }
        }
    }

    @Test fun defaultStripHeightAndBackwardVersionUseTheirTiffAndDngDefaults() {
        val single = fixture(rowsPerStrip = null, explicitBackwardVersion = false)
        val frame = DngSensor.decode(single.bytes)
        assertEquals(1, single.stripOffsets.size)
        assertEquals("1.7.0.0", frame.metadata.backwardVersion)
        assertEquals(256, frame.rawSample(4, 4))
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 4).copyOfRange(12, 15), 0f)
    }

    @Test fun rejectsMalformedIfdsOffsetsStripsAndCalibrationBeforeReturningAFrame() {
        val source = fixture(preview = byteArrayOf(-1, 0, -1))
        val rawOffsets = source.payload(273, raw = true)
        val stripBytes = source.payload(279, raw = true)
        val firstRawEntry = source.rawIfd + 2
        val cases = mapOf(
            "bad magic" to source.edit { putShort(2, 11) },
            "odd root offset" to source.edit { putInt(4, 9) },
            "unsigned root offset outside source" to source.edit { putInt(4, -1) },
            "truncated IFD" to source.bytes.copyOf(source.rawIfd + 3),
            "duplicate sorted tag" to source.edit { putShort(firstRawEntry + 12, getShort(firstRawEntry)) },
            "SubIFD self-reference" to source.edit { putInt(source.payload(330), 8) },
            "field offset outside source" to source.edit { putInt(source.entry(50_721) + 8, -8) },
            "unsigned field count overflow" to source.edit { putInt(source.entry(50_721) + 4, -1) },
            "wrong strip count" to source.edit { putInt(source.entry(273, raw = true) + 4, 2) },
            "strip offset outside source" to source.edit { putInt(rawOffsets, -1) },
            "overlapping strips" to source.edit { putInt(rawOffsets + 4, getInt(rawOffsets)) },
            "strip overlaps an IFD" to source.edit { putInt(rawOffsets, source.rawIfd) },
            "last strip has an extra row" to source.edit { putInt(stripBytes + 8, 28) },
            "truncated sensor payload" to source.bytes.copyOf(source.bytes.size - 1),
            "rows per strip zero" to source.edit { putInt(source.payload(278, raw = true), 0) },
            "inverted active area" to source.edit { putInt(source.payload(50_829, raw = true) + 8, 0) },
            "zero neutral denominator" to source.edit { putInt(source.payload(50_728) + 4, 0) },
            "zero neutral" to source.edit { putInt(source.payload(50_728), 0) },
            "unterminated camera model" to source.edit { put(source.payload(50_708) + 17, 65) },
            "white and max black coincide" to source.edit { putInt(source.payload(50_717, raw = true), 256) }
        )
        cases.forEach { (name, bytes) -> assertThrows(name, IOException::class.java) { DngSensor.decode(bytes) } }
    }

    @Test fun allTiffOrientationsRetainTheCalibratedNativeCropSamples() {
        val physical = fixture()
        fun frame(orientation: Int) = DngColorTransform.fromVerifiedFrame(DngSensor.decode(physical.edit {
            putShort(physical.payload(274), orientation.toShort())
        }), DngColorTransform.Space.LINEAR_SRGB)
        val native = frame(1)
        val w = native.width
        val h = native.height
        val reference = Array(h) { y -> FloatArray(w * 3).also { native.writeLinearRgbRow(y, it) } }
        for (orientation in 1..8) {
            val upright = frame(orientation)
            assertEquals(if (orientation < 5) w else h, upright.width)
            assertEquals(if (orientation < 5) h else w, upright.height)
            for (y in 0 until upright.height) {
                val actual = FloatArray(upright.width * 3)
                upright.writeLinearRgbRow(y, actual)
                for (x in 0 until upright.width) {
                    val (sx, sy) = when (orientation) {
                        1 -> x to y
                        2 -> w - 1 - x to y
                        3 -> w - 1 - x to h - 1 - y
                        4 -> x to h - 1 - y
                        5 -> y to x
                        6 -> y to h - 1 - x
                        7 -> w - 1 - y to h - 1 - x
                        else -> w - 1 - y to x
                    }
                    assertArrayEquals(reference[sy].copyOfRange(sx * 3, sx * 3 + 3),
                        actual.copyOfRange(x * 3, x * 3 + 3), 0f)
                }
            }
        }
    }

    @Test fun rejectsUnsupportedSensorModesAndDeclaredBudgetsBeforeDecodingPixels() {
        val source = fixture()
        val cases = mapOf(
            "BigTIFF" to source.edit { putShort(2, 43) },
            "oversize IFD" to source.edit { putShort(8, 129) },
            "oversize dimensions" to source.edit { putInt(source.payload(256), 1_401) },
            "unknown image orientation" to source.edit { putShort(source.payload(274), 9) },
            "non-Bayer mosaic" to source.edit { put(source.payload(33_422), 1) },
            "unsupported uncompressed 7-bit sensor" to source.edit { putShort(source.payload(258), 7) },
            "unsupported lossless Deflate sensor" to source.edit { putShort(source.payload(259), 8) },
            "future DNG version" to source.edit { put(source.payload(50_706) + 1, 8) },
            "unsupported Stage 1 opcode" to fixture(extraRaw = datum(51_008, 7, 20,
                ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
                    .putInt(1).putInt(99).putInt(0x01030000).putInt(0).putInt(0).array())).bytes,
            "oversized Stage 1 opcode count" to fixture(extraRaw = datum(51_008, 7, 4,
                byteArrayOf(0, 0, 0, 5))).bytes,
            "unsupported row interleave" to fixture(extraRaw = shorts(50_975, 2)).bytes,
            "unsupported column interleave" to fixture(extraRaw = shorts(52_547, 2)).bytes
        )
        cases.forEach { (name, bytes) ->
            assertThrows(name, DngSensor.Unsupported::class.java) { DngSensor.decode(bytes) }
        }
        var callbacks = 0
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(ByteArray(DngSensor.MAX_SOURCE_BYTES + 1)) { callbacks++ }
        }
        assertEquals(0, callbacks)
    }

    @Test fun linearizationPreservesStoredCodesAndAppliesUnsignedLookupBeforeBlackAndWhite() {
        val table = shorts(50_712, 32, 128, 384, 640)
        val stored = mapOf(
            (0 to 0) to 0, (1 to 0) to 1, (0 to 1) to 2, (1 to 1) to 3,
            (2 to 0) to 4, (3 to 0) to 65_535
        )
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val wire = fixture(order = order, overrides = stored, extraRaw = table)
            val frame = DngSensor.decode(wire.bytes)
            assertEquals(4, frame.metadata.linearizationEntries)
            for ((coordinate, code) in stored) assertEquals(code, frame.rawSample(coordinate.first, coordinate.second))
            // Active-area black phases are 64,128,192,256. Each mapped value
            // is normalized by WhiteLevel 1024 minus the largest phase black.
            assertEquals(-32f / 768f, frame.linearSample(0, 0), 1e-7f)
            assertEquals(0f, frame.linearSample(1, 0), 0f)
            assertEquals(.25f, frame.linearSample(0, 1), 0f)
            assertEquals(.5f, frame.linearSample(1, 1), 0f)
            assertEquals(.75f, frame.linearSample(2, 0), 0f)
            assertEquals(512f / 768f, frame.linearSample(3, 0), 1e-7f)
        }

        val compressed = JPEG_STRIPS_12.map { Base64.getDecoder().decode(it) }
        val lossless = DngSensor.decode(fixture(jpegStrips = compressed, bitsPerSample = 12,
            whiteLevel = 60_000, extraRaw = shorts(50_712, 1_000, 50_000)).bytes)
        assertEquals(2, lossless.metadata.linearizationEntries)
        assertEquals(60_000, lossless.metadata.whiteLevel)
        assertEquals(256, lossless.rawSample(0, 0))
        assertEquals((50_000 - 64).toFloat() / (60_000 - 256), lossless.linearSample(0, 0), 1e-7f)
        val withoutWhite = DngSensor.decode(fixture(jpegStrips = compressed, bitsPerSample = 12,
            whiteLevel = null, extraRaw = shorts(50_712, 1_000, 50_000)).bytes)
        assertEquals(4_095, withoutWhite.metadata.whiteLevel)
        assertEquals(1f, withoutWhite.linearSample(0, 0), 0f)
    }

    @Test fun malformedOutOfRawAndOversizedLinearizationTablesAreRejectedBeforePixels() {
        val input = fixture(extraRaw = shorts(50_712, 32, 128, 384, 640))
        val address = input.entry(50_712)
        val malformed = listOf(
            fixture(extraRaw = longs(50_712, 32, 128)).bytes,
            input.edit { putInt(address + 4, 0) },
            input.edit { putInt(address + 8, input.rawIfd) },
            input.edit { putInt(address + 8, input.bytes.size - 2) },
            fixture(preview = byteArrayOf(-1, 0, -1), extraCalibration = listOf(shorts(50_712, 32, 128))).bytes
        )
        for (bytes in malformed) assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) }

        val arrayOffset = (input.bytes.size + 1) and -2
        val count = 65_537
        val oversized = input.edit {
            putInt(address + 4, count)
            putInt(address + 8, arrayOffset)
        }.copyOf(arrayOffset + count * 2)
        assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(oversized) }
    }

    @Test fun signedBlackDeltasFollowActiveAreaAndNormalizeAcrossActualRepeatPhases() {
        val horizontal = fractions(50_715, 10, -9, 2, 31, 2, 15, 2, -1, 2, 3, 2)
        val vertical = fractions(50_716, 10, -17, 2, 9, 2, 27, 2, -5, 2, 1, 2)
        val lookup = shorts(50_712, 20, 50, 300, 500, 700, 1_400)
        val stored = mapOf((0 to 0) to 1, (1 to 0) to 2, (0 to 1) to 3, (1 to 1) to 4,
            (2 to 2) to 3, (3 to 3) to 4, (4 to 4) to 65_535)
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val input = fixture(order = order, overrides = stored, additionalRaw = listOf(horizontal, vertical, lookup))
            val frame = DngSensor.decode(input.bytes)
            assertEquals(DngSensor.ActiveArea(1, 1, 6, 6), frame.metadata.activeArea)
            // At (1,1), the odd/odd black phase is 256 + 15.5 + 4.5 = 276.
            // The highest vertical delta belongs to even rows and cannot raise this phase.
            assertEquals(276.0, frame.metadata.maximumBlackLevel, 0.0)
            for ((coordinate, code) in stored) assertEquals(code, frame.rawSample(coordinate.first, coordinate.second))
            assertEquals((50f - 51f) / 748f, frame.linearSample(0, 0), 1e-7f)
            assertEquals((300f - 135f) / 748f, frame.linearSample(1, 0), 1e-7f)
            assertEquals((500f - 192f) / 748f, frame.linearSample(0, 1), 1e-7f)
            assertEquals((700f - 276f) / 748f, frame.linearSample(1, 1), 1e-7f)
            assertEquals((500f - 85f) / 748f, frame.linearSample(2, 2), 1e-7f)
            assertEquals((700f - 253f) / 748f, frame.linearSample(3, 3), 1e-7f)
            assertEquals(1f, frame.linearSample(4, 4), 0f)
        }
    }

    @Test fun absentAxesAreZeroAndNegativeMaximumStaysNegativeInLosslessDng() {
        val horizontal = fractions(50_715, 10, -300, 1, -400, 1, -300, 1, -400, 1, -300, 1)
        val strips = JPEG_STRIPS_12.map { Base64.getDecoder().decode(it) }
        val decoded = DngSensor.decode(fixture(extraRaw = horizontal, jpegStrips = strips, bitsPerSample = 12).bytes)
        assertEquals(-108.0, decoded.metadata.maximumBlackLevel, 0.0)
        assertEquals(256, decoded.rawSample(0, 0))
        assertEquals((256 - (64 - 300)).toFloat() / (1_024 + 108), decoded.linearSample(0, 0), 1e-7f)

        val vertical = fractions(50_716, 10, -15, 2, 9, 2, 27, 2, -5, 2, 1, 2)
        val single = DngSensor.decode(fixture(extraRaw = vertical).bytes)
        assertEquals(260.5, single.metadata.maximumBlackLevel, 0.0)
        assertEquals((256f - 56.5f) / (1024f - 260.5f), single.linearSample(0, 0), 1e-7f)
    }

    @Test fun activeSignedCorrectionsMayLowerAnAboveWhiteBaselineIntoRange() {
        fun raisedBaseline(input: Fixture): ByteArray = input.edit {
            val start = input.payload(50_714)
            repeat(4) { putShort(start + it * 2, 2_000) }
        }
        assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(raisedBaseline(fixture())) }
        val horizontal = fractions(50_715, 10, -1500, 1, -1500, 1, -1500, 1, -1500, 1, -1500, 1)
        val corrected = DngSensor.decode(raisedBaseline(fixture(extraRaw = horizontal)))
        assertEquals(500.0, corrected.metadata.maximumBlackLevel, 0.0)
        assertEquals((256f - 500f) / (1024f - 500f), corrected.linearSample(0, 0), 1e-7f)
    }

    @Test fun rejectsMalformedBlackAxesBeforeReturningAnyFrame() {
        val axis = fractions(50_715, 10, -9, 2, 31, 2, 15, 2, -1, 2, 3, 2)
        val source = fixture(extraRaw = axis)
        val cases = listOf(
            fixture(extraRaw = fractions(50_715, 5, 1, 1, 2, 1, 3, 1, 4, 1, 5, 1)).bytes,
            fixture(extraRaw = fractions(50_716, 10, 1, 1, 2, 1, 3, 1, 4, 1, 5, 1, 6, 1, 7, 1)).bytes,
            source.edit { putInt(source.payload(50_715) + 4, 0) },
            source.edit { putInt(source.entry(50_715) + 8, source.rawIfd) },
            fixture(preview = byteArrayOf(-1, 0, -1), extraCalibration = listOf(axis)).bytes,
            fixture(extraRaw = fractions(50_715, 10, 0, 1, 768, 1, 0, 1, 0, 1, 0, 1)).bytes
        )
        for (bytes in cases) assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) }
    }

    @Test fun cancellationCannotPublishAnIncompleteFrameOrRow() {
        val source = fixture()
        val cancel = CancellationException("The sensor request was superseded")
        var checked = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            DngSensor.decode(source.bytes) { if (++checked == 8) throw cancel }
        })
        val frame = DngSensor.decode(source.bytes)
        val output = FloatArray(frame.width * 3 + 2) { -42f }
        checked = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            frame.writeCameraRgbRow(2, output) { if (++checked == 3) throw cancel }
        })
        assertArrayEquals(FloatArray(output.size) { -42f }, output, 0f)
        frame.writeCameraRgbRow(2, output)
        assertEquals(.5f, output[0], 0f)
        assertEquals(-42f, output.last(), 0f)
    }

    @Test fun absentAndExplicitIdentityCalibrationAllowTheSameVerifiedSensorColor() {
        val explicit = fixture(extraCalibration = listOf(
            fractions(50_727, 5, 2, 2, 3, 3, 5, 5),
            identityMatrix(50_723),
            fractions(50_730, 10, 0, 2),
            fractions(51_109, 5, 0, 7)
        ))
        val default = DngSensor.decode(fixture().bytes)
        val identity = DngSensor.decode(explicit.bytes)
        assertSame(DngSensor.CalibrationSupport.Verified, default.metadata.calibrationSupport)
        assertSame(DngSensor.CalibrationSupport.Verified, identity.metadata.calibrationSupport)
        assertEquals(256, identity.rawSample(0, 0))
        val expected = FloatArray(15)
        val actual = FloatArray(15)
        val space = DngColorTransform.Space.LINEAR_DISPLAY_P3
        DngColorTransform.fromVerifiedFrame(default, space).writeLinearRgbRow(2, expected)
        DngColorTransform.fromVerifiedFrame(identity, space).writeLinearRgbRow(2, actual)
        assertArrayEquals(expected, actual, 0f)
    }

    @Test fun individualCalibrationUsesMatchingUtf8SignaturesAndAlwaysAppliesAnalogBalance() {
        val analog = fractions(50_727, 5, 2, 1, 1, 1, 1, 1)
        val camera = fractions(50_723, 10, 1, 1, 0, 1, 0, 1, 1, 8, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1)
        val label = "fixture-é\u0000".toByteArray(Charsets.UTF_8)
        val different = "fixture-É\u0000".toByteArray(Charsets.UTF_8)
        val cameraSignature = datum(50_931, 1, label.size, label)
        val matching = datum(50_932, 2, label.size, label)
        val mismatched = datum(50_932, 2, different.size, different)
        // Independent expansion of AB × CC × CM. Row 2 depends on the 1/8
        // camera cross term and the -1/8 reference cross term.
        val effective = listOf(2.0, -.25, 0.0, .125, 63.0 / 64.0, 0.0, 0.0, 0.0, 1.0)
        val withoutCamera = listOf(2.0, -.25, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for ((signatures, expectedMatrix) in listOf(
                listOf(cameraSignature, matching) to effective,
                listOf(cameraSignature, mismatched) to withoutCamera,
                listOf(cameraSignature) to withoutCamera,
                emptyList<Entry>() to effective
            )) {
                val frame = DngSensor.decode(fixture(order = order, extraCalibration = listOf(analog, camera) + signatures).bytes)
                assertSame(DngSensor.CalibrationSupport.Verified, frame.metadata.calibrationSupport)
                assertInspectable(frame)
                val sensor = FloatArray(15)
                frame.writeCameraRgbRow(2, sensor)
                for (space in DngColorTransform.Space.entries) {
                    val reference = DngColorTransform.fromSingleCalibration(
                        expectedMatrix, listOf(.5, 1.0, .75), space
                    )
                    val expected = FloatArray(15)
                    val output = FloatArray(15)
                    reference.writeLinearRgbRow(sensor, expected)
                    val calibrated = DngColorTransform.fromVerifiedFrame(frame, space)
                    calibrated.writeLinearRgbRow(2, output)
                    assertArrayEquals(expected, output, 0f)
                    assertEquals(reference.sourceWhite, calibrated.sourceWhite)
                }
            }
        }
    }

    @Test fun forwardMatrixUsesReferenceNeutralAndEffectiveCameraCalibrationBeforeD50Conversion() {
        val analog = fractions(50_727, 5, 2, 1, 1, 1, 1, 1)
        val camera = fractions(50_723, 10, 1, 1, 0, 1, 0, 1, 1, 8, 1, 1, 1, 8, 0, 1, 0, 1, 1, 1)
        val signature = "camera\u0000".toByteArray(Charsets.US_ASCII)
        val different = "other\u0000".toByteArray(Charsets.US_ASCII)
        val tags = listOf(analog, camera, forwardMatrix1(), datum(50_931, 1, signature.size, signature))
        for ((profile, srgb, p3) in listOf(
            Triple(signature, floatArrayOf(.38422185f, .41114045f, 1.09206186f),
                floatArrayOf(.38900093f, .41024691f, 1.03067312f)),
            Triple(different, floatArrayOf(.29757617f, .51379693f, 1.07979524f),
                floatArrayOf(.33596358f, .50661966f, 1.02545605f))
        )) {
            // Independent values from reference sensor signal / reference neutral,
            // then the normalized diagonal D50 profile and Bradford conversion.
            val frame = DngSensor.decode(fixture(extraCalibration = tags + datum(50_932, 2, profile.size, profile)).bytes)
            assertInspectable(frame)
            assertSame(DngSensor.CalibrationSupport.Verified, frame.metadata.calibrationSupport)
            for ((space, expected) in listOf(DngColorTransform.Space.LINEAR_SRGB to srgb,
                DngColorTransform.Space.LINEAR_DISPLAY_P3 to p3)) {
                val output = FloatArray(15)
                DngColorTransform.fromVerifiedFrame(frame, space).writeLinearRgbRow(2, output)
                for (x in 0 until 5) {
                    assertArrayEquals(expected, output.copyOfRange(x * 3, x * 3 + 3), 0.000002f)
                }
            }
        }
    }

    @Test fun forwardMatrixWithWrongWhiteCannotProduceCalibratedOutput() {
        val frame = DngSensor.decode(fixture(extraCalibration = listOf(identityMatrix(50_964))).bytes)
        assertInspectable(frame)
        val error = assertThrows(DngSensor.Malformed::class.java) {
            DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB)
        }
        assertEquals("DNG ForwardMatrix1 does not map camera white to D50.", error.message)
    }

    @Test fun dngDefaultExposureAddsBothTagsInLinearRgbAndKeepsTheSensorOriginal() {
        val baseline = DngSensor.decode(fixture().bytes)
        val signed = DngSensor.decode(fixture(extraCalibration = listOf(
            fractions(50_730, 10, 3, 2), fractions(51_109, 10, -1, 2)
        )).bytes)
        val unsigned = DngSensor.decode(fixture(extraCalibration = listOf(
            fractions(50_730, 10, -3, 2), fractions(51_109, 5, 1, 2)
        )).bytes)
        assertEquals(2.0, signed.metadata.baselineExposureGain, 0.0)
        assertEquals(.5, unsigned.metadata.baselineExposureGain, 0.0)
        assertInspectable(signed)
        assertInspectable(unsigned)
        for (space in DngColorTransform.Space.entries) {
            val expected = FloatArray(baseline.width * 3)
            DngColorTransform.fromVerifiedFrame(baseline, space).writeLinearRgbRow(2, expected)
            for ((source, factor) in listOf(signed to 2f, unsigned to .5f)) {
                val actual = FloatArray(expected.size)
                DngColorTransform.fromVerifiedFrame(source, space).writeLinearRgbRow(2, actual)
                assertArrayEquals(FloatArray(expected.size) { expected[it] * factor }, actual, 0f)
            }
        }
    }

    @Test fun meaningfulOptionalProfileTransformsRejectOnlyCalibratedColor() {
        val cases = listOf(
            "Output-referred" to listOf(shorts(50_879, 1)),
            "ForwardMatrix" to listOf(identityMatrix(50_965)),
            "ForwardMatrix" to listOf(identityMatrix(52_532)),
            "More than one" to listOf(identityMatrix(50_722), shorts(50_779, 24)),
            "More than one" to listOf(identityMatrix(52_531), shorts(52_529, 24)),
            "profile exposure" to listOf(fractions(50_730, 10, -200, 1)),
            "profile exposure" to listOf(fractions(51_109, 5, 200, 1)),
            "Embedded or selected" to listOf(datum(50_934, 2, 9, "Portrait\u0000".toByteArray(Charsets.US_ASCII)))
        )
        for ((reason, tags) in cases) {
            val frame = DngSensor.decode(fixture(extraCalibration = tags).bytes)
            assertInspectable(frame)
            val support = frame.metadata.calibrationSupport as DngSensor.CalibrationSupport.Unsupported
            assertTrue(support.reason.contains(reason))
            val failure = assertThrows(DngSensor.Unsupported::class.java) {
                DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB)
            }
            assertEquals(support.reason, failure.message)
        }

        val supportedPair = DngSensor.decode(fixture(
            capturedWhiteXy = fractions(50_729, 5, 332_430, 1_000_000, 347_440, 1_000_000),
            extraCalibration = listOf(identityMatrix(50_722), shorts(50_779, 23))
        ).bytes)
        assertEquals(256, supportedPair.rawSample(0, 0))
        assertEquals(.25f, supportedPair.linearSample(0, 0), 0f)
        assertEquals(21, supportedPair.metadata.calibrationIlluminant1)
        assertEquals(DngSensor.CalibrationSupport.Verified, supportedPair.metadata.calibrationSupport)
    }

    @Test fun malformedOptionalProfileMetadataFailsClosedOnlyAtCalibratedBoundary() {
        val beforeForwardMatrix = fixture(extraCalibration = listOf(forwardMatrix1())).let { source ->
            source.edit {
                put(source.payload(50_706) + 1, 1)
                put(source.payload(50_706) + 2, 0)
            }
        }
        val cases = listOf(
            beforeForwardMatrix,
            fixture(extraCalibration = listOf(fractions(50_727, 5, 1, 0, 1, 1, 1, 1))).bytes,
            fixture(extraCalibration = listOf(shorts(50_727, 1, 1, 1))).bytes,
            fixture(extraCalibration = listOf(fractions(50_723, 10, 1, 1))).bytes,
            fixture(extraCalibration = listOf(datum(50_931, 1, 2, byteArrayOf(0xC3.toByte(), 0)))).bytes,
            fixture(extraCalibration = listOf(datum(50_932, 2, 2, byteArrayOf(65, 66)))).bytes,
            fixture(extraCalibration = listOf(datum(50_931, 1, 3, byteArrayOf(65, 0, 0)))).bytes,
            fixture(extraCalibration = listOf(shorts(50_932, 1))).bytes,
            fixture(extraCalibration = listOf(shorts(50_879, 3))).bytes,
            fixture(preview = byteArrayOf(-1, 0, -1), extraRaw = datum(50_931, 1, 1, byteArrayOf(0))).bytes,
            fixture(extraCalibration = listOf(fractions(50_964, 10, 1, 1))).bytes,
            fixture(preview = byteArrayOf(-1, 0, -1), extraRaw = forwardMatrix1()).bytes,
            fixture(extraCalibration = listOf(fractions(51_109, 5, 0, 0))).bytes,
            fixture(extraCalibration = listOf(fractions(50_729, 5, 3127, 10000, 3290, 10000))).bytes,
            fixture(preview = byteArrayOf(-1, 0, -1), extraRaw = identityMatrix(50_723)).bytes
        )
        cases.forEach { bytes ->
            val frame = DngSensor.decode(bytes)
            assertInspectable(frame)
            val support = frame.metadata.calibrationSupport as DngSensor.CalibrationSupport.Malformed
            val failure = assertThrows(DngSensor.Malformed::class.java) {
                DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_DISPLAY_P3)
            }
            assertEquals(support.reason, failure.message)
        }
    }

    @Test fun independentlyEncodedLosslessBayerMatchesSensorAndCalibratedColorThroughTheStreamAdapter() {
        val compressed = Base64.getDecoder().decode(CALIBRATED_JPEG_TIFF)
        val uncompressed = Base64.getDecoder().decode(CALIBRATED_UNCOMPRESSED_TIFF)
        val sha = "dd7a9fe00994a9a241ea6869afc3acc2a3ab56a46d3f7585f84e47bafcf31299"
        assertEquals(540, compressed.size)
        assertEquals(sha, MessageDigest.getInstance("SHA-256").digest(compressed)
            .joinToString("") { "%02x".format(it.toInt() and 255) })

        val sensor = DngSensor.decode(compressed)
        val original = DngSensor.decode(uncompressed)
        assertEquals(DngSensor.ActiveArea(1, 1, 5, 4), sensor.metadata.activeArea)
        assertEquals(DngSensor.CalibrationSupport.Verified, sensor.metadata.calibrationSupport)
        val color = DngColorTransform.fromVerifiedFrame(sensor, DngColorTransform.Space.LINEAR_SRGB)
        val known = floatArrayOf(.259903050f, .519882436f, 1.075484210f)
        for (y in 0 until 4) {
            for (x in 0 until 3) assertEquals(original.rawSample(x, y), sensor.rawSample(x, y))
            val row = FloatArray(9)
            color.writeLinearRgbRow(y, row)
            assertArrayEquals(FloatArray(9) { known[it % 3] }, row, 2e-7f)
        }
        val expected = RegularPrecisionSource.Identity(sha, compressed.size.toLong(), 3, 4)
        val source = RegularDngSource.open(compressed.inputStream(), expected)
        assertEquals(expected, source.identity)
        assertArrayEquals(IntArray(4) { 0xFF658BC2.toInt() }, source.displayProxy(2, -1f).straightArgb)
    }

    @Test fun losslessJpegMultistripSensorPreservesBothTiffByteOrdersAndShortFinalStrip() {
        val jpeg = JPEG_STRIPS_16.map { Base64.getDecoder().decode(it) }
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val preview = if (order == ByteOrder.BIG_ENDIAN) byteArrayOf(-1, 0, -1) else null
            val original = DngSensor.decode(fixture(order = order, preview = preview).bytes)
            val bytes = fixture(order = order, jpegStrips = jpeg, preview = preview).bytes
            val compressed = DngSensor.decode(bytes)
            bytes.fill(0)
            assertEquals(order, compressed.metadata.byteOrder)
            assertEquals(original.metadata.activeArea, compressed.metadata.activeArea)
            assertEquals(5, compressed.width)
            assertEquals(5, compressed.height)
            for (y in 0 until compressed.height) {
                for (x in 0 until compressed.width) {
                    assertEquals(original.rawSample(x, y), compressed.rawSample(x, y))
                    assertEquals(original.linearSample(x, y), compressed.linearSample(x, y), 0f)
                }
                assertArrayEquals(rgb(original, y), rgb(compressed, y), 0f)
            }
        }
    }

    @Test fun declaredSampleDepthControlsWhiteDefaultAndRejectsADeeperJpegFrame() {
        val jpeg = JPEG_STRIPS_12.map { Base64.getDecoder().decode(it) }
        val source = fixture(jpegStrips = jpeg, bitsPerSample = 12, whiteLevel = null)
        val frame = DngSensor.decode(source.bytes)
        assertEquals(4_095, frame.metadata.whiteLevel)
        assertEquals(256, frame.rawSample(0, 0))
        assertEquals(192f / (4095 - 256), frame.linearSample(0, 0), 1e-8f)

        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(source.edit { putShort(source.payload(258), 11) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(fixture(jpegStrips = jpeg, bitsPerSample = 12, whiteLevel = 4096).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(source.edit { putShort(source.payload(258), 17) })
        }
    }

    @Test fun compressedSourceRejectsOldVersionsExternalTablesAndInvalidStripOwnership() {
        val jpeg = JPEG_STRIPS_16.map { Base64.getDecoder().decode(it) }
        val source = fixture(jpegStrips = jpeg)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(source.edit {
                put(source.payload(50_706) + 1, 0)
                put(source.payload(50_706) + 2, 0)
            })
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(jpegStrips = jpeg, extraRaw = shorts(266, 2)).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(fixture(jpegStrips = jpeg, extraRaw = datum(347, 7, 4, byteArrayOf(0, 0, 0, 0))).bytes)
        }

        val bytes = source.payload(279)
        val offsets = source.payload(273)
        val cases = listOf(
            source.edit { putInt(bytes, 0) },
            source.edit { putInt(bytes, -1) },
            source.edit { putInt(offsets + 4, getInt(offsets)) },
            source.edit { putInt(offsets, source.rawIfd) },
            source.edit { putInt(bytes, jpeg[0].size + 1) } + byteArrayOf(0),
            source.edit { put(source.stripOffsets[2] + jpeg[2].size - 1, 0) },
            source.bytes.copyOf(source.bytes.size - 1)
        )
        for (malformed in cases) {
            assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(malformed) }
        }
        val ordinary = fixture()
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(ordinary.edit { putShort(ordinary.payload(259), 7) })
        }
    }

    @Test fun cancelledCompressedCaptureCannotReturnAnyOfThePartiallyDecodedStrips() {
        val jpeg = JPEG_STRIPS_16.map { Base64.getDecoder().decode(it) }
        val fixture = fixture(jpegStrips = jpeg)
        var fullChecks = 0
        DngSensor.decode(fixture.bytes) { fullChecks++ }
        val cancel = CancellationException("The compressed source was superseded")
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            DngSensor.decode(fixture.bytes) { if (++checks == fullChecks - 4) throw cancel }
        })
        assertEquals(256, DngSensor.decode(fixture.bytes).rawSample(0, 0))
    }

    @Test fun linearRawNormalizesEachNativePlaneAcrossCropStripsTilesAndEndianness() {
        for (lossless in listOf(false, true)) {
            for ((order, tiled, preview) in listOf(
                Triple(ByteOrder.LITTLE_ENDIAN, false, false),
                Triple(ByteOrder.BIG_ENDIAN, true, true)
            )) {
                val frame = DngSensor.decode(linearRawFixture(order, tiled, preview, lossless = lossless).bytes)
                assertEquals(null, frame.metadata.bayer)
                assertEquals(DngSensor.ActiveArea(1, 14, 6, 18), frame.metadata.activeArea)
                assertEquals(DngSensor.DefaultCrop(1, 1, 3, 4), frame.metadata.defaultCrop)
                assertEquals(listOf(1_000.0, 2_000.0, 3_000.0), frame.metadata.blackLevels)
                assertEquals(listOf(41_000, 52_000, 63_000), frame.metadata.whiteLevels)
                assertArrayEquals(intArrayOf(21_000, 14_500, 10_500), IntArray(3) { frame.rawSample(1, 1, it) })
                assertArrayEquals(floatArrayOf(.5f, .25f, .125f), FloatArray(3) { frame.linearSample(1, 1, it) }, 0f)

                val row = FloatArray(9)
                frame.writeCameraRgbSpan(1, 1, 3, row)
                // Exact normalized sensor values for first pixel are [.5, .25, .125].
                // Captured neutral [1, .5, .25] then applies gains [.5, 1, 2].
                assertArrayEquals(floatArrayOf(.25f, .25f, .25f, .125f, .5f, .5f, -.00625f, 1f, 2f), row, 1e-7f)

                val working = DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB)
                working.writeLinearRgbRow(0, row)
                // The identity ColorMatrix maps the first pixel to XYZ [.5, .25, .125],
                // exactly .25 times its captured unit-Y white [2, 1, .5].
                // White adaptation maps that white to D65 and the RGB matrix maps D65 to [1, 1, 1].
                assertArrayEquals(floatArrayOf(.25f, .25f, .25f), row.copyOf(3), 1e-6f)
            }
        }
    }

    @Test fun linearRawDevelopsWithSingleD50Calibration() {
        val image = linearRawFixture(ByteOrder.LITTLE_ENDIAN, tiled = false, preview = false)
        val illuminant = image.payload(50_778)
        val frame = DngSensor.decode(image.edit { putShort(illuminant, 23) })
        assertEquals(23, frame.metadata.calibrationIlluminant1)
        assertArrayEquals(floatArrayOf(.5f, .25f, .125f),
            FloatArray(3) { frame.linearSample(1, 1, it) }, 0f)

        val working = DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB)
        val row = FloatArray(3 * working.width)
        working.writeLinearRgbRow(0, row)
        // With the identity ColorMatrix, the first pixel is exactly one quarter of captured white.
        assertArrayEquals(floatArrayOf(.25f, .25f, .25f), row.copyOf(3), 1e-6f)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(image.edit { putShort(illuminant, 0) })
        }
    }

    @Test fun packedLinearRawUsesInterleavedSampleStrideAndByteAlignedRows() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (tiled in listOf(false, true)) for (depth in listOf(12, 13)) {
                val fixture = packedLinearRawFixture(order, tiled, depth)
                val frame = DngSensor.decode(fixture.bytes)
                assertEquals(null, frame.metadata.bayer)
                assertEquals(DngSensor.ActiveArea(1, 14, 6, 17), frame.metadata.activeArea)
                assertEquals(DngSensor.DefaultCrop(1, 1, 2, 4), frame.metadata.defaultCrop)
                assertEquals(listOf(64.0, 128.0, 256.0), frame.metadata.blackLevels)
                assertEquals(listOf(2064, 2628, 3256), frame.metadata.whiteLevels)
                // The final active column occupies a one-column edge tile stored with full padding.
                for (y in 0 until 5) for (x in 0 until 3) {
                    assertArrayEquals(packedLinearRawPixel(x + 14, y + 1),
                        IntArray(3) { plane -> frame.rawSample(x, y, plane) })
                }
                assertArrayEquals(floatArrayOf(.5f, .25f, .125f),
                    FloatArray(3) { frame.linearSample(1, 1, it) }, 0f)
                val rgb = FloatArray(2 * 3)
                DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB).writeLinearRgbRow(0, rgb)
                // The captured unit-Y white [2, 1, .5] maps to D65. This pixel is .25 of it.
                assertArrayEquals(floatArrayOf(.25f, .25f, .25f), rgb.copyOf(3), 1e-6f)

                val byteCounts = if (tiled) 325 else 279
                val firstBlockBytes = if (tiled) 16 * ((16 * 3 * depth + 7) / 8)
                    else 3 * ((17 * 3 * depth + 7) / 8)
                assertThrows(DngSensor.Malformed::class.java) {
                    DngSensor.decode(fixture.edit { putInt(fixture.payload(byteCounts, true), firstBlockBytes - 1) })
                }
                assertThrows(DngSensor.Unsupported::class.java) {
                    DngSensor.decode(fixture.edit { putShort(fixture.payload(258, true) + 2, 16) })
                }
                assertThrows(DngSensor.Unsupported::class.java) {
                    DngSensor.decode(fixture.edit { putShort(fixture.payload(259, true), 7) })
                }
            }
        }
    }

    @Test fun linearRawRestoresThreePlaneSamplesWithEveryStandardLosslessPredictor() {
        for (predictor in 2..7) {
            for ((order, tiled) in listOf(ByteOrder.LITTLE_ENDIAN to false, ByteOrder.BIG_ENDIAN to true)) {
                val fixture = linearRawFixture(order, tiled, preview = false,
                    lossless = true, losslessPredictor = predictor)
                val frame = DngSensor.decode(fixture.bytes)
                assertEquals(DngSensor.DefaultCrop(1, 1, 3, 4), frame.metadata.defaultCrop)
                assertArrayEquals(intArrayOf(21_000, 14_500, 10_500), IntArray(3) { frame.rawSample(1, 1, it) })
                assertArrayEquals(intArrayOf(11_000, 27_000, 18_000), IntArray(3) { frame.rawSample(2, 1, it) })
                assertArrayEquals(intArrayOf(500, 52_001, 63_001), IntArray(3) { frame.rawSample(3, 1, it) })
            }
        }
    }

    @Test fun linearRawRestoresPointTransformedSamplesInStripsAndTiles() {
        for ((order, tiled) in listOf(ByteOrder.LITTLE_ENDIAN to false, ByteOrder.BIG_ENDIAN to true)) {
            val fixture = linearRawFixture(order, tiled, preview = false, lossless = true,
                losslessPredictor = 5, losslessPointTransform = 2)
            val standard = fixture.edit {
                position(fixture.payload(50_706))
                put(byteArrayOf(1, 1, 0, 0))
            }
            val frame = DngSensor.decode(standard)
            assertEquals("1.1.0.0", frame.metadata.version)
            assertEquals(DngSensor.DefaultCrop(1, 1, 3, 4), frame.metadata.defaultCrop)
            assertArrayEquals(intArrayOf(21_000, 14_500, 10_500), IntArray(3) { frame.rawSample(1, 1, it) })
            assertArrayEquals(intArrayOf(11_000, 27_000, 18_000), IntArray(3) { frame.rawSample(2, 1, it) })
            // The JPEG stores multiples of four with Pt=2, including unsigned codes above 32767.
            assertArrayEquals(intArrayOf(500, 52_000, 63_000), IntArray(3) { frame.rawSample(3, 1, it) })

            val legacy = fixture.edit {
                position(fixture.payload(50_706))
                put(byteArrayOf(1, 0, 0, 0))
                position(fixture.payload(50_707))
                put(byteArrayOf(1, 0, 0, 0))
            }
            val failure = assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(legacy) }
            assertEquals("DNG versions before 1.1 require a different lossless JPEG decoder.", failure.message)
        }
    }

    @Test fun linearRawRejectsExcludedLayoutRangesOpcodesAndColorRecords() {
        val image = linearRawFixture(ByteOrder.LITTLE_ENDIAN, tiled = false, preview = false)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(image.edit { putShort(image.payload(284, true), 2) })
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(image.edit { putShort(image.payload(258, true) + 2, 14) })
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(image.edit { putShort(image.payload(50_713, true), 2) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(image.edit { putInt(image.payload(50_717, true) + 4, 2_000) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(image.edit { putInt(image.payload(279, true), 18 * 3 * 6 - 2) })
        }
        val unknownStageTwo = gainMapList(gainMap(0, 0, 0, 0, 1, 1, 1, 1, 0.0, 1.0, 1f))
        ByteBuffer.wrap(unknownStageTwo).putInt(4, 99)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(linearRawFixture(ByteOrder.LITTLE_ENDIAN, false, false,
                extraRaw = listOf(datum(51_009, 7, unknownStageTwo.size, unknownStageTwo))).bytes)
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(linearRawFixture(ByteOrder.BIG_ENDIAN, true, true,
                extraCalibration = listOf(identityMatrix(50_722))).bytes)
        }
        val outputReferred = DngSensor.decode(linearRawFixture(ByteOrder.BIG_ENDIAN, true, true,
            extraCalibration = listOf(shorts(50_879, 1))).bytes)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngColorTransform.fromVerifiedFrame(outputReferred, DngColorTransform.Space.LINEAR_SRGB)
        }
    }

    private fun assertInspectable(frame: DngSensor.Frame) {
        assertEquals(256, frame.rawSample(0, 0))
        assertEquals(.25f, frame.linearSample(0, 0), 0f)
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 0).copyOfRange(0, 3), 1e-7f)
    }

    private fun forwardMatrix1(): Entry = fractions(50_964, 10,
        9_643, 10_000, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 8_251, 10_000
    )

    private fun identityMatrix(tag: Int): Entry =
        fractions(tag, 10, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1)

    private fun rgb(frame: DngSensor.Frame, y: Int): FloatArray =
        FloatArray(frame.width * 3).also { frame.writeCameraRgbRow(y, it) }

    private data class Entry(val tag: Int, val type: Int, val count: Int, val content: (ByteOrder) -> ByteArray)

    private data class WireField(val entry: Int, val data: Int)

    private data class Fixture(
        val bytes: ByteArray,
        val order: ByteOrder,
        val root: Map<Int, WireField>,
        val raw: Map<Int, WireField>,
        val rawIfd: Int,
        val stripOffsets: List<Int>
    ) {
        private fun field(tag: Int, raw: Boolean): WireField =
            requireNotNull((if (raw) this.raw else root)[tag])

        fun entry(tag: Int, raw: Boolean = false): Int = field(tag, raw).entry
        fun payload(tag: Int, raw: Boolean = false): Int = field(tag, raw).data
        fun edit(patch: ByteBuffer.() -> Unit): ByteArray =
            bytes.copyOf().also { ByteBuffer.wrap(it).order(order).apply(patch) }
    }

    /** Independent fixture writer, with each integer value and its storage selected explicitly. */
    private fun fixture(
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN,
        pattern: String = "RGGB",
        preview: ByteArray? = null,
        overrides: Map<Pair<Int, Int>, Int> = emptyMap(),
        rowsPerStrip: Int? = 3,
        explicitBackwardVersion: Boolean = true,
        extraRaw: Entry? = null,
        extraCalibration: List<Entry> = emptyList(),
        jpegStrips: List<ByteArray>? = null,
        bitsPerSample: Int = 16,
        whiteLevel: Int? = 1_024,
        additionalRaw: List<Entry> = emptyList(),
        cropSize: Entry? = longs(50_720, 5, 5),
        capturedWhiteXy: Entry? = null,
        sensorSide: Int = 7
    ): Fixture {
        val rawRows = rowsPerStrip ?: sensorSide
        val groups = (0 until sensorSide).chunked(rawRows)
        require(jpegStrips == null || jpegStrips.size == groups.size)
        val stripLengths = groups.mapIndexed { i, rows ->
            jpegStrips?.get(i)?.size ?: sensorSide * 2 * rows.size
        }.toIntArray()
        val rawTags = listOf(
            longs(254, 0), longs(256, sensorSide), longs(257, sensorSide), shorts(258, bitsPerSample),
            shorts(259, if (jpegStrips == null) 1 else 7), shorts(262, 32_803), longs(273, *IntArray(groups.size)),
            shorts(274, 1), shorts(277, 1), longs(279, *stripLengths),
            shorts(33_421, 2, 2), datum(33_422, 1, 4, pattern.map {
                when (it) {
                    'R' -> 0
                    'G' -> 1
                    else -> 2
                }.toByte()
            }.toByteArray()),
            shorts(50_713, 2, 2), shorts(50_714, 64, 128, 192, 256),
            longs(50_829, 1, 1, sensorSide - 1, sensorSide - 1)
        ) + listOfNotNull(rowsPerStrip?.let { longs(278, it) }, whiteLevel?.let { longs(50_717, it) },
            extraRaw, cropSize) + additionalRaw
        val calibration = listOf(
            datum(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)),
            datum(50_708, 2, 18, "Independent Bayer\u0000".toByteArray(Charsets.US_ASCII)),
            fractions(50_721, 10, 1, 1, -1, 8, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1),
            capturedWhiteXy ?: fractions(50_728, 5, 1, 2, 1, 1, 3, 4),
            shorts(50_778, 21)
        ) + listOfNotNull(if (explicitBackwardVersion) datum(50_707, 1, 4, byteArrayOf(1, 0, 0, 0)) else null) +
            extraCalibration
        val samples = IntArray(sensorSide * sensorSide) { 65_535 }
        for (y in 0 until sensorSide - 2) for (x in 0 until sensorSide - 2) {
            val phase = (y % 2) * 2 + x % 2
            val aboveBlack = when (pattern[phase]) {
                'R' -> 192
                'G' -> 384
                else -> 576
            }
            samples[(y + 1) * sensorSide + x + 1] = overrides[x to y] ?: ((phase + 1) * 64 + aboveBlack)
        }
        val blocks = groups.mapIndexed { i, rows ->
            jpegStrips?.get(i) ?: ByteBuffer.allocate(rows.size * sensorSide * 2).order(order).apply {
                for (y in rows) for (x in 0 until sensorSide) putShort(samples[y * sensorSide + x].toShort())
            }.array()
        }
        return writeFixture(order, rawTags, calibration, preview, 273, blocks)
    }

    private fun linearRawFixture(
        order: ByteOrder,
        tiled: Boolean,
        preview: Boolean,
        extraRaw: List<Entry> = emptyList(),
        extraCalibration: List<Entry> = emptyList(),
        lossless: Boolean = false,
        losslessPredictor: Int = 1,
        losslessPointTransform: Int = 0
    ): Fixture {
        val width = 18
        val height = 7
        val offsetTag = if (tiled) 324 else 273
        val blocks = if (tiled) {
            List(2) { tile ->
                ByteBuffer.allocate(16 * 16 * 6).order(order).apply {
                    for (y in 0 until 16) for (x in 0 until 16) {
                        linearFixturePixel(tile * 16 + x, y).forEach { putShort(it.toShort()) }
                    }
                }.array()
            }
        } else {
            (0 until height).chunked(3).map { rows ->
                ByteBuffer.allocate(rows.size * width * 6).order(order).apply {
                    for (y in rows) for (x in 0 until width) {
                        linearFixturePixel(x, y).forEach { putShort(it.toShort()) }
                    }
                }.array()
            }
        }
        val stored = if (!lossless) blocks else blocks.mapIndexed { index, block ->
            val blockWidth = if (tiled) 16 else width
            val blockRows = if (tiled) 16 else minOf(3, height - index * 3)
            losslessLinearBlock(block, order, blockWidth, blockRows, losslessPredictor, losslessPointTransform)
        }
        val lengths = stored.map { it.size }.toIntArray()
        val storage = if (tiled) listOf(longs(322, 16), longs(323, 16), longs(325, *lengths))
            else listOf(longs(278, 3), longs(279, *lengths))
        val raw = listOf(
            longs(254, 0), longs(256, width), longs(257, height), shorts(258, 16, 16, 16),
            shorts(259, if (lossless) 7 else 1), shorts(262, 34_892), shorts(274, 1), shorts(277, 3), shorts(284, 1),
            longs(offsetTag, *IntArray(blocks.size)), shorts(339, 1, 1, 1),
            shorts(50_713, 1, 1), shorts(50_714, 1_000, 2_000, 3_000),
            longs(50_717, 41_000, 52_000, 63_000), longs(50_719, 1, 1), longs(50_720, 3, 4),
            longs(50_829, 1, 14, 6, 18)
        ) + storage + extraRaw
        val calibration = listOf(
            datum(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)),
            datum(50_707, 1, 4, byteArrayOf(1, (if (lossless) 1 else 0).toByte(), 0, 0)),
            datum(50_708, 2, 22, "Independent LinearRaw\u0000".toByteArray(Charsets.US_ASCII)),
            identityMatrix(50_721), fractions(50_728, 5, 1, 1, 1, 2, 1, 4), shorts(50_778, 21)
        ) + extraCalibration
        return writeFixture(order, raw, calibration, if (preview) byteArrayOf(22, 45, 69) else null, offsetTag, stored)
    }

    private fun packedLinearRawFixture(order: ByteOrder, tiled: Boolean, depth: Int): Fixture {
        val width = 17
        val height = 7
        val offsetTag = if (tiled) 324 else 273
        val blocks = if (tiled) {
            List(2) { tile -> packLinearRawBlock(tile * 16, 0, 16, 16, depth) }
        } else {
            (0 until height step 3).map { y ->
                packLinearRawBlock(0, y, width, minOf(3, height - y), depth)
            }
        }
        val lengths = blocks.map { it.size }.toIntArray()
        val storage = if (tiled) listOf(longs(322, 16), longs(323, 16), longs(325, *lengths))
            else listOf(longs(278, 3), longs(279, *lengths))
        val raw = listOf(
            longs(254, 0), longs(256, width), longs(257, height), shorts(258, depth, depth, depth),
            shorts(259, 1), shorts(262, 34_892), shorts(266, 1), shorts(274, 1), shorts(277, 3), shorts(284, 1),
            longs(offsetTag, *IntArray(blocks.size)), shorts(339, 1, 1, 1),
            shorts(50_713, 1, 1), shorts(50_714, 64, 128, 256), longs(50_717, 2064, 2628, 3256),
            longs(50_719, 1, 1), longs(50_720, 2, 4), longs(50_829, 1, 14, 6, 17)
        ) + storage
        val model = "Packed LinearRaw fixture\u0000".toByteArray(Charsets.US_ASCII)
        val calibration = listOf(
            datum(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)),
            datum(50_707, 1, 4, byteArrayOf(1, 0, 0, 0)),
            datum(50_708, 2, model.size, model), identityMatrix(50_721),
            fractions(50_728, 5, 1, 1, 1, 2, 1, 4), shorts(50_778, 21)
        )
        return writeFixture(order, raw, calibration, preview = null, offsetTag = offsetTag, blocks = blocks)
    }

    private fun packedLinearRawPixel(x: Int, y: Int): IntArray =
        if (x == 15 && y == 2) intArrayOf(1064, 753, 631)
        else intArrayOf(812 + x * 17 + y * 7, 335 + x * 9 + y * 3, 622 + x * 5 + y * 11)

    private fun packLinearRawBlock(x: Int, y: Int, width: Int, height: Int, depth: Int): ByteArray =
        ByteArrayOutputStream().use { block ->
            for (row in y until y + height) {
                val bits = (x until x + width).flatMap { packedLinearRawPixel(it, row).toList() }
                    .joinToString("") { it.toString(2).padStart(depth, '0') }
                val padded = bits.padEnd((bits.length + 7) / 8 * 8, '1')
                for (at in padded.indices step 8) block.write(padded.substring(at, at + 8).toInt(2))
            }
            block.toByteArray()
        }

    private fun losslessLinearBlock(
        bytes: ByteArray, order: ByteOrder, width: Int, rows: Int, predictor: Int, pointTransform: Int
    ): ByteArray {
        val samples = ByteBuffer.wrap(bytes).order(order)
        fun sample(index: Int): Int = (samples.getShort(index * 2).toInt() and 65_535) ushr pointTransform
        val buffer = ByteArrayOutputStream()
        val jpeg = DataOutputStream(buffer)
        jpeg.writeShort(0xffd8)
        // A simple canonical DC table: categories 0–16 use five-bit codes 0–16.
        jpeg.writeShort(0xffc4)
        jpeg.writeShort(36)
        jpeg.writeByte(0)
        repeat(16) { jpeg.writeByte(if (it == 4) 17 else 0) }
        repeat(17) { jpeg.writeByte(it) }
        jpeg.writeShort(0xffc3)
        jpeg.writeShort(17)
        jpeg.writeByte(16)
        jpeg.writeShort(rows)
        jpeg.writeShort(width)
        jpeg.write(byteArrayOf(3, 1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0))
        jpeg.writeShort(0xffda)
        jpeg.writeShort(12)
        jpeg.write(byteArrayOf(3, 1, 0, 2, 0, 3, 0, predictor.toByte(), 0, pointTransform.toByte()))

        var packed = 0
        var used = 0
        fun writeBits(value: Int, count: Int) {
            for (shift in count - 1 downTo 0) {
                packed = (packed shl 1) or ((value ushr shift) and 1)
                if (++used == 8) {
                    jpeg.writeByte(packed)
                    if (packed == 0xff) jpeg.writeByte(0)
                    packed = 0
                    used = 0
                }
            }
        }
        for (y in 0 until rows) for (x in 0 until width) for (plane in 0 until 3) {
            val index = (y * width + x) * 3 + plane
            val prediction = when {
                x == 0 && y == 0 -> 32_768 ushr pointTransform
                y == 0 -> sample(index - 3)
                x == 0 -> sample(index - width * 3)
                else -> {
                    val left = sample(index - 3)
                    val above = sample(index - width * 3)
                    val diagonal = sample(index - width * 3 - 3)
                    when (predictor) {
                        1 -> left
                        2 -> above
                        3 -> diagonal
                        4 -> left + above - diagonal
                        5 -> left + Math.floorDiv(above - diagonal, 2)
                        6 -> above + Math.floorDiv(left - diagonal, 2)
                        7 -> (left + above) / 2
                        else -> error("Unsupported fixture predictor")
                    }
                }
            }
            val delta = ((sample(index) - prediction + 32_768) and 65_535) - 32_768
            val category = 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(delta))
            writeBits(category, 5)
            if (category in 1..15) writeBits(if (delta < 0) delta + (1 shl category) - 1 else delta, category)
        }
        if (used != 0) writeBits((1 shl (8 - used)) - 1, 8 - used)
        jpeg.writeShort(0xffd9)
        return buffer.toByteArray()
    }

    private fun linearFixturePixel(x: Int, y: Int): IntArray {
        if (y != 2) return intArrayOf(41_000, 52_000, 63_000)
        return when (x) {
            15 -> intArrayOf(21_000, 14_500, 10_500)
            16 -> intArrayOf(11_000, 27_000, 18_000)
            17 -> intArrayOf(500, 52_001, 63_001)
            else -> intArrayOf(41_000, 52_000, 63_000)
        }
    }

    private fun writeFixture(
        order: ByteOrder,
        rawTags: List<Entry>,
        calibration: List<Entry>,
        preview: ByteArray?,
        offsetTag: Int,
        blocks: List<ByteArray>
    ): Fixture {
        val rootTags = if (preview == null) rawTags + calibration else calibration + listOf(
            longs(254, 1), shorts(256, 2), shorts(257, 2), shorts(258, 8, 8, 8),
            shorts(259, 1), shorts(262, 2), longs(273, 0), shorts(274, 1),
            shorts(277, 3), longs(278, 2), longs(279, 12), longs(330, 0)
        )
        val rootIfd = 8
        val afterRootIfd = rootIfd + 2 + 12 * rootTags.size + 4
        val rawIfd = if (preview == null) rootIfd else afterRootIfd
        var nextData = if (preview == null) afterRootIfd else rawIfd + 2 + 12 * rawTags.size + 4
        val sink = ByteBuffer.allocate(4_096).order(order)
        sink.put(if (order == ByteOrder.LITTLE_ENDIAN) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4d, 0x4d))
        sink.putShort(42)
        sink.putInt(rootIfd)

        fun append(bytes: ByteArray): Int {
            if (nextData % 2 != 0) nextData++
            val start = nextData
            sink.position(start)
            sink.put(bytes)
            nextData += bytes.size
            return start
        }

        fun directory(offset: Int, entries: List<Entry>): Map<Int, WireField> {
            sink.putShort(offset, entries.size.toShort())
            val result = mutableMapOf<Int, WireField>()
            entries.sortedBy { it.tag }.forEachIndexed { i, entry ->
                val field = offset + 2 + i * 12
                sink.putShort(field, entry.tag.toShort())
                sink.putShort(field + 2, entry.type.toShort())
                sink.putInt(field + 4, entry.count)
                val bytes = entry.content(order)
                val data = if (bytes.size <= 4) {
                    sink.position(field + 8)
                    sink.put(bytes)
                    field + 8
                } else append(bytes).also { sink.putInt(field + 8, it) }
                result[entry.tag] = WireField(field, data)
            }
            sink.putInt(offset + 2 + 12 * entries.size, 0)
            return result
        }

        val root = directory(rootIfd, rootTags)
        val raw = if (preview == null) root else directory(rawIfd, rawTags)
        if (preview != null) {
            sink.putInt(requireNotNull(root[330]).data, rawIfd)
            sink.putInt(requireNotNull(root[273]).data, append(ByteArray(12) { preview[it % 3] }))
        }

        val offsets = IntArray(blocks.size)
        for (i in blocks.indices.reversed()) offsets[i] = append(blocks[i])
        val offsetTable = requireNotNull(raw[offsetTag]).data
        offsets.forEachIndexed { index, offset -> sink.putInt(offsetTable + 4 * index, offset) }
        return Fixture(sink.array().copyOf(nextData), order, root, raw, rawIfd, offsets.toList())
    }

    private fun datum(tag: Int, type: Int, count: Int, bytes: ByteArray): Entry =
        Entry(tag, type, count) { bytes }

    private fun shorts(tag: Int, vararg values: Int): Entry = Entry(tag, 3, values.size) { order ->
        ByteBuffer.allocate(values.size * 2).order(order).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()
    }

    private fun longs(tag: Int, vararg values: Int): Entry = Entry(tag, 4, values.size) { order ->
        ByteBuffer.allocate(values.size * 4).order(order).apply {
            values.forEach { putInt(it) }
        }.array()
    }

    private fun fractions(tag: Int, type: Int, vararg numeratorDenominator: Int): Entry =
        Entry(tag, type, numeratorDenominator.size / 2) { order ->
            ByteBuffer.allocate(numeratorDenominator.size * 4).order(order).apply {
                numeratorDenominator.forEach { putInt(it) }
            }.array()
        }

    private companion object {
        // Independently encoded TIFF/SOF3 and raw TIFF with the same 5 × 5 stored samples.
        const val CALIBRATED_JPEG_TIFF =
            "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAABwAA" +
            "AAYBAwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAA" +
            "XAAAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAAB" +
            "AAAAAAQAACDGBAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3G" +
            "BAAEAAAAsAEAAAAAAABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAB" +
            "AAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIA" +
            "AAABAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAAFAAAABAAAAP/Y/8QAJAABAQAAAA8AAAAAAAAAAAAAAAECAwQFBgcICQoL" +
            "DA0ODxD/wwALEAAFAAUBEREA/9oACAERAAQAAPf/APg3gO8A3f8Au/m8AN3+3f5vAG8AN3//AP/Z"
        const val CALIBRATED_UNCOMPRESSED_TIFF =
            "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAA" +
            "AAYBAwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAA" +
            "MgAAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAAB" +
            "AAAAAAQAACDGBAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3G" +
            "BAAEAAAAsAEAAAAAAABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAB" +
            "AAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIA" +
            "AAABAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEA" +
            "AgAB/////wACAAMAAv//"

        // The 7 × 7 independent strips are 3, 3 and 1 rows with distinct table selectors.
        val JPEG_STRIPS_16 = listOf(
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsQAAMABwEREQD/2gAIAREABAAA9/8A+A3gO8A3f+8A3f8Au/m9ADdf/wD/2Q==",
            "/9j/xAAkAQEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsQAAMABwEREQD/3QAEAAf/2gAIAREQBQAA9/8A/vAd4Bu/94Bu/wDd/f/Q9/8A/wASDvAN3/vAN3/w33//0ff/AP7wHeAbv/eAbv8A3f3/2Q==",
            "/9j/xAAkAgEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsQAAEABwEREQD/2gAIAREgAQAA9/8A+B//2Q=="
        )
        val JPEG_STRIPS_12 = listOf(
            "/9j/xAAkAAEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMABwEREQD/2gAIAREABAAA5/8AgOhAN4Bu/wDeAbv/AK7/AG9ADdf/AP/Z",
            "/9j/xAAkAQEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAMABwEREQD/3QAEAAf/2gAIAREQBQAA5/8A9CAbwDd/7wDd/wDXf/8A/9Dn/wD0SBvAN3/vAN3/ANbf/wD/0ef/APQgG8A3f+8A3f8A13//AP/Z",
            "/9j/xAAkAgEBAAAADwAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DAAsMAAEABwEREQD/2gAIAREgAQAA5/8Agf/Z"
        )
    }
}
