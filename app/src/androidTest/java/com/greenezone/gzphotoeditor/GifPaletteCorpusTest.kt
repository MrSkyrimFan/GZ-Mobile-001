package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Generated original artwork: all output pixels and holds have an independent expected value. */
@RunWith(AndroidJUnit4::class)
class GifPaletteCorpusTest {
    @Test fun everyPaletteKeepsEveryFrameHoldLoopAndMovingTransparentPixel() {
        val modes = buildList {
            add(GifEncodingPalette())
            add(GifEncodingPalette(sharedTable = true))
            add(GifEncodingPalette(sharedTable = true, diffusionDither = true))
            for (shared in listOf(false, true)) {
                add(GifEncodingPalette(GifPaletteStyle.STABLE_RGB, sharedTable = shared))
                add(GifEncodingPalette(GifPaletteStyle.STABLE_RGB, orderedDither = true, sharedTable = shared))
                add(GifEncodingPalette(GifPaletteStyle.STABLE_RGB, sharedTable = shared, diffusionDither = true))
                add(GifEncodingPalette(GifPaletteStyle.GRAYSCALE, sharedTable = shared))
            }
        }
        assertEquals(11, modes.distinct().size)
        val delays = List(37) { listOf(40, 70, 130, 310, 860)[it % 5] }
        val starts = delays.runningFold(0, Int::plus).dropLast(1)
        val duration = delays.sum()
        for (mode in modes) for (repeats in listOf(-1, 0, 3)) {
            val label = "$mode repeats=$repeats"
            val document = GifDocument(
                video = GifVideoClip("content://generated/palette-corpus", duration.toLong(),
                    width = WIDTH, height = HEIGHT, isGif = true,
                    sourceTimesMs = starts.map(Int::toLong)),
                size = GifSize.SOURCE, aspect = GifAspect.SOURCE,
                forever = repeats == 0, repeatCount = repeats.takeIf { it > 0 }, encodingPalette = mode)
            val restored = requireNotNull(GifStore.decode(GifStore.encode(document)))
            assertEquals(label, document, restored)
            fun encode(doc: GifDocument) = ByteArrayOutputStream().also { output ->
                GifEncoder.writeFrames(output, doc, delays.size, delays.first(),
                    delayAt = { delays[it] }) { index ->
                    Bitmap.createBitmap(source(index), WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                }
            }.toByteArray()
            val bytes = encode(document)
            assertArrayEquals("$label native replay", bytes, encode(restored))
            val wire = inspect(bytes)
            assertEquals(label, WIDTH to HEIGHT, wire.size)
            assertEquals(label, repeats, wire.repeats)
            assertEquals(label, delays, wire.delays)
            assertEquals(label, 37, wire.disposals.size)
            assertTrue("$label full transparent-frame disposal", wire.disposals.all { it == 2 })
            assertTrue("$label every frame carries alpha", wire.transparency.all { it })
            assertTrue("$label table ownership", wire.localTables.all { it != mode.sharedTable })
            assertEquals("$label global table size", if (mode.sharedTable) 256 else 2, wire.globalEntries)

            val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(label, WIDTH, movie.width())
            assertEquals(label, HEIGHT, movie.height())
            assertEquals(label, duration, movie.duration())
            val frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            try {
                val actual = IntArray(WIDTH * HEIGHT)
                for (index in delays.indices) {
                    frame.eraseColor(Color.TRANSPARENT)
                    movie.setTime(starts[index] + delays[index] / 2)
                    movie.draw(Canvas(frame), 0f, 0f)
                    frame.getPixels(actual, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    val expected = source(index)
                    if (mode.style == GifPaletteStyle.GRAYSCALE) {
                        for (pixel in expected.indices) expected[pixel] = grayscale(expected[pixel])
                    }
                    assertArrayEquals("$label frame=$index", expected, actual)
                }
            } finally { frame.recycle() }
        }
    }

    // Uneven bounds expose row/stride errors; empty frames expose a stale previous canvas.
    private fun source(index: Int): IntArray = IntArray(WIDTH * HEIGHT).also { pixels ->
        if (index == 9 || index == 21) return@also
        val colors = intArrayOf(Color.BLACK, Color.RED, Color.GREEN, Color.BLUE,
            Color.CYAN, Color.MAGENTA, Color.YELLOW, Color.WHITE)
        // Every palette sample sees the same independent primaries, including opaque black.
        for (x in colors.indices) pixels[x] = colors[x]
        val left = (index * 7) % (WIDTH - 5)
        val top = 2 + (index * 3) % (HEIGHT - 6)
        for (y in top until top + 4) for (x in left until left + 5) {
            pixels[y * WIDTH + x] = colors[index % colors.size]
        }
        // Rightmost/bottommost pixels exercise the clipped edge of the final dither row.
        pixels[pixels.lastIndex] = colors[(index + 3) % colors.size]
    }

    private fun grayscale(pixel: Int): Int = when (pixel) {
        Color.TRANSPARENT -> Color.TRANSPARENT
        Color.BLACK -> Color.BLACK
        Color.RED -> Color.rgb(54, 54, 54)
        Color.GREEN -> Color.rgb(182, 182, 182)
        Color.BLUE -> Color.rgb(19, 19, 19)
        Color.CYAN -> Color.rgb(201, 201, 201)
        Color.MAGENTA -> Color.rgb(73, 73, 73)
        Color.YELLOW -> Color.rgb(236, 236, 236)
        Color.WHITE -> Color.WHITE
        else -> error("Unexpected corpus color")
    }

    private data class Wire(
        val size: Pair<Int, Int>, val globalEntries: Int, val repeats: Int,
        val delays: List<Int>, val disposals: List<Int>, val transparency: List<Boolean>,
        val localTables: List<Boolean>
    )

    /** Reads only GIF framing fields; neither the production parser nor encoder is an oracle. */
    private fun inspect(data: ByteArray): Wire {
        var at = 0
        fun byte(): Int { check(at < data.size); return data[at++].toInt() and 255 }
        fun word() = byte() or (byte() shl 8)
        fun skip(count: Int) { check(count >= 0 && at + count <= data.size); at += count }
        fun block(): ByteArray {
            val result = ByteArrayOutputStream()
            while (true) {
                val count = byte()
                if (count == 0) return result.toByteArray()
                check(at + count <= data.size)
                result.write(data, at, count)
                at += count
            }
        }
        assertEquals("GIF89a", String(data.copyOfRange(0, 6), Charsets.US_ASCII))
        skip(6)
        val size = word() to word()
        val packed = byte()
        val globalEntries = if (packed and 128 != 0) 1 shl ((packed and 7) + 1) else 0
        skip(2 + globalEntries * 3)
        var repeats = -1
        var delay: Int? = null
        var disposal = -1
        var transparent = false
        val delays = mutableListOf<Int>()
        val disposals = mutableListOf<Int>()
        val transparency = mutableListOf<Boolean>()
        val locals = mutableListOf<Boolean>()
        while (true) when (val marker = byte()) {
            0x21 -> when (val kind = byte()) {
                0xf9 -> {
                    assertNull("One graphics control per frame", delay)
                    assertEquals(4, byte())
                    val flags = byte()
                    disposal = (flags ushr 2) and 7
                    transparent = flags and 1 != 0
                    delay = word() * 10
                    byte()
                    assertEquals(0, byte())
                }
                0xff -> {
                    val count = byte()
                    val name = String(data.copyOfRange(at, at + count), Charsets.US_ASCII)
                    skip(count)
                    val payload = block()
                    if (name == "NETSCAPE2.0") {
                        assertEquals(3, payload.size)
                        assertEquals(1, payload[0].toInt())
                        repeats = (payload[1].toInt() and 255) or ((payload[2].toInt() and 255) shl 8)
                    }
                }
                else -> error("Unexpected extension $kind")
            }
            0x2c -> {
                assertEquals(0, word()); assertEquals(0, word())
                assertEquals(size.first, word()); assertEquals(size.second, word())
                val flags = byte()
                val local = flags and 128 != 0
                if (local) skip(3 * (1 shl ((flags and 7) + 1)))
                assertEquals(8, byte())
                assertTrue(block().isNotEmpty())
                delays += requireNotNull(delay)
                disposals += disposal
                transparency += transparent
                locals += local
                delay = null
            }
            0x3b -> {
                assertNull(delay)
                assertEquals(data.size, at)
                return Wire(size, globalEntries, repeats, delays, disposals, transparency, locals)
            }
            else -> error("Unexpected GIF marker $marker")
        }
    }

    private companion object { const val WIDTH = 31; const val HEIGHT = 17 }
}
