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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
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
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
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
import kotlinx.coroutines.ensureActive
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

        fun accept(frozenSrgb: ByteArray?, whitePoint: RegularHdrWhitePoint?) {
            check(known == null)
            check((whitePoint != null) == (frozenSrgb != null)) { "Missing or unexpected SDR stage" }
            val bytes = read(uri)
            if (frozenSrgb != null) check(bytes.contentEquals(frozenSrgb)) { "Delivered bytes differ from stage" }
            provePng(bytes, whitePoint)
            known = bytes
        }

        fun deliveredIdentity(): com.greenezone.gzphotoeditor.editor.RegularPrecisionSource.Identity {
            verify()
            val bytes = checkNotNull(known)
            return com.greenezone.gzphotoeditor.editor.RegularPrecisionSource.Identity(
                NativeWorkFiles.digest(bytes), bytes.size.toLong(), 61, 62)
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

    private enum class Receipt { SAME, EDIT, OTHER }

    private inner class Plates(private val target: Context, replacement: Boolean) {
        private val root = folder(target, "regular-focus-v1")
        private val dir = Folder(Files.createTempDirectory(root.file.toPath(), "hdr-plates-").toFile(), true)
        private val originals = mutableListOf<Document>()
        val state: NativeWorkState
        val output: Document
        val alias: Uri
        val alternate: Document?
        val alternateIdentity: com.greenezone.gzphotoeditor.editor.RegularPrecisionSource.Identity?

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
            if (replacement) {
                val bytes = ByteArrayOutputStream().also { sink ->
                    PrecisionPng16.writeLinearSrgb(64, 48, sink, fillRow = { y, row ->
                        for (x in 0 until 64) {
                            row[x * 3] = (x + 1) / 256f
                            row[x * 3 + 1] = (y + 1) / 128f
                            row[x * 3 + 2] = .75f
                        }
                    })
                }.toByteArray()
                val image = Document(target, dir, ".focusstack", "other.png", bytes)
                check(documents.none { it.id == image.id || it.uri == image.uri } && image.uri != alias)
                alternate = image
                alternateIdentity = com.greenezone.gzphotoeditor.editor.RegularPrecisionSource.Identity(
                    NativeWorkFiles.digest(bytes), bytes.size.toLong(), 64, 48)
            } else {
                alternate = null
                alternateIdentity = null
            }
            verify()
        }

        fun verify() {
            root.verify()
            dir.verify()
            val expected = originals.take(2) + output + listOfNotNull(alternate)
            check(checkNotNull(dir.file.listFiles()).toSet() == expected.map { it.file }.toSet())
            alternate?.verify()
            originals.forEach { it.verify() }
            originals[1].verify(alias)
            output.verify()
        }
    }

    private fun provePng(bytes: ByteArray, whitePoint: RegularHdrWhitePoint?) {
        val srgb = whitePoint != null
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
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                    "gAMA" -> assertArrayEquals(ByteBuffer.allocate(4).putInt(45_455).array(), payload)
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
        val prefix = if (srgb) listOf("IHDR", "sRGB", "gAMA") else listOf("IHDR", "cICP")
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
        val label = if (srgb) "sRGB" else "PQ"
        fun sample(x: Int, y: Int, vararg expected: Int) {
            for (channel in 0..2) {
                val actual = samples.getShort(y * stride + 1 + (x * channels + channel) * 2).toInt() and 65_535
                assertEquals("$label ($x,$y) channel $channel", expected[channel].toDouble(),
                    actual.toDouble(), if (srgb) 4.0 else 2.0)
            }
        }
        if (whitePoint == RegularHdrWhitePoint.EIGHT) {
            // The same Strong revision and grade, with the independently calculated 8× white samples.
            sample(31, 26, 43990, 40874, 37417)
            sample(13, 27, 26937, 24938, 22719)
            sample(17, 22, 40560, 37668, 34461)
            return
        }
        if (srgb) {
            check(whitePoint == RegularHdrWhitePoint.TWO) { "Unexpected SDR sample reference" }
            // Same revised bracket and named grade as HdrNamedDelivery's 2× white reference.
            sample(31, 26, 46412, 43138, 39505)
            sample(13, 27, 27348, 25322, 23074)
            sample(17, 22, 42306, 39300, 35965)
            return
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
        @Volatile var acknowledged = 0L
            private set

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
                "Completion acknowledged" -> {
                    check(acknowledged == 0L)
                    acknowledged = SystemClock.elapsedRealtime()
                }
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

    private class EncodedStage(
        val file: File, val id: Pair<Long, Long>, length: Int
    ) : java.io.Closeable {
        private val original = ByteArray(length)
        private val stream = FileInputStream(file)
        var unlinked = false
            private set

        private fun stat(phase: String, links: Long) {
            val value = Os.fstat(stream.fd)
            check(OsConstants.S_ISREG(value.st_mode)) { "$phase expected regular file" }
            check((value.st_dev to value.st_ino) == id) { "$phase descriptor changed" }
            check(value.st_nlink.toLong() == links) { "$phase expected $links links, got ${value.st_nlink}" }
            check(value.st_size == original.size.toLong()) {
                "$phase expected ${original.size} bytes, got ${value.st_size}"
            }
        }

        private fun read(destination: ByteArray) {
            check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
            stream.channel.position(0L)
            DataInputStream(stream).readFully(destination)
            check(stream.read() == -1) { "Encoded stage grew" }
        }

        fun capture() {
            stat("Stage entry", 1L)
            read(original)
            stat("Encoded EOF", 1L)
        }

        fun observeUnlink() {
            check(!unlinked)
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Stage path not absent" }
            stat("Writer returned", 0L)
            unlinked = true
        }

        fun confirm(): ByteArray {
            check(unlinked) { "Missing terminal stage callback" }
            stat("Retired descriptor", 0L)
            val actual = ByteArray(original.size)
            read(actual)
            check(actual.contentEquals(original)) { "Retired stage bytes changed" }
            stat("Retired EOF", 0L)
            check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Stage path reappeared" }
            return original
        }

        override fun close() {
            val descriptor = stream.fd
            stream.close()
            check(!descriptor.valid()) { "Encoded stage descriptor still open" }
        }
    }

    private inner class Scope(val root: File, val storage: Context) {
        private val rootKey = key(root, true)
        private val cache = File(root, "cache")
        private val cacheKey = key(cache, true)
        private val files = File(root, "files")
        private val filesKey = key(files, true)
        private var staged: EncodedStage? = null
        private var stages = 0
        private var ended = false
        private var baseline: Map<File, Pair<Long, Long>>? = null
        private var fingerprints = emptyMap<File, String>()
        private var track = false
        var sidecar: String? = null

        private fun fingerprint(file: File): String {
            val id = key(file, false)
            val size = file.length()
            val digest = if (size == 0L) NativeWorkFiles.digest(ByteArray(0))
                else NativeWorkFiles.digest(file, NativeWorkFiles.MAX_REGULAR_BYTES)
            check(key(file, false) == id && file.length() == size)
            return digest
        }

        private fun json(file: File, limit: Long): org.json.JSONObject {
            val id = key(file, false)
            val size = file.length()
            check(size in 1L..limit)
            val bytes = ByteArray(size.toInt())
            DataInputStream(FileInputStream(file)).use {
                it.readFully(bytes)
                check(it.read() == -1)
            }
            check(key(file, false) == id)
            return org.json.JSONObject(String(bytes, Charsets.UTF_8))
        }

        private fun verifyNext(tree: Map<File, Pair<Long, Long>>, next: NativeWorkState?, extraEdit: Boolean) {
            val previous = checkNotNull(baseline)
            val native = NativeWorkFiles(storage)
            val catalog = native.catalog
            if (next == null) {
                check(tree == previous) { "Receipt inventory changed" }
            } else {
                // Only this publication may rotate the sole catalog. All named inputs stay fixed.
                val active = json(catalog, NativeWorkFiles.MAX_INDEX_BYTES).getJSONObject("active")
                check(active.getString("id") == next.id)
                val hash = active.getString("manifest")
                val manifest = native.manifest(hash)
                check(manifest in tree && manifest !in previous)
                native.verify(manifest, manifest.length(), hash, NativeWorkFiles.MAX_INDEX_BYTES)
                val body = json(manifest, NativeWorkFiles.MAX_INDEX_BYTES)
                val photo = checkNotNull(next.regular)
                val regular = body.getJSONObject("regular")
                check(body.getString("id") == next.id && regular.getString("owner") == photo.ownerId)
                check(regular.getLong("contentRevision") == photo.contentRevision)
                val document = regular.getJSONObject("document")
                val docHash = document.getString("sha")
                val record = native.record(docHash)
                native.verify(record, document.getLong("bytes"), docHash, NativeWorkFiles.MAX_REGULAR_BYTES)
                check(record in tree && (record !in previous) == extraEdit)
                val additions = if (extraEdit) setOf(manifest, record) else setOf(manifest)
                check(tree.keys - previous.keys == additions && previous.keys.all { it in tree })
                check(previous.all { (path, id) -> path == catalog || tree[path] == id })
            }
            check(fingerprints.all { (path, digest) ->
                (next != null && path == catalog) ||
                    fingerprint(path) == digest
            }) { "Private input bytes changed" }
        }

        fun verify() {
            check(storage.dataDir == root && key(root, true) == rootKey)
            check(storage.filesDir == files && key(files, true) == filesKey)
            check(storage.cacheDir == cache && key(cache, true) == cacheKey)
            check(checkNotNull(root.list()).toSet() == setOf("files", "cache"))
        }

        @Synchronized
        fun boundary(open: Boolean) {
            check(!ended) { "Callback after bracket shutdown" }
            verify()
            val children = checkNotNull(cache.listFiles())
            if (open) {
                check(staged == null && stages < 2)
                check(children.size == 1) { "Stage count expected=1 actual=${children.size}" }
                val file = children.single()
                check(file.name.startsWith("gz-image-") && file.name.endsWith(".tmp"))
                val id = key(file, false)
                val length = file.length()
                check(length in 1L..131_072L) { "Encoded length expected 1..131072, got $length" }
                val pin = EncodedStage(file, id, length.toInt())
                try {
                    pin.capture()
                    check(key(file, false) == id && file.length() == length) { "Encoded stage changed" }
                    verify()
                    staged = pin
                } catch (error: Throwable) {
                    pin.use { throw error }
                }
            } else {
                check(children.isEmpty()) { "Stage count expected=0 actual=${children.size}" }
                checkNotNull(staged) { "Missing stage" }.observeUnlink()
                verify()
            }
        }

        // The failure callback may run on Main. Compare the retained bytes on the test thread.
        @Synchronized
        fun confirmRetirement(attempt: Int): ByteArray {
            val pin = checkNotNull(staged) { "No pinned stage for attempt $attempt" }
            staged = null
            val encoded = pin.use {
                check(!ended && attempt == stages + 1)
                verify()
                check(checkNotNull(cache.list()).isEmpty()) { "Unexpected cache residue" }
                it.confirm()
            }
            // The inode number is reusable from here. Inventory and content checks still apply.
            stages++
            return encoded
        }

        @Synchronized
        fun endObservations() {
            ended = true
            val pin = staged
            staged = null
            pin?.use { throw AssertionError("Unconfirmed stage at shutdown") }
        }

        @Synchronized
        fun settled(
            attempts: Int, capture: Boolean = false, pending: Boolean = false,
            receipts: Boolean = false, next: NativeWorkState? = null, extraEdit: Boolean = false
        ) {
            verify()
            check(staged == null && stages == attempts) { "Retired stages expected=$attempts actual=$stages" }
            check(checkNotNull(cache.list()).isEmpty()) { "Unexpected cache residue" }
            val directory = File(files, "pending-exports")
            key(directory, true)
            val journal = File(directory, "PHOTO.json")
            val expected = mutableSetOf<File>()
            if (pending) expected.add(journal)
            val resolution = File(directory, "native-resolutions.json")
            val disposition = sidecar
            if (disposition != null) expected.add(resolution)
            check(checkNotNull(directory.listFiles()).toSet() == expected) { "Unexpected journal inventory" }
            if (pending) key(journal, false)
            if (disposition != null) {
                val state = json(resolution, 2048L)
                if (disposition.isEmpty()) check(state.length() == 0) { "Old resolution remained" }
                else {
                    check(pending && state.length() == 1 && state.getString("PHOTO") == disposition)
                    val stored = json(journal, 2_000_000L)
                    check(stored.getString("id") == disposition && stored.getBoolean("restoreNativeDraft"))
                }
                if (pending && disposition.isEmpty()) check(!json(journal, 2_000_000L).getBoolean("restoreNativeDraft"))
            }
            val tree = root.walkTopDown().onFail { _, error -> throw error }.filterNot { it in expected }.associateWith {
                check(!Files.isSymbolicLink(it.toPath()))
                key(it, it.isDirectory)
            }
            verify()
            if (capture) {
                check(attempts == 0 && baseline == null)
                track = receipts
            } else if (track) {
                verifyNext(tree, next, extraEdit)
            } else check(tree == checkNotNull(baseline)) { "Private inventory changed" }
            if (capture || next != null) {
                if (track) fingerprints = tree.keys.filter { !it.isDirectory }.associateWith {
                    fingerprint(it)
                }
                verify()
                baseline = tree
            }
        }
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Bracket fixture: $reason")
    }

    private class CommandFrame(val row: SemanticsNode, dialog: Boolean, touch: Boolean) {
        private val parents = generateSequence(row.parent) { it.parent }.toList()
        private val popup = checkNotNull(parents.singleOrNull {
            if (dialog) isDialog().matches(it) else SemanticsProperties.IsPopup in it.config
        }) {
            if (dialog) "Expected one SDR dialog" else "Expected one options popup"
        }
        private val owner = checkNotNull(parents.singleOrNull {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        }) { "Expected one vertical menu" }
        private val axis = owner.config[SemanticsProperties.VerticalScrollAxisRange]
        private val root = checkNotNull(row.root) { "Lost command root" }
        val scrollBy = checkNotNull(owner.config.getOrNull(SemanticsActions.ScrollByOffset)) {
            "Missing menu scroll action"
        }
        val offset = axis.value()
        val maximum = axis.maxValue()
        val viewport = owner.boundsInRoot
        val scaledWidth = viewport.width
        val naturalWidth = owner.size.width
        val clip = row.boundsInRoot
        val size = row.size
        val origin = row.positionInRoot
        val right = origin.x + size.width
        val bottom = origin.y + size.height
        val fits = origin.y >= viewport.top && bottom <= viewport.bottom

        init {
            check(parents.indexOf(owner) < parents.indexOf(popup)) { "Scroll owner outside popup" }
            check(!axis.reverseScrolling) { "Unexpected reverse menu" }
            check(maximum.isFinite() && offset in 0f..maximum) { "Invalid menu range" }
            for (node in listOf(row, owner, popup)) {
                check(node.layoutInfo.isAttached) { "Detached command hierarchy" }
                check(node.layoutInfo.isPlaced) { "Unplaced command hierarchy" }
                check(node.root === root) { "Different command root" }
            }
            check(SemanticsProperties.Disabled !in row.config) { "Disabled command" }
            if (touch) check(row.config.getOrNull(SemanticsActions.OnClick)?.action != null) { "Missing command action" }
        }

        fun requireOwner(first: CommandFrame) {
            fun same(a: SemanticsNode, b: SemanticsNode) = a.id == b.id && a.layoutInfo === b.layoutInfo
            check(root === first.root) { "Command root changed" }
            check(same(popup, first.popup)) { "Popup changed" }
            check(same(owner, first.owner)) { "Menu changed" }
            check(same(row, first.row)) { "Command changed" }
        }

        fun requireSame(first: CommandFrame) {
            requireOwner(first)
            check(size == first.size) { "Command dimensions changed" }
            check(viewport == first.viewport) { "Menu viewport changed" }
            check(maximum == first.maximum) { "Menu range changed" }
        }

        fun request(): Float {
            check(size.width > 0 && size.height > 0) { "Empty command" }
            check(origin.x >= viewport.left && right <= viewport.right) { "Command clipped horizontally" }
            check(viewport.height >= size.height) { "Command taller than menu" }
            if (fits) return 0f
            val center = origin.y + size.height / 2f
            val delta = (center - viewport.center.y).coerceIn(-offset, maximum - offset)
            check(delta.isFinite() && delta != 0f) { "Clipped command has no scroll range" }
            return delta
        }
    }

    private inner class Host(
        val storage: Context, private val scope: Scope, private val whitePoint: RegularHdrWhitePoint?
    ) {
        private val srgb = whitePoint != null
        private var frozenSrgb: ByteArray? = null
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
        private lateinit var checkpoint: Pair<NativeWorkCatalog, NativeWorkState>
        private var ordinary = 0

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
                        actionProbe.value?.let { (owner, request) ->
                            com.greenezone.gzphotoeditor.ui.PhotoExportDialogs(owner, request.source, null,
                                request.edits, false, "", owner.recoveredOwnerId)
                        }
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

        fun frames(phase: String, idle: Boolean = true, cutoff: Long = deadline) {
            var firstNs: Long? = null
            var latestNs: Long? = null
            var duplicates = 0
            var step = "entry"
            try {
                remaining(phase, cutoff)
                healthy(phase)
                step = "delivery"
                bounded("$phase frame delivery", cutoff) {
                    withContext(AndroidUiDispatcher.Main) {
                        fun checkpoint(at: String) {
                            step = at
                            coroutineContext.ensureActive()
                            remaining("$phase $at", cutoff)
                            healthy(phase)
                            remaining("$phase $at", cutoff)
                        }
                        checkpoint("snapshot")
                        Snapshot.sendApplyNotifications()
                        checkpoint("first frame")
                        val first = withFrameNanos { it }
                        firstNs = first
                        latestNs = first
                        while (true) {
                            checkpoint("next frame")
                            val next = withFrameNanos { it }
                            latestNs = next
                            if (next == first) duplicates++
                            check(next >= first) { "$phase frame regressed firstNs=$first latestNs=$next" }
                            checkpoint("frame returned")
                            if (next > first) {
                                measured("$phase frame order", cutoff) {
                                    term("next frame", ">$first", next, next > first)
                                }
                                break
                            }
                            // The same vsync may be delivered twice. Suspend even if the
                            // frame clock returns immediately. Never renew the caller's cutoff.
                            step = "duplicate pause"
                            kotlinx.coroutines.delay(minOf(16L, remaining("$phase duplicate pause", cutoff)))
                        }
                    }
                }
                step = "private idle"
                if (idle) bounded("$phase private idle", cutoff) { engine.awaitIdle() }
                step = "return"
                healthy(phase)
                remaining(phase, cutoff)
            } catch (error: Throwable) {
                if (error !is CancellationException || error is TimeoutCancellationException) {
                    val left = cutoff - SystemClock.elapsedRealtime()
                    error.addSuppressed(AssertionError("$phase frames step=$step firstNs=$firstNs " +
                        "latestNs=$latestNs duplicates=$duplicates leftMs=$left"))
                }
                throw error
            }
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

        // The options popup owns one verticalScroll. Await its consumed offset once instead of
        // looping on asynchronous scroll requests. Keep the project-list route independent.
        private fun tapCommand(phase: String, match: SemanticsMatcher) {
            reveal(phase, match, dialog = false, touch = true)
        }

        private fun reveal(phase: String, match: SemanticsMatcher, dialog: Boolean, touch: Boolean) {
            var base: CommandFrame? = null
            await("Find $phase") { evidence ->
                evidence.sample {
                    val nodes = read("commands") { compose.onAllNodes(match).fetchSemanticsNodes() }
                    term("commands", 1, nodes.size)
                    nodes.singleOrNull()?.let { row ->
                        val ready = SemanticsProperties.Disabled !in row.config
                        term("enabled", true, ready)
                        if (ready) {
                            val frame = read("scroll hierarchy") { CommandFrame(row, dialog, touch) }
                            base?.let { frame.requireOwner(it) }
                            // Material's entrance scale transforms the clip but not the layout size.
                            term("menu width", frame.naturalWidth, frame.scaledWidth,
                                frame.naturalWidth > 0 && frame.scaledWidth == frame.naturalWidth.toFloat())
                            base = frame
                        }
                    }
                }
            }
            val first = checkNotNull(base)
            val start = SystemClock.elapsedRealtime()
            val evidence = Readings("Reveal $phase", deadline)
            var delta = 0f
            evidence.guard {
                bounded("Reveal $phase") {
                    withContext(AndroidUiDispatcher.Main) {
                        evidence.step = "inspect menu"
                        remaining("Inspect $phase")
                        val root = checkNotNull(first.row.root) { "Lost command root" }
                        val rows = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                            .filter { match.matches(it) }
                        val row = checkNotNull(rows.singleOrNull()) { "Command missing or duplicated" }
                        val before = CommandFrame(row, dialog, touch)
                        before.requireSame(first)
                        check(before.offset == first.offset) { "Menu moved before reveal" }
                        check(before.origin == first.origin) { "Command moved before reveal" }
                        evidence.sample {
                            term("offset", "initial", before.offset, true)
                            term("viewport top", "initial", before.viewport.top, true)
                            term("viewport bottom", "initial", before.viewport.bottom, true)
                            term("row top", "initial", before.origin.y, true)
                            term("row bottom", "initial", before.bottom, true)
                            term("row left", "initial", before.origin.x, true)
                            term("row right", "initial", before.right, true)
                            term("viewport left", "initial", before.viewport.left, true)
                            term("viewport right", "initial", before.viewport.right, true)
                            delta = read("calculate scroll") { before.request() }
                            term("requested", "pixels", delta, true)
                        }
                        if (delta != 0f) {
                            evidence.step = "scroll entry"
                            remaining("Scroll $phase")
                            evidence.step = "scroll suspended"
                            val consumed = before.scrollBy(Offset(0f, delta))
                            check(evidence.sample {
                                term("elapsed ms", "since reveal", SystemClock.elapsedRealtime() - start, true)
                                term("horizontal", 0f, consumed.x, consumed.x == 0f)
                                term("vertical", delta, consumed.y, consumed.y * delta > 0f &&
                                    kotlin.math.abs(consumed.y - delta) <= 0.5f)
                            }) { "Menu did not consume requested movement" }
                            evidence.step = "scroll returned"
                            remaining("Scrolled $phase")
                        }
                    }
                }
                evidence.step = "settle menu"
                frames("Revealed $phase")
                val exact = SemanticsMatcher("same visible $phase command") { row ->
                    if (!match.matches(row)) false else {
                        val after = evidence.read("verify command ownership") { CommandFrame(row, dialog, touch) }
                        after.requireSame(first)
                        val travel = after.offset - first.offset
                        val movement = first.origin.y - after.origin.y
                        check(evidence.sample {
                            term("elapsed ms", "since reveal", SystemClock.elapsedRealtime() - start, true)
                            term("travel", delta, travel, if (delta == 0f) travel == 0f
                                else travel * delta > 0f && kotlin.math.abs(travel - delta) <= 0.5f)
                            term("row travel", travel, movement, movement == travel)
                            term("row x", first.origin.x, after.origin.x)
                            term("in viewport", true, after.fits)
                            term("clip left", after.origin.x, after.clip.left)
                            term("clip top", after.origin.y, after.clip.top)
                            term("clip right", after.right, after.clip.right)
                            term("clip bottom", after.bottom, after.clip.bottom)
                        }) { "Command not fully revealed" }
                        remaining("Measured $phase")
                        true
                    }
                }
                evidence.step = "display"
                val node = compose.onNode(exact)
                node.assertIsDisplayed()
                if (touch) {
                    node.assertIsEnabled()
                    evidence.step = "touch"
                    remaining("Touch $phase")
                    node.performTouchInput {
                        remaining("Inject $phase")
                        click(center)
                    }
                    evidence.step = "touch returned"
                    remaining("Touched $phase")
                } else remaining("Displayed $phase")
            }
            if (touch) frames("Touched $phase")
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
            previous: NativeWorkCatalog, expected: NativeWorkState, reopen: Boolean, replacement: Boolean = false
        ): Pair<NativeWorkCatalog, NativeWorkState> {
            val phase = if (replacement) "B replacement" else if (reopen) "Named reopen" else "Save checkpoint"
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
                            val wanted = if (replacement) saved.copy(ownerId = work.id, sourceId = work.id)
                                else saved.copy(ownerId = photo.ownerId)
                            if (reopen) term("independent rotation", !replacement, photo.ownerId != work.id)
                            term("bound owner", true, photo.ownerId == wanted.ownerId)
                            photoFields(photo, wanted)
                            term("work", true, work == expected.copy(id = work.id, regular = wanted))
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
            tapCommand("Save project", hasTestTag("workspace-command-save") and hasText("Save project"))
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
            tapCommand("Open project…", hasTestTag("workspace-command-open_project") and hasText("Open project…"))
            tap(name, scroll = true)
            tap("Open project")
            val opened = checkPoint(saved.first, saved.second, true)
            checkpoint = opened
            proof = { cutoff ->
                stable(this, checkpoint.first, checkpoint.second, cutoff)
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
            term("ordinary launches", ordinary, pickers.ordinaryLaunches)
            term("package originals", false, pickers.packageOriginalsReady)
            term("package request", false, pickers.packageDestinationReady)
            trace.observe(this, attempts)
        }

        private fun dispatch(
            plates: Plates, request: PhotoExportRequest, owner: String, prior: PendingExport? = null,
            restore: Boolean = true
        ): PendingExport {
            val retry = prior != null
            val attempt = if (retry) 2 else 1
            val uri = if (retry) plates.output.uri else plates.alias
            await("Picker $attempt") { evidence -> evidence.sample { picker(true, attempt, attempt - 1) } }
            val pending = checkNotNull(journal.read(ExportWorkspace.PHOTO))
            val wanted = PendingExport(ExportWorkspace.PHOTO, pending.id, PendingExportPhase.PICKING,
                "image/png", if (srgb) "GZEditorPro_HDR_to_SDR.png" else "GZEditorPro_16bit.png",
                request.encode(), nativeOwnerId = owner,
                restoreNativeDraft = restore)
            val evidence = Readings("Frozen picker $attempt", deadline)
            evidence.guard {
                evidence.sample {
                    if (prior != null) term("request ID rotated", true, prior.id != pending.id)
                    requestFields(wanted, pending)
                }
                check(pending == wanted) { if (srgb) "Wrong sRGB request" else "Wrong PQ request" }
                check(PhotoExportRequest.decode(pending) == request)
                if (prior != null) check(prior.id != pending.id &&
                    prior.copy(id = pending.id, restoreNativeDraft = restore) == pending) {
                    "Retry did not rotate the exact frozen request"
                }
            }
            checkNotNull(proof)(deadline)
            plates.verify()
            if (!restore) {
                check(retry && scope.sidecar == prior?.id)
                scope.sidecar = ""
            }
            scope.settled(attempt - 1, pending = true)
            remaining("Submit $attempt")
            onMain {
                measured("Picker return $attempt") { picker(true, attempt, attempt - 1) }
                if (srgb) check(!pickers.expectHdrSdrDestination) { "SDR picker expectation not consumed" }
                trace.arm(pending, uri, retry)
                if (retry) plates.output.transfer()
                remaining("Dispatch $attempt")
                pickers.deliverDestination(uri)
            }
            remaining("Dispatched $attempt")
            await("Writer $attempt") { evidence -> evidence.sample { picker(false, attempt, attempt) } }
            remaining("Confirm stage $attempt")
            val bytes = scope.confirmRetirement(attempt)
            if (srgb) {
                if (!retry) {
                    check(frozenSrgb == null)
                    frozenSrgb = bytes
                } else check(bytes.contentEquals(checkNotNull(frozenSrgb))) { "Retry changed encoded bytes" }
            }
            remaining("Retired stage $attempt")
            return pending
        }

        private val receiptTag = hasTestTag("regular-export-completion")
        private val success = hasText(if (srgb) "Saved 61 × 62 · Tone-mapped SDR · 16-bit PNG • Original unchanged"
            else "Saved 61 × 62 · HDR PQ · 16-bit PNG • Original unchanged")
        private val earlier = hasText("Earlier export saved • Original unchanged")
        private val warning = "Retry uses the photo and edits from the earlier export request."

        // Both layouts put chromeNotice directly beside workspace-header. The HDR labels
        // are inside their own Row. Count ALL direct Text siblings, including unrelated notices.
        private fun receipt(phase: String, matching: Boolean, transient: Boolean, expiry: Long? = null) {
            val acknowledged = trace.acknowledged
            val cutoff = when {
                transient -> minOf(deadline, acknowledged + 4500L)
                expiry != null -> minOf(deadline, expiry + 1000L)
                else -> deadline
            }
            val evidence = Readings(phase, cutoff)
            val expect = matching || transient
            val wanted = if (matching) success and receiptTag else earlier
            val header = hasTestTag("workspace-header")
            val textOrHeader = SemanticsMatcher("header, notices and marker") { node ->
                SemanticsProperties.Text in node.config || header.matches(node) || receiptTag.matches(node)
            }
            evidence.guard {
                check(acknowledged > 0L)
                evidence.step = "settle private composition"
                remaining(phase, cutoff)
                frames(phase, cutoff = cutoff)
                remaining(phase, cutoff)
                // Exactly one verdict after the two frames and idle. Never poll past a wrong frame.
                val matched = evidence.sample {
                    val now = SystemClock.elapsedRealtime()
                    term("ms after acknowledgment", ">=0", now - acknowledged, now >= acknowledged)
                    if (expiry != null) term("ms after expiry", "0..999", now - expiry, now - expiry in 0L..999L)
                    val nodes = read("unmerged header and text") {
                        compose.onAllNodes(textOrHeader, useUnmergedTree = true).fetchSemanticsNodes()
                    }
                    val headers = nodes.filter { header.matches(it) }
                    term("headers", 1, headers.size)
                    val anchor = headers.singleOrNull()
                    val panel = read("header layout") { anchor?.layoutInfo?.parentInfo }
                    term("header placed", true, anchor?.layoutInfo?.isPlaced)
                    term("panel placed", true, panel?.isPlaced)
                    val slots = read("notice siblings") {
                        nodes.filter {
                            panel != null && it.layoutInfo.parentInfo === panel &&
                                SemanticsProperties.Text in it.config
                        }
                    }
                    val slot = slots.singleOrNull()
                    term("notice slots", if (expect) 1 else 0, slots.size)
                    term("current text", if (matching) 1 else 0, nodes.count { success.matches(it) })
                    term("current marker", if (matching) 1 else 0, nodes.count { receiptTag.matches(it) })
                    term("earlier text", if (!matching && transient) 1 else 0, nodes.count { earlier.matches(it) })
                    term("one owned target", expect, slot != null && wanted.matches(slot))
                    if (expect && slot != null) {
                        term("one text value", 1, slot.config.getOrNull(SemanticsProperties.Text)?.size)
                        term("notice marker", matching, receiptTag.matches(slot))
                        term("notice placed", true, slot.layoutInfo.isPlaced)
                    }
                    if (anchor != null) term("header visible", true, read("header visibility") {
                        compose.onNode(header, useUnmergedTree = true).isDisplayed()
                    })
                    if (expect && slot != null && wanted.matches(slot)) {
                        term("notice visible", true, read("notice visibility") {
                            compose.onNode(wanted, useUnmergedTree = true).isDisplayed()
                        })
                    }
                }
                check(matched) { "First settled receipt mismatch: $phase" }
                healthy(phase)
                remaining(phase, cutoff)
            }
        }

        private fun advance(
            phase: String, photo: NativeRegularState, attempts: Int, replacement: Boolean = false,
            extraEdit: Boolean = false
        ) {
            val previous = checkpoint
            val expected = previous.second.copy(regular = photo)
            val next = checkPoint(previous.first, expected, reopen = replacement, replacement = replacement)
            val latest = next.first
            val old = previous.first
            check(latest.revision == old.revision + 1L && latest.drafts == old.drafts &&
                latest.route == old.route && latest.retiredOwnerIds == old.retiredOwnerIds) {
                "$phase changed unrelated work"
            }
            check(latest.active?.ref?.id == next.second.id)
            checkpoint = next
            checkNotNull(proof)(deadline)
            scope.settled(attempts, pending = attempts == 1, next = next.second, extraEdit = extraEdit)
            remaining(phase)
        }

        private fun selectOther(plates: Plates, current: NativeRegularState, pending: PendingExport) {
            val image = checkNotNull(plates.alternate)
            image.verify()
            options()
            tapCommand("Open 16-bit PNG…", hasTestTag("workspace-command-open_media") and hasText("Open 16-bit PNG…"))
            await("B ordinary picker") { evidence ->
                evidence.sample {
                    term("input ready", true, pickers.inputReady)
                    term("ordinary launch", 1, pickers.ordinaryLaunches)
                    term("no destination", false, pickers.destinationReady)
                    term("destination launches", 1, pickers.destinationLaunches)
                    term("bracket", false, pickers.bracketReady)
                    term("package", false, pickers.packageDestinationReady || pickers.packageOriginalsReady)
                    trace.observe(this, 1)
                }
            }
            checkNotNull(proof)(deadline)
            scope.settled(1, pending = true)
            measured("Previous export before B") {
                requestFields(pending, read("journal") { journal.read(ExportWorkspace.PHOTO) })
            }
            onMain {
                remaining("B picker delivery")
                check(pickers.inputReady && pickers.ordinaryLaunches == 1 && !pickers.destinationReady)
                ordinary = 1
                pickers.deliverInput(image.uri, RegularFixtureInput.ORDINARY)
            }
            remaining("B picker returned")
            val blank = EditDocument()
            val original = NativeRegularState(current.ownerId, current.ownerId, 0L, current.contentRevision + 1L,
                image.uri, blank, blank, blank, blank, EditHistory(), null,
                checkNotNull(plates.alternateIdentity), RegularPrecisionFormat.PNG16)
            scope.sidecar = pending.id
            advance("B published", original, 1, replacement = true)
            show("B Exposure", hasContentDescription("Adjust Exposure"), action = true)
            val bound = checkNotNull(checkpoint.second.regular)
            check(bound.ownerId != current.ownerId && bound.uri == image.uri && bound.uri != current.uri)
            image.verify()
        }

        private fun changeExposure(current: NativeRegularState) {
            val control = show("A exposure", hasContentDescription("Adjust Exposure"), action = true)
            remaining("A exposure dispatch")
            control.performSemanticsAction(SemanticsActions.SetProgress) { set ->
                remaining("A exposure callback")
                check(set(.5f)) { "Exposure did not handle +0.50" }
            }
            frames("Exposure applied")
            val document = current.document.copy(grade = current.document.grade.copy(exposure = .5f))
            check(document != current.document)
            val changed = current.copy(document = document, history = current.history.checkpoint(current.document, document),
                contentRevision = current.contentRevision + 1L)
            advance("Edited A committed", changed, 1, extraEdit = true)
            show("A edited exposure", hasContentDescription("Adjust Exposure"), action = true)
        }

        private fun historyNeighbor(current: NativeRegularState) {
            val edited = checkNotNull(checkpoint.second.regular)
            val (original, undone) = checkNotNull(edited.history.undo(edited.document))
            check(original == current.document)
            tap("Undo exposure", hasContentDescription("Undo"))
            val restored = edited.copy(document = original, history = undone, contentRevision = edited.contentRevision + 1L)
            advance("Undo acknowledged", restored, 2)
            receipt("Undo matches saved A", matching = true, transient = false)
            val (changed, redone) = checkNotNull(undone.redo(original))
            check(changed == edited.document && redone == edited.history)
            tap("Redo exposure", hasContentDescription("Redo"))
            advance("Redo acknowledged", edited.copy(contentRevision = restored.contentRevision + 1L), 2)
            receipt("Redo hides saved A", matching = false, transient = false)
        }

        private fun prompt(phase: String, reason: String, different: Boolean) {
            val dialog = hasAnyAncestor(isDialog())
            val message = if (different) warning + "\n\n" + reason else reason
            show("$phase recovery", hasText("Resume export") and dialog)
            show("$phase exact explanation", hasText(message) and dialog)
            show("$phase Retry", hasText("Retry export") and dialog, action = true)
            measured("$phase warning ownership") {
                term("warning", if (different) 1 else 0, read("warning occurrences") {
                    compose.onAllNodes(hasText(warning, substring = true)).fetchSemanticsNodes().size
                })
                term("premature receipt", 0, read("notices") {
                    compose.onAllNodes(success or earlier or receiptTag).fetchSemanticsNodes().size
                })
            }
        }

        private val actionProbe = androidx.compose.runtime.mutableStateOf<
            Pair<com.greenezone.gzphotoeditor.ui.PhotoExportController, PhotoExportRequest>?>(null)

        // Only the SAME receipt case. Neither this private journal nor this controller owns a picker.
        private fun recoveryControls(plates: Plates, request: PhotoExportRequest, ownerId: String) {
            remaining("Isolated PHOTO recovery")
            scope.verify()
            val root = Files.createTempDirectory(storage.filesDir.toPath(), "photo-actions-").toFile()
            val rootId = key(root, true)
            val dir = Files.createDirectory(root.toPath().resolve("pending-exports")).toFile()
            val dirId = key(dir, true)
            val reader = PendingExportJournal(root)
            val writer = PendingExportJournal(root)
            val destination = plates.output.uri
            val reports = mutableListOf<String>()
            fun verify(expected: PendingExport?) {
                remaining("PHOTO recovery snapshot")
                scope.verify()
                check(key(root, true) == rootId && key(dir, true) == dirId)
                check(reader.readPhotoRecovery() == expected && writer.readPhotoRecovery() == expected)
                check(journal.readPhotoRecovery() == null)
                measured("No host picker or writer") { picker(false, 0, 0) }
            }
            fun begin(): PendingExport {
                verify(null)
                val p = writer.begin(ExportWorkspace.PHOTO, "image/png", "GZEditorPro_16bit.png",
                    request.encode(), nativeOwnerId = ownerId)
                check(p == PendingExport(ExportWorkspace.PHOTO, p.id, PendingExportPhase.PICKING,
                    "image/png", "GZEditorPro_16bit.png", request.encode(), nativeOwnerId = ownerId))
                verify(p)
                return p
            }
            fun controller() = com.greenezone.gzphotoeditor.ui.PhotoExportController(
                storage, CoroutineScope(dispatcher), reader, true) { reports.add(it) }
            fun rotated(old: PendingExport, next: PendingExport) {
                check(next.id != old.id && next == old.copy(id = next.id,
                    phase = PendingExportPhase.PICKING, destination = null))
                verify(next)
            }
            fun stale(old: PendingExport, current: PendingExport?) {
                check(reader.retryPhotoRecovery(old) == null)
                verify(current)
                check(!reader.discardPhotoRecovery(old))
                verify(current)
            }

            // Successful writer cleanup still uses the original claim after the copy transition.
            val claim = checkNotNull(writer.claim(begin(), destination))
            val copying = writer.copying(claim)
            check(copying == claim.copy(phase = PendingExportPhase.COPYING))
            stale(claim, copying)
            check(writer.discard(claim))
            verify(null)

            // Reverse order. Committing Retry or Discard first defeats a late picker claim.
            for (retry in listOf(true, false)) {
                val old = begin()
                val next = if (retry) checkNotNull(reader.retryPhotoRecovery(old)).also { rotated(old, it) }
                else {
                    check(reader.discardPhotoRecovery(old))
                    null
                }
                check(writer.claim(old, destination) == null)
                stale(old, next)
                if (next != null) check(writer.discardPhotoRecovery(next))
                verify(null)
            }

            // A recovery choice can also win after the destination is claimed but before copying.
            for (retry in listOf(true, false)) {
                val picking = begin()
                val preparing = checkNotNull(writer.claim(picking, destination))
                check(preparing == picking.copy(phase = PendingExportPhase.PREPARING,
                    destination = destination.toString()))
                verify(preparing)
                val next = if (retry) checkNotNull(reader.retryPhotoRecovery(preparing)).also {
                    rotated(preparing, it)
                } else {
                    check(reader.discardPhotoRecovery(preparing))
                    null
                }
                verify(next)
                try {
                    writer.copying(preparing)
                    error("Late writer copied after PHOTO recovery retry=$retry")
                } catch (failure: java.io.IOException) {
                    if (failure.message != "Export request is no longer active") throw failure
                }
                verify(next)
                check(writer.failed(preparing) == null)
                verify(next)
                check(!writer.discard(preparing))
                verify(next)
                stale(preparing, next)
                if (next != null) check(reader.discardPhotoRecovery(next))
                verify(null)
            }

            // Restoration alone can change the effective snapshot while the PHOTO file stays put.
            val live = begin()
            val suppressed = live.copy(restoreNativeDraft = false)
            check(writer.suppressNativeRestore(live, ownerId) == suppressed)
            stale(live, suppressed)
            val renewed = checkNotNull(reader.retryPhotoRecovery(suppressed))
            rotated(suppressed, renewed)
            check(writer.discardPhotoRecovery(renewed))
            verify(null)

            val changed = "The export request changed. Review it before choosing again."
            val warningText = "The previous destination may contain an incomplete or already finished file. " +
                "Choose a new destination to retry with the saved edits."
            val dialog = hasAnyAncestor(isDialog())
            val retryButton = hasText("Retry export") and dialog
            val discardButton = hasText("Discard request") and dialog
            for (retryFirst in listOf(true, false)) {
                val label = if (retryFirst) "Stale Retry" else "Stale Discard"
                val picking = begin()
                val old = if (retryFirst) picking else checkNotNull(writer.claim(picking, destination))
                verify(old)
                reports.clear()
                val owner = controller()
                val token = checkNotNull(owner.recoveryId)
                check(owner.pending == old && owner.recoveredRequest == request && owner.launchId == null)
                onMain { actionProbe.value = owner to request }
                frames("$label mount")
                show("$label initial", hasText("Your export settings and edits were kept. " +
                    "Choose a destination to try again.") and dialog)
                val first = if (retryFirst) retryButton else discardButton
                val second = if (retryFirst) discardButton else retryButton
                val retained = checkNotNull(show("$label other", second, action = true)
                    .fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
                show(label, first, action = true)
                val preparing = if (retryFirst) checkNotNull(writer.claim(picking, destination)) else old
                check(preparing == picking.copy(phase = PendingExportPhase.PREPARING,
                    destination = destination.toString()))
                val writing = writer.copying(preparing)
                check(writing == preparing.copy(phase = PendingExportPhase.COPYING))
                val current = if (retryFirst) writing else checkNotNull(writer.failed(preparing)).also {
                    check(it == writing.copy(phase = PendingExportPhase.DESTINATION_UNCERTAIN))
                }
                verify(current)
                onMain { check(owner.recoveryId === token && owner.pending == old) }
                tap(label, first)
                show("$label warning", hasText(changed + "\n\n" + warningText) and dialog)
                show("$label Retry", retryButton, action = true)
                show("$label Discard", discardButton, action = true)
                onMain {
                    val fresh = checkNotNull(owner.recoveryId)
                    check(fresh !== token && owner.pending == current && owner.launchId == null)
                    check(owner.recoveryFailure(current) == changed && reports == listOf(changed))
                    check(retained())
                    check(owner.recoveryId === fresh && owner.pending == current && owner.launchId == null)
                    check(!owner.inProgress.value && reports == listOf(changed))
                }
                verify(current)
                tap("$label fresh choice", second)
                onMain {
                    check(!owner.recoveryVisible && !owner.inProgress.value && reports == listOf(changed))
                    if (retryFirst) {
                        check(owner.pending == null && owner.launchId == null)
                    } else {
                        val next = checkNotNull(owner.pending)
                        check(owner.launchId == next.id)
                        check(next.id != current.id && next == current.copy(id = next.id,
                            phase = PendingExportPhase.PICKING, destination = null))
                    }
                }
                if (!retryFirst) {
                    val next = checkNotNull(reader.readPhotoRecovery())
                    rotated(current, next)
                    onMain {
                        check(owner.pending == next && owner.launchId == next.id)
                        owner.consumeLaunch(next.id)
                        owner.onResult(next, androidx.activity.result.ActivityResult(
                            android.app.Activity.RESULT_CANCELED, null))
                        check(owner.pending == null && owner.launchId == null && !owner.recoveryVisible)
                        check(reports == listOf(changed, "Export canceled"))
                    }
                }
                verify(null)
                onMain { actionProbe.value = null }
                frames("$label release")
                await("$label release") { evidence -> evidence.sample {
                    term("remaining dialogs", 0, read("dialogs") {
                        compose.onAllNodes(isDialog()).fetchSemanticsNodes().size
                    })
                } }
            }

            // A replacement identity, unreadable bytes, and confirmed absence are distinct outcomes.
            val previous = begin()
            reports.clear()
            val held = controller()
            val firstId = checkNotNull(held.recoveryId)
            val replacement = checkNotNull(writer.retryPhotoRecovery(previous))
            rotated(previous, replacement)
            onMain {
                held.discard(previous)
                check(held.pending == replacement && held.recoveryId != null && held.recoveryId !== firstId)
                check(held.launchId == null && reports == listOf(changed))
            }
            verify(replacement)
            check(writer.discardPhotoRecovery(replacement))
            verify(null)
            val bad = File(dir, "PHOTO.json")
            val bytes = "{".toByteArray(Charsets.UTF_8)
            Files.write(bad.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)
            val badKey = key(bad, false)
            val unknown = "Could not check the export request. Check storage and the previous destination before trying again."
            check(runCatching { reader.readPhotoRecovery() }.exceptionOrNull() is java.io.IOException)
            onMain {
                val token = checkNotNull(held.recoveryId)
                held.retry(replacement)
                check(held.pending == replacement && held.recoveryVisible && held.recoveryId !== token)
                check(held.launchId == null && held.recoveryFailure(replacement) == unknown)
                check(reports == listOf(changed, unknown))
            }
            fun retireFile(file: File, id: Pair<Long, Long>, expected: ByteArray) {
                scope.verify()
                check(key(root, true) == rootId && key(dir, true) == dirId)
                check(key(file, false) == id && file.length() == expected.size.toLong())
                DataInputStream(FileInputStream(file)).use { input ->
                    expected.forEach { check(input.readByte() == it) }
                    check(input.read() == -1)
                }
                check(key(file, false) == id)
                Files.delete(file.toPath())
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
            retireFile(bad, badKey, bytes)
            verify(null)
            onMain {
                held.discard(replacement)
                check(held.pending == null && !held.recoveryVisible && held.launchId == null)
                check(reports == listOf(changed, unknown,
                    "The export request is no longer available. Check the previous destination before exporting again."))
            }
            verify(null)
            val sidecar = File(dir, "native-resolutions.json")
            check(checkNotNull(root.list()).toList() == listOf(dir.name))
            check(checkNotNull(dir.list()).toList() == listOf(sidecar.name))
            retireFile(sidecar, key(sidecar, false), "{}".toByteArray(Charsets.UTF_8))
            check(key(dir, true) == dirId)
            Files.delete(dir.toPath())
            check(key(root, true) == rootId)
            Files.delete(root.toPath())
            check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            scope.verify()
            remaining("PHOTO control retirement")
        }

        private fun armSrgbPicker() = onMain {
            remaining("Arm sRGB picker")
            check(!pickers.expectHdrSdrDestination) { "Prior SDR destination still armed" }
            check(!pickers.destinationReady) { "Prior destination still ready" }
            pickers.expectHdrSdrDestination = true
        }

        private val nativeLabel = hasText("Scene-linear HDR · ", substring = true)

        private fun exportSrgb() {
            show("Named native HDR", nativeLabel)
            options()
            tapCommand("Export SDR", hasTestTag("workspace-command-export_alternate") and
                hasText("Export tone-mapped SDR…"))
            val dialog = hasAnyAncestor(isDialog())
            val submit = hasTestTag("regular-hdr-sdr-export") and hasText("Export 16-bit PNG") and dialog
            val image = hasTestTag("regular-hdr-sdr-proof") and dialog
            val eight = whitePoint == RegularHdrWhitePoint.EIGHT
            val white = if (eight) {
                hasTestTag("regular-hdr-sdr-white-8") and hasText("8×") and dialog
            } else {
                check(whitePoint == RegularHdrWhitePoint.TWO)
                hasTestTag("regular-hdr-sdr-white-2") and hasText("2×") and dialog
            }
            fun selected(phase: String, match: SemanticsMatcher) {
                reveal(phase, match, dialog = true, touch = false)
                measured(phase) {
                    val node = read("choice") { compose.onNode(match).fetchSemanticsNode() }
                    term("selected", true, node.config.getOrNull(SemanticsProperties.Selected))
                }
            }
            // Wait for the default render before measuring this scrolling column.
            show("SDR export ready", submit, action = true)
            reveal("Editable source", hasText("Your scene-linear HDR project stays editable.") and dialog,
                dialog = true, touch = false)
            selected("PNG format", hasTestTag("regular-hdr-sdr-format-png") and hasText("PNG") and dialog)
            val profile = RegularWorkingProfile.SRGB
            selected("sRGB profile", hasTestTag("regular-hdr-sdr-profile-" + profile.token) and
                hasText(profile.label) and dialog)
            val defaultWhite = hasTestTag("regular-hdr-sdr-white-4") and hasText("4×") and dialog
            fun unselected(phase: String, match: SemanticsMatcher) = measured(phase) {
                val node = read("choice") { compose.onNode(match).fetchSemanticsNode() }
                term("selected", false, node.config.getOrNull(SemanticsProperties.Selected))
            }
            if (eight) {
                selected("Default 4× white", defaultWhite)
                unselected("Before 8× white", white)
            }
            reveal(if (eight) "Select 8× white" else "Select 2× white", white, dialog = true, touch = true)
            show("New SDR export ready", submit, action = true)
            selected(if (eight) "Selected 8× white" else "Selected 2× white", white)
            if (eight) unselected("After 4× white", defaultWhite)
            val proofLabel = if (eight) "SDR proof · 8× white" else "SDR proof · 2× white"
            reveal("SDR white proof", hasText(proofLabel) and dialog, dialog = true, touch = false)
            reveal("SDR image proof", image, dialog = true, touch = false)
            armSrgbPicker()
            tap("Export sRGB PNG", submit)
        }

        private fun openDeliveredSrgb(plates: Plates, current: NativeRegularState) {
            val image = plates.output
            val identity = image.deliveredIdentity()
            val blank = EditDocument()
            val expected = NativeRegularState(current.ownerId, current.ownerId, 0L, current.contentRevision + 1L,
                image.uri, blank, blank, blank, blank, EditHistory(), null, identity, RegularPrecisionFormat.PNG16)
            check(ordinary == 0) { "Unexpected prior input" }
            options()
            tapCommand("Open 16-bit PNG…", hasTestTag("workspace-command-open_media") and hasText("Open 16-bit PNG…"))
            fun Readings.input() {
                term("input ready", true, pickers.inputReady)
                term("ordinary launches", 1, pickers.ordinaryLaunches)
                term("destination ready", false, pickers.destinationReady)
                term("destination launches", 2, pickers.destinationLaunches)
                term("bracket", false, pickers.bracketReady)
                term("package originals", false, pickers.packageOriginalsReady)
                term("package request", false, pickers.packageDestinationReady)
                trace.observe(this, 2)
            }
            await("Open delivered PNG") { evidence -> evidence.sample { input() } }
            checkNotNull(proof)(deadline)
            scope.settled(2)
            plates.verify()
            check(journal.read(ExportWorkspace.PHOTO) == null) { "Export pending before sibling open" }
            onMain {
                measured("Deliver sRGB input") { input() }
                ordinary = 1
                remaining("sRGB input dispatch")
                pickers.deliverInput(image.uri, RegularFixtureInput.ORDINARY)
            }
            remaining("sRGB input returned")
            advance("Delivered sRGB published", expected, 2, replacement = true)
            show("Delivered sRGB Exposure", hasContentDescription("Adjust Exposure"), action = true)
            measured("Sibling surface") {
                term("old HDR labels", 0, read("old HDR label") {
                    compose.onAllNodes(nativeLabel).fetchSemanticsNodes().size
                })
                term("old completion markers", 0, read("old receipt") {
                    compose.onAllNodes(receiptTag).fetchSemanticsNodes().size
                })
            }
            val opened = checkNotNull(checkpoint.second.regular)
            check(opened.ownerId != current.ownerId) { "Original owner retained" }
            check(opened.uri == image.uri && opened.uri != current.uri) { "Unexpected delivered URI" }
            check(opened.precision == identity) { "Delivered PNG identity changed" }
            verify(plates, deadline)
        }

        private fun pq() {
            options()
            tapCommand("Export HDR", hasTestTag("workspace-command-export_hdr_pq_png"))
            show("PQ range", hasText("203 nits", substring = true) and hasText("1000 nits", substring = true))
            tap("Default PQ", hasTestTag("regular-hdr-pq-export"))
        }

        fun deliver(plates: Plates, catalog: NativeWorkCatalog, case: Receipt?) {
            mounted()
            await("Restore") { evidence -> evidence.sample { installed(this) } }
            show("Exposure", hasContentDescription("Adjust Exposure"), action = true)
            stable(this, catalog, plates.state)
            val current = reopen(plates.state, catalog)
            val request = PhotoExportRequest(current.uri,
                ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
                current.document, checkNotNull(current.precision), RegularPrecisionFormat.HDR_FLOAT,
                hdrPqOutput = !srgb, hdrWhitePoint = whitePoint)
            if (case == Receipt.SAME) recoveryControls(plates, request, current.ownerId)
            checkNotNull(proof)(deadline)
            measured(if (srgb) "Before sRGB" else "Before PQ") { picker(false, 0, 0) }
            check(journal.read(ExportWorkspace.PHOTO) == null)
            plates.verify()
            scope.settled(0, capture = true, receipts = case != null || srgb)
            if (srgb) exportSrgb() else pq()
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
            val restore = case != Receipt.OTHER
            val held = refused.copy(restoreNativeDraft = restore)
            val different = case == Receipt.EDIT || case == Receipt.OTHER
            if (srgb) prompt("sRGB refusal", reason, false)
            if (case != null) {
                prompt("First refusal", reason, false)
                remaining("Dismiss recovery via Back")
                bounded("Back key delivery") {
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        remaining("Back key dispatch")
                        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    }
                }
                remaining("Back returned")
                await("Recovery hidden") { evidence ->
                    evidence.sample {
                        term("dialogs", 0, read("dialogs") { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size })
                        term("retry", 0, read("retry action") { compose.onAllNodes(retry).fetchSemanticsNodes().size })
                        picker(false, 1, 1)
                    }
                }
                checkNotNull(proof)(deadline)
                measured("Back retains request") { requestFields(refused, read("journal") { journal.read(ExportWorkspace.PHOTO) }) }
                scope.settled(1, pending = true)
                when (case) {
                    Receipt.SAME -> Unit
                    Receipt.EDIT -> changeExposure(current)
                    Receipt.OTHER -> selectOther(plates, current, refused)
                }
                measured("Retained A before reopening recovery") {
                    picker(false, 1, 1)
                    requestFields(held, read("journal") { journal.read(ExportWorkspace.PHOTO) })
                }
                if (restore) pq() else {
                    options()
                    tapCommand("Export image…", hasTestTag("workspace-command-export") and hasText("Export image…"))
                }
                prompt("Reopened refusal", reason, different)
                checkNotNull(proof)(deadline)
                scope.settled(1, pending = true)
                plates.verify()
            }
            measured("Retry request") {
                picker(false, 1, 1)
                requestFields(held, read("retry") { journal.read(ExportWorkspace.PHOTO) })
            }
            if (srgb) armSrgbPicker()
            tap("Retry export", retry)
            dispatch(plates, request, current.ownerId, first, restore)
            if (srgb) {
                receipt("sRGB transient", matching = true, transient = true)
            } else if (case == null) {
                val message = "Saved 61 × 62 · HDR PQ · 16-bit PNG • Original unchanged"
                show("PQ receipt", hasText(message) and hasTestTag("regular-export-completion"))
            } else {
                receipt("$case transient", matching = !different, transient = true)
                // Anchor expiry to the observed rendered receipt, not picker dispatch.
                val expiry = SystemClock.elapsedRealtime() + 4500L
                bounded("Observe receipt lifetime") {
                    kotlinx.coroutines.delay((expiry - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
                receipt("$case after expiry", matching = !different, transient = false, expiry = expiry)
            }
            frames("Settled export")
            measured("Recovery dismissed") {
                term("dialogs", 0, read("dialogs") { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size })
            }
            plates.output.accept(if (srgb) checkNotNull(frozenSrgb) else null, whitePoint)
            verify(plates, deadline)
            if (srgb) openDeliveredSrgb(plates, current)
            if (case == Receipt.EDIT) {
                historyNeighbor(current)
                verify(plates, deadline)
            }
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
            try {
                drainHost()
            } catch (error: Throwable) {
                record(error)
            } finally {
                attempt { scope.endObservations() }
            }
        }

        private fun drainHost() {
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
        runCase(null)
    }

    @Test fun nativeHdrBracketSrgbAliasRefusesAndRetriesToSibling() {
        runCase(null, whitePoint = RegularHdrWhitePoint.TWO)
    }

    @Test fun nativeHdrBracketEightWhiteDeliversSrgbSibling() {
        runCase(null, whitePoint = RegularHdrWhitePoint.EIGHT)
    }

    @Test fun nativeHdrRetryReceiptFollowsCurrentPhotoAndEdits() {
        // One rule. Each scenario owns a new host, registry, journal, callback trace and private files.
        val end = SystemClock.elapsedRealtime() + 540_000L
        for (case in listOf(Receipt.SAME, Receipt.EDIT, Receipt.OTHER)) {
            try {
                runCase(case, end)
            } catch (error: Throwable) {
                error.addSuppressed(AssertionError("Receipt case $case"))
                throw error
            }
        }
    }

    private fun runCase(
        case: Receipt?, end: Long = Long.MAX_VALUE, whitePoint: RegularHdrWhitePoint? = null
    ) {
        require(whitePoint == null || case == null)
        check(retirement.isEmpty())
        failure.get()?.let { throw it }
        deadline = minOf(SystemClock.elapsedRealtime() + 150_000L, end - 30_000L)
        remaining("Start $case")
        var release = false
        attempt {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            val plates = Plates(target, replacement = case == Receipt.OTHER)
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
            val host = Host(storage, scope, whitePoint)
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
                        host.deliver(plates, catalog, case)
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
        retirement.clear()
    }
}
