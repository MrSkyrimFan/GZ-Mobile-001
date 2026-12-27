package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import kotlin.math.roundToInt

private class NativeWorkspaceControlWindow(
    val activity: ComponentActivity,
    val decor: View,
    val window: Int,
    val x: Int,
    val y: Int,
) {
    fun sameFrame(other: NativeWorkspaceControlWindow): Boolean =
        window == other.window && x == other.x && y == other.y
}

@Suppress("DEPRECATION")
private fun focusedNativeWorkspaceControlWindow(
    activity: ComponentActivity,
    instrumentation: Instrumentation,
): NativeWorkspaceControlWindow? {
    var result: NativeWorkspaceControlWindow? = null
    instrumentation.runOnMainSync {
        val decor = activity.window.decorView
        if (!activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow &&
            decor.hasWindowFocus() && decor.isShown) {
            val screen = IntArray(2)
            val local = IntArray(2)
            decor.getLocationOnScreen(screen)
            decor.getLocationInWindow(local)
            val node = decor.createAccessibilityNodeInfo()
            try {
                if (node.windowId >= 0) {
                    result = NativeWorkspaceControlWindow(
                        activity, decor, node.windowId, screen[0] - local[0], screen[1] - local[1]
                    )
                }
            } finally { node.recycle() }
        }
    }
    return result
}

/** The exact receiver and focused window from the caller's contact check. */
internal class NativeWorkspaceControlAnchor private constructor(
    private val window: NativeWorkspaceControlWindow,
    private val receiverId: Int,
    private val layoutInfo: LayoutInfo,
    private val boundsInWindow: ComposeRect,
) {
    internal fun ownsWindow(activity: ComponentActivity, decor: View, id: Int, x: Int, y: Int): Boolean =
        window.activity === activity && window.decor === decor &&
            window.window == id && window.x == x && window.y == y

    internal fun checkReceiver(id: Int, layout: LayoutInfo, frame: ComposeRect) {
        check(id == receiverId) { "Native contact receiver expected=$receiverId observed=$id" }
        check(layout === layoutInfo) { "Native contact layout changed" }
        check(layout.coordinates.isAttached) { "Native contact layout is detached" }
        check(layout.isPlaced) { "Native contact layout is unplaced" }
        check(frame == boundsInWindow) {
            "Native contact window frame expected=$boundsInWindow observed=$frame"
        }
    }

    companion object {
        fun capture(
            activity: ComponentActivity,
            receiverId: Int,
            layoutInfo: LayoutInfo,
            boundsInWindow: ComposeRect,
        ): NativeWorkspaceControlAnchor? {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val window = focusedNativeWorkspaceControlWindow(activity, instrumentation) ?: return null
            return NativeWorkspaceControlAnchor(window, receiverId, layoutInfo, boundsInWindow)
        }
    }
}

/** Call from the instrumentation thread after revealing the whole control in its Activity. */
internal fun nativeWorkspaceControl(
    activity: ComponentActivity,
    target: SemanticsNodeInteraction,
    label: String,
    enabled: Boolean,
    click: Boolean = false,
    selected: Boolean? = null
) = nativeWorkspaceControlImpl(activity, target, label, enabled, click, selected, null, null)

/** [beforeClick] only checks caller clocks. It must not read UI or suspend. */
internal fun nativeWorkspaceControlWithContact(
    activity: ComponentActivity,
    target: SemanticsNodeInteraction,
    label: String,
    enabled: Boolean,
    anchor: NativeWorkspaceControlAnchor,
    beforeClick: () -> Unit,
    click: Boolean = false,
    selected: Boolean? = null
) = nativeWorkspaceControlImpl(activity, target, label, enabled, click, selected, anchor, beforeClick)

@Suppress("DEPRECATION")
private fun nativeWorkspaceControlImpl(
    activity: ComponentActivity,
    target: SemanticsNodeInteraction,
    label: String,
    enabled: Boolean,
    click: Boolean,
    selected: Boolean?,
    anchor: NativeWorkspaceControlAnchor?,
    beforeClick: (() -> Unit)?,
) {
    require(!click || enabled)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val automation = instrumentation.uiAutomation
    val service = requireNotNull(automation.serviceInfo)
    val original = service.flags
    val interactive = original or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    val minPx = (activity.resources.displayMetrics.density * 48f).roundToInt()
    val end = SystemClock.uptimeMillis() + 5_000L
    fun host() = focusedNativeWorkspaceControlWindow(activity, instrumentation)
    fun ownsContactWindow(current: NativeWorkspaceControlWindow): Boolean =
        anchor?.ownsWindow(current.activity, current.decor, current.window, current.x, current.y) ?: true
    fun stillOwnsWindow(owner: NativeWorkspaceControlWindow): Boolean =
        host()?.let { owner.sameFrame(it) && ownsContactWindow(it) } == true
    fun measured(owner: NativeWorkspaceControlWindow): Pair<Int, Rect> {
        val node = target.assertIsDisplayed().fetchSemanticsNode()
        val rect = node.boundsInWindow
        anchor?.checkReceiver(node.id, node.layoutInfo, rect)
        return node.id to Rect(rect.left.roundToInt() + owner.x, rect.top.roundToInt() + owner.y,
            rect.right.roundToInt() + owner.x, rect.bottom.roundToInt() + owner.y)
    }
    fun AccessibilityNodeInfo.bounds() = Rect().also { getBoundsInScreen(it) }
    fun AccessibilityNodeInfo.named() =
        text?.toString() == label || contentDescription?.toString() == label
    fun AccessibilityNodeInfo.offersClick() = actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
    fun AccessibilityNodeInfo.sameApp(owner: NativeWorkspaceControlWindow) =
        windowId == owner.window && packageName?.toString() == activity.packageName
    fun Rect.matches(other: Rect) =
        abs(left - other.left) <= 1 && abs(right - other.right) <= 1 &&
            abs(top - other.top) <= 1 && abs(bottom - other.bottom) <= 1
    fun AccessibilityNodeInfo.focused(owner: NativeWorkspaceControlWindow): Boolean {
        val current = window ?: return false
        try {
            return sameApp(owner) && current.id == owner.window && current.isActive && current.isFocused &&
                current.type == AccessibilityWindowInfo.TYPE_APPLICATION
        } finally { current.recycle() }
    }

    // Only setup may wait. A rejected action or a changed owner must never cause a second click.
    fun sample(owner: NativeWorkspaceControlWindow, identity: Pair<Int, Rect>): String? {
        val expected = identity.second
        val root = automation.rootInActiveWindow ?: return "active root absent"
        val nodes = mutableListOf(root to -1)
        try {
            if (!root.focused(owner)) return "active root mismatch expected=" + owner.window +
                " actual=" + root.windowId
            var index = 0
            while (index < nodes.size) {
                val node = nodes[index].first
                if (!node.sameApp(owner)) return "foreign window during traversal"
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: return "missing child " + i + " of " + node.childCount
                    nodes.add(child to index)
                }
                index++
            }
            fun path(from: Int) = generateSequence(from) { nodes[it].second.takeIf { p -> p >= 0 } }
            val labels = nodes.indices.filter { i ->
                val node = nodes[i].first
                node.named() && Rect.intersects(node.bounds(), expected)
            }
            check(labels.size <= 1) { "Ambiguous scoped native labels, expected=1 actual=" + labels.size }
            val name = labels.singleOrNull() ?: return "native labels expected=1 actual=0 bounds=" + expected
            val candidates = path(name).filter { i ->
                val node = nodes[i].first
                node.isClickable || node.offersClick() || (!node.isEnabled && node.bounds().matches(expected))
            }.toList()
            check(candidates.size <= 1) {
                "Ambiguous native action owners, expected=1 actual=" + candidates.size
            }
            val actionIndex = candidates.singleOrNull() ?: return "native action owners expected=1 actual=0"
            val button = nodes[actionIndex].first
            val caption = nodes[name].first
            if (measured(owner) != identity) error("Mounted control identity or coordinates changed")
            check(stillOwnsWindow(owner) && root.focused(owner)) { "Activity lost focus or ownership" }
            // These are local node fields, before either refresh. Never emit the label or package.
            val wasText = caption.text?.toString() == label
            val wasDescription = caption.contentDescription?.toString() == label
            val wasButtonVisible = button.isVisibleToUser
            val wasCaptionVisible = caption.isVisibleToUser
            val wasButton = button.bounds()
            val wasCaption = caption.bounds()
            if (!button.refresh() || (caption !== button && !caption.refresh())) return "stale action or label"
            var member = name
            while (member != actionIndex) {
                val parent = nodes[member].first.parent ?: return "label detached"
                try {
                    member = nodes[member].second
                    check(parent.sameApp(owner) && parent == nodes[member].first) { "Native label moved" }
                } finally { parent.recycle() }
            }
            val actual = button.bounds()
            val ink = caption.bounds()
            val mismatch = when {
                button.windowId != owner.window -> "action-window"
                button.packageName?.toString() != activity.packageName -> "action-package"
                caption.windowId != owner.window -> "label-window"
                caption.packageName?.toString() != activity.packageName -> "label-package"
                !caption.named() -> "label-name"
                !button.isVisibleToUser -> "action-hidden"
                !caption.isVisibleToUser -> "label-hidden"
                ink.isEmpty -> "label-empty"
                !actual.contains(ink) -> "label-outside"
                else -> null
            }
            if (mismatch != null) {
                val depth = path(name).takeWhile { it != actionIndex }.count()
                return "native mismatch=" + mismatch + " mounted=" + identity.first +
                    " sameNode=" + (button === caption) + " depth=" + depth +
                    " expected window=" + owner.window + " packageMatch=true/true textOrDescription=true" +
                    " visible=true/true empty=false contained=true frame=" + expected +
                    " before text/description=" + wasText + "/" + wasDescription +
                    " visible=" + wasButtonVisible + "/" + wasCaptionVisible +
                    " action=" + wasButton + " label=" + wasCaption +
                    " after window=" + button.windowId + "/" + caption.windowId +
                    " packageMatch=" + (button.packageName?.toString() == activity.packageName) +
                    "/" + (caption.packageName?.toString() == activity.packageName) +
                    " text/description=" + (caption.text?.toString() == label) +
                    "/" + (caption.contentDescription?.toString() == label) +
                    " visible=" + button.isVisibleToUser + "/" + caption.isVisibleToUser +
                    " empty=" + ink.isEmpty + " contained=" + actual.contains(ink) +
                    " action=" + actual + " label=" + ink +
                    " insetLTRB=" + (ink.left - actual.left) + "," + (ink.top - actual.top) +
                    "," + (actual.right - ink.right) + "," + (actual.bottom - ink.bottom)
            }
            if (!actual.matches(expected) || actual.width() < minPx || actual.height() < minPx)
                return "native frame expected=" + expected + " actual=" + actual + " minimum=" + minPx
            val offered = button.offersClick()
            if (button.isEnabled != enabled || offered != enabled)
                return "enabled/click expected=" + enabled + " actual=" + button.isEnabled + "/" + offered
            val active = button.isSelected || (button.isCheckable && button.isChecked)
            if (selected != null && active != selected)
                return "selection expected=" + selected + " actual=" + active
            // Refresh can itself cross a window or layout transition. Require a fresh owner at dispatch.
            check(measured(owner) == identity) { "Control moved during native refresh" }
            val activeRoot = automation.rootInActiveWindow ?: error("Active root lost during native refresh")
            try {
                check(activeRoot == root && activeRoot.focused(owner) && stillOwnsWindow(owner)) {
                    "Activity or active root changed during native refresh"
                }
            } finally { activeRoot.recycle() }
            check(SystemClock.uptimeMillis() < end) { "Native control matched too late" }
            if (click) {
                beforeClick?.invoke()
                check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Native ACTION_CLICK rejected" }
            }
            return null
        } finally {
            nodes.forEach { it.first.recycle() }
        }
    }

    var primary: Throwable? = null
    var first: String? = null
    var last = "no sample"
    var samples = 0
    try {
        if (interactive != original) {
            service.flags = interactive
            automation.serviceInfo = service
        }
        var bound: NativeWorkspaceControlWindow? = null
        var measuredAnchor: Pair<Int, Rect>? = null
        while (SystemClock.uptimeMillis() < end) {
            val current = host()
            if (current != null) {
                check(ownsContactWindow(current)) { "Native contact Activity window changed" }
                val owner = bound ?: current.also { bound = it }
                check(owner.sameFrame(current)) { "Activity window replaced" }
                val identity = measuredAnchor ?: measured(owner).also { measuredAnchor = it }
                samples++
                last = sample(owner, identity) ?: return
            } else {
                check(bound == null && measuredAnchor == null && anchor == null) { "Activity lost focus" }
                last = "focused Activity window not registered"
            }
            if (first == null) first = last
            SystemClock.sleep(32)
        }
        error("Native deadline, samples=" + samples + " first=" + first + " last=" + last)
    } catch (failure: Throwable) {
        primary = failure
        throw failure
    } finally {
        if (interactive != original) {
            try {
                service.flags = original
                automation.serviceInfo = service
            } catch (cleanup: Throwable) {
                val failure = primary ?: throw cleanup
                if (failure !== cleanup) failure.addSuppressed(cleanup)
            }
        }
    }
}
