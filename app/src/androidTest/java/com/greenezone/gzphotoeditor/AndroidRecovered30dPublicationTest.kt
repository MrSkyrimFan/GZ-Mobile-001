package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import kotlinx.coroutines.CompletableDeferred
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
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
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.performTextReplacement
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import android.os.Process
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.StandaloneRegularCheckpointProbe
import com.greenezone.gzphotoeditor.Declared30dExpectation.Phase
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Immutable handoff. manifest is the pre-acknowledgement named link, not the active clean head. */
private data class RecoveredPublicationOwner(
    val productId: String,
    val workId: String,
    val ownerId: String,
    val sourceId: String,
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    val document: EditDocument,
    val history: EditHistory,
    val saved: NamedProjectRef,
    val manifest: NativeManifestRef
)

// The registered publication keeps the named payload linked to dirty C.
private data class PublicationSeal(
    val attempt: String,
    val pid: Int,
    val generation: String,
    val savedDigest: String,
    val manifestDigest: String,
    val original: Recovered30dWitness.Pin,
    val profile: Recovered30dWitness.Pin,
    val emptyTarget: Recovered30dWitness.Pin
)

private data class ProducerSeal(
    val owner: RecoveredPublicationOwner,
    val publication: PublicationSeal
)

/** Only the registered instrumentation asset and a fresh private delivery. */
@RunWith(AndroidJUnit4::class)
class AndroidRecovered30dPublicationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val process = Process.myPid()
    private val format = RegularPrecisionFormat.CANON_30D_CR2
    private val attemptId = UUID.randomUUID().toString()
    private val name = "Publication C"
    private val identity = RegularPrecisionSource.Identity(
        "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f", 9_254_110L, 3504, 2336)
    private val profile = RegularLensProfile(
        "2b620ac5dfed197f62436c0a28a40cb1879e232e3a89f0566e6d8b576a0a16a2", 3504, 2336, 1600.0, 1600.0,
        1752.0, 1168.0, .0078125, 0.0, 0.0, 0.0, 0.0)
    private val b = EditDocument()
    private val e = EditDocument(grade = Grade(exposure = .5f))
    private val c = e.copy(precisionLens = RegularLensEdits(calibrationProfile = profile))
    private val edited = EditHistory(listOf(b, e))
    private fun uuid(value: String) = value.also { check(UUID.fromString(it).toString() == it) }

    private var deadline = 0L
    private var drainLimit = 0L
    @Volatile private var draining = false
    private lateinit var caller: Thread
    @Volatile private var restoreInterrupt = false
    private val failure = AtomicReference<Throwable?>()
    private fun record(error: Throwable) {
        if (error is InterruptedException && Thread.currentThread() === caller) restoreInterrupt = true
        if (!failure.compareAndSet(null, error)) {
            val first = checkNotNull(failure.get())
            if (first !== error && first.suppressed.none { it === error }) first.addSuppressed(error)
        }
    }

    private fun attempt(action: () -> Unit) {
        try { action() } catch (error: Throwable) { record(error) }
    }

    private fun uninterrupted(phase: String) {
        failure.get()?.let { throw it }
        check(Process.myPid() == process)
        if (caller.isInterrupted) restoreInterrupt = true
        check(!restoreInterrupt && !Thread.currentThread().isInterrupted) { "Interrupted at $phase" }
    }

    private fun remaining(phase: String, cutoff: Long = deadline): Long {
        if (!draining) uninterrupted(phase)
        val left = cutoff - SystemClock.elapsedRealtime()
        check(left > 0) { "Late at $phase" }
        if (!draining) uninterrupted(phase)
        return left
    }

    // Cleanup must remain possible after cancellation. Never admit a new effect or
    // success through that exception, even when an already-completed join did not suspend.
    private fun boundary(phase: String, cutoff: Long) {
        uninterrupted(phase)
        remaining(phase, cutoff)
        uninterrupted(phase)
    }

    private fun progressToken(token: String, cutoff: Long = deadline) {
        boundary(token, cutoff)
        android.util.Log.i("GZV15Owner", token)
        boundary(token, cutoff)
    }

    private fun <T> bounded(phase: String, cutoff: Long = deadline, action: suspend () -> T): T {
        try {
            // Only the caller may consume its flag to finish a bounded drain. Latch
            // failure immediately and restore the flag after all handle-close attempts.
            if (draining && Thread.currentThread() === caller && Thread.interrupted()) {
                restoreInterrupt = true
                record(InterruptedException("Interrupted during $phase"))
            }
            if (!draining) uninterrupted(phase)
            val result = runBlocking { withTimeout(remaining(phase, cutoff)) { action() } }
            remaining(phase, cutoff)
            return result
        } catch (interrupted: InterruptedException) {
            if (Thread.currentThread() === caller) restoreInterrupt = true
            throw interrupted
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

    private val handles = CopyOnWriteArrayList<java.io.FileDescriptor>()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun absent(file: File) = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun activeLimit() = if (draining) drainLimit else deadline

    // Keep the actual object open across each asynchronous boundary. Read large files
    // incrementally, including the last byte. A removed file must have no live link.
    private inner class Pin(val file: File, val folder: Boolean) {
        val id = key(file, folder)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            .also { handles.add(it) }
        private val opened = Os.fstat(fd)
        private var size = opened.st_size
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

        fun delivered() {
            check(!folder && size == 0L && key(file, false) == id) { "Destination changed" }
            size = Os.fstat(fd).st_size
            check(size > 0L)
            hash = bytesHash()
            verify()
        }
        fun complete() {
            check(!folder && size in 1L..128L * 1024 * 1024)
            verify()
        }
        fun requireSameBytes(other: Pin) {
            check(!folder && !other.folder && id != other.id && size > 0L &&
                size == other.size && hash != null && hash == other.hash) { "Closed delivery differs from stage" }
        }

        // Only the two sealed inputs remain single-link and byte-stable from
        // first open. The destination and stage intentionally change state.
        fun inputPin(): Declared30dExpectation.Pin {
            check(!folder && fd.valid() && key(file, false) == id)
            val now = Os.fstat(fd)
            check(OsConstants.S_ISREG(now.st_mode) && now.st_nlink.toLong() == 1L &&
                (now.st_dev to now.st_ino) == id && (opened.st_dev to opened.st_ino) == id &&
                opened.st_nlink.toLong() == 1L && now.st_size == opened.st_size && now.st_size == size &&
                now.st_mtim.tv_sec == opened.st_mtim.tv_sec && now.st_mtim.tv_nsec == opened.st_mtim.tv_nsec &&
                now.st_ctim.tv_sec == opened.st_ctim.tv_sec && now.st_ctim.tv_nsec == opened.st_ctim.tv_nsec) {
                "Retained registered input changed"
            }
            return Declared30dExpectation.Pin(id, now.st_size, checkNotNull(hash),
                now.st_mtim.tv_sec, now.st_mtim.tv_nsec, now.st_ctim.tv_sec, now.st_ctim.tv_nsec)
        }

        // Cached digest is sealed by verify(). The joined reader also reads
        // the retained descriptors independently, without opening a pathname.
        fun seal(detached: Boolean = false): Recovered30dWitness.Pin {
            check(!folder)
            verify(detached, full = false)
            val current = Os.fstat(fd)
            check((current.st_dev to current.st_ino) == id && current.st_size == size)
            return Recovered30dWitness.Pin(id, size, checkNotNull(hash))
        }
    }

    // Consume only the test APK's single declared original. Verify length and digest
    // before creating its private working copy. Never substitute or retry a short read.
    private fun registeredOriginal(): ByteArray {
        boundary("Registered source", deadline)
        Declared30dStream.registeredSize(identity.byteLength, identity.sha256)
        val data = ByteArray(identity.byteLength.toInt())
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        boundary("Open registered test input", deadline)
        assets.open("raw_samples/canon_30d_raw_pixls_1791.cr2").use { stream ->
            var offset = 0
            while (offset < data.size) {
                boundary("Read registered test input", deadline)
                val count = minOf(64 * 1024, data.size - offset)
                val n = stream.read(data, offset, count)
                if (n !in 1..count) throw Declared30dStream.Refusal("IDENTITY")
                offset += n
            }
            boundary("Check registered EOF", deadline)
            if (stream.read() != -1) throw Declared30dStream.Refusal("IDENTITY")
        }
        boundary("Check registered digest", deadline)
        if (sha(data) != identity.sha256) throw Declared30dStream.Refusal("IDENTITY")
        boundary("Verified registered digest", deadline)
        return data
    }

    private inner class Workspace(val target: Context) {
        private val pins = linkedMapOf<File, Pin>()
        private val storageBase = Pin(target.filesDir.canonicalFile, true)
        private val cacheBase = Pin(target.cacheDir.canonicalFile, true)
        private val shared = File(storageBase.file, "regular-focus-v1")
        private val created = shared.mkdir()
        private val base = Pin(shared, true).also { it.verify() }
        private val inputs = folder(Files.createTempDirectory(shared.toPath(), "v15-").toFile())
        private val panoramas = File(storageBase.file, "regular-panorama-v1")
        private val madePanoramas = panoramas.mkdir()
        private val panoramaBase = Pin(panoramas, true).also { it.verify() }
        private val outputs = folder(Files.createTempDirectory(panoramas.toPath(), "delivery-").toFile())
        private val output = File(outputs, "delivery.png")
        val result: Uri
        private val root = folder(Files.createTempDirectory(cacheBase.file.toPath(), "$attemptId-").toFile())
        private val files = folder(Files.createDirectory(File(root, "files").toPath()).toFile())
        private val cache = folder(Files.createDirectory(File(root, "cache").toPath()).toFile())
        private val prefs = CopyOnWriteArrayList<String>()
        val storage = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getDataDir(): File = root
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                check(!name.contains('/') && !name.contains('\\'))
                prefs.addIfAbsent(name)
                checkPrefs()
                return super.getSharedPreferences(root.name + "-" + name, mode)
            }
        }
        val store = NativeWorkStore(storage)
        private val input = File(inputs, "original.cr2")
        private val json = File(inputs, "calibration.json")
        val source: Uri
        val lens: Uri
        private val native = "files/native-work-v1"
        private val catalog = "$native/catalog.json"
        private val named = "files/gz-photo-projects-v2"
        private val index = "$named/index.json"
        private val marker = "$named/cutover"
        private val identities = "files/named-project-identities/photo"
        private val expected = linkedMapOf<String, ByteArray>()
        private fun path(key: String) = File(root, key)
        private lateinit var productId: String
        private lateinit var saved: NamedProjectRef
        private lateinit var pointer: NativeManifestRef
        private lateinit var generation: String
        private lateinit var idKey: String
        private var revision = 0L
        private lateinit var publication: PublicationSeal
        @Volatile var savedOwner: RecoveredPublicationOwner? = null
            private set
        @Volatile var reopened: RecoveredPublicationOwner? = null
            private set
        @Volatile private var captured = false
        @Volatile private var armed = false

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
            inventory()
            val profileBytes = """{"image_width":3504,"image_height":2336,"camera_matrix":{"rows":3,"cols":3,"dt":"d","data":[1600,0,1752,0,1600,1168,0,0,1]},"distortion_coefficients":{"rows":1,"cols":5,"dt":"d","data":[0.0078125,0,0,0,0]}}""".toByteArray()
            check(profileBytes.size == 206 && sha(profileBytes) == profile.sha256)
            val registered = registeredOriginal()
            boundary("Private registered input", deadline)
            Files.write(input.toPath(), registered, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            hold(input).expected(identity.byteLength, identity.sha256)
            boundary("Private profile", deadline)
            Files.write(json.toPath(), profileBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            hold(json).expected(206L, profile.sha256)
            source = uri(input)
            lens = uri(json)
            boundary("Exclusive empty destination", deadline)
            Files.createFile(output.toPath())
            hold(output).expected(0L, sha(byteArrayOf()))
            result = uri(output)
            check(setOf(source, lens, result).size == 3)
            check(!result.authority?.substringAfterLast('@').equals(source.authority, ignoreCase = true))
            check(setOf(input, json, output).map { pins.getValue(it).id }.toSet().size == 3)
            inventory()
        }

        private val rawPin = pins.getValue(input)
        private val profilePin = pins.getValue(json)
        private lateinit var predictions: Declared30dExpectation
        private lateinit var binding: Declared30dExpectation.Binding

        private fun beforeMount() {
            boundary("Prepare independent reference", deadline)
            check(!draining && revision == 0L && !::predictions.isInitialized)
            check(producerHost == null && receiverHost == null)
        }

        private fun observeInputs(): Declared30dExpectation.Binding {
            boundary("Observe retained inputs", deadline)
            check(!draining && pins[input] === rawPin && pins[json] === profilePin)
            check(rawPin.fd !== profilePin.fd && root.name.startsWith("$attemptId-"))
            val actual = Declared30dExpectation.Binding(uuid(root.name.take(36)), Process.myPid(),
                rawPin.inputPin(), profilePin.inputPin())
            boundary("Observed retained inputs", deadline)
            return actual
        }

        // Only the preparation reads payloads. Later phases borrow the open identities
        // under their own revision and owner guards. The sole close stays in verify.
        private val retained = object : Declared30dExpectation.Retained {
            override fun observe(phase: Phase): Declared30dExpectation.Binding {
                boundary("Observe $phase", deadline)
                val published = producerHost?.drained
                val receiver = receiverHost?.drained
                when (phase) {
                    Phase.BEFORE_MOUNT -> beforeMount()
                    Phase.RAW_NAMED -> check(published == false && receiver == null &&
                        armed && !captured && revision == 5L)
                    Phase.PUBLISHER_JOINED -> check(published == true && receiver == null && revision == 7L)
                    Phase.BLANK -> check(published == true && receiver == false && revision == 7L)
                    Phase.ADOPTED, Phase.CLAIMED, Phase.STAGED ->
                        check(published == true && receiver == false && revision == 8L)
                    Phase.JOINED -> check(published == true && receiver == true && revision == 9L)
                }
                if (phase != Phase.BEFORE_MOUNT && phase != Phase.RAW_NAMED) check(captured && !armed)
                return observeInputs()
            }

            override fun pread(profile: Boolean, position: Long, target: ByteArray, count: Int): Int {
                beforeMount()
                val pin = if (profile) profilePin else rawPin
                val limit = if (profile) 206L else identity.byteLength
                val eof = position == limit
                check(position in 0L..limit && count in 1..target.size)
                if (eof) check(count == 1) else check(count.toLong() <= limit - position)
                val n = Os.pread(pin.fd, target, 0, count, position)
                beforeMount()
                if (if (eof) n != 0 else n !in 1..count) throw Declared30dStream.Refusal("IDENTITY")
                return n
            }
        }

        fun preparePredictions() {
            beforeMount()
            pins.getValue(root).verify()
            val seal = observeInputs()
            check(seal.attempt == attemptId && seal.pid == process)
            check(seal.original.size == identity.byteLength && seal.original.sha256 == identity.sha256)
            check(seal.profile.size == 206L && seal.profile.sha256 == profile.sha256)
            val prepared = Declared30dExpectation.prepareRegistered(seal, retained)
            check(observeInputs() == seal)
            beforeMount()
            binding = seal
            predictions = prepared
            boundary("Frozen registered reference", deadline)
        }

        private fun uri(file: File): Uri {
            val destination = when (file) {
                output -> true
                input, json -> false
                else -> error("Unregistered private file")
            }
            val parent = if (destination) outputs else inputs
            val authority = target.packageName + if (destination) ".panoramastitch" else ".focusstack"
            val route = if (destination) "panoramas" else "focus-stacks"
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

        private fun inventory(full: Boolean = true) {
            cacheBase.verify()
            storageBase.verify()
            base.verify()
            if (created) check(requireNotNull(shared.listFiles()).toSet() ==
                if (inputs in pins) setOf(inputs) else emptySet())
            panoramaBase.verify()
            if (madePanoramas) check(requireNotNull(panoramas.listFiles()).toSet() ==
                if (outputs in pins) setOf(outputs) else emptySet())
            checkPrefs()
            val ids = mutableSetOf(cacheBase.id, storageBase.id, base.id, panoramaBase.id)
            check(ids.size == 4)
            for ((file, pin) in pins) {
                check(ids.add(pin.id))
                pin.verify(full = full || file != output)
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

        fun preserve() {
            storageBase.verify()
            base.verify()
            pins.getValue(inputs).verify()
            pins.getValue(input).expected(identity.byteLength, identity.sha256)
            pins.getValue(json).expected(206L, profile.sha256)
            check(observeInputs() == binding)
            check(uri(input) == source && uri(json) == lens)
            check(requireNotNull(inputs.listFiles()).toSet() == setOf(input, json))
            checkPrefs()
        }

        // The only replaceable file is catalog.json. Keep its old descriptor live
        // until a complete new revision with identical expected dependencies is present.
        private fun bytes(key: String): ByteArray {
            val file = path(key)
            check(file.canonicalFile == file)
            val id = this@AndroidRecovered30dPublicationTest.key(file, false)
            val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            var cause: Throwable? = null
            try {
                val stat = Os.fstat(fd)
                check((stat.st_dev to stat.st_ino) == id && stat.st_size in 1L..2_000_000L)
                val body = ByteArray(stat.st_size.toInt())
                var offset = 0
                while (offset < body.size) {
                    remaining("Read private record")
                    val read = Os.read(fd, body, offset, body.size - offset)
                    check(read in 1..(body.size - offset))
                    offset += read
                }
                check(Os.fstat(fd).st_size == stat.st_size && this@AndroidRecovered30dPublicationTest.key(file, false) == id)
                return body
            } catch (error: Throwable) {
                cause = error
                throw error
            } finally {
                try { Os.close(fd) } catch (error: Throwable) { cause?.addSuppressed(error) ?: throw error }
            }
        }

        private fun immutable(key: String, value: ByteArray) {
            check(expected.getOrPut(key) { value }.contentEquals(value))
            hold(path(key)).expected(value.size.toLong(), sha(value))
        }

        // Rebuild the v15 envelope and the exact content-addressed edit records independently of the reader.
        private fun manifest(state: NativeWorkState): NativeManifestRef {
            val photo = requireNotNull(state.regular)
            check(state.mode == NativeWorkMode.REGULAR && state.pro == null && state.link == null)
            val records = linkedSetOf<String>()
            fun ref(edit: EditDocument): JSONObject {
                val wire = EditDocumentCodec.encodeBounded(edit)
                // Recipe v13 for the calibrated edit, v1 for neutral and exposure-only.
                val lens = edit.precisionLens.calibrationProfile
                val version = if (lens == null) "1" else "13"
                check(wire.lineSequence().single { it.startsWith("version=") } == "version=$version")
                val calibration = wire.lineSequence().filter { it.startsWith("precision.lensCalibration=") }.toList()
                check(calibration == listOfNotNull(lens?.let { "precision.lensCalibration=" + it.wire() }))
                val bytes = wire.toByteArray()
                val hash = sha(bytes)
                immutable("$native/records/$hash.raw", bytes)
                records += hash
                return JSONObject().put("sha", hash).put("bytes", bytes.size)
            }
            val regular = JSONObject().put("owner", photo.ownerId).put("source", photo.sourceId)
                .put("sourceRevision", 0).put("contentRevision", photo.contentRevision)
                .put("uri", photo.uri.toString()).put("document", ref(photo.document))
                .put("entry", ref(photo.entry)).put("clean", ref(photo.clean)).put("reset", ref(photo.reset))
                .put("history", JSONObject().put("undo", JSONArray(photo.history.undo.map(::ref)))
                    .put("redo", JSONArray(photo.history.redo.map(::ref))))
            photo.savedRef?.let {
                regular.put("saved", JSONObject().put("id", it.id).put("name", it.name).put("version", it.version))
            }
            val source = requireNotNull(photo.precision)
            check(source == identity && photo.precisionFormat == format && photo.viewport == null)
            regular.put("precisionSource", JSONObject().put("sha256", source.sha256)
                .put("bytes", source.byteLength).put("width", 3504).put("height", 2336)
                .put("format", "CANON_30D_CR2"))
            val bytes = JSONObject().put("version", 15).put("id", state.id).put("mode", "REGULAR")
                .put("regular", regular).put("records", JSONArray(records.toList())).put("derivatives", JSONArray())
                .toString().toByteArray()
            val digest = sha(bytes)
            immutable("$native/manifests/$digest.json", bytes)
            return NativeManifestRef(digest)
        }

        private fun stateAt(number: Long, workId: String, owner: String): NativeWorkState {
            check(number in 1L..6L || number == 8L)
            val history = when (number) {
                1L -> EditHistory()
                2L -> EditHistory(listOf(b))
                4L -> EditHistory(listOf(b), listOf(c))
                else -> edited
            }
            val doc = when (number) { 1L -> b; 2L, 4L -> e; else -> c }
            val clean = number >= 6
            val photo = NativeRegularState(owner, productId, 0L, minOf(number, 5L), source, doc, b,
                if (clean) c else b, b, history, if (clean) saved else null, identity, format)
            return NativeWorkState(workId, NativeWorkMode.REGULAR, photo, null, null)
        }

        private fun snapshot(state: NativeWorkState): RecoveredPublicationOwner {
            val p = requireNotNull(state.regular)
            check(p.clean == p.document && p.document == c && p.history == edited)
            val undo = requireNotNull(p.history.undo(p.document))
            check(undo == (e to EditHistory(listOf(b), listOf(c))))
            check(undo.second.redo(undo.first) == (c to p.history))
            return RecoveredPublicationOwner(productId, state.id, p.ownerId, p.sourceId, p.uri,
                requireNotNull(p.precision), p.document, p.history, requireNotNull(p.savedRef), pointer)
        }

        private fun catalogBody(number: Long, state: NativeWorkState?, link: NativeManifestRef?): ByteArray {
            val body = JSONObject().put("version", 1).put("revision", number)
                .put("drafts", JSONArray()).put("retired", JSONArray())
            if (state != null) {
                val row = JSONObject().put("id", state.id).put("revision", number).put("mode", "REGULAR")
                    .put("manifest", requireNotNull(link).sha)
                    .put("owners", JSONArray().put(requireNotNull(state.regular).ownerId))
                    .put("modes", JSONArray().put("REGULAR"))
                body.put("active", row).put("route", "REGULAR")
            } else check(link == null)
            return body.toString().toByteArray()
        }

        fun arm() {
            check(!armed && !captured && revision == 5L)
            inventory()
            armed = true
        }

        // Checkpoint preparation has already read the prior catalog and written the clean
        // manifest. This is the existing pre-publication observation before commitStandaloneRoot
        // calls recover. Never call a project or catalog reader to examine the named Save.
        fun beforeClean(ref: NativeWorkRef, state: NativeWorkState) {
            boundary("First raw named Save", deadline)
            check(armed && !captured && revision == 5L && ref == NativeWorkRef(productId, 5L))
            val photo = requireNotNull(state.regular)
            saved = requireNotNull(photo.savedRef)
            check(saved.kind == ProjectKind.PHOTO && saved.name == name)
            uuid(saved.id)
            check(state == stateAt(6L, productId, productId))
            val dirty = stateAt(5L, productId, productId)
            check(manifest(dirty) == pointer && bytes(catalog).contentEquals(catalogBody(5L, dirty, pointer)))
            check(manifest(state) != pointer)
            folder(path(named))
            folder(path("$named/records"))
            folder(path("files/named-project-identities"))
            folder(path(identities))
            val payload = """{"gzNativeWork":1,"manifest":"${pointer.sha}"}""".toByteArray()
            check(saved.version == sha(payload))
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
            idKey = "$identities/$encoded.id"
            immutable(idKey, saved.id.toByteArray())
            immutable(marker, "gzphotoeditor.projects.v2\n".toByteArray())
            val body = bytes(index)
            val token = uuid(JSONObject(String(body, Charsets.UTF_8)).getJSONArray("rows")
                .getJSONObject(0).getString("generation"))
            check(token != saved.id)
            val row = JSONObject().put("id", saved.id).put("name", name).put("version", saved.version)
                .put("byteCount", payload.size).put("readable", true).put("generation", token)
            val canonical = JSONObject().put("version", 1).put("rows", JSONArray().put(row)).toString().toByteArray()
            check(body.contentEquals(canonical))
            immutable(index, canonical)
            generation = "$named/records/$token.raw"
            immutable(generation, payload)
            inventory()
            check(expected.keys.count { it.startsWith("$native/manifests/") } == 6)
            check(!::publication.isInitialized)
            val payloadRead = bytes(generation)
            check(payloadRead.contentEquals(payload))
            val emptyTarget = pins.getValue(output).seal()
            check(emptyTarget.size == 0L && emptyTarget.sha256 == sha(byteArrayOf()))
            publication = PublicationSeal(attemptId, process, token, sha(payloadRead), pointer.sha,
                pins.getValue(input).seal(), pins.getValue(json).seal(), emptyTarget)
            check(publication.original.sha256 == identity.sha256 && publication.profile.sha256 == profile.sha256)
            val rawDigest = JSONObject(String(payloadRead, Charsets.UTF_8)).getString("manifest")
            predictions.rawNamed(pointer.sha, Declared30dExpectation.Named(dirty.id, token,
                sha(payloadRead), rawDigest), emptyTarget.observedOutput())
            boundary("Verified raw named Save", deadline)
            armed = false
            captured = true
        }

        fun waiting(number: Long): String? {
            check(number == revision + 1)
            remaining("Catalog revision $number")
            if (number == 6L && !captured) return "raw checkpoint pending"
            // Once selected, the target revision is inspected exactly once with its entire inventory.
            if (absent(path(catalog))) {
                check(revision == 0L || !absent(path("$catalog.bak"))) { "Catalog disappeared" }
                return "catalog absent"
            }
            if (revision > 0L && key(path(catalog), false) == pins.getValue(path(catalog)).id)
                return "prior catalog still active"
            val seen = JSONObject(String(bytes(catalog), Charsets.UTF_8)).getLong("revision")
            check(seen == number) { "Unexpected catalog revision $seen expected=$number" }
            return null
        }

        fun observe(number: Long) {
            check(number == revision + 1)
            boundary("Observe catalog $number", deadline)
            if (number == 1L) {
                folder(path(native))
                folder(path("$native/manifests"))
                folder(path("$native/records"))
            }
            for (key in listOf("files/gz_pro_projects", "files/pending-exports")) {
                if (path(key) !in pins && !absent(path(key))) folder(path(key))
            }
            val previous = pins.remove(path(catalog))
            if (number == 1L) check(previous == null) else requireNotNull(previous).verify(detached = true)
            val observed = bytes(catalog)
            val current = if (number == 7L || number == 9L) null else {
                val active = JSONObject(String(observed, Charsets.UTF_8)).getJSONObject("active")
                val id = uuid(active.getString("id"))
                val owner = uuid(active.getJSONArray("owners").getString(0))
                if (number == 1L) productId = id
                if (number == 8L) check(setOf(id, owner, productId).size == 3)
                else check(id == productId && owner == productId)
                stateAt(number, id, owner)
            }
            val link = current?.let { manifest(it) }
            if (number == 5L) pointer = requireNotNull(link)
            if (number == 6L || number == 8L) check(captured && link != pointer)
            val exact = catalogBody(number, current, link)
            check(observed.contentEquals(exact))
            hold(path(catalog)).expected(exact.size.toLong(), sha(exact))
            inventory()
            preserve()
            if (number == 6L) savedOwner = snapshot(requireNotNull(current))
            if (number == 8L) reopened = snapshot(requireNotNull(current))
            revision = number
            boundary("Observed catalog $number", deadline)
        }

        fun empty(number: Long) {
            check(revision == number && number in listOf(7L, 9L) && captured && !armed)
            check(bytes(catalog).contentEquals(catalogBody(number, null, null)))
            inventory()
            preserve()
        }

        // The active catalogs and all immutable dependencies were pinned by observe.
        // Recheck those pins without repeating a publication or using a recovery reader.
        fun corroborate(step: Step) {
            boundary("Retained edit $step", deadline)
            check(revision == step.revision && !armed)
            inventory()
            boundary("Checked edit $step", deadline)
        }

        private fun live(): RecoveredPublicationOwner {
            check(revision == 8L && captured && !armed)
            val catalogPin = pins.getValue(path(catalog))
            catalogPin.verify()
            val raw = bytes(catalog)
            val row = JSONObject(String(raw, Charsets.UTF_8)).getJSONObject("active")
            val id = uuid(row.getString("id"))
            val owner = uuid(row.getJSONArray("owners").getString(0))
            val link = NativeManifestRef(row.getString("manifest"))
            val state = stateAt(8L, id, owner)
            check(raw.contentEquals(catalogBody(8L, state, link)))
            check(link != pointer)
            // Exact manifest, recipes, original named payload, generation and saved link.
            for ((key, value) in expected) pins.getValue(path(key)).expected(value.size.toLong(), sha(value))
            check(expected.containsKey("$native/manifests/${link.sha}.json"))
            catalogPin.verify()
            return snapshot(state).also { check(it == requireNotNull(reopened)) }
        }

        private val journalKey = "files/pending-exports/PHOTO.json"
        private val journal get() = path(journalKey)
        private lateinit var frozen: PendingExport
        private lateinit var stage: Pin
        private lateinit var before: RecoveredPublicationOwner
        private lateinit var origin: RecoveredPublicationOwner
        private lateinit var after: RecoveredPublicationOwner
        private lateinit var producer: ProducerSeal
        private lateinit var completedStage: Recovered30dWitness.Pin
        private lateinit var copying: PendingExport
        private lateinit var preparing: Declared30dExpectation.Request

        private fun Recovered30dWitness.Pin.observedOutput() = Declared30dExpectation.Output(id, size, sha256)

        // These are read only after the original raw generation and named records
        // were rechecked, including the independently pinned pointer bytes.
        private fun RecoveredPublicationOwner.named() = Declared30dExpectation.Named(
            productId, uuid(path(generation).nameWithoutExtension), saved.version, manifest.sha)

        private fun RecoveredPublicationOwner.adoption() =
            Declared30dExpectation.Adoption(named(), workId, ownerId)

        fun blankReceiver() {
            check(reopened == null && !::before.isInitialized)
            predictions.blankReceiver()
        }


        fun freezeProducer(): ProducerSeal {
            check(revision == 7L && captured && !armed && !::producer.isInitialized)
            val prior = checkNotNull(savedOwner)
            check(prior.ownerId == productId && prior.workId == productId && prior.document == c)
            check(prior.identity == identity && prior.history == edited && prior.saved == saved)
            check(prior.manifest == pointer && prior.manifest.sha == publication.manifestDigest)
            check(prior.saved.version == publication.savedDigest)
            check(publication.attempt == attemptId && publication.pid == Process.myPid())
            check(generation == "$named/records/${publication.generation}.raw")
            predictions.publisherJoined(prior.named())
            return ProducerSeal(prior, publication)
        }

        fun ready(reference: ProducerSeal) {
            check(!::before.isInitialized && !::frozen.isInitialized)
            inventory()
            preserve()
            before = live()
            check(!::producer.isInitialized && reference.publication === publication)
            check(reference.owner == savedOwner && setOf(productId, before.workId, before.ownerId).size == 3)
            check(before.copy(workId = productId, ownerId = productId) == reference.owner)
            producer = reference
            pins.getValue(output).expected(0L, sha(byteArrayOf()))
            check(uri(output) == result && absent(journal))
            predictions.recovered(before.adoption())
            boundary("Recovered delivery owner", deadline)
        }

        // Read the exact raw request. Only the owner, source, identity and edits are
        // recorded in this recipe. Obtain the named/history context from the same live head.
        private fun journalOwner(phase: PendingExportPhase, replace: Boolean): RecoveredPublicationOwner {
            boundary("Read $phase", deadline)
            val picking = phase == PendingExportPhase.PICKING
            if (replace) {
                val prior = checkNotNull(pins.remove(journal))
                prior.verify(detached = true)
                priorRecords.add(prior)
            }
            val pending = folder(checkNotNull(journal.parentFile))
            check(requireNotNull(pending.listFiles()).toList() == listOf(journal))
            val pin = hold(journal)
            val raw = bytes(journalKey)
            val saved = JSONObject(String(raw, Charsets.UTF_8))
            val record = PendingExport(
                ExportWorkspace.valueOf(saved.getString("workspace")), uuid(saved.getString("id")),
                PendingExportPhase.valueOf(saved.getString("phase")), saved.getString("mime"),
                saved.getString("filename"), saved.getString("recipe"),
                if (picking) null else saved.getString("destination"),
                uuid(saved.getString("nativeOwnerId")), saved.getBoolean("restoreNativeDraft")
            )
            val expectedBody = JSONObject().apply {
                put("version", 1)
                put("workspace", "PHOTO")
                put("id", record.id)
                put("phase", phase.name)
                put("mime", "image/png")
                put("filename", "GZEditorPro_16bit.png")
                put("recipe", record.recipe)
                if (!picking) put("destination", result.toString())
                put("nativeOwnerId", before.ownerId)
                put("restoreNativeDraft", true)
            }.toString().toByteArray()
            check(raw.contentEquals(expectedBody)) { "Wrong protected request at $phase" }
            pin.expected(raw.size.toLong(), sha(raw))
            val request = checkNotNull(PhotoExportRequest.decode(record))
            check(request == PhotoExportRequest(source, ExportSettings(format = ImageExportFormat.PNG,
                background = ExportBackground.TRANSPARENT), c, identity, format))
            check(record.recipe == request.encode() && record.recipe.contains("canon-30d-cr2-to-srgb-png16-v1"))
            check(record.recipe.contains("lensCalibration") && !record.recipe.contains("sizedPrecisionVersion"))
            val state = live()
            val observed = RecoveredPublicationOwner(state.productId, state.workId, requireNotNull(record.nativeOwnerId),
                state.sourceId, request.source, requireNotNull(request.precision), request.edits, state.history,
                state.saved, state.manifest)
            check(observed == state && state == before)
            if (picking) {
                check(!::frozen.isInitialized && record.id !in setOf(state.ownerId, state.workId, state.productId))
                frozen = record
            } else {
                check(record == frozen.copy(phase = phase, destination = result.toString()))
                if (phase == PendingExportPhase.PREPARING) {
                    preparing = Declared30dExpectation.Request(uuid(root.name.take(36)), Process.myPid(),
                        observed.adoption(), record.id, observed.identity.sha256,
                        checkNotNull(observed.document.precisionLens.calibrationProfile).sha256,
                        pins.getValue(output).id)
                }
                if (phase == PendingExportPhase.COPYING) {
                    check(!::copying.isInitialized && ::completedStage.isInitialized)
                    copying = record
                }
            }
            boundary("Verified $phase", deadline)
            return observed
        }

        fun picking() {
            origin = journalOwner(PendingExportPhase.PICKING, replace = false)
            inventory()
            preserve()
            check(uri(output) == result)
            pins.getValue(output).expected(0L, sha(byteArrayOf()))
            boundary("Observed matching destination", deadline)
        }

        fun claimed() {
            check(!::stage.isInitialized && !::completedStage.isInitialized)
            check(journalOwner(PendingExportPhase.PREPARING, replace = true) == origin)
            pins.getValue(output).expected(0L, sha(byteArrayOf()))
            val empty = pins.getValue(output).seal()
            check(empty == publication.emptyTarget && uri(output) == result)
            predictions.claimed(preparing, empty.observedOutput())
        }

        fun staged() {
            check(!::stage.isInitialized)
            check(journalOwner(PendingExportPhase.PREPARING, replace = false) == origin)
            pins.getValue(cache).verify()
            val temporary = requireNotNull(cache.listFiles()).single()
            check(temporary.name.startsWith("gz-image-") && temporary.name.endsWith(".tmp"))
            stage = hold(temporary)
            stage.complete()
            inventory()
            preserve()
            check(uri(output) == result)
            pins.getValue(output).expected(0L, sha(byteArrayOf()))
            check(!::completedStage.isInitialized && !::copying.isInitialized)
            val empty = pins.getValue(output).seal()
            check(empty == publication.emptyTarget)
            completedStage = stage.seal()
            check(completedStage.size > 0L && setOf(completedStage.id, publication.original.id,
                publication.profile.id, publication.emptyTarget.id).size == 4)
            predictions.staged(preparing, completedStage.observedOutput(), empty.observedOutput())
            boundary("Matched stage before protected open", deadline)
        }

        fun closed() {
            check(journalOwner(PendingExportPhase.COPYING, replace = true) == origin)
            check(absent(stage.file) && pins.remove(stage.file) === stage)
            stage.verify(detached = true)
            val targetPin = pins.getValue(output)
            check(targetPin.id != stage.id && uri(output) == result)
            targetPin.delivered()
            stage.requireSameBytes(targetPin)
            check(stage.seal(detached = true) == completedStage && targetPin.id == publication.emptyTarget.id)
            inventory()
            preserve()
            boundary("Closed original-size delivery", deadline)
        }

        fun acknowledged() {
            check(absent(journal) && priorRecords.size == 2)
            val last = checkNotNull(pins.remove(journal))
            last.verify(detached = true)
            priorRecords.add(last)
            after = live()
            check(after == origin && before == after)
            settled()
        }

        fun settled() {
            check(absent(journal) && priorRecords.size == 3)
            priorRecords.forEach { it.verify(detached = true) }
            check(absent(stage.file))
            stage.verify(detached = true)
            stage.requireSameBytes(pins.getValue(output))
            check(uri(output) == result)
            inventory()
            preserve()
            boundary("Settled output and original", deadline)
        }

        // No owner remains mounted here. Compare producer and writer observations
        // independently, then let the verifier read the four retained handles.
        fun verifyJoined(guard: () -> Unit) {
            guard()
            check(revision == 9L && before == reopened && origin == before && after == before)
            check(producer === producerReference && producer.owner == savedOwner)
            settled()
            guard()
            val known = producer.publication
            val original = pins.getValue(input)
            val calibration = pins.getValue(json)
            val target = pins.getValue(output)
            val anchor = Recovered30dWitness.Anchor(
                known.attempt, known.pid, known.generation, known.savedDigest, known.manifestDigest,
                known.original.sha256, known.profile.sha256, before.ownerId, frozen.id,
                known.original, known.profile, completedStage,
                Recovered30dWitness.Pin(known.emptyTarget.id, completedStage.size, completedStage.sha256)
            )
            // Re-read the retained index and pointer. The recovered active manifest
            // is different and cannot stand in for this named dirty generation.
            val indexRows = JSONObject(String(bytes(index), Charsets.UTF_8)).getJSONArray("rows")
            check(indexRows.length() == 1)
            val row = indexRows.getJSONObject(0)
            val observedGeneration = uuid(row.getString("generation"))
            check(row.getString("id") == after.saved.id && row.getString("name") == after.saved.name)
            check(generation == "$named/records/$observedGeneration.raw")
            val payload = bytes(generation)
            val savedDigest = sha(payload)
            val dirtyDigest = JSONObject(String(payload, Charsets.UTF_8)).getString("manifest")
            check(row.getString("version") == savedDigest && savedDigest == after.saved.version)
            check(dirtyDigest == after.manifest.sha && dirtyDigest == pointer.sha)
            check(sha(bytes("$native/manifests/$dirtyDigest.json")) == dirtyDigest)
            check(root.name.startsWith("$attemptId-"))
            val observedAttempt = uuid(root.name.take(36))
            val request = checkNotNull(PhotoExportRequest.decode(copying))
            val recipeLens = checkNotNull(request.edits.precisionLens.calibrationProfile)
            val observed = Recovered30dWitness.Anchor(
                observedAttempt, Process.myPid(), observedGeneration, savedDigest, dirtyDigest,
                checkNotNull(request.precision).sha256, recipeLens.sha256,
                checkNotNull(copying.nativeOwnerId), copying.id, original.seal(), calibration.seal(),
                stage.seal(detached = true), target.seal()
            )
            check(anchor == observed && anchor !== observed)
            val adopted = checkNotNull(reopened)
            val retainedGeneration = generation
            val ownerAtClose = after
            val savedAtClose = savedOwner
            check(savedAtClose == producer.owner && ownerAtClose == origin && ownerAtClose == before)
            fun current() {
                guard()
                check(!draining && revision == 9L && captured && !armed)
                check(known === publication && attemptId == observed.attempt && process == observed.pid)
                check(savedOwner === savedAtClose && after === ownerAtClose && reopened === adopted)
                check(generation == retainedGeneration &&
                    saved.version == observed.savedDigest && pointer.sha == observed.manifestDigest)
                check(after.ownerId == observed.owner && frozen.id == observed.requestId)
                check(pins[input] === original && pins[json] === calibration && pins[output] === target)
                check(original.id == observed.original.id && calibration.id == observed.profile.id &&
                    stage.id == observed.stage.id && target.id == observed.target.id)
                check(original.fd.valid() && calibration.fd.valid() && stage.fd.valid() && target.fd.valid())
                guard()
            }
            current()
            val frozenPredictions = predictions
            val actualInputs = observeInputs()
            check(actualInputs == binding)
            current()
            val pixels = Recovered30dWitness.verify(anchor, observed, original.fd, calibration.fd,
                stage.fd, target.fd, actualInputs, ::current)
            check(predictions === frozenPredictions && observeInputs() == binding)
            current()
            val readNamed = Declared30dExpectation.Named(after.sourceId, observed.generation,
                observed.savedDigest, observed.manifestDigest)
            val requestOwner = Declared30dExpectation.Adoption(readNamed, after.workId, observed.owner)
            val readRequest = Declared30dExpectation.Request(observed.attempt, observed.pid,
                requestOwner, observed.requestId, observed.originalDigest, observed.profileDigest,
                observed.target.id)
            frozenPredictions.verifyJoined(readRequest, observed.stage.observedOutput(),
                observed.target.observedOutput(), pixels)
            current()
            settled()
            current()
            progressToken("DECODED")
            Recovered30dWitness.challenge(anchor, observed, ::current)
            frozenPredictions.challenge(::current)
            check(predictions === frozenPredictions && observeInputs() == binding)
            current()
        }

        private fun removeOwned(path: File, phase: String) {
            val member = path.toPath()
            boundary(phase, drainLimit)
            Files.delete(member)
            check(absent(path))
            boundary("After $phase", drainLimit)
        }

        fun retire(guard: () -> Unit) {
            guard()
            check(revision == 9L && reopened != null && savedOwner != null)
            val manifests = expected.keys.filter { it.startsWith("$native/manifests/") }.map(::path)
            val records = expected.keys.filter { it.startsWith("$native/records/") }.map(::path)
            check(manifests.size == 7 && records.size == 3)
            val order = listOf(catalog, index, generation, idKey, marker).map(::path) +
                manifests + records + listOf("$native/manifests", "$native/records", native, "$named/records",
                    named, identities, "files/named-project-identities", "files/pending-exports",
                    "files/gz_pro_projects").map(::path).filter { it in pins } +
                listOf(files, cache, root, output, outputs, json, input, inputs)
            check(order.size == pins.size && order.toSet() == pins.keys)
            for ((n, member) in order.withIndex()) {
                guard()
                // The joined reader already verified the full output. Continue checking its
                // identity and length here and rehash it before and after its own unlink.
                inventory(full = false)
                val pin = pins.getValue(member)
                if (pin.folder) check(requireNotNull(member.list()).isEmpty())
                pin.verify()
                guard()
                removeOwned(member, "Retire member $n")
                if (!pin.folder) pin.verify(detached = true)
                check(pins.remove(member) === pin)
            }
            inventory()
            if (madePanoramas) {
                guard()
                storageBase.verify()
                panoramaBase.verify()
                check(requireNotNull(panoramas.list()).isEmpty())
                panoramaBase.verify()
                removeOwned(panoramas, "Retire empty private output root")
            }
            if (created) {
                guard()
                storageBase.verify()
                base.verify()
                check(requireNotNull(shared.list()).isEmpty())
                base.verify()
                removeOwned(shared, "Retire empty private root")
            }
            guard()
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

    private enum class Step(val revision: Long) {
        B(1), E(2), C(3), UNDO(4), REDO(5), REOPENED(8)
    }
    private lateinit var producerReference: ProducerSeal
    private data class Band(val x: Int, val y: Int, val width: Int, val height: Int)
    private var layoutPin: Band? = null
    private val displayed = mutableMapOf<Step, IntArray>()

    private var producerHost: Host? = null
    private var receiverHost: Host? = null
    private inner class Host(private val work: Workspace, private val receiver: Boolean) {
        private val storage = work.storage
        private val store = work.store
        private val restored = CopyOnWriteArrayList<String>()
        private val events = CopyOnWriteArrayList<String>()
        private val expected = listOf("Destination claimed", "Precision source open and decode started",
            "Precision source decoded and verified", "Develop and encode started", "Develop and encode finished",
            "Stage complete; opening destination", "Destination write closed", "Completion acknowledged")
        @Volatile private var exports = 0
        @Volatile private var jobsJoined = false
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
            remaining("Install v15 host")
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
                        PhotoEditorScreen(recoverStandaloneRegular = true, onNativeRestoreStage = {
                            if (disposed) record(AssertionError("Restore callback after shutdown"))
                            restored.add(it)
                            if (restored.toList() != restore.take(restored.size))
                                record(AssertionError("Unexpected restoration at stage ${restored.size}"))
                        }, onNativeExportStage = ::exportStage)
                    }
                }
            }
        }
        private fun healthy(phase: String) {
            remaining(phase)
            check(!disposed) { "Activity after v15 disposal" }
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
        private val active = activeTag and hasText("Calibration active · 3504 × 2336")
        private val exposure = hasContentDescription("Adjust " + DevelopControl.EXPOSURE.label)
        private val rejected = hasText("Could not open calibration.", substring = true)
        private fun count(match: SemanticsMatcher) = compose.onAllNodes(match).fetchSemanticsNodes().size

        private fun quiet(input: Boolean = false, output: Boolean = false) {
            check(pickers.inputReady == input && pickers.destinationReady == output) { "Unexpected picker state" }
            check(!pickers.bracketReady && !pickers.packageDestinationReady && !pickers.packageOriginalsReady) {
                "Unrelated picker"
            }
            check(pickers.dngLaunches == 0 && pickers.tiffLaunches == 0 && pickers.ordinaryLaunches == 0 &&
                pickers.destinationLaunches == exports) { "Unexpected launch count" }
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

        private fun timing(token: String) {
            boundary(token, deadline)
            check(!disposed && !draining)
            android.util.Log.i("GZV15Timing", "$token ms=${SystemClock.elapsedRealtime()}")
            boundary(token, deadline)
            check(!disposed && !draining)
        }

        private fun deliveredInput(uri: Uri, kind: RegularFixtureInput) {
            await("Pick $kind") { mismatch("input", true, pickers.inputReady) }
            bounded("Deliver $kind") {
                withContext(AndroidUiDispatcher.Main) {
                    quiet(input = true)
                    healthy("Supply $kind")
                    pickers.deliverInput(uri, kind)
                    quiet()
                    if (kind == RegularFixtureInput.CR2) timing("CR2_DELIVERED")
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

        private fun checkProofOff() {
            val proof = hasText("Proof") and hasAnyAncestor(hasTestTag("regular-develop-tools"))
            tap("Inspect proof", reveal(proof, false))
            val off = compose.onNode(hasText("Off")).assertIsDisplayed().fetchSemanticsNode()
            check(off.config.getOrNull(SemanticsProperties.Selected) == true) { "Proof not off" }
            val wide = compose.onNode(hasText("Display P3 preview")).fetchSemanticsNode()
            check(wide.config.getOrNull(SemanticsProperties.Selected) != true &&
                count(hasTestTag("regular-display-preview-state")) == 0 &&
                count(hasTestTag("regular-output-proof-state")) == 0) { "Unexpected preview mode" }
            tap("Close proof", reveal(proof, false))
            compose.onNode(exposure).assertIsDisplayed()
        }

        // Only a pixel copy of the existing window. The one test-owned bitmap stays with
        // its callback even if the waiter is cancelled. No screenshot is stored or logged.
        private fun band(first: SemanticsNode, step: Step, phase: String, sampling: Boolean = true): Band {
            check(!draining && !disposed)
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
                compactCount > 1 -> "compact count"
                sampling && compactCount == 1 && !(compactTop >= bottom) -> "compact top"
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
                    val handler = Handler(Looper.getMainLooper())
                    ensureActive()
                    boundary("Allocate screen copy $step", deadline)
                    val dst = Bitmap.createBitmap(region.width(), region.height(), Bitmap.Config.ARGB_8888)
                    var submitted = false
                    try {
                        val listener = PixelCopy.OnPixelCopyFinishedListener { status ->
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
                        }
                        ensureActive()
                        boundary("Submit screen copy $step", deadline)
                        pendingCopy = done
                        submitted = true
                        PixelCopy.request(window, region, dst, listener, handler)
                    } catch (e: Throwable) {
                        // Before entry the bitmap is private. Only a synchronous argument
                        // refusal proves non-acceptance after entry. Otherwise let the
                        // callback own the bitmap and the drain retain its pending result.
                        if (submitted && e !is IllegalArgumentException) throw e
                        if (submitted) pendingCopy = null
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
            val captureOwner = owner ?: compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            if (step == Step.B || step == Step.REOPENED) checkProofOff()
            val (prior, target) = when (step) {
                Step.B -> null to null
                Step.E -> Step.B to null
                Step.C -> Step.E to null
                Step.UNDO -> Step.C to Step.E
                Step.REDO -> Step.E to Step.C
                Step.REOPENED -> null to Step.C
            }
            var accepted: IntArray? = null
            await("Present $step") {
                val pixels = readBand(step, captureOwner)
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
            val second = readBand(step, captureOwner)
            check(distance(first, second) == 0) { "Unstable display at $step" }
            if (target == null) {
                requireSeparate(step, "stored", second)
                check(displayed.put(step, second) == null)
            } else check(distance(second, displayed.getValue(target)) == 0) { "Lost target at $step" }
            healthy("Published $step")
        }

        private fun lensChip(open: Boolean) = field and SemanticsMatcher("Lens open=$open") { node ->
            // DockChip adds the Selected property only to the current choice.
            val selected = node.config.getOrNull(SemanticsProperties.Selected)
            if (open) selected == true else selected == null
        }

        private fun observeFromExposure(step: Step) {
            work.corroborate(step)
            val owner = compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            val grid = hasText("Pinhole OpenCV JSON must match the developed 3504 × 2336 pixel grid.")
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
                work.corroborate(step)
                bounded("Canvas $phase") {
                    withContext(AndroidUiDispatcher.Main) {
                        band(owner, step, phase, sampling = !open)
                    }
                }
                healthy(phase)
            }
            retained("Lens before $step", true)
            tap("Close Lens $step", reveal(lensChip(true), false))
            retained("Exposure before proof $step", false)
            checkProofOff()
            retained("Exposure before copy $step", false)
            observePreview(step, owner)
            retained("Exposure after copy $step", false)
            tap("Restore Lens $step", reveal(lensChip(false), false))
            retained("Lens restored $step", true)
        }

        private fun checkpoint(number: Long) {
            val blankNow = number == 7L || number == 9L
            var firstCatalog = number == 1L
            await("Publish $number") {
                quiet()
                val leases = bounded("Read leases $number") { store.outstandingStageLeasesForTest() }
                val pending = mismatch("leases", 0, leases) ?: work.waiting(number)
                if (pending != null) pending else {
                    if (firstCatalog) {
                        timing("CATALOG_1")
                        firstCatalog = false
                    }
                    // One merged population per eligible sample. Two independent queries
                    // can each miss a modal when a popup is replaced by a dialog.
                    healthy("Read modals $number")
                    val nodes = compose.onAllNodes(SemanticsMatcher("All nodes") { true },
                        useUnmergedTree = false).fetchSemanticsNodes()
                    check(nodes.isNotEmpty()) { "No semantics at publication $number" }
                    val dialog = isDialog()
                    val popup = isPopup()
                    var dialogs = 0
                    var popups = 0
                    for (node in nodes) {
                        val d = dialog.matches(node)
                        val p = popup.matches(node)
                        if (d) dialogs++
                        if (p) popups++
                    }
                    misses(mismatch("dialogs", 0, dialogs), mismatch("popups", 0, popups))
                }
            }
            frames("Published $number")
            healthy("First stable observation $number")
            check(layout("Observe $number") == null)
            check(restored.toList() == restore)
            check(bounded("Settled leases $number") { store.outstandingStageLeasesForTest() } == 0)
            work.observe(number)
            if (blankNow) showBlank()
            else {
                compose.onNode(back).assertIsDisplayed().assertIsEnabled()
                history(number > 1L, number == 4L)
                if (number in listOf(1L, 2L, 8L)) {
                    progress(compose.onNode(exposure).assertIsDisplayed().fetchSemanticsNode(),
                        if (number == 1L) 0f else .5f)
                    if (number != 1L) compose.onNode(plus).assertIsDisplayed()
                } else {
                    check(count(rejected) == 0)
                    if (number == 4L) check(count(activeTag) == 0)
                    else {
                        check(count(activeTag) == 1)
                        compose.onNode(active).assertIsDisplayed()
                    }
                }
            }
            val visual = Step.values().singleOrNull { it.revision == number }
            if (visual != null) {
                check(events.isEmpty() && pendingCopy == null)
                work.corroborate(visual)
                if (visual == Step.C || visual == Step.UNDO || visual == Step.REDO) observeFromExposure(visual)
                else observePreview(visual)
                check(restored.toList() == restore && pendingCopy == null)
                check(bounded("Visual leases $visual") { store.outstandingStageLeasesForTest() } == 0)
                history(number != 1L, number == 4L)
                work.corroborate(visual)
            } else check(number == 6L || blankNow)
            healthy("Verified $number")
        }

        private val probeGate = Any()
        private var sealedProbe = false
        @Volatile private var atProbe = false
        fun canCloseHandles() = synchronized(probeGate) {
            !installed && !atProbe && pendingCopy?.isCompleted != false && (exports == 0 || jobsJoined)
        }
        private val probe: suspend (NativeWorkRef, NativeWorkState) -> Unit = observe@{ ref, next ->
            if (next.regular?.uri != work.source) return@observe
            try {
                synchronized(probeGate) {
                    check(!disposed && !receiver && !sealedProbe && !atProbe)
                    atProbe = true
                }
                try {
                    withContext(Dispatchers.IO) {
                        coroutineContext.ensureActive()
                        work.beforeClean(ref, next)
                        coroutineContext.ensureActive()
                    }
                } finally { atProbe = false }
            } catch (error: Throwable) {
                record(error)
                throw error
            }
        }
        private var installed = false

        private fun installProbe() {
            healthy("Arm named Save")
            work.arm()
            synchronized(StandaloneRegularCheckpointProbe) {
                check(StandaloneRegularCheckpointProbe.beforePublish == null)
                StandaloneRegularCheckpointProbe.beforePublish = probe
                installed = true
            }
        }

        private fun releaseProbe() {
            synchronized(probeGate) { sealedProbe = true }
            if (!installed) return
            synchronized(StandaloneRegularCheckpointProbe) {
                check(StandaloneRegularCheckpointProbe.beforePublish === probe)
                StandaloneRegularCheckpointProbe.beforePublish = null
                installed = false
            }
            check(!atProbe)
        }

        private fun panel() {
            tap("Lens calibration", reveal(field, false))
            compose.onNode(hasText("Pinhole OpenCV JSON must match the developed 3504 × 2336 pixel grid."))
                .assertIsDisplayed()
        }

        private fun producer() {
            showBlank()
            command("open_canon_30d_raw", "Open Canon EOS 30D CR2…")
            deliveredInput(work.source, RegularFixtureInput.CR2)
            checkpoint(1L)
            progressToken("B")
            setExposure()
            checkpoint(2L)
            progressToken("E")
            panel()
            check(count(activeTag) == 0)
            tap("Calibration picker", hasText("Open calibration…"))
            deliveredInput(work.lens, RegularFixtureInput.LENS_CALIBRATION)
            await("Read calibration") {
                check(count(rejected) == 0 && count(activeTag) == 0) { "Premature or rejected profile" }
                mismatch("confirmation", 1, count(isDialog()))
            }
            compose.onNode(hasText("Apply lens calibration?") and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNode(hasText("Use this 3504 × 2336 profile", substring = true) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            tap("Apply", hasText("Apply calibration") and hasAnyAncestor(isDialog()), modal = true)
            checkpoint(3L)
            progressToken("C")
            tap("Undo", undo)
            checkpoint(4L)
            progressToken("UNDO")
            tap("Redo", redo)
            checkpoint(5L)
            progressToken("REDO")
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
            installProbe()
            tap("Save", hasText("Save") and hasAnyAncestor(isDialog()), modal = true)
            val saved = hasText("Project saved on your phone")
            await("Saved notice") {
                check(count(hasText("Project was not saved", substring = true)) == 0) { "Save rejected" }
                val notices = count(saved)
                check(notices <= 1) { "Duplicate Save notices" }
                if (notices == 1) compose.onNode(saved).assertIsDisplayed()
                mismatch("Saved receipt", 1, notices)
            }
            checkpoint(6L)
            work.preserve()
            progressToken("SAVED")
            tap("Close", back)
            checkpoint(7L)
            work.empty(7L)
        }

        // Called only from the existing stage observer. A failed pre-copy check
        // must unwind the caller before destructive open. Once the writer has
        // entered the copy do not turn a late observation into an early refusal.
        private fun exportStage(event: String) {
            val index = events.size
            val failed = event.startsWith("Writer failed:")
            try {
                boundary("Writer observation $index", deadline)
                check(receiver && exports == 1 && !disposed && !draining && !failed &&
                    event == expected.getOrNull(index)) { "Unexpected writer event at $index" }
                when (index) {
                    0 -> work.claimed()
                    5 -> work.staged()
                    6 -> work.closed()
                }
                check(!disposed && !draining)
                boundary("Completed writer observation $index", deadline)
                when (index) {
                    0 -> progressToken("CLAIMED")
                    2 -> timing("SOURCE_VERIFIED")
                    3 -> timing("ENCODE_BEGIN")
                    4 -> timing("ENCODE_END")
                    5 -> progressToken("STAGED")
                    6 -> progressToken("CLOSED")
                }
                events.add(event)
            } catch (error: Throwable) {
                record(error)
                if (!failed && event != "Destination write closed" &&
                    event != "Completion acknowledged") {
                    throw IllegalStateException("Rejected before protected copy", error)
                }
            }
        }

        private fun deliver() {
            check(receiver && producerHost?.drained == true && events.isEmpty() && exports == 0)
            check(restored.toList() == restore && pendingCopy == null)
            compose.onNode(active).assertIsDisplayed()
            history(true, false)
            work.ready(producerReference)
            progressToken("REOPENED")
            command("export", "Export image…")
            await("Destination requested") { mismatch("destination", true, pickers.destinationReady) }
            exports = 1
            quiet(output = true)
            check(events.isEmpty())
            work.picking()
            check(bounded("No pre-export leases") { store.outstandingStageLeasesForTest() } == 0)
            val marker = hasTestTag("regular-export-completion")
            healthy("Check receipt before destination")
            val stale = count(marker)
            check(stale == 0) { "Stale completion before destination expected=0 actual=$stale" }
            bounded("Return the sole fresh destination") {
                withContext(AndroidUiDispatcher.Main) {
                    quiet(output = true)
                    check(events.isEmpty() && !draining && pendingCopy == null)
                    ensureActive()
                    healthy("Supply destination")
                    pickers.deliverDestination(work.result)
                    quiet()
                }
            }
            val expectedText = "Saved 3504 × 2336 · 16-bit PNG • Original unchanged"
            val saved = marker and hasText(expectedText)
            await("Original-size PNG") {
                quiet()
                val seen = events.toList()
                check(seen == expected.take(seen.size)) { "Unexpected writer chronology" }
                if (seen.size != expected.size) {
                    mismatch("writer phases", expected.size, seen.size)
                } else {
                    healthy("Read completed writer receipt")
                    val receipts = compose.onAllNodes(marker).fetchSemanticsNodes()
                    check(receipts.size <= 1) { "Duplicate receipts expected=1 actual=${receipts.size}" }
                    if (receipts.size == 1) {
                        val texts = receipts.single().config.getOrNull(SemanticsProperties.Text)
                        check(texts?.singleOrNull()?.text == expectedText) { "Mismatched owner notice" }
                    }
                    mismatch("current receipt", 1, receipts.size)
                }
            }
            frames("Completion settled")
            compose.onNode(saved).assertIsDisplayed()
            compose.onNode(active).assertIsDisplayed()
            check(count(rejected) == 0 && count(activeTag) == 1 && count(marker) == 1)
            history(true, false)
            check(events.toList() == expected && restored.toList() == restore)
            check(bounded("Completion leases") { store.outstandingStageLeasesForTest() } == 0)
            work.acknowledged()
            healthy("Verified receipt and closed file")
            progressToken("ACK")
        }

        private fun consumer() {
            check(requireNotNull(producerHost).drained)
            showBlank()
            work.empty(7L)
            check(bounded("Blank receiver leases") { store.outstandingStageLeasesForTest() } == 0)
            work.blankReceiver()
            command("open_project", "Open project…")
            val title = hasText("My editable projects") and hasAnyAncestor(isDialog())
            await("Named chooser") { mismatch("named chooser", 1, count(title)) }
            val open = hasText("Open project") and hasAnyAncestor(isDialog())
            check(SemanticsProperties.Disabled in compose.onNode(open).fetchSemanticsNode().config)
            check(count(hasText("Saved project unavailable")) == 0 && count(hasText("Working drafts")) == 0)
            tap("Choose saved name", hasText(name) and hasAnyAncestor(isDialog()), modal = true)
            tap("Named Open", open, modal = true)
            checkpoint(8L)
            panel()
            compose.onNode(active).assertIsDisplayed()
            check(count(rejected) == 0 && count(activeTag) == 1)
            work.preserve()
            deliver()
            tap("Close recovered", back)
            checkpoint(9L)
            work.empty(9L)
        }

        fun exercise() {
            await("v15 mounted") { layout("v15 layout") }
            await("Startup Ready") {
                val seen = restored.toList()
                check(seen == restore.take(seen.size))
                misses(mismatch("ready milestones", restore.size, seen.size), mismatch("blank", 1, count(blank)))
            }
            frames("Startup settled")
            quiet()
            if (receiver) consumer() else producer()
            healthy("Finished editor")
        }

        fun stop() {
            draining = true
            drainLimit = minOf(if (receiver || failure.get() != null) deadline + 30_000L else deadline,
                SystemClock.elapsedRealtime() + 30_000L)
            disposed = true
            pendingCopy?.let { owner ->
                attempt { bounded("Retire screen copy", drainLimit) { owner.await() } }
            }
            if (::runner.isInitialized) attempt { check(runner.isActive) }
            if (::view.isInitialized) {
                attempt { onMain("Detach v15 view") { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain("Dispose v15 composition") { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain v15 recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join v15 runner", drainLimit) { runner.join() }
                bounded("Drain v15 children", drainLimit) { parent.join() }
                bounded("Retire v15 leases", drainLimit) { check(store.outstandingStageLeasesForTest() == 0) }
                check(parent.isCompleted) { "Parent still active" }
                check(parent.children.none()) { "Reader or writer still active" }
                check(!::runner.isInitialized || runner.isCompleted) { "Runner still active" }
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) onMain("Verify v15 detachment") { check(!view.isAttachedToWindow && !view.hasComposition) }
                jobsJoined = true
                quiet()
                remaining("Confirm v15 shutdown", drainLimit)
                check(restored.toList() == restore) { "Unexpected final restore state" }
                check(events.toList() == if (receiver) expected else emptyList()) { "Unexpected final writer state" }
                check(pendingCopy?.isCompleted != false) { "Screen copy still in flight" }
                check(!atProbe)
                boundary("Joined mounted host", drainLimit)
                drained = true
            }
            attempt { releaseProbe() }
        }
    }

    private fun mounted(work: Workspace, receiver: Boolean): Host {
        val host = Host(work, receiver)
        if (receiver) {
            check(producerHost?.drained == true && receiverHost == null)
            receiverHost = host
        } else {
            check(producerHost == null)
            producerHost = host
        }
        var stopped = false
        try {
            remaining("Launch v15 host")
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { activity -> attempt { host.mount(activity) } }
                    remaining("Mounted v15 host")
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
        boundary("Returned v15 host", drainLimit)
        check(host.drained)
        draining = false
        drainLimit = deadline + 30_000L
        remaining("v15 host ended")
        check(StandaloneRegularCheckpointProbe.beforePublish == null)
        return host
    }

    @Test(timeout = 460_000L)
    fun namedPublicationBindsRecoveredRequestToClosedDelivery() {
        verify()
    }

    private fun verify() {
        check(!::caller.isInitialized && StandaloneRegularCheckpointProbe.beforePublish == null)
        caller = Thread.currentThread()
        deadline = SystemClock.elapsedRealtime() + 420_000L
        drainLimit = deadline + 30_000L
        try {
            val work = Workspace(InstrumentationRegistry.getInstrumentation().targetContext)
            work.preparePredictions()
            val producer = mounted(work, receiver = false)
            check(producer.drained)
            work.empty(7L)
            val saved = checkNotNull(work.savedOwner)
            producerReference = work.freezeProducer()
            check(producerReference.owner == saved)
            boundary("Saved owner reference", deadline)
            progressToken("RELEASED")
            val fresh = mounted(work, receiver = true)
            check(fresh !== producer && fresh.drained && producer.drained)
            work.empty(9L)
            val actual = checkNotNull(work.reopened)
            check(actual.copy(workId = saved.workId, ownerId = saved.ownerId) == saved)
            check(setOf(actual.productId, actual.workId, actual.ownerId).size == 3)
            progressToken("JOINED")
            work.verifyJoined {
                check(producer.drained && fresh.drained && StandaloneRegularCheckpointProbe.beforePublish == null)
                boundary("Verify joined registered output", deadline)
            }
            boundary("Verified recovered owner", deadline)
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
            fun joined() {
                check(producer.drained && fresh.drained && StandaloneRegularCheckpointProbe.beforePublish == null)
                boundary("Joined owners before retirement", drainLimit)
            }
            joined()
            work.retire(::joined)
            joined()
        } catch (error: Throwable) {
            record(error)
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
        } finally {
            if (producerHost?.canCloseHandles() != false && receiverHost?.canCloseHandles() != false) {
                for (fd in handles.asReversed()) attempt { Os.close(fd) }
            } else record(AssertionError("Unconfirmed v15 observation retirement"))
            attempt { remaining("Close observation handles", drainLimit) }
            if (restoreInterrupt) caller.interrupt()
        }
        progressToken("RETIRED", drainLimit)
        boundary("Registered owner transition complete", drainLimit)
    }
}
