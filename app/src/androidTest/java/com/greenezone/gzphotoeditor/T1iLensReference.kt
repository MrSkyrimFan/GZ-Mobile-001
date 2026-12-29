package com.greenezone.gzphotoeditor

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Independent reference for the CC0 Raw PIXLS Rebel T1i record 1222 only.
 * Uses the registered geometry, T.81 lossless differences and a separately
 * solved D65 transform. No editor, production parser, provider or output read.
 * Finish prepare() before opening the editor. Release the caller's input buffer
 * before decoding a second image. Only the sparse integer expectations escape.
 */
internal object T1iLensReference {
    const val LENGTH = 23440801
    const val DIGEST = "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3"
    const val WIDTH = 4752
    const val HEIGHT = 3168
    const val PROFILE_SHA256 = "2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84"
    const val PROFILE = """{"image_width":4752,"image_height":3168,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[1600,0,2352,0,1600,1584,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0025,0,0,0,0]}}"""

    data class Point(val x: Int, val y: Int)
    private data class Pixel(val point: Point, val rgb: IntArray)

    class Plan private constructor(private val pixels: List<Pixel>) {
        // Ordered by output row, then column. The host must verify the entire
        // PNG envelope, dimensions, sRGB declaration, RGB16 rows and EOF.
        val points: List<Point> get() = pixels.map { it.point }

        fun verify(read: (x: Int, y: Int, channel: Int) -> Int) {
            for ((point, rgb) in pixels) for (c in 0..2) {
                val value = read(point.x, point.y, c)
                check(value in 0..65535 && abs(value - rgb[c]) <= 2) {
                    "T1i (${point.x},${point.y}) c=$c expected=${rgb[c]} observed=$value"
                }
            }
        }

        companion object {
            fun prepare(bytes: ByteArray, checkActive: () -> Unit): Plan {
                checkActive()
                require(bytes.size == LENGTH && digest(bytes) == DIGEST) { "Expected the registered T1i input" }
                val profile = PROFILE.toByteArray(Charsets.US_ASCII)
                check(profile.size == 280 && digest(profile) == PROFILE_SHA256)
                checkSyntheticScan()
                val metadata = Header(bytes).parse()
                val sites = sites()
                val sparse = Sparse(sites)
                checkActive()
                Scan(bytes, metadata.start).decode(1208, 3204, checkActive, sparse)
                sparse.complete()
                checkActive()
                check(digest(bytes) == DIGEST) { "T1i bytes changed while decoding" }
                val result = predict(sites, sparse, metadata, checkActive)
                checkActive()
                return Plan(result)
            }
        }
    }

    fun prepare(bytes: ByteArray, checkActive: () -> Unit): Plan = Plan.prepare(bytes, checkActive)

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private data class Metadata(val start: Int, val black: IntArray, val white: Int)

    // CR2 offsets, including MakerNote payload offsets, are absolute file positions.
    private class Header(private val b: ByteArray) {
        private fun u16(p: Int) = (b[p].toInt() and 255) + ((b[p + 1].toInt() and 255) shl 8)
        private fun u32(p: Int): Int {
            val hi = u16(p + 2)
            require(hi < 32768)
            return u16(p) + (hi shl 16)
        }

        private fun range(start: Int, length: Int, bound: Int): Int {
            require(bound <= b.size && start >= 16 && length > 0 && start <= bound - length)
            return start
        }

        private inner class Directory(start: Int, val bound: Int) {
            private val tags = mutableMapOf<Int, Int>()
            val end: Int

            init {
                require(start % 2 == 0)
                val count = u16(range(start, 2, bound))
                require(count in 1..512)
                end = range(start, 6 + count * 12, bound) + 6 + count * 12
                repeat(count) {
                    val tag = start + 2 + it * 12
                    require(tags.put(u16(tag), tag) == null)
                }
            }

            fun contains(tag: Int) = tag in tags
            fun count(tag: Int) = u32(tags.getValue(tag) + 4)

            fun field(tag: Int, type: Int, items: Int): Int {
                val field = tags.getValue(tag)
                require(u16(field + 2) == type && count(tag) == items)
                val size = items * when (type) {
                    3 -> 2
                    4 -> 4
                    else -> 1
                }
                return range(if (size > 4) u32(field + 8) else field + 8, size, bound)
            }

            fun long(tag: Int) = u32(field(tag, 4, 1))
            fun exact(tag: Int, text: String) {
                val start = field(tag, 2, text.length + 1)
                require(text.indices.all { b[start + it].toInt() == text[it].code } &&
                    b[start + text.length] == 0.toByte())
            }
        }

        fun parse(): Metadata {
            require(b.size >= 4096 && u32(0) == 0x002a4949 && u32(8) == 0x00025243)
            val raw = range(u32(12), 6, b.size)
            val root = Directory(u32(4), raw)
            root.exact(271, "Canon")
            root.exact(272, "Canon EOS REBEL T1i")
            if (root.contains(274)) require(u16(root.field(274, 3, 1)) == 1)
            val exif = Directory(root.long(34665), raw)
            val count = exif.count(37500)
            require(count in 8..65536)
            val start = exif.field(37500, 7, count)
            val maker = Directory(start, start + count)
            val sensor = maker.field(0xe0, 3, 17)
            val color = maker.field(0x4001, 3, 1251)
            require(minOf(sensor, color) >= maker.end && (sensor + 34 <= color || color + 2502 <= sensor))
            val shape = intArrayOf(34, 4832, 3204, 1, 1, 72, 31, 4823, 3198)
            require(shape.indices.all { u16(sensor + it * 2) == shape[it] })
            fun word(i: Int) = u16(color + 2 * i)
            require(word(0) == 7)
            val gains = intArrayOf(2180, 1024, 1024, 1389)
            require(gains.indices.all { word(0x3f + it) == gains[it] })
            val black = IntArray(4) { word(0x2cb + it) }
            val white = word(0x2cf)
            require(white in 1..16383 && black.all { it < white })
            val strip = Directory(raw, b.size)
            require(u16(strip.field(259, 3, 1)) == 6)
            val scan = strip.long(273)
            require(scan >= strip.end && scan <= b.size - 4 && strip.long(279) == b.size - scan)
            val widths = strip.field(0xc640, 3, 3)
            require(widths >= strip.end && widths <= scan - 6)
            require(u16(widths) == 2 && u16(widths + 2) == 1616 && u16(widths + 4) == 1600)
            return Metadata(scan, black, white)
        }
    }

    private fun interface Sink {
        fun accept(position: Int, code: Int)
    }

    // Four independent predictor lanes. The full-width scan has no Canon slice
    // transitions in its grammar. A restart is the only midscan predictor reset.
    private class Scan(private val b: ByteArray, start: Int) {
        private var cursor = start
        private var buffer = 0
        private var bits = 0
        private val dc = arrayOfNulls<Codes>(4)

        private fun byte(): Int {
            require(cursor < b.size) { "Truncated SOF3" }
            return b[cursor++].toInt() and 255
        }

        private fun word() = byte() * 256 + byte()

        private fun marker(): Int {
            val mask = (1 shl bits) - 1
            require(bits < 8 && buffer and mask == mask) { "Bad scan padding" }
            bits = 0
            require(byte() == 255)
            var next = byte()
            while (next == 255) next = byte()
            require(next > 0)
            return next
        }

        private fun refill() {
            val next = byte()
            if (next == 255) require(byte() == 0) { "Premature marker" }
            buffer = (buffer shl 8) or next
            bits += 8
        }

        private fun take(n: Int): Int {
            while (bits < n) refill()
            bits -= n
            return (buffer ushr bits) and ((1 shl n) - 1)
        }

        // Canonical tree, with short codes expanded into a byte-prefix table.
        private inner class Codes(end: Int) {
            private val fast = IntArray(256)
            private val tree = IntArray(2 * 17 * 16 + 2)

            init {
                require(end - cursor >= 16)
                val counts = IntArray(16) { byte() }
                require(counts.sum() in 1..minOf(17, end - cursor))
                var seen = 0
                var code = 0
                var allocated = 2
                for (length in 1..16) {
                    code *= 2
                    repeat(counts[length - 1]) {
                        require(code < (1 shl length) - 1)
                        val category = byte()
                        require(category <= 16 && seen and (1 shl category) == 0)
                        seen = seen or (1 shl category)
                        var node = 0
                        for (shift in length - 1 downTo 1) {
                            val edge = node + ((code ushr shift) and 1)
                            if (tree[edge] == 0) {
                                tree[edge] = allocated
                                allocated += 2
                            }
                            node = tree[edge]
                            require(node > 0)
                        }
                        val edge = node + (code and 1)
                        require(tree[edge] == 0)
                        tree[edge] = -1 - category
                        if (length <= 8) {
                            val span = 256 ushr length
                            fast.fill((length shl 8) + category, code * span, (code + 1) * span)
                        }
                        code++
                    }
                }
            }

            fun difference(): Int {
                // Never prefetch a marker on the last short code of an interval.
                if (bits < 8 && cursor < b.size && b[cursor] != (-1).toByte()) refill()
                val entry = if (bits >= 8) fast[(buffer ushr (bits - 8)) and 255] else 0
                val category: Int
                if (entry > 0) {
                    bits -= entry ushr 8
                    category = entry and 255
                } else {
                    var node = 0
                    do {
                        node = tree[node + take(1)]
                        require(node != 0) { "Missing DC code" }
                    } while (node > 0)
                    category = -1 - node
                }
                if (category == 0) return 0
                require(category <= 14) { "Impossible 14-bit residual" }
                val value = take(category)
                return if (value >= 1 shl (category - 1)) value else value + 1 - (1 shl category)
            }
        }

        fun decode(width: Int, height: Int, checkActive: () -> Unit, sink: Sink) {
            require(word() == 0xffd8)
            var ids: IntArray? = null
            var interval: Int? = null
            var headers = 0
            val tables = arrayOfNulls<Codes>(4)
            while (true) {
                checkActive()
                require(++headers <= 64)
                val type = marker()
                val length = word() - 2
                require(length in 0..(b.size - cursor))
                val end = cursor + length
                when (type) {
                    0xc3 -> {
                        require(ids == null && length == 18 && byte() == 14)
                        require(word() == height && word() == width && byte() == 4)
                        val order = IntArray(4) {
                            byte().also { require(byte() == 17 && byte() == 0) }
                        }
                        require(order.toSet().size == 4)
                        ids = order
                    }
                    0xc4 -> {
                        require(length > 0)
                        while (cursor < end) {
                            val index = byte()
                            require(index in 0..3 && dc[index] == null)
                            dc[index] = Codes(end)
                        }
                    }
                    0xdd -> {
                        require(interval == null && length == 2)
                        interval = word()
                        require(interval % width == 0)
                    }
                    0xda -> {
                        val order = requireNotNull(ids)
                        require(length == 12 && byte() == 4)
                        for (lane in 0..3) {
                            require(byte() == order[lane])
                            val selector = byte()
                            require(selector and 15 == 0 && selector <= 48)
                            tables[lane] = requireNotNull(dc[selector ushr 4])
                        }
                        require(byte() == 1 && byte() == 0 && byte() == 0 && cursor == end)
                        break
                    }
                    in 0xe0..0xef, 0xfe -> cursor = end
                    else -> error("Unexpected SOF3 header")
                }
                require(cursor == end)
            }
            val period = (interval ?: 0) / width
            val first = IntArray(4)
            val left = IntArray(4)
            var position = 0
            var restart = 0
            for (row in 0 until height) {
                checkActive()
                val reset = row == 0 || (period != 0 && row % period == 0)
                if (row != 0 && reset) {
                    require(marker() == 0xd0 + restart)
                    restart = (restart + 1) % 8
                }
                if (reset) first.fill(8192)
                for (x in 0 until width) for (lane in 0..3) {
                    val prediction = if (x == 0) first[lane] else left[lane]
                    val code = prediction + checkNotNull(tables[lane]).difference()
                    require(code in 0..16383) { "SOF3 sample out of range" }
                    if (x == 0) first[lane] = code
                    left[lane] = code
                    sink.accept(position++, code)
                }
            }
            require(position == width * height * 4 && marker() == 0xd9 && cursor == b.size)
            checkActive()
        }
    }

    private enum class Zone { CENTER, CUT1, CUT2, INTEGER_A, INTEGER_B, INNER, OUTER }
    private data class Site(val point: Point, val zone: Zone)
    private fun sites(): List<Site> {
        val result = linkedSetOf<Site>()
        fun region(zone: Zone, x: Int, y: Int) {
            fun add(dx: Int, dy: Int) { result.add(Site(Point(x + dx, y + dy), zone)) }
            for (j in -1..1) for (i in -1..1) add(i, j)
            // Fixed before reading the input. Keep every prescribed 3x3 window
            // and include nearby witnesses in case a channel is flat or clipped.
            if (zone == Zone.CUT1 || zone == Zone.CUT2) {
                for (j in 1..32) {
                    add(0, j * 9)
                    add(0, -j * 9)
                }
            }
            if (zone == Zone.INNER || zone == Zone.OUTER) {
                for (j in -4..4) for (i in -4..4) add(i * 11, j * 13)
            }
        }
        region(Zone.CENTER, 2352, 1584)
        region(Zone.CUT1, 1544, 1584)
        region(Zone.CUT2, 3159, 1584)
        region(Zone.INTEGER_A, 1552, 784)
        region(Zone.INTEGER_B, 3152, 2384)
        region(Zone.INNER, 2752, 1784)
        region(Zone.OUTER, 3552, 2584)
        return result.sortedWith(compareBy({ it.point.y }, { it.point.x }))
    }

    private enum class Mapping {
        AIM, IDENTITY, REVERSED, STRONG, HALF_ORIGIN, LEFT, RIGHT, UP, DOWN, NO_CROP,
        MIRROR_X, MIRROR_Y, ROTATED, ROW_MAJOR, WRONG_LAST_WIDTH, WRONG_CFA
    }
    private data class Position(val x: Double, val y: Double) {
        val i = floor(x).toInt()
        val j = floor(y).toInt()
    }

    private fun locate(point: Point, mode: Mapping): Position {
        val origin = if (mode == Mapping.HALF_ORIGIN) .5 else 0.0
        val u = point.x - 2352.0 + origin
        val v = point.y - 1584.0 + origin
        val radial = (u * u + v * v) / 1024000000.0 * when (mode) {
            Mapping.IDENTITY -> 0.0
            Mapping.REVERSED -> -1.0
            Mapping.STRONG -> 8.0
            else -> 1.0
        }
        var x = point.x + u * radial
        var y = point.y + v * radial
        if (mode == Mapping.MIRROR_X || mode == Mapping.ROTATED) x = WIDTH - 1 - x
        if (mode == Mapping.MIRROR_Y || mode == Mapping.ROTATED) y = HEIGHT - 1 - y
        if (mode == Mapping.LEFT) x--
        if (mode == Mapping.RIGHT) x++
        if (mode == Mapping.UP) y--
        if (mode == Mapping.DOWN) y++
        return if (mode == Mapping.NO_CROP) Position(x, y) else Position(x + 72, y + 31)
    }

    private fun index(x: Int, y: Int, mode: Mapping): Int {
        require(x in 0..4831 && y in 0..3203)
        val address = when {
            mode == Mapping.ROW_MAJOR -> y * 4832 + x
            x < 1616 -> y * 1616 + x
            x < 3232 -> 5177664 + y * 1616 + (x - 1616)
            else -> 10355328 + y * (if (mode == Mapping.WRONG_LAST_WIDTH) 1616 else 1600) + (x - 3232)
        }
        require(address in 0 until 15481728)
        return address
    }

    // One entropy pass. The largest temporary address array holds fewer than
    // 100,000 integers. No 15.5-million-element raster is materialized here.
    private class Sparse(sites: List<Site>) : Sink {
        private val keys: IntArray
        private val values: ShortArray
        private var at = 0
        init {
            val all = IntArray(sites.size * Mapping.entries.size * 16)
            var end = 0
            for (site in sites) for (mode in Mapping.entries) {
                val p = locate(site.point, mode)
                for (y in p.j - 1..p.j + 2) for (x in p.i - 1..p.i + 2) {
                    all[end++] = index(x, y, mode)
                }
            }
            check(end == all.size)
            all.sort()
            var n = 0
            for (k in all) if (n == 0 || k != all[n - 1]) all[n++] = k
            keys = all.copyOf(n)
            values = ShortArray(n)
        }

        override fun accept(position: Int, code: Int) {
            if (at < keys.size && position == keys[at]) values[at++] = code.toShort()
        }

        fun complete() { check(at == values.size) { "Incomplete reference neighborhoods" } }

        operator fun get(key: Int): Int {
            val i = keys.binarySearch(key)
            check(i in 0 until at)
            return values[i].toInt()
        }
    }

    // Independently inverted XYZ-to-camera transform with Bradford D65
    // adaptation and the captured neutral already accounted for. Input is
    // unbalanced RGGB, with the two green sites normalized separately.
    private val matrix = arrayOf(
        doubleArrayOf(4.678004220130, -1.433178522685, 0.296929366353),
        doubleArrayOf(-0.179168296866, 1.476059116676, -0.554515958513),
        doubleArrayOf(0.082335600672, -0.647434423949, 2.159268133049)
    )
    private val gain = sqrt(2.0)

    private fun linear(
        x: Int, y: Int, mode: Mapping, raw: Sparse, meta: Metadata, doubleBalance: Boolean
    ): DoubleArray {
        val sums = DoubleArray(3)
        val counts = IntArray(3)
        val phase = if (mode == Mapping.WRONG_CFA) 1 else 0
        // At a green site take the green center alone. For red/blue sites
        // take green from the four axial neighbors. Each retained R/B
        // sample in this 3x3 window is a nearest site of its color.
        for (j in y - 1..y + 1) for (i in x - 1..x + 1) {
            val site = 2 * ((j + phase) and 1) + (i and 1)
            val channel = when (site) {
                0 -> 0
                3 -> 2
                else -> 1
            }
            if (channel == 1 && i != x && j != y) continue
            val black = meta.black[site]
            val sample = raw[index(i, j, mode)]
            val normalized = (sample - black).toDouble() / (meta.white - black)
            // The frozen two-code tolerance assumes <=1.30 before the
            // combined matrix (max absolute row sum < 6.409).
            check(abs(normalized) <= 1.30) { "Outside T1i precision bound" }
            sums[channel] += normalized
            counts[channel]++
        }
        for (c in 0..2) sums[c] /= counts[c].toDouble()
        if (doubleBalance) {
            sums[0] *= 2180.0 / 1024
            sums[2] *= 1389.0 / 1024
        }
        return DoubleArray(3) { c ->
            val weights = matrix[c]
            sums[0] * weights[0] + sums[1] * weights[1] + sums[2] * weights[2]
        }
    }

    private fun encode(value: Double): Double {
        val v = value.coerceIn(0.0, 1.0)
        return if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - .055
    }

    private enum class Filter {
        LINEAR, NEAREST, DIAGONAL_A, DIAGONAL_B, ENCODED, OMIT_EV, DOUBLE_EV, DOUBLE_WB, EIGHT_BIT,
        LEFT_COLUMN, RIGHT_COLUMN
    }

    private fun samples(
        point: Point, raw: Sparse, meta: Metadata, mapping: Mapping, filter: Filter
    ): IntArray {
        val p = locate(point, mapping)
        val a = p.x - p.i
        val b = p.y - p.j
        val rgb = Array(4) { k ->
            linear(p.i + k % 2, p.j + k / 2, mapping, raw, meta, filter == Filter.DOUBLE_WB)
        }
        // Four corner weights are (1-a-b+t, a-t, b-t, t). Product t gives
        // bilinear interpolation. Either diagonal triangulation changes t.
        val t = when (filter) {
            Filter.DIAGONAL_A -> minOf(a, b)
            Filter.DIAGONAL_B -> maxOf(0.0, a + b - 1)
            else -> a * b
        }
        val weights = doubleArrayOf(1 - a - b + t, a - t, b - t, t)
        val exposure = when (filter) {
            Filter.OMIT_EV -> 1.0
            Filter.DOUBLE_EV -> 2.0
            else -> gain
        }
        return IntArray(3) { c ->
            val value = when (filter) {
                Filter.NEAREST -> rgb[a.roundToInt() + 2 * b.roundToInt()][c]
                Filter.LEFT_COLUMN -> rgb[0][c] * (1 - b) + rgb[2][c] * b
                Filter.RIGHT_COLUMN -> rgb[1][c] * (1 - b) + rgb[3][c] * b
                Filter.ENCODED -> weights.indices.sumOf { weights[it] * encode(rgb[it][c] * gain) }
                else -> weights.indices.sumOf { weights[it] * rgb[it][c] }
            }
            val encoded = if (filter == Filter.ENCODED) value else encode(value * exposure)
            if (filter == Filter.EIGHT_BIT) (encoded * 255).roundToInt() * 257
            else (encoded * 65535).roundToInt()
        }
    }

    private fun predict(
        sites: List<Site>, raw: Sparse, meta: Metadata, checkActive: () -> Unit
    ): List<Pixel> {
        val mappings = Mapping.entries.toMutableSet().apply { remove(Mapping.AIM) }
        val filters = Filter.entries.toMutableSet().apply {
            remove(Filter.LINEAR)
            remove(Filter.LEFT_COLUMN)
            remove(Filter.RIGHT_COLUMN)
        }
        val regions = mutableSetOf(Zone.CUT1, Zone.CUT2, Zone.INNER, Zone.OUTER)
        val pixels = sites.map { site ->
            checkActive()
            val point = site.point
            fun ref(mapping: Mapping = Mapping.AIM, filter: Filter = Filter.LINEAR) =
                samples(point, raw, meta, mapping, filter)
            val target = ref()
            fun useful(c: Int, other: IntArray) = target[c] in 5..65530 &&
                other[c] in 5..65530 && abs(target[c] - other[c]) > 4
            fun differs(other: IntArray) = (0..2).any { useful(it, other) }

            // Qualify against rival interpretations before the host sees output.
            mappings.removeAll { differs(ref(mapping = it)) }
            filters.removeAll { differs(ref(filter = it)) }
            if (site.zone in regions) {
                val p = locate(point, Mapping.AIM)
                val cut = when (site.zone) {
                    Zone.CUT1 -> 1616
                    Zone.CUT2 -> 3232
                    else -> 0
                }
                if (cut != 0 && p.i == cut - 1 && p.x > p.i) {
                    val l = ref(filter = Filter.LEFT_COLUMN)
                    val r = ref(filter = Filter.RIGHT_COLUMN)
                    if ((0..2).any { useful(it, l) && useful(it, r) }) regions.remove(site.zone)
                } else if (cut == 0 && p.x > p.i && p.y > p.j &&
                    differs(ref(Mapping.IDENTITY)) && differs(ref(filter = Filter.NEAREST))) {
                    regions.remove(site.zone)
                }
            }
            Pixel(point, target)
        }
        check(regions.isEmpty()) { "Insufficient unsaturated T1i contrast in $regions" }
        check(mappings.isEmpty()) { "Unresolved T1i mapping alternatives $mappings" }
        check(filters.isEmpty()) { "Unresolved T1i output alternatives $filters" }
        return pixels
    }

    /** Standalone synthetic proof, independent of the presence of any camera original. */
    fun checkSyntheticScan() {
        // 3x4 MCUs, two DC tables (3 and 9 bits), RST0 after MCU 5, FF00 stuffing.
        // Residual n is +(n+1) for even n, -(n+1) for odd n, in scan order.
        val hex = "ffd8ffc4003200000007000000000000000000000000000001020304050601000000000000000007000000000000" +
            "0000010203040506ffc300140e0004000304011100021100031100041100ffdd00040006ffda000e040100021003" +
            "0004100100003012b01b74065f023c9022cb021cd020cf02bec40adb302aed40a9b7029fffd0b90296ec0a3bd028" +
            "6fc0cfe840cee8c0cde940cce9c0cbea40caeac0c9eb40c8ebc0c7ff00ffd9"
        val data = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        fun decode(input: ByteArray): IntArray {
            val result = IntArray(48)
            Scan(input, 0).decode(3, 4, {}) { i, v -> result[i] = v }
            return result
        }
        val codes = decode(data)
        check(codes.contentEquals(intArrayOf(
            8193,8190,8195,8188, 8198,8184,8202,8180, 8207,8174,8213,8168,
            8206,8176,8210,8172, 8223,8158,8229,8152, 8244,8136,8252,8128,
            8217,8166,8219,8164, 8246,8136,8250,8132, 8279,8102,8285,8096,
            8254,8128,8258,8124, 8295,8086,8301,8080, 8340,8040,8348,8032
        )))
        // Tiny slice widths 8 and 4. The second slice begins inside scan row 2.
        check(codes[8 + 7] == 8172 && codes[32 + 4] == 8254)
        check(codes[12 + 7] == 8152 && codes[12 + 8] == 8244)
        check(codes[32] == 8279 && codes[32] != 8192 + 33)
        check(index(1616, 0, Mapping.AIM) == 5177664 && index(3232, 0, Mapping.AIM) == 10355328)
        check(index(4831, 3203, Mapping.AIM) == 15481727)
        fun reject(input: ByteArray) {
            try {
                decode(input)
            } catch (_: IllegalArgumentException) {
                return
            }
            error("Malformed miniature scan was accepted")
        }
        reject(data.copyOf(data.size - 1))
        reject(data + byteArrayOf(0))
        for ((at, v) in listOf(58 to 13, 81 to 5, 95 to 2, 97 to 1, 112 to 209, 166 to 1, 168 to 216)) {
            reject(data.copyOf().apply { this[at] = v.toByte() })
        }
    }
}
