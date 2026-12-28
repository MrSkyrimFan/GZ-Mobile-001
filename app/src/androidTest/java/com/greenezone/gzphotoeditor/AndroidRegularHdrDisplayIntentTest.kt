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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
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
import androidx.compose.ui.test.performScrollTo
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
                remaining("Start release $index", drainLimit)
                release()
                remaining("Finish release $index", drainLimit)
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

    // Only the provider needs real inputs. Create three exclusive names and never enumerate or sweep its folder.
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
        is NativeWorkResult.Failed -> error("Display fixture: $reason")
    }

    private inner class Host(val storage: Context) {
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
            val pending = File(storage.filesDir, "pending-exports")
            if (!read("pending directory") { Files.notExists(pending.toPath(), LinkOption.NOFOLLOW_LINKS) }) {
                val directory = read("pending type") { Files.isDirectory(pending.toPath(), LinkOption.NOFOLLOW_LINKS) }
                term("pending directory", true, directory)
                check(directory) { "Unsafe pending directory" }
                term("pending files", 0, read("pending count") { pending.list()?.size })
            }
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
        val empty = store.recover().ok()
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
                    val current = read("catalog") { host.store.recover().ok() }
                    term("drafts", 0, current.drafts.size)
                    term("catalog revision", catalog.revision, current.revision)
                    term("catalog unchanged", true, current == catalog)
                    check(current == catalog) { "Unexpected catalog" }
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

    private fun tap(host: Host, label: String, scroll: Boolean = true) {
        val node = compose.onNodeWithText(label, substring = false)
        host.await("Enable $label") { evidence ->
            evidence.sample {
                val matches = read("enabled nodes") {
                    compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes()
                }
                term("enabled count", 1, matches.size)
            }
        }
        if (scroll) {
            remaining("Scroll $label")
            node.performScrollTo()
        }
        host.await("Show $label") { evidence ->
            evidence.sample { term("displayed", true, read("display") { node.isDisplayed() }) }
        }
        fun checkTarget() = measured("Touch target $label") {
            val target = read("target geometry") {
                compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            }
            val size = target.size
            val bounds = target.boundsInRoot
            term("width", ">0", size.width, size.width > 0)
            term("height", ">0", size.height, size.height > 0)
            term("visible width", size.width, bounds.width, bounds.width + 1f >= size.width)
            term("visible height", size.height, bounds.height, bounds.height + 1f >= size.height)
        }
        checkTarget()
        remaining("Touch $label")
        node.performTouchInput { click(center) }
        host.frames("Touched $label")
        if (scroll) {
            host.await("Selected $label") { evidence -> evidence.sample { selection(label, true) } }
            remaining("Scroll selected $label")
            compose.onNodeWithText(label, substring = false).performScrollTo()
            host.frames("Reveal selected $label")
            checkTarget()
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
        fun exposedBand(): Triple<Float, Float, Float> {
            val headers = compose.onAllNodes(hasText(sourceLabel, substring = false)).fetchSemanticsNodes()
            check(headers.size == 1) { "$phase HDR header count expected=1 actual=${headers.size}" }
            val header = headers.single().boundsInRoot.bottom
            check(header > 0f) { "$phase HDR header bottom expected>0 actual=$header" }
            val dock = compose.onNode(hasTestTag("regular-develop-tools"), useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot.top
            // The HDR row and any notice below it are outside the workspace header.
            val text = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true).fetchSemanticsNodes()
            val top = text.map { it.boundsInRoot }.filter {
                it.width > 0f && it.height > 0f && it.top < dock - 1f
            }.fold(header) { edge, rect -> maxOf(edge, rect.bottom) }
            check(top < dock) { "$phase exposed band top expected<$dock actual=$top" }
            return Triple(header, top, dock)
        }
        val (header, top, bottom) = exposedBand()
        val size = node.size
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
            val (nextHeader, nextTop, nextDock) = read("chrome") { exposedBand() }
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
                        val catalog = read("catalog") { host.store.recover().ok() }
                        val next = seed.revision + 1L
                        term("catalog revision", next, catalog.revision)
                        term("new checkpoint", true, catalog != seed)
                        term("owner unchanged", true, catalog.active?.ref?.id == initial.id)
                        term("drafts", 0, catalog.drafts.size)
                        check(catalog == seed || catalog.revision == next) { "Unexpected checkpoint revision" }
                        term("leases", 0, read("leases") { host.store.outstandingStageLeasesForTest() })
                        observed = catalog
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
        var mayRetire = true
        attempt {
            val initial = revised(target)
            val root = Files.createTempDirectory(cache.toPath(), "r07-hdr-display-").toFile()
            var acquired: Pair<Long, Long>? = null
            var workspace: RegularDngWorkspace? = null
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
                    root.walkTopDown().onFail { _, error -> throw error }.forEach {
                        check(!Files.isSymbolicLink(it.toPath()))
                        key(it, it.isDirectory)
                    }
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
            key(storage.cacheDir, true)
            val host = Host(storage)
            mayRetire = false
            var launchStarted = false
            var closed = false
            var stopped = false
            var finalState: Pair<NativeWorkCatalog, NativeWorkState>? = null
            try {
                val catalog = seed(host, initial)
                remaining("Launch host")
                launchStarted = true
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
                mayRetire = host.drained && (!launchStarted || closed)
            }
            if (!mayRetire) return@attempt
            finalState?.let { (catalog, state) ->
                mayRetire = false
                stable(host, catalog, state, drainLimit)
                mayRetire = true
            }
        }
        retire(mayRetire)
        attempt { remaining("Display complete", drainLimit) }
        failure.get()?.let { throw it }
    }
}
