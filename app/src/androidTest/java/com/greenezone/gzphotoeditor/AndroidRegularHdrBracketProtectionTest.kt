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
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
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
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrBracketProtectionTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var deadline = 0L
    private val drainLimit get() = deadline + 30_000L
    private val failure = AtomicReference<Throwable?>()
    private val retirement = mutableListOf<() -> Unit>()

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
        val status = Readings(phase, cutoff)
        var entered = false
        var returned = false
        return status.guard {
            try {
                val result = runBlocking {
                    withTimeout(remaining(phase, cutoff)) {
                        entered = true
                        action().also { returned = true }
                    }
                }
                remaining(phase, cutoff)
                result
            } catch (error: Throwable) {
                status.sample {
                    term("entered", true, entered)
                    term("returned", true, returned)
                }
                status.step = if (returned) "return" else if (entered) "suspended action" else "entry"
                throw error
            }
        }
    }

    // Release the private workspace first, then the destination, master, plates and created directories.
    // A retained file may still need all earlier acquisitions.
    private fun retire(permitted: Boolean) {
        var mayRelease = permitted
        for ((index, release) in retirement.asReversed().withIndex()) {
            if (!mayRelease) break
            mayRelease = false
            attempt {
                remaining("Start release $index", drainLimit)
                release()
                remaining("Finish release $index", drainLimit)
                mayRelease = true
            }
        }
        if (!mayRelease) record(AssertionError("Bracket custody uncertain, retained dependencies"))
    }

    // Keep only fixture labels, booleans, counts, numeric controls and enum states.
    // Reporting a failure must never perform another read of the UI or native store.
    private class Readings(val phase: String, val cutoff: Long) {
        var step = "entry"
        private var completed = 0
        private var sampling = false
        private var first: String? = null
        private var refused: String? = null
        private var unmet: String? = null
        private var last = "no sample"
        private var matched: Boolean? = null
        private val terms = mutableListOf<String>()

        inline fun <T> read(name: String, block: () -> T): T {
            step = name
            return block()
        }

        fun term(name: String, expected: Any, actual: Any?, met: Boolean = expected == actual) {
            check(sampling)
            val safe = when (actual) {
                null -> "absent"
                is Boolean, is Number -> actual.toString()
                is Enum<*> -> actual.name
                else -> error("Unsafe observation at $name")
            }
            val value = "$name expected=$expected actual=$safe"
            terms += value
            if (!met && unmet == null) {
                unmet = value
                refused = value
                if (first == null) first = value
            }
        }

        fun photoFields(photo: NativeRegularState, saved: NativeRegularState) {
            term("named ref", true, photo.savedRef == saved.savedRef)
            term("source URI matches", true, photo.uri == saved.uri)
            term("precision identity matches", true, photo.precision == saved.precision)
            term("source format", saved.precisionFormat, photo.precisionFormat)
            term("source ID", true, photo.sourceId == saved.sourceId)
            term("source revision", saved.sourceRevision, photo.sourceRevision)
            term("content revision", saved.contentRevision, photo.contentRevision)
            term("edits", true, photo.document == saved.document)
            term("history", true, photo.history == saved.history)
            term("clean", true, photo.clean == saved.clean)
        }

        fun requestFields(wanted: PendingExport, seen: PendingExport?) {
            term("phase", wanted.phase, seen?.phase)
            term("request ID", true, seen?.id == wanted.id)
            term("export owner", true, seen?.nativeOwnerId == wanted.nativeOwnerId)
            term("recipe", true, seen?.recipe == wanted.recipe)
            term("destination", true, seen?.destination == wanted.destination)
            term("MIME", true, seen?.mime == wanted.mime)
            term("filename", true, seen?.filename == wanted.filename)
            term("restore", true, seen?.restoreNativeDraft == wanted.restoreNativeDraft)
            term("original request", true, seen == wanted)
        }

        inline fun sample(block: Readings.() -> Unit): Boolean {
            check(!sampling)
            sampling = true
            terms.clear()
            unmet = null
            step = "predicate"
            block()
            check(terms.isNotEmpty()) { "Empty observation at $phase" }
            completed++
            last = terms.joinToString()
            sampling = false
            matched = unmet == null
            step = "sample return"
            return matched == true
        }

        private fun annotate(error: Throwable): Nothing {
            val left = cutoff - SystemClock.elapsedRealtime()
            val state = when {
                sampling -> "partial"
                completed == 0 -> "no sample"
                matched == true && left <= 0L -> "late match"
                matched == true -> "matched"
                else -> "unmet"
            }
            val partial = if (sampling) terms.joinToString() else "none"
            error.addSuppressed(AssertionError("$phase at $step state=$state leftMs=$left completed=$completed " +
                "first=$first latestRefusal=$refused last=[$last] partial=[$partial]"))
            throw error
        }

        fun <T> guard(action: () -> T): T = try {
            action()
        } catch (timeout: ComposeTimeoutException) {
            annotate(timeout)
        } catch (timeout: TimeoutCancellationException) {
            annotate(timeout)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            annotate(error)
        }
    }

    private fun measured(phase: String, cutoff: Long = deadline, sample: Readings.() -> Unit) {
        val evidence = Readings(phase, cutoff)
        evidence.guard {
            remaining(phase, cutoff)
            check(evidence.sample(sample)) { "Unmet condition at $phase" }
            remaining(phase, cutoff)
        }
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

    private inner class Folder(val file: File, created: Boolean) {
        private val receipt = key(file, true)
        init {
            if (created) retirement += { verify(); Files.delete(file.toPath()) }
        }
        fun verify() = check(key(file, true) == receipt) { "Provider directory changed" }
    }

    private fun folder(target: Context, name: String): Folder {
        val file = File(target.filesDir.canonicalFile, name)
        val created = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (created) Files.createDirectory(file.toPath())
        return Folder(file, created)
    }

    private inner class Document(
        private val target: Context, private val parent: Folder, authority: String, name: String, bytes: ByteArray
    ) {
        val file = File(parent.file, name)
        val id: Pair<Long, Long>
        val uri: Uri
        private var known: ByteArray? = bytes

        init {
            parent.verify()
            Files.createFile(file.toPath())
            id = key(file, false)
            uri = FileProvider.getUriForFile(target, target.packageName + authority, file)
            retirement += {
                verify()
                check(key(file, false) == id)
                Files.delete(file.toPath())
            }
            Files.write(file.toPath(), bytes, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            verify()
        }

        fun transfer() {
            check(known != null)
            known = null
        }

        fun accept() {
            check(known == null)
            val bytes = read(uri)
            provePq(bytes)
            known = bytes
        }

        fun verify(address: Uri = uri) {
            check(checkNotNull(known) { "Unconfirmed destination" }.contentEquals(read(address))) {
                "Document bytes changed"
            }
        }

        private fun read(address: Uri): ByteArray {
            parent.verify()
            check(key(file, false) == id) { "Document replaced" }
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
            val descriptor = checkNotNull(target.contentResolver.openFileDescriptor(address, "r"))
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { checked(it) }
            check(key(file, false) == id && file.inputStream().use { checked(it) }.contentEquals(bytes)) {
                "Provider and private output disagree"
            }
            check(key(file, false) == id && file.length() == length)
            return bytes
        }
    }

    private inner class Plates(private val target: Context) {
        private val root = folder(target, "regular-focus-v1")
        private val dir = Folder(Files.createTempDirectory(root.file.toPath(), "hdr-plates-").toFile(), true)
        private val originals = mutableListOf<Document>()
        val state: NativeWorkState
        val output: Document
        val alias: Uri

        init {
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
                val item = Document(target, dir, ".focusstack", "plate-$dx.png", bytes)
                originals += item
                val uri = item.uri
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
            val vault = folder(target, "regular-hdr-v1")
            val merged = Document(target, vault, ".hdrmerge", UUID.randomUUID().toString() + ".gzhdr", master.toByteArray())
            originals += merged
            val uri = merged.uri
            check(NativeWorkFiles(target).ownsHdrSourceUri(uri))
            val source = master.toByteArray().inputStream().use { RegularHdrSource.open(it) }
            check(source.recipe.inputs == revised.recipe.inputs && source.recipe.motionProtection == strong)
            check(source.recipe.referenceSha256 == initial.recipe.referenceSha256 &&
                source.recipe.motionReferenceSha256 == initial.recipe.referenceSha256)
            check(source.recipe.inputs.map { it.stops } == listOf(-.75, 0.0))
            check(source.recipe.crop == RegularHdrAlignment.Crop(0, 2, 61, 62))
            val id = UUID.randomUUID().toString()
            val clean = EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
            val photo = NativeRegularState(id, id, 0L, 1L, uri, clean, clean, clean, EditDocument(),
                EditHistory(), null, source.identity, RegularPrecisionFormat.HDR_FLOAT)
            state = NativeWorkState(id, NativeWorkMode.REGULAR, photo, null, null)
            val second = source.recipe.inputs[1]
            check(second.uri == originals[1].uri.toString() && second.identity.sha256 == source.recipe.referenceSha256)
            output = Document(target, dir, ".focusstack", "retry.png", byteArrayOf(71, 90, 82))
            alias = escapedFileProviderAlias(target.contentResolver, originals[1].uri)
            val documents = originals + output
            check(documents.map { it.id }.distinct().size == 4 && documents.none { it.uri == alias })
            check(alias.authority == output.uri.authority && alias.authority == target.packageName + ".focusstack")
            verify()
        }

        fun verify() {
            root.verify()
            dir.verify()
            check(checkNotNull(dir.file.listFiles()).toSet() == (originals.take(2) + output).map { it.file }.toSet())
            originals.forEach { it.verify() }
            originals[1].verify(alias)
            output.verify()
        }
    }

    private fun provePq(bytes: ByteArray) {
        val width = 61
        val height = 62
        val channels = 3
        val image = ByteArrayOutputStream()
        val names = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..bytes.size)
                val type = ByteArray(4).also(png::readFully)
                val name = type.toString(Charsets.US_ASCII)
                if (name == "IDAT") assertTrue(size in 1..16_384)
                val payload = ByteArray(size).also(png::readFully)
                val checksum = CRC32().apply { update(type); update(payload) }
                assertEquals(checksum.value.toInt(), png.readInt())
                names += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "cICP" -> assertArrayEquals(byteArrayOf(9, 16, 0, 1), payload)
                    "IDAT" -> image.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected HDR PNG chunk $name")
                }
            }
        }
        val prefix = listOf("IHDR", "cICP")
        val dataCount = names.size - prefix.size - 1
        assertTrue(dataCount > 0)
        assertEquals(prefix + List(dataCount) { "IDAT" } + "IEND", names)
        val stride = 1 + width * channels * 2
        val rows = ByteArray(stride * height)
        val compressed = image.toByteArray().inputStream()
        val inflater = Inflater()
        try {
            DataInputStream(InflaterInputStream(compressed, inflater)).use {
                it.readFully(rows)
                assertEquals(-1, it.read())
                assertTrue(inflater.finished())
                assertEquals(0, inflater.remaining)
                assertEquals(0, compressed.available())
            }
        } finally {
            inflater.end()
        }
        repeat(height) { assertEquals(0, rows[it * stride].toInt()) }
        val samples = ByteBuffer.wrap(rows)
        fun sample(x: Int, y: Int, vararg expected: Int) {
            for (channel in 0..2) {
                val actual = samples.getShort(y * stride + 1 + (x * channels + channel) * 2).toInt() and 65_535
                assertEquals("PQ ($x,$y) channel $channel", expected[channel].toDouble(),
                    actual.toDouble(), 2.0)
            }
        }
        // Independent D65 primary conversion, ST 2084 allowing
        // bracket RGB16 quantization. The first site alone also matches the old -1 EV edit.
        sample(31, 26, 34445, 33862, 32686)
        sample(13, 27, 25836, 25316, 24275)
        sample(17, 22, 32714, 32141, 30988)
    }

    // Observe the writer on its actual dispatch thread. Failure is reported before RETRY is persisted.
    private class Trace(private val stage: (Boolean) -> Unit, private val current: () -> PendingExport?) {
        private val events = mutableListOf<Pair<String, PendingExport?>>()
        private var expected = emptyList<Pair<String, PendingExport?>>()
        private var complete = 0
        private var failed = false

        @Synchronized
        fun arm(pending: PendingExport, uri: Uri, retry: Boolean) {
            check(!failed && complete == (if (retry) 1 else 0) && events.toList() == expected)
            val seen = current()
            check(seen == pending && pending.phase == PendingExportPhase.PICKING) { mismatch(pending, seen) }
            val claimed = pending.copy(phase = PendingExportPhase.PREPARING, destination = uri.toString())
            expected = expected + listOf(
                "Destination claimed" to claimed,
                "Precision source open and decode started" to claimed,
                "Precision source decoded and verified" to claimed,
                "Develop and encode started" to claimed,
                "Develop and encode finished" to claimed,
                "Stage complete; opening destination" to claimed
            ) + if (retry) listOf(
                "Destination write closed" to claimed.copy(phase = PendingExportPhase.COPYING),
                "Completion acknowledged" to null
            ) else listOf("Writer failed: IOException" to claimed)
        }

        private fun mismatch(a: PendingExport?, b: PendingExport?) =
            "phase=${a?.phase}/${b?.phase} idMatch=${a?.id == b?.id} ownerMatch=${a?.nativeOwnerId == b?.nativeOwnerId} " +
                "recipeMatch=${a?.recipe == b?.recipe} destinationMatch=${a?.destination == b?.destination} " +
                "mimeMatch=${a?.mime == b?.mime} titleMatch=${a?.filename == b?.filename} " +
                "restoreMatch=${a?.restoreNativeDraft == b?.restoreNativeDraft} " +
                "metadataMatch=${a?.copy(id = "", recipe = "") == b?.copy(id = "", recipe = "")}"

        @Synchronized
        fun accept(label: String) {
            val index = events.size
            val prior = failed
            failed = true
            check(!prior)
            val wanted = expected.getOrNull(index) ?: error("Unexpected export callback at $index")
            val seen = current()
            val record = wanted.second
            check(label == wanted.first && seen == record) {
                "Writer[$index] expected=${wanted.first} labelMatch=${label == wanted.first} " + mismatch(record, seen)
            }
            when (label) {
                "Stage complete; opening destination" -> stage(true)
                "Writer failed: IOException", "Destination write closed" -> stage(false)
            }
            events.add(label to seen)
            if (events.size == expected.size) complete++
            failed = false
        }

        @Synchronized
        fun observe(evidence: Readings, attempts: Int) {
            evidence.term("callback fault", false, failed)
            evidence.term("completed attempts", attempts, complete)
            evidence.term("writer events", when (attempts) { 0 -> 0; 1 -> 7; else -> 15 }, events.size)
            evidence.term("exact transcript", true, events.toList() == expected)
        }
    }

    private inner class Scope(val root: File, val storage: Context) {
        private val rootKey = key(root, true)
        private val cache = File(root, "cache")
        private val cacheKey = key(cache, true)
        private val files = File(root, "files")
        private val filesKey = key(files, true)
        private var staged: Pair<File, Pair<Long, Long>>? = null
        private var stages = 0
        private val retired = mutableSetOf<Pair<Long, Long>>()
        private var baseline: Map<File, Pair<Long, Long>>? = null

        fun verify() {
            check(storage.dataDir == root && key(root, true) == rootKey)
            check(storage.filesDir == files && key(files, true) == filesKey)
            check(storage.cacheDir == cache && key(cache, true) == cacheKey)
            check(checkNotNull(root.list()).toSet() == setOf("files", "cache"))
        }

        @Synchronized
        fun boundary(open: Boolean) {
            verify()
            val children = checkNotNull(cache.listFiles())
            if (open) {
                check(staged == null && stages < 2)
                check(children.size == 1) { "Stage count expected=1 actual=${children.size}" }
                val file = children.single()
                check(file.name.startsWith("gz-image-") && file.name.endsWith(".tmp"))
                val id = key(file, false)
                val length = FileInputStream(file).use { stream ->
                    val stat = Os.fstat(stream.fd)
                    check((stat.st_dev to stat.st_ino) == id) { "Encoded stage descriptor changed" }
                    check(OsConstants.S_ISREG(stat.st_mode)) { "Encoded expected regular stage" }
                    check(stat.st_nlink.toLong() == 1L) { "Encoded stage links expected=1 actual=${stat.st_nlink}" }
                    check(stat.st_size > 0L) { "Encoded stage length expected>0 actual=${stat.st_size}" }
                    check(stream.read() >= 0) { "Encoded stage unreadable" }
                    stat.st_size
                }
                check(key(file, false) == id && file.length() == length) { "Encoded stage changed" }
                staged = file to id
            } else {
                val (file, id) = checkNotNull(staged) { "Missing stage" }
                check(children.isEmpty()) { "Stage count expected=0 actual=${children.size}" }
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                retired += id
                staged = null
                stages++
            }
            verify()
        }

        @Synchronized
        fun settled(attempts: Int, capture: Boolean = false, pending: Boolean = false) {
            verify()
            check(staged == null && stages == attempts) { "Retired stages expected=$attempts actual=$stages" }
            check(checkNotNull(cache.list()).isEmpty()) { "Unexpected cache residue" }
            val directory = File(files, "pending-exports")
            key(directory, true)
            val journal = File(directory, "PHOTO.json")
            val expected = if (pending) setOf(journal) else emptySet()
            check(checkNotNull(directory.listFiles()).toSet() == expected) { "Unexpected journal inventory" }
            if (pending) key(journal, false)
            val tree = root.walkTopDown().onFail { _, error -> throw error }.filterNot { it in expected }.associateWith {
                check(!Files.isSymbolicLink(it.toPath()))
                val id = key(it, it.isDirectory)
                check(id !in retired) { "Stage identity still present" }
                id
            }
            verify()
            if (capture) {
                check(attempts == 0 && baseline == null)
                baseline = tree
            } else check(tree == checkNotNull(baseline)) { "Private inventory changed" }
        }
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Bracket fixture: $reason")
    }

    private inner class Host(val storage: Context, private val scope: Scope) {
        val store = NativeWorkStore(storage)
        private val restored = CopyOnWriteArrayList<String>()
        private val stages = listOf("Store recovery started", "Store recovered", "Active record load started",
            "Active record loaded", "Photo preparation started", "Photo prepared", "Work installed", "Editor marked ready")

        fun installed(evidence: Readings) {
            val seen = evidence.read("restore events") { restored.filter { it in stages } }
            val ordered = seen == stages.take(seen.size)
            evidence.term("ordered recovery", true, ordered)
            evidence.term("milestones", stages.size, seen.size)
            evidence.term("work installed", true, "Work installed" in seen)
            evidence.term("editor ready", true, "Editor marked ready" in seen)
            check(ordered) { "Unexpected bracket restore order" }
        }

        private val pickers = RegularDngPickers()
        private val journal = PendingExportJournal(storage.filesDir)
        private val trace = Trace(scope::boundary) { journal.read(ExportWorkspace.PHOTO) }
        private var proof: ((Long) -> Unit)? = null

        private val parent = SupervisorJob()
        private val dispatcher = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, e -> record(e) }
        private val engine = Recomposer(dispatcher)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        var drained = false
            private set

        fun mount(activity: ComponentActivity) {
            remaining("Install bracket host")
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
                            onNativeExportStage = { label ->
                                try { trace.accept(label) } catch (error: Throwable) { record(error) }
                            })
                    }
                }
            }
        }

        private fun healthy(phase: String) = measured("$phase host") {
            term("parent active", true, read("parent") { parent.isActive })
            term("runner active", true, read("runner") { runner.isActive })
            val state = read("recomposer") { engine.currentState.value }
            term("recomposer", "Idle or PendingWork", state,
                state == Recomposer.State.Idle || state == Recomposer.State.PendingWork)
        }

        fun frames(phase: String, idle: Boolean = true) {
            healthy(phase)
            bounded("$phase frame delivery") {
                withContext(AndroidUiDispatcher.Main) {
                    Snapshot.sendApplyNotifications()
                    val first = withFrameNanos { it }
                    val next = withFrameNanos { it }
                    measured("$phase frame order") { term("next frame", ">$first", next, next > first) }
                }
            }
            if (idle) bounded("$phase private idle") { engine.awaitIdle() }
            healthy(phase)
        }

        fun await(phase: String, observe: (Readings) -> Boolean) {
            val evidence = Readings(phase, deadline)
            evidence.guard {
                compose.waitUntil(remaining(phase)) {
                    evidence.step = "frames"
                    frames(phase, idle = false)
                    evidence.step = "before sample"
                    remaining(phase)
                    val matched = observe(evidence)
                    evidence.step = "runner after sample"
                    healthy(phase)
                    evidence.step = if (matched) "match return" else "next sample"
                    remaining(phase)
                    matched
                }
                evidence.step = "wait return"
                healthy(phase)
                remaining(phase)
            }
        }

        fun mounted() {
            await("Bracket surface") { evidence ->
                evidence.read("layout dispatch") {
                    bounded("Layout") {
                        withContext(AndroidUiDispatcher.Main) {
                            evidence.sample {
                                term("attached", true, read("attachment") { view.isAttachedToWindow })
                                term("shown", true, read("visibility") { view.isShown })
                                term("laid out", true, read("layout") { view.isLaidOut })
                                term("composition", true, read("composition") { view.hasComposition })
                                val width = read("width") { view.width }
                                term("width", ">0", width, width > 0)
                                val height = read("height") { view.height }
                                term("height", ">0", height, height > 0)
                            }
                        }
                    }
                }
            }
        }

        private fun show(
            phase: String, match: SemanticsMatcher, action: Boolean = false, scroll: Boolean = false
        ): SemanticsNodeInteraction {
            val node = compose.onNode(match)
            fun inspect(evidence: Readings, visible: Boolean) = evidence.sample {
                val nodes = read("nodes") { compose.onAllNodes(match).fetchSemanticsNodes() }
                term("count", 1, nodes.size)
                nodes.singleOrNull()?.let { target ->
                    if (action) term("enabled", true, SemanticsProperties.Disabled !in target.config)
                    if (visible) {
                        val size = read("size") { target.size }
                        term("width", ">0", size.width, size.width > 0)
                        term("height", ">0", size.height, size.height > 0)
                        val bounds = read("bounds") { target.boundsInRoot }
                        term("visible width", size.width, bounds.width, bounds.width + 1f >= size.width)
                        term("visible height", size.height, bounds.height, bounds.height + 1f >= size.height)
                        term("displayed", true, read("display") { node.isDisplayed() })
                    }
                }
            }
            if (scroll) {
                await("Find $phase") { inspect(it, false) }
                remaining("Reveal $phase")
                node.performScrollTo()
                frames("Revealed $phase")
            }
            await("Show $phase") { inspect(it, true) }
            node.assertIsDisplayed()
            if (action) node.assertIsEnabled()
            remaining("Ready $phase")
            return node
        }

        private fun tap(phase: String, match: SemanticsMatcher = hasText(phase), scroll: Boolean = false) {
            val node = show(phase, match, action = true, scroll = scroll)
            remaining("Touch $phase")
            node.performTouchInput { click(center) }
            frames("Touched $phase")
        }

        private fun options() = tap("Options", hasTestTag("workspace-options"))

        private fun checkPoint(
            previous: NativeWorkCatalog, expected: NativeWorkState, reopen: Boolean
        ): Pair<NativeWorkCatalog, NativeWorkState> {
            val phase = if (reopen) "Named reopen" else "Save checkpoint"
            val saved = checkNotNull(expected.regular)
            var result: Pair<NativeWorkCatalog, NativeWorkState>? = null
            await(phase) { evidence ->
                bounded(phase) {
                    evidence.sample {
                        val catalog = read("catalog") { store.recover().ok() }
                        term("catalog revision", previous.revision + 1L, catalog.revision)
                        term("drafts unchanged", true, catalog.drafts == previous.drafts)
                        val entry = read("active entry") { catalog.active }
                        term("active present", true, entry != null)
                        val ref = checkNotNull(entry).ref
                        term("active revision", catalog.revision, ref.revision)
                        val active = read("load") { store.load(ref) }
                        term("loaded", true, active is NativeWorkResult.Ok)
                        if (active is NativeWorkResult.Failed) term("load reason", "none", active.reason)
                        if (active is NativeWorkResult.Ok) {
                            val work = active.value.state
                            val regular = read("Regular entry") { work.regular }
                            term("Regular present", true, regular != null)
                            val photo = checkNotNull(regular)
                            term("active id", true, work.id == ref.id)
                            term("new root", reopen, work.id != expected.id)
                            term("new owner", reopen, photo.ownerId != saved.ownerId)
                            if (reopen) term("independent rotation", true, photo.ownerId != work.id)
                            photoFields(photo, saved)
                            term("work", true, work == expected.copy(id = work.id, regular = saved.copy(ownerId = photo.ownerId)))
                            result = catalog to work
                        }
                        term("leases", 0, read("leases") { store.outstandingStageLeasesForTest() })
                    }
                }
            }
            return checkNotNull(result)
        }

        private fun reopen(initial: NativeWorkState, catalog: NativeWorkCatalog): NativeRegularState {
            val photo = checkNotNull(initial.regular)
            check(checkNotNull(ProjectStore.listMetadata(storage)).isEmpty())
            val name = "Bracket protection"
            options()
            tap("Save project", scroll = true)
            show("name dialog", hasText("Save editable project"))
            val field = hasSetTextAction() and hasAnyAncestor(isDialog())
            val entry = show("project name", field, action = true)
            remaining("Set name")
            entry.performSemanticsAction(SemanticsActions.SetText) { set -> check(set(AnnotatedString(name))) }
            frames("Named")
            await("Project name") { evidence ->
                evidence.sample {
                    val matches = read("entry") { compose.onAllNodes(field).fetchSemanticsNodes() }
                    term("name fields", 1, matches.size)
                    val value = matches.singleOrNull()?.config?.getOrNull(SemanticsProperties.EditableText)
                    term("editable text present", true, value != null)
                    term("exact name", true, value?.text == name)
                }
            }
            tap("Save")
            show("saved", hasText("Project saved on your phone"))
            val named = checkNotNull(ProjectStore.loadNamed(storage, name))
            check(named.project.name == name && named.content.linkedWork != null)
            check(named.content.image == photo.uri && named.content.document == photo.document)
            val saved = checkPoint(catalog, initial.copy(regular = photo.copy(savedRef = named.project)), false)
            options()
            tap("Open project…", scroll = true)
            tap(name, scroll = true)
            tap("Open project")
            val opened = checkPoint(saved.first, saved.second, true)
            proof = { cutoff ->
                stable(this, opened.first, opened.second, cutoff)
                check(ProjectStore.loadNamed(storage, named.project) == named)
                remaining("Named owner unchanged", cutoff)
            }
            return checkNotNull(opened.second.regular)
        }

        private fun Readings.picker(ready: Boolean, launches: Int, attempts: Int) {
            term("ready", ready, pickers.destinationReady)
            term("launches", launches, pickers.destinationLaunches)
            term("bracket request", false, pickers.bracketReady)
            term("input request", false, pickers.inputReady)
            term("package request", false, pickers.packageDestinationReady)
            trace.observe(this, attempts)
        }

        private fun dispatch(
            plates: Plates, request: PhotoExportRequest, owner: String, prior: PendingExport? = null
        ): PendingExport {
            val retry = prior != null
            val attempt = if (retry) 2 else 1
            val uri = if (retry) plates.output.uri else plates.alias
            await("Picker $attempt") { evidence -> evidence.sample { picker(true, attempt, attempt - 1) } }
            val pending = checkNotNull(journal.read(ExportWorkspace.PHOTO))
            val wanted = PendingExport(ExportWorkspace.PHOTO, pending.id, PendingExportPhase.PICKING,
                "image/png", "GZEditorPro_16bit.png", request.encode(), nativeOwnerId = owner)
            val evidence = Readings("Frozen picker $attempt", deadline)
            evidence.guard {
                evidence.sample {
                    if (prior != null) term("request ID rotated", true, prior.id != pending.id)
                    requestFields(wanted, pending)
                }
                check(pending == wanted) { "Wrong PQ request" }
                check(PhotoExportRequest.decode(pending) == request)
                if (prior != null) check(prior.id != pending.id && prior.copy(id = pending.id) == pending) {
                    "Retry did not rotate the exact frozen request"
                }
            }
            checkNotNull(proof)(deadline)
            plates.verify()
            scope.settled(attempt - 1, pending = true)
            remaining("Submit $attempt")
            onMain {
                measured("Picker return $attempt") { picker(true, attempt, attempt - 1) }
                trace.arm(pending, uri, retry)
                if (retry) plates.output.transfer()
                remaining("Dispatch $attempt")
                pickers.deliverDestination(uri)
            }
            remaining("Dispatched $attempt")
            await("Writer $attempt") { evidence -> evidence.sample { picker(false, attempt, attempt) } }
            return pending
        }

        fun deliver(plates: Plates, catalog: NativeWorkCatalog) {
            mounted()
            await("Restore") { evidence -> evidence.sample { installed(this) } }
            show("Exposure", hasContentDescription("Adjust Exposure"), action = true)
            stable(this, catalog, plates.state)
            val current = reopen(plates.state, catalog)
            val request = PhotoExportRequest(current.uri,
                ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
                current.document, checkNotNull(current.precision), RegularPrecisionFormat.HDR_FLOAT, hdrPqOutput = true)
            checkNotNull(proof)(deadline)
            measured("Before PQ") { picker(false, 0, 0) }
            check(journal.read(ExportWorkspace.PHOTO) == null)
            plates.verify()
            scope.settled(0, capture = true)
            options()
            tap("Export HDR", hasTestTag("workspace-command-export_hdr_pq_png"), scroll = true)
            show("PQ range", hasText("203 nits", substring = true) and hasText("1000 nits", substring = true))
            tap("Default PQ", hasTestTag("regular-hdr-pq-export"))
            val first = dispatch(plates, request, current.ownerId)
            val refused = first.copy(phase = PendingExportPhase.RETRY, destination = plates.alias.toString())
            val dialog = hasAnyAncestor(isDialog())
            val reason = "Export failed: Export cannot overwrite an HDR bracket photo. Choose a different file." +
                "\n\nYour export settings and edits were kept. Choose a destination to try again."
            show("Recovery", hasText("Resume export") and dialog)
            show("Bracket refusal", hasText(reason) and dialog)
            val retry = hasText("Retry export") and dialog
            show("Retry", retry, action = true)
            measured("Refusal") {
                picker(false, 1, 1)
                term("premature success", 0, read("completion") {
                    compose.onAllNodes(hasTestTag("regular-export-completion")).fetchSemanticsNodes().size
                })
                val seen = read("retry journal") { journal.read(ExportWorkspace.PHOTO) }
                requestFields(refused, seen)
            }
            scope.settled(1, pending = true)
            checkNotNull(proof)(deadline)
            plates.verify()
            measured("Retry request") { requestFields(refused, read("retry") { journal.read(ExportWorkspace.PHOTO) }) }
            tap("Retry export", retry)
            dispatch(plates, request, current.ownerId, first)
            val message = "Saved 61 × 62 · HDR PQ · 16-bit PNG • Original unchanged"
            show("PQ receipt", hasText(message) and hasTestTag("regular-export-completion"))
            frames("Settled export")
            measured("Recovery dismissed") {
                term("dialogs", 0, read("dialogs") { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size })
            }
            plates.output.accept()
            verify(plates, deadline)
        }

        fun verify(plates: Plates, cutoff: Long) {
            checkNotNull(proof)(cutoff)
            measured("Writer settled", cutoff) {
                installed(this)
                picker(false, 2, 2)
                term("journal empty", true, read("journal") { journal.read(ExportWorkspace.PHOTO) == null })
            }
            scope.settled(2)
            plates.verify()
            remaining("Receipts verified", cutoff)
            failure.get()?.let { throw it }
        }

        fun stop() {
            if (::runner.isInitialized) attempt {
                measured("Before shutdown", drainLimit) { term("runner active", true, runner.isActive) }
            }
            if (::view.isInitialized) {
                attempt { onMain { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain bracket recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join bracket runner", drainLimit) { runner.join() }
                bounded("Drain bracket children", drainLimit) { parent.join() }
                val leases = bounded("Retire bracket leases", drainLimit) { store.outstandingStageLeasesForTest() }
                measured("Bracket shutdown", drainLimit) {
                    term("leases", 0, leases)
                    term("parent complete", true, read("parent") { parent.isCompleted })
                    term("children", 0, read("children") { parent.children.count() })
                    if (::runner.isInitialized) term("runner complete", true, read("runner") { runner.isCompleted })
                    term("recomposer", Recomposer.State.ShutDown, read("engine") { engine.currentState.value })
                    if (::view.isInitialized) read("detachment") {
                        onMain {
                            term("attached", false, view.isAttachedToWindow)
                            term("composition", false, view.hasComposition)
                        }
                    }
                }
                remaining("Confirm bracket shutdown", drainLimit)
                drained = true
            }
        }
    }

    private fun seed(host: Host, initial: NativeWorkState): NativeWorkCatalog = bounded("Seed revised master") {
        val store = host.store
        val empty = store.recover().ok()
        measured("Seed catalog") {
            term("revision", NativeWorkCatalog().revision, empty.revision)
            term("draft count", 0, empty.drafts.size)
            term("no active work", true, empty.active == null)
            term("empty catalog", true, empty == NativeWorkCatalog())
        }
        remaining("Prepare bracket seed")
        val prepared = store.prepare(initial).ok()
        try {
            remaining("Publish bracket seed")
            store.acknowledge(empty.revision, prepared).ok()
        } catch (error: Throwable) {
            record(error)
            throw error
        } finally {
            try { withContext(NonCancellable) { store.release(prepared) } }
            catch (error: Throwable) { record(error) }
        }
    }

    private fun stable(host: Host, catalog: NativeWorkCatalog, expected: NativeWorkState, cutoff: Long = deadline) {
        val evidence = Readings("Verify owner and grade", cutoff)
        evidence.guard {
            bounded(evidence.phase, cutoff) {
                check(evidence.sample {
                    val current = read("catalog") { host.store.recover().ok() }
                    term("drafts", 0, current.drafts.size)
                    term("catalog revision", catalog.revision, current.revision)
                    val ref = current.active?.ref
                    val expectedRef = catalog.active?.ref
                    term("active present", true, ref != null)
                    term("active ID", true, ref?.id == expectedRef?.id)
                    term("active revision", expectedRef?.revision ?: "present", ref?.revision)
                    term("retired owners", true, current.retiredOwnerIds == catalog.retiredOwnerIds)
                    term("route", true, current.route == catalog.route)
                    term("catalog unchanged", true, current == catalog)
                    check(current == catalog) { "Unexpected catalog" }
                    val result = read("active work") { host.store.load(checkNotNull(ref)) }
                    if (result is NativeWorkResult.Failed) term("load reason", "none", result.reason)
                    val loaded = result.ok().state
                    term("root ID", true, loaded.id == expected.id)
                    val photo = loaded.regular
                    val saved = checkNotNull(expected.regular)
                    term("Regular present", true, photo != null)
                    if (photo != null) {
                        term("Regular owner", true, photo.ownerId == saved.ownerId)
                        photoFields(photo, saved)
                    }
                    term("work unchanged", true, loaded == expected)
                    term("leases", 0, read("leases") { host.store.outstandingStageLeasesForTest() })
                }) { "Owner, source, baseline, edit or history drifted" }
            }
        }
    }

    @Test fun nativeHdrBracketAliasRefusesAndRetriesToSibling() {
        deadline = SystemClock.elapsedRealtime() + 150_000L
        var release = false
        attempt {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            val plates = Plates(target)
            val cache = target.cacheDir.canonicalFile
            val root = Files.createTempDirectory(cache.toPath(), "hdr-guard-").toFile()
            val id = key(root, true)
            val fixture = RegularDngWorkspace(target, root)
            val storage = object : ContextWrapper(fixture.storage) {
                override fun getApplicationContext(): Context = this
                override fun getDataDir(): File = root
            }
            val scope = Scope(root, storage)
            scope.verify()
            check(root.parentFile == cache && root != target.dataDir.canonicalFile)
            check(checkNotNull(storage.filesDir.list()).isEmpty())
            Files.createDirectory(File(storage.filesDir, "pending-exports").toPath())
            val host = Host(storage, scope)
            retirement += {
                host.verify(plates, drainLimit)
                check(key(root, true) == id && host.drained)
                remaining("Release private workspace", drainLimit)
                fixture.close()
                check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
            var stopped = false
            var completed = false
            try {
                val catalog = seed(host, plates.state)
                remaining("Launch host")
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    try {
                        scenario.onActivity { activity -> attempt { host.mount(activity) } }
                        remaining("Mounted host")
                        host.deliver(plates, catalog)
                        completed = true
                    } catch (error: Throwable) {
                        record(error)
                    } finally {
                        stopped = true
                        host.stop()
                    }
                }
                release = completed && host.drained && failure.get() == null
            } catch (error: Throwable) {
                record(error)
            } finally {
                if (!stopped) attempt { host.stop() }
            }
        }
        retire(release)
        attempt { remaining("Bracket custody complete", drainLimit) }
        failure.get()?.let { throw it }
    }
}
