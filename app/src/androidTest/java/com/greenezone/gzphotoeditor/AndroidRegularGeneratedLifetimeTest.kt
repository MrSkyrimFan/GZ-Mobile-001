package com.greenezone.gzphotoeditor

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularCanvasViewportKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularGeneratedLifetimeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val pid = Process.myPid()
    private val main = Handler(Looper.getMainLooper())
    private val observations = Executors.newSingleThreadExecutor()
    private val first = AtomicReference<Throwable?>()
    @Volatile private var phase = "START"
    @Volatile private var waiting = "none"
    @Volatile private var cutoff = 0L
    private var started = 0L
    private lateinit var caller: Thread
    private lateinit var activity: ComponentActivity
    private lateinit var files: GeneratedLifetimeFiles
    private lateinit var state: GeneratedLifetimeState
    @Volatile private var live: Mount? = null
    @Volatile private var writing = "notSubmitted"
    private var producerJoined = false
    private var receiverJoined = false
    private val stages = listOf("Destination claimed", "Precision source open and decode started",
        "Precision source decoded and verified", "Develop and encode started", "Develop and encode finished",
        "Stage complete; opening destination", "Destination write closed", "Completion acknowledged")
    private val events = CopyOnWriteArrayList<String>()
    private val canvas = hasContentDescription("Photo editing canvas. Tap to hide or show tools.")
    private val options = hasTestTag("workspace-options")
    private val dialog = hasAnyAncestor(isDialog())
    private val undo = hasContentDescription("Undo")
    private val redo = hasContentDescription("Redo")
    private val back = hasContentDescription("Back")
    private val exposure = hasContentDescription("Adjust Exposure")
    private val completion = hasTestTag("regular-export-completion")
    private val marker = hasTestTag("regular-lens-calibration-active")
    private val saved = "Saved 4752 × 3168 · 16-bit PNG • Original unchanged"

    private fun now() = SystemClock.elapsedRealtime()
    private fun remaining(): Long {
        check(!Thread.currentThread().isInterrupted && Process.myPid() == pid)
        val left = cutoff - now()
        check(left > 0) { "Deadline at $phase $waiting late=true leftMs=$left" }
        return left
    }

    private fun active() {
        remaining()
        first.get()?.let { throw it }
    }

    private fun mark(label: String) {
        phase = label
        Log.i("GZLifetime", "$label elapsedMs=${now() - started} leftMs=${cutoff - now()}")
    }

    private fun fault(error: Throwable) {
        if (first.get() === error) return
        val left = cutoff - now()
        val problem = AssertionError("Generated lifetime $phase $waiting writer=$writing late=${left <= 0L} leftMs=$left", error)
        if (!first.compareAndSet(null, problem)) first.get()!!.addSuppressed(problem)
        if (error is InterruptedException) Thread.currentThread().interrupt()
    }

    private inline fun observe(action: () -> Unit) {
        try { action() } catch (problem: Throwable) { fault(problem) }
    }

    // Both the Android main bridge and Compose's own idle/screenshot machinery have a caller-side
    // deadline. An inconclusive bridge permanently forbids release of dependencies.
    @Volatile private var bridgeUncertain = false
    private fun <T> bridge(ui: Boolean, action: () -> T): T {
        remaining()
        val task = FutureTask<T> { remaining(); action().also { remaining() } }
        if (ui) check(main.post(task)) else observations.execute(task)
        try {
            val value = task.get(remaining(), TimeUnit.MILLISECONDS)
            remaining()
            return value
        } catch (problem: Throwable) {
            if (!task.isDone) {
                bridgeUncertain = true
                task.cancel(false)
            }
            throw if (problem is ExecutionException) problem.cause ?: problem else problem
        }
    }

    private fun <T> onMain(action: () -> T): T = bridge(true, action)
    private fun <T> ui(action: () -> T): T { active(); return bridge(false, action).also { active() } }

    // Only fixed labels, counts, flags and stage names. Never stringify a matcher, input or node.
    private inner class Sample(private val label: String, names: Array<out String>) {
        private val terms = names.associateWith { "unsampled" }.toMutableMap().also { it["match"] = "unsampled" }

        init { publish() }

        private fun publish() {
            waiting = label + " " + terms.entries.joinToString(" ") { it.key + "=" + it.value }
        }

        fun put(name: String, value: String) {
            terms[name] = value
            publish()
        }

        fun result(value: Boolean): Boolean {
            put("match", value.toString())
            return value
        }

        // Publish the result from inside the bridge, before its own exit deadline check.
        fun node(m: SemanticsMatcher, term: String, checkNode: (SemanticsNode?) -> Boolean): Boolean = ui {
            val found = compose.onAllNodes(m).fetchSemanticsNodes()
            put(term, found.size.toString())
            check(found.size <= 1) { "Duplicate $term" }
            checkNode(found.singleOrNull())
        }

        fun has(m: SemanticsMatcher, present: Boolean) = node(m, "count") { result((it != null) == present) }
    }

    private fun await(label: String, vararg terms: String, test: Sample.() -> Boolean) {
        val outer = waiting
        var sample = Sample(label, terms)
        while (true) {
            active()
            val done = sample.result(sample.test())
            active()
            if (done) { waiting = outer; return }
            Thread.sleep(minOf(48L, remaining()))
            active() // Keep the last complete sample if no time remains for a new one.
            sample = Sample(label, terms)
        }
    }

    // A frame callback may repeat its timestamp. No repeated interaction and no new timeout.
    private fun frame(before: Long, duplicates: Int, outer: String): Long {
        val done = CountDownLatch(1)
        var stamp = -1L
        val prefix = "$outer frame previous=$before duplicates=$duplicates"
        waiting = "$prefix callback=unsampled"
        onMain { Choreographer.getInstance().postFrameCallback { time -> stamp = time; done.countDown() } }
        val delivered = done.await(remaining(), TimeUnit.MILLISECONDS)
        val seen = if (delivered) stamp else -1L
        waiting = if (delivered) "$prefix callback=true time=$seen progress=${seen > before}"
            else "$prefix callback=false time=unsampled progress=unsampled"
        active()
        check(delivered && seen > 0L) { "Frame missing" }
        check(seen >= before) { "Frame regressed" }
        return seen
    }

    private fun stable() {
        val outer = waiting
        val before = frame(-1L, 0, outer)
        var duplicates = 0
        while (frame(before, duplicates, outer) == before) {
            duplicates++
            Thread.sleep(minOf(8L, remaining()))
            active()
        }
        waiting = "$outer frames=true duplicates=$duplicates idle=unsampled"
        ui {
            compose.waitForIdle()
            waiting = "$outer frames=true duplicates=$duplicates idle=true"
        }
        active()
        waiting = outer
    }

    private inner class Mount(val receiver: Boolean) {
        val pickers = RegularDngPickers()
        val restore = CopyOnWriteArrayList<String>()
        val owner = SupervisorJob()
        val failures = CoroutineExceptionHandler { _, error -> fault(error) }
        val scope = CoroutineScope(AndroidUiDispatcher.Main + owner + failures)
        val recomposer = Recomposer(scope.coroutineContext)
        lateinit var loop: Job
        lateinit var view: ComposeView
        @Volatile var entered = false
        @Volatile var disposed = false

        fun attach() {
            check(Looper.myLooper() == Looper.getMainLooper())
            loop = scope.launch { recomposer.runRecomposeAndApplyChanges() }
            view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                DisposableEffect(Unit) {
                    check(!entered)
                    entered = true
                    onDispose { disposed = true }
                }
                CompositionLocalProvider(LocalContext provides state, LocalActivityResultRegistryOwner provides pickers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true,
                            onNativeRestoreStage = { restore.add(it) },
                            onNativeExportStage = ::exportStage)
                    }
                }
            }
            activity.setContentView(view)
        }

        private fun writerGuard() {
            active()
            check(receiver && live === this) { "Wrong writer owner" }
            check(entered && !disposed) { "Unmounted writer" }
            check(!teardownStarted) { "Writer shutting down" }
            check(owner.isActive && loop.isActive) { "Writer jobs inactive" }
            check(!caller.isInterrupted) { "Caller interrupted" }
            // The final drain cannot extend the admission period for opening a destination.
            check(now() < started + 420_000L) { "Writer outside action" }
        }

        private fun exportStage(label: String) {
            // The controller invokes its failure callback from inside its handled catch.
            // Never throw back into that catch or let this follow-up replace the original fault.
            if (label.startsWith("Writer failed:")) {
                if (first.get() == null) {
                    val reason = if (label == "Writer failed: out of memory") "memory" else "writer"
                    fault(AssertionError("Failed $reason after ${events.size} stages"))
                }
                return
            }
            val afterCopy = label == stages[6] || label == stages[7]
            if (afterCopy) writing = if (label == stages[6]) "closed" else "acknowledged"
            try {
                val index = events.size
                check(index < stages.size && stages[index] == label) { "Unexpected export stage $index" }
                writerGuard()
                if (index == 5) {
                    state.checkRequest("PREPARING", files.output)
                    state.checkStage()
                }
                if (index == 6) state.checkRequest("COPYING", files.output)
                mark("WRITER_$index")
                events.add(label)
                writerGuard()
                if (index == 5) writing = "copyPossible"
            } catch (problem: Throwable) {
                fault(problem)
                // Before open, fail synchronously through the controller's existing Exception path.
                // After close, permit its acknowledgment and retain the entire uncertain set.
                if (!afterCopy) throw java.io.IOException("Generated export admission failed")
            }
        }

        fun cleanPicker() {
            check(!pickers.inputReady && !pickers.destinationReady && !pickers.bracketReady &&
                !pickers.packageDestinationReady && !pickers.packageOriginalsReady)
            check(pickers.ordinaryLaunches == 0)
            check(pickers.dngLaunches == 0)
            check(pickers.tiffLaunches == 0)
            check(pickers.destinationLaunches == if (receiver && events.isNotEmpty()) 1 else 0)
        }

        @Volatile var teardownStarted = false
            private set
        private fun finishJob(label: String, job: Job, interval: Long) {
            waiting = "$label joined=unsampled"
            while (true) {
                val finished = job.isCompleted
                waiting = "$label joined=$finished"
                remaining()
                if (finished) return
                Thread.sleep(minOf(interval, remaining()))
            }
        }

        fun dispose() {
            check(!teardownStarted)
            teardownStarted = true
            onMain {
                try {
                    if (::view.isInitialized) {
                        view.disposeComposition()
                        activity.setContentView(View(activity))
                    }
                } finally {
                    recomposer.cancel()
                    owner.cancel()
                }
            }
            val who = if (receiver) "receiver" else "producer"
            finishJob(who, owner, 24L)
            check(::loop.isInitialized && loop.isCompleted)
            check(entered && disposed)
            onMain { check(!view.isAttachedToWindow) }
            val leases = SupervisorJob()
            var clear = false
            val probe = CoroutineScope(leases + kotlinx.coroutines.Dispatchers.IO + failures).launch {
                state.drained()
                clear = true
            }
            try {
                finishJob("$who lease", probe, 20L)
                val canceled = probe.isCancelled
                waiting = "$who lease clear=$clear canceled=$canceled"
                remaining()
                check(clear && !canceled)
                waiting = "none"
            } finally { leases.cancel() }
            remaining()
        }
    }

    private fun nodes(m: SemanticsMatcher) = ui { compose.onAllNodes(m).fetchSemanticsNodes() }
    private fun find(m: SemanticsMatcher): SemanticsNode? =
        nodes(m).also { check(it.size <= 1) }.singleOrNull()
    private fun one(m: SemanticsMatcher) = requireNotNull(find(m))
    private fun enabled(n: SemanticsNode) = !n.config.contains(SemanticsProperties.Disabled)
    private fun full(n: SemanticsNode) = Rect(n.positionInRoot.x, n.positionInRoot.y,
        n.positionInRoot.x + n.size.width, n.positionInRoot.y + n.size.height)
    private fun displayed(n: SemanticsNode): Boolean {
        val rect = full(n)
        val clip = n.boundsInRoot
        return rect.width > 0 && rect.height > 0 && clip.width > 0 && clip.height > 0 &&
            abs(clip.left - rect.left) < 1f && abs(clip.top - rect.top) < 1f &&
            abs(clip.right - rect.right) < 1f && abs(clip.bottom - rect.bottom) < 1f
    }

    private fun visible(label: String, m: SemanticsMatcher, required: Boolean = true): SemanticsNode {
        var id = -1
        await("control $label", "count", "enabled") {
            node(m, "count") { n ->
                if (n == null) result(false) else {
                    val usable = if (required) enabled(n) else true
                    if (required) put("enabled", usable.toString())
                    if (usable) id = n.id
                    result(usable)
                }
            }
        }
        for (step in 0..32) {
            stable()
            val target = one(m)
            check(target.id == id && (!required || enabled(target)))
            if (displayed(target)) {
                ui { compose.onNode(m).assertIsDisplayed() }
                return target
            }
            val rect = full(target)
            val candidates = generateSequence(target.parent) { it.parent }.mapNotNull { ancestor ->
                val area = ancestor.boundsInRoot
                val config = ancestor.config
                val action = config.getOrNull(SemanticsActions.ScrollBy)?.action ?: return@mapNotNull null
                fun amount(low: Float, high: Float, from: Float, to: Float): Float {
                    if (from >= to) return 0f
                    return when {
                        low < from - .5f -> low - from - 2f
                        high > to + .5f -> high - to + 2f
                        else -> 0f
                    }.coerceIn((from - to) * .75f, (to - from) * .75f)
                }
                val dx = if (config.contains(SemanticsProperties.HorizontalScrollAxisRange))
                    amount(rect.left, rect.right, area.left, area.right) else 0f
                val dy = if (config.contains(SemanticsProperties.VerticalScrollAxisRange))
                    amount(rect.top, rect.bottom, area.top, area.bottom) else 0f
                if ((dx == 0f) == (dy == 0f)) return@mapNotNull null
                Triple(action, dx, dy)
            }
            val (move, dx, dy) = requireNotNull(candidates.firstOrNull())
            check(step < 32)
            onMain { active(); check(move(dx, dy)) }
            stable()
            val moved = one(m)
            check(moved.id == id && (!required || enabled(moved)))
            val next = full(moved)
            check((rect.left - next.left) * dx + (rect.top - next.top) * dy > 0f)
        }
        error("Control did not become fully visible")
    }

    // Files.admit consumes EXPORT exactly once. Keep the same headroom gate at the
    // command touch too, then consume the full admission beside the destination result.
    private fun exportHeadroom() {
        val unit = 1_048_576L
        val runtime = Runtime.getRuntime()
        val used = runtime.totalMemory() - runtime.freeMemory()
        check(used >= 0L && runtime.maxMemory() - used >= 72L * unit)
        val app = state.applicationContext ?: activity
        val output = app.filesDir
        val device = android.system.Os.lstat(output.canonicalPath).st_dev
        val caches = listOf(state.cacheDir, app.cacheDir).map { it.canonicalFile }.distinct()
        var shared = false
        for (cache in caches) {
            if (android.system.Os.lstat(cache.path).st_dev == device) shared = true
            else check(android.os.StatFs(cache.path).availableBytes >= 96L * unit)
        }
        check(android.os.StatFs(output.path).availableBytes >= (if (shared) 184L else 96L) * unit)
    }

    private fun tap(label: String, m: SemanticsMatcher, admit: String? = null) {
        val prior = visible(label, m)
        stable()
        val target = one(m)
        check(target.id == prior.id && enabled(target) && displayed(target) && full(target) == full(prior))
        if (admit == "EXPORT") files.preserve(::active) else if (admit != null) files.admit(admit)
        ui {
            val button = compose.onNode(m).assertIsDisplayed().assertIsEnabled()
            val fresh = button.fetchSemanticsNode()
            check(fresh.id == target.id && displayed(fresh) && full(fresh) == full(target))
            active()
            button.performTouchInput {
                if (admit == "EXPORT") exportHeadroom()
                active()
                click(center)
            }
        }
        stable()
    }

    private fun option(id: String, admission: String? = null) {
        tap("options", options)
        val command = hasTestTag("workspace-command-$id")
        tap("command $id", command, admission)
        await("menu dismissal $id", "count") { has(command, false) }
    }

    private fun mount(receiver: Boolean): Mount {
        check(live == null && !bridgeUncertain)
        val route = onMain { Mount(receiver) }
        live = route
        onMain { active(); route.attach() }
        val expected = if (receiver)
            listOf("Store recovery started", "Store recovered", "Editor marked ready") else emptyList()
        val who = if (receiver) "receiver" else "producer"
        await("$who blank", "entered", "restored", "disposed", "options", "enabled") {
            val restore = route.restore.toList()
            val disposed = route.disposed
            val entered = route.entered
            put("entered", entered.toString())
            put("restored", "${restore.size}/${expected.size}")
            put("disposed", disposed.toString())
            check(expected.take(restore.size) == restore && !disposed)
            if (!entered || restore != expected) result(false) else node(options, "options") { control ->
                val ready = control?.let(::enabled)
                if (ready != null) put("enabled", ready.toString())
                result(ready == true)
            }
        }
        stable()
        check(route.restore.toList() == expected && find(canvas) == null && find(back) == null &&
            find(completion) == null && nodes(isDialog()).isEmpty())
        onMain { route.cleanPicker() }
        if (receiver) state.observe(7)
        return route
    }

    private fun close(route: Mount, step: Int) {
        tap("close $step", back)
        await("empty active $step", "closed", "image", "back") {
            val ready = state.ready(step)
            put("closed", "$ready ${state.status}")
            val noImage = node(canvas, "image") { it == null }
            node(back, "back") { result(ready && noImage && it == null) }
        }
        state.observe(step)
        files.preserve(::active)
        onMain { route.cleanPicker() }
        check(live === route && !route.disposed)
        route.dispose()
        live = null
        active()
        state.observe(step)
        files.preserve(::active)
        if (route.receiver) receiverJoined = true else producerJoined = true
        mark(if (route.receiver) "RECEIVER_JOINED" else "PRODUCER_JOINED")
        active()
    }

    private fun checkpoint(step: Int, canUndo: Boolean, canRedo: Boolean) {
        await("catalog $step", "ready") {
            val ready = state.ready(step)
            put("ready", "$ready ${state.status}")
            result(ready)
        }
        state.observe(step)
        await("editor $step", "options", "enabled", "image") {
            val ready = node(options, "options") { control ->
                val ok = control?.let(::enabled)
                if (ok != null) put("enabled", ok.toString())
                ok == true
            }
            node(canvas, "image") { result(ready && it != null) }
        }
        stable()
        check(enabled(one(undo)) == canUndo && enabled(one(redo)) == canRedo)
        state.observe(step)
        active()
    }

    private enum class Proxy { BASE, EXPOSED, CALIBRATED }

    private fun view(hidden: Boolean): SemanticsNode {
        val image = one(canvas)
        check(displayed(image))
        val label = if (hidden) "Editing controls hidden" else "Editing controls shown"
        check(image.config[SemanticsProperties.StateDescription] == label)
        val viewport = image.config[RegularCanvasViewportKey]
        check(viewport.tool == "LOOKS" && viewport.zoom == 1f)
        check(viewport.panX == 0f && viewport.panY == 0f)
        check(viewport.precisionControl == null)
        check((find(options) == null) == hidden && nodes(isDialog()).isEmpty())
        return image
    }

    // Independent proxy bands. Select screen centers with bilinear support entirely in each
    // frozen band, including at the outer black edge. Never invoke another render.
    private fun readProxy(): Proxy {
        val before = view(true)
        val bitmap = ui { compose.onNode(canvas).captureToImage().asAndroidBitmap() }
        try {
            val after = view(true)
            check(before.id == after.id && full(before) == full(after))
            check(bitmap.width == before.size.width && bitmap.height == before.size.height)
            check(bitmap.colorSpace?.isSrgb == true)
            val scale = minOf(bitmap.width / 1400.0, bitmap.height / 933.0)
            val width = (1400 * scale).roundToInt()
            val height = (933 * scale).roundToInt()
            fun site(total: Int, fitted: Int, span: Int, low: Int, high: Int): Int {
                val centered = ((total - fitted) * .5).roundToInt()
                val at = centered + (((low + high + 1) * .5 * fitted / span) - .5).roundToInt()
                val proxy = (at - centered + .5) * span / fitted - .5
                check(at in centered until centered + fitted) { "Outside image" }
                check(proxy >= low && proxy <= high) { "Outside proxy support" }
                return at
            }
            val y = site(bitmap.height, height, 933, 463, 469)
            fun sample(low: Int, high: Int): List<Int> {
                val pixel = bitmap.getPixel(site(bitmap.width, width, 1400, low, high), y)
                check(pixel ushr 24 == 255)
                return listOf((pixel ushr 16) and 255, (pixel ushr 8) and 255, pixel and 255)
            }
            val edge = sample(0, 3)
            val inside = sample(4, 9)
            val lit = sample(69, 75)
            fun near(channel: Int, low: Int, high: Int) = channel in (low - 3)..(high + 3)
            fun band(values: List<Int>, low: Int, high: Int) = values.all { near(it, low, high) }
            return when {
                band(edge, 0, 0) && band(inside, 166, 179) && near(lit[0], 175, 188) &&
                    near(lit[1], 173, 190) && near(lit[2], 173, 187) -> Proxy.CALIBRATED
                near(edge[0], 166, 177) && near(edge[1], 165, 181) && near(edge[2], 165, 179) &&
                    band(inside, 166, 181) && near(lit[0], 174, 189) && near(lit[1], 173, 189) &&
                    near(lit[2], 174, 188) -> Proxy.EXPOSED
                near(edge[0], 142, 152) && near(edge[1], 141, 154) && near(edge[2], 141, 153) &&
                    band(inside, 141, 155) && near(lit[0], 148, 161) && near(lit[1], 148, 162) &&
                    near(lit[2], 148, 161) -> Proxy.BASE
                else -> error("Inconsistent visible proxy")
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun preview(step: Int, goal: Proxy, prior: Proxy?) {
        view(false)
        tap("hide $step", canvas)
        await("hidden $step", "count") { has(options, false) }
        stable()
        await("settled proxy $step expected=$goal", "actual") {
            val sample = readProxy()
            put("actual", sample.name)
            val settled = result(sample == goal)
            check(settled || sample == prior)
            if (!settled) { Thread.sleep(minOf(450L, remaining())); stable() }
            settled
        }
        stable()
        check(readProxy() == goal)
        state.observe(step)
        tap("show $step", canvas)
        await("shown $step", "count") { has(options, true) }
        view(false)
        state.observe(step)
        active()
    }

    private fun journey() {
        mark("PREPARE")
        activity = ui { compose.activity }
        state = GeneratedLifetimeState(activity) { files.input }
        files = GeneratedLifetimeFiles(state)
        files.prepare(::active)

        val producer = mount(false)
        mark("OPEN")
        option("open_canon_500d_raw")
        await("RAW picker") { producer.pickers.inputReady }
        files.admit("OPEN")
        onMain { active(); producer.pickers.deliverInput(files.input, RegularFixtureInput.CR2) }
        checkpoint(1, false, false)
        preview(1, Proxy.BASE, null)

        mark("EXPOSURE")
        val control = visible("exposure slider", exposure)
        check(control.config[SemanticsProperties.ProgressBarRangeInfo].current == 0f)
        ui {
            val slider = compose.onNode(exposure).assertIsDisplayed().assertIsEnabled()
            check(slider.fetchSemanticsNode().id == control.id)
            slider.performSemanticsAction(SemanticsActions.SetProgress) { adjust ->
                active()
                check(adjust(.5f))
            }
        }
        checkpoint(2, true, false)
        check(one(exposure).config[SemanticsProperties.ProgressBarRangeInfo].current == .5f)
        visible("exposure value", hasText("+0.50"), false)
        preview(2, Proxy.EXPOSED, Proxy.BASE)

        mark("APPLY")
        val lens = hasText("Lens calibration")
        tap("lens panel open", lens)
        tap("profile picker", hasText("Open calibration…"))
        await("profile picker") { producer.pickers.inputReady }
        onMain { active(); producer.pickers.deliverInput(files.profile, RegularFixtureInput.LENS_CALIBRATION) }
        visible("apply title", hasText("Apply lens calibration?") and dialog, false)
        tap("apply profile", hasText("Apply calibration") and dialog, "APPLY")
        checkpoint(3, true, false)
        visible("profile active", marker and hasText("Calibration active · 4752 × 3168"), false)
        tap("lens panel close", lens)
        await("lens panel closed", "count") { has(marker, false) }
        preview(3, Proxy.CALIBRATED, Proxy.EXPOSED)

        mark("UNDO")
        tap("undo", undo)
        checkpoint(4, true, true)
        preview(4, Proxy.EXPOSED, Proxy.CALIBRATED)
        mark("REDO")
        tap("redo", redo, "REDO")
        checkpoint(5, true, false)
        preview(5, Proxy.CALIBRATED, Proxy.EXPOSED)

        mark("SAVE")
        option("save")
        visible("save title", hasText("Save editable project") and dialog, false)
        val field = hasSetTextAction() and dialog
        val name = visible("save field", field)
        check(name.config[SemanticsProperties.EditableText].text.isEmpty())
        ui { compose.onNode(field).assertIsEnabled().performTextReplacement(state.title) }
        stable()
        val edited = one(field)
        check(edited.id == name.id && edited.config[SemanticsProperties.EditableText].text == state.title)
        tap("save", hasText("Save") and dialog, "SAVE")
        await("Save receipt", "count") { has(hasText("Project saved on your phone"), true) }
        checkpoint(6, true, false)
        check(nodes(isDialog()).isEmpty())
        mark("SAVED")
        close(producer, 7)

        val receiver = mount(true)
        check(producerJoined && producer !== receiver && producer.view !== receiver.view &&
            producer.pickers !== receiver.pickers && producer.owner !== receiver.owner)
        mark("REOPEN")
        option("open_project")
        tap("select project", hasText(state.title) and dialog)
        state.observe(7)
        tap("confirm project", hasText("Open project") and dialog, "REOPEN")
        checkpoint(8, true, false)
        preview(8, Proxy.CALIBRATED, null)
        check(find(completion) == null && events.isEmpty())

        mark("EXPORT")
        option("export", "EXPORT")
        await("output picker") { receiver.pickers.destinationReady }
        check(receiver.pickers.destinationLaunches == 1 && events.isEmpty())
        state.checkRequest("PICKING")
        onMain {
            active()
            check(live === receiver && !receiver.disposed)
            check(receiver.pickers.destinationReady)
            check(receiver.pickers.destinationLaunches == 1 && events.isEmpty())
            files.admit("EXPORT")
            active()
            writing = "destinationSubmitted"
            receiver.pickers.deliverDestination(files.output)
        }
        await("write", "stages") {
            val count = events.size
            put("stages", "$count/${stages.size}")
            count == stages.size
        }
        check(events.toList() == stages)
        await("current completion", "count", "exact") {
            node(completion, "count") { receipt ->
                if (receipt == null) result(false) else {
                    val exact = receipt.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == saved
                    put("exact", exact.toString())
                    check(result(exact)) { "Wrong completion" }
                    true
                }
            }
        }
        ui { compose.onNode(completion and hasText(saved)).assertIsDisplayed() }
        state.delivered()
        mark("VERIFY")
        files.admit("VERIFY")
        files.verifyDelivered(::active)
        check(events.toList() == stages)
        state.delivered()
        close(receiver, 9)
        active()
    }

    private fun joined() {
        active()
        check(producerJoined && receiverJoined && live == null && !bridgeUncertain && events.toList() == stages)
        check(observations.isTerminated)
        active()
    }

    @Test(timeout = 460_000L)
    fun generatedCalibrationSurvivesNamedReopenAndProtectedDelivery() {
        caller = Thread.currentThread()
        started = now()
        cutoff = started + 420_000L
        var completed = false
        try {
            journey()
            active()
            completed = true
        } catch (error: Throwable) {
            fault(error)
        } finally {
            cutoff = minOf(cutoff, now()) + 30_000L
            // No teardown success can displace an earlier fault or authorize uncertain file deletion.
            val interrupted = Thread.interrupted()
            if (interrupted) fault(AssertionError("Interrupted before drain"))
            observe { mark("DRAIN") }
            observe { live?.takeUnless { it.teardownStarted }?.dispose() }
            observe {
                observations.shutdownNow()
                waiting = "observer joined=unsampled"
                val ended = observations.awaitTermination(remaining(), TimeUnit.MILLISECONDS)
                waiting = "observer joined=$ended"
                remaining()
                check(ended)
                waiting = "none"
            }
            if (completed && first.get() == null) observe {
                joined()
                state.retire(::joined)
                files.retire { joined(); state.released(); joined() }
                state.finish(::joined)
                joined()
                mark("RETIRED")
                joined()
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        first.get()?.let { throw it }
        check(completed)
        joined()
        mark("PASS")
        joined()
    }
}
