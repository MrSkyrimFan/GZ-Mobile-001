package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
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
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrDisplayIntentTest {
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

    // Workspace, master, reference, short plate, then the provider directory if we created it.
    // A retained file may still need all earlier acquisitions.
    private fun retire(permitted: Boolean) {
        var mayRelease = permitted
        for ((index, release) in retirement.asReversed().withIndex()) {
            if (!mayRelease) break
            mayRelease = false
            attempt {
                releaseGuard("Start release $index")
                verifyInputs.forEach { it() }
                release()
                releaseGuard("Finish release $index")
                mayRelease = true
            }
        }
        if (!mayRelease) record(AssertionError("Display custody uncertain, retained dependencies"))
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

    // Hold descriptors across all snapshots. A recycled inode number is not ownership.
    private val handles = mutableListOf<java.io.FileDescriptor>()

    private class Pin(val fd: java.io.FileDescriptor, val id: Pair<Long, Long>, val dir: Boolean) {
        var digest: String? = null
    }

    private fun pin(file: File, dir: Boolean): Pin {
        val id = key(file, dir)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        handles.add(fd)
        val result = Pin(fd, id, dir)
        identity(file, result)
        return result
    }

    private fun identity(file: File, pin: Pin) {
        check(key(file, pin.dir) == pin.id) { "Display entry replaced" }
        val stat = Os.fstat(pin.fd)
        check((stat.st_dev to stat.st_ino) == pin.id) { "Display descriptor changed" }
    }

    private fun closeHandles(from: Int = 0) {
        while (handles.size > from) {
            val fd = handles.removeAt(handles.lastIndex)
            attempt { Os.close(fd) }
        }
    }

    private val released = mutableListOf<File>()

    private fun confirmAbsent(file: File) {
        check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Display release uncertain" }
        released.add(file)
    }

    private fun releaseGuard(phase: String) {
        check(failure.get() == null) { "Prior display failure" }
        check(released.all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) { "Released entry reappeared" }
        remaining(phase, drainLimit)
    }

    private inner class DisplayInventory(val root: File) {
        private val firstHandle = handles.size
        private val files = File(root, "files")
        private val native = File(files, "native-work-v1")
        private val catalog = File(native, "catalog.json")
        private val manifests = File(native, "manifests")
        private val records = File(native, "records")
        private val pins = linkedMapOf<File, Pin>()
        private var priorCatalog: Pin? = null
        private val generations = mutableListOf<File>()
        private val hashes = linkedSetOf<String>()

        private fun acquire(file: File, dir: Boolean): Pin {
            if (file != root) {
                val parent = checkNotNull(file.parentFile)
                val owner = pins.getValue(parent)
                check(owner.dir)
                identity(parent, owner)
            }
            val held = pins.getOrPut(file) { pin(file, dir) }
            check(held.dir == dir)
            identity(file, held)
            return held
        }

        private fun bytes(held: Pin, links: Long, limit: Long): ByteArray {
            fun size(): Long {
                val stat = Os.fstat(held.fd)
                check((stat.st_dev to stat.st_ino) == held.id && OsConstants.S_ISREG(stat.st_mode)) {
                    "Wrong display descriptor"
                }
                check(stat.st_nlink.toLong() == links) { "Display link count changed" }
                return stat.st_size
            }
            val count = size()
            check(count in 1L..limit)
            val data = ByteArray(count.toInt())
            var at = 0
            while (at < data.size) {
                val n = Os.pread(held.fd, data, at, data.size - at, at.toLong())
                check(n > 0) { "Short display read" }
                at += n
            }
            check(size() == count)
            val hash = NativeWorkFiles.digest(data)
            if (held.digest == null) held.digest = hash
            check(hash == held.digest) { "Display entry bytes changed" }
            return data
        }

        private fun json(file: File): org.json.JSONObject {
            val held = acquire(file, false)
            val data = bytes(held, 1L, NativeWorkFiles.MAX_INDEX_BYTES)
            identity(file, held)
            return org.json.JSONObject(String(data, Charsets.UTF_8))
        }

        fun verify() {
            priorCatalog?.let { bytes(it, 0L, NativeWorkFiles.MAX_INDEX_BYTES) }
            for ((file, held) in pins) {
                identity(file, held)
                if (held.dir) {
                    val expected = pins.keys.filterTo(mutableSetOf()) { it.parentFile == file }
                    val actual = checkNotNull(file.listFiles())
                    check(actual.size == expected.size && actual.toSet() == expected) {
                        "Unexpected display entries expected=${expected.size} actual=${actual.size}"
                    }
                } else {
                    checkNotNull(held.digest)
                    bytes(held, 1L, NativeWorkFiles.MAX_REGULAR_BYTES)
                }
                identity(file, held)
            }
        }

        fun empty() {
            acquire(root, true)
            verify()
        }

        fun fresh() {
            identity(root, pins.getValue(root))
            acquire(files, true)
            acquire(File(root, "cache"), true)
            verify()
        }

        fun recovered() {
            acquire(File(files, "gz_pro_projects"), true)
            verify()
        }

        // Observe replacement without a recovery-capable read during the pending save.
        fun replaced(): Boolean {
            val first = pins.getValue(catalog)
            val links = Os.fstat(first.fd).st_nlink.toLong()
            check(links in 0L..1L)
            return links == 0L
        }

        fun publication(expected: NativeWorkState, revision: Long) {
            check(revision == generations.size + 1L && revision in 1L..2L)
            val edited = revision == 2L
            val photo = checkNotNull(expected.regular)
            if (edited) {
                val first = checkNotNull(pins.remove(catalog))
                checkNotNull(first.digest)
                bytes(first, 0L, NativeWorkFiles.MAX_INDEX_BYTES)
                priorCatalog = first
            }
            acquire(native, true)
            val index = json(catalog)
            check(index.getLong("revision") == revision && index.getJSONArray("drafts").length() == 0)
            check(index.getJSONArray("retired").length() == 0 && index.getString("route") == "REGULAR")
            val row = index.getJSONObject("active")
            check(row.getString("id") == expected.id && row.getLong("revision") == revision)
            check(row.getString("mode") == "REGULAR")
            val hash = row.getString("manifest")
            check(NativeWorkFiles.validSha(hash))
            acquire(manifests, true)
            val file = File(manifests, "$hash.json")
            check(file !in pins)
            val body = json(file)
            check(pins.getValue(file).digest == hash && body.getString("id") == expected.id)
            check(body.getJSONArray("derivatives").length() == 0)
            val state = body.getJSONObject("regular")
            check(state.getString("owner") == photo.ownerId && state.getString("uri") == photo.uri.toString())
            check(state.getLong("contentRevision") == revision && !state.has("saved") && !state.has("viewport")) {
                "Unexpected display document revision or named state"
            }
            fun ref(field: String) = state.getJSONObject(field).getString("sha")
            val entry = ref("entry")
            val reset = ref("reset")
            val current = ref("document")
            check(entry != reset && ref("clean") == entry)
            val history = state.getJSONObject("history")
            val undo = history.getJSONArray("undo")
            check(history.getJSONArray("redo").length() == 0)
            if (edited) {
                check(hashes == setOf(entry, reset) && current !in hashes)
                check(undo.length() == 1 && undo.getJSONObject(0).getString("sha") == entry)
            } else check(current == entry && undo.length() == 0)
            val keys = setOf(current, entry, reset)
            val refs = body.getJSONArray("records")
            check(refs.length() == keys.size && (0 until refs.length()).map { refs.getString(it) }.toSet() == keys)
            acquire(records, true)
            for (key in keys) {
                check(NativeWorkFiles.validSha(key))
                val held = acquire(File(records, "$key.raw"), false)
                bytes(held, 1L, NativeWorkFiles.MAX_REGULAR_BYTES)
                check(held.digest == key)
            }
            hashes.addAll(keys)
            generations.add(file)
            check(pins.size == if (edited) 13 else 11)
            verify()
        }

        fun release() {
            check(priorCatalog != null && generations.size == 2 && hashes.size == 3) {
                "Incomplete display publication"
            }
            val order = listOf(catalog) + generations.asReversed() + hashes.map { File(records, "$it.raw") } +
                listOf(manifests, records, native, File(files, "gz_pro_projects"), files, File(root, "cache"), root)
            check(order.size == pins.size && order.toSet() == pins.keys)
            for (file in order) {
                releaseGuard("Verify display release")
                verifyInputs.forEach { it() }
                verify()
                val held = pins.getValue(file)
                if (held.dir) check(checkNotNull(file.list()).isEmpty())
                if (file != root) {
                    val parent = checkNotNull(file.parentFile)
                    identity(parent, pins.getValue(parent))
                }
                identity(file, held)
                if (!held.dir) bytes(held, 1L, NativeWorkFiles.MAX_REGULAR_BYTES)
                releaseGuard("Release display entry")
                Files.delete(file.toPath())
                confirmAbsent(file)
                if (!held.dir) bytes(held, 0L, NativeWorkFiles.MAX_REGULAR_BYTES)
                pins.remove(file)
            }
            check(pins.isEmpty() && Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            closeHandles(firstHandle)
            releaseGuard("Workspace handles released")
        }
    }

    // Only the provider needs real inputs. Create three exclusive names and never enumerate or sweep its folder.
    private fun revised(target: Context): NativeWorkState {
        val folder = File(target.filesDir.canonicalFile, "regular-hdr-v1")
        val created = Files.notExists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (created) Files.createDirectory(folder.toPath())
        val parent = pin(folder, true)
        if (created) retirement += {
            identity(folder, parent)
            check(verifyInputs.isEmpty())
            releaseGuard("Release private input folder")
            Files.delete(folder.toPath())
            confirmAbsent(folder)
        }
        fun input(extension: String, bytes: ByteArray): Uri {
            remaining("Create $extension")
            identity(folder, parent)
            val file = File(folder, UUID.randomUUID().toString() + extension)
            Files.createFile(file.toPath())
            val acquired = pin(file, false)
            fun unchanged() {
                identity(folder, parent)
                identity(file, acquired)
                check(file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) { "HDR input changed" }
                identity(file, acquired)
            }
            Files.write(file.toPath(), bytes, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            unchanged()
            verifyInputs += { unchanged() }
            retirement += {
                unchanged()
                releaseGuard("Release display input")
                Files.delete(file.toPath())
                confirmAbsent(file)
                check(Os.fstat(acquired.fd).st_nlink.toLong() == 0L)
                verifyInputs.removeAt(verifyInputs.lastIndex)
            }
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
        is NativeWorkResult.Failed -> error("Display fixture: $reason")
    }

    private inner class Host(val storage: Context, val inventory: DisplayInventory) {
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
            check(ordered) { "Unexpected display restore order" }
        }

        private val pickers = RegularDngPickers()
        private val exports = CopyOnWriteArrayList<String>()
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
                            onNativeExportStage = { exports.add(it) })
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
            val cutoff = deadline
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
            await("Display surface") { evidence ->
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

        fun noDelivery(cutoff: Long) = measured("No delivery", cutoff) {
            term("bracket pending", false, read("bracket") { pickers.bracketReady })
            term("input pending", false, read("input") { pickers.inputReady })
            term("destination pending", false, read("destination") { pickers.destinationReady })
            term("package pending", false, read("package") { pickers.packageDestinationReady })
            term("destination launches", 0, read("launches") { pickers.destinationLaunches })
            term("export events", 0, read("events") { exports.size })
            read("raw display inventory") { inventory.verify() }
            val pending = File(storage.filesDir, "pending-exports")
            term("pending absent", true, read("pending directory") {
                Files.notExists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)
            })
            check(Files.notExists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Unexpected pending workspace" }
            term("journal empty", true, read("journal") {
                PendingExportJournal(storage.filesDir).read(ExportWorkspace.PHOTO) == null
            })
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
                bounded("Drain display recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join display runner", drainLimit) { runner.join() }
                bounded("Drain display children", drainLimit) { parent.join() }
                val leases = bounded("Retire display leases", drainLimit) { store.outstandingStageLeasesForTest() }
                measured("Display shutdown", drainLimit) {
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
                noDelivery(drainLimit)
                remaining("Confirm display shutdown", drainLimit)
                drained = true
            }
        }
    }

    private fun seed(host: Host, initial: NativeWorkState): NativeWorkCatalog = bounded("Seed revised master") {
        val store = host.store
        host.inventory.verify()
        val empty = store.recover().ok()
        host.inventory.recovered()
        measured("Seed catalog") {
            term("revision", NativeWorkCatalog().revision, empty.revision)
            term("draft count", 0, empty.drafts.size)
            term("no active work", true, empty.active == null)
            term("empty catalog", true, empty == NativeWorkCatalog())
        }
        remaining("Prepare display seed")
        val prepared = store.prepare(initial).ok()
        try {
            remaining("Publish display seed")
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
                    read("raw before recovery") { host.inventory.verify() }
                    val current = read("catalog") { host.store.recover().ok() }
                    term("drafts", 0, current.drafts.size)
                    term("catalog revision", catalog.revision, current.revision)
                    term("catalog unchanged", true, current == catalog)
                    check(current == catalog) { "Unexpected catalog" }
                    read("raw before load") { host.inventory.verify() }
                    val loaded = read("active work") { host.store.load(checkNotNull(current.active).ref).ok().state }
                    term("owner", true, loaded.id == expected.id)
                    term("document", true, loaded.regular?.document == expected.regular?.document)
                    term("source", true, loaded.regular?.precision == expected.regular?.precision)
                    term("history", true, loaded.regular?.history == expected.regular?.history)
                    term("clean", true, loaded.regular?.clean == expected.regular?.clean)
                    term("work unchanged", true, loaded == expected)
                    term("leases", 0, read("leases") { host.store.outstandingStageLeasesForTest() })
                }) { "Owner, source, baseline, edit or history drifted" }
            }
        }
        host.noDelivery(cutoff)
        verifyInputs.forEachIndexed { index, verify ->
            remaining("Verify input $index", cutoff)
            verify()
            remaining("Verified input $index", cutoff)
        }
    }

    private class DockTarget(val row: SemanticsNode, val tools: Boolean) {
        private val chain = generateSequence(row.parent) { it.parent }.toList()
        private val scroller = chain.single { SemanticsProperties.HorizontalScrollAxisRange in it.config }
        val root = checkNotNull(row.root)
        private val axis = scroller.config[SemanticsProperties.HorizontalScrollAxisRange]
        private val offset = axis.value()
        private val maximum = axis.maxValue()
        private val viewport = scroller.boundsInRoot
        private val origin = row.positionInRoot
        private val size = row.size
        private val clip = row.boundsInRoot
        private val right = origin.x + size.width
        private val bottom = origin.y + size.height

        init {
            check(chain.none { androidx.compose.ui.test.isDialog().matches(it) || androidx.compose.ui.test.isPopup().matches(it) })
            check(hasTestTag("regular-develop-tools").matches(scroller) == tools) { "Wrong display row" }
            if (!tools) {
                // The proof controls share a distinct horizontal row below the tools.
                for (text in listOf("Off", "sRGB", "Display P3")) {
                    check(androidx.compose.ui.test.hasAnyDescendant(hasText(text)).matches(scroller)) {
                        "Missing proof row control"
                    }
                }
            }
            for (node in listOf(row, scroller)) {
                check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) {
                    "Detached or replaced display row"
                }
            }
            check(SemanticsProperties.Disabled !in row.config && row.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            check(!axis.reverseScrolling && maximum.isFinite() && offset in 0f..maximum) {
                "Display row range offset=$offset max=$maximum"
            }
            check(size.width > 0 && size.height > 0 && size.width <= viewport.width &&
                origin.y >= viewport.top && bottom <= viewport.bottom) {
                "Display target cannot fit origin=$origin size=$size viewport=$viewport"
            }
        }

        fun request(): Float {
            if (origin.x >= viewport.left && right <= viewport.right) return 0f
            val delta = (origin.x + size.width / 2f - viewport.center.x).roundToInt().toFloat()
                .coerceIn(-offset, maximum - offset)
            check(delta != 0f) { "Display target clipped without range at $offset/$maximum" }
            return delta
        }

        suspend fun move(delta: Float) {
            val scroll = checkNotNull(scroller.config.getOrNull(SemanticsActions.ScrollByOffset))
            val used = scroll(Offset(delta, 0f))
            check(used.y == 0f && used.x * delta > 0f && abs(used.x - delta) <= .5f) {
                "Display requested=$delta consumed=$used"
            }
        }

        fun verify(first: DockTarget, delta: Float, visible: Boolean) {
            check(root === first.root && scroller.id == first.scroller.id &&
                scroller.layoutInfo === first.scroller.layoutInfo && row.id == first.row.id &&
                row.layoutInfo === first.row.layoutInfo) { "Display owner or target changed" }
            val travel = offset - first.offset
            val moved = first.origin.x - origin.x
            val progress = if (delta == 0f) travel == 0f else travel * delta > 0f && abs(travel - delta) <= .5f
            check(viewport == first.viewport && maximum == first.maximum && size == first.size &&
                origin.y == first.origin.y && progress && moved == travel) {
                "Display requested=$delta travel=$travel moved=$moved origin=$origin viewport=$viewport"
            }
            if (visible) check(request() == 0f && clip.left == origin.x && clip.top == origin.y &&
                clip.right == right && clip.bottom == bottom) { "Display clipped origin=$origin size=$size clip=$clip" }
        }
    }

    private fun reveal(host: Host, label: String, match: SemanticsMatcher): SemanticsNodeInteraction {
        val tools = label == "Proof" || label == "Motion protection"
        remaining("Locate $label")
        val first = DockTarget(compose.onNode(match).fetchSemanticsNode(), tools)
        val delta = bounded("Reveal $label") {
            withContext(AndroidUiDispatcher.Main) {
                remaining("Inspect $label")
                val node = first.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    .single { match.matches(it) }
                val now = DockTarget(node, tools)
                now.verify(first, 0f, false)
                val request = now.request()
                if (request != 0f) {
                    remaining("Move $label")
                    now.move(request)
                    remaining("Moved $label")
                }
                request
            }
        }
        host.frames("Revealed $label")
        val exact = SemanticsMatcher("Revealed $label") { candidate ->
            if (!match.matches(candidate)) false else {
                DockTarget(candidate, tools).verify(first, delta, true)
                remaining("Measured $label")
                true
            }
        }
        return compose.onNode(exact).assertIsDisplayed().assertIsEnabled()
    }

    private fun tap(host: Host, label: String, scroll: Boolean = true) {
        val motion = label == "Motion protection"
        val text = hasText(label, substring = false)
        val match = if (motion) hasTestTag("regular-hdr-motion-open") and text else text
        host.await("Enable $label") { evidence ->
            evidence.sample {
                val matches = read("enabled nodes") {
                    compose.onAllNodes(match and isEnabled()).fetchSemanticsNodes()
                }
                term("enabled count", 1, matches.size)
            }
        }
        val node = if (scroll) reveal(host, label, match) else compose.onNode(match and isEnabled())
        host.await("Show $label") { evidence ->
            evidence.sample { term("displayed", true, read("display") { node.isDisplayed() }) }
        }
        fun checkTarget(targetNode: SemanticsNodeInteraction) = measured("Touch target $label") {
            val target = read("target geometry") { targetNode.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode() }
            val size = target.size
            val bounds = target.boundsInRoot
            term("width", ">0", size.width, size.width > 0)
            term("height", ">0", size.height, size.height > 0)
            term("visible width", size.width, bounds.width, bounds.width + 1f >= size.width)
            term("visible height", size.height, bounds.height, bounds.height + 1f >= size.height)
        }
        checkTarget(node)
        remaining("Touch $label")
        node.performTouchInput {
            remaining("Inject $label")
            click(center)
        }
        remaining("Injected $label")
        host.frames("Touched $label")
        if (scroll && !motion) {
            host.await("Selected $label") { evidence -> evidence.sample { selection(label, true) } }
            checkTarget(reveal(host, label, match))
        }
    }

    private val proofTag = "regular-output-proof-state"
    private val proofLabel = "Output proof · sRGB"
    private val sourceLabel = "Scene-linear HDR · SDR preview"
    private val canvasLabel = "Photo editing canvas. Tap to hide or show tools."

    private fun Readings.selection(label: String, expected: Boolean) {
        val chips = read("$label enabled chips") {
            compose.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes()
        }
        term("$label count", 1, chips.size)
        val selected = read("$label selection") {
            chips.singleOrNull()?.config?.getOrNull(SemanticsProperties.Selected)
        }
        term("$label selected", expected, selected, (selected == true) == expected)
    }

    private fun observe(host: Host, before: Boolean, marked: Boolean) {
        val footer = if (before) "Edited" else "Before"
        val phase = if (before) "Before" else if (marked) "Edited warning" else "Edited unmarked"
        fun Readings.visible() {
            selection("Proof", true)
            selection("sRGB", true)
            selection("Mark clipping", marked)
            term("footer visible", true, read("footer") { compose.onNodeWithText(footer).isDisplayed() })
            term("HDR row visible", true, read("header") { compose.onNodeWithText(sourceLabel).isDisplayed() })
            if (!before) term("proof visible", true, read("proof status") {
                compose.onNode(hasTestTag(proofTag) and hasText(proofLabel)).isDisplayed()
            })
        }
        host.await(phase) { evidence -> evidence.sample { visible() } }
        fun assertChrome() {
            measured("$phase chrome") { visible() }
            compose.onNodeWithText(footer).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("Proof").assertIsSelected()
            compose.onNodeWithText("sRGB").assertIsSelected()
            compose.onNode(hasTestTag("regular-live-hdr-preview")).assertDoesNotExist()
            compose.onNode(hasTestTag("regular-display-preview-state")).assertDoesNotExist()
            if (before) {
                compose.onNode(hasTestTag(proofTag)).assertDoesNotExist()
                compose.onNodeWithText(proofLabel).assertDoesNotExist()
                compose.onNodeWithText("Preparing output proof…").assertDoesNotExist()
            } else {
                compose.onNode(hasTestTag(proofTag) and hasText(proofLabel)).assertIsDisplayed()
            }
        }
        host.frames("Settled $phase")
        assertChrome()
        val image = compose.onNodeWithContentDescription(canvasLabel, substring = false)
        val node = image.assertIsDisplayed().fetchSemanticsNode()
        val config = node.config
        val viewport = checkNotNull(config.getOrNull(RegularCanvasViewportKey)) {
            "$phase viewport present expected=true actual=false"
        }
        val looks = viewport.tool == "LOOKS"
        check(looks) { "$phase LOOKS viewport expected=true actual=$looks" }
        check(viewport.zoom == 1f) { "$phase zoom expected=1.0 actual=${viewport.zoom}" }
        check(viewport.panX == 0f) { "$phase pan X expected=0.0 actual=${viewport.panX}" }
        check(viewport.panY == 0f) { "$phase pan Y expected=0.0 actual=${viewport.panY}" }
        val fit = viewport == NativeRegularViewport("LOOKS", 1f, 0f, 0f)
        check(fit) { "$phase Fit configuration expected=true actual=$fit" }
        val shown = config.getOrNull(SemanticsProperties.StateDescription) == "Editing controls shown"
        check(shown) { "$phase editing controls shown expected=true actual=$shown" }
        val bounds = node.boundsInRoot
        val size = node.size
        val root = checkNotNull(node.root)
        data class Band(val header: Float, val top: Float, val dock: Float, val restore: Int?)
        fun exposedBand(allowRestore: Boolean): Band {
            remaining("$phase band")
            // The activity has one display surface. Never discard text from an extra root.
            val foreign = SemanticsMatcher("outside the display") { it.parent == null && it.root !== root }
            check(compose.onAllNodes(foreign, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
                "$phase unexpected display root"
            }
            // Project restored can expire between test queries. Read every contributing
            // rectangle and the notice identity together, without suspending on Main.
            return bounded("$phase display geometry") {
                withContext(AndroidUiDispatcher.Main) {
                    remaining("$phase geometry entry")
                    val owner = root.semanticsOwner
                    val merged = owner.getAllSemanticsNodes(mergingEnabled = true)
                    val canvas = merged.single { hasContentDescription(canvasLabel, substring = false).matches(it) }
                    check(canvas.id == node.id && canvas.layoutInfo === node.layoutInfo &&
                        canvas.layoutInfo.isAttached && canvas.layoutInfo.isPlaced &&
                        canvas.size == size && canvas.boundsInRoot == bounds &&
                        canvas.config.getOrNull(RegularCanvasViewportKey) == viewport &&
                        canvas.config.getOrNull(SemanticsProperties.StateDescription) == "Editing controls shown") {
                        "$phase changed display canvas"
                    }
                    val headers = merged.filter { hasText(sourceLabel, substring = false).matches(it) }
                    check(headers.size == 1) { "$phase HDR header count expected=1 actual=${headers.size}" }
                    val header = headers.single().boundsInRoot.bottom
                    val nodes = owner.getAllSemanticsNodes(mergingEnabled = false)
                    val dock = nodes.single { hasTestTag("regular-develop-tools").matches(it) }.boundsInRoot.top
                    check(header.isFinite() && dock.isFinite() && header > 0f && header < dock) {
                        "$phase invalid band header=$header dock=$dock"
                    }
                    val text = nodes.filter { SemanticsProperties.Text in it.config }
                    val notices = text.filter { hasText("Project restored", substring = false).matches(it) }
                    val below = text.filter {
                        val rect = it.boundsInRoot
                        rect.width > 0f && rect.height > 0f && rect.top < dock - 1f && rect.bottom > header
                    }
                    val restore = notices.singleOrNull()
                    val top = below.fold(header) { edge, item -> maxOf(edge, item.boundsInRoot.bottom) }
                    check(top < dock) { "$phase exposed band top expected<$dock actual=$top" }
                    if (notices.isNotEmpty() || below.isNotEmpty()) {
                        check(allowRestore && restore != null && below.singleOrNull() === restore &&
                            restore.config[SemanticsProperties.Text].singleOrNull()?.text == "Project restored" &&
                            !hasTestTag("regular-export-completion").matches(restore) &&
                            restore.boundsInRoot.top >= header) {
                            "$phase unexpected band notices=${notices.size} extra=${below.size} header=$header top=$top"
                        }
                    }
                    remaining("$phase geometry returned")
                    Band(header, top, dock, restore?.id)
                }
            }
        }
        val first = exposedBand(allowRestore = !before && !marked)
        val clear = first.copy(top = first.header, restore = null)
        if (first.restore != null) {
            host.await("$phase restore expiry") { evidence ->
                assertChrome()
                evidence.sample {
                    val current = read("display band") { exposedBand(allowRestore = true) }
                    check(current == first || current == clear) {
                        "$phase restore geometry expected=$first or $clear actual=$current"
                    }
                    term("raw header bottom", first.header, current.header)
                    term("exposed top", first.header, current.top)
                    term("dock top", first.dock, current.dock)
                    term("restore absent", true, current.restore == null)
                }
            }
        }
        host.frames("Clear $phase")
        assertChrome()
        val settled = exposedBand(allowRestore = false)
        check(settled == clear) { "$phase unstable display band expected=$clear actual=$settled" }
        val (header, top, bottom) = settled
        val clipWidth = bounds.width + 1f
        val clipHeight = bounds.height + 1f
        check(clipWidth >= size.width) {
            "$phase clipped width + 1 expected>=${size.width} actual=$clipWidth"
        }
        check(clipHeight >= size.height) {
            "$phase clipped height + 1 expected>=${size.height} actual=$clipHeight"
        }
        remaining("Capture $phase")
        val bitmap = image.captureToImage()
        try {
            remaining("Captured $phase")
            val pixels = bitmap.toPixelMap()
            val capturedWidth = pixels.width
            val capturedHeight = pixels.height
            check(capturedWidth == size.width) {
                "$phase capture width expected=${size.width} actual=$capturedWidth"
            }
            check(capturedHeight == size.height) {
                "$phase capture height expected=${size.height} actual=$capturedHeight"
            }
            val scale = min(size.width / 61f, size.height / 62f)
            check(scale >= 1f) { "$phase Fit scale expected>=1 actual=$scale" }
            val width = (61 * scale).roundToInt()
            val height = (62 * scale).roundToInt()
            val ox = ((size.width - width) / 2f).roundToInt()
            val oy = ((size.height - height) / 2f).roundToInt()
            fun sample(x: Int, y: Int, rgb: List<Int>, tolerance: Int) {
                val rootX = bounds.left + x + .5f
                val rootY = bounds.top + y + .5f
                check(rootX < bounds.right) {
                    "$phase sample ($x,$y) x expected<${bounds.right} actual=$rootX"
                }
                check(rootY > top) { "$phase sample ($x,$y) y expected>$top actual=$rootY" }
                check(rootY < bottom) { "$phase sample ($x,$y) y expected<$bottom actual=$rootY" }
                val color = pixels[x, y]
                val seen = listOf(color.red, color.green, color.blue).map { (it * 255f).roundToInt() }
                val alpha = color.alpha
                check(alpha == 1f) { "$phase at ($x,$y) alpha expected=1.0 actual=$alpha" }
                check(rgb.indices.all { abs(seen[it] - rgb[it]) <= tolerance }) {
                    "$phase at ($x,$y) RGB $seen expected $rgb ±$tolerance"
                }
            }
            // Fit centers the clipped plateau and a separate unmarked, bilinear 2x2 transition.
            val high = when {
                before -> listOf(255, 243, 223)
                marked -> listOf(255, 0, 204)
                else -> listOf(255, 255, 240)
            }
            sample(ox + 63 * width / 122, oy + 53 * height / 124, high, 2)
            // Neutral transition varies by two codes about center, plus two for display rounding.
            sample(ox + 18 * width / 61, oy + 23 * height / 62,
                if (before) listOf(202, 188, 172) else listOf(251, 233, 214), if (before) 4 else 2)
        } catch (error: Throwable) {
            record(error)
            throw error
        } finally {
            attempt { bitmap.asAndroidBitmap().recycle() }
        }
        host.frames("Recheck $phase")
        assertChrome()
        measured("$phase capture stability") {
            val (nextHeader, nextTop, nextDock) = read("chrome") { exposedBand(allowRestore = false) }
            term("raw header bottom", header, nextHeader)
            term("exposed top", top, nextTop)
            term("dock top", bottom, nextDock)
            val current = read("canvas") { image.fetchSemanticsNode() }
            val currentConfig = read("canvas configuration") { current.config }
            val nextViewport = read("viewport") { currentConfig.getOrNull(RegularCanvasViewportKey) }
            term("viewport present", true, nextViewport != null)
            term("LOOKS viewport", true, nextViewport?.tool == viewport.tool)
            term("zoom", viewport.zoom, nextViewport?.zoom)
            term("pan X", viewport.panX, nextViewport?.panX)
            term("pan Y", viewport.panY, nextViewport?.panY)
            term("viewport unchanged", true, nextViewport == viewport)
            val stillShown = read("editing controls") {
                currentConfig.getOrNull(SemanticsProperties.StateDescription) == "Editing controls shown"
            }
            term("editing controls shown", shown, stillShown)
            val nextSize = read("measured size") { current.size }
            term("measured width", size.width, nextSize.width)
            term("measured height", size.height, nextSize.height)
            val nextBounds = read("bounds") { current.boundsInRoot }
            term("root left", bounds.left, nextBounds.left)
            term("root top", bounds.top, nextBounds.top)
            term("root right", bounds.right, nextBounds.right)
            term("root bottom", bounds.bottom, nextBounds.bottom)
        }
    }

    private fun exercise(host: Host, initial: NativeWorkState, seed: NativeWorkCatalog): Pair<NativeWorkCatalog, NativeWorkState> {
        val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
        val slider = compose.onNode(exposure)
        host.mounted()
        host.await("Recovered Exposure") { evidence ->
            evidence.sample {
                host.installed(this)
                term("slider visible", true, read("slider") { slider.isDisplayed() })
                term("zero visible", true, read("neutral label") { compose.onNodeWithText("+0.00").isDisplayed() })
            }
        }
        host.frames("Mounted Exposure")
        stable(host, seed, initial)
        slider.assertIsDisplayed().assertIsEnabled()
        remaining("Dispatch Exposure")
        slider.performSemanticsAction(SemanticsActions.SetProgress) { set ->
            remaining("Set Exposure")
            check(set(1f)) { "Exposure setter refused" }
        }
        host.await("Exposure +1") { evidence ->
            evidence.sample {
                val shown = read("slider") { slider.isDisplayed() }
                term("slider visible", true, shown)
                val value = if (!shown) null else read("progress") {
                    slider.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current
                }
                term("exposure", 1f, value)
                term("one visible", true, read("exposure label") { compose.onNodeWithText("+1.00").isDisplayed() })
            }
        }
        val prior = checkNotNull(initial.regular)
        val grade = prior.document.copy(grade = Grade(exposure = 1f))
        val expected = initial.copy(regular = prior.copy(document = grade, contentRevision = prior.contentRevision + 1L,
            history = prior.history.checkpoint(prior.document, grade)))
        var observed: NativeWorkCatalog? = null
        host.await("One Exposure checkpoint") { evidence ->
            evidence.read("checkpoint dispatch") {
                bounded("Wait for checkpoint") {
                    evidence.sample {
                        val changed = read("prior catalog unlinked") { host.inventory.replaced() }
                        term("new checkpoint", true, changed)
                        if (changed) {
                            // The store lock also waits for publication and its backup cleanup.
                            val leases = read("leases") { host.store.outstandingStageLeasesForTest() }
                            term("leases", 0, leases)
                            if (leases == 0) {
                                val next = seed.revision + 1L
                                read("raw edited publication") { host.inventory.publication(expected, next) }
                                val catalog = read("catalog") { host.store.recover().ok() }
                                term("catalog revision", next, catalog.revision)
                                term("owner unchanged", true, catalog.active?.ref?.id == initial.id)
                                term("drafts", 0, catalog.drafts.size)
                                check(catalog.revision == next && catalog.active?.ref?.id == initial.id &&
                                    catalog.drafts.isEmpty()) { "Unexpected edited catalog" }
                                observed = catalog
                            }
                        }
                    }
                }
            }
        }
        val edited = checkNotNull(observed)
        stable(host, edited, expected)
        tap(host, "Proof")
        tap(host, "sRGB")
        observe(host, before = false, marked = false)
        stable(host, edited, expected)
        tap(host, "Mark clipping")
        observe(host, before = false, marked = true)
        stable(host, edited, expected)
        val before = compose.onNodeWithText("Before", substring = false)
        val retained = Readings("Capture enabled Before", deadline).guard {
            remaining("Capture enabled Before")
            checkNotNull(before.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action) { "Missing Before action" }
        }
        val dialog = androidx.compose.ui.test.isDialog()
        val title = hasText("HDR motion protection") and androidx.compose.ui.test.hasAnyAncestor(dialog)
        val cancel = hasTestTag("regular-hdr-motion-cancel") and hasText("Cancel")
        tap(host, "Motion protection")
        host.await("Motion opened") { evidence ->
            evidence.sample {
                term("title", true, read("motion title") { compose.onNode(title).isDisplayed() })
                term("cancel", true, read("motion cancel") { compose.onNode(cancel and isEnabled()).isDisplayed() })
            }
        }
        host.frames("Motion settled")
        val motionId = Readings("Motion identity", deadline).guard {
            remaining("Motion identity")
            compose.onNode(dialog).fetchSemanticsNode().id
        }
        fun Readings.underMotion() {
            val roots = read("dialogs") { compose.onAllNodes(dialog).fetchSemanticsNodes() }
            term("dialog count", 1, roots.size)
            term("same Motion", true, roots.singleOrNull()?.id == motionId)
            term("title", true, read("motion title") { compose.onNode(title).isDisplayed() })
            term("cancel", true, read("motion cancel") { compose.onNode(cancel and isEnabled()).isDisplayed() })
            val footers = read("Before nodes") { compose.onAllNodes(hasText("Before")).fetchSemanticsNodes() }
            term("Before count", 1, footers.size)
            term("Before disabled", true, read("Before state") {
                footers.singleOrNull()?.config?.getOrNull(SemanticsProperties.Disabled) != null
            })
            term("Edited count", 0, read("Edited nodes") { compose.onAllNodes(hasText("Edited")).fetchSemanticsNodes().size })
            term("sRGB proof", 1, read("proof state") {
                compose.onAllNodes(hasTestTag(proofTag) and hasText(proofLabel)).fetchSemanticsNodes().size
            })
            selection("Proof", true)
            selection("sRGB", true)
            selection("Mark clipping", true)
        }
        measured("Before disabled by Motion") { underMotion() }
        // Invoke the saved semantics action once. Its Boolean does not establish the display state.
        Readings("Retained Before under Motion", deadline).guard {
            onMain {
                remaining("Invoke retained Before")
                check(retained()) { "Retained Before semantics action was not handled" }
            }
            remaining("Retained Before returned")
        }
        host.frames("After retained Before")
        measured("Motion still owns display") { underMotion() }
        stable(host, edited, expected)
        val sameMotion = dialog and SemanticsMatcher("same Motion dialog") { it.id == motionId }
        val motionCancel = cancel and isEnabled() and androidx.compose.ui.test.hasAnyAncestor(sameMotion)
        measured("Same Motion before Cancel") {
            underMotion()
            val target = read("Motion Cancel geometry") {
                compose.onNode(motionCancel).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            }
            val size = target.size
            val bounds = target.boundsInRoot
            term("width", ">0", size.width, size.width > 0)
            term("height", ">0", size.height, size.height > 0)
            term("visible width", size.width, bounds.width, bounds.width + 1f >= size.width)
            term("visible height", size.height, bounds.height, bounds.height + 1f >= size.height)
        }
        remaining("Touch Motion Cancel")
        compose.onNode(motionCancel).performTouchInput {
            remaining("Inject Motion Cancel")
            click(center)
        }
        remaining("Injected Motion Cancel")
        host.frames("Touched Motion Cancel")
        host.await("Motion closed") { evidence ->
            evidence.sample {
                term("dialog count", 0, read("dialogs") { compose.onAllNodes(dialog).fetchSemanticsNodes().size })
                term("title count", 0, read("motion titles") { compose.onAllNodes(title).fetchSemanticsNodes().size })
                term("cancel count", 0, read("motion buttons") { compose.onAllNodes(cancel).fetchSemanticsNodes().size })
            }
        }
        measured("Current Before after Cancel") {
            term("Before enabled", true, read("fresh Before") {
                compose.onNode(hasText("Before") and isEnabled()).isDisplayed()
            })
            term("Edited count", 0, read("Edited nodes") { compose.onAllNodes(hasText("Edited")).fetchSemanticsNodes().size })
        }
        observe(host, before = false, marked = true)
        stable(host, edited, expected)
        tap(host, "Before", scroll = false)
        observe(host, before = true, marked = true)
        stable(host, edited, expected)
        tap(host, "Edited", scroll = false)
        observe(host, before = false, marked = true)
        stable(host, edited, expected)
        measured("Final restore") { host.installed(this) }
        return edited to expected
    }

    @Test fun nativeHdrBeforeHidesSrgbProofAndEditedRestoresClipping() {
        deadline = SystemClock.elapsedRealtime() + 150_000L
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = target.cacheDir.canonicalFile
        var mayRetire = false
        attempt {
            val initial = revised(target)
            val root = Files.createTempDirectory(cache.toPath(), "r07-hdr-display-").toFile()
            check(root.parentFile == cache)
            val acquired = key(root, true)
            val inventory = DisplayInventory(root)
            inventory.empty()
            val fixture = RegularDngWorkspace(target, root)
            val storage = object : ContextWrapper(fixture.storage) {
                override fun getApplicationContext(): Context = this
                override fun getDataDir(): File = root
            }
            check(storage.applicationContext === storage && storage.dataDir == root)
            check(storage.filesDir == File(root, "files") && storage.cacheDir == File(root, "cache"))
            check(key(root, true) == acquired)
            inventory.fresh()
            val host = Host(storage, inventory)
            var closed = false
            var stopped = false
            var finalState: Pair<NativeWorkCatalog, NativeWorkState>? = null
            try {
                val catalog = seed(host, initial)
                inventory.publication(initial, catalog.revision)
                remaining("Launch host")
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    try {
                        scenario.onActivity { activity -> attempt { host.mount(activity) } }
                        remaining("Mounted host")
                        finalState = exercise(host, initial, catalog)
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
            if (failure.get() != null) return@attempt
            check(host.drained && closed) { "Display host still owns workspace" }
            val (catalog, state) = checkNotNull(finalState) { "Missing display exercise" }
            stable(host, catalog, state, drainLimit)
            retirement += {
                check(host.drained && closed)
                inventory.release()
            }
            mayRetire = failure.get() == null
        }
        try {
            retire(mayRetire && failure.get() == null)
        } finally {
            closeHandles()
        }
        attempt { remaining("Display complete", drainLimit) }
        failure.get()?.let { throw it }
    }
}
