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
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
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
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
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

    // Destination, workspace, master, reference, short plate, then the provider directory if we created it.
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
                Files.delete(file.toPath())
            }
            acquired = key(file, false)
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

        fun accept() {
            check(known == null)
            val bytes = read()
            proveFit(bytes)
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
            check(key(root, true) == parent && key(dir, true) == folder)
            Files.delete(dir.toPath())
            if (created) {
                check(key(root, true) == parent)
                Files.delete(root.toPath())
            }
        }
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

    private inner class Host(val storage: Context, private val stage: StageCustody) {
        val store = NativeWorkStore(storage)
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

        fun frames(phase: String, idle: Boolean = true) {
            healthy(phase)
            bounded("$phase frame delivery") {
                withContext(AndroidUiDispatcher.Main) {
                    Snapshot.sendApplyNotifications()
                    val first = withFrameNanos { it }
                    check(withFrameNanos { it } > first)
                }
            }
            if (idle) bounded("$phase private idle") { engine.awaitIdle() }
            healthy(phase)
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

        private fun available(phase: String, match: SemanticsMatcher, scroll: Boolean = false,
                              action: Boolean = true): SemanticsNodeInteraction {
            val node = compose.onNode(match)
            fun sample(full: Boolean): String? {
                val all = compose.onAllNodes(match).fetchSemanticsNodes()
                val found = all.singleOrNull() ?: return mismatch("matches", 1, all.size)
                val enabled = SemanticsProperties.Disabled !in found.config
                val clip = found.boundsInRoot
                val size = found.size
                return misses(if (action) mismatch("enabled", true, enabled) else null,
                    if (size.width > 0) null else "width expected>0 actual=${size.width}",
                    if (size.height > 0) null else "height expected>0 actual=${size.height}",
                    if (!full || clip.width + 1f >= size.width) null
                    else "visible width expected=${size.width} actual=${clip.width}",
                    if (!full || clip.height + 1f >= size.height) null
                    else "visible height expected=${size.height} actual=${clip.height}")
            }
            if (scroll) {
                await("Locate $phase") { sample(false) }
                val clipped = sample(true)
                remaining("Reveal $phase")
                if (clipped != null) {
                    node.performScrollTo()
                    frames("Reveal $phase")
                }
            }
            await("Visible $phase") { sample(true) }
            node.assertIsDisplayed()
            if (action) node.assertIsEnabled()
            remaining("Ready $phase")
            return node
        }

        private fun touch(tag: String, scroll: Boolean = false) {
            val node = available(tag, hasTestTag(tag), scroll)
            remaining("Touch $tag")
            node.performTouchInput { click(center) }
            frames("Touched $tag")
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

        fun restore() {
            await("Fit host") {
                bounded("Layout") {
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
            }
            await("Strong owner") {
                val seen = restored.toList()
                check(seen == stages.take(seen.size)) { "Restore expected=$stages actual=$seen" }
                mismatch("restore next=${stages.getOrNull(seen.size)}", stages.size, seen.size)
            }
            available("Exposure", hasContentDescription("Adjust Exposure", substring = false))
            available("Zero exposure", hasText("+0.00"), action = false)
            frames("Verified owner")
        }

        fun deliver(photo: NativeRegularState, output: Destination) {
            touch("workspace-options")
            touch("workspace-command-export_hdr_pq_png", scroll = true)
            available("PQ range", hasText("203 nits", substring = true) and
                hasText("1000 nits", substring = true), action = false)
            touch("regular-hdr-pq-resize")
            touch("regular-batch-size-PNG", scroll = true)
            touch("regular-native-size-custom")
            touch("regular-batch-placement-PNG", scroll = true)
            touch("regular-batch-placement-PNG-FIT")
            touch("regular-batch-background-PNG", scroll = true)
            touch("regular-batch-background-PNG-TRANSPARENT", scroll = true)
            for (dimension in listOf("width", "height")) {
                val tag = "regular-native-custom-$dimension"
                val field = available(tag, hasTestTag(tag), scroll = true)
                remaining("Set $dimension")
                field.performTextReplacement("124")
                frames("Set $dimension")
            }
            available("Exact output", hasText("Output: 124 × 124 pixels"), scroll = true, action = false)
            quiet()
            touch("regular-native-size-export")
            await("PNG destination") { pickerState(true, 1) }
            val settings = ExportSettings(format = ImageExportFormat.PNG, preset = SocialPreset.ORIGINAL,
                placement = ExportPlacement.FIT, background = ExportBackground.TRANSPARENT,
                customSize = ExportPixelSize(124, 124))
            val request = PhotoExportRequest(photo.uri, settings, photo.document, checkNotNull(photo.precision),
                RegularPrecisionFormat.HDR_FLOAT, hdrPqOutput = true, sizedPrecision = true)
            val pending = checkNotNull(journal.read(ExportWorkspace.PHOTO))
            check(pending.nativeOwnerId == photo.ownerId) { "Picker native owner changed" }
            check(PhotoExportRequest.decode(pending) == request) { "Wrong frozen source, grade or size" }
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
            await("Sized writer") { misses(pickerState(false, 1), writerState()) }
            val message = "Saved 124 × 124 · HDR PQ · 16-bit PNG • Original unchanged"
            available("Fit receipt", hasTestTag("regular-export-completion") and hasText(message), action = false)
            frames("Fit receipt")
            quiet()
            output.accept()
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
        val empty = store.recover().ok()
        check(empty == NativeWorkCatalog())
        val prepared = store.prepare(initial).ok()
        try {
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
        bounded("Verify owner and grade", cutoff) {
            check(catalog.drafts.isEmpty()) { "Unexpected draft" }
            check(host.store.recover().ok() == catalog) { "Active revision changed" }
            check(host.store.load(checkNotNull(catalog.active).ref).ok().state == expected) {
                "Owner, source, baseline, edit or history drifted"
            }
            check(host.store.outstandingStageLeasesForTest() == 0)
        }
        host.quiet()
        verifyInputs.forEach { it() }
    }

    @Test fun nativeStrongHighlightsFitDeliversTransparentPqPng16() {
        deadline = SystemClock.elapsedRealtime() + 150_000L
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = target.cacheDir.canonicalFile
        var mayRetire = true
        attempt {
            val initial = revised(target)
            val root = Files.createTempDirectory(cache.toPath(), "r07-hdr-fit-").toFile()
            var acquired: Pair<Long, Long>? = null
            var workspace: RegularDngWorkspace? = null
            var stageGuard: StageCustody? = null
            var acquiredOutput: Destination? = null
            retirement += {
                check(root.parentFile == cache && key(root, true) == acquired)
                check(checkNotNull(root.list()).all { it == "files" || it == "cache" })
                val current = workspace
                if (current == null) {
                    for (name in listOf("files", "cache")) {
                        val dir = File(root, name)
                        if (Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(dir.toPath())
                    }
                    Files.delete(root.toPath())
                } else {
                    val guard = checkNotNull(stageGuard) { "Private cache ownership unconfirmed" }
                    guard.settled("Check workspace", acquiredOutput?.submitted == true)
                    root.walkTopDown().onFail { _, error -> throw error }.forEach {
                        check(!Files.isSymbolicLink(it.toPath()))
                        key(it, it.isDirectory)
                    }
                    guard.settled("Release workspace", acquiredOutput?.submitted == true)
                    remaining("Release private workspace", drainLimit)
                    current.close()
                }
                check(Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
            acquired = key(root, true)
            val fixture = RegularDngWorkspace(target, root)
            workspace = fixture
            val storage = object : ContextWrapper(fixture.storage) {
                override fun getApplicationContext(): Context = this
                override fun getDataDir(): File = root
            }
            check(storage.applicationContext === storage && storage.dataDir == root)
            check(storage.filesDir == File(root, "files") && storage.cacheDir == File(root, "cache"))
            check(key(root, true) == acquired)
            key(storage.filesDir, true)
            val stage = StageCustody(storage, root, checkNotNull(acquired), key(storage.cacheDir, true))
            stageGuard = stage
            stage.settled("Acquired private cache", false)
            retirement += {
                val destination = checkNotNull(acquiredOutput) { "Unconfirmed destination acquisition" }
                stage.settled("Release destination", destination.submitted)
                destination.close()
            }
            val output = Destination(target)
            acquiredOutput = output
            val host = Host(storage, stage)
            mayRetire = false
            var launchStarted = false
            var closed = false
            var stopped = false
            var completed: NativeWorkCatalog? = null
            try {
                val catalog = seed(host, initial)
                remaining("Launch host")
                launchStarted = true
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    try {
                        scenario.onActivity { activity -> attempt { host.mount(activity) } }
                        remaining("Mounted host")
                        host.restore()
                        stable(host, catalog, initial)
                        host.deliver(checkNotNull(initial.regular), output)
                        stable(host, catalog, initial)
                        completed = catalog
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
                mayRetire = host.drained && (!launchStarted || closed) && (!output.submitted || completed != null)
            }
            if (!mayRetire) return@attempt
            completed?.let { catalog ->
                mayRetire = false
                stable(host, catalog, initial, drainLimit)
                output.verify()
                mayRetire = true
            }
        }
        retire(mayRetire)
        attempt { remaining("Fit complete", drainLimit) }
        failure.get()?.let { throw it }
    }
}
