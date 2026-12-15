package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal sealed interface DngImageOpcode

internal fun interface DngLinearOpcode : DngImageOpcode {
    fun apply(x: Int, y: Int, plane: Int, linear: Double): Double
}

private data class DngWarpOpcode(val warp: DngLensWarp, val optional: Boolean) : DngImageOpcode

private data class DngOpcodeArea(
    val bounds: DngSensor.ActiveArea, val rowPitch: Int, val columnPitch: Int,
    val firstPlane: Int, val planeCount: Int
) {
    fun contains(x: Int, y: Int, plane: Int): Boolean =
        plane in firstPlane until firstPlane + planeCount &&
            y in bounds.top until bounds.bottom && x in bounds.left until bounds.right &&
            (y - bounds.top) % rowPitch == 0 && (x - bounds.left) % columnPitch == 0
}

/** Bounded DNG 1.3 GainMap operations on native mosaic or RGB planes. */
internal class DngGainMap private constructor(
    private val area: DngOpcodeArea,
    private val gridWidth: Int,
    private val gridHeight: Int,
    private val mapPlaneCount: Int,
    private val values: FloatArray,
    private val columns: DoubleArray,
    private val rows: DoubleArray
) : DngLinearOpcode {
    override fun apply(x: Int, y: Int, plane: Int, linear: Double): Double {
        if (!area.contains(x, y, plane)) return linear
        val u = columns[x]
        val v = rows[y]
        val left = u.toInt()
        val top = v.toInt()
        val right = minOf(left + 1, gridWidth - 1)
        val bottom = minOf(top + 1, gridHeight - 1)
        val horizontal = u - left
        val vertical = v - top
        // The image plane indexes the map. Repeat the last map plane as needed.
        val mapPlane = minOf(plane, mapPlaneCount - 1)
        fun interpolateRow(row: Int): Double {
            val a = values[(row * gridWidth + left) * mapPlaneCount + mapPlane].toDouble()
            val b = values[(row * gridWidth + right) * mapPlaneCount + mapPlane].toDouble()
            return a + (b - a) * horizontal
        }
        val upper = interpolateRow(top)
        val gain = upper + (interpolateRow(bottom) - upper) * vertical
        return (linear * gain).coerceIn(0.0, 1.0)
    }

    companion object {
        private const val WARP_RECTILINEAR_OPCODE = 1
        private const val WARP_FISHEYE_OPCODE = 2
        private const val VIGNETTE_RADIAL_OPCODE = 3
        private const val MAP_TABLE_OPCODE = 7
        private const val MAP_POLYNOMIAL_OPCODE = 8
        private const val GAIN_MAP_OPCODE = 9
        private const val DELTA_PER_ROW_OPCODE = 10
        private const val DELTA_PER_COLUMN_OPCODE = 11
        private const val SCALE_PER_ROW_OPCODE = 12
        private const val SCALE_PER_COLUMN_OPCODE = 13
        private const val DNG_1_3 = 0x01030000
        private const val OP_HEADER_BYTES = 16
        private const val AREA_BYTES = 32
        private const val MAP_HEADER_BYTES = 76
        private const val MAX_TABLE_ENTRIES = 65_536
        private const val MAX_POLYNOMIAL_DEGREE = 8
        private const val MAX_OPERATIONS = 8
        private const val MAX_GRID_EDGE = 64
        fun maxListBytes(imagePlanes: Int): Int {
            require(imagePlanes in 1..3)
            val biggestMap = MAP_HEADER_BYTES + MAX_GRID_EDGE * MAX_GRID_EDGE * imagePlanes * Float.SIZE_BYTES
            val biggestTable = AREA_BYTES + Int.SIZE_BYTES + MAX_TABLE_ENTRIES * Short.SIZE_BYTES
            return Int.SIZE_BYTES + MAX_OPERATIONS * (OP_HEADER_BYTES + maxOf(biggestMap, biggestTable))
        }

        fun read(
            encoded: ByteArray, dngVersion: Int, width: Int, height: Int, imagePlanes: Int,
            checkActive: () -> Unit
        ): List<DngLinearOpcode> = readList(encoded, dngVersion, width, height, imagePlanes, 2, checkActive)
            .map { it as DngLinearOpcode }

        fun readStageThree(
            encoded: ByteArray, dngVersion: Int, width: Int, height: Int, checkActive: () -> Unit
        ): DngStageThreePlan {
            val operations = readList(encoded, dngVersion, width, height, 3, 3, checkActive)
            val warps = operations.filterIsInstance<DngWarpOpcode>().filterNot { it.warp.identity }
            val required = warps.filterNot { it.optional }
            if (required.size > 1) throw DngSensor.Unsupported("Multiple required DNG Stage 3 warps are unsupported.")
            val selected = required.firstOrNull() ?: warps.firstOrNull()
            if (selected == null) return DngStageThreePlan(operations.filterIsInstance<DngLinearOpcode>())
            val position = operations.indexOf(selected)
            return DngStageThreePlan(
                operations.take(position).filterIsInstance<DngLinearOpcode>(),
                selected.warp,
                operations.drop(position + 1).filterIsInstance<DngLinearOpcode>()
            )
        }

        private fun readList(
            encoded: ByteArray, dngVersion: Int, width: Int, height: Int, imagePlanes: Int, stage: Int,
            checkActive: () -> Unit
        ): List<DngImageOpcode> {
            if (dngVersion < DNG_1_3) throw DngSensor.Malformed("OpcodeList$stage requires DNG version 1.3 or later.")
            if (encoded.size !in 4..maxListBytes(imagePlanes)) throw DngSensor.Malformed("Invalid DNG opcode list length.")
            // TIFF's byte order does not apply inside opcode lists.
            val bytes = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN)
            val count = bytes.int
            if (count !in 0..MAX_OPERATIONS) throw DngSensor.Unsupported("The DNG opcode list has too many operations.")
            val operations = buildList(count) {
                repeat(count) {
                    checkActive()
                    if (bytes.remaining() < OP_HEADER_BYTES) throw DngSensor.Malformed("Truncated DNG opcode header.")
                    val operation = bytes.int
                    val version = bytes.int
                    val flags = bytes.int
                    val size = bytes.int
                    if (size < 0 || size > bytes.remaining()) {
                        throw DngSensor.Malformed("Invalid DNG opcode parameter length.")
                    }
                    if (flags !in 0..3) throw DngSensor.Unsupported("The DNG Stage $stage opcode has unsupported flags.")
                    val payload = bytes.slice().order(ByteOrder.BIG_ENDIAN)
                    payload.limit(size)
                    bytes.position(bytes.position() + size)
                    val warpModel = if (stage != 3) null else when (operation) {
                        WARP_RECTILINEAR_OPCODE -> DngLensWarp.Model.RECTILINEAR
                        WARP_FISHEYE_OPCODE -> DngLensWarp.Model.FISHEYE
                        else -> null
                    }
                    val stageTwoVignette = stage == 2 && imagePlanes == 3 && operation == VIGNETTE_RADIAL_OPCODE
                    val supported = operation in MAP_TABLE_OPCODE..SCALE_PER_COLUMN_OPCODE ||
                        stageTwoVignette || (stage == 3 && operation == VIGNETTE_RADIAL_OPCODE) || warpModel != null
                    val optional = flags and 1 != 0
                    if (!supported) {
                        if (optional) return@repeat
                        throw DngSensor.Unsupported("The DNG Stage $stage opcode or version is unsupported.",
                            DngSensor.Unsupported.Reason.REQUIRED_OPCODE)
                    }
                    if (version != DNG_1_3) {
                        if (optional && (warpModel != null || stageTwoVignette)) return@repeat
                        val reason = if (optional) DngSensor.Unsupported.Reason.OTHER
                            else DngSensor.Unsupported.Reason.REQUIRED_OPCODE
                        throw DngSensor.Unsupported("The DNG Stage $stage opcode or version is unsupported.", reason)
                    }
                    val correction = when {
                        warpModel != null -> try {
                            DngWarpOpcode(DngLensWarp.read(payload, width, height, warpModel), optional)
                        } catch (unsupported: DngSensor.Unsupported) {
                            if (optional) return@repeat
                            throw unsupported
                        }
                        operation == VIGNETTE_RADIAL_OPCODE -> readVignette(payload, width, height)
                        operation == GAIN_MAP_OPCODE -> readMap(payload, width, height, imagePlanes, checkActive)
                        operation == MAP_TABLE_OPCODE -> readTable(payload, width, height, imagePlanes, checkActive)
                        operation == MAP_POLYNOMIAL_OPCODE -> readPolynomial(payload, width, height, imagePlanes)
                        else -> readAxisCorrection(payload, width, height, imagePlanes, operation, checkActive)
                    }
                    add(correction)
                }
            }
            if (bytes.hasRemaining()) throw DngSensor.Malformed("Unexpected bytes after the DNG opcode list.")
            return operations
        }

        private fun readVignette(data: ByteBuffer, width: Int, height: Int): DngLinearOpcode {
            if (data.remaining() != 7 * Double.SIZE_BYTES) {
                throw DngSensor.Malformed("Invalid DNG radial vignette parameter length.")
            }
            val coefficients = DoubleArray(5) { data.double }
            val centerX = data.double * width
            val centerY = data.double * height
            val radius = hypot(maxOf(abs(centerX), abs(width - centerX)),
                maxOf(abs(centerY), abs(height - centerY)))
            if (!radius.isFinite() || radius <= 0.0 || coefficients.any { !it.isFinite() }) {
                throw DngSensor.Malformed("Invalid DNG radial vignette parameters.")
            }

            // Adobe uses pixel centers and the farthest corner of the active image extent.
            fun offsets(length: Int, center: Double) = DoubleArray(length) { index ->
                val distance = (index + .5 - center) / radius
                distance * distance
            }
            val columns = offsets(width, centerX)
            val rows = offsets(height, centerY)
            return DngLinearOpcode { x, y, _, linear ->
                val radiusSquared = (columns[x] + rows[y]).coerceAtMost(1.0)
                var correction = coefficients.last()
                for (index in coefficients.lastIndex - 1 downTo 0) {
                    correction = coefficients[index] + radiusSquared * correction
                }
                val gain = 1.0 + radiusSquared * correction
                if (!gain.isFinite()) throw DngSensor.Malformed("DNG radial vignette gain is outside the finite range.")
                (linear * gain).coerceIn(0.0, 1.0)
            }
        }

        private fun readMap(
            data: ByteBuffer, width: Int, height: Int, imagePlanes: Int, checkActive: () -> Unit
        ): DngGainMap {
            if (data.remaining() < MAP_HEADER_BYTES) throw DngSensor.Malformed("Truncated DNG gain map.")
            val area = readArea(data, width, height, imagePlanes, "gain map", tightPitch = true)
            val gridHeight = data.int
            val gridWidth = data.int
            val spacingV = data.double
            val spacingH = data.double
            val originV = data.double
            val originH = data.double
            val mapPlanes = data.int

            if (mapPlanes !in 1..imagePlanes || gridWidth !in 1..MAX_GRID_EDGE || gridHeight !in 1..MAX_GRID_EDGE)
                throw DngSensor.Unsupported("The DNG gain map plane or grid layout is unsupported.")
            val sampleCount = gridWidth * gridHeight * mapPlanes
            if (!spacingV.isFinite() || !spacingH.isFinite() || spacingV <= 0 || spacingH <= 0 ||
                !originV.isFinite() || !originH.isFinite() || data.remaining() != sampleCount * 4)
                throw DngSensor.Malformed("Invalid DNG gain map coordinates or sample count.")
            val values = FloatArray(sampleCount) { index ->
                if (index and 127 == 0) checkActive()
                val gain = data.float
                if (!gain.isFinite() || gain <= 0f) throw DngSensor.Malformed("Invalid DNG gain map sample.")
                gain
            }
            // Pixel centers are normalized to the full active image. Outside the grid repeat its edge.
            fun axis(length: Int, points: Int, origin: Double, spacing: Double): DoubleArray =
                DoubleArray(length) { index -> (((index + .5) / length - origin) / spacing).coerceIn(0.0, points - 1.0) }

            return DngGainMap(area, gridWidth, gridHeight, mapPlanes, values,
                axis(width, gridWidth, originH, spacingH), axis(height, gridHeight, originV, spacingV))
        }

        private fun readTable(
            data: ByteBuffer, width: Int, height: Int, imagePlanes: Int, checkActive: () -> Unit
        ): DngLinearOpcode {
            if (data.remaining() < AREA_BYTES + Int.SIZE_BYTES) {
                throw DngSensor.Malformed("Truncated DNG lookup table.")
            }
            val area = readArea(data, width, height, imagePlanes, "lookup table", tightPitch = false)
            val count = data.int
            if (count !in 1..MAX_TABLE_ENTRIES || data.remaining() != count * Short.SIZE_BYTES) {
                throw DngSensor.Malformed("Invalid DNG lookup table entry count.")
            }
            val entries = ShortArray(count) { index ->
                if (index and 127 == 0) checkActive()
                data.short
            }
            return DngLinearOpcode { x, y, plane, linear ->
                if (!area.contains(x, y, plane)) return@DngLinearOpcode linear
                val index = (linear.coerceIn(0.0, 1.0) * 65_535).roundToInt().coerceAtMost(entries.lastIndex)
                (entries[index].toInt() and 0xffff) / 65_535.0
            }
        }

        private fun readPolynomial(data: ByteBuffer, width: Int, height: Int, imagePlanes: Int): DngLinearOpcode {
            if (data.remaining() < AREA_BYTES + Int.SIZE_BYTES) {
                throw DngSensor.Malformed("Truncated DNG polynomial.")
            }
            val area = readArea(data, width, height, imagePlanes, "polynomial", tightPitch = false)
            val degree = data.int
            if (degree !in 0..MAX_POLYNOMIAL_DEGREE || data.remaining() != (degree + 1) * Double.SIZE_BYTES) {
                throw DngSensor.Malformed("Invalid DNG polynomial degree or coefficient count.")
            }
            val coefficients = DoubleArray(degree + 1) {
                data.double.also { value ->
                    if (!value.isFinite()) throw DngSensor.Malformed("Invalid DNG polynomial coefficient.")
                }
            }
            return DngLinearOpcode { x, y, plane, linear ->
                if (!area.contains(x, y, plane)) return@DngLinearOpcode linear
                var value = coefficients[degree]
                for (index in degree - 1 downTo 0) value = coefficients[index] + linear * value
                if (!value.isFinite()) throw DngSensor.Malformed("DNG polynomial exceeds the supported sample range.")
                value.coerceIn(0.0, 1.0)
            }
        }

        private fun readAxisCorrection(
            data: ByteBuffer, width: Int, height: Int, imagePlanes: Int, operation: Int, checkActive: () -> Unit
        ): DngLinearOpcode {
            if (data.remaining() < AREA_BYTES + Int.SIZE_BYTES) {
                throw DngSensor.Malformed("Truncated DNG row or column correction.")
            }
            val area = readArea(data, width, height, imagePlanes, "row or column correction", tightPitch = false)
            val perRow = operation == DELTA_PER_ROW_OPCODE || operation == SCALE_PER_ROW_OPCODE
            val isScale = operation == SCALE_PER_ROW_OPCODE || operation == SCALE_PER_COLUMN_OPCODE
            val length = if (perRow) area.bounds.height else area.bounds.width
            val pitch = if (perRow) area.rowPitch else area.columnPitch
            val count = data.int
            if (count != 1 + (length - 1) / pitch || data.remaining() != count * Float.SIZE_BYTES) {
                throw DngSensor.Malformed("Invalid DNG row or column correction count.")
            }
            val corrections = FloatArray(count) { index ->
                if (index and 127 == 0) checkActive()
                data.float.also { value ->
                    if (!value.isFinite()) throw DngSensor.Malformed("Invalid DNG row or column correction value.")
                }
            }
            val start = if (perRow) area.bounds.top else area.bounds.left
            return DngLinearOpcode { x, y, plane, linear ->
                if (!area.contains(x, y, plane)) return@DngLinearOpcode linear
                val position = if (perRow) y else x
                val correction = corrections[(position - start) / pitch].toDouble()
                val value = if (isScale) linear * correction else linear + correction
                value.coerceIn(0.0, 1.0)
            }
        }

        private fun readArea(
            data: ByteBuffer, width: Int, height: Int, imagePlanes: Int, operation: String, tightPitch: Boolean
        ): DngOpcodeArea {
            val bounds = DngSensor.ActiveArea(data.int, data.int, data.int, data.int)
            val plane = data.int
            val planes = data.int
            val rowPitch = data.int
            val columnPitch = data.int
            val allPixels = bounds.top == 0 && bounds.left == 0 && bounds.bottom == 0 && bounds.right == 0
            val area = if (allPixels) DngSensor.ActiveArea(0, 0, height, width) else bounds
            if (area.top !in 0 until height || area.left !in 0 until width ||
                area.bottom !in area.top + 1..height || area.right !in area.left + 1..width ||
                rowPitch <= 0 || columnPitch <= 0 ||
                tightPitch && (rowPitch > area.height || columnPitch > area.width) ||
                allPixels && (rowPitch != 1 || columnPitch != 1)) {
                throw DngSensor.Malformed("Invalid DNG $operation area or sample pitch.")
            }
            if (plane !in 0 until imagePlanes || planes !in 1..imagePlanes - plane) {
                throw DngSensor.Unsupported("The DNG $operation plane layout is unsupported.")
            }
            return DngOpcodeArea(area, rowPitch, columnPitch, plane, planes)
        }
    }
}
