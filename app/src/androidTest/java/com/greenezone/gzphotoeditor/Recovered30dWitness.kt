package com.greenezone.gzphotoeditor

import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * Joined, registered-only reader. No pathname lookup, shared offset, descriptor
 * ownership transfer, live editor read, independent camera decode or retry.
 *
 * The host anchors its raw, pre-recovery generation and dirty C pointer first.
 * It independently observes the blank receiver, adopted C/history, owner and
 * frozen journal. The named pointer survives the clean and adopted manifests.
 * STAGED is an observation with the journal still PREPARING. The retained stage
 * must be detached and the target closed before these four descriptors are read.
 * checkActive must bind the current attempt, immutable host observations, guarded
 * join and original absolute deadline. Equality alone cannot attest provenance.
 */
internal object Recovered30dWitness {
    data class Pin(val id: Pair<Long, Long>, val size: Long, val sha256: String)

    data class Anchor(
        val attempt: String, val pid: Int, val generation: String,
        val savedDigest: String, val manifestDigest: String,
        val originalDigest: String, val profileDigest: String,
        val owner: String, val requestId: String,
        val original: Pin, val profile: Pin, val stage: Pin, val target: Pin
    )

    private const val ORIGINAL = "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f"
    private const val PROFILE = "2b620ac5dfed197f62436c0a28a40cb1879e232e3a89f0566e6d8b576a0a16a2"
    private const val WIDTH = 3504
    private const val HEIGHT = 2336
    private const val ROW = 1 + WIDTH * 6
    private const val BLOCK = 16 * 1024
    private const val LIMIT = 48L * 1024 * 1024
    private val hex = Regex("[0-9a-f]{64}")

    private fun sha() = MessageDigest.getInstance("SHA-256")
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun correspondence(expected: Anchor, seen: Anchor) {
        require(expected !== seen && expected == seen) { "Uncorroborated receiver observation" }
        val ids = listOf(seen.attempt, seen.generation, seen.owner, seen.requestId)
        require(ids.all { UUID.fromString(it).toString() == it } && ids.distinct().size == ids.size)
        require(seen.pid > 0 && seen.pid == android.os.Process.myPid()) { "Wrong process" }
        require(hex.matches(seen.manifestDigest))
        val pointer = "{\"gzNativeWork\":1,\"manifest\":\"" + seen.manifestDigest + "\"}"
        require(sha().digest(pointer.toByteArray(Charsets.US_ASCII)).hex() == seen.savedDigest) {
            "Incorrect dirty named generation pointer"
        }
        require(seen.originalDigest == ORIGINAL && seen.original.sha256 == ORIGINAL &&
            seen.original.size == 9_254_110L && seen.profileDigest == PROFILE &&
            seen.profile.sha256 == PROFILE && seen.profile.size == 206L) {
            "No independent reference for this original and profile"
        }
        val pins = listOf(seen.original, seen.profile, seen.stage, seen.target)
        require(pins.map { it.id }.distinct().size == 4) { "Shared delivery member" }
        require(seen.target.size in 87L..LIMIT && seen.target.size == seen.stage.size &&
            hex.matches(seen.stage.sha256) && seen.target.sha256 == seen.stage.sha256) {
            "Inconsistent retained delivery"
        }
    }

    private val sites = Declared30dExpectation.coordinates()

    private class Member(
        private val fd: FileDescriptor, private val pin: Pin, private val links: Long,
        private val guard: () -> Unit
    ) {
        private val initial = stat()
        private val digest = sha()
        private var position = 0L
        val remaining: Long get() = pin.size - position

        private fun stat(): StructStat {
            guard()
            val s = Os.fstat(fd)
            guard()
            require(OsConstants.S_ISREG(s.st_mode) && s.st_nlink == links &&
                s.st_size == pin.size && (s.st_dev to s.st_ino) == pin.id) {
                "Changed descriptor or link state"
            }
            return s
        }

        fun stable() {
            val s = stat()
            require(s.st_mtim.tv_sec == initial.st_mtim.tv_sec &&
                s.st_mtim.tv_nsec == initial.st_mtim.tv_nsec &&
                s.st_ctim.tv_sec == initial.st_ctim.tv_sec &&
                s.st_ctim.tv_nsec == initial.st_ctim.tv_nsec) { "File changed during read" }
        }

        fun read(bytes: ByteArray, size: Int) {
            require(size in 0..bytes.size && size.toLong() <= remaining)
            var used = 0
            while (used < size) {
                guard()
                val n = Os.pread(fd, bytes, used, size - used, position)
                guard()
                require(n in 1..(size - used)) { "Incomplete descriptor read" }
                digest.update(bytes, used, n)
                used += n
                position += n
            }
        }

        fun end() {
            guard()
            require(remaining == 0L && Os.pread(fd, ByteArray(1), 0, 1, position) == 0)
            guard()
            require(digest.digest().hex() == pin.sha256) { "Descriptor bytes differ" }
            stable()
        }
    }

    fun verify(
        anchor: Anchor, observed: Anchor, original: FileDescriptor, profile: FileDescriptor,
        stage: FileDescriptor, target: FileDescriptor, live: Declared30dExpectation.Binding,
        checkActive: () -> Unit
    ): List<Declared30dExpectation.Sample> {
        checkActive()
        correspondence(anchor, observed)
        require(live.attempt == observed.attempt && live.pid == observed.pid)
        fun matches(actual: Declared30dExpectation.Pin, held: Pin) =
            actual.id == held.id && actual.size == held.size && actual.sha256 == held.sha256
        require(matches(live.original, observed.original) && matches(live.profile, observed.profile))
        checkActive()
        val input = Member(original, anchor.original, 1L, checkActive)
        val calibration = Member(profile, anchor.profile, 1L, checkActive)
        val detached = Member(stage, anchor.stage, 0L, checkActive)
        val delivered = Member(target, anchor.target, 1L, checkActive)
        val buffer = ByteArray(BLOCK)
        for (member in listOf(input, calibration)) {
            while (member.remaining > 0) member.read(buffer, minOf(member.remaining, BLOCK.toLong()).toInt())
            member.end()
        }
        // Only read the delivered samples after both registered dependencies are verified.
        val readings = Reader(delivered, detached, checkActive).read()
        delivered.end()
        detached.end()
        require(readings.size == sites.size)
        for (member in listOf(input, calibration, detached, delivered)) member.stable()
        correspondence(anchor, observed)
        checkActive()
        return readings.mapIndexed { i, rgb ->
            checkActive()
            val (x, y) = sites[i]
            require(rgb.size == 3)
            Declared30dExpectation.Sample(x, y, Declared30dExpectation.Rgb(rgb[0], rgb[1], rgb[2]))
        }.also { checkActive() }
    }

    // The opaque RGB16 subset and decoder are adapted from e36c98fe.
    private const val IHDR = 0x49484452
    private const val SRGB = 0x73524742
    private const val GAMA = 0x67414d41
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454e44

    private inline fun <T> guardedClose(release: () -> Unit, body: () -> T): T {
        var primary: Throwable? = null
        try {
            return body()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                release()
            } catch (failure: Throwable) {
                val first = primary ?: throw failure
                if (first !== failure) first.addSuppressed(failure)
            }
        }
    }

    private class Reader(
        private val target: Member, private val stage: Member,
        private val active: () -> Unit
    ) {
        private val compare = ByteArray(BLOCK)
        private val word = ByteArray(4)
        private val payload = ByteArray(BLOCK)
        private val crc = CRC32()

        private fun exact(bytes: ByteArray, size: Int) {
            target.read(bytes, size)
            stage.read(compare, size)
            for (i in 0 until size) require(bytes[i] == compare[i]) { "Stage and target differ" }
            active()
        }

        private fun int32(): Int {
            exact(word, 4)
            return ((word[0].toInt() and 255) shl 24) or ((word[1].toInt() and 255) shl 16) or
                ((word[2].toInt() and 255) shl 8) or (word[3].toInt() and 255)
        }

        // Only one block is buffered. CRC covers the exact four type bytes and payload.
        private fun chunk(length: Int, type: Int) {
            require(length in 0..BLOCK)
            crc.reset()
            crc.update(type ushr 24)
            crc.update((type ushr 16) and 255)
            crc.update((type ushr 8) and 255)
            crc.update(type and 255)
            exact(payload, length)
            crc.update(payload, 0, length)
            require(int32() == crc.value.toInt()) { "PNG chunk CRC mismatch" }
        }

        private fun fixed(type: Int, bytes: ByteArray) {
            require(int32() == bytes.size && int32() == type) { "Unexpected PNG header or order" }
            chunk(bytes.size, type)
            require(bytes.indices.all { payload[it] == bytes[it] }) { "Wrong PNG dimensions, format or color" }
        }

        fun read(): List<List<Int>> {
            val magic = ByteArray(8)
            exact(magic, magic.size)
            require(magic.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
            fixed(IHDR, ByteBuffer.allocate(13).putInt(WIDTH).putInt(HEIGHT)
                .put(byteArrayOf(16, 2, 0, 0, 0)).array())
            fixed(SRGB, byteArrayOf(0))
            fixed(GAMA, ByteBuffer.allocate(4).putInt(45455).array())

            val rows = Rows()
            val z = Inflater()
            guardedClose({ z.end() }) {
                var previous = BLOCK
                var chunks = 0
                while (true) {
                    active()
                    val length = int32()
                    val type = int32()
                    if (type == IEND) {
                        require(length == 0 && chunks > 0) { "Missing image data or invalid end" }
                        chunk(0, type)
                        break
                    }
                    require(type == IDAT && length in 1..BLOCK && previous == BLOCK) {
                        "Unexpected PNG metadata or IDAT partition"
                    }
                    require(!z.finished() && z.needsInput()) { "Unexpected compressed suffix" }
                    chunk(length, type)
                    previous = length
                    chunks++
                    z.setInput(payload, 0, length)
                    rows.consume(z, active)
                    require(z.remaining == 0) { "Unused compressed data" }
                }
                require(z.finished() && !z.needsDictionary() && z.remaining == 0) {
                    "Incomplete PNG zlib stream"
                }
            }
            active()
            require(target.remaining == 0L && stage.remaining == 0L) { "Data after PNG end" }
            active()
            return rows.complete()
        }
    }

    private class Rows {
        private val bytes = ByteArray(ROW)
        private var used = 0
        private var y = 0
        private val samples = ArrayList<List<Int>>(sites.size)

        fun consume(z: Inflater, active: () -> Unit) {
            while (!z.finished()) {
                active()
                // Drain even when a full output row consumed the last input byte.
                val count = z.inflate(bytes, used, ROW - used)
                active()
                if (count == 0) {
                    require(!z.needsDictionary() && (z.finished() || z.needsInput())) {
                        "Invalid zlib dictionary or stalled stream"
                    }
                    break
                }
                require(y < HEIGHT) { "Inflated PNG exceeds native height" }
                used += count
                if (used == ROW) {
                    collect(bytes, y, samples)
                    y++
                    used = 0
                }
            }
        }

        fun complete(): List<List<Int>> {
            require(y == HEIGHT && used == 0 && samples.size == sites.size) { "Incomplete native rows" }
            return samples
        }
    }

    private fun collect(row: ByteArray, y: Int, samples: MutableList<List<Int>>) {
        require(row.size == ROW && row[0] == 0.toByte()) { "Unexpected native row filter" }
        fun code(at: Int): Int =
            ((row[at].toInt() and 255) shl 8) or (row[at + 1].toInt() and 255)
        for ((x, rowIndex) in sites) if (rowIndex == y) {
            val start = 1 + 6 * x
            samples.add(listOf(code(start), code(start + 2), code(start + 4)))
        }
    }

    // Contrasts never supply observations to verify(). Do not absorb guard failures.
    fun challenge(anchor: Anchor, observed: Anchor, checkActive: () -> Unit) {
        checkActive()
        correspondence(anchor, observed)
        fun reject(action: () -> Unit) {
            checkActive()
            val rejected = try {
                action()
                false
            } catch (_: IllegalArgumentException) {
                true
            }
            checkActive()
            check(rejected) { "Contrary witness admitted" }
        }
        fun wrong(id: String): String =
            UUID.fromString(id).let { UUID(it.mostSignificantBits, it.leastSignificantBits xor 1L).toString() }
        fun changed(hash: String) = (if (hash.first() == '0') "1" else "0") + hash.drop(1)
        val otherManifest = changed(observed.manifestDigest)
        val pointer = "{\"gzNativeWork\":1,\"manifest\":\"" + otherManifest + "\"}"
        val otherSaved = sha().digest(pointer.toByteArray(Charsets.US_ASCII)).hex()
        val drift = listOf(
            observed.copy(generation = wrong(observed.generation)),
            observed.copy(attempt = wrong(observed.attempt)),
            observed.copy(pid = observed.pid xor 1),
            observed.copy(owner = wrong(observed.owner)),
            observed.copy(requestId = wrong(observed.requestId)),
            observed.copy(manifestDigest = otherManifest, savedDigest = otherSaved),
            observed.copy(original = observed.profile, profile = observed.original),
            observed.copy(stage = observed.target, target = observed.stage),
            observed.copy(target = observed.target.copy(sha256 = changed(observed.target.sha256)))
        )
        for (other in drift) reject { correspondence(anchor, other) }
        val bad = observed.copy(originalDigest = changed(observed.originalDigest),
            original = observed.original.copy(sha256 = changed(observed.originalDigest)))
        reject { correspondence(bad, bad.copy()) }
        reject { correspondence(anchor, anchor) }
        checkActive()
    }
}
