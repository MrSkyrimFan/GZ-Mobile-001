package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularNamedOpen
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.xmlpull.v1.XmlPullParser
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrSizedDeliveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var deadline = 0L
    private val drainLimit get() = deadline + 30_000L
    private val failure = AtomicReference<Throwable?>()
    private val retirement = mutableListOf<() -> Unit>()
    private val verifyInputs = mutableListOf<() -> Unit>()

    private fun record(error: Throwable) {
        if (!failure.compareAndSet(null, error)) {
            val first = checkNotNull(failure.get())
            if (first !== error && first.suppressed.none { it === error }) first.addSuppressed(error)
        }
    }

    private fun attempt(action: () -> Unit) {
        try { action() } catch (error: Throwable) { record(error) }
    }

    private fun remaining(phase: String, cutoff: Long = deadline): Long {
        if (cutoff == deadline) failure.get()?.let { throw it }
        return (cutoff - SystemClock.elapsedRealtime()).also { check(it > 0) { "Late at $phase" } }
    }

    private fun <T> bounded(phase: String, cutoff: Long = deadline, action: suspend () -> T): T {
        try {
            val result = runBlocking { withTimeout(remaining(phase, cutoff)) { action() } }
            remaining(phase, cutoff)
            return result
        } catch (timeout: TimeoutCancellationException) {
            timeout.addSuppressed(AssertionError("Suspended at $phase"))
            throw timeout
        }
    }

    // Workspace, destination, master, reference, short plate, then the provider directory if we created it.
    // A retained file may still need all earlier acquisitions.
    private fun retire(permitted: Boolean) {
        var mayRelease = permitted
        for ((index, release) in retirement.asReversed().withIndex()) {
            if (!mayRelease) break
            mayRelease = false
            attempt {
                check(failure.get() == null)
                remaining("Start release $index", drainLimit)
                release()
                remaining("Finish release $index", drainLimit)
                mayRelease = true
            }
        }
        if (!mayRelease) record(AssertionError("Fit custody uncertain, retained dependencies"))
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }

    private fun key(file: File, directory: Boolean): Pair<Long, Long> {
        check(file.canonicalFile == file)
        val stat = Os.lstat(file.path)
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
        return stat.st_dev to stat.st_ino
    }

    // Retain only our exclusive input and output files. Existing byte and parent
    // checks still apply. Keeping the original inode live rules out path reuse.
    private val ownedHandles = mutableListOf<java.io.FileDescriptor>()

    private fun keep(file: File, expected: Pair<Long, Long>) {
        val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        ownedHandles.add(descriptor)
        val stat = Os.fstat(descriptor)
        check((stat.st_dev to stat.st_ino) == expected && key(file, false) == expected)
    }

    // Use the real provider for the two plates and their revised master. Create three exclusive names and never enumerate or sweep its folder.
    private fun revised(target: Context): NativeWorkState {
        val folder = File(target.filesDir.canonicalFile, "regular-hdr-v1")
        val created = Files.notExists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (created) Files.createDirectory(folder.toPath())
        val parent = key(folder, true)
        if (created) retirement += {
            check(key(folder, true) == parent)
            Files.delete(folder.toPath())
        }
        fun input(extension: String, bytes: ByteArray): Uri {
            remaining("Create $extension")
            check(key(folder, true) == parent)
            val file = File(folder, UUID.randomUUID().toString() + extension)
            Files.createFile(file.toPath())
            var acquired: Pair<Long, Long>? = null
            fun owned() = key(folder, true) == parent && key(file, false) == acquired
            fun unchanged() = owned() && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)
            retirement += {
                check(unchanged()) { "Input ownership changed" }
                remaining("Release checked HDR input", drainLimit)
                Files.delete(file.toPath())
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
            acquired = key(file, false)
            keep(file, checkNotNull(acquired))
            Files.write(file.toPath(), bytes, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            check(unchanged())
            verifyInputs += { check(unchanged()) { "HDR input changed" } }
            val uri = FileProvider.getUriForFile(target, target.packageName + ".hdrmerge", file)
            check(checkNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }.contentEquals(bytes))
            return uri
        }
        fun plate(dx: Int, dy: Int, stops: Double): RegularHdrDevelop.Bracket {
            val output = ByteArrayOutputStream()
            PrecisionPng16.writeLinearSrgb(64, 64, output, fillRow = { y, row ->
                for (x in 0 until 64) {
                    val u = x - dx
                    val v = y - dy
                    val hash = (u * 73 + v * 197 + u * v * 23) xor (u * 17 + v * 31)
                    val signal = if (u in 30..33 && v in 26..30) 1.25f else .14f + (hash and 127) * .004f
                    val red = if (stops < 0) signal * .5f else signal
                    row[3 * x] = red
                    row[3 * x + 1] = red * .85f
                    row[3 * x + 2] = red * .70f
                }
            })
            val bytes = output.toByteArray()
            val uri = input(".png", bytes)
            return RegularHdrDevelop.Bracket(uri.toString(), stops,
                bytes.inputStream().use { RegularHdrDevelop.openBracket(it, bytes.size.toLong()) })
        }
        val short = plate(3, -2, -1.0)
        val reference = plate(0, 0, 0.0)
        val initial = RegularHdrDevelop.prepare(listOf(short, reference), 1,
            RegularHdrMerge.MotionProtection.BALANCED,
            listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0))) { remaining("Align") }
        val strong = RegularHdrMerge.MotionProtection.STRONG
        val revised = RegularHdrDevelop.revise(initial.recipe, listOf(short.copy(stops = -.75), reference), strong)
        val master = ByteArrayOutputStream()
        RegularHdrSource.write(master, revised.recipe, revised.plan)
        val uri = input(".gzhdr", master.toByteArray())
        check(NativeWorkFiles(target).ownsHdrSourceUri(uri))
        val source = checkNotNull(target.contentResolver.openInputStream(uri)).use { RegularHdrSource.open(it) }
        check(source.recipe.inputs == revised.recipe.inputs && source.recipe.motionProtection == strong)
        check(source.recipe.referenceSha256 == initial.recipe.referenceSha256 &&
            source.recipe.motionReferenceSha256 == initial.recipe.referenceSha256)
        check(source.recipe.inputs.map { it.stops } == listOf(-.75, 0.0))
        check(source.recipe.crop == RegularHdrAlignment.Crop(0, 2, 61, 62))
        val id = UUID.randomUUID().toString()
        val clean = EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
        val photo = NativeRegularState(id, id, 0L, 1L, uri, clean, clean, clean, EditDocument(),
            EditHistory(), null, source.identity, RegularPrecisionFormat.HDR_FLOAT)
        return NativeWorkState(id, NativeWorkMode.REGULAR, photo, null, null)
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Fit fixture: $reason")
    }

    // Keep output outside the native HDR and native-work authorities. Never list the shared root.
    private inner class Destination(private val target: Context) {
        private val root = File(target.filesDir.canonicalFile, "regular-focus-v1")
        private val created = Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)
        private val parent: Pair<Long, Long>
        private val dir: File
        private val folder: Pair<Long, Long>
        private val file: File
        private val id: Pair<Long, Long>
        val uri: Uri
        private var known: ByteArray? = byteArrayOf(71, 90, 70)

        init {
            if (created) Files.createDirectory(root.toPath())
            parent = key(root, true)
            dir = Files.createTempDirectory(root.toPath(), "native-pq-").toFile()
            folder = key(dir, true)
            file = File(dir, "fit.png")
            Files.write(file.toPath(), checkNotNull(known), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            id = key(file, false)
            keep(file, id)
            uri = FileProvider.getUriForFile(target, target.packageName + ".focusstack", file)
            verify()
        }

        @Volatile var submitted = false
            private set

        fun transfer() {
            check(known != null)
            submitted = true
            known = null
        }

        fun accept(credited: Boolean) {
            check(known == null)
            val bytes = read()
            if (credited) proveCreditedFit(bytes) else proveFit(bytes)
            known = bytes
        }

        private fun read(): ByteArray {
            check(key(root, true) == parent && key(dir, true) == folder) { "Output directory replaced" }
            check(checkNotNull(dir.listFiles()).single() == file && key(file, false) == id) { "Output replaced" }
            val length = file.length()
            check(length in 1L..131_072L) { "Expected 1..131072 bytes, observed $length" }
            fun checked(input: FileInputStream): ByteArray {
                fun stat() {
                    val current = Os.fstat(input.fd)
                    check((current.st_dev to current.st_ino) == id && current.st_size == length) { "Descriptor changed" }
                    check(OsConstants.S_ISREG(current.st_mode) && current.st_nlink.toLong() == 1L)
                }
                stat()
                val bytes = ByteArray(length.toInt())
                DataInputStream(input).readFully(bytes)
                check(input.read() == -1) { "Output grew" }
                stat()
                return bytes
            }
            val descriptor = checkNotNull(target.contentResolver.openFileDescriptor(uri, "r"))
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { checked(it) }
            check(key(file, false) == id && file.inputStream().use { checked(it) }.contentEquals(bytes)) {
                "Provider and private output disagree"
            }
            check(key(file, false) == id && file.length() == length)
            return bytes
        }

        fun verify() {
            val expected = checkNotNull(known) { "Writer outcome unverified" }
            check(expected.contentEquals(read())) { "Output bytes changed" }
        }

        fun close() {
            verify()
            remaining("Release checked output", drainLimit)
            check(key(file, false) == id)
            Files.delete(file.toPath())
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            check(key(root, true) == parent && key(dir, true) == folder)
            Files.delete(dir.toPath())
            check(Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
            if (created) {
                check(key(root, true) == parent)
                Files.delete(root.toPath())
            }
        }
    }

    private val expectedCredit = "A & B"

    // Verify the only additional chunk in the original. Pass the untouched prefix and suffix
    // to the strict no-metadata reader so a second packet or any other extra chunk still fails.
    private fun proveCreditedFit(bytes: ByteArray) {
        val png = ByteBuffer.wrap(bytes)
        val color = 8 + 12 + 13
        val start = color + 12 + 4
        check(png.getInt(8) == 13 && png.getInt(color) == 4) { "Unexpected header or color size" }
        val length = png.getInt(start)
        val header = "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
        check(length in (header.size + 1)..16_384 && start + 12 + length < bytes.size) {
            "Missing or invalid credit size"
        }
        check(png.getInt(start + 4) == 0x69545874) { "Expected iTXt immediately after cICP" }
        val payload = start + 8
        val crc = CRC32().apply { update(bytes, start + 4, 4 + length) }
        check(png.getInt(payload + length) == crc.value.toInt()) { "Credit CRC mismatch" }
        check(bytes.copyOfRange(payload, payload + header.size).contentEquals(header)) {
            "Expected uncompressed Adobe XMP with empty language fields"
        }
        val packet = Charsets.UTF_8.newDecoder().decode(
            ByteBuffer.wrap(bytes, payload + header.size, length - header.size)
        ).toString()
        val begin = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
        val end = "<?xpacket end=\"w\"?>"
        check(packet.startsWith(begin) && packet.endsWith(end)) { "Invalid XMP packet framing" }
        val body = packet.substring(begin.length, packet.length - end.length).trim()
        check("<!" !in body && "<?" !in body) { "Unexpected XMP declaration" }
        val xml = android.util.Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(java.io.StringReader(body))
        }
        val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        val meta = "adobe:ns:meta/"
        val photoshop = "http://ns.adobe.com/photoshop/1.0/"
        fun enter(namespace: String, name: String, count: Int = 0) {
            check(xml.nextTag() == XmlPullParser.START_TAG)
            xml.require(XmlPullParser.START_TAG, namespace, name)
            check(xml.attributeCount == count) { "Unexpected attributes on $name" }
        }
        fun exit(namespace: String, name: String) {
            check(xml.nextTag() == XmlPullParser.END_TAG) { "Unexpected additional rights or XMP field" }
            xml.require(XmlPullParser.END_TAG, namespace, name)
        }
        enter(meta, "xmpmeta")
        enter(rdf, "RDF")
        enter(rdf, "Description", 1)
        check(xml.getAttributeValue(rdf, "about") == "") { "Wrong XMP resource" }
        enter(photoshop, "Credit")
        check(xml.nextText() == expectedCredit) { "Expected the exact decoded credit" }
        xml.require(XmlPullParser.END_TAG, photoshop, "Credit")
        exit(rdf, "Description")
        exit(rdf, "RDF")
        exit(meta, "xmpmeta")
        check(xml.next() == XmlPullParser.END_DOCUMENT) { "Trailing XMP content" }
        proveFit(bytes.copyOfRange(0, start) + bytes.copyOfRange(start + 12 + length, bytes.size))
    }

    // Independent PNG readback. No Android color conversion, app decoder or 8-bit proxy.
    private fun proveFit(bytes: ByteArray) {
        val packed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            check(png.readLong() == 0x89504e470d0a1a0aUL.toLong()) { "PNG signature" }
            while (true) {
                val size = png.readInt()
                check(size in 0..16_384) { "Chunk size $size" }
                val type = ByteArray(4).also(png::readFully)
                val name = type.toString(Charsets.US_ASCII)
                val data = ByteArray(size).also(png::readFully)
                val crc = CRC32().apply { update(type); update(data) }
                check(png.readInt() == crc.value.toInt()) { "CRC mismatch at chunk ${chunks.size}" }
                chunks += name
                when (name) {
                    "IHDR" -> {
                        val header = ByteBuffer.allocate(13).putInt(124).putInt(124)
                            .put(byteArrayOf(16, 6, 0, 0, 0)).array()
                        check(data.contentEquals(header)) { "Expected 124 x 124 RGBA16" }
                    }
                    "cICP" -> check(data.contentEquals(byteArrayOf(9, 16, 0, 1))) { "Expected full-range BT.2020 PQ" }
                    "IDAT" -> {
                        check(size > 0)
                        packed.write(data)
                    }
                    "IEND" -> {
                        check(size == 0 && png.read() == -1) { "Invalid PNG ending" }
                        break
                    }
                    else -> error("Unexpected chunk at index ${chunks.lastIndex}")
                }
            }
        }
        val count = chunks.size - 3
        check(count > 0 && chunks == listOf("IHDR", "cICP") + List(count) { "IDAT" } + "IEND") {
            "Expected cICP and consecutive IDAT"
        }
        val stride = 1 + 124 * 8
        val rows = ByteArray(124 * stride)
        val compressed = packed.toByteArray().inputStream()
        val inflater = Inflater()
        try {
            DataInputStream(InflaterInputStream(compressed, inflater)).use {
                it.readFully(rows)
                check(it.read() == -1) { "Extra raster data" }
                check(inflater.finished()) { "Incomplete zlib stream" }
                check(inflater.remaining == 0 && compressed.available() == 0) { "Trailing zlib data" }
            }
        } finally {
            inflater.end()
        }
        val pixels = ByteBuffer.wrap(rows)
        fun code(x: Int, y: Int, c: Int) =
            pixels.getShort(y * stride + 1 + x * 8 + 2 * c).toInt() and 65_535
        var clear = 0
        var solid = 0
        val codes = Array(3) { mutableSetOf<Int>() }
        repeat(124) { y ->
            check(rows[y * stride].toInt() == 0) { "Unexpected filter on row $y" }
            repeat(124) { x ->
                if (x == 0 || x == 123) {
                    repeat(4) { c ->
                        val value = code(x, y, c)
                        check(value == 0) { "Fit ($x,$y) channel $c expected 0 observed $value" }
                    }
                    clear++
                } else {
                    val a = code(x, y, 3)
                    check(a == 65_535) { "Fit ($x,$y) alpha expected 65535 observed $a" }
                    repeat(3) { c -> codes[c].add(code(x, y, c)) }
                    solid++
                }
            }
        }
        check(clear == 248 && solid == 15_128) { "Fit clear=$clear solid=$solid" }
        codes.forEachIndexed { c, seen ->
            check(seen.size > 256) { "Channel $c expected >256 codes observed ${seen.size}" }
        }
        // Linear-light interpolation before the D65 primary transform and ST 2084.
        // At (61,48), interpolating the encoded codes would give 32194,31626,30482.
        fun sample(x: Int, y: Int, vararg expected: Int) {
            expected.forEachIndexed { c, wanted ->
                val actual = code(x, y, c)
                check(abs(actual - wanted) <= 2) {
                    "Fit PQ ($x,$y) channel $c expected $wanted +/-2 observed $actual"
                }
            }
        }
        sample(1, 53, 32502, 31931, 30780)
        sample(60, 53, 30908, 30347, 29219)
        sample(61, 53, 33452, 32874, 31711)
        sample(64, 53, 34445, 33862, 32686)
        sample(85, 53, 29482, 28931, 27826)
        sample(122, 53, 32431, 31860, 30711)
        sample(61, 48, 32676, 32103, 30950)
    }

    private fun mismatch(label: String, expected: Any, actual: Any): String? =
        if (actual == expected) null else "$label expected=$expected actual=$actual"

    private fun misses(vararg errors: String?): String? =
        errors.filterNotNull().takeIf { it.isNotEmpty() }?.joinToString(", ")

    // The encoder opens its private scratch file before opening the destination. Its delete()
    // result is unchecked. Witness the file synchronously, before workspace teardown can hide it.
    private enum class StagePhase { EMPTY, REQUESTED, COPYING, CLOSED, UNCERTAIN }

    private inner class StageCustody(
        private val storage: Context,
        private val root: File,
        private val rootId: Pair<Long, Long>,
        private val cacheId: Pair<Long, Long>
    ) {
        private val cache = File(root, "cache")
        private var phase = StagePhase.EMPTY
        private var witnessed: Pair<File, Pair<Long, Long>>? = null

        private fun verifyScope(step: String) {
            check(storage.dataDir == root && key(root, true) == rootId) { "$step private root changed" }
            check(storage.cacheDir == cache && key(cache, true) == cacheId) { "$step private cache changed" }
        }

        @Synchronized
        fun observe(step: String, expected: StagePhase, next: StagePhase = expected) {
            val previous = phase
            phase = StagePhase.UNCERTAIN
            check(previous == expected) { "$step stage expected=$expected actual=$previous" }
            verifyScope(step)
            val files = checkNotNull(cache.listFiles()) { "$step private cache unreadable" }
            verifyScope(step)
            val stages = files.filter { it.name.startsWith("gz-image-") && it.name.endsWith(".tmp") }
            val count = if (next == StagePhase.COPYING) 1 else 0
            check(stages.size == count) { "$step stage count expected=$count actual=${stages.size}" }
            if (next == StagePhase.COPYING) {
                val file = stages.single()
                check(file.parentFile == cache)
                val id = key(file, false)
                val length = FileInputStream(file).use { stream ->
                    val stat = Os.fstat(stream.fd)
                    check((stat.st_dev to stat.st_ino) == id) { "$step stage descriptor changed" }
                    check(OsConstants.S_ISREG(stat.st_mode)) { "$step expected regular stage" }
                    check(stat.st_nlink.toLong() == 1L) { "$step stage links expected=1 actual=${stat.st_nlink}" }
                    check(stat.st_size > 0L) { "$step stage length expected>0 actual=${stat.st_size}" }
                    check(stream.read() >= 0) { "$step stage unreadable" }
                    stat.st_size
                }
                check(key(file, false) == id && file.length() == length) { "$step stage changed" }
                witnessed = file to id
            } else if (next == StagePhase.CLOSED) {
                val (file, id) = checkNotNull(witnessed) { "$step stage never observed" }
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "$step stage removal uncertain" }
                check(files.none { child ->
                    val stat = Os.lstat(child.path)
                    (stat.st_dev to stat.st_ino) == id
                }) { "$step stage still present under a different name" }
            }
            verifyScope(step)
            phase = next
        }

        fun settled(step: String, submitted: Boolean) =
            observe(step, if (submitted) StagePhase.CLOSED else StagePhase.EMPTY)
    }

    private enum class Surface { EDITOR, POPUP, COLUMN, FIXED }

    private class Reveal(val row: SemanticsNode, val surface: Surface) {
        private val parents = generateSequence(row.parent) { it.parent }.toList()
        private val popups = parents.filter { isPopup().matches(it) }
        private val dialogs = parents.filter { isDialog().matches(it) }
        private val scrolls = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
        private val panel = when (surface) {
            Surface.EDITOR -> null
            Surface.POPUP -> popups.single()
            Surface.COLUMN, Surface.FIXED -> dialogs.single()
        }
        private val scroll = when (surface) {
            Surface.COLUMN, Surface.POPUP -> scrolls.single()
            Surface.FIXED, Surface.EDITOR -> null
        }
        private val axis = scroll?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val root = checkNotNull(row.root) { "Lost $surface root" }
        val viewport = scroll?.boundsInRoot
        val offset = axis?.let { it.value() } ?: 0f
        private val maximum = axis?.let { it.maxValue() } ?: 0f
        val origin = row.positionInRoot
        val size = row.size
        private val clip = row.boundsInRoot
        private val bottom = origin.y + size.height
        private val right = origin.x + size.width
        val readyWidth = scroll?.size?.width ?: size.width
        val drawnWidth = viewport?.width ?: clip.width

        init {
            check(popups.size == (if (surface == Surface.POPUP) 1 else 0) &&
                dialogs.size == (if (surface == Surface.COLUMN || surface == Surface.FIXED) 1 else 0)) {
                "$surface popups=${popups.size} dialogs=${dialogs.size}"
            }
            if (scroll != null) {
                check(parents.indexOf(scroll) < parents.indexOf(checkNotNull(panel))) { "Wrong scroll owner" }
                check(!checkNotNull(axis).reverseScrolling && maximum.isFinite() && offset in 0f..maximum) {
                    "$surface unexpected range offset=$offset max=$maximum"
                }
            } else if (surface == Surface.FIXED) check(scrolls.isEmpty()) { "Expected fixed dialog control" }
            for (node in listOfNotNull(row, scroll, panel)) {
                check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) {
                    "$surface detached, unplaced or mismatched root"
                }
            }
            check(SemanticsProperties.Disabled !in row.config) { "Disabled $surface target" }
        }

        fun ownsPanel(node: SemanticsNode) = same(panel, node) && node.root === root &&
            node.layoutInfo.isAttached && node.layoutInfo.isPlaced

        private fun same(a: SemanticsNode?, b: SemanticsNode?) =
            if (a == null || b == null) a === b else a.id == b.id && a.layoutInfo === b.layoutInfo

        fun requirePanel(other: Reveal) {
            check(root === other.root && same(panel, other.panel)) { "Changed $surface owner" }
            if (scroll != null && other.scroll != null) check(same(scroll, other.scroll)) { "Changed scroller" }
        }

        fun requireRow(other: Reveal) {
            requirePanel(other)
            check(surface == other.surface && same(row, other.row)) { "Changed $surface target" }
        }

        fun request(): Float {
            val box = viewport ?: return 0f
            check(origin.x >= box.left && right <= box.right && size.height <= box.height) {
                "$surface cannot fit origin=$origin size=$size viewport=$box"
            }
            if (origin.y >= box.top && bottom <= box.bottom) return 0f
            val delta = (origin.y + size.height / 2f - box.center.y).coerceIn(-offset, maximum - offset)
            check(delta.isFinite() && delta != 0f) { "Clipped $surface without range at $offset/$maximum" }
            return delta
        }

        suspend fun move(delta: Float) {
            val move = checkNotNull(checkNotNull(scroll).config.getOrNull(SemanticsActions.ScrollByOffset))
            val consumed = move(Offset(0f, delta))
            check(consumed.x == 0f && consumed.y * delta > 0f && abs(consumed.y - delta) <= 0.5f) {
                "$surface requested=$delta consumed=$consumed"
            }
        }

        fun verify(first: Reveal, delta: Float) {
            requireRow(first)
            val travel = offset - first.offset
            val distance = first.origin.y - origin.y
            val progressed = if (delta == 0f) travel == 0f else travel * delta > 0f && abs(travel - delta) <= 0.5f
            check(size == first.size && viewport == first.viewport && maximum == first.maximum &&
                origin.x == first.origin.x && progressed && distance == travel) {
                "$surface requested=$delta travel=$travel moved=$distance origin=$origin size=$size viewport=$viewport"
            }
            check(size.width > 0 && size.height > 0 && clip.left == origin.x && clip.right == right &&
                clip.top == origin.y && clip.bottom == bottom && request() == 0f) {
                "$surface clipped origin=$origin size=$size clip=$clip viewport=$viewport"
            }
        }
    }

    // All snapshots are of this fresh synthetic workspace. Keep the handles open so even
    // a byte-for-byte replacement cannot be mistaken for a reused device/inode pair.
    private class FitPin(
        val descriptor: java.io.FileDescriptor,
        val id: Pair<Long, Long>,
        val directory: Boolean,
        var digest: String? = null
    )

    private inner class FitInventory {
        private val pins = linkedMapOf<File, FitPin>()
        private lateinit var root: File
        private lateinit var files: File
        private var records: Set<String>? = null
        private lateinit var activeManifest: File
        private var namedManifest: File? = null
        private var namedGeneration: File? = null

        private fun identity(file: File, pin: FitPin): Long {
            check(key(file, pin.directory) == pin.id) { "Fit entry replaced" }
            val stat = Os.fstat(pin.descriptor)
            check((stat.st_dev to stat.st_ino) == pin.id) { "Fit handle changed" }
            if (pin.directory) check(OsConstants.S_ISDIR(stat.st_mode))
            else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
            return stat.st_size
        }

        private fun hold(file: File, directory: Boolean): FitPin {
            if (file != root) {
                val parent = checkNotNull(file.parentFile)
                val owner = pins.getValue(parent)
                check(owner.directory)
                identity(parent, owner)
            }
            val pin = pins.getOrPut(file) {
                val id = key(file, directory)
                val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
                FitPin(Os.open(file.path, flags, 0), id, directory)
            }
            check(pin.directory == directory)
            identity(file, pin)
            return pin
        }

        private fun folder(file: File): File = file.also { hold(it, true) }

        private fun content(file: File, limit: Long = NativeWorkFiles.MAX_INDEX_BYTES): ByteArray {
            val pin = hold(file, false)
            val size = identity(file, pin)
            check(size in 1L..limit) { "Invalid Fit entry length" }
            val bytes = ByteArray(size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val read = Os.pread(pin.descriptor, bytes, offset, bytes.size - offset, offset.toLong())
                check(read > 0) { "Short Fit entry" }
                offset += read
            }
            check(identity(file, pin) == size)
            val hash = NativeWorkFiles.digest(bytes)
            if (pin.digest == null) pin.digest = hash
            check(hash == pin.digest) { "Fit entry bytes changed" }
            return bytes
        }

        private fun json(file: File) = org.json.JSONObject(String(content(file), Charsets.UTF_8))

        fun verify(picker: File? = null) {
            for ((file, pin) in pins) {
                if (pin.directory) {
                    identity(file, pin)
                    val expected = pins.keys.filterTo(mutableSetOf()) { it.parentFile == file }
                    if (picker != null && picker.parentFile == file) expected.add(picker)
                    val actual = checkNotNull(file.listFiles())
                    check(actual.size == expected.size && actual.toSet() == expected) {
                        "Unexpected Fit inventory expected=${expected.size} actual=${actual.size}"
                    }
                    identity(file, pin)
                } else {
                    checkNotNull(pin.digest)
                    content(file, NativeWorkFiles.MAX_REGULAR_BYTES)
                }
            }
        }

        fun fresh(directory: File, storage: Context, acquired: Pair<Long, Long>) {
            root = directory
            check(key(root, true) == acquired)
            folder(root)
            files = folder(storage.filesDir)
            folder(storage.cacheDir)
            verify()
        }

        fun recovered() {
            folder(File(files, "gz_pro_projects"))
            verify()
        }

        private fun manifest(sha: String, state: NativeWorkState): File {
            check(NativeWorkFiles.validSha(sha))
            val native = folder(File(files, "native-work-v1"))
            val dir = folder(File(native, "manifests"))
            val path = File(dir, "$sha.json")
            check(path !in pins) { "Reused Fit manifest" }
            val body = json(path)
            check(pins.getValue(path).digest == sha && body.getString("id") == state.id)
            val regular = body.getJSONObject("regular")
            check(regular.getString("owner") == checkNotNull(state.regular).ownerId)
            val refs = body.getJSONArray("records")
            val keys = setOf(regular.getJSONObject("document").getString("sha"),
                regular.getJSONObject("reset").getString("sha"))
            check(keys.size == 2 && refs.length() == 2 && keys == setOf(refs.getString(0), refs.getString(1)))
            check(body.getJSONArray("derivatives").length() == 0)
            if (records == null) records = keys
            check(records == keys) { "Fit records not shared" }
            val store = folder(File(native, "records"))
            for (hash in keys) {
                check(NativeWorkFiles.validSha(hash))
                val file = File(store, "$hash.raw")
                content(file, NativeWorkFiles.MAX_REGULAR_BYTES)
                check(pins.getValue(file).digest == hash)
            }
            return path
        }

        fun named(open: NativeRegularNamedOpen, source: NativeWorkState) {
            val ref = open.named
            check(ref.name == "Fit credit master" && UUID.fromString(ref.id).toString() == ref.id)
            val project = folder(File(files, "gz-photo-projects-v2"))
            check(content(File(project, "cutover")).contentEquals("gzphotoeditor.projects.v2\n".toByteArray()))
            val index = json(File(project, "index.json"))
            val rows = index.getJSONArray("rows")
            check(index.getInt("version") == 1 && rows.length() == 1)
            val row = rows.getJSONObject(0)
            check(row.getString("name") == ref.name && row.getString("id") == ref.id &&
                row.getString("version") == ref.version && row.getBoolean("readable") && row.getLong("byteCount") == 96L)
            val generation = row.getString("generation")
            check(UUID.fromString(generation).toString() == generation)
            val path = File(folder(File(project, "records")), "$generation.raw")
            val expected = "{\"gzNativeWork\":1,\"manifest\":\"${open.manifest.sha}\"}".toByteArray()
            check(expected.size == 96 && content(path).contentEquals(expected) && pins.getValue(path).digest == ref.version)
            val identities = folder(File(files, "named-project-identities"))
            val photo = folder(File(identities, "photo"))
            check(content(File(photo, "Rml0IGNyZWRpdCBtYXN0ZXI.id")).contentEquals(ref.id.toByteArray()))
            namedGeneration = path
            namedManifest = manifest(open.manifest.sha, source)
            verify()
        }

        fun active(sha: String, state: NativeWorkState, catalog: NativeWorkCatalog) {
            activeManifest = manifest(sha, state)
            val body = json(File(files, "native-work-v1/catalog.json"))
            check(body.getLong("revision") == catalog.revision && body.getJSONArray("drafts").length() == 0)
            val active = body.getJSONObject("active")
            check(active.getString("id") == state.id && active.getString("manifest") == sha)
            verify()
        }

        fun picking() {
            val directory = folder(File(files, "pending-exports"))
            val picker = File(directory, "PHOTO.json")
            key(picker, false)
            verify(picker)
        }

        // Stop at any prefix without stranding a live reference. In particular the
        // active manifest can refer to the named project. Its cutover marker requires
        // an index, the index selects a generation, and both manifests share records.
        private fun releaseOrder(): List<File> {
            val native = File(files, "native-work-v1")
            val project = File(files, "gz-photo-projects-v2")
            val identities = File(files, "named-project-identities")
            val order = mutableListOf(File(native, "catalog.json"), activeManifest)
            val named = namedManifest
            if (named != null) {
                order.add(File(project, "cutover"))
                order.add(File(project, "index.json"))
                order.add(checkNotNull(namedGeneration))
                order.add(named)
                order.add(File(identities, "photo/Rml0IGNyZWRpdCBtYXN0ZXI.id"))
                order.add(File(identities, "photo"))
                order.add(identities)
                order.add(File(project, "records"))
                order.add(project)
            }
            val store = File(native, "records")
            for (hash in checkNotNull(records)) order.add(File(store, "$hash.raw"))
            order.add(File(native, "manifests"))
            order.add(store)
            order.add(native)
            order.add(File(files, "pending-exports"))
            order.add(File(files, "gz_pro_projects"))
            order.add(files)
            order.add(File(root, "cache"))
            order.add(root)
            check(order.size == pins.size && order.toSet() == pins.keys) { "Incomplete Fit retirement plan" }
            return order
        }

        fun release() {
            verify()
            for (file in releaseOrder()) {
                val pin = pins.getValue(file)
                check(failure.get() == null)
                if (pin.directory) check(checkNotNull(file.list()).isEmpty())
                else content(file, NativeWorkFiles.MAX_REGULAR_BYTES)
                if (file != root) {
                    val parent = checkNotNull(file.parentFile)
                    identity(parent, pins.getValue(parent))
                }
                identity(file, pin)
                remaining("Release verified Fit entry", drainLimit)
                Files.delete(file.toPath())
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                if (!pin.directory) check(Os.fstat(pin.descriptor).st_nlink.toLong() == 0L)
            }
            check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        }

        fun closePins() {
            for (pin in pins.values) attempt { Os.close(pin.descriptor) }
            pins.clear()
        }
    }

    private inner class Host(val storage: Context, private val stage: StageCustody, val inventory: FitInventory) {
        val store = NativeWorkStore(storage)
        var namedOpen: NativeRegularNamedOpen? = null
            private set
        private var namedProof: (suspend () -> NativeWorkState)? = null

        // Prepare a real named native master before starting the editor. Use its decoded
        // work, with fresh owner IDs, as the sole active root in this private workspace.
        fun namedMaster(source: NativeWorkState): NativeWorkState = bounded("Name Fit master") {
            val photo = checkNotNull(source.regular)
            val name = "Fit credit master"
            check(store.recover().ok() == NativeWorkCatalog())
            inventory.recovered()
            check(checkNotNull(ProjectStore.listMetadata(storage)).isEmpty())
            val prepared = store.prepare(source).ok()
            val identity = try {
                remaining("Save Fit master")
                val saved = store.saveNamed(ProjectSaveIntent.Create(name), prepared)
                check(saved is ProjectSaveResult.Saved) { "Named Fit save failed" }
                saved.project to prepared.manifest
            } catch (error: Throwable) {
                record(error)
                throw error
            } finally {
                try { withContext(NonCancellable) { store.release(prepared) } }
                catch (error: Throwable) { record(error) }
            }
            remaining("Load Fit master")
            val (ref, originalManifest) = identity
            inventory.named(NativeRegularNamedOpen(ref, originalManifest), source)
            val named = checkNotNull(ProjectStore.loadNamed(storage, ref))
            val manifest = checkNotNull(named.content.linkedWork)
            check(named.project == ref) { "Changed project reference" }
            check(ref.name == name) { "Changed project name" }
            check(manifest == originalManifest) { "Changed named manifest" }
            check(named.content.image == photo.uri) { "Changed named source" }
            check(named.content.document == photo.document) { "Changed named grade" }
            val metadata = checkNotNull(ProjectStore.listMetadata(storage)).single()
            check(metadata.readable) { "Named record unreadable" }
            check(metadata.project == ref) { "Named index targets another record" }
            check(metadata.byteCount > 0) { "Named record empty" }
            namedOpen = NativeRegularNamedOpen(ref, manifest)
            namedProof = {
                check(checkNotNull(ProjectStore.listMetadata(storage)).single() == metadata) { "Named index changed" }
                check(ProjectStore.loadNamed(storage, ref) == named) { "Named master changed" }
                val work = store.loadNamed(manifest, ref).ok()
                val opened = checkNotNull(work.regular)
                check(work.id != source.id) { "Named root not rotated" }
                check(opened.ownerId != photo.ownerId) { "Named owner not rotated" }
                check(work.id != opened.ownerId) { "Named root reused as owner" }
                check(work == source.copy(id = work.id, regular = photo.copy(ownerId = opened.ownerId,
                    savedRef = ref))) { "Named Fit source, history or grade changed" }
                work
            }
            checkNotNull(namedProof).invoke()
        }

        suspend fun verifyNamed(active: NativeWorkState) {
            val proof = namedProof ?: return
            val fresh = proof()
            val photo = checkNotNull(active.regular)
            check(checkNotNull(namedOpen).named == photo.savedRef) { "Active Fit is no longer named" }
            check(fresh == active.copy(id = fresh.id, regular = photo.copy(
                ownerId = checkNotNull(fresh.regular).ownerId))) { "Named and active Fit copies differ" }
        }

        private val acknowledged = AtomicReference<Long?>()
        private val restored = CopyOnWriteArrayList<String>()
        private val stages = listOf(
            "Store recovery started", "Store recovered", "Active record load started", "Active record loaded",
            "Photo preparation started", "Original open started", "Source decode and identity check started",
            "Source decoded and verified", "Neutral preview started", "Neutral preview ready",
            "Edited preview started", "Edited preview ready", "Photo prepared", "Work installed", "Editor marked ready"
        )
        private val pickers = RegularDngPickers()
        private val journal = PendingExportJournal(storage.filesDir)
        private val events = CopyOnWriteArrayList<Pair<String, PendingExport?>>()
        private var expected = emptyList<Pair<String, PendingExport?>>()

        private fun observeExport(label: String) {
            try {
                if (label == "Completion acknowledged") {
                    check(acknowledged.compareAndSet(null, SystemClock.elapsedRealtime())) {
                        "Duplicate sized acknowledgment"
                    }
                }
                when (label) {
                    "Stage complete; opening destination" ->
                        stage.observe("Before copy", StagePhase.REQUESTED, StagePhase.COPYING)
                    "Destination write closed" ->
                        stage.observe("After copy", StagePhase.COPYING, StagePhase.CLOSED)
                }
                events.add(label to journal.read(ExportWorkspace.PHOTO))
            } catch (error: Throwable) {
                record(error)
            }
        }

        private val parent = SupervisorJob()
        private val dispatcher = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, e -> record(e) }
        private val engine = Recomposer(dispatcher)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        var drained = false
            private set

        fun mount(activity: ComponentActivity) {
            remaining("Install display host")
            runner = CoroutineScope(dispatcher).launch(start = CoroutineStart.UNDISPATCHED) {
                engine.runRecomposeAndApplyChanges()
            }
            val scoped = object : ContextWrapper(activity) {
                override fun getApplicationContext(): Context = storage
                override fun getDataDir(): File = storage.dataDir
                override fun getFilesDir(): File = storage.filesDir
                override fun getCacheDir(): File = storage.cacheDir
                override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
            }
            view = ComposeView(activity)
            view.setParentCompositionContext(engine)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalContext provides scoped, LocalActivityResultRegistryOwner provides pickers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true, onNativeRestoreStage = { restored.add(it) },
                            onNativeExportStage = ::observeExport)
                    }
                }
            }
        }

        private fun healthy(phase: String) {
            remaining(phase)
            val state = engine.currentState.value
            val reason = misses(mismatch("parent active", true, parent.isActive),
                mismatch("runner active", true, runner.isActive),
                if (state == Recomposer.State.Idle || state == Recomposer.State.PendingWork) null
                else "recomposer expected=Idle/PendingWork actual=$state")
            check(reason == null) { "$phase $reason" }
        }

        fun frames(phase: String, idle: Boolean = true, cutoff: Long = deadline) {
            var first: Long? = null
            var latest: Long? = null
            var duplicates = 0L
            var step = "entry"
            fun guard() {
                failure.get()?.let { throw it }
                remaining("$phase $step", cutoff)
            }
            try {
                guard()
                healthy(phase)
                step = "frame delivery"
                bounded("$phase frame delivery", cutoff) {
                    withContext(AndroidUiDispatcher.Main) {
                        Snapshot.sendApplyNotifications()
                        guard()
                        val start = withFrameNanos { it }
                        first = start
                        latest = start
                        while (true) {
                            guard()
                            val next = withFrameNanos { it }
                            latest = next
                            if (next == start) duplicates++
                            guard()
                            check(next >= start) { "Frame time regressed at $phase" }
                            if (next > start) break
                            // The same vsync can be delivered again. Relinquish the UI thread
                            // without replaying an action or starting a new timeout.
                            step = "duplicate pause"
                            kotlinx.coroutines.delay(minOf(16L, remaining("$phase duplicate pause", cutoff)))
                            step = "frame delivery"
                        }
                    }
                }
                if (idle) {
                    step = "private idle"
                    guard()
                    bounded("$phase private idle", cutoff) { engine.awaitIdle() }
                }
                step = "return"
                healthy(phase)
                guard()
            } catch (error: Throwable) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                val left = cutoff - SystemClock.elapsedRealtime()
                error.addSuppressed(AssertionError("$phase at $step firstNs=$first latestNs=$latest " +
                    "duplicates=$duplicates leftMs=$left"))
                throw error
            }
        }

        private fun await(phase: String, sample: () -> String?) {
            var first: String? = null
            var last = "no sample"
            var count = 0
            var step = "start"
            fun note() = AssertionError("$phase at $step samples=$count first=${first ?: "none"} last=$last")
            try {
                compose.waitUntil(remaining(phase)) {
                    step = "frames"
                    frames(phase, idle = false)
                    step = "sample"
                    val unmet = sample()
                    count++
                    first = first ?: unmet
                    last = unmet ?: "matched"
                    step = "return"
                    healthy(phase)
                    unmet == null
                }
                healthy(phase)
            } catch (timeout: ComposeTimeoutException) {
                timeout.addSuppressed(note())
                throw timeout
            } catch (error: Throwable) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                error.addSuppressed(note())
                throw error
            }
        }

        private fun available(phase: String, match: SemanticsMatcher,
                              action: Boolean = true): SemanticsNodeInteraction {
            val node = compose.onNode(match)
            fun sample(): String? {
                val all = compose.onAllNodes(match).fetchSemanticsNodes()
                val found = all.singleOrNull() ?: return mismatch("matches", 1, all.size)
                val enabled = SemanticsProperties.Disabled !in found.config
                val clip = found.boundsInRoot
                val size = found.size
                return misses(if (action) mismatch("enabled", true, enabled) else null,
                    if (size.width > 0) null else "width expected>0 actual=${size.width}",
                    if (size.height > 0) null else "height expected>0 actual=${size.height}",
                    if (clip.width + 1f >= size.width) null
                    else "visible width expected=${size.width} actual=${clip.width}",
                    if (clip.height + 1f >= size.height) null
                    else "visible height expected=${size.height} actual=${clip.height}")
            }
            await("Visible $phase") { sample() }
            node.assertIsDisplayed()
            if (action) node.assertIsEnabled()
            remaining("Ready $phase")
            return node
        }

        // Only the dropdowns and the resize dialog's body own a vertical scroll. Keep the
        // fixed buttons outside that contract and bind each popup to a separate visit.
        private fun reveal(
            phase: String, match: SemanticsMatcher, surface: Surface, anchor: Reveal? = null,
            control: (SemanticsNode) -> Unit = {}
        ): Pair<Reveal, SemanticsNodeInteraction> {
            var base: Reveal? = null
            await("Locate $phase") {
                val rows = compose.onAllNodes(match).fetchSemanticsNodes()
                val row = rows.singleOrNull()
                when {
                    row == null -> mismatch("matches", 1, rows.size)
                    SemanticsProperties.Disabled in row.config -> "enabled expected=true actual=false"
                    else -> {
                        val now = Reveal(row, surface)
                        anchor?.let { now.requirePanel(it) }
                        base?.let { now.requireRow(it) }
                        base = now
                        // Wait for the popup's entrance scale to reach the measured menu width.
                        misses(if (now.size.width > 0 && now.size.height > 0) null else "empty size=${now.size}",
                            mismatch("viewport width", now.readyWidth.toFloat(), now.drawnWidth))
                    }
                }
            }
            val first = checkNotNull(base)
            if (surface == Surface.POPUP) {
                check(first.ownsPanel(compose.onNode(isPopup()).fetchSemanticsNode())) { "$phase popup changed" }
            }
            val delta = bounded("Reveal $phase offset=${first.offset} origin=${first.origin} viewport=${first.viewport}") {
                withContext(AndroidUiDispatcher.Main) {
                    healthy("Inspect $phase")
                    val rows = first.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                        .filter { match.matches(it) }
                    check(rows.size == 1) { "$phase expected=1 actual=${rows.size}" }
                    val before = Reveal(rows.single(), surface)
                    before.requireRow(first)
                    control(before.row)
                    check(before.offset == first.offset && before.origin == first.origin &&
                        before.viewport == first.viewport && before.size == first.size) { "$phase moved before reveal" }
                    val request = before.request()
                    if (request != 0f) {
                        healthy("Scroll $phase")
                        before.move(request)
                        healthy("Scrolled $phase")
                    }
                    request
                }
            }
            frames("Revealed $phase")
            val exact = SemanticsMatcher("Revealed $phase") { node ->
                if (!match.matches(node)) false else {
                    Reveal(node, surface).verify(first, delta)
                    control(node)
                    healthy("Measured $phase")
                    true
                }
            }
            val node = compose.onNode(exact)
            node.assertIsDisplayed().assertIsEnabled()
            val problem = layout("Ready $phase")
            check(problem == null) { "$phase $problem" }
            healthy("Ready $phase")
            return first to node
        }

        private fun tap(
            tag: String, surface: Surface, anchor: Reveal? = null, label: String? = null
        ): Reveal {
            val popupChoice = surface == Surface.POPUP && anchor != null
            if (popupChoice) {
                val dialog = compose.onNode(isDialog()).fetchSemanticsNode()
                check(checkNotNull(anchor).ownsPanel(dialog)) { "$tag changed dialog" }
            }
            val expected = if (popupChoice) null else anchor
            val (first, node) = reveal(tag, hasTestTag(tag), surface, expected) { row ->
                if (anchor != null && surface == Surface.POPUP) {
                    check(row.root !== anchor.root && anchor.row.layoutInfo.isAttached &&
                        anchor.row.layoutInfo.isPlaced) { "$tag lost popup opener" }
                }
                val config = row.config
                check(config.getOrNull(SemanticsActions.OnClick)?.action != null) { "$tag missing click" }
                if (label != null) check(config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label) {
                    "$tag unexpected label"
                }
            }
            healthy("Touch $tag")
            node.performTouchInput {
                healthy("Inject $tag")
                click(center)
            }
            healthy("Injected $tag")
            frames("Touched $tag")
            return first
        }

        private fun closed(tag: String) {
            await("Dismiss $tag") {
                val popups = compose.onAllNodes(isPopup()).fetchSemanticsNodes().size
                val choices = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
                misses(mismatch("popups", 0, popups), mismatch("choices", 0, choices))
            }
        }

        private fun choose(
            tag: String, choice: String, label: String, title: String, dialog: Reveal? = null
        ): Reveal {
            closed(choice)
            val opener = tap(tag, Surface.COLUMN, dialog)
            tap(choice, Surface.POPUP, opener, label)
            closed(choice)
            val returned = compose.onNode(hasTestTag(tag)).fetchSemanticsNode()
            Reveal(returned, Surface.COLUMN).requireRow(opener)
            check(returned.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == title) {
                "$tag did not show the selected option"
            }
            healthy("Selected $choice")
            return opener
        }

        private fun dimension(tag: String, dialog: Reveal): Reveal {
            val (first, field) = reveal(tag, hasTestTag(tag), Surface.COLUMN, dialog)
            field.performSemanticsAction(SemanticsActions.SetText) { set ->
                healthy("Replace $tag")
                check(set(AnnotatedString("124"))) { "$tag replacement refused" }
                healthy("Replaced $tag")
            }
            frames("Set $tag")
            requireDimension(tag, first)
            return first
        }

        private fun requireDimension(tag: String, first: Reveal) {
            val field = compose.onNode(hasTestTag(tag)).fetchSemanticsNode()
            Reveal(field, Surface.COLUMN).requireRow(first)
            check(field.config.getOrNull(SemanticsProperties.EditableText)?.text == "124") {
                "$tag expected 124"
            }
            healthy("Checked $tag")
        }

        private fun addCredit(dialog: Reveal) {
            val label = "Add credit and copyright"
            val (_, button) = reveal(label, hasText(label), Surface.COLUMN, dialog) { row ->
                check(row.config.getOrNull(SemanticsActions.OnClick)?.action != null) { "Missing metadata action" }
            }
            button.performTouchInput {
                healthy("Inject metadata")
                click(center)
            }
            frames("Metadata fields")
            val creditTag = "regular-native-size-credit"
            val copyrightTag = "regular-native-size-copyright"
            val (first, credit) = reveal(creditTag, hasTestTag(creditTag), Surface.COLUMN, dialog)
            fun read(tag: String, owner: Reveal, expected: String) {
                val field = compose.onNode(hasTestTag(tag)).fetchSemanticsNode()
                Reveal(field, Surface.COLUMN).requireRow(owner)
                check(field.config.getOrNull(SemanticsProperties.EditableText)?.text == expected) {
                    "$tag changed"
                }
                healthy("Read $tag")
            }
            read(creditTag, first, "")
            credit.performSemanticsAction(SemanticsActions.SetText) { set ->
                healthy("Replace credit")
                check(set(AnnotatedString(expectedCredit))) { "Credit replacement refused" }
                healthy("Credit replaced")
            }
            frames("Credited")
            read(creditTag, first, expectedCredit)
            val (copyright, _) = reveal(copyrightTag, hasTestTag(copyrightTag), Surface.COLUMN, dialog)
            read(copyrightTag, copyright, "")
            read(creditTag, first, expectedCredit)
        }

        private fun journalEmpty() {
            val dir = File(storage.filesDir, "pending-exports")
            check(Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS) && checkNotNull(dir.list()).isEmpty()) {
                "Pending export, backup or uncertain journal"
            }
            check(journal.read(ExportWorkspace.PHOTO) == null)
        }

        private fun pickerState(ready: Boolean, launches: Int) = misses(
            mismatch("destination ready", ready, pickers.destinationReady),
            mismatch("launches", launches, pickers.destinationLaunches),
            mismatch("bracket request", false, pickers.bracketReady),
            mismatch("input request", false, pickers.inputReady),
            mismatch("package request", false, pickers.packageDestinationReady)
        )

        private fun writerState(): String? {
            val snapshot = events.toList()
            val wrong = snapshot.indices.firstOrNull { snapshot[it] != expected.getOrNull(it) }
            if (wrong != null) {
                val (stage, seen) = snapshot[wrong]
                val wanted = expected.getOrNull(wrong)
                val record = wanted?.second
                error("Writer[$wrong] expected=${wanted?.first}/${record?.phase} actual=$stage/${seen?.phase} " +
                    "wrongId=${record?.id != seen?.id} wrongOwner=${record?.nativeOwnerId != seen?.nativeOwnerId} " +
                    "wrongOutput=${record?.destination != seen?.destination} wrongRecipe=${record?.recipe != seen?.recipe} " +
                    "wrongMime=${record?.mime != seen?.mime} wrongTitle=${record?.filename != seen?.filename} " +
                    "wrongMetadata=${record?.copy(id = "", recipe = "") != seen?.copy(id = "", recipe = "")}")
            }
            return mismatch("events next=${expected.getOrNull(snapshot.size)?.first}", expected.size, snapshot.size)
        }

        fun quiet() {
            val reason = misses(pickerState(false, if (expected.isEmpty()) 0 else 1), writerState())
            check(reason == null) { "Unsettled delivery $reason" }
            journalEmpty()
            stage.settled("Quiescent writer", expected.isNotEmpty())
        }

        private fun layout(phase: String, cutoff: Long = deadline): String? = bounded(phase, cutoff) {
            withContext(AndroidUiDispatcher.Main) {
                val width = view.width
                val height = view.height
                misses(mismatch("attached", true, view.isAttachedToWindow),
                    mismatch("shown", true, view.isShown), mismatch("laid out", true, view.isLaidOut),
                    mismatch("composition", true, view.hasComposition),
                    if (width > 0) null else "width expected>0 actual=$width",
                    if (height > 0) null else "height expected>0 actual=$height")
            }
        }

        fun restore() {
            await("Fit host") { layout("Layout") }
            await("Strong owner") {
                val seen = restored.toList()
                check(seen == stages.take(seen.size)) { "Restore expected=$stages actual=$seen" }
                mismatch("restore next=${stages.getOrNull(seen.size)}", stages.size, seen.size)
            }
            available("Exposure", hasContentDescription("Adjust Exposure", substring = false))
            available("Zero exposure", hasText("+0.00"), action = false)
            frames("Verified owner")
        }

        private val receiptTag = "regular-export-completion"
        private val message = "Saved 124 × 124 · HDR PQ · 16-bit PNG • Original unchanged"
        private val receiptLike = hasTestTag(receiptTag) or hasText(message) or
            SemanticsMatcher("Other sized save") { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                    it.text.startsWith("Saved ") && it.text.getOrNull(6)?.isDigit() == true
                }
            } or
            hasText("Earlier export", substring = true) or hasText("Original unchanged", substring = true) or
            hasText("Exporting image…") or hasText("Export failed", substring = true) or
            hasText("Export canceled") or hasText("Resume export")

        private fun receipt(
            phase: String, earliest: Long, limit: Long, catalog: NativeWorkCatalog,
            state: NativeWorkState, pending: PendingExport, request: PhotoExportRequest
        ): Long {
            fun time(step: String): Long {
                remaining("$phase $step")
                val now = SystemClock.elapsedRealtime()
                check(now in earliest until limit) {
                    "$phase $step offset=${now - earliest} expected=0..${limit - earliest - 1}ms"
                }
                return now
            }
            fun live(step: String) {
                val problem = layout("$phase $step layout", minOf(deadline, limit))
                check(problem == null) { "$phase $step $problem" }
            }
            time("entry")
            frames(phase, cutoff = minOf(deadline, limit))
            live("before receipt")
            time("settled")
            // Take one settled snapshot. A bare, wrong or competing notice cannot be polled away.
            val notices = compose.onAllNodes(receiptLike).fetchSemanticsNodes()
            val found = checkNotNull(notices.singleOrNull()) { "$phase notices=${notices.size} expected=1" }
            val tagged = found.config.getOrNull(SemanticsProperties.TestTag) == receiptTag
            val texts = found.config.getOrNull(SemanticsProperties.Text).orEmpty()
            val exact = texts.singleOrNull()?.text == message
            check(tagged && exact) { "$phase tagged=$tagged exact=$exact texts=${texts.size}" }
            val bounds = found.boundsInRoot
            val size = found.size
            check(size.width > 0 && size.height > 0 &&
                bounds.width + 1f >= size.width && bounds.height + 1f >= size.height) {
                "$phase receipt empty or clipped"
            }
            compose.onNode(hasTestTag(receiptTag) and hasText(message)).assertIsDisplayed()
            live("after receipt")
            val observed = time("receipt")

            // The screen grants this marker only to a completion matching the live owner, URI
            // and document. Bind that request to the independently reopened active checkpoint.
            val photo = checkNotNull(state.regular)
            check(pending.nativeOwnerId == photo.ownerId && request.source == photo.uri &&
                request.edits == photo.document && request.precision == photo.precision &&
                PhotoExportRequest.decode(pending) == request) { "$phase captured photo changed" }
            check(restored.toList() == stages) { "$phase unexpected restore" }
            // Persistence has the route deadline. The second visual window stays anchored to observed.
            healthy("$phase checkpoint start")
            try {
                stable(this, catalog, state, deadline)
            } catch (error: Throwable) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                error.addSuppressed(AssertionError("$phase checkpoint after receipt"))
                throw error
            }
            healthy("$phase checkpoint complete")
            return observed
        }

        fun deliver(catalog: NativeWorkCatalog, state: NativeWorkState, output: Destination, credited: Boolean) {
            val photo = checkNotNull(state.regular)
            val command = "workspace-command-export_hdr_pq_png"
            closed(command)
            tap("workspace-options", Surface.EDITOR)
            tap(command, Surface.POPUP)
            closed(command)
            val (range, _) = reveal("PQ range", hasText("203 nits", substring = true) and
                hasText("1000 nits", substring = true), Surface.FIXED)
            tap("regular-hdr-pq-resize", Surface.FIXED, range)
            val dialog = choose("regular-batch-size-PNG", "regular-native-size-custom",
                "Custom dimensions", "PNG · Custom dimensions")
            val fit = ExportPlacement.FIT.label
            val transparent = ExportBackground.TRANSPARENT.label
            choose("regular-batch-placement-PNG", "regular-batch-placement-PNG-FIT",
                fit, "PNG · $fit", dialog)
            choose("regular-batch-background-PNG", "regular-batch-background-PNG-TRANSPARENT",
                transparent, "PNG background · $transparent", dialog)
            val widthTag = "regular-native-custom-width"
            val heightTag = "regular-native-custom-height"
            val width = dimension(widthTag, dialog)
            val height = dimension(heightTag, dialog)
            if (credited) addCredit(dialog)
            val outputText = "Output: 124 × 124 pixels"
            val (_, outputNode) = reveal("Exact output", hasText(outputText), Surface.COLUMN, dialog)
            check(outputNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
                ?.singleOrNull()?.text == outputText) { "Unexpected output dimensions" }
            requireDimension(widthTag, width)
            requireDimension(heightTag, height)
            quiet()
            tap("regular-native-size-export", Surface.FIXED, dialog, "Choose destination…")
            await("PNG destination") { pickerState(true, 1) }
            inventory.picking()
            val settings = ExportSettings(format = ImageExportFormat.PNG, preset = SocialPreset.ORIGINAL,
                placement = ExportPlacement.FIT, background = ExportBackground.TRANSPARENT,
                customSize = ExportPixelSize(124, 124))
            val request = PhotoExportRequest(photo.uri, settings, photo.document, checkNotNull(photo.precision),
                RegularPrecisionFormat.HDR_FLOAT, hdrPqOutput = true, sizedPrecision = true,
                nativeRights = if (credited) RegularJpegRights(creditLine = expectedCredit, copyrightNotice = null) else null)
            val pending = checkNotNull(journal.read(ExportWorkspace.PHOTO))
            check(pending.nativeOwnerId == photo.ownerId) { "Picker native owner changed" }
            check(PhotoExportRequest.decode(pending) == request) { "Wrong frozen source, grade or size" }
            if (credited) {
                val payload = checkNotNull(PendingImageRecipe.decode(pending.recipe)).payload
                val photoPacket = org.json.JSONObject(payload)
                check(photoPacket.get("precisionSchema") == "hdr-rec2020-pq-png16-v1" &&
                    photoPacket.get("sizedPrecisionVersion") == 2) { "Wrong Fit schema" }
                val rights = photoPacket.getJSONObject("nativeRights")
                check(rights.length() == 2 && rights.get("version") == 1 &&
                    rights.get("credit") == expectedCredit) { "Wrong frozen credit or additional rights" }
            }
            check(pending == PendingExport(ExportWorkspace.PHOTO, pending.id, PendingExportPhase.PICKING,
                "image/png", "GZEditorPro_16bit.png", request.encode(), nativeOwnerId = photo.ownerId)) {
                "Expected unclaimed PNG picker and exact frozen recipe"
            }
            val claimed = pending.copy(phase = PendingExportPhase.PREPARING, destination = output.uri.toString())
            val sequence = listOf(
                "Destination claimed" to claimed,
                "Precision source open and decode started" to claimed,
                "Precision source decoded and verified" to claimed,
                "Develop and encode started" to claimed,
                "Develop and encode finished" to claimed,
                "Stage complete; opening destination" to claimed,
                "Destination write closed" to claimed.copy(phase = PendingExportPhase.COPYING),
                "Completion acknowledged" to null
            )
            verifyInputs.forEach { it() }
            output.verify()
            check(acknowledged.get() == null && compose.onAllNodes(receiptLike).fetchSemanticsNodes().isEmpty()) {
                "Unexpected notice or acknowledgment before sized dispatch"
            }
            remaining("Submit PNG")
            onMain {
                val reason = pickerState(true, 1)
                check(reason == null) { "Changed picker $reason" }
                check(events.isEmpty()) { "Writer started before dispatch" }
                check(journal.read(ExportWorkspace.PHOTO) == pending) { "Picker changed before dispatch" }
                stage.observe("Before dispatch", StagePhase.EMPTY, StagePhase.REQUESTED)
                remaining("Dispatch PNG")
                expected = sequence
                output.transfer()
                pickers.deliverDestination(output.uri)
            }
            remaining("Dispatch returned")
            await("Sized writer") {
                val reason = misses(pickerState(false, 1), writerState())
                acknowledged.get()?.let {
                    check(SystemClock.elapsedRealtime() < it + 4_500L) { "Sized writer missed receipt window" }
                }
                reason
            }
            val ack = checkNotNull(acknowledged.get()) { "Missing sized acknowledgment" }
            val first = receipt("Early Fit", ack, ack + 4_500L, catalog, state, pending, request)
            val earliest = first + 4_500L
            val limit = first + 5_500L
            bounded("Reach Fit expiry", minOf(deadline, limit)) {
                while (true) {
                    val wait = earliest - SystemClock.elapsedRealtime()
                    if (wait <= 0L) break
                    kotlinx.coroutines.delay(wait)
                }
            }
            receipt("Later Fit", earliest, limit, catalog, state, pending, request)
            quiet()
            output.accept(credited)
            remaining("Independent PNG")
            check(restored.toList() == stages) { "Unexpected owner restore during delivery" }
        }

        fun stop() {
            if (::runner.isInitialized) attempt { check(runner.isActive) }
            if (::view.isInitialized) {
                attempt { onMain { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain Fit recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join Fit runner", drainLimit) { runner.join() }
                bounded("Drain Fit children", drainLimit) { parent.join() }
                bounded("Retire Fit leases", drainLimit) { check(store.outstandingStageLeasesForTest() == 0) }
                check(parent.isCompleted) { "Parent still active" }
                check(parent.children.none()) { "Reader or writer still active" }
                check(!::runner.isInitialized || runner.isCompleted) { "Runner still active" }
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) onMain { check(!view.isAttachedToWindow && !view.hasComposition) }
                quiet()
                remaining("Confirm Fit shutdown", drainLimit)
                drained = true
            }
        }
    }

    private fun seed(host: Host, initial: NativeWorkState): NativeWorkCatalog = bounded("Seed revised master") {
        val store = host.store
        host.inventory.verify()
        val empty = store.recover().ok()
        check(empty == NativeWorkCatalog())
        host.inventory.recovered()
        val prepared = store.prepare(initial).ok()
        try {
            store.acknowledge(empty.revision, prepared, openedRegular = host.namedOpen).ok().also {
                host.inventory.active(prepared.manifest.sha, initial, it)
            }
        } catch (error: Throwable) {
            record(error)
            throw error
        } finally {
            try { withContext(NonCancellable) { store.release(prepared) } }
            catch (error: Throwable) { record(error) }
        }
    }

    private fun stable(host: Host, catalog: NativeWorkCatalog, expected: NativeWorkState, cutoff: Long = deadline) {
        bounded("Verify owner and grade", cutoff) {
            check(catalog.drafts.isEmpty()) { "Unexpected draft" }
            host.inventory.verify()
            check(host.store.recover().ok() == catalog) { "Active revision changed" }
            check(host.store.load(checkNotNull(catalog.active).ref).ok().state == expected) {
                "Owner, source, baseline, edit or history drifted"
            }
            host.verifyNamed(expected)
            check(host.store.outstandingStageLeasesForTest() == 0)
        }
        host.quiet()
        verifyInputs.forEach { it() }
    }

    @Test fun nativeStrongHighlightsFitDeliversTransparentPqPng16() {
        runFit(credited = false)
    }

    @Test fun nativeStrongHighlightsFitDeliversCreditedTransparentPqPng16() {
        runFit(credited = true)
    }

    private fun runFit(credited: Boolean) {
        deadline = SystemClock.elapsedRealtime() + 150_000L
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = target.cacheDir.canonicalFile
        var mayRetire = false
        val inventory = FitInventory()
        attempt {
            val master = revised(target)
            val root = Files.createTempDirectory(cache.toPath(), "r07-hdr-fit-").toFile()
            check(root.parentFile == cache)
            val acquired = key(root, true)
            check(checkNotNull(root.list()).isEmpty()) { "Fit workspace not fresh" }
            val fixture = RegularDngWorkspace(target, root)
            val storage = object : ContextWrapper(fixture.storage) {
                override fun getApplicationContext(): Context = this
                override fun getDataDir(): File = root
            }
            check(storage.applicationContext === storage && storage.dataDir == root)
            check(storage.filesDir == File(root, "files") && storage.cacheDir == File(root, "cache"))
            check(key(root, true) == acquired)
            inventory.fresh(root, storage, acquired)
            val stage = StageCustody(storage, root, acquired, key(storage.cacheDir, true))
            stage.settled("Acquired private cache", false)
            val output = Destination(target)
            val host = Host(storage, stage, inventory)
            var closed = false
            var stopped = false
            var completed: Pair<NativeWorkCatalog, NativeWorkState>? = null
            try {
                inventory.verify()
                val initial = if (credited) host.namedMaster(master) else master
                val catalog = seed(host, initial)
                remaining("Launch host")
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    try {
                        scenario.onActivity { activity -> attempt { host.mount(activity) } }
                        remaining("Mounted host")
                        host.restore()
                        stable(host, catalog, initial)
                        host.deliver(catalog, initial, output, credited)
                        stable(host, catalog, initial)
                        completed = catalog to initial
                    } catch (error: Throwable) {
                        record(error)
                    } finally {
                        stopped = true
                        host.stop()
                    }
                }
                closed = true
            } catch (error: Throwable) {
                // Seed, deadline, launch or close may fail before the ordinary drain.
                record(error)
            } finally {
                if (!stopped) attempt { host.stop() }
            }
            if (failure.get() != null || !closed || !host.drained || !output.submitted) return@attempt
            val (catalog, initial) = checkNotNull(completed) { "Incomplete Fit delivery" }
            stable(host, catalog, initial, drainLimit)
            output.verify()
            inventory.verify()
            retirement += {
                check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Workspace not retired" }
                output.close()
            }
            retirement += {
                stage.settled("Release workspace", true)
                output.verify()
                verifyInputs.forEach { it() }
                check(failure.get() == null && host.drained && closed)
                inventory.release()
                inventory.closePins()
                check(failure.get() == null)
            }
            mayRetire = failure.get() == null
        }
        try {
            retire(mayRetire && failure.get() == null)
        } finally {
            inventory.closePins()
            for (descriptor in ownedHandles) attempt { Os.close(descriptor) }
            ownedHandles.clear()
        }
        attempt { remaining("Fit complete", drainLimit) }
        failure.get()?.let { throw it }
    }
}
