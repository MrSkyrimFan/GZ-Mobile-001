package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import kotlinx.coroutines.CompletableDeferred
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.performTextReplacement
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import java.io.ByteArrayOutputStream
import org.json.JSONArray

// Full production screen, generated tagged PNG, supplied picker results. No camera calibration
// or pixel equivalence claim. A second, height-constrained observation measures geometry only.
@RunWith(AndroidJUnit4::class)
class AndroidRegularLensLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var deadline = 0L
    private var drainLimit = 0L
    @Volatile private var draining = false
    private val failure = AtomicReference<Throwable?>()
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
        if (!draining) {
            failure.get()?.let { throw it }
            check(!Thread.currentThread().isInterrupted) { "Interrupted at $phase" }
        }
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

    private fun onMain(phase: String, action: () -> Unit) = bounded(phase, drainLimit) {
        withContext(AndroidUiDispatcher.Main) { action() }
    }

    private fun key(file: File, directory: Boolean): Pair<Long, Long> {
        check(file.canonicalFile == file)
        val stat = Os.lstat(file.path)
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
        return stat.st_dev to stat.st_ino
    }

    private enum class Step(val revision: Long, val content: Long) {
        B(1,1), E(2,2), C(3,3), UNDO(4,4), REDO(5,5), SAVED(6,5), CLOSED(7,0),
        DRAINED(7,0), BLANK(7,0), REOPENED(8,5)
    }

    private val calibration = """{"image_width":1398,"image_height":932,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[700,0,698.5,0,700,465.5,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.025,0,0,0,0]}}""".toByteArray()
    private val name = "Lens layout"
    private val handles = mutableListOf<java.io.FileDescriptor>()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun absent(file: File) = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun activeLimit() = if (draining) drainLimit else deadline

    // Keep the actual object open across each asynchronous boundary. Read large files
    // incrementally, including the last byte. A removed file must have no live link.
    private inner class Pin(val file: File, val folder: Boolean) {
        val id = key(file, folder)
        private val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            .also { handles.add(it) }
        private var size = Os.fstat(fd).st_size
        private var hash = if (folder) null else bytesHash()

        private fun bytesHash(): String {
            check(size in 0L..128L * 1024 * 1024)
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(minOf(size, 128L * 1024).toInt().coerceAtLeast(1))
            var p = 0L
            while (p < size) {
                remaining("Hash owned bytes", activeLimit())
                val length = minOf(size - p, buf.size.toLong()).toInt()
                val got = Os.pread(fd, buf, 0, length, p)
                check(got in 1..length) { "Incomplete pinned read" }
                digest.update(buf, 0, got)
                p += got
            }
            check(Os.fstat(fd).st_size == size)
            return digest.digest().hex()
        }

        fun verify(detached: Boolean = false, full: Boolean = true) {
            if (!detached) check(key(file, folder) == id) { "Owned object changed" }
            val stat = Os.fstat(fd)
            check((stat.st_dev to stat.st_ino) == id)
            if (folder) {
                check(!detached && OsConstants.S_ISDIR(stat.st_mode) && stat.st_nlink.toLong() > 0L) {
                    "Lost owned folder"
                }
            } else {
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == if (detached) 0L else 1L)
                check(stat.st_size == size && (!full || hash == bytesHash())) { "Owned file changed" }
            }
            if (!detached) check(key(file, folder) == id)
        }

        fun expected(count: Long, expected: String) {
            verify()
            check(size == count && hash == expected) { "Wrong owned file bytes" }
        }

        fun unlinked() = Os.fstat(fd).st_nlink.toLong() == 0L

        fun json(): JSONObject {
            verify()
            check(size in 1L..262144L)
            val raw = ByteArray(size.toInt())
            var p = 0
            while (p < raw.size) {
                remaining("Read layout head")
                val got = Os.pread(fd, raw, p, raw.size - p, p.toLong())
                check(got in 1..(raw.size - p))
                p += got
            }
            verify()
            check(sha(raw) == hash)
            return JSONObject(String(raw, Charsets.UTF_8))
        }
    }

    private fun sourcePng(): ByteArray {
        val out = ByteArrayOutputStream()
        val expected = PrecisionPng16.Info(1398, 932, false, 0)
        val info = PrecisionPng16.writeLinearSrgb(1398, 932, out,
            cancelCheck = { remaining("Generate PNG16") }) { y, row ->
            for (x in 0 until 1398) {
                row[x * 3] = if (((x / 13) xor (y / 37)) and 1 == 0) .0625f else .375f
                row[x * 3 + 1] = .125f + (x % 41) / 128f
                row[x * 3 + 2] = .0625f + (y % 43) / 128f
            }
        }
        check(info == expected && out.size() in 46..PrecisionPng16.MAX_SOURCE_BYTES)
        val bytes = out.toByteArray()
        // IHDR is followed immediately by sRGB intent zero. The strict reader verifies CRCs.
        check(bytes[24].toInt() == 16 && bytes[25].toInt() == 2 &&
            String(bytes, 37, 4, Charsets.US_ASCII) == "sRGB" && bytes[41].toInt() == 0)
        check(bytes.inputStream().use { stream ->
            PrecisionPng16.read(stream) { remaining("Read tagged PNG16") }.info
        } == expected)
        return bytes
    }

    private inner class Workspace(val target: Context) {
        private val cache = Pin(target.cacheDir.canonicalFile, true)
        private val storageBase = Pin(target.filesDir.canonicalFile, true)
        private val shared = File(storageBase.file, "regular-focus-v1")
        private val madeShared = shared.mkdir()
        private val base = Pin(shared, true).also { it.verify() }
        private val pins = linkedMapOf<File, Pin>()
        private val inputs = folder(Files.createTempDirectory(shared.toPath(), "lens-").toFile())
        private val root = folder(Files.createTempDirectory(cache.file.toPath(), "layout-").toFile())
        private val files = File(root, "files")
        private val native = File(files, "native-work-v1")
        private val catalog = File(native, "catalog.json")
        private val manifests = File(native, "manifests")
        private val records = File(native, "records")
        private val named = File(files, "gz-photo-projects-v2")
        private val names = File(files, "named-project-identities")
        private val idDir = File(names, "photo")
        private val idFile = File(idDir, Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray()) + ".id")
        private val index = File(named, "index.json")
        private val cutover = File(named, "cutover")
        private val generations = File(named, "records")
        private val pending = File(files, "pending-exports")
        private val pro = File(files, "gz_pro_projects")
        private val fixture = RegularDngWorkspace(target, root)
        private val prefs = CopyOnWriteArrayList<String>()
        val storage = object : ContextWrapper(fixture.storage) {
            override fun getApplicationContext(): Context = this
            override fun getDataDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                check(!name.contains('/') && !name.contains('\\'))
                prefs.addIfAbsent(name)
                checkPrefs()
                return super.getSharedPreferences(name, mode)
            }
        }
        val store = NativeWorkStore(storage)
        val input = File(inputs, "grid.png")
        private val json = File(inputs, "lens.json")
        val source: Uri
        val lens: Uri

        private val identity: RegularPrecisionSource.Identity
        private val profile = RegularLensProfile(sha(calibration), 1398, 932, 700.0, 700.0,
            698.5, 465.5, .025, 0.0, 0.0, 0.0, 0.0)
        private fun hold(path: File, folder: Boolean = false): Pin {
            val pin = pins.getOrPut(path) { Pin(path, folder) }
            check(pin.folder == folder)
            pin.verify()
            return pin
        }
        private fun folder(path: File) = path.also { hold(it, true) }
        private fun checkPrefs() {
            for (key in prefs) {
                val file = File(File(target.dataDir, "shared_prefs"), root.name + "-" + key + ".xml")
                check(absent(file) && absent(File(file.path + ".bak"))) { "Scoped preference write" }
            }
        }

        init {
            check(storage.filesDir == folder(files))
            check(storage.cacheDir == folder(File(root, "cache")))
            check(storage.dataDir == root && storage.applicationContext === storage)
            inventory()

            val png = sourcePng()
            identity = RegularPrecisionSource.Identity(sha(png), png.size.toLong(), 1398, 932)
            check(profile.matchesSource(RegularPrecisionFormat.PNG16, identity))
            for ((path, bytes) in listOf(input to png, json to calibration)) {
                Files.write(path.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                hold(path).expected(bytes.size.toLong(), sha(bytes))
            }
            source = uri(input)
            lens = uri(json)
            check(source != lens)
            inventory()
        }

        private fun uri(file: File): Uri {
            val parent = inputs
            val authority = target.packageName + ".focusstack"
            val route = "focus-stacks"
            val pin = pins.getValue(file)
            check(file.parentFile == parent && key(file, false) == pin.id)
            pins.getValue(parent).verify()
            val value = FileProvider.getUriForFile(target, authority, file)
            check(value.scheme == "content" && value.authority == authority)
            check(value.pathSegments == listOf(route, parent.name, file.name))
            check(value.query == null && value.fragment == null)
            check(value == Uri.Builder().scheme("content").authority(authority).appendPath(route)
                .appendPath(parent.name).appendPath(file.name).build())
            checkNotNull(target.contentResolver.openFileDescriptor(value, "r")).use {
                val stat = Os.fstat(it.fileDescriptor)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
                check((stat.st_dev to stat.st_ino) == pin.id && key(file, false) == pin.id)
            }
            pins.getValue(parent).verify()
            return value
        }

        // Existing provider roots may contain unrelated items. Inspect only our
        // children there. A newly created root must have no other members.
        private fun providerRoot(pin: Pin, made: Boolean, child: File) {
            pin.verify()
            if (made) {
                val expected = if (child in pins) setOf(child) else emptySet()
                check(checkNotNull(pin.file.listFiles()).toSet() == expected) { "Unexpected provider member" }
                pin.verify()
            }
        }

        private fun providers() {
            storageBase.verify()
            providerRoot(base, madeShared, inputs)
        }

        fun originalPins() {
            providers()
            pins.getValue(inputs).verify()
            pins.getValue(input).verify()
            pins.getValue(json).verify()
            check(uri(input) == source && uri(json) == lens)
            check(checkNotNull(inputs.listFiles()).toSet() == setOf(input, json))
        }

        private fun inventory(full: Boolean = true) {
            cache.verify()
            providers()
            checkPrefs()
            val ids = mutableSetOf(cache.id, storageBase.id, base.id)
            check(ids.size == 3)
            for ((file, pin) in pins) {
                check(ids.add(pin.id))
                pin.verify(full = full)
                if (pin.folder) {
                    val missing = pins.keys.filter { it.parentFile == file }.toMutableSet()
                    Files.newDirectoryStream(file.toPath()).use { children ->
                        for (entry in children) check(missing.remove(entry.toFile())) { "Unexpected private member" }
                    }
                    check(missing.isEmpty()) { "Missing private member" }
                    pin.verify()
                }
            }
        }

        private var head: Pin? = null
        private var stage: Step? = null
        private val versions = linkedMapOf<Step, File>()
        private val documents = linkedSetOf<File>()
        private lateinit var original: String
        private lateinit var generation: File
        private lateinit var saved: JSONObject

        private fun uuid(value: String) = value.also { check(UUID.fromString(it).toString() == it) }
        private fun exact(file: File, bytes: ByteArray) = hold(file).expected(bytes.size.toLong(), sha(bytes))

        fun waiting(step: Step): String? {
            remaining("Read head $step")
            check(step.ordinal == (stage?.ordinal ?: -1) + 1)
            val prior = head
            if (prior != null && stage?.revision != step.revision && !prior.unlinked())
                return "catalog expected=replaced actual=prior"
            if (absent(catalog)) return "catalog expected=present actual=missing"
            if (!absent(File(native, "catalog.json.new"))) return "catalog.new expected=absent actual=present"
            if (!absent(File(native, "catalog.json.bak"))) return "catalog.bak expected=absent actual=present"
            return null
        }

        private fun pinSaved() {
            for (dir in listOf(named, generations, names, idDir)) folder(dir)
            val row = hold(index).json().getJSONArray("rows").getJSONObject(0)
            val id = uuid(row.getString("id"))
            val key = uuid(row.getString("generation"))
            check(setOf(id, key, original).size == 3)
            val redo = versions.getValue(Step.REDO).nameWithoutExtension
            val bytes = JSONObject().put("gzNativeWork", 1).put("manifest", redo).toString().toByteArray()
            generation = File(generations, "$key.raw")
            exact(generation, bytes)
            exact(idFile, id.toByteArray())
            exact(cutover, "gzphotoeditor.projects.v2\n".toByteArray())
            saved = JSONObject().put("id", id).put("name", name).put("version", sha(bytes))
            val expected = JSONObject(saved.toString()).put("byteCount", bytes.size)
                .put("readable", true).put("generation", key)
            exact(index, JSONObject().put("version", 1).put("rows", JSONArray().put(expected)).toString().toByteArray())
        }

        // Reconstruct the unassigned PNG v2 wire bytes. Do not recover or mutate the store.
        private fun manifest(step: Step, id: String, owner: String): String {
            val b = EditDocument()
            val e = b.copy(grade = Grade(exposure = .5f))
            val c = e.copy(precisionLens = RegularLensEdits(calibrationProfile = profile))
            val edit = when (step) {
                Step.B -> b
                Step.E, Step.UNDO -> e
                else -> c
            }
            val undo = when (step) {
                Step.B -> emptyList()
                Step.E, Step.UNDO -> listOf(b)
                else -> listOf(b, e)
            }
            val keys = linkedSetOf<String>()
            fun ref(value: EditDocument): JSONObject {
                val bytes = EditDocumentCodec.encodeBounded(value).toByteArray()
                val hash = sha(bytes)
                val file = File(records, "$hash.raw")
                if (keys.add(hash)) {
                    exact(file, bytes)
                    documents.add(file)
                }
                return JSONObject().put("sha", hash).put("bytes", bytes.size)
            }
            val state = JSONObject().put("owner", owner).put("source", original)
                .put("sourceRevision", 0L).put("contentRevision", step.content)
                .put("uri", source.toString()).put("document", ref(edit)).put("entry", ref(b))
                .put("clean", ref(if (step >= Step.SAVED) c else b)).put("reset", ref(b))
                .put("history", JSONObject().put("undo", JSONArray(undo.map(::ref)))
                    .put("redo", if (step == Step.UNDO) JSONArray().put(ref(c)) else JSONArray()))
            if (step >= Step.SAVED) state.put("saved", saved)
            state.put("precisionSource", JSONObject().put("sha256", identity.sha256)
                .put("bytes", identity.byteLength).put("width", 1398).put("height", 932))
            val bytes = JSONObject().put("version", 2).put("id", id).put("mode", "REGULAR")
                .put("regular", state).put("records", JSONArray(keys.toList()))
                .put("derivatives", JSONArray()).toString().toByteArray()
            val digest = sha(bytes)
            val file = File(manifests, "$digest.json")
            exact(file, bytes)
            check(versions.put(step, file) == null)
            return digest
        }

        fun observe(step: Step) {
            check(waiting(step) == null)
            for (dir in listOf(native, manifests, records)) folder(dir)
            if (step == Step.SAVED) pinSaved()
            if (step.revision != stage?.revision) {
                head?.verify(detached = true)
                head = Pin(catalog, false)
            }
            val pin = checkNotNull(head)
            val expected = JSONObject().put("version", 1).put("revision", step.revision)
                .put("drafts", JSONArray()).put("retired", JSONArray())
            if (step.content != 0L) {
                val row = pin.json().getJSONObject("active")
                val id = uuid(row.getString("id"))
                val owner = uuid(row.getJSONArray("owners").getString(0))
                if (step == Step.B) original = owner
                if (step == Step.REOPENED) {
                    check(setOf(id, owner, original, saved.getString("id"), generation.nameWithoutExtension).size == 5)
                } else check(id == original && owner == original)
                val key = manifest(step, id, owner)
                expected.put("active", JSONObject().put("id", id).put("revision", step.revision)
                    .put("mode", "REGULAR").put("manifest", key).put("owners", JSONArray().put(owner))
                    .put("modes", JSONArray().put("REGULAR"))).put("route", "REGULAR")
            }
            val bytes = expected.toString().toByteArray()
            pin.expected(bytes.size.toLong(), sha(bytes))
            stage = step
            if (step == Step.REOPENED) {
                check(versions.values.distinct().size == 7 && documents.size == 3)
                check(pins.put(catalog, pin) == null)
                for (dir in listOf(pro, pending)) if (!absent(dir)) folder(dir)
                inventory()
            }
            retained(step)
        }

        fun retained(step: Step) {
            remaining("Retained $step")
            check(stage == step)
            checkNotNull(head).verify()
            check(checkNotNull(native.listFiles()).toSet() == setOf(catalog, manifests, records))
            check(checkNotNull(manifests.listFiles()).toSet() == versions.values.toSet())
            check(checkNotNull(records.listFiles()).toSet() == documents)
            for (path in versions.values + documents) pins.getValue(path).verify()
            if (step >= Step.SAVED)
                for (path in listOf(index, generation, idFile, cutover)) pins.getValue(path).verify()
            checkNotNull(head).verify()
            remaining("Retained $step")
        }

        private fun removeOwned(path: File, phase: String) {
            val member = path.toPath()
            failure.get()?.let { throw it }
            remaining(phase, drainLimit)
            failure.get()?.let { throw it }
            check(!Thread.currentThread().isInterrupted) { "Interrupted at $phase" }
            Files.delete(member)
            check(absent(path))
        }

        // Retire only the observed dependency graph. Drop both publication roots before
        // any linked manifest and every workspace dependency before the two private inputs.
        fun release() {

            retained(Step.REOPENED)
            inventory()
            val order = listOf(catalog, index, generation, idFile, cutover) + versions.values.toList().asReversed() +
                documents + listOf(manifests, records, native, generations, named, idDir, names) +
                listOf(pro, pending).filter { it in pins } + listOf(files, storage.cacheDir, root, json, input, inputs)
            check(order.toSet() == pins.keys && order.size == pins.size)
            for ((index, path) in order.withIndex()) {
                failure.get()?.let { throw it }
                remaining("Inspect retirement $index", drainLimit)
                inventory(full = false)
                val pin = pins.getValue(path)
                if (pin.folder) check(checkNotNull(path.list()).isEmpty())
                pin.verify()
                removeOwned(path, "Retire member $index")
                if (!pin.folder) pin.verify(detached = true)
                check(pins.remove(path) === pin)
            }
            inventory()
            if (madeShared) {
                storageBase.verify()
                base.verify()
                check(checkNotNull(shared.list()).isEmpty())
                base.verify()
                removeOwned(shared, "Retire empty private provider directory")
            }
            remaining("Retirement complete", drainLimit)
        }
    }

    private class DockTarget(val row: SemanticsNode, val menu: Boolean) {
        private val chain = generateSequence(row.parent) { it.parent }.toList()
        private val scroller = chain.single { if (menu) SemanticsProperties.VerticalScrollAxisRange in it.config else SemanticsProperties.HorizontalScrollAxisRange in it.config }
        val root = checkNotNull(row.root)
        private val axis = if (menu) scroller.config[SemanticsProperties.VerticalScrollAxisRange] else scroller.config[SemanticsProperties.HorizontalScrollAxisRange]
        private val offset = axis.value()
        private val maximum = axis.maxValue()
        private val viewport = scroller.boundsInRoot
        private val origin = row.positionInRoot
        private val size = row.size
        private val clip = row.boundsInRoot
        private val right = origin.x + size.width
        private val bottom = origin.y + size.height

        init {
            check(chain.none { isDialog().matches(it) })
            check(chain.count { isPopup().matches(it) } == if (menu) 1 else 0)
            if (!menu) check(hasTestTag("regular-develop-tools").matches(scroller)) { "Wrong develop row" }
            for (node in listOf(row, scroller)) {
                check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) {
                    "Detached or replaced lens row"
                }
            }
            check(SemanticsProperties.Disabled !in row.config && row.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            check(!axis.reverseScrolling && maximum.isFinite() && offset in 0f..maximum) {
                "Lens row range offset=$offset max=$maximum"
            }
            check(size.width > 0 && size.height > 0 && size.width <= viewport.width && size.height <= viewport.height &&
                (if (menu) origin.x >= viewport.left && right <= viewport.right
                    else origin.y >= viewport.top && bottom <= viewport.bottom)) {
                "Lens target cannot fit origin=$origin size=$size viewport=$viewport"
            }
        }

        fun request(): Float {
            if (origin.x >= viewport.left && right <= viewport.right && origin.y >= viewport.top && bottom <= viewport.bottom) return 0f
            val delta = (if (menu) origin.y + size.height / 2f - viewport.center.y
                else origin.x + size.width / 2f - viewport.center.x).roundToInt().toFloat()
                .coerceIn(-offset, maximum - offset)
            check(delta != 0f) { "Lens target clipped without range at $offset/$maximum" }
            return delta
        }

        suspend fun move(delta: Float) {
            val scroll = checkNotNull(scroller.config.getOrNull(SemanticsActions.ScrollByOffset))
            val used = scroll(if (menu) Offset(0f, delta) else Offset(delta, 0f))
            val primary = if (menu) used.y else used.x
            val secondary = if (menu) used.x else used.y
            check(secondary == 0f && primary * delta > 0f && abs(primary - delta) <= .5f) {
                "Lens requested=$delta consumed=$used"
            }
        }

        fun verify(first: DockTarget, delta: Float, visible: Boolean) {
            check(root === first.root && scroller.id == first.scroller.id &&
                scroller.layoutInfo === first.scroller.layoutInfo && row.id == first.row.id &&
                row.layoutInfo === first.row.layoutInfo) { "Lens owner or target changed" }
            val travel = offset - first.offset
            val moved = if (menu) first.origin.y - origin.y else first.origin.x - origin.x
            val steady = if (menu) first.origin.x == origin.x else first.origin.y == origin.y
            val progress = if (delta == 0f) travel == 0f else travel * delta > 0f && abs(travel - delta) <= .5f
            check(viewport == first.viewport && maximum == first.maximum && size == first.size &&
                steady && progress && moved == travel) {
                "Lens requested=$delta travel=$travel moved=$moved origin=$origin viewport=$viewport"
            }
            if (visible) check(request() == 0f && clip.left == origin.x && clip.top == origin.y &&
                clip.right == right && clip.bottom == bottom) { "Lens clipped origin=$origin size=$size clip=$clip" }
        }
    }
    private fun misses(vararg errors: String?) = errors.filterNotNull().firstOrNull()
    private fun mismatch(label: String, expected: Any, actual: Any) =
        if (expected == actual) null else "$label expected=$expected actual=$actual"

    private data class Band(val x: Int, val y: Int, val width: Int, val height: Int)
    private var layoutPin: Band? = null
    private val displayed = mutableMapOf<Step, IntArray>()

    private data class WindowFacts(
        val density: Float, val fontScale: Float,
        val left: Int, val top: Int, val right: Int, val bottom: Int
    )
    private var measuredWindow: WindowFacts? = null
    private val completed = linkedSetOf<Step>()
    private var lensTouches = 0
    private var proofTouches = 0
    private var compactMeasured = false

    private inner class Host(private val work: Workspace, private val receiver: Boolean) {
        private var facts: WindowFacts? = null
        private val storage = work.storage
        private val store = work.store
        private val restored = CopyOnWriteArrayList<String>()
        private val events = CopyOnWriteArrayList<String>()
        private val restore = if (receiver)
            listOf("Store recovery started", "Store recovered", "Editor marked ready") else emptyList()
        private val pickers = RegularDngPickers()
        @Volatile private var disposed = false
        private val parent = SupervisorJob()
        private val dispatcher = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, e -> record(e) }
        private val engine = Recomposer(dispatcher)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        var drained = false
            private set

        fun mount(activity: ComponentActivity) {
            remaining("Install layout host")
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
            window = activity.window
            view = ComposeView(activity)
            view.setParentCompositionContext(engine)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalContext provides scoped, LocalActivityResultRegistryOwner provides pickers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {

                        val density = LocalDensity.current
                        val direction = LocalLayoutDirection.current
                        val safe = WindowInsets.safeDrawing
                        val measured = WindowFacts(density.density, density.fontScale,
                            safe.getLeft(density, direction), safe.getTop(density),
                            safe.getRight(density, direction), safe.getBottom(density))
                        SideEffect { facts = measured }
                        PhotoEditorScreen(recoverStandaloneRegular = true, onNativeRestoreStage = {
                            if (disposed) record(AssertionError("Restore callback after shutdown"))
                            restored.add(it)
                            if (restored.toList() != restore.take(restored.size))
                                record(AssertionError("Unexpected restoration at stage ${restored.size}"))
                        }, onNativeExportStage = { event ->

                            events.add(event)
                            record(AssertionError("Unexpected export"))
                        })
                    }
                }
            }
        }

        private fun healthy(phase: String) {
            remaining(phase)
            check(!disposed) { "Activity after layout disposal" }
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

        private val field = hasText("Lens calibration") and hasAnyAncestor(hasTestTag("regular-develop-tools"))
        private val blank = hasText("Choose Options → New Photo to begin.")
        private val activeTag = hasTestTag("regular-lens-calibration-active")
        private val active = activeTag and hasText("Calibration active · 1398 × 932")
        private val exposure = hasContentDescription("Adjust " + DevelopControl.EXPOSURE.label)
        private val rejected = hasText("Could not open calibration.", substring = true)
        private var mediaPicks = 0
        private fun count(match: SemanticsMatcher) = compose.onAllNodes(match).fetchSemanticsNodes().size

        private fun quiet(input: Boolean = false) {
            check(pickers.inputReady == input && !pickers.destinationReady) { "Unexpected picker state" }
            check(!pickers.bracketReady && !pickers.packageDestinationReady && !pickers.packageOriginalsReady) {
                "Unrelated picker"
            }
            check(pickers.dngLaunches == 0 && pickers.tiffLaunches == 0 && pickers.ordinaryLaunches == mediaPicks &&
                pickers.destinationLaunches == 0) { "Unexpected launch count" }
        }

        private fun reveal(field: SemanticsMatcher, menu: Boolean): SemanticsMatcher {
            val first = DockTarget(compose.onNode(field).fetchSemanticsNode(), menu)
            val delta = bounded("Reveal control") {
                withContext(AndroidUiDispatcher.Main) {
                    val row = first.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                        .single { field.matches(it) }
                    val target = DockTarget(row, menu)
                    target.verify(first, 0f, false)
                    val distance = target.request()
                    if (distance != 0f) {
                        healthy("Scroll control")
                        target.move(distance)
                        healthy("Scrolled control")
                    }
                    distance
                }
            }
            frames("Revealed control")
            return SemanticsMatcher("Revealed control") { node ->
                if (!field.matches(node)) false else {
                    DockTarget(node, menu).verify(first, delta, true)
                    true
                }
            }
        }

        private fun tap(label: String, match: SemanticsMatcher, modal: Boolean = false, menu: Boolean = false) {
            val node = compose.onNode(match).assertIsDisplayed().assertIsEnabled()
            val first = node.fetchSemanticsNode()
            val root = checkNotNull(first.root)
            val origin = first.positionInRoot
            val size = first.size
            val panel = if (modal) compose.onNode(isDialog()).fetchSemanticsNode() else null
            frames("Settle $label")
            check(layout("Layout before $label") == null)
            val live = SemanticsMatcher("Stable $label") { now ->
                if (!match.matches(now)) false else {
                    val clip = now.boundsInRoot
                    check(now.id == first.id && now.layoutInfo === first.layoutInfo &&
                        now.layoutInfo.isAttached && now.layoutInfo.isPlaced && now.root === root &&
                        now.positionInRoot == origin && now.size == size && size.width > 0 && size.height > 0 &&
                        clip.left == origin.x && clip.top == origin.y && clip.width == size.width.toFloat() &&
                        clip.height == size.height.toFloat()) { "$label moved, detached or clipped" }
                    check(SemanticsProperties.Disabled !in now.config &&
                        now.config.getOrNull(SemanticsActions.OnClick)?.action != null)
                    if (panel != null) {
                        val owner = generateSequence(now.parent) { it.parent }.single { isDialog().matches(it) }
                        check(owner.id == panel.id) { "Confirmation dialog replaced" }
                        check(owner.layoutInfo === panel.layoutInfo) { "Confirmation layout replaced" }
                        check(owner.root === root) { "Confirmation root changed" }
                    }
                    healthy("Located $label")
                    true
                }
            }
            quiet()
            check(count(isDialog()) == if (modal) 1 else 0)
            check(count(isPopup()) == if (menu) 1 else 0)
            compose.onNode(live).assertIsDisplayed().assertIsEnabled().performTouchInput {
                healthy("Inject $label")
                click(center)
            }
            healthy("Injected $label")
            frames("Touched $label")
        }

        private val back = hasContentDescription("Back") and hasAnyAncestor(hasTestTag("workspace-header"))
        private val undo = hasContentDescription("Undo") and hasAnyAncestor(hasTestTag("workspace-header"))
        private val redo = hasContentDescription("Redo") and hasAnyAncestor(hasTestTag("workspace-header"))
        private val plus = hasText("+0.50") and hasAnyAncestor(hasTestTag("regular-adjustment-summary"))

        private fun command(id: String, label: String) {
            tap("Options", hasTestTag("workspace-options"))
            val match = hasTestTag("workspace-command-$id") and hasText(label) and hasAnyAncestor(isPopup())
            await("Show $id") { mismatch("commands", 1, count(match)) }
            tap(id, reveal(match, true), menu = true)
            await("Dismiss $id") { mismatch("popups", 0, count(isPopup())) }
        }

        private fun deliveredInput(uri: Uri, kind: RegularFixtureInput) {
            await("Pick $kind") { mismatch("input", true, pickers.inputReady) }
            bounded("Deliver $kind") {
                withContext(AndroidUiDispatcher.Main) {
                    quiet(input = true)
                    healthy("Supply $kind")
                    pickers.deliverInput(uri, kind)
                    quiet()
                }
            }
        }

        private fun progress(node: SemanticsNode, value: Float) {
            val info = node.config[SemanticsProperties.ProgressBarRangeInfo]
            check(info.range == -2f..2f && info.current == value && info.steps == 0) {
                "Exposure expected=$value actual=${info.current}"
            }
            check(SemanticsProperties.Disabled !in node.config)
        }

        private fun setExposure() {
            val first = compose.onNode(exposure).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            progress(first, 0f)
            val root = checkNotNull(first.root)
            val box = first.boundsInRoot
            frames("Exposure settled")
            bounded("One exposure gesture") {
                withContext(AndroidUiDispatcher.Main) {
                    val live = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single { exposure.matches(it) }
                    check(live.id == first.id && live.layoutInfo === first.layoutInfo && live.root === root &&
                        live.layoutInfo.isAttached && live.layoutInfo.isPlaced && live.boundsInRoot == box) {
                        "Exposure owner moved"
                    }
                    progress(live, 0f)
                    val set = checkNotNull(live.config.getOrNull(SemanticsActions.SetProgress)?.action)
                    healthy("Set exposure")
                    check(set(.5f)) { "Exposure was not handled" }
                }
            }
        }

        private fun history(undoable: Boolean, redoable: Boolean) {
            for ((match, enabled) in listOf(undo to undoable, redo to redoable)) {
                val button = compose.onNode(match).assertIsDisplayed().fetchSemanticsNode()
                check((SemanticsProperties.Disabled !in button.config) == enabled) {
                    "Unexpected history availability"
                }
            }
        }

        private fun showBlank() {
            compose.onNode(blank).assertIsDisplayed()
            check(count(back) == 0 && count(exposure) == 0 && count(field) == 0) { "Expected blank editor" }
            history(false, false)
        }

        private lateinit var window: Window
        @Volatile private var pendingCopy: CompletableDeferred<IntArray>? = null
        private val canvas = hasContentDescription("Photo editing canvas. Tap to hide or show tools.")

        private fun checkProofOff(paired: Boolean = false) {
            val proof = hasText("Proof") and hasAnyAncestor(hasTestTag("regular-develop-tools"))
            check(count(hasText("Color profile") and hasAnyAncestor(hasTestTag("regular-develop-tools"))) == 1)
            tap("Inspect proof", reveal(proof, false))
            if (paired) proofTouches++
            check(count(hasText("Working range")) == 1)
            val off = compose.onNode(hasText("Off")).assertIsDisplayed().fetchSemanticsNode()
            check(off.config.getOrNull(SemanticsProperties.Selected) == true) { "Proof not off" }
            val wide = compose.onNode(hasText("Display P3 preview")).fetchSemanticsNode()
            check(wide.config.getOrNull(SemanticsProperties.Selected) != true &&
                count(hasTestTag("regular-display-preview-state")) == 0 &&
                count(hasTestTag("regular-output-proof-state")) == 0) { "Unexpected preview mode" }
            tap("Close proof", reveal(proof, false))
            if (paired) proofTouches++
            compose.onNode(exposure).assertIsDisplayed()
        }

        // Only a pixel copy of the existing window. The one test-owned bitmap stays with
        // its callback even if the waiter is cancelled. No screenshot is stored or logged.
        private val logged = mutableSetOf<String>()
        private fun fullFacts(): WindowFacts {
            val now = checkNotNull(facts)
            check(now.density > 0 && now.fontScale > 0 && view.height / now.density > 400f)
            check(view.scaleX == 1f && view.scaleY == 1f && view.isAttachedToWindow &&
                view.width == (view.parent as ViewGroup).width && view.height == (view.parent as ViewGroup).height)
            check(measuredWindow == null || measuredWindow == now) {
                "Window facts changed expected=$measuredWindow actual=$now"
            }
            measuredWindow = now
            return now
        }

        private fun band(first: SemanticsNode, step: Step, phase: String, sampling: Boolean = true): Band {
            healthy("Screen owner $step")
            check(view.isAttachedToWindow && view.isShown && view.hasWindowFocus() && view.hasComposition &&
                view.rootView === window.decorView && view.width in 720..4096 && view.height >= view.width) {
                "Unverified window at $step"
            }
            val root = checkNotNull(first.root)
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            val canvases = nodes.filter { canvas.matches(it) }
            check(canvases.size == 1) { "$phase $step canvas expected=1 actual=${canvases.size}" }
            val live = canvases.single()
            val v = live.config[RegularCanvasViewportKey]
            check(live.root === root && live.id == first.id && live.layoutInfo === first.layoutInfo &&
                live.layoutInfo.isAttached && live.layoutInfo.isPlaced && live.positionInRoot == Offset.Zero &&
                live.boundsInRoot.width == view.width.toFloat() && live.boundsInRoot.height == view.height.toFloat() &&
                live.size.width == view.width && live.size.height == view.height) { "Changed canvas at $step" }
            check(v.tool == "LOOKS" && v.zoom == 1f && v.panX == 0f && v.panY == 0f &&
                v.precisionControl == null) { "Not Fit/Exposure at $phase $step" }
            val now = fullFacts()
            val top = view.height / 2 - 12
            val bottom = top + 24
            val header = hasTestTag("workspace-header")
            val tools = hasTestTag("regular-develop-tools")
            val before = hasText("Before")
            val edited = hasText("Edited")
            val proof = hasTestTag("regular-output-proof-state")
            val wide = hasTestTag("regular-display-preview-state")
            val compact = hasTestTag("regular-compact-controls")
            val switching = step == Step.C || step == Step.UNDO || step == Step.REDO
            val expectedChip = lensChip(!sampling)
            var chips = 0
            var chipSelection = false
            var chipLive = false
            var chipEnabled = false
            var compactCount = 0
            var compactTop = Float.NaN
            var headers = 0
            var docks = 0
            var buttons = 0
            var comparisons = 0
            var indicators = 0
            var headerBottom = Float.NaN
            var toolsTop = Float.NaN
            var beforeTop = Float.NaN
            var disabled = false
            var covered = 0
            var firstCover = "none"
            for (node in nodes) {
                val box = node.boundsInRoot
                if (compact.matches(node)) { compactCount++; compactTop = box.top }
                if (switching && field.matches(node)) {
                    chips++
                    chipSelection = expectedChip.matches(node)
                    chipLive = node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced
                    chipEnabled = SemanticsProperties.Disabled !in node.config &&
                        node.config.getOrNull(SemanticsActions.OnClick)?.action != null
                }
                if (header.matches(node)) { headers++; headerBottom = box.bottom }
                if (tools.matches(node)) { docks++; toolsTop = box.top }
                if (before.matches(node)) {
                    buttons++
                    beforeTop = box.top
                    disabled = SemanticsProperties.Disabled in node.config
                }
                if (edited.matches(node)) comparisons++
                if (proof.matches(node) || wide.matches(node)) indicators++
                if (SemanticsProperties.Text in node.config && box.bottom > top && box.top < bottom) {
                    if (covered == 0) firstCover = "${box.top}..${box.bottom}"
                    covered++
                }
            }
            // A tall Lens panel is allowed only outside the sampling interval.
            val controls = live.config.getOrNull(SemanticsProperties.StateDescription) == "Editing controls shown"
            val unmet = when {
                headers != 1 -> "header count"
                docks != 1 -> "tools count"
                buttons != 1 -> "Before count"
                !(headerBottom <= top) -> "header bottom"
                sampling && !(toolsTop >= bottom) -> "tools top"
                compactCount != 0 -> "unexpected compact parent"
                !(beforeTop >= bottom) -> "Before top"
                disabled -> "Before disabled"
                comparisons != 0 -> "Edited"
                sampling && covered != 0 -> "overlapping text"
                !controls -> "hidden controls"
                indicators != 0 -> "preview indicators"
                switching && chips != 1 -> "Lens chip count"
                switching && !chipSelection -> "Lens selection"
                switching && !chipLive -> "Lens owner"
                switching && !chipEnabled -> "Lens unavailable"
                else -> null
            }
            check(unmet == null) {
                "$phase $step failed $unmet band=$top..$bottom header=$headers@$headerBottom " +
                    "tools=$docks@$toolsTop Before=$buttons@$beforeTop disabled=$disabled Edited=$comparisons " +
                    "compact=$compactCount@$compactTop lens=$chips selectionMatch=$chipSelection " +
                    "live=$chipLive enabled=$chipEnabled sampling=$sampling " +
                    "overlap=$covered first=$firstCover controls=$controls indicators=$indicators"
            }
            if (logged.add("$phase-$step")) {
                val parentRow = nodes.single { tools.matches(it) }
                val axis = parentRow.config[SemanticsProperties.HorizontalScrollAxisRange]
                val gridHeight = nodes.singleOrNull {
                    hasText("Pinhole OpenCV JSON must match the developed 1398 × 932 pixel grid.").matches(it)
                }?.size?.height ?: 0
                val chip = nodes.single { field.matches(it) }
                val wrapHeight = nodes.singleOrNull { activeTag.matches(it) }?.size?.height ?: 0
                android.util.Log.i("GZLensLayout", "FULL $step $phase w=${view.width} h=${view.height} " +
                    "insets=$now band=$top..$bottom header=$headerBottom tools=$toolsTop " +
                    "before=$beforeTop overlap=$covered lens=$chips sampling=$sampling " +
                    "chip=${chip.boundsInRoot} scroll=${axis.value()}/${axis.maxValue()} " +
                    "gridHeight=$gridHeight activeHeight=$wrapHeight")
            }
            val pos = IntArray(2)
            view.getLocationInWindow(pos)
            val region = Band(pos[0], pos[1], view.width, view.height)
            check(layoutPin == null || region == layoutPin) { "Canvas bounds changed at $step" }
            layoutPin = region
            return region
        }

        private fun readBand(step: Step, owner: SemanticsNode?): IntArray {
            quiet()
            check(count(isDialog()) == 0 && count(isPopup()) == 0) { "Modal at $step" }
            val first = compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            val result = bounded("Read screen $step") {
                val done = CompletableDeferred<IntArray>()
                withContext(AndroidUiDispatcher.Main) {
                    if (owner != null) check(first.root === owner.root && first.id == owner.id &&
                        first.layoutInfo === owner.layoutInfo) { "Replaced preview before copy at $step" }
                    val at = band(first, step, "Pre-copy")
                    val top = at.y + at.height / 2 - 12
                    val region = Rect(at.x + 1, top, at.x + at.width - 1, top + 24)
                    check(region.left >= 0 && top >= 0 && region.right <= window.decorView.width &&
                        region.bottom <= window.decorView.height) { "Copy clipped at $step" }
                    check(pendingCopy == null)
                    val dst = Bitmap.createBitmap(region.width(), region.height(), Bitmap.Config.ARGB_8888)
                    pendingCopy = done
                    try {
                        PixelCopy.request(window, region, dst, { status ->
                            var issue: Throwable? = null
                            var data: IntArray? = null
                            try {
                                check(status == PixelCopy.SUCCESS) { "Copy result $status at $step" }
                                check(pendingCopy === done && band(first, step, "Callback") == at) {
                                    "Stale copy at $step"
                                }
                                val pixels = IntArray(dst.width * dst.height)
                                dst.getPixels(pixels, 0, dst.width, 0, 0, dst.width, dst.height)
                                healthy("Read pixels $step")
                                data = pixels
                            } catch (e: Throwable) {
                                issue = e
                            } finally {
                                try { dst.recycle() } catch (e: Throwable) {
                                    val earlier = issue
                                    if (earlier == null) issue = e else if (e !== earlier) earlier.addSuppressed(e)
                                }
                            }
                            val error = issue
                            if (error == null) done.complete(checkNotNull(data)) else done.completeExceptionally(error)
                        }, Handler(Looper.getMainLooper()))
                    } catch (e: IllegalArgumentException) {
                        // The API refused the arguments synchronously before accepting a request.
                        try { dst.recycle() } catch (other: Throwable) { if (other !== e) e.addSuppressed(other) }
                        done.completeExceptionally(e)
                        throw e
                    }
                }
                done.await()
            }
            healthy("Completed screen copy $step")
            check(pendingCopy?.isCompleted == true)
            pendingCopy = null
            check(result.all { it ushr 24 == 255 } && result.any { it and 0x00ffffff != 0 } &&
                result.any { it != result[0] }) { "Blank or transparent sample at $step" }
            return result
        }

        private fun distance(a: IntArray, b: IntArray, tolerance: Int = 2): Int {
            check(a.size == b.size)
            var changed = 0
            for (i in a.indices) {
                val x = a[i]
                val y = b[i]
                if (abs((x and 255) - (y and 255)) > tolerance ||
                    abs(((x ushr 8) and 255) - ((y ushr 8) and 255)) > tolerance ||
                    abs(((x ushr 16) and 255) - ((y ushr 16) and 255)) > tolerance) changed++
            }
            return changed
        }

        // Two inclusive +/-2 return bands can overlap at a difference of four.
        // Count pixel positions, not channels. Both captures must independently clear every earlier state.
        private fun requireSeparate(step: Step, capture: String, pixels: IntArray) {
            val earlier = when (step) {
                Step.B -> emptyList()
                Step.E -> listOf(Step.B)
                Step.C -> listOf(Step.B, Step.E)
                else -> error("Unexpected preview baseline $step")
            }
            check(displayed.keys.toList() == earlier) { "Wrong earlier baselines at $step" }
            for (old in earlier) {
                val separate = distance(pixels, displayed.getValue(old), tolerance = 4)
                check(separate >= 24) { "$step $capture vs $old expected>=24 separated pixels actual=$separate" }
            }
        }

        // A stale SDR preview is legal while rendering. Wait only on the known predecessor.
        // A published return to E must precede Redo, which rules out reusing a still-current C.
        private fun observePreview(step: Step, owner: SemanticsNode? = null) {
            if (step == Step.B || step == Step.REOPENED) checkProofOff()
            val (prior, target) = when (step) {
                Step.B -> null to null
                Step.E -> Step.B to null
                Step.C -> Step.E to null
                Step.UNDO -> Step.C to Step.E
                Step.REDO -> Step.E to Step.C
                Step.REOPENED -> null to Step.C
                Step.SAVED, Step.CLOSED, Step.DRAINED, Step.BLANK -> error("No preview transition at $step")
            }
            var accepted: IntArray? = null
            await("Present $step") {
                val pixels = readBand(step, owner)
                if (prior != null && distance(pixels, displayed.getValue(prior)) == 0) {
                    "prior $prior still displayed"
                } else {
                    if (target != null) {
                        check(distance(pixels, displayed.getValue(target)) == 0) { "Unexpected published pixels at $step" }
                    } else {
                        requireSeparate(step, "first", pixels)
                    }
                    accepted = pixels
                    null
                }
            }
            val first = checkNotNull(accepted)
            frames("Recheck published $step")
            val second = readBand(step, owner)
            check(distance(first, second) == 0) { "Unstable display at $step" }
            if (target == null) {
                requireSeparate(step, "stored", second)
                check(displayed.put(step, second) == null)
            } else check(distance(second, displayed.getValue(target)) == 0) { "Lost target at $step" }
            check(completed.add(step))
            healthy("Published $step")
        }

        private fun lensChip(open: Boolean) = field and SemanticsMatcher("Lens open=$open") { node ->
            // DockChip adds the Selected property only to the current choice.
            val selected = node.config.getOrNull(SemanticsProperties.Selected)
            if (open) selected == true else selected == null
        }

        private fun observeFromExposure(step: Step) {
            check(step == Step.C || step == Step.UNDO || step == Step.REDO)
            val owner = compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            val grid = hasText("Pinhole OpenCV JSON must match the developed 1398 × 932 pixel grid.")
            fun retained(phase: String, open: Boolean) {
                healthy(phase)
                quiet()
                check(!receiver && restored.isEmpty() && events.isEmpty() && pendingCopy == null)
                check(count(isDialog()) == 0 && count(isPopup()) == 0 && count(rejected) == 0)
                compose.onNode(back).assertIsDisplayed().assertIsEnabled()
                history(true, step == Step.UNDO)
                compose.onNode(lensChip(open)).assertIsEnabled()
                if (open) {
                    compose.onNode(grid).assertIsDisplayed()
                    if (step == Step.UNDO) check(count(activeTag) == 0)
                    else compose.onNode(active).assertIsDisplayed()
                } else {
                    check(count(grid) == 0 && count(activeTag) == 0)
                    progress(compose.onNode(exposure).assertIsDisplayed().fetchSemanticsNode(), .5f)
                    compose.onNode(plus).assertIsDisplayed()
                }
                val leases = bounded("Leases $phase") { store.outstandingStageLeasesForTest() }
                check(leases == 0) { "$phase leases expected=0 actual=$leases" }
                work.retained(step)
                bounded("Canvas $phase") {
                    withContext(AndroidUiDispatcher.Main) {
                        band(owner, step, phase, sampling = !open)
                    }
                }
                healthy(phase)
            }
            retained("Lens before $step", true)
            tap("Close Lens $step", reveal(lensChip(true), false))
            lensTouches++
            retained("Exposure before proof $step", false)
            checkProofOff(paired = true)
            retained("Exposure before copy $step", false)
            observePreview(step, owner)
            retained("Exposure after copy $step", false)
            tap("Restore Lens $step", reveal(lensChip(false), false))
            lensTouches++
            retained("Lens restored $step", true)
        }

        private fun checkpoint(step: Step) {
            val comparePixels = when (step) {
                Step.B, Step.E, Step.C, Step.UNDO, Step.REDO, Step.REOPENED -> true
                Step.SAVED, Step.CLOSED, Step.BLANK -> false
                Step.DRAINED -> error("Drain belongs to the joined producer")
            }
            await("Publish $step") {
                quiet()
                val block = work.waiting(step)
                val leases = bounded("Read leases $step") { store.outstandingStageLeasesForTest() }
                misses(block, mismatch("leases", 0, leases), mismatch("dialogs", 0, count(isDialog())),
                    mismatch("popups", 0, count(isPopup())))
            }
            frames("Published $step")
            healthy("First stable observation $step")
            check(layout("Observe $step") == null)
            check(restored.toList() == restore && events.isEmpty()) { "Unexpected work before $step" }
            if (step == Step.CLOSED || step == Step.BLANK) showBlank()
            else {
                compose.onNode(back).assertIsDisplayed().assertIsEnabled()
                history(step != Step.B, step == Step.UNDO)
                if (step in listOf(Step.B, Step.E, Step.REOPENED)) {
                    progress(compose.onNode(exposure).assertIsDisplayed().fetchSemanticsNode(),
                        if (step == Step.B) 0f else .5f)
                    if (step != Step.B) compose.onNode(plus).assertIsDisplayed()
                } else {
                    check(count(rejected) == 0)
                    if (step == Step.UNDO) check(count(activeTag) == 0)
                    else compose.onNode(active).assertIsDisplayed()
                }
            }
            work.observe(step)
            if (step == Step.SAVED) {
                check(lensTouches == 6 && proofTouches == 6)
                compose.onNode(lensChip(true)).assertIsDisplayed().assertIsEnabled()
                work.retained(step)
            }
            if (comparePixels) {
                if (step == Step.C || step == Step.UNDO || step == Step.REDO) observeFromExposure(step)
                else observePreview(step)
            }
            healthy("Verified $step")
        }

        private fun panel() {
            tap("Lens calibration", reveal(field, false))
            compose.onNode(hasText("Pinhole OpenCV JSON must match the developed 1398 × 932 pixel grid."))
                .assertIsDisplayed()
        }

        private fun producer() {
            showBlank()
            command("open_media", "Open 16-bit PNG…")
            mediaPicks = 1
            deliveredInput(work.source, RegularFixtureInput.ORDINARY)
            checkpoint(Step.B)
            setExposure()
            checkpoint(Step.E)
            panel()
            check(count(activeTag) == 0)
            tap("Calibration picker", hasText("Open calibration…"))
            deliveredInput(work.lens, RegularFixtureInput.LENS_CALIBRATION)
            await("Read calibration") {
                check(count(rejected) == 0 && count(activeTag) == 0) { "Premature or rejected profile" }
                mismatch("confirmation", 1, count(isDialog()))
            }
            compose.onNode(hasText("Apply lens calibration?") and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNode(hasText("Use this 1398 × 932 profile", substring = true) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            tap("Apply", hasText("Apply calibration") and hasAnyAncestor(isDialog()), modal = true)
            checkpoint(Step.C)
            tap("Undo", undo)
            checkpoint(Step.UNDO)
            tap("Redo", redo)
            checkpoint(Step.REDO)
            command("save", "Save project")
            val title = hasText("Save editable project") and hasAnyAncestor(isDialog())
            await("Create named work") { mismatch("Save dialog", 1, count(title)) }
            val field = SemanticsMatcher("Project name") { SemanticsActions.SetText in it.config } and
                hasAnyAncestor(isDialog())
            val editor = compose.onNode(field).assertIsDisplayed().assertIsEnabled()
            check(editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty())
            healthy("Set project name")
            editor.performTextReplacement(name)
            frames("Name installed")
            check(editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == name)
            tap("Save", hasText("Save") and hasAnyAncestor(isDialog()), modal = true)
            val saved = hasText("Project saved on your phone")
            await("Saved notice") {
                check(count(hasText("Project was not saved", substring = true)) == 0) { "Save rejected" }
                val notices = count(saved)
                check(notices <= 1) { "Duplicate Save notices" }
                if (notices == 1) compose.onNode(saved).assertIsDisplayed()
                mismatch("Saved receipt", 1, notices)
            }
            checkpoint(Step.SAVED)
            work.originalPins()
            tap("Close", back)
            checkpoint(Step.CLOSED)
        }

        private fun consumer() {
            checkpoint(Step.BLANK)
            command("open_project", "Open project…")
            val title = hasText("My editable projects") and hasAnyAncestor(isDialog())
            await("Named chooser") { mismatch("named chooser", 1, count(title)) }
            val open = hasText("Open project") and hasAnyAncestor(isDialog())
            check(SemanticsProperties.Disabled in compose.onNode(open).fetchSemanticsNode().config)
            check(count(hasText("Saved project unavailable")) == 0 && count(hasText("Working drafts")) == 0)
            tap("Choose saved name", hasText(name) and hasAnyAncestor(isDialog()), modal = true)
            tap("Named Open", open, modal = true)
            checkpoint(Step.REOPENED)
            panel()
            compose.onNode(active).assertIsDisplayed()
            check(count(rejected) == 0 && count(activeTag) == 1)
            work.originalPins()
            check(lensTouches == 6 && proofTouches == 6)
            check(completed.toList() == listOf(Step.B, Step.E, Step.C, Step.UNDO, Step.REDO, Step.REOPENED))
            // The fresh receiver has already completed the full-size comparison. Constrain
            // its actual view at the original density. The chrome branch can lose panel-local
            // remember state. Measure the branch that exists, never manufacture a visible row.
            val owner = compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            val old = checkNotNull(layoutPin)
            val now = checkNotNull(measuredWindow)
            val heightPx = (399f * now.density).toInt()
            check(heightPx in 25 until old.height)
            bounded("Constrain receiver") {
                withContext(AndroidUiDispatcher.Main) {
                    healthy("Before compact layout")
                    check(fullFacts() == now && view.width == old.width && view.height == old.height)
                    view.layoutParams = view.layoutParams.apply { height = heightPx }
                }
            }
            await("Compact chrome") {
                val actual = bounded("Read compact height") {
                    withContext(AndroidUiDispatcher.Main) { view.height }
                }
                val count = count(hasTestTag("regular-compact-controls"))
                check(count <= 1) { "Duplicate compact controls count=$count" }
                misses(mismatch("height", heightPx, actual), mismatch("compact parent", 1, count))
            }
            fun geometry(): String = bounded("Compact geometry") {
                withContext(AndroidUiDispatcher.Main) {
                    healthy("Measure compact")
                    val root = checkNotNull(owner.root)
                    val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    fun find(m: SemanticsMatcher) = nodes.single { m.matches(it) }
                    val live = find(canvas)
                    val viewport = live.config[RegularCanvasViewportKey]
                    val pos = IntArray(2)
                    view.getLocationInWindow(pos)
                    check(facts == now && view.scaleX == 1f && view.scaleY == 1f &&
                        view.isAttachedToWindow && view.isShown && view.hasWindowFocus() &&
                        view.rootView === window.decorView && view.hasComposition &&
                        view.width == old.width && view.height == heightPx && heightPx / now.density <= 400f)
                    check(live.root === root && live.layoutInfo === owner.layoutInfo && live.id == owner.id &&
                        live.layoutInfo.isAttached && live.layoutInfo.isPlaced && live.positionInRoot == Offset.Zero &&
                        live.size.width == old.width && live.size.height == heightPx &&
                        live.boundsInRoot.width == old.width.toFloat() && live.boundsInRoot.height == heightPx.toFloat() &&
                        viewport.tool == "LOOKS" && viewport.zoom == 1f && viewport.panX == 0f &&
                        viewport.panY == 0f && viewport.precisionControl == null)
                    val panel = find(hasTestTag("regular-compact-controls"))
                    val tools = find(hasTestTag("regular-develop-tools"))
                    check(generateSequence(tools.parent) { it.parent }.any { it.id == panel.id })
                    val axis = panel.config[SemanticsProperties.VerticalScrollAxisRange]
                    val offset = axis.value()
                    val maximum = axis.maxValue()
                    check(maximum.isFinite() && offset in 0f..maximum)
                    val header = find(hasTestTag("workspace-header")).boundsInRoot
                    val clip = panel.boundsInRoot
                    val row = tools.boundsInRoot
                    val before = find(hasText("Before"))
                    val footer = before.boundsInRoot
                    val lens = find(field)
                    val chip = lens.boundsInRoot
                    val selected = lens.config.getOrNull(SemanticsProperties.Selected) == true
                    val top = heightPx / 2 - 12
                    val bottom = top + 24
                    val overlaps = nodes.count {
                        val box = it.boundsInRoot
                        SemanticsProperties.Text in it.config && box.top < bottom && box.bottom > top
                    }
                    check(clip.height > 0 && clip.width > 0 && header.height > 0 && footer.height > 0)
                    check(SemanticsProperties.Disabled !in before.config && nodes.none { hasText("Edited").matches(it) })
                    val chipVisible = chip.width > 0f && chip.height > 0f &&
                        chip.width == lens.size.width.toFloat() && chip.height == lens.size.height.toFloat()
                    val blocked = when {
                        header.bottom > top -> "header"
                        clip.top < bottom -> "compact"
                        row.height <= 0 || row.top < bottom -> "tools"
                        footer.top < bottom -> "footer"
                        overlaps > 0 -> "text"
                        else -> "none"
                    }
                    "COMPACT h=$heightPx w=${view.width} offsets=${pos[0]},${pos[1]} density=${now.density} " +
                        "safe=${heightPx - now.top - now.bottom} available=${clip.top - header.bottom} band=$top..$bottom header=${header.bottom} " +
                        "clip=$clip tools=$row before=${footer.top} scroll=$offset/$maximum " +
                        "lens=$chip fullyVisible=$chipVisible selected=$selected text=$overlaps blocked=$blocked"
                }
            }
            frames("Compact settled")
            val first = geometry()
            frames("Compact stable")
            val second = geometry()
            check(first == second) { "Unstable compact first=$first last=$second" }
            check(pendingCopy == null && count(isDialog()) == 0 && count(isPopup()) == 0)
            check(bounded("Compact leases") { store.outstandingStageLeasesForTest() } == 0)
            work.retained(Step.REOPENED)
            android.util.Log.i("GZLensLayout", second)
            healthy("Compact geometry only")
            compactMeasured = true
        }

        fun exercise() {
            await("layout mounted") { layout("layout layout") }
            await("Startup Ready") {
                val seen = restored.toList()
                check(seen == restore.take(seen.size))
                misses(mismatch("ready milestones", restore.size, seen.size), mismatch("blank", 1, count(blank)))
            }
            frames("Startup settled")
            bounded("Initial window") {
                withContext(AndroidUiDispatcher.Main) {
                    val now = fullFacts()
                    android.util.Log.i("GZLensLayout", "FULL initial receiver=$receiver w=${view.width} h=${view.height} " +
                        "decor=${window.decorView.width}x${window.decorView.height} metrics=$now")
                }
            }
            quiet()
            if (receiver) consumer() else producer()
            healthy("Finished editor")
        }

        fun stop() {
            draining = true
            drainLimit = minOf(if (receiver || failure.get() != null) deadline + 30_000L else deadline,
                SystemClock.elapsedRealtime() + 30_000L)
            pendingCopy?.let { owner ->
                attempt { bounded("Retire screen copy", drainLimit) { owner.await() } }
            }
            disposed = true
            if (::runner.isInitialized) attempt { check(runner.isActive) }
            if (::view.isInitialized) {
                attempt { onMain("Detach layout view") { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain("Dispose layout composition") { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain layout recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join layout runner", drainLimit) { runner.join() }
                bounded("Drain layout children", drainLimit) { parent.join() }
                bounded("Retire layout leases", drainLimit) { check(store.outstandingStageLeasesForTest() == 0) }
                check(parent.isCompleted) { "Parent still active" }
                check(parent.children.none()) { "Reader or writer still active" }
                check(!::runner.isInitialized || runner.isCompleted) { "Runner still active" }
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) onMain("Verify layout detachment") { check(!view.isAttachedToWindow && !view.hasComposition) }
                quiet()
                remaining("Confirm layout shutdown", drainLimit)
                check(restored.toList() == restore) { "Unexpected final restore state" }
                check(events.isEmpty()) { "Unexpected final writer state" }
                check(pendingCopy?.isCompleted != false) { "Screen copy still in flight" }
                drained = true
            }
        }
    }

    private fun mounted(work: Workspace, receiver: Boolean) {
        val host = Host(work, receiver)
        var stopped = false
        try {
            remaining("Launch layout host")
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { activity -> attempt { host.mount(activity) } }
                    remaining("Mounted layout host")
                    host.exercise()
                } catch (error: Throwable) {
                    record(error)
                } finally {
                    stopped = true
                    host.stop()
                }
            }
        } catch (error: Throwable) {
            record(error)
        } finally {
            if (!stopped) attempt { host.stop() }
        }
        failure.get()?.let { throw it }
        check(host.drained)
        draining = false
        drainLimit = deadline + 30_000L
        remaining("layout host ended")
    }

    @Test fun lensAndExposurePreserveTheSampleWindow() {
        deadline = SystemClock.elapsedRealtime() + 420_000L
        drainLimit = deadline + 30_000L
        var retained: Workspace? = null
        try {
            val work = Workspace(InstrumentationRegistry.getInstrumentation().targetContext)

            retained = work
            work.originalPins()
            mounted(work, receiver = false)
            work.observe(Step.DRAINED)
            work.originalPins()
            mounted(work, receiver = true)
            check(compactMeasured && completed.size == 6 && lensTouches == 6 && proofTouches == 6)
            work.retained(Step.REOPENED)
            work.originalPins()
            remaining("Before layout retirement")
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
            retained = null
            work.release()
        } catch (error: Throwable) {
            record(error)
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
            retained?.let { work -> attempt { work.originalPins() } }
        } finally {
            displayed.clear()
            for (fd in handles.asReversed()) attempt { Os.close(fd) }
            attempt { remaining("Closed layout handles", drainLimit) }
        }

        failure.get()?.let { throw it }
        check(!Thread.currentThread().isInterrupted)
        remaining("Before layout pass", drainLimit)
        android.util.Log.i("GZLensLayout", "PASS full=6 lens=6 proof=6 compact=geometry")
        check(!Thread.currentThread().isInterrupted)
        remaining("After layout pass", drainLimit)
    }
}
