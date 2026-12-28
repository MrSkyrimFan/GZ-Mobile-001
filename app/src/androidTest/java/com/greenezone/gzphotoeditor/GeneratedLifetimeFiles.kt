package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs

/** One synthetic document set. The caller owns both editor lifetimes, deadlines and workspace. */
internal class GeneratedLifetimeFiles(context: Context) {
    private companion object {
        const val MIB = 1_048_576L
        const val LIMIT = 88L * MIB
        const val LENGTH = 79_069_217L
        const val ROW = 1 + 4752 * 6
        const val JSON = """{"image_width":4752,"image_height":3168,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[1600,0,2352,0,1600,1584,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0025,0,0,0,0]}}"""
        const val JSON_SHA = "2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84"
        const val IDAT = 0x49444154
        const val END = 0x49454e44
    }

    private data class Key(val device: Long, val inode: Long)
    private data class Folder(val path: File, val key: Key, val made: Boolean)
    private data class Member(val file: File, val key: Key, val uri: Uri)
    private val app = context.applicationContext ?: context
    // FileProvider resolves paths against the application, independently of any scoped workspace.
    private val base = File(app.applicationInfo.dataDir, "files").canonicalFile.also {
        if (!it.exists()) check(app.filesDir.canonicalFile == it)
    }
    private val baseKey = directory(base)
    private val caches = listOf(context.cacheDir, app.cacheDir).map { it.canonicalFile }
        .distinct().associateWith { directory(it) }
    private val token = "generated-" + UUID.randomUUID().toString()
    private lateinit var focus: Folder
    private lateinit var panorama: Folder
    private lateinit var originals: Folder
    private lateinit var delivery: Folder
    private lateinit var raw: Member
    private lateinit var lens: Member
    private lateinit var png: Member
    val input: Uri get() = raw.uri
    val profile: Uri get() = lens.uri
    val output: Uri get() = png.uri
    private var delivered: ByteArray? = null
    private val phases = listOf("OPEN", "APPLY", "REDO", "SAVE", "REOPEN", "EXPORT", "VERIFY")
    private var next = -1
    private var blocked = false

    // No retry or destructive tail after a failed check, including a callback interruption.
    @Synchronized private fun guarded(block: () -> Unit) {
        check(!blocked)
        blocked = true
        block()
        blocked = false
    }

    private fun StructStat.key() = Key(st_dev, st_ino)

    private fun stat(file: File): StructStat? = try {
        Os.lstat(file.path)
    } catch (failure: ErrnoException) {
        if (failure.errno != OsConstants.ENOENT) throw failure
        null
    }

    private fun directory(file: File): Key {
        val info = checkNotNull(stat(file))
        check(OsConstants.S_ISDIR(info.st_mode) && file.canonicalFile == file)
        return info.key()
    }

    private fun regular(info: StructStat, size: Long): Key {
        check(OsConstants.S_ISREG(info.st_mode) && info.st_nlink == 1L && info.st_size == size)
        return info.key()
    }

    private fun pin(item: Member, size: Long) {
        check(regular(checkNotNull(stat(item.file)), size) == item.key)
    }

    private fun folder(parent: File, name: String, shared: Boolean, active: () -> Unit): Folder {
        val path = File(parent, name)
        val made = stat(path) == null
        check(shared || made)
        if (made) {
            active()
            Files.createDirectory(path.toPath())
        }
        return Folder(path, directory(path), made)
    }

    private fun noStage() {
        for ((path, key) in caches) {
            check(directory(path) == key)
            check(checkNotNull(path.list()).none { it.startsWith("gz-image-") && it.endsWith(".tmp") })
        }
    }

    private fun layout(folder: Folder, names: Set<String>) {
        check(directory(folder.path) == folder.key)
        check(checkNotNull(folder.path.list()).toSet() == names)
    }

    private fun roots() {
        check(directory(base) == baseKey)
        for (root in listOf(focus, panorama)) {
            check(directory(root.path) == root.key)
            if (root.made) layout(root, setOf(token))
        }
    }

    private fun inventory() {
        roots()
        layout(originals, setOf(raw.file.name, lens.file.name))
        layout(delivery, setOf(png.file.name))
        noStage()
    }

    // Runtime accounts for the currently mounted sensor. Reserve additional allocations only.
    // Fresh decode 53.57 MiB, two 1400 x 933 proxies 9.97, lookup .54 and optical rows <1.
    // Export reopens one additional sensor. The local stage and copy occupy disk concurrently.
    private fun budget(phase: String) {
        check(!Thread.currentThread().isInterrupted)
        val extra = when (phase) {
            "PREPARE" -> 11
            "OPEN", "REOPEN" -> 66
            "APPLY", "REDO" -> 12
            "SAVE" -> 4
            "EXPORT" -> 56
            "VERIFY" -> 1
            else -> error("Unknown lifetime boundary")
        }
        val runtime = Runtime.getRuntime()
        val free = runtime.freeMemory()
        val used = runtime.totalMemory() - free
        val remaining = runtime.maxMemory() - used
        // Variable Compose, journal, test and VM allocations. This is an admission margin,
        // never a promise of native heap, graphics memory, GC or global-reference capacity.
        check(used >= 0L && remaining >= (extra + 16) * MIB) {
            "Lifetime heap at $phase remainingMiB=${remaining / MIB}"
        }
        val outputs = if (phase == "VERIFY") 0L else LIMIT
        val inputBytes = if (phase == "PREPARE") 10L * MIB else 0L
        val reserve = 8L * MIB
        val shared = caches.values.any { it.device == baseKey.device }
        val bytes = StatFs(base.path).availableBytes
        check(bytes >= reserve + inputBytes + outputs * (if (shared) 2 else 1)) {
            "Lifetime storage at $phase availableMiB=${bytes / MIB}"
        }
        for ((cache, key) in caches) if (key.device != baseKey.device) {
            check(StatFs(cache.path).availableBytes >= reserve + outputs) { "Lifetime stage storage at $phase" }
        }
    }

    private fun create(
        parent: Folder, name: String, source: InputStream, size: Long, active: () -> Unit
    ): Member = source.use { bytes ->
        roots()
        check(directory(parent.path) == parent.key)
        val file = File(parent.path, name)
        val flags = OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW
        active()
        val fd = Os.open(file.path, flags, 384)
        var first: Throwable? = null
        val key = try {
            val created = regular(Os.fstat(fd), 0L)
            val buffer = ByteArray(65536)
            var count = 0L
            while (true) {
                active()
                val n = bytes.read(buffer)
                if (n < 0) break
                check(n > 0 && count + n <= size)
                var offset = 0
                while (offset < n) {
                    active()
                    val wrote = Os.write(fd, buffer, offset, n - offset)
                    check(wrote in 1..(n - offset))
                    offset += wrote
                }
                count += n
            }
            check(count == size)
            active()
            Os.fsync(fd)
            active()
            check(regular(Os.fstat(fd), size) == created)
            created
        } catch (failure: Throwable) {
            first = failure
            throw failure
        } finally {
            try {
                Os.close(fd)
            } catch (closing: Throwable) {
                val primary = first
                if (primary == null) throw closing
                primary.addSuppressed(closing)
            }
        }
        val isOutput = parent == delivery
        val authority = app.packageName + if (isOutput) ".panoramastitch" else ".focusstack"
        val providerPath = if (isOutput) "panoramas" else "focus-stacks"
        val uri = Uri.parse("content://$authority/$providerPath/$token/$name")
        check(uri.authority == authority && uri.pathSegments == listOf(providerPath, token, name))
        active()
        Member(file, key, uri).also { pin(it, size) }
    }

    fun prepare(active: () -> Unit) = guarded {
        check(next == -1)
        active()
        budget("PREPARE")
        noStage()
        check(directory(base) == baseKey)
        focus = folder(base, "regular-focus-v1", true, active)
        panorama = folder(base, "regular-panorama-v1", true, active)
        originals = folder(focus.path, token, false, active)
        delivery = folder(panorama.path, token, false, active)
        check(setOf(focus.key, panorama.key, originals.key, delivery.key).size == 4)
        layout(originals, emptySet())
        layout(delivery, emptySet())
        raw = create(originals, "generated.cr2", GeneratedSensorStream.pinned(active), 9_725_371L, active)
        lens = create(originals, "pinhole.json", JSON.byteInputStream(), 280L, active)
        png = create(delivery, "developed.png", ByteArrayInputStream(ByteArray(0)), 0L, active)
        check(setOf(raw.key, lens.key, png.key).size == 3 && setOf(input, profile, output).size == 3)
        check(png.file.canWrite())
        intact(active)
        // Match the non-truncating descriptor mode used by the protected camera writer.
        checkNotNull(app.contentResolver.openFileDescriptor(output, "rw")).use {
            check(regular(Os.fstat(it.fileDescriptor), 0L) == png.key)
        }
        pin(png, 0L)
        active()
        next = 0
    }

    fun admit(phase: String) = guarded {
        check(next in phases.indices && phase == phases[next]) { "Unexpected lifetime phase $phase" }
        inventory()
        pin(raw, 9_725_371L)
        pin(lens, 280L)
        pin(png, if (phase == "VERIFY") LENGTH else 0L)
        budget(phase)
        next++
    }

    private fun descriptor(
        member: Member, size: Long, active: () -> Unit, action: (FileDescriptor) -> Unit
    ) {
        active()
        pin(member, size)
        checkNotNull(app.contentResolver.openFileDescriptor(member.uri, "r")).use { descriptor ->
            val fd = descriptor.fileDescriptor
            check(regular(Os.fstat(fd), size) == member.key)
            check(Os.lseek(fd, 0L, OsConstants.SEEK_SET) == 0L)
            active()
            action(fd)
        }
        active()
    }

    private class Reader(
        private val fd: FileDescriptor, private var left: Long, private val active: () -> Unit
    ) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val four = ByteArray(4)

        fun take(bytes: ByteArray, length: Int = bytes.size) {
            check(length in 0..bytes.size && length <= left)
            var offset = 0
            while (offset < length) {
                active()
                val n = Os.read(fd, bytes, offset, length - offset)
                check(n in 1..(length - offset))
                digest.update(bytes, offset, n)
                offset += n
                left -= n
            }
            active()
        }

        fun word(crc: CRC32? = null): Int {
            take(four)
            crc?.update(four, 0, four.size)
            return ((four[0].toInt() and 255) shl 24) or ((four[1].toInt() and 255) shl 16) or
                ((four[2].toInt() and 255) shl 8) or (four[3].toInt() and 255)
        }

        fun rest() {
            val buffer = ByteArray(65536)
            while (left > 0) take(buffer, minOf(buffer.size.toLong(), left).toInt())
        }

        fun finish(): ByteArray {
            active()
            check(left == 0L && Os.read(fd, four, 0, 1) == 0)
            active()
            return digest.digest()
        }
    }

    private fun value(hex: String): ByteArray =
        ByteArray(32) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun confirm(
        item: Member, size: Long, digest: ByteArray?, active: () -> Unit, remove: Boolean = false
    ) {
        descriptor(item, size, active) { fd ->
            val reader = Reader(fd, size, active)
            reader.rest()
            val hash = reader.finish()
            if (digest == null) check(size == 0L) else check(hash.contentEquals(digest))
            check(regular(Os.fstat(fd), size) == item.key)
            pin(item, size)
            if (remove) {
                noStage()
                check(directory(base) == baseKey)
                if (item == png) {
                    roots()
                    layout(delivery, setOf(png.file.name))
                    layout(originals, setOf(raw.file.name, lens.file.name))
                } else {
                    check(directory(focus.path) == focus.key)
                    if (focus.made) layout(focus, setOf(token))
                    layout(originals, if (item == lens) setOf(raw.file.name, lens.file.name) else setOf(raw.file.name))
                }
                pin(item, size)
                active()
                Files.delete(item.file.toPath())
                check(Os.fstat(fd).st_nlink == 0L && stat(item.file) == null)
            }
        }
    }

    private fun sources(active: () -> Unit) {
        confirm(raw, 9_725_371L, value(GeneratedSensorStream.identity.sha256), active)
        confirm(lens, 280L, value(JSON_SHA), active)
    }

    private fun intact(active: () -> Unit) {
        inventory()
        sources(active)
        val hash = delivered
        if (hash == null && next >= phases.size - 1) {
            // The caller may check original custody after export, before decoding the result.
            // Only verifyDelivered can establish delivery and permit subsequent retirement.
            pin(png, LENGTH)
        } else confirm(png, if (hash == null) 0L else LENGTH, hash, active)
        inventory()
        active()
    }

    fun preserve(active: () -> Unit) = guarded {
        check(next in 0..phases.size)
        intact(active)
    }

    /** Called after the real destination has closed, never against the private staging file. */
    fun verifyDelivered(active: () -> Unit) = guarded {
        check(next == phases.size && delivered == null && LENGTH in 1L..LIMIT)
        inventory()
        sources(active)
        descriptor(png, LENGTH, active) { fd ->
            val reader = Reader(fd, LENGTH, active)
            val inflater = Inflater()
            var first: Throwable? = null
            try {
                stream(reader, inflater, active)
                val sha = reader.finish()
                check(regular(Os.fstat(fd), LENGTH) == png.key)
                pin(png, LENGTH)
                delivered = sha
            } catch (failure: Throwable) {
                first = failure
                throw failure
            } finally {
                try {
                    inflater.end()
                } catch (ending: Throwable) {
                    val primary = first
                    if (primary == null) throw ending
                    primary.addSuppressed(ending)
                }
            }
        }
        inventory()
        active()
    }

    private fun stream(reader: Reader, inflater: Inflater, active: () -> Unit) {
        check(reader.word() == 0x89504e47.toInt() && reader.word() == 0x0d0a1a0a)
        val data = ByteArray(16384)
        val row = ByteArray(ROW)
        val crc = CRC32()
        var chunks = 0
        var compressed = 0L
        var shortChunk = false
        var rows = 0
        var used = 0
        var seen = 0
        while (true) {
            active()
            val length = reader.word()
            check(length in 0..data.size)
            crc.reset()
            val type = reader.word(crc)
            reader.take(data, length)
            crc.update(data, 0, length)
            check(crc.value.toInt() == reader.word())
            when (chunks++) {
                0 -> check(type == 0x49484452 && length == 13 &&
                    data.copyOf(13).contentEquals(byteArrayOf(0, 0, 18, -112, 0, 0, 12, 96, 16, 2, 0, 0, 0)))
                1 -> check(type == 0x73524742 && length == 1 && data[0] == 0.toByte())
                2 -> check(type == 0x67414d41 && length == 4 &&
                    data.copyOf(4).contentEquals(byteArrayOf(0, 0, -79, -113)))
                else -> {
                    if (type == END) {
                        check(length == 0 && compressed > 0)
                        check(inflater.finished() && inflater.remaining == 0 && !inflater.needsDictionary())
                        check(rows == 3168 && used == 0 && rows * ROW == 90_329_184)
                        check(seen == points.size && points.size == 13)
                        active()
                        return
                    }
                    check(type == IDAT && length > 0 && !shortChunk)
                    check(!inflater.finished() && inflater.needsInput())
                    shortChunk = length < data.size
                    compressed += length
                    inflater.setInput(data, 0, length)
                    while (true) {
                        active()
                        val n = inflater.inflate(row, used, ROW - used)
                        check(!inflater.needsDictionary())
                        if (n > 0) {
                            check(rows < 3168)
                            used += n
                            if (used == ROW) {
                                check(row[0] == 0.toByte())
                                seen += samples(rows, row)
                                rows++
                                used = 0
                            }
                        }
                        if (inflater.finished()) {
                            check(inflater.remaining == 0)
                            break
                        }
                        if (inflater.needsInput()) break
                        check(n > 0)
                    }
                }
            }
        }
    }

    // Independent pre-output predictions for the contract lattice. x, y, R, G, B.
    private val points = arrayOf(
        intArrayOf(2352, 1584, 39733, 47784, 48253),
        intArrayOf(1543, 1584, 45160, 44946, 45205),
        intArrayOf(1544, 1584, 45584, 44335, 45243),
        intArrayOf(1545, 1584, 45699, 44388, 44712),
        intArrayOf(3158, 1584, 47032, 45355, 43856),
        intArrayOf(3159, 1584, 45036, 46845, 44330),
        intArrayOf(3160, 1584, 45248, 46594, 45884),
        intArrayOf(410, 322, 47639, 45779, 44123),
        intArrayOf(4319, 2857, 43094, 47081, 47998),
        intArrayOf(4383, 427, 42827, 43346, 45207),
        intArrayOf(274, 2792, 47735, 47601, 45788),
        intArrayOf(0, 0, 0, 0, 0),
        intArrayOf(4751, 3167, 0, 0, 0)
    )

    private fun samples(y: Int, row: ByteArray): Int {
        var hits = 0
        for (point in points) {
            if (point[1] != y) continue
            for (c in 0..2) {
                val index = 1 + 6 * point[0] + 2 * c
                val actual = ((row[index].toInt() and 255) shl 8) or (row[index + 1].toInt() and 255)
                check(abs(actual - point[2 + c]) <= 2) { "Generated sample x=${point[0]} y=$y channel=$c" }
            }
            hits++
        }
        return hits
    }

    private fun release(folder: Folder, active: () -> Unit) {
        check(directory(base) == baseKey && directory(folder.path) == folder.key)
        if (!folder.made) return
        if (folder == delivery) check(directory(panorama.path) == panorama.key)
        if (folder == originals) check(directory(focus.path) == focus.key)
        noStage()
        layout(folder, emptySet())
        active()
        Files.delete(folder.path.toPath())
        check(stat(folder.path) == null)
        active()
    }

    /** The host must have joined both owners and verified removal of dependent workspace roots.
     * Its callback rechecks continued cleanup eligibility, first failure and remaining time. */
    fun retire(active: () -> Unit) = guarded {
        active()
        check(next == phases.size)
        val sha = checkNotNull(delivered)
        inventory()
        sources(active)
        confirm(png, LENGTH, sha, active, remove = true)
        roots()
        release(delivery, active)
        release(panorama, active)
        noStage()
        check(directory(base) == baseKey && directory(focus.path) == focus.key)
        layout(originals, setOf(lens.file.name, raw.file.name))
        pin(raw, 9_725_371L)
        confirm(lens, 280L, value(JSON_SHA), active, remove = true)
        noStage()
        check(directory(base) == baseKey && directory(focus.path) == focus.key)
        layout(originals, setOf(raw.file.name))
        confirm(raw, 9_725_371L, value(GeneratedSensorStream.identity.sha256), active, remove = true)
        release(originals, active)
        release(focus, active)
        noStage()
        active()
        next = -2
    }
}
