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
 * A horizontal homography varies the source row with X. Stage original linear rows once,
 * then read only the spatial window needed by each output tile. One output band is retained.
 */
internal class RegularHorizontalPerspective private constructor(
    private val width: Int,
    private val height: Int,
    private val channels: Int,
    horizontal: Float,
    private val stillNamed: File?,
    private val channel: FileChannel,
    private val bytes: ByteBuffer
) : Closeable {
    private val centerX = (width - 1) * .5
    private val centerY = (height - 1) * .5
    private val inverse = DoubleArray(width) { x -> 1.0 / (1.0 + .5 * horizontal * (x - centerX) / width) }
    private val projectedX = DoubleArray(width) { x -> centerX + (x - centerX) * inverse[x] }
    private val band = FloatArray(width * 4 * minOf(BAND_HEIGHT, height))
    private val window = FloatArray(MAX_WINDOW_PIXELS * channels)
    // This keeps the source-row spread caused by horizontal projective shear below 54.
    private val tileWidth = minOf(64, (120L * width / height).toInt().coerceAtLeast(1))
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

    private fun sourceY(x: Int, y: Int): Double = centerY + (y - centerY) * inverse[x]

    private fun renderTile(
        left: Int, right: Int, top: Int, bottom: Int, checkActive: () -> Unit
    ) {
        val xStart = floor(projectedX[left]).toInt().coerceAtLeast(0)
        val xStop = (floor(projectedX[right - 1]).toInt() + 2).coerceAtMost(width)
        val topLeft = sourceY(left, top)
        val topRight = sourceY(right - 1, top)
        val bottomLeft = sourceY(left, bottom - 1)
        val bottomRight = sourceY(right - 1, bottom - 1)
        val yStart = floor(minOf(topLeft, topRight, bottomLeft, bottomRight)).toInt().coerceAtLeast(0)
        val yStop = (floor(maxOf(topLeft, topRight, bottomLeft, bottomRight)).toInt() + 2).coerceAtMost(height)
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
                val sx = projectedX[x]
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
            require(width in 1..5600 && height in 1..5600 && width.toLong() * height <= 24_000_000L)
            require(horizontal in -1f..1f && horizontal != 0f)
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
                return RegularHorizontalPerspective(width, height, channels, horizontal, stillNamed, backing, bytes)
            } catch (failure: Throwable) {
                try { opened?.close() } catch (close: Exception) { failure.addSuppressed(close) }
                try { stillNamed?.let { Files.deleteIfExists(it.toPath()) } } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                throw failure
            }
        }
    }
}
