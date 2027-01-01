package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportDocumentIdentity
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.RecoverableExportDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProExportRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    private val journal get() = PendingExportJournal(context.filesDir)

    private class DelayedDestination : ActivityResultRegistryOwner {
        private var requestCode: Int? = null
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertEquals("image/png", intent.type)
                assertEquals("GZEditorPro_Pro.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                this@DelayedDestination.requestCode = requestCode
                launches++
            }
        }

        fun deliver(result: Int, uri: Uri?) = activityResultRegistry.dispatchResult(
            requireNotNull(requestCode), result, uri?.let { Intent().setData(it) }
        )
    }

    @Composable
    private fun ProWorkspace(registry: DelayedDestination, document: ProDocument) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
            MaterialTheme { ProWorkspaceScreen(document, {}, {}, {}) }
        }
    }

    private fun waitForNotice(message: String) {
        rule.waitUntil(30_000) {
            rule.onAllNodesWithText(message, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun earlierProExportDialogExplainsRecordedRequestBeforeAChoice() {
        data class Scenario(
            val request: PendingExport,
            val expected: String,
            val unavailable: String? = null,
            val failure: String? = null
        )

        val png = PendingExport(
            workspace = ExportWorkspace.PRO,
            id = "inert-first",
            phase = PendingExportPhase.RETRY,
            mime = "image/png",
            filename = "GZEditorPro_Pro.png",
            recipe = "inert recipe deliberately unread"
        )
        val psd = png.copy(
            id = "inert-second",
            mime = "image/vnd.adobe.photoshop",
            filename = "GZEditorPro_Pro.psd",
            phase = PendingExportPhase.DESTINATION_UNCERTAIN
        )
        val kept = "Your export settings and edits were kept. Choose a destination to try again."
        val uncertain = "The previous destination may contain an incomplete or already finished file. " +
            "Choose a new destination to retry with the saved edits."
        val pngHint = "Earlier Pro export request: PNG\nSuggested name: GZEditorPro_Pro.png"
        val psdHint = "Earlier Pro export request: PSD\nSuggested name: GZEditorPro_Pro.psd"
        val neutral = "This choice concerns an earlier Pro export request."
        val unknownName = "private/user-selected.png"
        val unavailable = "Discard this unreadable request to prepare a new PSD export."
        val failure = "The earlier export failed."
        val scenarios = listOf(
            Scenario(png, "$kept\n\n$pngHint"),
            Scenario(png.copy(id = "inert-other-request"), "$kept\n\n$pngHint"),
            Scenario(psd, "$uncertain\n\n$psdHint"),
            Scenario(png.copy(filename = unknownName), "$kept\n\n$neutral"),
            Scenario(png.copy(filename = psd.filename), "$kept\n\n$neutral"),
            Scenario(psd.copy(mime = "image/x-photoshop"), "$uncertain\n\n$neutral"),
            Scenario(png.copy(filename = ""), "$kept\n\n$neutral"),
            Scenario(
                png.copy(mime = "image/webp", filename = "GZEditorPro_Pro.webp"),
                "$kept\n\nEarlier Pro export request: WebP\nSuggested name: GZEditorPro_Pro.webp"
            ),
            Scenario(png, "$failure\n\n$kept\n\n$pngHint", failure = failure),
            Scenario(psd, "$unavailable\n\n$psdHint", unavailable = unavailable),
            Scenario(png.copy(workspace = ExportWorkspace.PHOTO), kept)
        )

        val visible = mutableStateOf(scenarios.first())
        val constrained = mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                val scenario = visible.value
                RecoverableExportDialog(
                    request = scenario.request,
                    onRetry = { error("The dialog check must not retry") },
                    onDiscard = { error("The dialog check must not discard") },
                    onDismiss = { error("The dialog check must not dismiss") },
                    unavailable = scenario.unavailable,
                    failure = scenario.failure,
                    modifier = if (constrained.value) Modifier.width(320.dp).heightIn(max = 224.dp) else Modifier
                )
            }
        }
        for (scenario in scenarios) {
            rule.runOnIdle { visible.value = scenario }
            rule.onNodeWithText(scenario.expected, substring = false).assertIsDisplayed()
            rule.onNodeWithText(
                if (scenario.unavailable == null) "Resume export" else "Export recovery unavailable",
                substring = false
            ).assertIsDisplayed()
            val retry = rule.onNodeWithText("Retry export", substring = false)
            if (scenario.unavailable == null) retry.assertIsDisplayed().assertIsEnabled()
            else retry.assertDoesNotExist()
            rule.onNodeWithText("Discard request", substring = false).assertIsDisplayed().assertIsEnabled()
            rule.onAllNodesWithText(unknownName, substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("inert-", substring = true).assertCountEquals(0)
        }

        data class Line(val index: Int, val textRange: IntRange, val bounds: Rect)
        data class Reading(
            val scrollId: Int,
            val offset: Float,
            val limit: Float,
            val viewport: Rect,
            val origin: Offset,
            val lines: List<Line>
        ) {
            fun shows(line: Line): Boolean {
                val box = line.bounds
                return origin.x + box.left >= viewport.left && origin.x + box.right <= viewport.right &&
                    origin.y + box.top >= viewport.top && origin.y + box.bottom <= viewport.bottom
            }
        }

        data class Poll(
            val attempt: Int,
            val step: String,
            val start: Long,
            val actual: Float? = null,
            val finished: Long? = null,
            val returned: Long? = null,
        ) {
            fun report(before: Float, target: Float, end: Long): String {
                val outcome = when {
                    finished == null -> "incomplete"
                    (finished >= end || returned?.let { it >= end } == true) -> "expired"
                    actual == target -> "target read"
                    actual == before -> "stationary"
                    else -> "wrong offset"
                }
                return "#$attempt step=$step start=$start finished=$finished returned=$returned actual=$actual outcome=$outcome"
            }
        }

        class Movement(val occurrence: Int, val scenario: Int, val before: Reading, val target: Float) {
            @Volatile var entered = false
            @Volatile var callbackResult: Boolean? = null
            var bridgeReturned = false
            var waitEnd: Long? = null
            var waitReturned: Long? = null
            var phase = "validate target"
            @Volatile var layoutStep = "not started"
            var layoutResult: Reading? = null
            private var attempts = 0
            private var latest: Poll? = null
            private var completed: Poll? = null
            private var deepest: Poll? = null
            private var depth = 0

            @Synchronized fun beginPoll(start: Long): Poll {
                val poll = Poll(++attempts, "before receiver", start)
                recordPoll(poll, 1)
                return poll
            }

            @Synchronized fun recordPoll(poll: Poll, reached: Int) {
                latest = poll
                if (poll.finished != null) completed = poll
                if (reached > depth) {
                    depth = reached
                    deepest = poll
                }
            }

            @Synchronized fun report(): String = buildString {
                val edge = waitEnd
                fun sample(poll: Poll?): String =
                    if (edge == null || poll == null) "none" else poll.report(before.offset, target, edge)
                append("earlier Pro reading occurrence=$occurrence scenario=$scenario phase=$phase ")
                append("expected scroll owner=" + before.scrollId + " before=" + before.offset)
                append(" target=$target entered=$entered callback=$callbackResult bridgeReturned=$bridgeReturned")
                append(" waitEnd=$edge waitReturned=$waitReturned polls=$attempts")
                append(" latest=[" + sample(latest) + "] completed=[" + sample(completed) + "]")
                append(" deepest=[" + sample(deepest) + "]")
                append(" layout=$layoutStep")
                layoutResult?.let {
                    append(" owner=" + it.scrollId + " offset=" + it.offset + " limit=" + it.limit)
                    append(" viewport=" + it.viewport + " origin=" + it.origin + " lineCount=" + it.lines.size)
                }
            }
        }

        val scrollMatcher = hasScrollAction() and hasAnyAncestor(isDialog())
        val scroll = rule.onNode(scrollMatcher, useUnmergedTree = true)

        fun reading(scenario: Scenario, evidence: Movement? = null): Reading {
            evidence?.layoutStep = "before text receiver"
            val textMatcher = hasText(scenario.expected, substring = false)
            val textNode = rule.onNode(textMatcher, useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode()
            evidence?.layoutStep = "text receiver returned; before scroll receiver"
            val viewNode = scroll.fetchSemanticsNode()
            evidence?.layoutStep = "receivers returned; before layout read"
            return rule.runOnIdle {
                assertTrue(textNode.layoutInfo.isAttached && textNode.layoutInfo.isPlaced)
                evidence?.layoutStep = "text attached and placed; before scroll attachment"
                assertTrue(viewNode.layoutInfo.isAttached && viewNode.layoutInfo.isPlaced)
                evidence?.layoutStep = "scroll attached and placed; before current matchers"
                assertTrue(textMatcher.matches(textNode) && scrollMatcher.matches(viewNode))
                evidence?.layoutStep = "current matchers accepted; before ancestry"
                assertTrue(generateSequence(textNode.parent) { it.parent }.any { it.id == viewNode.id })
                evidence?.layoutStep = "scroll ancestry accepted; before layout getter"
                val layouts = mutableListOf<TextLayoutResult>()
                val getLayout = requireNotNull(textNode.config[SemanticsActions.GetTextLayoutResult].action)
                evidence?.layoutStep = "layout getter reached; before its result"
                assertTrue(getLayout(layouts))
                evidence?.layoutStep = "layout getter true; before its single layout"
                val layout = layouts.single()
                evidence?.layoutStep = "single layout returned; before typed range"
                val range = viewNode.config[SemanticsProperties.VerticalScrollAxisRange]
                evidence?.layoutStep = "range reached; before offset"
                val offset = range.value()
                evidence?.layoutStep = "offset=$offset; before maximum"
                val limit = range.maxValue()
                evidence?.layoutStep = "offset=$offset maximum=$limit; before viewport"
                val viewport = viewNode.boundsInWindow
                evidence?.layoutStep = "offset=$offset maximum=$limit viewport=$viewport; before origin"
                val origin = textNode.layoutInfo.coordinates.localToWindow(Offset.Zero)
                evidence?.layoutStep = "offset=$offset maximum=$limit viewport=$viewport origin=$origin; before line evidence"
                val text = layout.layoutInput.text.text
                assertEquals(scenario.expected, text)
                assertFalse(
                    "Text layout overflow: widthPx=${layout.size.width} heightPx=${layout.size.height} " +
                        "didOverflowWidth=${layout.didOverflowWidth} didOverflowHeight=${layout.didOverflowHeight}",
                    layout.hasVisualOverflow,
                )
                assertTrue(viewport.width > 0f && viewport.height > 0f)
                assertTrue(offset.isFinite() && limit.isFinite() && offset >= 0f && offset <= limit)
                val lines = (0 until layout.lineCount).mapNotNull { index ->
                    val start = layout.getLineStart(index)
                    val end = layout.getLineEnd(index, visibleEnd = true)
                    assertTrue(start in 0..text.length && end in start..text.length)
                    val textRange = start until end
                    if (textRange.none { !text[it].isWhitespace() }) null else {
                        val bounds = Rect(
                            layout.getLineLeft(index), layout.getLineTop(index),
                            layout.getLineRight(index), layout.getLineBottom(index)
                        )
                        assertTrue(bounds.left.isFinite() && bounds.top.isFinite() &&
                            bounds.right.isFinite() && bounds.bottom.isFinite() &&
                            bounds.right > bounds.left && bounds.bottom > bounds.top)
                        Line(index, textRange, bounds)
                    }
                }
                assertTrue(lines.isNotEmpty())
                for (line in lines) {
                    assertTrue("Line ${line.index} is wider than the visible text viewport",
                        origin.x + line.bounds.left >= viewport.left && origin.x + line.bounds.right <= viewport.right)
                }
                assertTrue(text.indices.all { index ->
                    text[index].isWhitespace() || lines.any { index in it.textRange }
                })
                Reading(viewNode.id, offset, limit, viewport, origin, lines)
            }
        }

        // Share the three existing five-second waits across all constrained movement.
        val deadline = System.nanoTime() + 15_000_000_000L

        fun limitRemaining(): Long {
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            check(remaining > 0L) { "The constrained reading interval expired" }
            return minOf(5_000L, remaining)
        }

        var movements = 0

        fun moveTo(scenario: Scenario, before: Reading, target: Float): Reading {
            val evidence = Movement(++movements, scenarios.indexOf(scenario) + 1, before, target)
            try {
                require(target.isFinite() && target in 0f..before.limit && target != before.offset)
                evidence.phase = "before ScrollBy"
                limitRemaining()
                val currentOwner = SemanticsMatcher("same scroll owner") { it.id == before.scrollId }
                val receiver = rule.onNode(
                    scrollMatcher and currentOwner and hasAnyDescendant(hasText(scenario.expected, substring = false)),
                    useUnmergedTree = true,
                )
                receiver.performSemanticsAction(SemanticsActions.ScrollBy) { move ->
                    evidence.entered = true
                    val returned = move(0f, target - before.offset)
                    evidence.callbackResult = returned
                    assertTrue(returned)
                }
                evidence.bridgeReturned = true
                check(evidence.callbackResult == true) { "ScrollBy returned without a successful callback" }
                evidence.phase = "before stock wait"
                val timeoutMillis = limitRemaining()
                val end = minOf(deadline, System.nanoTime() + timeoutMillis * 1_000_000L)
                evidence.waitEnd = end
                evidence.phase = "stock wait"
                rule.waitUntil(timeoutMillis) {
                    val poll = evidence.beginPoll(System.nanoTime())
                    check(poll.start < end) { "Scroll sample entered at or after its wait boundary" }
                    val node = receiver.fetchSemanticsNode()
                    evidence.recordPoll(poll.copy(step = "owner matched, before range"), 2)
                    check(System.nanoTime() < end) { "Scroll receiver returned at or after its wait boundary" }
                    val observed = rule.runOnIdle {
                        check(System.nanoTime() < end) { "Scroll range read reached its wait boundary" }
                        val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
                        evidence.recordPoll(poll.copy(step = "range reached, before offset"), 3)
                        val value = range.value()
                        val finished = System.nanoTime()
                        val sample = poll.copy(step = "offset returned", actual = value, finished = finished)
                        evidence.recordPoll(sample, 4)
                        check(finished < end) { "Scroll sample returned at or after its wait boundary" }
                        sample
                    }
                    val at = System.nanoTime()
                    evidence.recordPoll(observed.copy(step = "idle bridge returned", returned = at), 5)
                    check(at < end) { "Scroll sample bridge returned at or after its wait boundary" }
                    observed.actual == target
                }
                val returned = System.nanoTime()
                evidence.waitReturned = returned
                check(returned < end) { "Scroll wait returned at or after its boundary" }
                evidence.phase = "full layout read"
                val after = reading(scenario, evidence)
                evidence.layoutResult = after
                evidence.phase = "full layout shared boundary"
                limitRemaining()
                evidence.phase = "compare scroll owner"
                assertEquals(before.scrollId, after.scrollId)
                evidence.phase = "compare same layout lines"
                assertEquals(before.lines, after.lines)
                evidence.phase = "compare viewport"
                assertEquals(before.viewport, after.viewport)
                evidence.phase = "compare range"
                assertEquals(before.limit, after.limit, 0f)
                evidence.phase = "compare target after layout"
                assertEquals(target, after.offset, 0f)
                evidence.phase = "compare horizontal origin"
                assertEquals(before.origin.x, after.origin.x, 0f)
                evidence.phase = "compare content position"
                assertEquals(before.origin.y + before.offset, after.origin.y + after.offset, 0f)
                evidence.phase = "confirm layout moved with range"
                assertTrue(if (target > before.offset) after.origin.y < before.origin.y else after.origin.y > before.origin.y)
                return after
            } catch (first: Throwable) {
                try {
                    first.addSuppressed(AssertionError(evidence.report()))
                } catch (_: Throwable) {
                    // The diagnostic cannot replace the original failure.
                }
                throw first
            }
        }

        fun completeReading(scenario: Scenario, opening: Reading, requireOverflow: Boolean): Reading {
            assertEquals(0f, opening.offset, 0f)
            assertTrue(opening.shows(opening.lines.first()))
            if (requireOverflow) {
                assertTrue(opening.limit > 0f)
                assertFalse(opening.shows(opening.lines.last()))
            }
            val covered = mutableSetOf<Int>()
            var view = opening
            while (true) {
                covered += view.lines.filter(view::shows).map(Line::index)
                val next = view.lines.firstOrNull { it.index !in covered } ?: break
                val highest = Math.floor((view.offset + view.origin.y + next.bounds.top - view.viewport.top).toDouble()).toFloat()
                val lowest = Math.ceil((view.offset + view.origin.y + next.bounds.bottom - view.viewport.bottom).toDouble()).toFloat()
                val target = minOf(view.limit, highest)
                assertTrue("Line ${next.index} cannot fit in the current scroll range", target >= lowest && target > view.offset)
                view = moveTo(scenario, view, target)
                assertTrue("Line ${next.index} remained clipped", view.shows(next))
            }
            if (view.offset < view.limit) view = moveTo(scenario, view, view.limit)
            assertEquals(view.limit, view.offset, 0f)
            assertTrue(view.shows(view.lines.last()))
            if (requireOverflow) assertFalse(view.shows(view.lines.first()))
            return view
        }

        fun constrainedActions(scenario: Scenario) {
            rule.onNodeWithText(
                if (scenario.unavailable == null) "Resume export" else "Export recovery unavailable",
                substring = false
            ).assertIsDisplayed()
            val retry = rule.onNodeWithText("Retry export", substring = false)
            if (scenario.unavailable == null) retry.assertIsDisplayed().assertIsEnabled()
            else retry.assertDoesNotExist()
            rule.onNodeWithText("Discard request", substring = false).assertIsDisplayed().assertIsEnabled()
        }

        val interrupted = scenarios.first { it.request == psd && it.unavailable == null }
        val failed = scenarios.first { it.failure != null }
        val unreadable = scenarios.first { it.unavailable != null }
        rule.runOnIdle {
            constrained.value = true
            visible.value = interrupted
        }
        val end = completeReading(interrupted, reading(interrupted), requireOverflow = true)
        constrainedActions(interrupted)
        val returned = moveTo(interrupted, end, 0f)
        assertTrue(returned.shows(returned.lines.first()))
        assertFalse(returned.shows(returned.lines.last()))
        val beforeChange = moveTo(interrupted, returned, end.limit)
        assertTrue(beforeChange.offset > 0f && beforeChange.shows(beforeChange.lines.last()))

        rule.runOnIdle { visible.value = failed }
        val failedEnd = completeReading(failed, reading(failed), requireOverflow = true)
        assertTrue(failedEnd.offset > 0f)
        constrainedActions(failed)

        rule.runOnIdle { visible.value = unreadable }
        completeReading(unreadable, reading(unreadable), requireOverflow = false)
        constrainedActions(unreadable)
        limitRemaining()
    }

    @Test fun delayedProDestinationWritesOriginalSnapshotOnceAfterActivityRecreation() =
        withRecreatedWorkspace { picker, _, destination, duplicate ->
            rule.runOnIdle {
                picker.deliver(Activity.RESULT_OK, destination)
                picker.deliver(Activity.RESULT_OK, duplicate)
            }
            waitForNotice("Exported 96 × 96.")
            val png = requireNotNull(resolver.openInputStream(destination)?.use { BitmapFactory.decodeStream(it) })
            try {
                assertEquals(96, png.width)
                assertEquals(96, png.height)
                assertEquals(Color.RED, png.getPixel(48, 48))
            } finally { png.recycle() }
            assertArrayEquals(SENTINEL, bytes(duplicate))
            assertNull(journal.read(ExportWorkspace.PRO))
        }

    @Test fun canceledDestinationClearsAfterRecreationAndKeepsExistingBytes() =
        withRecreatedWorkspace { picker, _, destination, _ ->
            rule.runOnIdle { picker.deliver(Activity.RESULT_CANCELED, null) }
            waitForNotice("Export canceled.")
            assertArrayEquals(SENTINEL, bytes(destination))
            assertNull(journal.read(ExportWorkspace.PRO))
        }

    @Test fun originalSourceCannotBeOverwrittenAfterRecreation() =
        withRecreatedWorkspace { picker, source, destination, duplicate ->
            val original = bytes(source)
            val first = requireNotNull(journal.read(ExportWorkspace.PRO))
            val retry = rule.onNodeWithText("Retry export")
            val discard = rule.onNodeWithText("Discard request")
            val oldRetry = requireNotNull(retry.assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val oldDiscard = requireNotNull(discard.assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.runOnIdle { picker.deliver(Activity.RESULT_OK, source) }
            waitForNotice("Export cannot overwrite an original image.")
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.PRO)?.phase == PendingExportPhase.RETRY }
            assertArrayEquals(original, bytes(source))

            retry.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { picker.launches == 2 }
            val second = requireNotNull(journal.read(ExportWorkspace.PRO))
            assertNotEquals(first.id, second.id)
            assertEquals(first.recipe, second.recipe)
            val alias = source.buildUpon().fragment("different-uri-same-original").build()
            val originalIdentity = inspectExportDocument(resolver, source)
            val aliasIdentity = inspectExportDocument(resolver, alias)
            assertNotEquals(source, alias)
            val singleDocument = Uri.parse("content://fixture.example/document/original")
            val treeDocument = Uri.parse("content://fixture.example/tree/folder/document/original")
            val siblingDocument = Uri.parse("content://fixture.example/tree/folder/document/sibling")
            val writeOnly = ExportDocumentIdentity(treeDocument, treeDocument, null)
            assertTrue(writeOnly.aliases(ExportDocumentIdentity(singleDocument, singleDocument, null)))
            assertFalse(writeOnly.aliases(ExportDocumentIdentity(siblingDocument, siblingDocument, null)))
            assertNotNull(originalIdentity.fileKey)
            assertEquals(originalIdentity.fileKey, aliasIdentity.fileKey)
            rule.runOnIdle { picker.deliver(Activity.RESULT_OK, alias) }
            waitForNotice("Export failed: Export cannot overwrite an original image.")
            rule.waitUntil(15_000) {
                journal.read(ExportWorkspace.PRO)?.let { it.id == second.id && it.phase == PendingExportPhase.RETRY } == true &&
                    discard.isDisplayed()
            }
            val current = requireNotNull(journal.read(ExportWorkspace.PRO))
            rule.runOnIdle {
                oldDiscard()
                oldRetry()
            }
            assertEquals(current, journal.read(ExportWorkspace.PRO))
            assertEquals(2, picker.launches)
            discard.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { journal.read(ExportWorkspace.PRO) == null && !discard.isDisplayed() }
            assertArrayEquals(original, bytes(source))
            assertArrayEquals(SENTINEL, bytes(destination))
            assertArrayEquals(SENTINEL, bytes(duplicate))
        }

    private fun withRecreatedWorkspace(test: (DelayedDestination, Uri, Uri, Uri) -> Unit) {
        journal.read(ExportWorkspace.PRO)?.let { journal.discard(it) }
        val source = createMedia("gz-pro-recover-source.png", Color.RED)
        val otherProject = createMedia("gz-pro-recover-other.png", Color.BLUE)
        val destination = createMedia("gz-pro-recover-output.png")
        val duplicate = createMedia("gz-pro-recover-duplicate.png")
        val picker = DelayedDestination()
        fun document(uri: Uri) = ProDocument(
            layers = listOf(ProLayer(uri.toString(), name = "Project source")),
            canvasSize = ProPixelSize(96, 96)
        )
        try {
            rule.setContent { ProWorkspace(picker, document(source)) }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Export image…").performClick()
            rule.onNodeWithText("JPEG · JPG  ▾").performClick()
            rule.onNodeWithText("PNG · Lossless").performClick()
            rule.onNodeWithText("Save PNG").performClick()
            rule.waitUntil(15_000) { picker.launches == 1 }
            val pending = requireNotNull(journal.read(ExportWorkspace.PRO))
            assertEquals(PendingExportPhase.PICKING, pending.phase)

            val oldActivity = rule.activity
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                assertNotSame(oldActivity, activity)
                activity.setContent { ProWorkspace(picker, document(otherProject)) }
            }
            waitForNotice("Resume export")
            assertEquals(1, picker.launches)
            assertEquals(pending.id, journal.read(ExportWorkspace.PRO)?.id)
            test(picker, source, destination, duplicate)
        } finally {
            journal.read(ExportWorkspace.PRO)?.let { journal.discard(it) }
            for (uri in listOf(source, otherProject, destination, duplicate)) resolver.delete(uri, null, null)
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun createMedia(name: String, color: Int? = null): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
            if (color == null) stream.write(SENTINEL) else {
                val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                } finally { bitmap.recycle() }
            }
        }
        if (color != null) resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null)
        return uri
    }

    private companion object {
        val SENTINEL = byteArrayOf(18, 52, 86, 120)
    }
}
