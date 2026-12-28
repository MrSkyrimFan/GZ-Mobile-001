package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.writeStagedImage
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs

/** Ordinary named storage, Android software renderer and staged original-size PNG.
 * The test supplies the document, a private content mapping and a memory destination.
 * There is no editor screen, picker, provider grant or process restart here.
 */
@RunWith(AndroidJUnit4::class)
class AndroidRegularRotatedEdgeCropTest {
    private val name = "Rotated edge"
    private var phase = "initial"
    private var cutoff = 0L

    private fun guard() {
        check(!Thread.currentThread().isInterrupted) { "Interrupted at $phase" }
        check(SystemClock.elapsedRealtime() < cutoff) { "Late at $phase" }
    }

    private fun recipe() = EditDocument(
        quarterTurns = 1, cropFrame = CropFrame(0f, 1f / 12f, 1f, 9f / 12f),
        horizontalUpright = .5f, verticalUpright = .75f, edgeLightening = 1f
    )

    // The gray sites have matched near-neighbors to keep tiny sampler rounding
    // from changing a code. The opposite rotation lands on different colors.
    private fun color(x: Int, y: Int): Int {
        val gray = when (12 * y + x) {
            1 -> 124
            2 -> 128
            3 -> 132
            14 -> 136
            15 -> 139
            16 -> 124
            17 -> 125
            27 -> 126
            28 -> 128
            29 -> 129
            39 -> 128
            40 -> 130
            41 -> 131
            else -> -1
        }
        if (gray >= 0) return Color.rgb(gray, gray, gray)
        return Color.rgb((89 * x + 23 * y + 11) % 176 + 8,
            (37 * y + 29 * x + 13) % 176 + 8, (41 * x + 73 * y + 29) % 176 + 8)
    }

    private fun original(): ByteArray {
        val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setHasAlpha(false)
            for (y in 0..7) for (x in 0..11) bitmap.setPixel(x, y, color(x, y))
            val encoded = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded))
            return encoded.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun key(text: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    private class Session(base: Context, private val home: File) : ContextWrapper(base), Closeable {
        private var active = true
        override fun getApplicationContext(): Context = this
        override fun getDataDir(): File = home.also { check(active) }
        override fun getFilesDir() = File(dataDir, "files")
        override fun getCacheDir() = File(dataDir, "cache")
        override fun close() { check(active); active = false }
    }

    // A pinned descriptor prevents substitution followed by inode reuse.
    // Null bytes identify a directory. Only enumerated children may exist.
    private class Custody(val root: File) : Closeable {
        private data class Pin(val fd: FileDescriptor, val bytes: ByteArray?)
        private val pins = linkedMapOf<File, Pin>()

        private fun same(a: StructStat, b: StructStat) =
            a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_mode == b.st_mode

        private fun verify(file: File, pin: Pin) {
            val stat = Os.lstat(file.path)
            check(same(stat, Os.fstat(pin.fd))) { "Replaced entry" }
            val bytes = pin.bytes
            if (bytes == null) {
                check(OsConstants.S_ISDIR(stat.st_mode))
            } else {
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
                check(stat.st_size == bytes.size.toLong())
                check(file.readBytes().contentEquals(bytes)) { "Changed bytes" }
            }
        }

        fun keep(file: File, bytes: ByteArray? = null) {
            check(file !in pins)
            check(file == root || requireNotNull(file.parentFile) in pins)
            val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK, 0)
            val pin = Pin(fd, bytes?.copyOf())
            pins[file] = pin
            verify(file, pin)
        }

        fun inventory() {
            for ((file, pin) in pins) {
                verify(file, pin)
                if (pin.bytes == null) {
                    val expected = pins.keys.filter { it.parentFile == file }.toSet()
                    check(requireNotNull(file.listFiles()).toSet() == expected) { "Unexpected inventory" }
                }
            }
        }

        fun retire(file: File, checkActive: () -> Unit) {
            checkActive()
            inventory()
            val pin = pins.getValue(file)
            check(pins.keys.none { it.parentFile == file })
            verify(file, pin)
            checkActive()
            Files.delete(file.toPath())
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            check(Os.fstat(pin.fd).st_nlink == 0L)
            pins.remove(file)
            Os.close(pin.fd)
        }

        override fun close() {
            var first: Throwable? = null
            for (pin in pins.values) try {
                Os.close(pin.fd)
            } catch (err: Throwable) {
                val prior = first
                if (prior == null) first = err else prior.addSuppressed(err)
            }
            first?.let { throw it }
        }
    }

    private fun bounded(file: File): ByteArray {
        val s = Os.lstat(file.path)
        check(OsConstants.S_ISREG(s.st_mode) && s.st_nlink == 1L)
        check(s.st_size in 1L..65_536L)
        return file.readBytes().also { check(it.size.toLong() == s.st_size) }
    }

    private fun raw(
        custody: Custody, project: NamedProjectRef, uri: Uri
    ): List<File> {
        val files = File(custody.root, "files")
        val projects = File(files, "gz-photo-projects-v2")
        val records = File(projects, "records")
        val ids = File(files, "named-project-identities")
        val photos = File(ids, "photo")
        val identity = File(photos, key(name) + ".id")
        val index = File(projects, "index.json")
        val marker = File(projects, "cutover")
        listOf(projects, records, ids, photos).forEach { custody.keep(it) }
        check(project.kind == ProjectKind.PHOTO && project.name == name)
        check(UUID.fromString(project.id).toString() == project.id)
        custody.keep(identity, project.id.toByteArray())
        custody.keep(marker, "gzphotoeditor.projects.v2\n".toByteArray())
        val indexBytes = bounded(index)
        custody.keep(index, indexBytes)
        val json = JSONObject(String(indexBytes, Charsets.UTF_8))
        check(json.toString() == String(indexBytes, Charsets.UTF_8))
        val rows = json.getJSONArray("rows")
        check(json.length() == 2 && json.getInt("version") == 1)
        check(rows.length() == 1)
        val row = rows.getJSONObject(0)
        check(row.length() == 6 && row.getBoolean("readable"))
        check(row.getString("id") == project.id && row.getString("name") == name)
        val generation = row.getString("generation")
        check(UUID.fromString(generation).toString() == generation)
        val record = File(records, "$generation.raw")
        val bytes = bounded(record)
        check(row.getLong("byteCount") == bytes.size.toLong())
        check(row.getString("version") == project.version && hash(bytes) == project.version)
        val text = String(bytes, Charsets.UTF_8)
        check(text == key(uri.toString()) + "\n" + EditDocumentCodec.encode(recipe()))
        val lines = text.lines().drop(1)
        for (literal in listOf("version=26", "edgeLightening.layout=25", "edgeLightening.amount=1.0",
            "rotation=1", "upright.horizontal=0.5", "upright.vertical=0.75",
            "crop.frame=0.0,0.083333336,1.0,0.75")) {
            check(lines.count { it == literal } == 1) { "Missing raw recipe field" }
        }
        custody.keep(record, bytes)
        custody.inventory()
        return listOf(index, record, identity, marker, records, projects, photos, ids)
    }

    // Decode only a non-interlaced Android RGBA8 PNG. Verify the checksum of
    // each chunk, the complete zlib stream and all filter rows independently.
    private fun rgba(png: ByteArray): ByteArray {
        check(png.size in 57..65_536)
        val b = ByteBuffer.wrap(png)
        check(b.long == 0x89504e470d0a1a0aUL.toLong())
        val compressed = ByteArrayOutputStream()
        var dataEnded = false
        var ended = false
        while (b.hasRemaining()) {
            guard()
            val start = b.position()
            val n = b.int
            check(n in 0..(b.remaining() - 8))
            val type = b.int
            val data = ByteArray(n)
            b.get(data)
            val crc = CRC32().apply { update(png, start + 4, n + 4) }
            check(crc.value.toInt() == b.int)
            if (start == 8) check(type == 0x49484452)
            if (compressed.size() != 0 && type != 0x49444154) dataEnded = true
            when (type) {
                0x49484452 -> {
                    check(start == 8 && n == 13)
                    check(data.contentEquals(byteArrayOf(0,0,0,8, 0,0,0,8, 8,6,0,0,0)))
                }
                0x49444154 -> {
                    check(!dataEnded)
                    compressed.write(data)
                }
                0x49454e44 -> {
                    check(n == 0 && !b.hasRemaining())
                    ended = true
                }
                else -> check((type and 0x20000000) != 0 && type != 0x74524e53)
            }
        }
        check(ended && compressed.size() > 0)
        val filtered = ByteArray(8 * 33 + 1)
        val inflater = Inflater()
        try {
            inflater.setInput(compressed.toByteArray())
            var count = 0
            while (!inflater.finished()) {
                guard()
                check(count < filtered.size)
                val n = inflater.inflate(filtered, count, filtered.size - count)
                check(n > 0 || inflater.finished())
                count += n
            }
            check(count == 264 && inflater.remaining == 0)
        } finally {
            inflater.end()
        }
        val out = ByteArray(256)
        for (y in 0..7) for (i in 0..31) {
            val j = y * 32 + i
            val left = if (i >= 4) out[j - 4].toInt() and 255 else 0
            val up = if (y > 0) out[j - 32].toInt() and 255 else 0
            val prior = if (y > 0 && i >= 4) out[j - 36].toInt() and 255 else 0
            val predicted = when (filtered[y * 33].toInt()) {
                0 -> 0
                1 -> left
                2 -> up
                3 -> (left + up) / 2
                4 -> {
                    val p = left + up - prior
                    val d = minOf(abs(p - left), abs(p - up), abs(p - prior))
                    if (d == abs(p - left)) left else if (d == abs(p - up)) up else prior
                }
                else -> error("Invalid PNG filter")
            }
            out[j] = (filtered[y * 33 + i + 1] + predicted).toByte()
        }
        return out
    }

    private fun pixels(read: (Int, Int, Int) -> Int) {
        // (0,1/12,1,9/12) rounds to [0,8) x [1,9) in the 8 x 12 turned canvas.
        // Inverse at an output center: d=(x+.5-4,y+1.5-6), q=1+(dx+dy)/32.
        // Before clockwise rotation the center is (6+dy/q,4-dx/q).
        // At (7,1) and (5,3), q=1. Source indices (2,0) and (4,2) both
        // hold 128. Linear sRGB gains 1.3821235753 and 1.0534979424 give
        // 4888 and 3726 on the 16384 grid. Re-encoding must be exact.
        fun gray(x: Int, y: Int, expected: Int) {
            for (c in 0..2) {
                val actual = read(x, y, c)
                check(actual == expected) { "RGB $x,$y component $c expected $expected actual $actual" }
            }
        }
        fun alpha(x: Int, y: Int, expected: Int) {
            val actual = read(x, y, 3)
            check(actual == expected) { "Alpha $x,$y expected $expected actual $actual" }
        }
        gray(7, 1, 149)
        gray(5, 3, 131)
        // Avoid the exact boundary at (0,4). Swapping the axis values loses
        // (0,5), omitting either axis admits (0,2), early crop loses (2,0).
        alpha(0, 0, 0)
        alpha(0, 2, 0)
        alpha(0, 5, 255)
        alpha(2, 0, 255)
        alpha(7, 1, 255)
        alpha(5, 3, 255)
    }

    private fun deliver(
        consumer: Session, custody: Custody, file: File, original: ByteArray, image: Uri,
        project: NamedProjectRef
    ) {
        phase = "named reopen"
        guard()
        custody.inventory()
        guard()
        val reopened = requireNotNull(ProjectStore.loadNamed(consumer, project))
        check(reopened.project == project)
        val selected = reopened.content
        check(selected.document == recipe() && selected.name == name)
        check(selected.linkedWork == null && selected.ordinaryOriginalProof == null)
        check(selected.image == image && selected.image == binding(file, hash(original)))
        custody.inventory()
        phase = "decode"
        guard()
        val source = bounded(file)
        check(source.contentEquals(original))
        val bitmap = ImagePipeline.decodeSource(ImageDecoder.createSource(ByteBuffer.wrap(source)),
            ImagePipeline.EXPORT_MAX_EDGE, ImagePipeline.MAX_EXPORT_PIXELS)
        try {
            check(bitmap.width == 12 && bitmap.height == 8)
            for (y in 0..7) for (x in 0..11) check(bitmap.getPixel(x, y) == color(x, y))
            phase = "render"
            guard()
            val full = ImagePipeline.renderWithStickers(bitmap, selected.document, null, ::guard)
            try {
                check(full.width == 8 && full.height == 8)
                pixels { x, y, c ->
                    val argb = full.getPixel(x, y)
                    (argb ushr intArrayOf(16, 8, 0, 24)[c]) and 255
                }
                phase = "stage"
                guard()
                val options = ExportSettings(format = ImageExportFormat.PNG,
                    background = ExportBackground.TRANSPARENT)
                val photo = ExportSizing.layout(full, options)
                try {
                    check(photo === full)
                    custody.inventory()
                    val sink = ByteArrayOutputStream()
                    var staged: ByteArray? = null
                    writeStagedImage(consumer.cacheDir, openDestination = {
                        guard()
                        check(staged == null && sink.size() == 0)
                        val current = requireNotNull(consumer.cacheDir.listFiles()).single()
                        check(current.name.startsWith("gz-image-") && current.name.endsWith(".tmp"))
                        staged = bounded(current)
                        sink
                    }, checkActive = ::guard) { stream ->
                        ImageExportWriter.write(photo, options, stream)
                    }
                    phase = "delivered bytes"
                    guard()
                    custody.inventory()
                    val delivered = sink.toByteArray()
                    check(delivered.contentEquals(requireNotNull(staged)))
                    val bytes = rgba(delivered)
                    pixels { x, y, c -> bytes[4 * (8 * y + x) + c].toInt() and 255 }
                    guard()
                } finally {
                    if (photo !== full && photo !== bitmap) photo.recycle()
                }
            } finally {
                if (full !== bitmap) full.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun binding(file: File, digest: String) = Uri.Builder()
        .scheme("content").authority("com.greenezone.gzphotoeditor.test.rotated")
        .appendPath(requireNotNull(file.parentFile).name).appendPath(digest).appendPath(file.name).build()

    @Test(timeout = 90_000L)
    fun namedRotatedEdgeSurvivesBothUprightAxes() {
        cutoff = SystemClock.elapsedRealtime() + 60_000L
        try {
            val base = InstrumentationRegistry.getInstrumentation().targetContext
            val root = Files.createTempDirectory(base.cacheDir.toPath(), "rotated-").toFile()
            Custody(root).use { owned ->
                owned.keep(root)
                val cache = File(root, "cache")
                val files = File(root, "files")
                val input = File(root, "original.png")
                check(files.mkdir())
                owned.keep(files)
                check(cache.mkdir())
                owned.keep(cache)
                val bytes = original()
                FileChannel.open(input.toPath(), StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW).use {
                    guard()
                    val source = ByteBuffer.wrap(bytes)
                    while (source.hasRemaining()) {
                        guard()
                        check(it.write(source) > 0)
                    }
                    it.force(true)
                }
                owned.keep(input, bytes)
                owned.inventory()
                val image = binding(input, hash(bytes))
                phase = "named save"
                guard()
                // Both calls are synchronous. End the only producer session
                // before constructing a consumer. No fallback owner or draft.
                val ref = Session(base, root).use { producer ->
                    val result = ProjectStore.saveNamed(producer, ProjectSaveIntent.Create(name), image, recipe())
                    check(result is ProjectSaveResult.Saved) { "Named save refused" }
                    result.project
                }
                phase = "raw named proof"
                guard()
                val order = raw(owned, ref, image)
                guard()
                Session(base, root).use { consumer ->
                    deliver(consumer, owned, input, bytes, image, ref)
                }
                phase = "retirement"
                guard()
                // Failure preserves all remaining files. Do not scan or retire
                // the surrounding cache. Drop references before their targets.
                for (file in order + listOf(files, cache, input, root)) {
                    owned.retire(file, ::guard)
                }
                guard()
            }
        } catch (failure: Throwable) {
            throw AssertionError("Rotated edge failed in $phase", failure)
        }
    }
}
