package com.greenezone.gzphotoeditor

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Independent, pre-mount prediction for one calibration-only +0.50 EV request.
 * The caller owns all descriptors, timing, state observations and retirement.
 * No access to camera files, production decoding, history recovery or rendering here.
 */
internal class Declared30dExpectation private constructor(
    private val origin: Binding,
    private val reader: Retained,
    private val sites: List<Site>
) {
    enum class Phase { BEFORE_MOUNT, RAW_NAMED, PUBLISHER_JOINED, BLANK, ADOPTED, CLAIMED, STAGED, JOINED }
    data class Pin(
        val id: Pair<Long, Long>, val size: Long, val sha256: String,
        val modifiedSec: Long, val modifiedNs: Long, val changedSec: Long, val changedNs: Long
    )
    data class Binding(val attempt: String, val pid: Int, val original: Pin, val profile: Pin)
    data class Named(val creator: String, val generation: String, val savedDigest: String, val manifestDigest: String)
    data class Adoption(val named: Named, val workId: String, val ownerId: String)
    data class Request(
        val attempt: String, val pid: Int, val adoption: Adoption, val requestId: String,
        val sourceSha256: String, val profileSha256: String, val destination: Pair<Long, Long>
    )
    data class Output(val id: Pair<Long, Long>, val size: Long, val sha256: String)
    data class Rgb(val red: Int, val green: Int, val blue: Int) {
        init { require(red in 0..65535 && green in 0..65535 && blue in 0..65535) }
        fun distance(other: Rgb) =
            maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))
    }
    data class Sample(val x: Int, val y: Int, val rgb: Rgb)
    private data class Site(val x: Int, val y: Int, val c: Rgb, val e: Rgb)

    interface Retained {
        // Check the live owner, interruption and original deadline at both sides of observation.
        // Read current PID and UUID, directory membership and fstat of both still-pinned, single-
        // link regular files. Include nanosecond change and modification times. No path reopens.
        fun observe(phase: Phase): Binding
        fun pread(profile: Boolean, position: Long, target: ByteArray, count: Int): Int
    }

    // Every transition consumes its place even if validation fails. No successful suffix
    // after a failed sample. Nothing here authorizes a transfer, deletion or retry.
    private val next = AtomicInteger(Phase.RAW_NAMED.ordinal)
    private lateinit var published: Named
    private lateinit var reserved: Output
    private lateinit var adopted: Adoption
    private lateinit var claimed: Request
    private lateinit var complete: Output

    private fun transition(phase: Phase, body: () -> Unit) {
        val token = phase.ordinal
        if (!next.compareAndSet(token, -1)) {
            next.set(-2)
            error("Unexpected publication transition")
        }
        check(reader.observe(phase) == origin)
        body()
        check(reader.observe(phase) == origin)
        check(next.compareAndSet(-1, token + 1))
    }

    // Bind at the rev-5 pre-ack observation, before catalog recovery. dirtyC must be the
    // independently checked dirty B/E/C manifest digest, never the clean rev-6 active digest.
    fun rawNamed(dirtyC: String, row: Named, empty: Output) = transition(Phase.RAW_NAMED) {
        ids(origin.attempt, row.creator, row.generation)
        require(hex.matches(dirtyC) && row.manifestDigest == dirtyC)
        val pointer = """{"gzNativeWork":1,"manifest":"$dirtyC"}"""
        require(digest(pointer.toByteArray(Charsets.US_ASCII)) == row.savedDigest)
        require(empty.id != origin.original.id && empty.id != origin.profile.id)
        require(empty.size == 0L && empty.sha256 == digest(ByteArray(0)))
        reserved = empty
        published = row
    }

    // Caller verifies rev-6 acknowledgment, rev-7 empty catalog and complete publisher join,
    // then the distinct blank receiver in the same process before invoking named Open.
    fun publisherJoined(saved: Named) = transition(Phase.PUBLISHER_JOINED) { require(saved == published) }
    fun blankReceiver() = transition(Phase.BLANK) { require(::published.isInitialized) }

    // Current C and B/E history are checked by the host on the rev-8 adopted record.
    fun recovered(actual: Adoption) = transition(Phase.ADOPTED) {
        require(actual.named == published && actual.named !== published)
        ids(origin.attempt, published.creator, published.generation, actual.workId, actual.ownerId)
        adopted = actual
    }

    fun claimed(request: Request, empty: Output) = transition(Phase.CLAIMED) {
        require(request.adoption == adopted && request.attempt == origin.attempt && request.pid == origin.pid)
        require(request.sourceSha256 == origin.original.sha256 && request.profileSha256 == origin.profile.sha256)
        ids(origin.attempt, published.creator, published.generation, adopted.workId, adopted.ownerId,
            request.requestId)
        require(empty == reserved && empty.id == request.destination)
        claimed = request
    }

    // A completed, pinned stage while still PREPARING and the unchanged empty target are
    // separate observations. PREPARING alone cannot establish the stage.
    fun staged(request: Request, stage: Output, empty: Output) = transition(Phase.STAGED) {
        require(request == claimed && empty == reserved)
        require(stage.size in 87L..(48L * 1024 * 1024) && hex.matches(stage.sha256))
        require(setOf(stage.id, empty.id, origin.original.id, origin.profile.id).size == 4)
        complete = stage
    }

    // At rev-9 join, independently read the named pointer, observed COPYING request,
    // detached stage and closed target again. Supply samples only from the caller's
    // bounded, validated PNG16 reader on that same retained target.
    fun verifyJoined(
        observed: Request, detached: Output, closed: Output, pixels: List<Sample>
    ) = transition(Phase.JOINED) {
        require(observed !== claimed && observed == claimed)
        require(observed.adoption.named !== published && observed.adoption.named !== claimed.adoption.named)
        require(observed.adoption.named == published)
        require(detached !== complete && detached == complete && closed.id == claimed.destination)
        require(closed.size == complete.size && closed.sha256 == complete.sha256)
        require(pixels.size == sites.size)
        for (i in sites.indices) sample(sites[i], pixels[i])
    }

    private fun sample(site: Site, p: Sample) {
        require(p.x == site.x && p.y == site.y)
        require(p.rgb.distance(site.c) <= TOL)
        if (site.c != site.e) require(p.rgb.distance(site.e) > TOL)
    }

    // Only challenge the independently frozen predictions, never the measured output.
    fun challenge(checkActive: () -> Unit) {
        checkActive()
        check(next.get() == Phase.JOINED.ordinal + 1 && reader.observe(Phase.JOINED) == origin)
        for (site in sites) {
            checkActive()
            fun at(v: Rgb) = Sample(site.x, site.y, v)
            fun refuse(v: Rgb) {
                val failed = try { sample(site, at(v)); false } catch (_: IllegalArgumentException) { true }
                check(failed)
            }
            sample(site, at(site.c))
            if (site.x == 1752) sample(site, at(site.e)) else refuse(site.e)
            // Raw content can include endpoints. Keep both neighbors legal even at 0/65535.
            val v = site.c
            for (sign in listOf(-1, 1)) {
                fun move(code: Int, d: Int) = (code + sign * d).coerceIn(0, 65535)
                fun shift(d: Int) = Rgb(move(v.red, d), move(v.green, d), move(v.blue, d))
                sample(site, at(shift(TOL)))
                val wrong = shift(TOL + 1)
                if (v.distance(wrong) > TOL) refuse(wrong)
            }
            checkActive()
        }
        check(reader.observe(Phase.JOINED) == origin)
        checkActive()
    }

    companion object {
        private const val PROFILE = "2b620ac5dfed197f62436c0a28a40cb1879e232e3a89f0566e6d8b576a0a16a2"
        private const val TOL = 2
        private const val HALF = 1798 * 2360
        private val hex = Regex("[0-9a-f]{64}")
        private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun ids(vararg values: String) {
            require(values.toSet().size == values.size && values.all { UUID.fromString(it).toString() == it })
        }

        private val points = listOf(280 to 208, 1713 to 256, 1714 to 256, 1752 to 1168, 3120 to 1760)
        private fun index(x: Int, y: Int): Int {
            require(x in 0 until 3596 && y in 0 until 2360)
            return (if (x < 1798) 0 else HALF) + 1798 * y + x % 1798
        }

        // Exact pinhole, f=(1600,1600), principal point (1752,1168), k1=1/128.
        private fun position(x: Int, y: Int, calibrated: Boolean): Pair<Double, Double> {
            val dx = x - 1752
            val dy = y - 1168
            val k = if (calibrated) (dx * dx + dy * dy) / 327680000.0 else 0.0
            return x + dx * k to y + dy * k
        }

        fun requiredIndices(): IntArray {
            val selected = sortedSetOf<Int>()
            for ((x, y) in points) for (calibrated in listOf(false, true)) {
                val (sx, sy) = position(x, y, calibrated)
                val col = floor(sx).toInt() + 84
                val row = floor(sy).toInt() + 19
                for (v in row - 1..row + 2) for (u in col - 1..col + 2) selected += index(u, v)
            }
            require(selected.size == 116 && selected.count { it < HALF } == 50)
            return selected.toIntArray()
        }

        fun coordinates(): List<Pair<Int, Int>> = points.toList()

        // Pure, caller-owned preflight on the very same descriptor grammar used below.
        @JvmStatic
        fun admit(input: Declared30dStream.Positional, byteCount: Long, expectedSha256: String,
                  checkActive: () -> Unit) {
            predictions(input, byteCount, expectedSha256, checkActive)
        }

        fun prepareRegistered(anchor: Binding, retained: Retained): Declared30dExpectation {
            fun guard() = check(retained.observe(Phase.BEFORE_MOUNT) == anchor)
            guard()
            ids(anchor.attempt)
            require(anchor.pid > 0 && anchor.original.id != anchor.profile.id)
            for (pin in listOf(anchor.original, anchor.profile)) {
                require(hex.matches(pin.sha256) && pin.modifiedNs in 0L..999_999_999L &&
                    pin.changedNs in 0L..999_999_999L)
            }
            Declared30dStream.registeredSize(anchor.original.size, anchor.original.sha256)
            if (anchor.profile.size != 206L || anchor.profile.sha256 != PROFILE)
                throw Declared30dStream.Refusal("IDENTITY")
            fun positional(profile: Boolean, position: Long, target: ByteArray, count: Int): Int {
                guard()
                val size = if (profile) anchor.profile.size else anchor.original.size
                require(position in 0L..size && count in 1..target.size)
                val bounded = if (position == size) 1 else minOf(count.toLong(), size - position).toInt()
                val n = retained.pread(profile, position, target, bounded)
                guard()
                if (if (position == size) n != 0 else n !in 1..bounded)
                    throw Declared30dStream.Refusal("IDENTITY")
                return n
            }
            val json = ByteArray(206)
            val block = ByteArray(206)
            var used = 0
            while (used < json.size) {
                val n = positional(true, used.toLong(), block, json.size - used)
                block.copyInto(json, used, 0, n)
                used += n
            }
            if (positional(true, used.toLong(), block, 1) != 0 || digest(json) != PROFILE)
                throw Declared30dStream.Refusal("IDENTITY")
            val source = object : Declared30dStream.Positional {
                override fun read(position: Long, target: ByteArray, count: Int) =
                    positional(false, position, target, count)
            }
            val frozen = predictions(source, anchor.original.size, anchor.original.sha256, ::guard)
            guard()
            return Declared30dExpectation(anchor, retained, frozen)
        }

        private fun predictions(source: Declared30dStream.Positional, size: Long, hash: String,
                                guard: () -> Unit): List<Site> {
            guard()
            val indices = requiredIndices()
            val observed = Declared30dStream.read(source, size, hash, indices.copyOf(), guard)
            guard()
            if (!observed.registered || observed.sourceSha256 != hash || observed.byteCount != size)
                throw Declared30dStream.Refusal("IDENTITY")
            if (observed.red != 2009 || observed.green1 != 1024 ||
                observed.green2 != 1024 || observed.blue != 1783)
                throw Declared30dStream.Refusal("GAINS")
            val samples = indices.associateWith { observed.codeAt(it).also { value -> require(value in 0..4095) } }
            val color = Signal(observed.red, observed.green1, observed.blue, { index -> samples.getValue(index) })
            val frozen = points.map { (x, y) ->
                guard()
                val c = color.predict(x, y, true)
                val e = color.predict(x, y, false)
                if (if (x == 1752 && y == 1168) c != e else c.distance(e) <= 2 * TOL)
                    throw Declared30dStream.Refusal("CONTRAST")
                Site(x, y, c, e)
            }
            guard()
            return frozen
        }
    }

    private class Signal(red: Int, green: Int, blue: Int, private val codeAt: (Int) -> Int) {
        private val color = Color(red, green, blue)
        fun predict(x: Int, y: Int, calibrated: Boolean): Rgb {
            val (sx, sy) = position(x, y, calibrated)
            val u = floor(sx).toInt()
            val v = floor(sy).toInt()
            require(u in 0..3502 && v in 0..2334)
            fun line(t: Int) = mosaic(u + 84, t + 19) * (1.0 - (sx - u)) +
                mosaic(u + 85, t + 19) * (sx - u)
            val rgb = color.linearSrgb(line(v) * (1.0 - (sy - v)) + line(v + 1) * (sy - v))
            fun encode(value: Double): Int {
                require(value.isFinite())
                val linear = (value * sqrt(2.0)).coerceIn(0.0, 1.0)
                val srgb = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
                return (65535.0 * srgb).roundToInt()
            }
            return Rgb(encode(rgb.x), encode(rgb.y), encode(rgb.z))
        }

        /** Average the nearest sites of each CFA color by squared distance on the absolute sensor.
         * The crop begins on an odd sensor row. Its margin is usable for real demosaic neighbors.
         */
        private fun mosaic(x: Int, y: Int): Vector {
            val distance = IntArray(3) { 3 }
            val count = IntArray(3)
            val sum = IntArray(3)
            for (v in y - 1..y + 1) for (u in x - 1..x + 1) {
                val channel = (u and 1) + (v and 1)
                val squared = (u - x) * (u - x) + (v - y) * (v - y)
                if (squared > distance[channel]) continue
                if (squared < distance[channel]) {
                    distance[channel] = squared
                    count[channel] = 0
                    sum[channel] = 0
                }
                val code = codeAt(index(u, v))
                require(code in 0..4095) { "Invalid 12-bit code" }
                sum[channel] += code
                count[channel]++
            }
            val black = 127
            val white = 3398
            fun normalized(c: Int): Double {
                check(count[c] in 1..4)
                return (sum[c].toDouble() / count[c] - black) / (white - black)
            }
            return Vector(normalized(0), normalized(1), normalized(2))
        }

        private data class Vector(val x: Double, val y: Double, val z: Double) {
            operator fun plus(v: Vector) = Vector(x + v.x, y + v.y, z + v.z)
            operator fun times(k: Double) = Vector(x * k, y * k, z * k)
            fun dot(v: Vector) = x * v.x + y * v.y + z * v.z
            fun cross(v: Vector) = Vector(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x)
            fun scaled(v: Vector) = Vector(x * v.x, y * v.y, z * v.z)
            operator fun div(v: Vector) = Vector(x / v.x, y / v.y, z / v.z)
        }

        /** Three simultaneous equations solved using the reciprocal row basis. */
        private class Rows(val a: Vector, val b: Vector, val c: Vector) {
            fun project(v: Vector) = Vector(a.dot(v), b.dot(v), c.dot(v))
            fun solve(v: Vector): Vector {
                val determinant = a.dot(b.cross(c))
                require(abs(determinant) > 1e-12)
                return (b.cross(c) * v.x + c.cross(a) * v.y + a.cross(b) * v.z) * (1.0 / determinant)
            }
        }

        private class Color(red: Int, green: Int, blue: Int) {
            // XYZ to sensor from the published 30D calibration. Recover the illuminant from the
            // two equal green gains. Input here is raw normalized RGB, before any balance gains.
            private val sensor = Rows(Vector(.6257, -.0303, -.1000), Vector(-.7880, 1.5621, .2396),
                Vector(-.1714, .1904, .7046))
            private val cone = Rows(Vector(.8951, .2664, -.1614), Vector(-.7502, 1.7135, .0367),
                Vector(.0389, -.0685, 1.0296))
            private val d65 = Vector(.3127 / .3290, 1.0, .3583 / .3290)
            private val white = sensor.solve(Vector(green.toDouble() / red, 1.0, green.toDouble() / blue))
            private val adaptation = cone.project(d65) / cone.project(white * (1.0 / white.y))

            // Construct sRGB from xy primaries and solve for its D65 weights, independently of
            // the application's XYZ-to-output coefficients.
            private val primaries = Rows(Vector(.64, .30, .15), Vector(.33, .60, .06), Vector(.03, .10, .79))
            private val strengths = primaries.solve(d65)
            fun linearSrgb(raw: Vector): Vector {
                val scene = sensor.solve(raw)
                val adapted = cone.solve(cone.project(scene).scaled(adaptation))
                return primaries.solve(adapted) / strengths
            }
        }
    }
}
