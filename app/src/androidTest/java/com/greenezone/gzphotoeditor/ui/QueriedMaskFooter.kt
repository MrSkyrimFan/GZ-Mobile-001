package com.greenezone.gzphotoeditor.ui

import android.os.IBinder
import android.os.Looper
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayerKind

/**
 * Test source only. One Main invocation on a settled publication. The caller must
 * independently identify the mounted owner, current arm and selected radio, rule
 * out overlays and keep the history and lifetime checks. Never reuse a query.
 * No observation here binds a queried paragraph to the draw, proves ink or
 * speech, clears an overflow veto or authorizes input.
 */
internal class QueriedMaskFooter(
    private val host: ComposeView,
    private val root: RootForTest,
    private val token: IBinder,
    private val document: ProDocument,
    private val pinned: ProWorkspaceSession,
    private val arm: ProEditableMaskTarget
) {
    internal enum class Gap { END, LINE, BOX, CLIP }
    internal data class Missing(val offset: Int, val reason: Gap)
    internal data class Query(
        val exposedRecipient: ProEditableMaskTarget,
        val lineEndExclusive: Int,
        val ellipsized: Boolean,
        val didOverflowWidth: Boolean,
        val didOverflowHeight: Boolean,
        val hasVisualOverflow: Boolean,
        val recipientGap: Missing?,
        val sectionGap: Missing?
    )

    fun read(current: ProDocument, session: ProWorkspaceSession): Query {
        check(Looper.myLooper() === Looper.getMainLooper()) { "footer thread" }
        check(current === document && pinned.isCheckpointReadyFor(document) &&
            session.isCheckpointReadyFor(current)) { "footer checkpoint" }
        check(session.ownerId == pinned.ownerId && session.saveTarget == pinned.saveTarget &&
            session.contentRevision == pinned.contentRevision &&
            session.sourceRevision == pinned.sourceRevision &&
            session.resetDocument === pinned.resetDocument &&
            session.history == pinned.history) { "footer publication" }
        check(pinned.selectedLayer == 0 && session.selectedLayer == 0 &&
            session.section == ProSection.MASK && session.chromeVisible &&
            !session.panelExpanded) { "footer selection" }
        val layer = checkNotNull(current.layers.singleOrNull()) { "footer layer count" }
        check(layer.kind == ProLayerKind.IMAGE && layer.visible && layer.paintedMask != null &&
            layer.mask == null && layer.compoundMask == null) { "footer mask" }
        val view = checkNotNull(root as? View) { "footer Android root" }
        check(host.childCount == 1 && host.getChildAt(0) === view &&
            host.windowToken === token && view.windowToken === token &&
            view.isAttachedToWindow && view.hasWindowFocus() && view.isShown) { "footer mount" }

        var ancestor: View? = view
        while (ancestor != null) {
            check(ancestor.matrix.isIdentity && ancestor.alpha > 0f) { "footer ancestor mapping" }
            ancestor = ancestor.parent as? View
        }
        val owner = root.semanticsOwner
        val raw = slot(owner.unmergedRootSemanticsNode)
        val exposed = slot(owner.rootSemanticsNode)
        check(raw.id == exposed.id && raw.layoutInfo === exposed.layoutInfo) { "footer slot" }
        val suffix = " \u00b7 Mask \u00b7 " + layer.name + " \u00b7 Image"
        val actual = when (text(exposed)) {
            "Content target" + suffix -> ProEditableMaskTarget.CONTENT
            "Mask target" + suffix -> ProEditableMaskTarget.MASK
            else -> error("footer exposed text")
        }
        check(actual == arm) { "footer recipient" }
        val phrase = if (arm == ProEditableMaskTarget.CONTENT) "Content target" else "Mask target"
        val expected = phrase + suffix
        check(text(raw) == expected) { "footer direct text" }

        val fetch = checkNotNull(raw.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action) {
            "footer layout action"
        }
        val results = mutableListOf<TextLayoutResult>()
        check(fetch(results)) { "footer layout refused" }
        val layout = checkNotNull(results.singleOrNull()) { "footer layout count" }
        val input = layout.layoutInput
        check(input.text.text == expected && input.maxLines == 1 &&
            input.overflow == TextOverflow.Ellipsis) { "footer layout input" }
        check(layout.lineCount == 1 && layout.getLineStart(0) == 0) { "footer line" }
        val end = layout.getLineEnd(0, visibleEnd = true)
        val ellipsis = layout.isLineEllipsized(0)
        check(end in 0..expected.length && (!ellipsis || end < expected.length)) { "footer cut" }

        val coords = raw.layoutInfo.coordinates
        check(coords.isAttached && coords.size == raw.size && layout.size == raw.size &&
            coords.localToWindow(Offset.Zero) == raw.positionInWindow) { "footer coordinates" }
        val slot = Rect(0f, 0f, layout.size.width.toFloat(), layout.size.height.toFloat())
        val limits = listOf(raw.boundsInWindow, exposed.boundsInWindow,
            checkNotNull(raw.parent).boundsInWindow, checkNotNull(exposed.parent).boundsInWindow,
            coords.boundsInWindow(clipBounds = true)) + windowLimits(view)
        check(limits.all { it.positive() }) { "footer viewport" }
        fun gap(range: IntRange): Missing? {
            for (i in range) {
                if (i >= end) return Missing(i, Gap.END)
                if (layout.getLineForOffset(i) != 0) return Missing(i, Gap.LINE)
                val b = layout.getBoundingBox(i)
                if (!b.positive() || !slot.covers(b)) return Missing(i, Gap.BOX)
                val tl = coords.localToWindow(b.topLeft)
                val br = coords.localToWindow(b.bottomRight)
                val projected = Rect(tl.x, tl.y, br.x, br.y)
                check(projected.positive() && coords.localToWindow(b.topRight) == projected.topRight &&
                    coords.localToWindow(b.bottomLeft) == projected.bottomLeft) { "footer mapping" }
                if (limits.any { !it.covers(projected) }) return Missing(i, Gap.CLIP)
            }
            return null
        }
        val section = phrase.length + " \u00b7 ".length
        return Query(actual, end, ellipsis, layout.didOverflowWidth, layout.didOverflowHeight,
            layout.hasVisualOverflow, gap(phrase.indices), gap(section until section + 4))
    }

    @Suppress("DEPRECATION")
    private fun slot(tree: SemanticsNode): SemanticsNode {
        var bar: SemanticsNode? = null
        fun visit(node: SemanticsNode) {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == "workspace-tools-bar") {
                check(bar == null) { "duplicate footer" }
                bar = node
            }
            node.children.forEach { visit(it) }
        }
        visit(tree)
        val row = checkNotNull(bar) { "missing footer" }
        val children = row.children
        check(children.size == 3 &&
            children[0].config.getOrNull(SemanticsProperties.TestTag) == "workspace-tools" &&
            children[2].config.getOrNull(SemanticsProperties.ContentDescription) ==
                listOf("Expand tools")) { "footer row" }
        val node = children[1]
        check(node.parent?.layoutInfo === row.layoutInfo && node.children.isEmpty() && SemanticsActions.OnClick !in node.config &&
            SemanticsProperties.ContentDescription !in node.config) { "footer direct slot" }
        var next: SemanticsNode? = node
        while (next != null) {
            val n = next
            val info = n.layoutInfo
            check(n.root === root && info.isAttached && info.isPlaced && !info.isDeactivated &&
                SemanticsProperties.HideFromAccessibility !in n.config &&
                SemanticsProperties.InvisibleToUser !in n.config) { "footer exposed ancestry" }
            next = n.parent
        }
        return node
    }

    private fun text(n: SemanticsNode): String {
        val config = n.config
        check(SemanticsProperties.TextSubstitution !in config &&
            SemanticsProperties.IsShowingTextSubstitution !in config) { "footer substitution" }
        return checkNotNull(config.getOrNull(SemanticsProperties.Text)?.singleOrNull()) {
            "footer text count"
        }.text
    }

    private fun windowLimits(view: View): List<Rect> {
        val local = android.graphics.Rect()
        check(view.getLocalVisibleRect(local)) { "footer root clip" }
        val frame = android.graphics.Rect()
        view.getWindowVisibleDisplayFrame(frame)
        val win = IntArray(2)
        val screen = IntArray(2)
        view.getLocationInWindow(win)
        view.getLocationOnScreen(screen)
        fun offset(r: android.graphics.Rect, x: Int, y: Int) =
            Rect(r.left + x.toFloat(), r.top + y.toFloat(), r.right + x.toFloat(), r.bottom + y.toFloat())
        return listOf(offset(local, win[0], win[1]),
            offset(frame, win[0] - screen[0], win[1] - screen[1]))
    }

    private fun Rect.positive() = left.isFinite() && top.isFinite() && right.isFinite() &&
        bottom.isFinite() && left < right && top < bottom

    private fun Rect.covers(b: Rect) =
        left <= b.left && top <= b.top && right >= b.right && bottom >= b.bottom
}
