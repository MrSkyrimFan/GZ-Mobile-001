package com.greenezone.gzphotoeditor

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProDisplacement
import com.greenezone.gzphotoeditor.editor.ProDisplacementAxis
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProInsetBevel
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.ProInsetBevelDraftPanel
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectTarget
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsPanel
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class AndroidProDisplacementGuidanceTest {
    private val rule by lazy { createComposeRule() }
    private lateinit var trace: Observation
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    // One driver, one delegated public rule. A stalled delegate has no observed exit.
    @get:Rule
    val lifetime = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                val start = SystemClock.elapsedRealtime()
                check(started.compareAndSet(false, true)) { "Repeated rule entry" }
                trace = Observation(start + 90_000L, Thread.currentThread())
                try {
                    val body = object : Statement() {
                        override fun evaluate() {
                            trace.enterBody()
                            trace.step("method") { base.evaluate() }
                            trace.bodyReturned()
                        }
                    }
                    val delegate = trace.step("apply v2") { rule.apply(body, description) }
                    trace.enterRule()
                    delegate.evaluate()
                    trace.returned()
                } catch (t: Throwable) {
                    trace.record(t)
                }
                trace.finish()
            }
        }
    }

    // Hold the monitor only for the record, never across a Compose call.
    private class Observation(private val end: Long, private val driver: Thread) {
        private var first: Throwable? = null
        private var atFailure = ""
        private var drainEnd = end + 15_000L
        private val flagged = mutableSetOf<Thread>()
        private var interruptionSeen = false
        private var restore = false
        private var entered = false
        private var completed = false
        private var mounted: Any? = null
        private var disposed = false
        private var returned = false
        private var ruleEntry = false
        private var serial = 0
        private val open = mutableListOf<String>()
        private var attempt = "none"
        private var last = "none"
        private var command = "none"
        private var previous = "none"
        private var ui = "none"
        private var callback = "none"
        private var transfer = "none"
        private var thrownAt = "none"

        private fun snapshot() =
            "command=$command previous=$previous last=$last attempt=$attempt open=$open thrownAt=$thrownAt " +
                "ui=$ui callback=$callback transfer=$transfer body=$entered/$completed " +
                "mounted=${mounted != null} disposed=$disposed v2Entry=$ruleEntry v2Return=$returned"

        // A Main interruption can reach the driver as the same object. Restore only
        // a signal first seen on the driver or a separately observed driver flag.
        private val signals = mutableListOf<InterruptedException>()

        @Synchronized
        fun record(t: Throwable): Throwable {
            val observer = Thread.currentThread()
            val freshSignal = retain(t, observer)
            flags("Fault handoff", observer, freshSignal)
            return first!!
        }

        private fun retain(t: Throwable, observer: Thread): Boolean {
            val original = first
            if (original == null) {
                first = t
                val now = SystemClock.elapsedRealtime()
                drainEnd = minOf(now, end) + 15_000L
                atFailure = "at=$now end=$end " + snapshot()
            } else if (t !== original && original.suppressed.none { it === t }) {
                original.addSuppressed(t)
            }
            if (t !is InterruptedException || signals.any { it === t }) return false
            signals += t
            interruptionSeen = true
            if (observer === driver) restore = true
            return true
        }

        private fun flags(where: String, thread: Thread, freshSignal: Boolean) {
            if (thread.isInterrupted && flagged.add(thread)) {
                if (thread === driver) restore = true
                if (!freshSignal) retain(InterruptedException(where), thread)
            }
            if (thread !== driver && driver.isInterrupted && flagged.add(driver)) {
                retain(InterruptedException("$where driver interrupted"), driver)
            }
        }

        private fun boundary(where: String) {
            flags(where, Thread.currentThread(), false)
            val now = SystemClock.elapsedRealtime()
            if (first == null && now >= end) record(AssertionError("$where at $now, end=$end"))
        }

        @Synchronized
        private fun checkpoint(where: String) {
            boundary(where)
            first?.let { throw it }
        }

        @Synchronized
        fun enterRule() {
            checkpoint("enter v2")
            ruleEntry = true
        }

        @Synchronized
        fun enterBody() {
            checkpoint("body entry")
            if (!ruleEntry || entered) throw record(AssertionError("Unexpected body entry"))
            entered = true
        }

        @Synchronized
        fun bodyReturned() {
            checkpoint("body return")
            if (mounted == null || disposed) throw record(AssertionError("Body lost its owner"))
            completed = true
        }

        @Synchronized
        fun attach(ticket: Any) {
            boundary("owner entry")
            if (mounted != null || !entered || completed) record(AssertionError("Unexpected owner entry"))
            else mounted = ticket
        }

        @Synchronized
        fun dispose(ticket: Any) {
            boundary("owner disposal")
            if (mounted !== ticket || disposed || returned) record(AssertionError("Wrong or repeated disposal"))
            else {
                if (!completed && first == null) record(AssertionError("Early disposal"))
                disposed = true
            }
        }

        @Synchronized
        fun returned() {
            returned = true
            boundary("v2 return")
            if (!disposed && first == null) record(AssertionError("v2 returned without disposal"))
        }

        @Synchronized
        fun finish() {
            if (!returned) record(AssertionError("Missing normal v2 return"))
            if (!completed) record(AssertionError("Missing method completion"))
            if (!disposed || mounted == null) record(AssertionError("Missing matching disposal"))
            if (open.isNotEmpty()) record(AssertionError("Incomplete step"))
            boundary("final handback")
            val fault = first ?: return
            val now = SystemClock.elapsedRealtime()
            // No recovery work or retries. Only the original driver can report how its drain ended.
            if (now >= drainEnd) record(AssertionError("Failure drain overrun at $now, end=$drainEnd"))
            fault.addSuppressed(AssertionError("First $atFailure. Final at=$now interrupt=$interruptionSeen " + snapshot()))
            if (restore) Thread.currentThread().interrupt()
            throw fault
        }

        private fun mark(site: String, value: String) {
            when (site.substringBefore(' ')) {
                "invoke" -> ui = value
                "callback" -> callback = value
                "transfer" -> transfer = value
            }
        }

        @Synchronized
        private fun thrown(id: String, t: Throwable): Throwable {
            if (thrownAt == "none") thrownAt = id
            return record(t)
        }

        fun <T> step(site: String, action: () -> T): T {
            val id = synchronized(this) {
                val key = "${++serial} $site"
                attempt = "$key withheld"
                checkpoint(attempt)
                if (disposed || completed) throw record(AssertionError("Retired at $key"))
                if (site.startsWith("invoke ") && ui != "none") {
                    throw record(AssertionError("Repeated invocation at $key"))
                }
                if (site.startsWith("callback ")) {
                    val invocation = when (site) {
                        "callback apply", "callback select" -> " invoke click"
                        else -> " invoke progress"
                    }
                    if (callback != "none" || open.lastOrNull()?.endsWith(invocation) != true) {
                        throw record(AssertionError("Unexpected callback at $key"))
                    }
                }
                checkpoint(attempt)
                open.add(key)
                attempt = "$key entered"
                mark(site, attempt)
                key
            }
            try {
                val result = action()
                synchronized(this) {
                    val value = if (result is Boolean) "=$result" else ""
                    attempt = "$id returned$value"
                    mark(site, attempt)
                    checkpoint(attempt)
                    check(open.last() == id) { "Pending nested call at $id" }
                    open.removeAt(open.lastIndex)
                    last = attempt
                }
                return result
            } catch (t: ComposeTimeoutException) {
                throw thrown(id, t)
            } catch (t: Throwable) {
                throw thrown(id, t)
            }
        }

        fun command(label: String, body: () -> Unit) {
            synchronized(this) {
                command = label
                ui = "none"
                callback = "none"
                transfer = "none"
            }
            step(label) {
                synchronized(this) { check(mounted != null) { "Missing owner for $label" } }
                body()
            }
            synchronized(this) { previous = label }
        }
    }

    private fun <T> sample(label: String, action: () -> T): T =
        trace.step("$label caller") {
            rule.runOnIdle { trace.step("$label Main", action) }
        }

    private val owner by lazy { ProEffectOwner(ProEffectScope.LAYER_CONTENT, id(1)) }
    private val target by lazy { ProOrderedEffectsTarget(id(2), 9L, owner, 17L, 5L) }

    @Test
    fun displacementGuidanceFollowsReadyDraftAndSelectedInstance() {
        val source = ProMaskSourceRef("a".repeat(64), 42L, ProPixelSize(128, 128))
        val horizontal = ProEffectInstance(id(15), ProPixelEffect.NONE, amount = .25f,
            displacement = ProDisplacement(id(21), source, ProDisplacementAxis.HORIZONTAL))
        val vertical = ProEffectInstance(id(16), ProPixelEffect.NONE, amount = .25f,
            displacement = ProDisplacement(id(22), source, ProDisplacementAxis.VERTICAL))
        val bevel = ProEffectInstance(id(17), ProPixelEffect.NONE, amount = 1f,
            insetBevel = ProInsetBevel(id(22), source))
        val other = target.copy(owner = owner.copy(id = id(3)))
        val right = "Brighter areas in the photo before effects sample farther right. The layer keeps its original alpha."
        val down = "Brighter areas in the photo before effects sample farther down. The layer keeps its original alpha."
        val edges = "Light and shadow follow the photo's transparency edges."
        var layer by mutableStateOf(target)
        var stack by mutableStateOf(ProEffectStack(owner))
        var draft by mutableStateOf<ProEffectInstance?>(horizontal)
        var selected by mutableStateOf<String?>(null)

        val selections = mutableListOf<ProOrderedEffectTarget>()
        var requested: ProOrderedEffectTarget? = null

        // Only the panel is under test. Supply a ready draft and keep its accepted instance in memory.
        trace.step("setContent") {
            rule.setContent {
                DisposableEffect(Unit) {
                    val ticket = Any()
                    trace.attach(ticket)
                    onDispose { trace.dispose(ticket) }
                }
                Host {
                    val edit = draft
                    if (edit != null) {
                        ProInsetBevelDraftPanel(
                            "Photo", edit, ready = true, working = false, error = null,
                            onWidth = {
                                trace.step("callback draft width") {
                                    assertTrue(draft === edit)
                                    draft = edit.copy(amount = it)
                                }
                            }, onStrength = {},
                            onApply = {
                                trace.step("callback apply") {
                                    assertTrue(draft === edit)
                                    assertEquals(layer.owner, stack.owner)
                                    stack = checkNotNull(stack.append(edit))
                                    selected = edit.id
                                    draft = null
                                }
                            },
                            onCancel = { error("Unexpected cancel") }, displacementAxis = edit.displacement?.axis
                        )
                    } else {
                        ProOrderedEffectsPanel(
                            layer, "Photo", stack, selected, true, true, null,
                            onAdd = { _, _ -> }, onEnabled = { _, _ -> },
                            onSelect = { effect ->
                                trace.step("callback select") {
                                    assertEquals(checkNotNull(requested), effect)
                                    assertEquals(layer, effect.layer)
                                    assertEquals(stack.owner, effect.layer.owner)
                                    assertTrue(stack.effects.any { it.id == effect.effectId })
                                    requested = null
                                    selections += effect
                                    selected = effect.effectId
                                }
                            },
                            onAmount = { effect, amount ->
                                trace.step("callback amount") {
                                    assertEquals(ProOrderedEffectTarget(target, horizontal.id), effect)
                                    stack = checkNotNull(stack.replace(horizontal.copy(amount = amount)))
                                }
                            },
                            onMoveBefore = { _, _ -> }, onRemove = {}
                        )
                    }
                }
            }
        }

        fun full(node: SemanticsNode) {
            assertTrue("Missing root", node.root != null)
            assertTrue("No width", node.size.width > 0)
            assertTrue("No height", node.size.height > 0)
            for (bounds in listOf(node.boundsInRoot, node.boundsInWindow)) {
                assertEquals("Horizontal crop", node.size.width.toFloat(), bounds.width, 0f)
                assertEquals("Vertical crop", node.size.height.toFloat(), bounds.height, 0f)
            }
        }
        fun reveal(control: SemanticsNodeInteraction): SemanticsNode {
            val first = trace.step("find receiver") { control.fetchSemanticsNode() }
            val root = sample("capture root") { checkNotNull(first.root) }
            val visible = trace.step("transfer reveal") { control.performScrollTo() }
            trace.step("receiver displayed") { visible.assertIsDisplayed() }
            trace.step("receiver enabled") { visible.assertIsEnabled() }
            val landed = trace.step("landed receiver") { visible.fetchSemanticsNode() }
            sample("verify receiver") {
                assertTrue("Changed root", root === landed.root)
                assertEquals(first.id, landed.id)
                assertTrue("Changed receiver", first.layoutInfo === landed.layoutInfo)
                full(landed)
            }
            return landed
        }
        // Exercise the public Compose actions. No pointer routing is inferred.
        fun click(button: SemanticsNodeInteraction, before: (SemanticsNode) -> Unit) {
            val node = reveal(trace.step("has click") { button.assertHasClickAction() })
            trace.step("transfer click") {
                button.performSemanticsAction(SemanticsActions.OnClick) { invoke ->
                    trace.step("click Main") {
                        assertTrue("Click replaced", node.config[SemanticsActions.OnClick].action === invoke)
                        full(node)
                        before(node)
                        val accepted = trace.step("invoke click") { invoke() }
                        assertTrue("Click refused", accepted)
                    }
                }
            }
        }
        fun change(tag: String, from: Int, to: Int) {
            val slider = control(tag)
            val node = reveal(slider)
            trace.step("transfer progress") {
                slider.performSemanticsAction(SemanticsActions.SetProgress) { set ->
                    trace.step("progress Main") {
                        assertTrue("Slider replaced", node.config[SemanticsActions.SetProgress].action === set)
                        full(node)
                        assertEquals(ProgressBarRangeInfo(from / 16f, 0f..1f, 15),
                            node.config[SemanticsProperties.ProgressBarRangeInfo])
                        val accepted = trace.step("invoke progress") { set(to / 16f) }
                        assertTrue("Distance refused", accepted)
                    }
                }
            }
        }
        fun distance(tag: String, pixels: Int) {
            trace.step("Distance text") { control("$tag-value").assertTextEquals("Distance · $pixels photo px") }
            val slider = trace.step("Distance name") { control(tag).assertContentDescriptionEquals("Distance") }
            trace.step("Distance state") {
                slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "$pixels photo px"))
            }
            trace.step("Distance progress") {
                slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo(pixels / 16f, 0f..1f, 15)))
            }
            reveal(slider)
        }
        fun ready(axis: String, message: String, pixels: Int) {
            trace.step("title") { rule.onNodeWithText("$axis · Photo").assertExists() }
            trace.step("preview") { rule.onNodeWithTag("pro-displacement-status").assertTextEquals("Displacement preview ready.") }
            trace.step("apply enabled") { control("displacement-apply").assertIsEnabled() }
            distance("displacement-width", pixels)
            guidance("pro-displacement-panel", message)
        }
        fun active(item: ProEffectInstance, axis: String, message: String, pixels: Int) {
            trace.step("draft gone") { rule.onNodeWithTag("pro-displacement-panel").assertDoesNotExist() }
            trace.step("selected radio") { instance(item.id).assertIsSelected() }
            trace.step("selection title") { control("selected").assertTextEquals(axis) }
            distance("amount", pixels)
            guidance("pro-ordered-effects-panel", message)
        }
        fun applyDraft(tag: String, expectedLayer: ProOrderedEffectsTarget, item: ProEffectInstance) {
            click(control("$tag-apply")) {
                assertEquals(expectedLayer, layer)
                assertEquals(item, draft)
            }
        }

        trace.command("H4 draft") {
            ready("Displace horizontally", right, 4)
        }
        trace.command("apply H4") {
            applyDraft("displacement", target, horizontal)
        }
        trace.command("H4 selected") {
            active(horizontal, "Displace horizontally", right, 4)
        }
        trace.command("H4 to H5") {
            change("amount", 4, 5)
        }
        trace.command("H5 selected") {
            active(horizontal, "Displace horizontally", right, 5)
        }
        trace.command("H5 to H7") {
            change("amount", 5, 7)
        }
        trace.command("H7 selected") {
            active(horizontal, "Displace horizontally", right, 7)
        }
        trace.command("switch owner") {
            sample("store H7 and supply V4") {
                assertEquals(listOf(horizontal.copy(amount = 7f / 16f)), stack.effects)
                layer = other
                stack = ProEffectStack(other.owner)
                selected = null
                draft = vertical
            }
        }
        trace.command("V4 draft") {
            ready("Displace vertically", down, 4)
        }
        trace.command("V4 to V7") {
            change("displacement-width", 4, 7)
        }
        trace.command("V7 draft") {
            ready("Displace vertically", down, 7)
        }
        val seven = vertical.copy(amount = 7f / 16f)
        trace.command("apply V7") {
            applyDraft("displacement", other, seven)
        }
        trace.command("V7 applied") {
            active(seven, "Displace vertically", down, 7)
        }
        trace.command("stage bevel") {
            sample("confirm V7 and supply bevel") {
                assertEquals(listOf(seven), stack.effects)
                draft = bevel
            }
        }
        trace.command("bevel draft") {
            trace.step("bevel status") { rule.onNodeWithTag("pro-inset-bevel-status").assertTextEquals("Bevel preview ready.") }
            guidance("pro-inset-bevel-panel", edges)
            trace.step("draft Distance absent") { rule.onNodeWithContentDescription("Distance").assertDoesNotExist() }
            trace.step("draft bevel width") { control("bevel-width-value").assertTextEquals("Bevel width · 8.0% of the shorter edge") }
        }
        trace.command("apply bevel") {
            applyDraft("bevel", other, bevel)
        }
        val pair = sample("capture pair") {
            assertEquals(listOf(seven, bevel), stack.effects)
            stack
        }

        fun selectedBevel() {
            trace.step("bevel selected") { instance(bevel.id).assertIsSelected() }
            trace.step("vertical unselected") { instance(seven.id).assertIsNotSelected() }
            trace.step("bevel title") { control("selected").assertTextEquals("Inset bevel") }
            trace.step("bevel width") { control("amount-value").assertTextEquals("Bevel width · 8.0% of the shorter edge") }
            trace.step("bevel slider") { control("amount").assertContentDescriptionEquals("Bevel width") }
            trace.step("Distance absent") { rule.onNodeWithContentDescription("Distance").assertDoesNotExist() }
            guidance("pro-ordered-effects-panel", null)
        }
        fun choose(from: ProEffectInstance, to: ProEffectInstance) {
            val expected = ProOrderedEffectTarget(other, to.id)
            val prior = sample("prior selections") { selections.toList() }
            val order = trace.step("transfer reveal order") { control("order").performScrollTo() }
            trace.step("order visible") { order.assertIsDisplayed() }
            val fromButton = trace.step("current radio") { instance(from.id).assertIsSelected() }
            trace.step("current enabled") { fromButton.assertIsEnabled() }
            val button = trace.step("radio destination") { instance(to.id).assertIsNotSelected() }
            trace.step("radio owner") { button.assert(hasAnyAncestor(hasTestTag("pro-effects-order"))) }
            trace.step("radio role") {
                button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            }
            click(button) { landed ->
                assertEquals(false, landed.config[SemanticsProperties.Selected])
                assertEquals(other, layer)
                assertTrue("Changed stack", stack === pair)
                assertTrue("Unexpected draft", draft == null)
                assertTrue("Pending selection", requested == null)
                assertEquals(from.id, selected)
                requested = expected
            }
            sample("published selection") {
                assertEquals(prior + expected, selections)
                assertTrue("Missing selection", requested == null)
                assertTrue("Selection replaced stack", stack === pair)
                assertEquals(to.id, selected)
            }
            trace.step("chosen radio") { instance(to.id).assertIsSelected() }
            trace.step("old radio") { instance(from.id).assertIsNotSelected() }
        }
        trace.command("bevel applied") {
            selectedBevel()
        }
        trace.command("bevel to V7") {
            choose(bevel, seven)
        }
        trace.command("V7 reselected") {
            active(seven, "Displace vertically", down, 7)
        }
        trace.command("V7 to bevel") {
            choose(seven, bevel)
        }
        trace.command("bevel reselected") {
            selectedBevel()
        }
    }

    private fun guidance(panel: String, expected: String?) {
        val message = hasText("farther", substring = true) or
            hasText("Light and shadow follow", substring = true)
        val stray = SemanticsMatcher("guidance in a description") { node ->
            fun guidanceText(value: String) = value.contains("farther") || value.contains("Light and shadow follow")
            val config = node.config
            (SemanticsProperties.ContentDescription in config &&
                config[SemanticsProperties.ContentDescription].any(::guidanceText)) ||
                (SemanticsProperties.StateDescription in config &&
                    guidanceText(config[SemanticsProperties.StateDescription]))
        }
        for (unmerged in listOf(false, true)) {
            trace.step("message count unmerged=$unmerged") { rule.onAllNodes(message, useUnmergedTree = unmerged).assertCountEquals(if (expected == null) 0 else 1) }
            trace.step("description count unmerged=$unmerged") { rule.onAllNodes(stray, useUnmergedTree = unmerged).assertCountEquals(0) }
        }
        if (expected == null) return
        val scoped = message and hasAnyAncestor(hasTestTag(panel))
        trace.step("merged guidance") { rule.onNode(scoped).assertTextEquals(expected) }
        val text = trace.step("transfer reveal guidance") {
            rule.onNode(scoped, useUnmergedTree = true).performScrollTo()
        }
        trace.step("guidance displayed") { text.assertIsDisplayed() }
        trace.step("visible guidance") { text.assertTextEquals(expected) }
        val layouts = mutableListOf<TextLayoutResult>()
        trace.step("transfer layout") {
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                assertTrue("Layout refused", trace.step("invoke layout") { get(layouts) })
            }
        }
        val layout = trace.step("guidance layout") {
            assertEquals(1, layouts.size)
            val layout = layouts.single()
            assertEquals(expected, layout.layoutInput.text.text)
            assertEquals(false, layout.didOverflowWidth)
            assertEquals(false, layout.didOverflowHeight)
            assertEquals(expected.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) assertEquals(false, layout.isLineEllipsized(line))
            layout
        }
        // Check the exposed layout and visible bounds, without inferring the painted glyphs.
        val node = trace.step("guidance receiver") { text.fetchSemanticsNode() }
        sample("guidance bounds") {
            assertTrue("Unexpected spoken override", SemanticsProperties.ContentDescription !in node.config)
            assertTrue("Unexpected state override", SemanticsProperties.StateDescription !in node.config)
            assertEquals(layout.size, node.size)
            assertEquals(node.size.width.toFloat(), node.boundsInWindow.width, 0f)
            assertEquals(node.size.height.toFloat(), node.boundsInWindow.height, 0f)
        }
    }

    private fun control(tag: String) = rule.onNodeWithTag("pro-effects-$tag")
    private fun instance(id: String) = rule.onNodeWithTag("pro-effect-instance-$id")

    @Composable
    private fun Host(fontScale: Float = 1f, content: @Composable () -> Unit) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { content() }
            }
        }
    }

    private fun id(value: Int): String = "70000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
