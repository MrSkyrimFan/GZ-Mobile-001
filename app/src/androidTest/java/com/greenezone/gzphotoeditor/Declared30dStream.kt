package com.greenezone.gzphotoeditor

import java.security.MessageDigest

/**
 * Independent test reader for the narrow 25caac85 lines 142-147 contract.
 * The caller owns the descriptor. Supply an independently pinned digest and
 * size, and guard its identity, freshness, cancellation and absolute cutoff.
 * Admission is exclusive to the registered identity and supported lossless grammar.
 */
internal object Declared30dStream {
    private const val REGISTERED = "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f"
    private const val BYTES = 9254110L
    private const val PAIRS = 1798
    private const val HEIGHT = 2360
    private const val COUNT = PAIRS * HEIGHT * 2

    class Refusal(val reason: String) : IllegalArgumentException(reason)
    private fun bounds(ok: Boolean) { if (!ok) throw Refusal("BOUNDS") }
    private fun layout(ok: Boolean) { if (!ok) throw Refusal("LAYOUT") }
    private fun coding(ok: Boolean) { if (!ok) throw Refusal("CODING") }

    fun registeredSize(size: Long, hash: String) {
        bounds(size in 1L..16_777_216L)
        if (hash != REGISTERED || size != BYTES) throw Refusal("IDENTITY")
    }

    fun interface Positional {
        // Fill target from byte zero. Positive progress or zero at exact EOF.
        fun read(position: Long, target: ByteArray, count: Int): Int
    }

    class Observation private constructor(
        val sourceSha256: String, val byteCount: Long, val red: Int, val green1: Int,
        val green2: Int, val blue: Int, private val indices: IntArray, private val codes: IntArray
    ) {
        val registered: Boolean get() = sourceSha256 == REGISTERED && byteCount == BYTES
        fun codeAt(index: Int): Int {
            val n = indices.binarySearch(index)
            require(n >= 0) { "Unobserved storage index" }
            return codes[n]
        }

        companion object {
            internal fun parse(input: Positional, size: Long, hash: String, requested: IntArray,
                               guard: () -> Unit): Observation {
                guard()
                registeredSize(size, hash)
                require(requested.size in 1..512)
                val indices = requested.copyOf()
                for (i in indices.indices) {
                    require(indices[i] in 0 until COUNT && (i == 0 || indices[i] > indices[i-1]))
                }
                val stream = Stream(input, size.toInt(), guard)
                val info = Directory(stream.prefix, size.toInt()).inspect()
                guard()
                stream.start(info.offset)
                val codes = Lossless(stream, guard).collect(indices)
                val observed = stream.finish()
                if (observed != hash) throw Refusal("IDENTITY")
                guard()
                val g = info.gains
                return Observation(observed, size, g[0], g[1], g[2], g[3], indices, codes)
            }
        }
    }

    fun read(input: Positional, byteCount: Long, expectedSha256: String, indices: IntArray,
             checkActive: () -> Unit): Observation =
        Observation.parse(input, byteCount, expectedSha256, indices, checkActive)

    // Hold only a bounded directory window. The front of the strip may be
    // in this same snapshot. Digest each byte once in increasing file order.
    private class Stream(val input: Positional, val size: Int, val guard: () -> Unit) {
        val prefix = ByteArray(minOf(size, 2 * 1024 * 1024))
        private val buffer = ByteArray(32768)
        private val digest = MessageDigest.getInstance("SHA-256")
        private var offset = 0
        private var cursor = 0
        private var first = 0
        private var end = 0

        init {
            while (offset < prefix.size) {
                val n = load(prefix.size)
                buffer.copyInto(prefix, offset - n, 0, n)
            }
        }

        private fun load(limit: Int): Int {
            val capacity = minOf(buffer.size, limit - offset)
            require(capacity > 0)
            guard()
            val n = input.read(offset.toLong(), buffer, capacity)
            guard()
            if (n !in 1..capacity) throw Refusal("IDENTITY")
            digest.update(buffer, 0, n)
            offset += n
            return n
        }

        fun start(position: Int) {
            bounds(position in 16..prefix.size && position < size)
            cursor = position
        }

        fun octet(): Int {
            coding(cursor < size)
            if (cursor < prefix.size) return prefix[cursor++].toInt() and 255
            if (first == end) {
                end = load(size)
                first = 0
            }
            cursor++
            return buffer[first++].toInt() and 255
        }

        fun finish(): String {
            guard()
            coding(cursor == size && offset == size)
            if (input.read(size.toLong(), buffer, 1) != 0) throw Refusal("IDENTITY")
            guard()
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }

    private class Info(val offset: Int, val gains: IntArray)

    // Little-endian TIFF offsets are file-relative, including MakerNote fields.
    // Only the declared branch and non-overlapping, bounded payloads are used.
    private class Directory(val bytes: ByteArray, val size: Int) {
        private val ranges = mutableListOf<IntRange>()
        private var limit = bytes.size
        private fun bounded(at: Int, length: Int): Int {
            bounds(at >= 0 && length in 1..limit && at <= limit - length)
            return at
        }
        private fun span(at: Int, length: Int): IntRange =
            (bounded(at, length) until at + length).also { ranges.add(it) }
        private fun little(at: Int): Int {
            bounded(at, 2)
            return (bytes[at].toInt() and 255) or ((bytes[at+1].toInt() and 255) shl 8)
        }
        private fun number(at: Int): Int =
            (little(at) or (little(at+2) shl 16)).also { bounds(it >= 0) }

        private inner class Table(at: Int, enclosing: IntRange? = null) {
            private val tags = mutableMapOf<Int, Int>()
            val next: Int
            init {
                val n = little(at)
                bounds(n in 1..256 && at >= 16 && (at and 1) == 0)
                val block = span(at, 6 + 12 * n)
                if (enclosing != null) bounds(block.first in enclosing && block.last in enclosing)
                repeat(n) {
                    val row = at + 2 + 12 * it
                    layout(tags.put(little(row), row) == null)
                }
                next = number(block.last - 3)
            }
            fun field(tag: Int, type: Int, count: Int): Int {
                val p = tags[tag] ?: throw Refusal("LAYOUT")
                layout(little(p+2) == type && number(p+4) == count)
                return p + 8
            }
            fun absent(vararg ids: Int) {
                layout(ids.none { tags.containsKey(it) })
            }
            fun long(tag: Int) = number(field(tag, 4, 1))
            fun short(tag: Int) = little(field(tag, 3, 1))
            fun text(tag: Int, name: String) {
                val n = name.length + 1
                val p = span(number(field(tag, 2, n)), n).first
                layout(bytes[p+n-1] == 0.toByte() &&
                    name.indices.all { bytes[p+it].toInt() == name[it].code })
            }
            fun maker(): IntRange {
                val tag = tags[37500] ?: throw Refusal("LAYOUT")
                val n = number(tag + 4)
                bounds(n in (34 + 2 * 796)..(80 * 1024))
                val p = number(field(37500, 7, n))
                return bounded(p, n) until p + n
            }
            fun words(tag: Int, count: Int, enclosing: IntRange? = null): IntArray {
                val block = span(number(field(tag, 3, count)), count*2)
                if (enclosing != null) bounds(block.first in enclosing && block.last in enclosing)
                return IntArray(count) { little(block.first + 2*it) }
            }
        }

        fun inspect(): Info {
            span(0,16)
            layout(number(0) == 0x2a4949 && number(8) == 0x25243)
            val rawAt = number(12)
            val raw = Table(rawAt)
            // A second tile, subimage or alternate JPEG pointer would make
            // this single-strip interpretation unsafe.
            raw.absent(322,323,324,325,330,513,514)
            val strip = raw.long(273)
            bounds(strip in 16..limit && strip <= size - 4 && raw.long(279) == size - strip)
            layout(raw.next == 0 && raw.short(259) == 6)
            limit = strip
            val rawEnd = ranges.last().last + 1
            bounds(rawEnd <= strip)
            layout(raw.words(0xc640, 3).contentEquals(intArrayOf(1, PAIRS, PAIRS)))
            bounds(ranges.last().first >= rawEnd)
            limit = rawAt
            val root = Table(number(4))
            root.text(271, "Canon")
            root.text(272, "Canon EOS 30D")
            layout(root.short(274) == 1)
            var link = root.next
            var hops = 0
            while (link != 0 && link != rawAt) {
                bounds(++hops <= 4)
                link = Table(link).next
                layout(link != 0)
            }
            val exif = Table(root.long(34665))
            layout(exif.next == 0)
            val note = exif.maker()
            layout(ranges.none { it.first <= note.last && it.last >= note.first })
            val maker = Table(note.first, note)
            layout(maker.next == 0)
            val sensor = maker.words(224, 17, note)
            layout(sensor[0] == 34 && sensor[1] == 3596 && sensor[2] == HEIGHT &&
                sensor[3] == 1 && sensor[4] == 1 && sensor[5] == 84 && sensor[6] == 19 &&
                sensor[7] == 3587 && sensor[8] == 2354)
            val color = maker.words(0x4001, 796, note)
            layout(color[0] == 1)
            val gains = color.copyOfRange(63, 67)
            if (!gains.contentEquals(intArrayOf(2009,1024,1024,1783))) throw Refusal("GAINS")
            var last = -1
            for (region in ranges.sortedBy { it.first }) {
                layout(region.first > last && region.last < strip)
                last = region.last
            }
            return Info(strip, gains)
        }
    }

    private class Lossless(val source: Stream, val guard: () -> Unit) {
        private fun word() = (source.octet() shl 8) or source.octet()
        private fun marker(id: Int) = coding(word() == 0xff00 + id)
        private var register = 0
        private var pending = 0
        private fun bits(n: Int): Int {
            while (pending < n) {
                val b = source.octet()
                if (b == 255) coding(source.octet() == 0)
                register = (register shl 8) or b
                pending += 8
            }
            pending -= n
            val value = register ushr pending
            register = register and ((1 shl pending) - 1)
            return value
        }

        // Canonical DC tables, including incomplete codes. Reserve the all-ones
        // code for alignment. Never read extra bytes to fill a lookahead table.
        private inner class Dc(lengths: IntArray, val categories: IntArray) {
            private val start = IntArray(17)
            private val stop = IntArray(17)
            private val base = IntArray(17)
            init {
                coding(categories.all { it in 0..12 } && categories.distinct().size == categories.size)
                var i = 0
                for (n in 1..16) {
                    start[n] = stop[n-1] * 2
                    stop[n] = start[n] + lengths[n-1]
                    coding(stop[n] < (1 shl n))
                    base[n] = i - start[n]
                    i += lengths[n-1]
                }
            }

            fun difference(): Int {
                var key = 0
                for (n in 1..16) {
                    key = 2 * key + bits(1)
                    if (key >= start[n] && key < stop[n]) {
                        val width = categories[base[n]+key]
                        if (width == 0) return 0
                        val value = bits(width)
                        return if (value < (1 shl (width-1))) value + 1 - (1 shl width) else value
                    }
                }
                throw Refusal("CODING")
            }
        }

        private fun tables(): Array<Dc> {
            marker(0xd8)
            val dc = arrayOfNulls<Dc>(4)
            var channel = -1
            while (true) {
                when (word()) {
                    0xffc3 -> {
                        coding(channel == -1 && word() == 14 && source.octet() == 12)
                        coding(word() == HEIGHT && word() == PAIRS && source.octet() == 2)
                        channel = source.octet()
                        coding(channel in 0..1 && word() == 0x1100)
                        coding(source.octet() == channel + 1 && word() == 0x1100)
                    }
                    0xffc4 -> {
                        var remaining = word() - 2
                        coding(remaining in 18..120)
                        while (remaining > 0) {
                            coding(remaining >= 18)
                            val id = source.octet()
                            coding(id in dc.indices && dc[id] == null)
                            val lengths = IntArray(16) { source.octet() }
                            val count = lengths.sum()
                            coding(count in 1..13 && remaining >= 17 + count)
                            dc[id] = Dc(lengths, IntArray(count) { source.octet() })
                            remaining -= 17 + count
                        }
                    }
                    0xffda -> break
                    else -> throw Refusal("CODING")
                }
            }
            coding(channel >= 0 && word() == 10 && source.octet() == 2)
            val chosen = Array(2) {
                coding(source.octet() == channel + it)
                val selector = source.octet()
                coding(selector and 15 == 0 && selector ushr 4 in dc.indices)
                dc[selector ushr 4] ?: throw Refusal("CODING")
            }
            coding(dc.all { it == null || it in chosen })
            coding(source.octet() == 1 && word() == 0)
            return chosen
        }

        fun collect(indices: IntArray): IntArray {
            val dc = tables()
            val result = IntArray(indices.size)
            val above = intArrayOf(2048, 2048)
            val left = IntArray(2)
            var next = 0
            var index = 0
            // The two vertical slices are consecutive in the single scan.
            // Neither the 1798-site physical line nor its slice resets a predictor.
            repeat(HEIGHT) {
                guard()
                for (pair in 0 until PAIRS) for (component in 0..1) {
                    val prediction = if (pair == 0) above[component] else left[component]
                    val sample = prediction + dc[component].difference()
                    coding(sample in 0..4095)
                    if (pair == 0) above[component] = sample
                    left[component] = sample
                    if (next < indices.size && indices[next] == index) result[next++] = sample
                    index++
                }
            }
            guard()
            coding(next == indices.size && index == COUNT)
            coding(pending in 0..7 && register == (1 shl pending) - 1)
            marker(0xd9)
            return result
        }
    }
}
