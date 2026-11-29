package com.greenezone.gzphotoeditor.editor

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import kotlin.math.floor

/**
 * Stage original linear rows once for horizontal upright or rotation. Read only the spatial
 * window needed by each output tile and retain one output band.
 */
internal class RegularHorizontalPerspective private constructor(
    private val width: Int,
    private val height: Int,
    private val channels: Int,
    horizontal: Float,
    private val straighten: RegularStraightenMap?,
    private val stillNamed: File?,
    private val channel: FileChannel,
    private val bytes: ByteBuffer
) : Closeable {
    private val centerX = (width - 1) * .5
    private val centerY = (height - 1) * .5
    private val inverse = DoubleArray(if (straighten == null) width else 0) { x ->
        1.0 / (1.0 + .5 * horizontal * (x - centerX) / width)
    }
    private val projectedX = DoubleArray(inverse.size) { x -> centerX + (x - centerX) * inverse[x] }
    private val band = FloatArray(width * 4 * minOf(BAND_HEIGHT, height))
    private val window = FloatArray(MAX_WINDOW_PIXELS * channels)
    // This keeps the source-row spread caused by horizontal projective shear below 54.
    private val tileWidth = if (straighten == null) minOf(64, (120L * width / height).toInt().coerceAtLeast(1)) else 64
    private var bandStart = -1

    fun writeRow(y: Int, destination: FloatArray, checkActive: () -> Unit) {
        require(y in 0 until height && destination.size >= width * 4)
        checkActive()
        val start = y / BAND_HEIGHT * BAND_HEIGHT
        if (bandStart != start) {
            bandStart = -1
            band.fill(0f)
            val stop = minOf(start + BAND_HEIGHT, height)
            for (left in 0 until width step tileWidth) {
                checkActive()
                renderTile(left, minOf(width, left + tileWidth), start, stop, checkActive)
            }
            checkActive()
            bandStart = start
        }
        val first = (y - start) * width * 4
        checkActive()
        band.copyInto(destination, startIndex = first, endIndex = first + width * 4)
    }

    private fun sourceX(x: Int, y: Int): Double =
        if (straighten == null) projectedX[x] else straighten.sourceX(x, y)

    private fun sourceY(x: Int, y: Int): Double =
        if (straighten == null) centerY + (y - centerY) * inverse[x] else straighten.sourceY(x, y)

    private fun renderTile(
        left: Int, right: Int, top: Int, bottom: Int, checkActive: () -> Unit
    ) {
        val rightPixel = right - 1
        val bottomPixel = bottom - 1
        val xTopLeft = sourceX(left, top)
        val xTopRight = sourceX(rightPixel, top)
        val xBottomLeft = sourceX(left, bottomPixel)
        val xBottomRight = sourceX(rightPixel, bottomPixel)
        val yTopLeft = sourceY(left, top)
        val yTopRight = sourceY(rightPixel, top)
        val yBottomLeft = sourceY(left, bottomPixel)
        val yBottomRight = sourceY(rightPixel, bottomPixel)
        val xStart = floor(minOf(xTopLeft, xTopRight, xBottomLeft, xBottomRight)).toInt().coerceAtLeast(0)
        val xStop = (floor(maxOf(xTopLeft, xTopRight, xBottomLeft, xBottomRight)).toInt() + 2).coerceAtMost(width)
        val yStart = floor(minOf(yTopLeft, yTopRight, yBottomLeft, yBottomRight)).toInt().coerceAtLeast(0)
        val yStop = (floor(maxOf(yTopLeft, yTopRight, yBottomLeft, yBottomRight)).toInt() + 2).coerceAtMost(height)
        if (xStart >= xStop || yStart >= yStop) return
        val columns = xStop - xStart
        val rowSamples = columns * channels
        require(columns * (yStop - yStart) <= MAX_WINDOW_PIXELS)
        for (sourceY in yStart until yStop) {
            checkActive()
            bytes.clear().limit(rowSamples * 4)
            channel.position((sourceY.toLong() * width + xStart) * channels * 4)
            while (bytes.hasRemaining()) {
                if (channel.read(bytes) <= 0) throw IOException("The perspective scratch image is incomplete.")
            }
            bytes.flip()
            bytes.asFloatBuffer().get(window, (sourceY - yStart) * rowSamples, rowSamples)
        }

        for (y in top until bottom) {
            checkActive()
            for (x in left until right) {
                val sx = sourceX(x, y)
                val sy = sourceY(x, y)
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val fx = sx - x0
                val fy = sy - y0
                var alpha = 0.0
                var red = 0.0
                var green = 0.0
                var blue = 0.0
                for (dy in 0..1) {
                    val sampleY = y0 + dy
                    if (sampleY !in yStart until yStop) continue
                    val wy = if (dy == 0) 1.0 - fy else fy
                    for (dx in 0..1) {
                        val sampleX = x0 + dx
                        if (sampleX !in xStart until xStop) continue
                        val wx = if (dx == 0) 1.0 - fx else fx
                        val i = ((sampleY - yStart) * columns + sampleX - xStart) * channels
                        val contribution = wx * wy * (if (channels == 4) window[i + 3] else 1f)
                        alpha += contribution
                        red += window[i] * contribution
                        green += window[i + 1] * contribution
                        blue += window[i + 2] * contribution
                    }
                }
                if (alpha > 0.0) {
                    val i = ((y - top) * width + x) * 4
                    band[i] = (red / alpha).toFloat()
                    band[i + 1] = (green / alpha).toFloat()
                    band[i + 2] = (blue / alpha).toFloat()
                    band[i + 3] = alpha.coerceIn(0.0, 1.0).toFloat()
                }
            }
        }
    }

    override fun close() {
        try { channel.close() } finally { stillNamed?.let { Files.deleteIfExists(it.toPath()) } }
    }

    companion object {
        private const val BAND_HEIGHT = 24
        private const val MAX_WINDOW_PIXELS = 12_000

        fun open(
            directory: File,
            width: Int,
            height: Int,
            horizontal: Float,
            source: RegularLinearRows,
            checkActive: () -> Unit
        ): RegularHorizontalPerspective {
            require(horizontal in -1f..1f && horizontal != 0f)
            return stageRows(directory, width, height, horizontal, null, source, checkActive)
        }

        fun openStraighten(
            directory: File,
            width: Int,
            height: Int,
            degrees: Float,
            source: RegularLinearRows,
            checkActive: () -> Unit
        ) = stageRows(directory, width, height, 0f, RegularStraightenMap(width, height, degrees), source, checkActive)

        private fun stageRows(
            directory: File,
            width: Int,
            height: Int,
            horizontal: Float,
            straighten: RegularStraightenMap?,
            source: RegularLinearRows,
            checkActive: () -> Unit
        ): RegularHorizontalPerspective {
            require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
            checkActive()
            val channels = if (source.hasAlpha) 4 else 3
            val size = width.toLong() * height * channels * 4
            if (directory.usableSpace < size) throw IOException("There is not enough space to render perspective.")
            val file = File.createTempFile("gz-perspective-", ".linear", directory)
            var opened: FileChannel? = null
            var stillNamed: File? = file
            try {
                val backing = FileChannel.open(file.toPath(), READ, WRITE)
                opened = backing
                // App-private Linux scratch is anonymous after opening and reclaimed on process exit.
                if (file.delete()) stillNamed = null
                val row = FloatArray(width * channels)
                val bytes = ByteBuffer.allocate(row.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (y in 0 until height) {
                    checkActive()
                    row.fill(Float.NaN)
                    source.read(y, row)
                    require(row.all { it.isFinite() }) { "Perspective requires a complete finite source row." }
                    if (channels == 4) require((3 until row.size step channels).all { row[it] in 0f..1f })
                    bytes.clear()
                    bytes.asFloatBuffer().put(row)
                    while (bytes.hasRemaining()) {
                        if (backing.write(bytes) <= 0) throw IOException("The perspective scratch write stalled.")
                    }
                }
                checkActive()
                return RegularHorizontalPerspective(width, height, channels, horizontal, straighten, stillNamed, backing, bytes)
            } catch (failure: Throwable) {
                try { opened?.close() } catch (close: Exception) { failure.addSuppressed(close) }
                try { stillNamed?.let { Files.deleteIfExists(it.toPath()) } } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                throw failure
            }
        }
    }
}
