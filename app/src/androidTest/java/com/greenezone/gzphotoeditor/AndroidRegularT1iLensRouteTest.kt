package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import com.greenezone.gzphotoeditor.editor.Canon500dSparseOptics
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.DngColorTransform
import com.greenezone.gzphotoeditor.editor.DngSensor
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.editor.hasExposureOnlyPrecisionDevelop
import com.greenezone.gzphotoeditor.editor.precisionPreviewSide
import com.greenezone.gzphotoeditor.editor.supportsPrecisionRecipe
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
import com.greenezone.gzphotoeditor.T1iLensStateWitness.Proof
import com.greenezone.gzphotoeditor.T1iLensStateWitness.Step
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularT1iLensRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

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


    private val identity = RegularPrecisionSource.Identity(
        "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3",
        23_440_801L, 4752, 3168
    )
    private val calibration = """{"image_width":4752,"image_height":3168,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[1600,0,2352,0,1600,1584,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0025,0,0,0,0]}}""".toByteArray()
    private val profile = RegularLensProfile(
        "2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84", 4752, 3168,
        1600.0, 1600.0, 2352.0, 1584.0, .0025, 0.0, 0.0, 0.0, 0.0
    )
    private val name = "Isolated T1i grid"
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

        fun delivered() {
            check(!folder && size == 0L && key(file, false) == id) { "Destination changed" }
            size = Os.fstat(fd).st_size
            check(size > 0L)
            hash = bytesHash()
            verify()
        }
    }

    private inner class Workspace(val target: Context) {
        private val cache = Pin(target.cacheDir.canonicalFile, true)
        private val storageBase = Pin(target.filesDir.canonicalFile, true)
        private val shared = File(storageBase.file, "regular-focus-v1")
        private val madeShared = shared.mkdir()
        private val base = Pin(shared, true).also { it.verify() }
        private val panoramas = File(storageBase.file, "regular-panorama-v1")
        private val madePanoramas = panoramas.mkdir()
        private val panoramaBase = Pin(panoramas, true).also { it.verify() }
        private val pins = linkedMapOf<File, Pin>()
        private val inputs = folder(Files.createTempDirectory(shared.toPath(), "lens-").toFile())
        private val outputs = folder(Files.createTempDirectory(panoramas.toPath(), "delivery-").toFile())
        private val root = folder(Files.createTempDirectory(cache.file.toPath(), "t1i-").toFile())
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
        private val journal = File(pending, "PHOTO.json")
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
        val input = File(inputs, "original.cr2")
        private val json = File(inputs, "lens.json")
        val output = File(outputs, "result.png")
        val source: Uri
        val lens: Uri
        val result: Uri
        private val checkpoints = linkedMapOf<Step, Proof>()
        private var frozen = false
        private var delivered = false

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
            check(calibration.size == 280 && sha(calibration) == profile.sha256)
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            assets.open("raw_samples/canon_t1i_pixls_1222.cr2").use { stream ->
                Files.newOutputStream(input.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { sink ->
                    val buf = ByteArray(128 * 1024)
                    var total = 0L
                    while (total < identity.byteLength) {
                        remaining("Copy test asset")
                        val n = stream.read(buf, 0, minOf(buf.size.toLong(), identity.byteLength - total).toInt())
                        check(n > 0)
                        sink.write(buf, 0, n)
                        total += n
                    }
                    check(stream.read() == -1)
                }
            }
            hold(input).expected(identity.byteLength, identity.sha256)
            Files.write(json.toPath(), calibration, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            hold(json).expected(280L, profile.sha256)
            Files.createFile(output.toPath())
            hold(output).expected(0L, sha(byteArrayOf()))
            source = uri(input)
            lens = uri(json)
            result = uri(output)
            check(setOf(source, lens, result).size == 3)
            check(!result.authority?.substringAfterLast('@').equals(source.authority, ignoreCase = true))
            check(setOf(input, json, output).map { pins.getValue(it).id }.toSet().size == 3)
            inventory()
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
            providerRoot(panoramaBase, madePanoramas, outputs)
        }

        fun originalPins() {
            providers()
            pins.getValue(inputs).verify()
            pins.getValue(outputs).verify()
            pins.getValue(input).verify()
            pins.getValue(json).verify()
            check(uri(input) == source && uri(json) == lens)
            check(key(output, false) == pins.getValue(output).id)
            check(checkNotNull(inputs.listFiles()).toSet() == setOf(input, json))
            check(checkNotNull(outputs.listFiles()).toSet() == setOf(output))
        }

        private fun inventory(full: Boolean = true) {
            cache.verify()
            providers()
            checkPrefs()
            val ids = mutableSetOf(cache.id, storageBase.id, base.id, panoramaBase.id)
            check(ids.size == 4)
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

        fun witness() = T1iLensStateWitness(files, source, identity, profile, name)
        private fun generation() = File(generations, checkNotNull(checkpoints.getValue(Step.SAVED).generation) + ".raw")
        private fun revisionFiles() = checkpoints.values.mapNotNull { it.manifest?.sha }.map { File(manifests, "$it.json") }
        private fun recipeFiles() = listOf(Step.B, Step.E, Step.C).map { step ->
            val doc = checkNotNull(checkpoints.getValue(step).active?.regular).document
            File(records, sha(EditDocumentCodec.encodeBounded(doc).toByteArray()) + ".raw")
        }

        // The raw witness has already compared the complete owner, URI, recipe, history and
        // catalog bytes. Check the actual matching profile and the preview gate at each C.
        private fun calibrated(step: Step, receipt: Proof) {
            remaining("Check preview inputs $step")
            val photo = checkNotNull(receipt.active?.regular)
            val doc = photo.document
            val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
            val sensor = CanonCr2Layout.EOS_500D
            check(photo.uri == source && photo.precision == identity && photo.precisionFormat == camera.format) {
                "Changed calibrated source at $step"
            }
            check(identity.assignedSourceProfile == null && camera.canonLayout == sensor &&
                camera.matchesDimensions(identity.width, identity.height) && profile.matchesSource(camera.format, identity)) {
                "Ineligible camera or calibration at $step"
            }
            check(doc.precisionLens == RegularLensEdits(calibrationProfile = profile) &&
                doc.grade.exposure == .5f && doc.supportsPrecisionRecipe() &&
                doc.copy(precisionLens = RegularLensEdits()).hasExposureOnlyPrecisionDevelop()) {
                "Unexpected calibrated recipe at $step"
            }
            val edge = ImagePipeline.PREVIEW_MAX_EDGE
            check(edge in 1..DngSensor.MAX_EDGE &&
                precisionPreviewSide(identity.width, identity.width, edge) == 1400 &&
                precisionPreviewSide(identity.height, identity.width, edge) == 933) { "Unexpected preview grid" }
            val lens = doc.precisionLens.calibration(identity.width, identity.height)
            check(Canon500dSparseOptics.accepts(lens)) { "Ineligible projection at $step" }
            // The independent pre-open header reader requires this exact pair of gains on
            // these bytes. Check the same coefficient envelope without a second camera decode.
            val transform = DngColorTransform.fromSingleCalibration(camera.xyzToCameraReference(),
                listOf(1024.0 / 2180, 1.0, 1024.0 / 1389), DngColorTransform.Space.LINEAR_SRGB)
            val out = FloatArray(9) { Float.NaN }
            transform.writeLinearRgbRow(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), out) {
                remaining("Check calibrated matrix $step")
            }
            check(out.all { abs(it) <= Float.MAX_VALUE / 524288f }) { "Transform outside preview bound" }
            remaining("Checked preview inputs $step")
        }

        fun observe(witness: T1iLensStateWitness, step: Step) {
            remaining("Verify $step")
            pins.getValue(root).verify()
            pins.getValue(files).verify()
            if (step == Step.REOPENED) {
                // Hold the visible generation across the terminal witness and the entire export.
                for (dir in listOf(native, manifests, records, named, generations, names, idDir)) folder(dir)
                for (file in listOf(catalog, index, cutover, generation(), idFile)) hold(file)
                if (!absent(pro)) folder(pro)
                if (!absent(pending)) folder(pending)
            }
            val receipt = witness.verify(step, deadline)
            if (step == Step.C || step == Step.REDO || step == Step.REOPENED) calibrated(step, receipt)
            if (step == Step.SAVED) {
                // Save publishes a new clean reference to the same calibrated edit.
                // The named generation links the Redo manifest, before acknowledgement.
                val redo = checkpoints.getValue(Step.REDO)
                val prior = checkNotNull(redo.active?.regular)
                val current = checkNotNull(receipt.active?.regular)
                check(current.ownerId == prior.ownerId && current.contentRevision == prior.contentRevision &&
                    current.document == prior.document && current.clean == current.document) {
                    "Save changed the calibrated edit or left the owner dirty"
                }
                check(current.history.undo == prior.history.undo && current.history.redo == prior.history.redo) {
                    "Save changed the calibrated history"
                }
                check(receipt.linked == checkNotNull(redo.manifest) && receipt.generation != null &&
                    current.savedRef == checkNotNull(receipt.named) &&
                    checkNotNull(receipt.manifest) != receipt.linked) { "Wrong settled Save reference" }
            }
            check(checkpoints.put(step, receipt) == null)
            if (step == Step.REOPENED) {
                val manifestsNow = revisionFiles()
                val recipes = recipeFiles()
                check(manifestsNow.distinct().size == 7 && recipes.distinct().size == 3)
                for (file in manifestsNow + recipes) {
                    val pin = hold(file)
                    pin.expected(file.length(), file.nameWithoutExtension)
                }
                inventory()
                check(checkpoints.keys.toList() == Step.entries.toList())
            }
            remaining("Verified $step")
        }

        // The ordered witness advances once per edit. Corroborate its verified head without
        // a store open, a second verify(), or enrolling temporary pins in the retirement map.
        fun holdEdit(step: Step): () -> Unit {
            remaining("Pin edit $step")
            check(step == Step.C || step == Step.UNDO || step == Step.REDO)
            val receipt = checkpoints.getValue(step)
            val state = checkNotNull(receipt.active)
            val photo = checkNotNull(state.regular)
            val owner = checkNotNull(checkpoints.getValue(Step.B).active?.regular).ownerId
            val manifest = checkNotNull(receipt.manifest)
            check(receipt.revision == step.revision && state.id == owner && photo.ownerId == owner &&
                photo.contentRevision == step.content && photo.uri == source && photo.precision == identity &&
                photo.document.grade.exposure == .5f && photo.savedRef == null)
            val row = JSONObject().put("id", state.id).put("revision", receipt.revision).put("mode", "REGULAR")
                .put("manifest", manifest.sha).put("owners", org.json.JSONArray().put(owner))
                .put("modes", org.json.JSONArray().put("REGULAR"))
            val bytes = JSONObject().put("version", 1).put("revision", receipt.revision)
                .put("drafts", org.json.JSONArray()).put("retired", org.json.JSONArray())
                .put("active", row).put("route", "REGULAR").toString().toByteArray()
            val head = Pin(catalog, false)
            head.expected(bytes.size.toLong(), sha(bytes))
            val versions = revisionFiles().toSet()
            val recipes = recipeFiles().toSet()
            val dependencies = (versions + recipes).map { file ->
                Pin(file, false).also { it.expected(file.length(), file.nameWithoutExtension) }
            }
            return {
                remaining("Check retained edit $step")
                check(checkpoints.keys.last() == step && checkpoints.getValue(step) === receipt)
                head.verify()
                check(checkNotNull(native.listFiles()).toSet() == setOf(catalog, records, manifests))
                check(checkNotNull(manifests.listFiles()).toSet() == versions)
                check(checkNotNull(records.listFiles()).toSet() == recipes)
                dependencies.forEach { it.verify() }
                head.verify()
                remaining("Retained edit $step")
            }
        }

        private var picking: Pin? = null
        fun beforeDelivery() {
            check(!frozen && !delivered)
            val photo = checkNotNull(checkpoints.getValue(Step.REOPENED).active?.regular)
            val expected = PhotoExportRequest(source, ExportSettings(format = ImageExportFormat.PNG,
                background = ExportBackground.TRANSPARENT), photo.document, identity, RegularPrecisionFormat.CANON_500D_CR2)
            val recipe = expected.encode()
            check(recipe.contains("canon-500d-cr2-to-srgb-png16-v1"))
            check(recipe.contains("lensCalibration") && !recipe.contains("sizedPrecisionVersion"))
            folder(pending)
            val pin = hold(journal)
            check(journal.length() in 1L..262_144L)
            val raw = journal.readBytes()
            val id = JSONObject(String(raw, Charsets.UTF_8)).getString("id")
            check(UUID.fromString(id).toString() == id && id != photo.ownerId)
            val body = JSONObject().put("version", 1).put("workspace", "PHOTO").put("id", id)
                .put("phase", "PICKING").put("mime", "image/png").put("filename", "GZEditorPro_16bit.png")
                .put("recipe", recipe).put("nativeOwnerId", photo.ownerId).put("restoreNativeDraft", true)
                .toString().toByteArray()
            check(raw.contentEquals(body)) { "Wrong frozen T1i export" }
            pin.expected(body.size.toLong(), sha(body))
            inventory()
            check(uri(output) == result)
            pins.getValue(output).expected(0L, sha(byteArrayOf()))
            frozen = true
            picking = pin
        }

        fun afterDelivery() {
            check(frozen && !delivered)
            check(absent(journal)) { "T1i journal not retired" }
            val previous = checkNotNull(picking)
            check(pins.remove(journal) === previous)
            previous.verify(detached = true)
            pins.getValue(output).delivered()
            check(uri(output) == result)
            inventory()
            delivered = true
        }

        fun settled() {
            check(frozen && delivered)
            check(absent(journal))
            checkNotNull(picking).verify(detached = true)
            inventory()
        }

        private fun removeOwned(path: File, phase: String) {
            val member = path.toPath()
            boundary(phase, drainLimit)
            Files.delete(member)
            check(absent(path))
            boundary("After $phase", drainLimit)
        }

        // Retire only the observed dependency graph. Drop both publication roots before
        // any linked manifest and every workspace dependency before the three private files.
        fun release() {
            settled()
            val order = listOf(catalog, index, generation(), idFile, cutover) + revisionFiles().asReversed() +
                recipeFiles() + listOf(manifests, records, native, generations, named, idDir, names, pending) +
                listOfNotNull(pro.takeIf { it in pins }) +
                listOf(files, storage.cacheDir, root, output, outputs, json, input, inputs)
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
            for ((pin, made) in listOf(panoramaBase to madePanoramas, base to madeShared)) {
                if (!made) continue
                storageBase.verify()
                pin.verify()
                check(checkNotNull(pin.file.list()).isEmpty())
                pin.verify()
                removeOwned(pin.file, "Retire empty private provider directory")
            }
            boundary("Retirement complete", drainLimit)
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

    private inner class Host(private val work: Workspace, private val witness: T1iLensStateWitness,
        private val receiver: Boolean) {
        private val storage = work.storage
        private val store = work.store
        private val restored = CopyOnWriteArrayList<String>()
        private val events = CopyOnWriteArrayList<String>()
        private val expected = listOf("Destination claimed", "Precision source open and decode started",
            "Precision source decoded and verified", "Develop and encode started", "Develop and encode finished",
            "Stage complete; opening destination", "Destination write closed", "Completion acknowledged")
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
            remaining("Install T1i host")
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
                        }, onNativeExportStage = { event ->
                            val index = events.size
                            if (!receiver || disposed || event != expected.getOrNull(index))
                                record(AssertionError("Unexpected T1i export phase index=$index"))
                            events.add(event)
                        })
                    }
                }
            }
        }

        private fun healthy(phase: String) {
            remaining(phase)
            check(!disposed) { "Activity after T1i disposal" }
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
        private val active = activeTag and hasText("Calibration active · 4752 × 3168")
        private val exposure = hasContentDescription("Adjust " + DevelopControl.EXPOSURE.label)
        private val rejected = hasText("Could not open calibration.", substring = true)
        private var exports = 0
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
            healthy("Published $step")
        }

        private fun lensChip(open: Boolean) = field and SemanticsMatcher("Lens open=$open") { node ->
            // DockChip adds the Selected property only to the current choice.
            val selected = node.config.getOrNull(SemanticsProperties.Selected)
            if (open) selected == true else selected == null
        }

        private fun observeFromExposure(step: Step) {
            val corroborate = work.holdEdit(step)
            val owner = compose.onNode(canvas).assertIsDisplayed().fetchSemanticsNode()
            val grid = hasText("Pinhole OpenCV JSON must match the developed 4752 × 3168 pixel grid.")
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
                corroborate()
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

        private fun checkpoint(step: Step) {
            val comparePixels = when (step) {
                Step.B, Step.E, Step.C, Step.UNDO, Step.REDO, Step.REOPENED -> true
                Step.SAVED, Step.CLOSED, Step.BLANK -> false
                Step.DRAINED -> error("Drain belongs to the joined producer")
            }
            await("Publish $step") {
                quiet()
                val block = witness.waiting(step, deadline)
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
            work.observe(witness, step)
            if (comparePixels) {
                if (step == Step.C || step == Step.UNDO || step == Step.REDO) observeFromExposure(step)
                else observePreview(step)
            }
            healthy("Verified $step")
        }

        private fun panel() {
            tap("Lens calibration", reveal(field, false))
            compose.onNode(hasText("Pinhole OpenCV JSON must match the developed 4752 × 3168 pixel grid."))
                .assertIsDisplayed()
        }

        private fun producer() {
            showBlank()
            command("open_canon_500d_raw", "Open Canon 500D, T1i or Kiss X3 CR2…")
            deliveredInput(work.source, RegularFixtureInput.CR2)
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
            compose.onNode(hasText("Use this 4752 × 3168 profile", substring = true) and hasAnyAncestor(isDialog()))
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

            command("export", "Export image…")
            await("Destination requested") { mismatch("destination", true, pickers.destinationReady) }
            exports = 1
            quiet(output = true)
            check(events.isEmpty())
            work.beforeDelivery()
            bounded("Send one destination") {
                withContext(AndroidUiDispatcher.Main) {
                    quiet(output = true)
                    healthy("Destination result")
                    pickers.deliverDestination(work.result)
                    quiet()
                }
            }
            val saved = hasTestTag("regular-export-completion") and
                hasText("Saved 4752 × 3168 · 16-bit PNG • Original unchanged")
            await("Original-size PNG") {
                quiet()
                val seen = events.toList()
                check(seen == expected.take(seen.size)) { "Unexpected writer chronology" }
                // Only a complete chronology can match. Sample the live receipt on that path.
                mismatch("writer phases", expected.size, seen.size)
                    ?: mismatch("current receipt", 1, count(saved))
            }
            frames("Completion settled")
            compose.onNode(saved).assertIsDisplayed()
            compose.onNode(active).assertIsDisplayed()
            check(events.toList() == expected && restored.toList() == restore)
            check(bounded("Completion leases") { store.outstandingStageLeasesForTest() } == 0)
            work.afterDelivery()
        }

        fun exercise() {
            await("T1i mounted") { layout("T1i layout") }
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
            pendingCopy?.let { owner ->
                attempt { bounded("Retire screen copy", drainLimit) { owner.await() } }
            }
            disposed = true
            if (::runner.isInitialized) attempt { check(runner.isActive) }
            if (::view.isInitialized) {
                attempt { onMain("Detach T1i view") { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain("Dispose T1i composition") { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain T1i recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join T1i runner", drainLimit) { runner.join() }
                bounded("Drain T1i children", drainLimit) { parent.join() }
                bounded("Retire T1i leases", drainLimit) { check(store.outstandingStageLeasesForTest() == 0) }
                check(parent.isCompleted) { "Parent still active" }
                check(parent.children.none()) { "Reader or writer still active" }
                check(!::runner.isInitialized || runner.isCompleted) { "Runner still active" }
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) onMain("Verify T1i detachment") { check(!view.isAttachedToWindow && !view.hasComposition) }
                quiet()
                remaining("Confirm T1i shutdown", drainLimit)
                check(restored.toList() == restore) { "Unexpected final restore state" }
                check(events.toList() == if (receiver) expected else emptyList()) { "Unexpected final writer state" }
                check(pendingCopy?.isCompleted != false) { "Screen copy still in flight" }
                boundary("Joined T1i host", drainLimit)
                drained = true
            }
        }
    }


    private fun mounted(work: Workspace, witness: T1iLensStateWitness, receiver: Boolean) {
        val host = Host(work, witness, receiver)
        var stopped = false
        try {
            remaining("Launch T1i host")
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { activity -> attempt { host.mount(activity) } }
                    remaining("Mounted T1i host")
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
        boundary("Returned T1i host", drainLimit)
        check(host.drained)
        draining = false
        drainLimit = deadline + 30_000L
        remaining("T1i host ended")
    }

    @Test fun calibratedT1iSurvivesProducerRetirement() {
        caller = Thread.currentThread()
        deadline = SystemClock.elapsedRealtime() + 420_000L
        drainLimit = deadline + 30_000L
        var retained: Workspace? = null
        try {
            val work = Workspace(InstrumentationRegistry.getInstrumentation().targetContext)
            retained = work
            remaining("Independent T1i reference")
            val oracle = T1iLensPngWitness.prepare(work.input, deadline)
            remaining("Calculated T1i reference")
            work.originalPins()
            work.witness().use { witness ->
                mounted(work, witness, receiver = false)
                work.observe(witness, Step.DRAINED)
                work.originalPins()
                mounted(work, witness, receiver = true)
                work.settled()
                remaining("Verify independent T1i PNG")
                oracle.verify(work.output, deadline)
                remaining("Verified independent T1i PNG")
                work.settled()
            }
            boundary("Before T1i retirement", deadline)
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
            boundary("Start T1i retirement", deadline)
            retained = null
            work.release()
            boundary("Released T1i dependencies", drainLimit)
        } catch (error: Throwable) {
            record(error)
            draining = true
            drainLimit = minOf(drainLimit, SystemClock.elapsedRealtime() + 30_000L)
            retained?.let { work -> attempt { work.originalPins() } }
        } finally {
            displayed.clear()
            for (fd in handles.asReversed()) attempt { Os.close(fd) }
            attempt { remaining("Closed T1i handles", drainLimit) }
            if (restoreInterrupt) caller.interrupt()
        }
        boundary("Final T1i success", drainLimit)
    }
}
