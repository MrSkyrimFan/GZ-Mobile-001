package com.greenezone.gzphotoeditor.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded DNG 1.3 Stage 2 lens shading for a Bayer mosaic or LinearRaw image planes. */
internal class DngGainMap private constructor(
    private val area: DngSensor.ActiveArea,
    private val rowPitch: Int,
    private val columnPitch: Int,
    private val firstPlane: Int,
    private val planeCount: Int,
    private val gridWidth: Int,
    private val gridHeight: Int,
    private val mapPlaneCount: Int,
    private val values: FloatArray,
    private val columns: DoubleArray,
    private val rows: DoubleArray
) {
    fun apply(x: Int, y: Int, plane: Int, linear: Double): Double {
        if (plane !in firstPlane until firstPlane + planeCount || y !in area.top until area.bottom || x !in area.left until area.right ||
            (y - area.top) % rowPitch != 0 || (x - area.left) % columnPitch != 0) return linear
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
        private const val GAIN_MAP_OPCODE = 9
        private const val DNG_1_3 = 0x01030000
        private const val OP_HEADER_BYTES = 16
        private const val MAP_HEADER_BYTES = 76
        private const val MAX_MAPS = 8
        private const val MAX_GRID_EDGE = 64
        fun maxListBytes(imagePlanes: Int): Int {
            require(imagePlanes in 1..3)
            return 4 + MAX_MAPS * (OP_HEADER_BYTES + MAP_HEADER_BYTES + MAX_GRID_EDGE * MAX_GRID_EDGE * imagePlanes * 4)
        }

        fun read(
            encoded: ByteArray, dngVersion: Int, width: Int, height: Int, imagePlanes: Int,
            checkActive: () -> Unit
        ): List<DngGainMap> {
            if (dngVersion < DNG_1_3) throw DngSensor.Malformed("OpcodeList2 requires DNG version 1.3 or later.")
            if (encoded.size !in 4..maxListBytes(imagePlanes)) throw DngSensor.Malformed("Invalid DNG opcode list length.")
            // TIFF's byte order does not apply inside opcode lists.
            val bytes = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN)
            val count = bytes.int
            if (count !in 0..MAX_MAPS) throw DngSensor.Unsupported("The DNG opcode list has too many operations.")
            val maps = List(count) {
                checkActive()
                if (bytes.remaining() < OP_HEADER_BYTES) throw DngSensor.Malformed("Truncated DNG opcode header.")
                val operation = bytes.int
                val version = bytes.int
                val flags = bytes.int
                val size = bytes.int
                if (size < 0 || size > bytes.remaining()) throw DngSensor.Malformed("Invalid DNG opcode parameter length.")
                if (operation != GAIN_MAP_OPCODE || version != DNG_1_3 || flags !in 0..3)
                    throw DngSensor.Unsupported("The DNG stage-two opcode or version is unsupported.")
                val payload = bytes.slice().order(ByteOrder.BIG_ENDIAN)
                payload.limit(size)
                bytes.position(bytes.position() + size)
                readMap(payload, width, height, imagePlanes, checkActive)
            }
            if (bytes.hasRemaining()) throw DngSensor.Malformed("Unexpected bytes after the DNG opcode list.")
            return maps
        }

        private fun readMap(
            data: ByteBuffer, width: Int, height: Int, imagePlanes: Int, checkActive: () -> Unit
        ): DngGainMap {
            if (data.remaining() < MAP_HEADER_BYTES) throw DngSensor.Malformed("Truncated DNG gain map.")
            val bounds = DngSensor.ActiveArea(data.int, data.int, data.int, data.int)
            val plane = data.int
            val planes = data.int
            val rowPitch = data.int
            val columnPitch = data.int
            val gridHeight = data.int
            val gridWidth = data.int
            val spacingV = data.double
            val spacingH = data.double
            val originV = data.double
            val originH = data.double
            val mapPlanes = data.int

            val allPixels = bounds.top == 0 && bounds.left == 0 && bounds.bottom == 0 && bounds.right == 0
            val area = if (allPixels) DngSensor.ActiveArea(0, 0, height, width) else bounds
            if (area.top !in 0 until height || area.left !in 0 until width ||
                area.bottom !in area.top + 1..height || area.right !in area.left + 1..width ||
                rowPitch !in 1..area.height || columnPitch !in 1..area.width ||
                (allPixels && (rowPitch != 1 || columnPitch != 1)))
                throw DngSensor.Malformed("Invalid DNG gain map area or sample pitch.")
            if (plane !in 0 until imagePlanes || planes !in 1..imagePlanes - plane || mapPlanes !in 1..imagePlanes ||
                gridWidth !in 1..MAX_GRID_EDGE || gridHeight !in 1..MAX_GRID_EDGE)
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

            return DngGainMap(area, rowPitch, columnPitch, plane, planes, gridWidth, gridHeight, mapPlanes, values,
                axis(width, gridWidth, originH, spacingH), axis(height, gridHeight, originV, spacingV))
        }
    }
}
