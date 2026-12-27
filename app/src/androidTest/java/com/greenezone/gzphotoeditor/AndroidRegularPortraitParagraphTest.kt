package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.PhotoEditorProducerLifetime
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith


@RunWith(AndroidJUnit4::class)
class AndroidRegularPortraitParagraphTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class Budget(
        private val label: String,
        private val limitNs: Long,
        private val clockNs: () -> Long = System::nanoTime,
    ) {
        private val start = clockNs()
        private var first: String? = null
        private var latest: String? = null
        private var last = "no sample"
        private var count = 0
        private var ownerStage: String? = null
        private var lastTimelyOwnerRead = "no stage returned in time"
        private fun elapsed() = clockNs() - start

        fun remainingMillis(stage: String): Long {
            val spent = elapsed()
            if (spent >= limitNs) throw AssertionError("Late $label at $stage")
            return (limitNs - spent + 999_999L) / 1_000_000L
        }

        private fun ownerRefusal(terms: String) {
            val refusal = "match=false $terms"
            if (first == null) first = refusal
            latest = refusal
        }

        suspend fun <T> readOwnerStage(
            stage: String, describe: (T) -> String, read: suspend () -> NativeWorkResult<T>,
        ): NativeWorkResult<T> {
            try {
                checkTime("before $stage")
            } catch (failure: Throwable) {
                val refusal = "$stage not admitted"
                ownerStage = refusal
                ownerRefusal(refusal)
                throw failure
            }
            ownerStage = "$stage entered"
            val outcome = try {
                read()
            } catch (failure: Throwable) {
                val refusal = "$stage threw ${failure.javaClass.simpleName}"
                ownerStage = refusal
                ownerRefusal(refusal)
                throw failure
            }
            val returnedNs = elapsed()
            val late = returnedNs >= limitNs
            val terms = when (outcome) {
                is NativeWorkResult.Ok -> describe(outcome.value)
                is NativeWorkResult.Failed -> "failure=${outcome.reason}"
            }
            if (late) {
                val refusal = "$stage returned late elapsedNs=$returnedNs $terms"
                ownerStage = refusal
                ownerRefusal(refusal)
                throw AssertionError("Late $label at $stage return")
            }
            val receipt = "$stage returned $terms elapsedNs=$returnedNs"
            ownerStage = receipt
            lastTimelyOwnerRead = receipt
            if (outcome is NativeWorkResult.Failed) ownerRefusal(receipt)
            return outcome
        }
        fun checkTime(stage: String) {
            if (elapsed() >= limitNs) throw AssertionError("Late $label at $stage")
        }
        fun sample(ok: Boolean, terms: String): Boolean {
            last = "match=$ok $terms"
            count++
            if (!ok) {
                if (first == null) first = last
                latest = last
            }
            checkTime("sample $count")
            return ok
        }
        fun finish() {
            checkTime("return")
            check(count > 0) { "$label returned without a sample" }
        }
        fun details() = "$label samples=$count first refusal=$first latest refusal=$latest " +
            "last=$last elapsedNs=${elapsed()} limitNs=$limitNs" +
            (ownerStage?.let { " owner stage=$it last timely owner read=$lastTimelyOwnerRead" } ?: "")
    }

    private fun <T> bounded(label: String, limitNs: Long = 15_000_000_000L, action: (Budget) -> T): T {
        val budget = Budget(label, limitNs)
        try {
            val result = action(budget)
            budget.finish()
            return result
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(budget.details()))
            throw failure
        }
    }

    private class Cleanup(
        private val primary: Throwable?,
        private val startNs: Long,
        private val monotonicNs: () -> Long = System::nanoTime,
    ) {
        private val limitNs = 15_000_000_000L
        private var first = primary

        fun elapsedNs(): Long = monotonicNs() - startNs

        fun holdControlReturnUntilDeadline() {
            var left = limitNs - elapsedNs()
            while (left > 0L) {
                TimeUnit.NANOSECONDS.sleep(left)
                left = limitNs - elapsedNs()
            }
        }

        fun remainingMillis(stage: String): Long {
            val elapsed = elapsedNs()
            check(elapsed < limitNs) { "Portrait retirement deadline at $stage elapsedNs=$elapsed" }
            return (limitNs - elapsed + 999_999L) / 1_000_000L
        }

        fun <T> measure(stage: String, action: () -> T): T {
            remainingMillis("before $stage")
            val result = action()
            remainingMillis("after $stage")
            return result
        }

        private fun reaches(root: Throwable, target: Throwable): Boolean {
            val seen = java.util.IdentityHashMap<Throwable, Unit>()
            val pending = ArrayDeque<Throwable>()
            pending.addLast(root)
            while (pending.isNotEmpty()) {
                val next = pending.removeLast()
                if (next === target) return true
                if (seen.put(next, Unit) != null) continue
                next.cause?.let(pending::addLast)
                next.suppressed.forEach(pending::addLast)
            }
            return false
        }

        fun record(error: Throwable) {
            val primaryFailure = first
            if (primaryFailure == null) {
                first = error
                return
            }
            val seen = java.util.IdentityHashMap<Throwable, Unit>()
            val pending = ArrayDeque<Throwable>()
            pending.addLast(error)
            while (pending.isNotEmpty()) {
                val next = pending.removeLast()
                if (seen.put(next, Unit) != null || reaches(primaryFailure, next)) continue
                if (reaches(next, primaryFailure)) {
                    // Keep independent branches without suppressing a wrapper that already owns the primary.
                    next.suppressed.reversed().forEach(pending::addLast)
                    next.cause?.let(pending::addLast)
                } else {
                    primaryFailure.addSuppressed(next)
                }
            }
        }

        fun attempt(action: () -> Unit): Boolean = try {
            action()
            true
        } catch (failure: Throwable) {
            record(failure)
            false
        }

        fun finish() {
            if (primary == null) first?.let { throw it }
        }
    }

    private sealed interface NamedRetirement {
        object Unattempted : NamedRetirement
        object Attempted : NamedRetirement
        class Proven(val requireSame: () -> Unit) : NamedRetirement
    }

    private fun <T : Any> recordedNamed(retained: T, observe: () -> T?): NamedRetirement.Proven =
        NamedRetirement.Proven {
            check(observe() == retained) { "Portrait named project changed or could not be read" }
        }

    private class OwnedRemoval<T>(
        val remove: () -> T,
        val absent: () -> Boolean,
        val verified: () -> Unit = {},
    )

    private fun <T> Cleanup.retireOwned(
        label: String, removal: OwnedRemoval<T>, accepted: (T) -> Boolean
    ) {
        val result = measure("$label deletion", removal.remove)
        check(accepted(result)) { "Portrait $label deletion was not confirmed (reported=$result)" }
        check(measure("$label absence", removal.absent)) { "Portrait $label absence was not confirmed" }
        removal.verified()
    }

    private fun retireDependencies(
        cleanup: Cleanup,
        named: NamedRetirement,
        source: OwnedRemoval<Int>?,
        preferences: List<OwnedRemoval<Boolean>>,
        root: OwnedRemoval<Unit>,
    ) {
        cleanup.measure("named project verification") {
            when (named) {
                NamedRetirement.Unattempted -> Unit
                NamedRetirement.Attempted -> error("Portrait named seed attempted without an exact receipt")
                is NamedRetirement.Proven -> {
                    check(source != null) { "Portrait named seed has no owned PNG receipt" }
                    named.requireSame()
                }
            }
        }
        if (source != null) cleanup.retireOwned("owned PNG", source) { it == 1 }
        for (preference in preferences) cleanup.retireOwned("scoped preference", preference) { it }
        cleanup.retireOwned("owned root", root) { true }
    }

    private enum class SourceWrite { NOT_OPENED, UNRESOLVED, CLOSED_INCOMPLETE, COMPLETE }

    private class SourceRow(val name: String) {
        val mime = "image/png"
        private val columns = arrayOf(
            BaseColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.IS_PENDING
        )

        fun requirePendingIdentity(resolver: ContentResolver, uri: Uri): Long {
            val id = ContentUris.parseId(uri)
            check(id >= 0)
            requireNotNull(resolver.query(uri, columns, null, null, null)) {
                "Portrait pending row could not be queried"
            }.use { row ->
                check(row.moveToFirst() && !row.isNull(0) && row.getLong(0) == id &&
                    row.getString(1) == name && row.getString(2) == mime && row.getInt(3) == 1 &&
                    !row.moveToNext()) { "Portrait pending row identity changed" }
            }
            return id
        }

        fun deletePending(resolver: ContentResolver, uri: Uri, id: Long): Int =
            resolver.delete(uri, columns.joinToString(" AND ") { "$it=?" }, arrayOf(id.toString(), name, mime, "1"))

        fun renamePendingForControl(resolver: ContentResolver, uri: Uri, id: Long, newName: String): Int =
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) },
                columns.joinToString(" AND ") { "$it=?" }, arrayOf(id.toString(), name, mime, "1"))
    }

    private fun available(node: SemanticsNode) = SemanticsProperties.Disabled !in node.config &&
        SemanticsActions.OnClick in node.config && node.config[SemanticsActions.OnClick].action != null

    private fun selected(node: SemanticsNode) =
        SemanticsProperties.Selected in node.config && node.config[SemanticsProperties.Selected]

    private class Contact(val node: SemanticsNode, val parent: SemanticsNode, val hit: Rect) {
        val id = node.id
        val layout = node.layoutInfo
        val parentId = parent.id
        val parentLayout = parent.layoutInfo
        val bounds = node.boundsInRoot
        val clip = parent.boundsInRoot
        fun placed() = layout.coordinates.isAttached && layout.isPlaced &&
            parentLayout.coordinates.isAttached && parentLayout.isPlaced
        fun unchanged(next: Contact): Boolean =
            next.id == id && next.layout === layout &&
                next.parentId == parentId && next.parentLayout === parentLayout &&
                next.bounds == bounds && next.clip == clip && next.hit == hit
    }

    private fun reachable(hit: Rect, density: Float) =
        hit.width + 1f >= 48f * density && hit.height + 1f >= 48f * density

    private fun measuredRow(measured: Int, visible: Float, density: Float) =
        measured + 1f >= 48f * density && visible + 1f >= 48f * density

    @Test fun portraitParagraphKeepsToolsAndViewportAcrossResizeAndUndo() {
        runPortraitParagraph()
    }

    @Test fun portraitRetirementRefusesReplacedFixtureRoot() = runPortraitParagraph(replaceRoot = true)

    @Test fun portraitPendingPngMatchingPredicateRemovesRow() = pendingPngControl(stale = false)

    @Test fun portraitPendingPngStalePredicateKeepsRowAndBytes() = pendingPngControl(stale = true)

    @Suppress("DEPRECATION")
    private fun providerStamp(): String {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val authority = requireNotNull(MediaStore.Images.Media.EXTERNAL_CONTENT_URI.authority)
        val info = requireNotNull(target.packageManager.resolveContentProvider(authority, 0))
        val installed = target.packageManager.getPackageInfo(info.packageName, 0)
        return "api=${Build.VERSION.SDK_INT} provider=${info.packageName} " +
            "version=${installed.versionName} versionCode=${installed.longVersionCode}"
    }

    private fun digestControlBytes(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun pendingPngControl(stale: Boolean) {
        val provider = providerStamp()
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val original = SourceRow("gz-portrait-control-${UUID.randomUUID()}.png")
        val replacement = SourceRow("gz-portrait-stale-${UUID.randomUUID()}.png")
        val bytes = ByteArrayOutputStream().also { output ->
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.DKGRAY)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, original.name)
                put(MediaStore.MediaColumns.MIME_TYPE, original.mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        val budget = Cleanup(null, System.nanoTime())
        fun exactPng() = requireNotNull(resolver.openInputStream(uri)).use { input ->
            val actual = ByteArray(bytes.size)
            java.io.DataInputStream(input).readFully(actual)
            check(input.read() < 0)
            assertArrayEquals(bytes, actual)
            actual
        }
        val id = budget.measure("minted control row") { original.requirePendingIdentity(resolver, uri) }
        budget.measure("minted control bytes") { exactPng() }
        val changed = if (stale) {
            budget.measure("rename exactly the minted control row") {
                assertEquals(1, original.renamePendingForControl(resolver, uri, id, replacement.name))
            }
            budget.measure("verify the renamed control row") {
                assertEquals(id, replacement.requirePendingIdentity(resolver, uri))
            }
            budget.measure("verify the renamed control PNG") { exactPng() }
            replacement
        } else null
        val count = budget.measure("apply original guarded image-item delete") {
            original.deletePending(resolver, uri, id)
        }
        if (changed != null) {
            assertEquals(0, count)
            val observed = budget.measure("read surviving stale-control row") {
                changed.requirePendingIdentity(resolver, uri)
            }
            assertEquals(id, observed)
            val surviving = budget.measure("read surviving stale-control PNG") { exactPng() }
            Log.i("GzPortraitAdverse", "$provider stale uri=$uri id=$id minted=${original.name} " +
                "observed=${changed.name} mime=${changed.mime} pending=1 deleted=$count " +
                "bytes=${surviving.size} sha256=${digestControlBytes(surviving)}")
            budget.measure("retire independently verified synthetic row") {
                assertEquals(1, changed.deletePending(resolver, uri, observed))
            }
        } else {
            assertEquals(1, count)
            val rows = budget.measure("confirm exact matching row is absent") {
                requireNotNull(resolver.query(uri, arrayOf(BaseColumns._ID), null, null, null)).use { it.count }
            }
            assertEquals(0, rows)
            Log.i("GzPortraitAdverse", "$provider matching uri=$uri id=$id minted=${original.name} " +
                "mime=${original.mime} pending=1 deleted=$count remainingRows=$rows sha256=${digestControlBytes(bytes)}")
        }
    }


    @Test fun portraitRetirementRecordsTimelyProducerFailure() = checkProducerFailureReceipt(late = false)

    @Test fun portraitRetirementRejectsLateFailureReceiptReturn() = checkProducerFailureReceipt(late = true)

    private class ProducerFailureProbe(val late: Boolean) {
        val first = AssertionError("Portrait failure-bearing receipt control primary")
        val producerFailure = IllegalStateException("Portrait admitted restore producer control failure")
        val callbackReached = AtomicBoolean()
        var receiptNs: Long? = null
        var returnNs: Long? = null
        var storageEntered = false
        var sourceRetired = false
        var rootRetired = false

        fun onRestoreStage(stage: String) {
            if (stage == "Editor marked ready") {
                check(callbackReached.compareAndSet(false, true))
                throw CancellationException("Portrait enrolled restore cancellation").also {
                    it.initCause(producerFailure)
                }
            }
        }

        fun receipt(settlement: PhotoEditorProducerLifetime.Settlement, cleanup: Cleanup) {
            check(settlement.failures.singleOrNull() === producerFailure) {
                "Portrait terminal receipt did not carry the exact restore failure"
            }
            receiptNs = cleanup.elapsedNs()
            if (late) cleanup.holdControlReturnUntilDeadline()
            returnNs = cleanup.elapsedNs()
        }
    }

    private fun checkProducerFailureReceipt(late: Boolean) {
        val provider = providerStamp()
        val probe = ProducerFailureProbe(late)
        val failure = runCatching { runPortraitParagraph(producerProbe = probe) }.exceptionOrNull()
        assertSame("Portrait route failure must remain primary", probe.first, failure)
        assertTrue(probe.callbackReached.get())
        val suppressed = probe.first.suppressed
        assertEquals("Exact Portrait retirement failures", if (late) 2 else 1, suppressed.size)
        assertEquals("Exact producer cause appears once", 1, suppressed.count { it === probe.producerFailure })
        assertNull(probe.producerFailure.cause)
        assertTrue(probe.producerFailure.suppressed.isEmpty())
        val receiptNs = requireNotNull(probe.receiptNs)
        val returnNs = requireNotNull(probe.returnNs)
        assertTrue(receiptNs < 15_000_000_000L)
        assertEquals(!late, probe.storageEntered)
        assertEquals(!late, probe.sourceRetired)
        assertEquals(!late, probe.rootRetired)
        if (late) {
            val deadline = suppressed.single { it !== probe.producerFailure }
            assertEquals(IllegalStateException::class.java, deadline.javaClass)
            assertNull(deadline.cause)
            assertTrue(deadline.suppressed.isEmpty())
            val deadlineNs = Regex("Portrait retirement deadline at after same-owner terminal receipt elapsedNs=([0-9]+)")
                .matchEntire(deadline.message.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
            assertTrue("Expected exact overdue terminal-receipt return, observed $deadline",
                deadlineNs != null && deadlineNs >= returnNs && deadlineNs >= 15_000_000_000L)
        }
        assertEquals(late, returnNs >= 15_000_000_000L)
        Log.i("GzPortraitAdverse", "$provider late=$late firstPreserved=true sameProducerFailure=true " +
            "receiptNs=$receiptNs returnNs=$returnNs storage=${probe.storageEntered} " +
            "sourceRetired=${probe.sourceRetired} rootRetired=${probe.rootRetired}")
    }


    private suspend fun <R : Any, L : Any> readActiveOwner(
        budget: Budget,
        missingActive: String,
        recover: suspend () -> NativeWorkResult<R?>,
        load: suspend (R) -> NativeWorkResult<L>,
        matchesRef: (L, R) -> Boolean,
        describeRef: (R) -> String,
        describeLoaded: (L) -> String,
    ): L? {
        suspend fun active(stage: String): R? = when (val result = budget.readOwnerStage(
            stage,
            describe = { ref: R? -> "active=${ref?.let(describeRef) ?: "none"}" },
            read = recover
        )) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> error("Catalog failed at $stage: ${result.reason}")
        }
        val ref = active("recover active before load")
        if (ref == null) {
            budget.sample(false, missingActive)
            return null
        }
        return when (val result = budget.readOwnerStage(
            "load active record", describe = describeLoaded, read = { load(ref) }
        )) {
            is NativeWorkResult.Ok -> {
                val loaded = result.value
                // A readable draft does not establish that its record is still active.
                if (matchesRef(loaded, ref) && active("recheck active after load") == ref) loaded else {
                    budget.sample(false, "active ref changed during load")
                    null
                }
            }
            is NativeWorkResult.Failed -> {
                budget.sample(false, "load failed=${result.reason}")
                check(result.reason == NativeWorkFailure.STALE) { "Active load failed: ${result.reason}" }
                null
            }
        }
    }

    private suspend fun awaitPortraitTerminalReceipt(
        cleanup: Cleanup,
        lifetime: PhotoEditorProducerLifetime,
        lastSafe: PhotoEditorProducerLifetime.State,
        holdDelivery: (suspend () -> Unit)? = null,
    ): PhotoEditorProducerLifetime.Settlement {
        val enclosing = requireNotNull(currentCoroutineContext()[Job])
        var delivered = false
        try {
            val returned = withTimeout(cleanup.remainingMillis("same-owner terminal receipt")) {
                val receipt = lifetime.awaitSettlement()
                receipt.failures.forEach(cleanup::record)
                // Only the separate controls hold delivery, outside the producer monitor.
                holdDelivery?.invoke()
                receipt
            }
            delivered = true
            cleanup.remainingMillis("after same-owner terminal receipt")
            return returned
        } catch (failure: Throwable) {
            val outcome = when {
                failure is CancellationException && !enclosing.isActive ->
                    "enclosing cancellation or coincident local expiry"
                failure is TimeoutCancellationException -> "local expiry with enclosing scope active"
                failure is CancellationException -> "cancellation with active enclosing scope, origin unresolved"
                delivered -> "delivered receipt returned at or after deadline"
                else -> "terminal receipt failure"
            }
            failure.addSuppressed(AssertionError(
                "Portrait phase=same-owner terminal receipt outcome=$outcome lastSafe=$lastSafe"
            ))
            throw failure
        }
    }

    @Test fun portraitOwnerReadStagesRetainFirstRefusalAndRejectLateReturns() = runBlocking {
        val limit = 15_000_000_000L
        var elapsed = 0L
        fun budget() = Budget("Portrait owner read control", limit) { elapsed }
        val calls = mutableListOf<String>()
        suspend fun read(
            clock: Budget,
            recover: suspend () -> NativeWorkResult<String?>,
            load: suspend (String) -> NativeWorkResult<String>,
        ): String? = readActiveOwner(clock, "no active ref control",
            recover = { calls += "recover"; recover() },
            load = { ref -> calls += "load"; load(ref) },
            matchesRef = { loaded, ref -> loaded == ref },
            describeRef = { it }, describeLoaded = { "ref=$it" })

        val lateFirst = budget()
        val firstFailure = runCatching {
            read(lateFirst, { elapsed = limit; NativeWorkResult.Ok("owned") }, { error("late first load") })
        }.exceptionOrNull()
        assertTrue(firstFailure is AssertionError)
        assertEquals(listOf("recover"), calls)
        assertTrue(lateFirst.details().contains("recover active before load returned late"))
        assertTrue(lateFirst.details().contains("last timely owner read=no stage returned in time"))

        elapsed = 0
        calls.clear()
        val lateLoad = budget()
        val loadFailure = runCatching {
            read(lateLoad, { elapsed = limit - 1; NativeWorkResult.Ok("owned") },
                { elapsed = limit; NativeWorkResult.Ok(it) })
        }.exceptionOrNull()
        assertTrue(loadFailure is AssertionError)
        assertEquals(listOf("recover", "load"), calls)
        assertTrue(lateLoad.details().contains("load active record returned late"))
        assertTrue(lateLoad.details().contains("last timely owner read=recover active before load returned active=owned"))

        elapsed = 0
        calls.clear()
        val refused = budget()
        val refusedFailure = runCatching {
            read(refused, { NativeWorkResult.Failed(NativeWorkFailure.STORAGE) }, { error("refused first load") })
        }.exceptionOrNull()
        assertTrue(refusedFailure is IllegalStateException)
        assertEquals(listOf("recover"), calls)
        assertTrue(refused.details().contains("recover active before load returned failure=STORAGE"))

        calls.clear()
        val prior = budget()
        assertNull(read(prior, { NativeWorkResult.Ok(null) }, { error("absent first load") }))
        val thrown = IllegalStateException("Prompt load control failure")
        val observed = runCatching { read(prior, { NativeWorkResult.Ok("owned") }, { throw thrown }) }
            .exceptionOrNull()
        assertSame(thrown, observed)
        assertEquals(listOf("recover", "recover", "load"), calls)
        assertTrue(prior.details().contains("first refusal=match=false no active ref control"))
        assertTrue(prior.details().contains("load active record threw IllegalStateException"))

        elapsed = 0
        calls.clear()
        val timely = budget()
        assertEquals("owned", read(timely, { elapsed = limit - 1; NativeWorkResult.Ok("owned") },
            { NativeWorkResult.Ok(it) }))
        assertEquals(listOf("recover", "load", "recover"), calls)
        assertTrue(timely.details().contains("last timely owner read=recheck active after load returned active=owned"))
    }

    @Test fun portraitTerminalReceiptLocalAndEnclosingExpiryKeepLaterGatesClosed() = runBlocking {
        fun settledToken(producerFailure: Throwable? = null): PhotoEditorProducerLifetime {
            val lifetime = PhotoEditorProducerLifetime()
            val mount = lifetime.newMount()
            val job = Job()
            mount.commit(job)
            mount.seal()
            val completed = if (producerFailure == null) job.complete() else job.completeExceptionally(
                CancellationException("Portrait terminal boundary control").also { it.initCause(producerFailure) }
            )
            check(completed)
            return lifetime
        }
        val expected = PhotoEditorProducerLifetime.State(mounted = true, sealed = true, pendingJobs = 0)
        val timely = settledToken()
        assertEquals(expected, timely.state())
        assertTrue(awaitPortraitTerminalReceipt(Cleanup(null, System.nanoTime()), timely, expected).failures.isEmpty())

        val cutoff = 15_000_000_000L
        for (returnNs in listOf(cutoff - 1L, cutoff, cutoff + 1L)) {
            var clock = 0L
            val primary = AssertionError("Portrait terminal boundary control primary")
            val producerFailure = IllegalStateException("Portrait boundary producer failure")
            val lifetime = settledToken(producerFailure)
            val lastSafe = lifetime.state()
            val cleanup = Cleanup(primary, 0L) { clock }
            var laterGates = 0
            val result = runCatching {
                val receipt = awaitPortraitTerminalReceipt(cleanup, lifetime, lastSafe) { clock = returnNs }
                laterGates++
                receipt
            }
            assertEquals(expected, lastSafe)
            if (returnNs < cutoff) {
                assertSame(producerFailure, result.getOrThrow().failures.single())
                assertEquals(1, laterGates)
                assertSame(producerFailure, primary.suppressed.single())
            } else {
                val failure = requireNotNull(result.exceptionOrNull())
                assertEquals(0, laterGates)
                assertEquals(IllegalStateException::class.java, failure.javaClass)
                assertEquals("Portrait retirement deadline at after same-owner terminal receipt elapsedNs=$returnNs",
                    failure.message)
                assertEquals("Portrait phase=same-owner terminal receipt " +
                    "outcome=delivered receipt returned at or after deadline lastSafe=$lastSafe",
                    failure.suppressed.single().message)
                assertSame(producerFailure, primary.suppressed.single())
                cleanup.record(failure)
                assertEquals(2, primary.suppressed.size)
                assertSame(producerFailure, primary.suppressed[0])
                assertSame(failure, primary.suppressed[1])
            }
        }

        for (parentExpires in listOf(false, true)) {
            val lifetime = settledToken()
            val lastSafe = lifetime.state()
            assertEquals(expected, lastSafe)
            // The local case uses the end of its original monotonic budget.
            val start = System.nanoTime() - (if (parentExpires) 0L else 13_000_000_000L)
            val cleanup = Cleanup(null, start)
            val delivery = CompletableDeferred<Unit>()
            var entered = false
            var laterGates = 0
            var caught: Throwable? = null
            suspend fun awaitAndAdmit() {
                try {
                    awaitPortraitTerminalReceipt(cleanup, lifetime, lastSafe) {
                        entered = true
                        delivery.await()
                    }
                    laterGates++
                } catch (failure: Throwable) {
                    caught = failure
                    throw failure
                }
            }
            try {
                val outcome = runCatching {
                    if (parentExpires) withTimeout(1_000L) { awaitAndAdmit() } else awaitAndAdmit()
                }.exceptionOrNull()
                assertTrue(entered)
                assertTrue(outcome is TimeoutCancellationException)
                assertEquals(0, laterGates)
                val exact = requireNotNull(caught)
                val diagnosis = exact.suppressed.single().message.orEmpty()
                val kind = if (parentExpires) "enclosing cancellation or coincident local expiry"
                    else "local expiry with enclosing scope active"
                assertEquals("Portrait phase=same-owner terminal receipt outcome=$kind lastSafe=$lastSafe", diagnosis)
            } finally {
                delivery.complete(Unit)
            }
            assertEquals(0, laterGates)
        }
    }

    @Test fun portraitRetirementRequiresEveryDependencyReceipt() {
        data class Record(
            val name: String, val source: String, val document: String,
            val linked: String? = null, val proof: String? = null
        )
        val recorded = Record("Portrait", "minted PNG", "original")
        val cutoff = 15_000_000_000L

        class ReceiptControl {
            val calls = mutableListOf<String>()
            var time = 0L
            var expireAt: String? = null
            var throwAt: String? = null
            var observed: Record? = recorded
            var named: NamedRetirement = recordedNamed(recorded) { stage("named", observed) }
            var sourceOwned = true
            var rowsRemoved = 1
            var rowAbsent = true
            var preferenceRemoved = true
            var preferenceAbsent = true
            val primary = AssertionError("Original Portrait failure")
            val earlier = IllegalArgumentException("Earlier Portrait refusal")
            val thrown = IllegalStateException("Exact dependency failure")

            fun <T> stage(name: String, result: T): T {
                calls += name
                if (name == throwAt) throw thrown
                if (name == expireAt) time = cutoff
                return result
            }

            fun run(
                expected: List<String>, refused: Boolean = true, exact: Throwable? = null,
                routeFailed: Boolean = true,
            ) {
                if (routeFailed) primary.addSuppressed(earlier)
                val cleanup = Cleanup(primary.takeIf { routeFailed }, 0L) { time }
                val ok = cleanup.attempt {
                    retireDependencies(
                        cleanup, named,
                        if (sourceOwned) OwnedRemoval(
                            { stage("row delete", rowsRemoved) }, { stage("row absence", rowAbsent) },
                            { stage("row confirmed", Unit) }
                        ) else null,
                        listOf(
                            OwnedRemoval({ stage("first pref delete", preferenceRemoved) },
                                { stage("first pref absence", preferenceAbsent) }, { stage("first pref confirmed", Unit) }),
                            OwnedRemoval({ stage("second pref delete", true) },
                                { stage("second pref absence", true) }, { stage("second pref confirmed", Unit) })
                        ),
                        OwnedRemoval({ stage("root delete", Unit) }, { stage("root absence", true) },
                            { stage("root confirmed", Unit) })
                    )
                }
                assertEquals(!refused, ok)
                assertEquals(expected, calls)
                if (!routeFailed) {
                    assertSame(exact, runCatching { cleanup.finish() }.exceptionOrNull())
                    return
                }
                cleanup.finish()
                assertSame(earlier, primary.suppressed.first())
                assertEquals(if (refused) 2 else 1, primary.suppressed.size)
                if (exact != null) assertSame(exact, primary.suppressed.last())
                if (expireAt != null) {
                    assertTrue(primary.suppressed.last().message.orEmpty().contains("Portrait retirement deadline"))
                    assertEquals(cutoff, time)
                }
            }
        }

        val healthy = listOf("named", "row delete", "row absence", "row confirmed",
            "first pref delete", "first pref absence", "first pref confirmed",
            "second pref delete", "second pref absence", "second pref confirmed",
            "root delete", "root absence", "root confirmed")
        fun through(stage: String) = healthy.take(healthy.indexOf(stage) + 1)

        ReceiptControl().run(healthy, refused = false)
        ReceiptControl().apply { named = NamedRetirement.Unattempted }.run(healthy.drop(1), refused = false)
        ReceiptControl().apply {
            sourceOwned = false
            named = NamedRetirement.Unattempted
        }.run(healthy.drop(4), refused = false)
        ReceiptControl().apply { named = NamedRetirement.Attempted }.run(emptyList())
        ReceiptControl().apply { sourceOwned = false }.run(emptyList())
        for (changed in listOf(null, recorded.copy(name = "other"), recorded.copy(source = "other PNG"),
            recorded.copy(document = "changed but still uses the minted PNG"), recorded.copy(linked = "foreign"),
            recorded.copy(proof = "foreign"))) {
            ReceiptControl().apply { observed = changed }.run(through("named"))
        }
        for (count in listOf(0, 2)) {
            ReceiptControl().apply { rowsRemoved = count }.run(through("row delete"))
        }
        ReceiptControl().apply { rowAbsent = false }.run(through("row absence"))
        val failedQuery = ReceiptControl().apply { throwAt = "row absence" }
        failedQuery.run(through("row absence"), exact = failedQuery.thrown, routeFailed = false)
        ReceiptControl().apply { preferenceRemoved = false }.run(through("first pref delete"))
        ReceiptControl().apply { preferenceAbsent = false }.run(through("first pref absence"))
        for (stage in listOf("named", "row delete", "row absence", "first pref delete", "first pref absence",
            "second pref absence", "root delete", "root absence")) {
            val failed = ReceiptControl().apply { throwAt = stage }
            failed.run(through(stage), exact = failed.thrown)
            ReceiptControl().apply { expireAt = stage }.run(through(stage))
        }
    }

    private fun runPortraitParagraph(replaceRoot: Boolean = false, producerProbe: ProducerFailureProbe? = null) {
        val bytes = ByteArrayOutputStream().also { output ->
            val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.DKGRAY)
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                image.recycle()
            }
        }.toByteArray()
        val paragraph = TextParagraph()
        val caption = TextOverlay(content = "First line\nSecond line", paragraph = paragraph)
        val original = EditDocument(creative = CreativeDocument(text = listOf(caption)))
        val moved = original.copy(creative = original.creative.copy(text = listOf(
            caption.copy(paragraph = paragraph.copy(verticalAlignment = TextVerticalAlignment.BOTTOM))
        )))
        val name = "Portrait paragraph"
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        var root: Path? = null
        var rootIdentity: android.system.StructStat? = null
        var cacheIdentity: android.system.StructStat? = null
        val prefs = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val lifetime = PhotoEditorProducerLifetime()
        var launchStarted = false
        var scenarioToClose: ActivityScenario<MainActivity>? = null
        var opening: MainActivity? = null
        var exposing = false
        var installed = false
        val mounted = AtomicBoolean()
        var workspace: RegularDngWorkspace? = null
        var inserting = false
        var owned: Uri? = null
        var sourceWrite = SourceWrite.NOT_OPENED
        val sourceRow = SourceRow("gz-r05-portrait-paragraph-${UUID.randomUUID()}.png")
        var namedRetirement: NamedRetirement = NamedRetirement.Unattempted
        var first: Throwable? = null
        var unwindNs: Long? = null
        val scoped = object : ContextWrapper(target) {
            override fun getSharedPreferences(key: String, mode: Int): android.content.SharedPreferences {
                check(key.startsWith(requireNotNull(root).fileName.toString() + "-") && File(key).name == key)
                prefs += key
                return super.getSharedPreferences(key, mode)
            }

            override fun deleteSharedPreferences(name: String): Boolean =
                error("Portrait preferences can only be deleted during controlled retirement")
        }
        try {
            val directory = Files.createTempDirectory(target.cacheDir.toPath(), "r05-dng-route-")
            root = directory
            check(directory.parent == target.cacheDir.toPath() && Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            cacheIdentity = android.system.Os.lstat(directory.parent.toString())
            rootIdentity = android.system.Os.lstat(directory.toString())
            val fixture = RegularDngWorkspace(scoped, directory.toFile())
            workspace = fixture
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, sourceRow.name)
                put(MediaStore.MediaColumns.MIME_TYPE, sourceRow.mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            inserting = true
            val inserted = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            owned = inserted
            inserting = false
            val source = requireNotNull(inserted)
            sourceWrite = SourceWrite.UNRESOLVED
            val output = resolver.openOutputStream(source, "wt")
            if (output == null) {
                sourceWrite = SourceWrite.NOT_OPENED
                error("Portrait source output stream absent")
            }
            var bytesWritten = false
            object : java.io.Closeable {
                override fun close() {
                    output.close()
                    sourceWrite = if (bytesWritten) SourceWrite.COMPLETE else SourceWrite.CLOSED_INCOMPLETE
                }
            }.use {
                output.write(bytes)
                bytesWritten = true
            }
            val seedBytes = fixture.read(source)
            val seedDigest = digestControlBytes(bytes)
            val observedDigest = digestControlBytes(seedBytes)
            assertArrayEquals("Portrait minted PNG bytes differ at $source expectedSHA=$seedDigest observedSHA=$observedDigest",
                bytes, seedBytes)
            assertEquals("Portrait minted PNG digest", seedDigest, observedDigest)
            namedRetirement = NamedRetirement.Attempted
            assertTrue("Write the isolated named Portrait fixture", ProjectStore.save(fixture.storage, name, source, original))
            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name)) {
                "Read back the exact named Portrait fixture"
            }
            check(named.project.name == name) { "Portrait named seed name differs" }
            check(named.content.image == source) { "Portrait named seed URI differs from the minted PNG $source" }
            check(named.content.document == original) { "Portrait named seed document differs" }
            check(named.content.linkedWork == null) { "Portrait named seed unexpectedly has linked work" }
            check(named.content.ordinaryOriginalProof == null) { "Portrait named seed unexpectedly has an ordinary original proof" }
            namedRetirement = recordedNamed(named) { ProjectStore.loadNamed(fixture.storage, name) }
            if (producerProbe != null) {
                val seeded = runBlocking { fixture.store.acknowledge(0, active = null) }
                check(seeded is NativeWorkResult.Ok && seeded.value.active == null && fixture.store.hasRecoveryRecord()) {
                    "Portrait failure control needs a private blank native recovery record"
                }
            }
            val pickers = RegularDngPickers()
            val roomy = mutableStateOf(false)
            launchStarted = true
            val opened = ActivityScenario.launch(MainActivity::class.java)
            scenarioToClose = opened
            opened.let { scenario ->
                lateinit var activity: MainActivity
                var density = 0f
                scenario.onActivity { host ->
                    activity = host
                    opening = host
                    val isolated = object : ContextWrapper(host) {
                        override fun getFilesDir() = fixture.storage.filesDir
                        override fun getCacheDir() = fixture.storage.cacheDir
                        override fun getSharedPreferences(key: String, mode: Int) =
                            fixture.storage.getSharedPreferences(key, mode)

                        override fun deleteSharedPreferences(name: String): Boolean =
                            scoped.deleteSharedPreferences(name)
                    }
                    exposing = true
                    host.setContent {
                        DisposableEffect(host) {
                            mounted.set(true)
                            onDispose { mounted.set(false) }
                        }
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                            BoxWithConstraints(Modifier.fillMaxSize().testTag("paragraph-safe"),
                                contentAlignment = Alignment.Center) {
                                val height = if (roomy.value) 760.dp else 478.dp
                                val scale = if (roomy.value) minOf(1f, (maxHeight - 2.dp) / height) else 1f
                                val measured = LocalDensity.current.density * scale
                                SideEffect { density = measured }
                                CompositionLocalProvider(
                                    LocalContext provides isolated,
                                    LocalActivityResultRegistryOwner provides pickers,
                                    LocalDensity provides Density(measured, fontScale = 1f)
                                ) {
                                    MaterialTheme(colorScheme = darkColorScheme()) {
                                        Box(Modifier.requiredSize(320.dp, height).testTag("paragraph-host")) {
                                            PhotoEditorScreen(
                                                recoverStandaloneRegular = true,
                                                producerLifetime = lifetime,
                                                onNativeRestoreStage = producerProbe?.let { it::onRestoreStage }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    installed = true
                }
                if (producerProbe != null) {
                    compose.waitUntil(15_000) { producerProbe.callbackReached.get() }
                    compose.runOnIdle { check(mounted.get()) }
                    throw producerProbe.first
                }
                val host = compose.onNodeWithTag("paragraph-host")
                val safe = compose.onNodeWithTag("paragraph-safe")
                fun bounds(node: SemanticsNodeInteraction) = node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                var mountedHost: SemanticsNode? = null
                fun current(): SemanticsNode {
                    val outer = host.assertIsDisplayed().fetchSemanticsNode()
                    val previous = mountedHost
                    check(mounted.get() && activity === opening && !activity.isFinishing && !activity.isDestroyed &&
                        activity.window.decorView.isAttachedToWindow && outer.layoutInfo.isAttached)
                    check(previous == null || (previous.id == outer.id && previous.layoutInfo === outer.layoutInfo))
                    mountedHost = outer
                    val visible = outer.boundsInRoot
                    val usable = bounds(safe)
                    check(visible.intersect(usable) == visible) { "Host $visible outside safe area $usable" }
                    assertEquals(320f * density, visible.width, 1f)
                    assertEquals((if (roomy.value) 760f else 478f) * density, visible.height, 1f)
                    return outer
                }
                fun ancestor(node: SemanticsNode, parent: SemanticsNode) =
                    generateSequence(node.parent) { it.parent }.any {
                        it.id == parent.id && it.layoutInfo === parent.layoutInfo
                    }
                fun checkPeers(control: SemanticsNode, peers: List<SemanticsNode>, hit: Rect, clip: Rect) {
                    check(peers.count { it.id == control.id } == 1)
                    for (other in peers) {
                        if (other.id == control.id || !other.layoutInfo.isAttached) continue
                        val adjacent = other.touchBoundsInRoot.intersect(clip)
                        check(adjacent.isEmpty || !adjacent.overlaps(hit)) {
                            "Overlapping controls ${control.id} $hit and ${other.id} $adjacent"
                        }
                    }
                }
                fun openingAction(
                    phase: String, matcher: SemanticsMatcher, owner: SemanticsMatcher,
                    reveal: Boolean, touch: Boolean
                ) = bounded(phase) { budget ->
                    val targetNode = compose.onNode(matcher)
                    var scrolled = !reveal
                    fun measure(): Contact? {
                        val outer = current()
                        val matches = compose.onAllNodes(matcher).fetchSemanticsNodes()
                        val node = matches.singleOrNull()
                        val parent = node?.let { generateSequence(it.parent) { p -> p.parent }
                            .firstOrNull { p -> owner.matches(p) } }
                        val attached = node?.layoutInfo?.isAttached == true
                        val enabled = node != null && available(node)
                        val ready = node != null && attached && parent != null && parent.layoutInfo.isAttached &&
                            enabled && scrolled && targetNode.isDisplayed()
                        val terms = "matches=${matches.size}/1 id=${node?.id} owner=${parent?.id} " +
                            "host=${outer.id} attached=$attached enabled=$enabled revealed=$scrolled"
                        if (!budget.sample(ready, terms)) {
                            check(matches.size <= 1) { "Ambiguous $phase" }
                            if (node != null && parent != null && attached && !scrolled) {
                                budget.checkTime("before reveal")
                                targetNode.performScrollTo()
                                scrolled = true
                            }
                            return null
                        }
                        val receiver = requireNotNull(node)
                        val boundary = requireNotNull(parent)
                        val clip = boundary.boundsInRoot
                        val hit = receiver.touchBoundsInRoot.intersect(clip)
                        check(hit.contains(receiver.boundsInRoot.center) && !receiver.boundsInRoot.isEmpty)
                        val peers = compose.onAllNodes(hasClickAction() and hasAnyAncestor(owner)).fetchSemanticsNodes()
                        checkPeers(receiver, peers, hit, clip)
                        return Contact(receiver, boundary, hit)
                    }
                    var ready: Contact? = null
                    compose.waitUntil(15_000) {
                        ready = measure()
                        ready != null
                    }
                    compose.waitForIdle()
                    check(requireNotNull(ready).unchanged(requireNotNull(measure()))) { "$phase changed before contact" }
                    budget.checkTime("before contact")
                    if (touch) targetNode.performTouchInput { click(center) } else targetNode.performClick()
                }
                openingAction("Options", hasTestTag("workspace-options") and hasText("Options"),
                    hasTestTag("paragraph-host"), reveal = false, touch = true)
                openingAction("Open command", hasTestTag("workspace-command-open_project") and hasText("Open project…"),
                    isPopup(), reveal = true, touch = true)
                openingAction("Named row", hasText(name, substring = false),
                    isDialog(), reveal = true, touch = false)
                openingAction("Open confirmation", hasText("Open project", substring = false),
                    isDialog(), reveal = false, touch = false)
                fun owner(phase: String, expected: NativeRegularState? = null) = bounded(phase) { budget ->
                    var accepted: NativeRegularState? = null
                    compose.waitUntil(budget.remainingMillis("owner view")) {
                        budget.checkTime("before owner view sample")
                        val outer = current()
                        val strips = compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes()
                        val strip = strips.singleOrNull()
                        val attached = strip != null && strip.layoutInfo.isAttached && ancestor(strip, outer)
                        val loaded = runBlocking {
                            withTimeout(budget.remainingMillis("owner store sequence")) {
                                readActiveOwner(budget, "no active ref host=${outer.id} strips=${strips.size}/1",
                                    recover = {
                                        when (val catalog = fixture.store.recover()) {
                                            is NativeWorkResult.Ok -> NativeWorkResult.Ok(catalog.value.active?.ref)
                                            is NativeWorkResult.Failed -> catalog
                                        }
                                    },
                                    load = fixture.store::load,
                                    matchesRef = { work, ref -> work.ref == ref },
                                    describeRef = { it.id },
                                    describeLoaded = { "ref=${it.ref.id} mode=${it.state.mode}" })
                            }
                        } ?: return@waitUntil false
                        val state = loaded.state
                        val actual = state.regular
                        val route = state.mode == NativeWorkMode.REGULAR && state.pro == null && state.link == null
                        val summary = "mode=${state.mode}/REGULAR pro=${state.pro != null} linked=${state.link != null} " +
                            "strips=${strips.size}/1 attached=$attached"
                        if (actual == null) return@waitUntil budget.sample(false, "$summary missing regular state")
                        // The first accepted disk record supplies its identity. The mounted-strip check is separate.
                        // This unverified named OPEN_PROJECT entry does not publish a PICK_PHOTO original proof.
                        val wanted = expected ?: NativeRegularState(
                            ownerId = actual.ownerId, sourceId = actual.ownerId, sourceRevision = 0L,
                            contentRevision = 1L, uri = source, document = original, entry = original, clean = original,
                            reset = EditDocument(), history = EditHistory(), savedRef = named.project, precision = null,
                            precisionFormat = RegularPrecisionFormat.PNG16, ordinaryOriginalProof = null
                        )
                        val sameOwner = state.id == loaded.ref.id && state.id == actual.ownerId &&
                            actual.ownerId.isNotBlank() && actual.ownerId == wanted.ownerId
                        val sameSource = actual.uri == source && actual.savedRef == named.project &&
                            actual.sourceId == wanted.sourceId && actual.sourceRevision == wanted.sourceRevision
                        val revision = actual.contentRevision == wanted.contentRevision
                        val document = actual.document == wanted.document
                        val sameProof = actual.ordinaryOriginalProof == wanted.ordinaryOriginalProof
                        val matches = actual == wanted
                        val terms = "$summary nativeIdentity=$sameOwner source=$sameSource " +
                            "revision=${actual.contentRevision}/${wanted.contentRevision} document=$document " +
                            "alignment=${actual.document.creative.text.singleOrNull()?.paragraph?.verticalAlignment}/" +
                            "${wanted.document.creative.text.single().paragraph?.verticalAlignment} " +
                            "viewport=${actual.viewport}/${wanted.viewport} history=${actual.history == wanted.history} " +
                            "undo=${actual.history.undo.size}/${wanted.history.undo.size} " +
                            "redo=${actual.history.redo.size}/${wanted.history.redo.size} " +
                            "entry=${actual.entry == wanted.entry} clean=${actual.clean == wanted.clean} " +
                            "reset=${actual.reset == wanted.reset} precision=${actual.precision == wanted.precision} " +
                            "format=${actual.precisionFormat}/${wanted.precisionFormat} " +
                            "proof=$sameProof expectedProofAbsent=${wanted.ordinaryOriginalProof == null} " +
                            "actualProofAbsent=${actual.ordinaryOriginalProof == null} exact=$matches"
                        val ok = budget.sample(route && attached && sameOwner && sameSource && matches, terms)
                        check(route && sameOwner && sameSource) { "Unexpected active work in $phase" }
                        check(!revision || document) { "Wrong document at matching revision in $phase" }
                        check(sameProof) { "Wrong ordinary original proof in $phase" }
                        if (ok) accepted = actual
                        ok
                    }
                    current()
                    requireNotNull(accepted)
                }
                val before = owner("Named open")
                assertEquals(original, before.clean)
                assertTrue(before.history.undo.isEmpty() && before.history.redo.isEmpty())
                val controls = compose.onNodeWithTag("regular-portrait-controls")
                val header = compose.onNodeWithTag("regular-portrait-header")
                val footer = compose.onNodeWithTag("regular-portrait-footer")
                val tools = compose.onNodeWithTag("workspace-tools")
                val compare = compose.onNodeWithText("Before", substring = false)
                val collapse = compose.onNodeWithContentDescription("Collapse tools")
                val undo = compose.onNodeWithContentDescription("Undo")
                val alignment = "regular-text-paragraph-vertical-alignment"
                val paragraphRow = "regular-text-controls"
                val bar = compose.onNodeWithTag("workspace-tools-bar")
                val expand = compose.onNodeWithContentDescription("Expand tools")
                val edited = compose.onNodeWithText("Edited", substring = false)
                fun contact(
                    control: SemanticsNodeInteraction, parent: SemanticsNode, clip: Rect,
                    peers: List<SemanticsNode>, expected: Boolean? = null
                ): Contact {
                    val targetNode = control.assertIsDisplayed().fetchSemanticsNode()
                    check(available(targetNode) && targetNode.layoutInfo.isAttached && parent.layoutInfo.isAttached &&
                        ancestor(targetNode, parent))
                    if (expected != null) {
                        check(selected(targetNode) == expected) { "Selected=${selected(targetNode)}/$expected" }
                        if (expected) check(peers.none { it.id != targetNode.id && selected(it) })
                    }
                    val hit = targetNode.touchBoundsInRoot.intersect(clip)
                    val visible = targetNode.boundsInRoot
                    check(reachable(hit, density) && !visible.isEmpty && hit.contains(visible.center) &&
                        visible.intersect(clip) == visible) {
                        "48dp target ${targetNode.id} measured=${targetNode.size} hit=$hit visible=$visible owner=$clip"
                    }
                    checkPeers(targetNode, peers, hit, clip)
                    return Contact(targetNode, parent, hit)
                }
                fun footerContact(
                    control: SemanticsNodeInteraction, collapsed: Boolean = false,
                    comparing: Boolean = false, originalFrame: Boolean = false
                ): Contact {
                    val outer = current()
                    val bottom = if (originalFrame) outer else footer.assertIsDisplayed().fetchSemanticsNode()
                    val row = bar.assertIsDisplayed().fetchSemanticsNode()
                    val clip = bottom.boundsInRoot.intersect(outer.boundsInRoot)
                    val measured = row.boundsInRoot.intersect(clip)
                    check(ancestor(row, bottom) && measuredRow(row.size.height, measured.height, density)) {
                        "Tools row measured=${row.size} visible=$measured owner=$clip density=$density"
                    }
                    val toggle = if (collapsed) expand else collapse
                    val comparison = if (comparing) edited else compare
                    val peers = listOf(comparison, tools, toggle).map { it.assertIsDisplayed().fetchSemanticsNode() }
                    check(peers.map { it.id }.distinct().size == 3 && peers.all { ancestor(it, bottom) })
                    val upper = contact(comparison, bottom, clip, peers)
                    val lower = contact(tools, row, measured, peers)
                    val switch = contact(toggle, row, measured, peers)
                    check(!upper.hit.overlaps(lower.hit) && !upper.hit.overlaps(switch.hit))
                    return when (control) {
                        comparison -> upper
                        tools -> lower
                        toggle -> switch
                        else -> error("Unexpected footer control")
                    }
                }
                fun headerContact(control: SemanticsNodeInteraction): Contact {
                    val outer = current()
                    val parent = header.assertIsDisplayed().fetchSemanticsNode()
                    check(ancestor(parent, outer))
                    val peers = compose.onAllNodes(hasClickAction() and
                        hasAnyAncestor(hasTestTag("regular-portrait-header"))).fetchSemanticsNodes()
                    return contact(control, parent, parent.boundsInRoot.intersect(outer.boundsInRoot), peers)
                }
                fun stable(
                    label: String, budget: Budget, forNative: Boolean = false, measure: () -> Contact
                ): NativeWorkspaceControlAnchor? {
                    val firstContact = measure()
                    budget.sample(true, "revealed id=${firstContact.id} hit=${firstContact.hit}")
                    val anchor = if (forNative) {
                        check(firstContact.placed()) { "Unplaced $label before native contact" }
                        val windowBounds = firstContact.node.boundsInWindow
                        budget.checkTime("before native contact capture")
                        requireNotNull(NativeWorkspaceControlAnchor.capture(
                            activity, firstContact.id, firstContact.layout, windowBounds
                        )) { "Missing focused contact window for $label" }
                    } else null
                    compose.waitForIdle()
                    val lastContact = measure()
                    check(budget.sample(firstContact.unchanged(lastContact) && (!forNative || lastContact.placed()),
                        "id=${lastContact.id} hit=${lastContact.hit} owner=${lastContact.parentId}")) {
                        "Changed $label receiver before contact"
                    }
                    anchor?.checkReceiver(lastContact.id, lastContact.layout, lastContact.node.boundsInWindow)
                    return anchor
                }
                fun touch(label: String, control: SemanticsNodeInteraction, measure: () -> Contact) =
                    bounded(label) { budget ->
                        stable(label, budget, measure = measure)
                        budget.checkTime("before contact")
                        control.performTouchInput { click(center) }
                    }
                fun native(
                    label: String, control: SemanticsNodeInteraction, selection: Boolean?,
                    outer: Budget, anchor: NativeWorkspaceControlAnchor
                ) = bounded("Native $label", 5_000_000_000L) { budget ->
                    budget.sample(true, "enabled=true selection=$selection click=true")
                    nativeWorkspaceControlWithContact(activity, control, label, enabled = true, anchor = anchor,
                        beforeClick = {
                            outer.checkTime("native click")
                            budget.checkTime("native click")
                        }, click = true, selected = selection)
                    outer.checkTime("native return")
                }

                var footerChecked = false
                fun rail(tag: String, index: Int, label: String, tap: Boolean = false, activate: Boolean = false) =
                    bounded("Rail $label") { budget ->
                        val row = compose.onNodeWithTag(tag)
                        fun verticalOwner() = generateSequence(row.fetchSemanticsNode().parent) { it.parent }
                            .firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }
                        val owner = verticalOwner()
                        if (owner == null) {
                            // Reach the old clipped Tools row before relying on the new scroll owner.
                            check(!footerChecked && (tag == "photo-tools" || tag == paragraphRow))
                            row.performScrollToIndex(index)
                        } else {
                            row.performScrollTo().performScrollToIndex(index)
                        }
                        val within = hasAnyAncestor(hasTestTag(tag))
                        val control = compose.onNode(within and hasText(label, substring = false))
                        control.performScrollTo()
                        fun measured(wantSelected: Boolean): Contact {
                            val outer = current()
                            val parent = row.assertIsDisplayed().fetchSemanticsNode()
                            check(ancestor(parent, outer))
                            val peers = compose.onAllNodes(within and hasClickAction()).fetchSemanticsNodes()
                            var clip = parent.boundsInRoot.intersect(outer.boundsInRoot)
                            if (owner != null) {
                                val now = requireNotNull(verticalOwner())
                                check(owner.id == now.id && owner.layoutInfo === now.layoutInfo)
                                if (footerChecked) check(controls.fetchSemanticsNode().id == now.id)
                                clip = clip.intersect(now.boundsInRoot)
                                if (activate) check(now.config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f) {
                                    "Alignment must require vertical travel"
                                }
                            }
                            return contact(control, parent, clip, peers, wantSelected)
                        }
                        val anchor = stable(label, budget, forNative = activate) { measured(!tap && !activate) }
                        budget.checkTime("before contact")
                        if (activate) native(label, control, false, budget, requireNotNull(anchor))
                        if (tap) {
                            control.performTouchInput { click(center) }
                            compose.waitForIdle()
                            if (tag != "photo-tools") {
                                // Paragraph changes a setting in the current, still visible rail.
                                val after = measured(true)
                                budget.sample(true, "selected id=${after.node.id} hit=${after.hit}")
                            } else {
                                // The new deck resets vertical scroll. Its live tab may now be below the clip.
                                val tab = EditTab.entries[index]
                                val cropRow = "crop-transforms"
                                val deckTag = when (tab) {
                                    EditTab.TEXT -> paragraphRow
                                    EditTab.CROP -> cropRow
                                    else -> error("Unexpected portrait tab")
                                }
                                val outer = current()
                                val rail = row.fetchSemanticsNode()
                                val active = verticalOwner()
                                val boundary = active ?: outer
                                val sameOwner = if (owner == null) active == null && !footerChecked else
                                    active != null && active.id == owner.id && active.layoutInfo === owner.layoutInfo &&
                                        ancestor(active, outer)
                                fun live(node: SemanticsNode) = node.layoutInfo.isAttached && node.layoutInfo.isPlaced
                                val matches = compose.onAllNodes(within and hasText(label, substring = false))
                                    .fetchSemanticsNodes()
                                val chosen = matches.singleOrNull()
                                val selections = compose.onAllNodes(within).fetchSemanticsNodes().filter { selected(it) }
                                val decks = compose.onAllNodes(hasTestTag(paragraphRow) or hasTestTag(cropRow))
                                    .fetchSemanticsNodes()
                                val deck = decks.singleOrNull()
                                val liveRail = live(boundary) && live(rail) && ancestor(rail, boundary)
                                val liveTab = chosen != null && live(chosen) && ancestor(chosen, rail)
                                val enabled = chosen != null && available(chosen)
                                val exclusive = chosen != null && selected(chosen) && selections.singleOrNull()?.id == chosen.id
                                val liveDeck = deck != null && live(deck) && ancestor(deck, boundary) &&
                                    hasTestTag(deckTag).matches(deck) && compose.onAllNodes(
                                        hasAnyAncestor(hasTestTag(deckTag)) and hasClickAction()
                                    ).fetchSemanticsNodes().any { live(it) && available(it) && ancestor(it, deck) }
                                val correct = tab.title == label && sameOwner && liveRail && liveTab && enabled &&
                                    exclusive && liveDeck
                                check(budget.sample(correct, "tab=$label matches=${matches.size}/1 selected=${selections.size}/1 " +
                                    "owner=$sameOwner rail=$liveRail live=$liveTab enabled=$enabled exclusive=$exclusive " +
                                    "expectedDeck=$deckTag decks=${decks.size}/1 liveDeck=$liveDeck"))
                            }
                        }
                    }
                fun chrome(tall: Boolean, resize: Boolean = false) = bounded("Chrome tall=$tall") { budget ->
                    if (resize) compose.runOnIdle { roomy.value = tall }
                    compose.waitForIdle()
                    val outer = current().boundsInRoot
                    assertEquals(320f * density, outer.width, 1f)
                    assertEquals((if (tall) 760f else 478f) * density, outer.height, 1f)
                    val top = bounds(header)
                    val bottom = bounds(footer)
                    val middle = bounds(controls)
                    val range = controls.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                    assertEquals(outer.top, top.top, 1f)
                    assertEquals(outer.bottom, bottom.bottom, 1f)
                    assertEquals(bottom.top, middle.bottom, 1f)
                    assertTrue("Canvas needs a free tap area", middle.top - top.bottom + 1f >= 48f * density)
                    assertEquals("Only the short portrait should overflow", !tall, range.maxValue() > 0f)
                    if (tall) assertEquals(0f, range.value(), 0f)
                    footerContact(tools)
                    headerContact(compose.onNodeWithTag("workspace-options"))
                    budget.sample(true, "host=$outer top=$top controls=$middle footer=$bottom")
                }

                rail("photo-tools", EditTab.TEXT.ordinal, "Text", tap = true)
                rail(paragraphRow, 13, "Paragraph", tap = true)
                // A 43dp row can expose an expanded hit rectangle above the physical row.
                footerContact(tools, originalFrame = true)
                footerChecked = true
                val textState = owner("Text", before.copy(
                    viewport = NativeRegularViewport("TEXT", 1f, 0f, 0f, selectedObjectIndex = 0)
                ))
                chrome(tall = false)
                rail(alignment, 2, "Center")
                rail(alignment, 3, "Bottom", activate = true)
                rail(alignment, 3, "Bottom")
                val changed = owner("Bottom", textState.copy(
                    document = moved, contentRevision = textState.contentRevision + 1,
                    history = textState.history.checkpoint(original, moved)
                ))
                assertEquals(listOf(original), changed.history.undo)
                assertTrue(changed.history.redo.isEmpty())
                chrome(tall = false)
                touch("Before", compare) { footerContact(compare) }
                touch("Edited", edited) { footerContact(edited, comparing = true) }
                compare.assertIsDisplayed()
                chrome(tall = true, resize = true)
                rail(alignment, 3, "Bottom")
                owner("Roomy", changed)
                chrome(tall = false, resize = true)
                rail(alignment, 3, "Bottom")
                assertTrue("Alignment must scroll back into view after the roomy resize",
                    controls.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
                touch("Undo", undo) { headerContact(undo) }
                val restored = owner("Undo", textState.copy(
                    contentRevision = changed.contentRevision + 1,
                    history = requireNotNull(changed.history.undo(moved)).second
                ))
                assertTrue(restored.history.undo.isEmpty())
                assertEquals(listOf(moved), restored.history.redo)
                rail(alignment, 2, "Center")
                touch("Collapse text", collapse) { footerContact(collapse) }
                bounded("Collapsed text") { budget ->
                    compose.onNodeWithTag(paragraphRow).assertDoesNotExist()
                    expand.assertIsDisplayed()
                    val anchor = stable("Tools", budget, forNative = true) { footerContact(tools, collapsed = true) }
                    budget.checkTime("before Tools")
                    native("Tools", tools, null, budget, requireNotNull(anchor))
                }
                rail("photo-tools", EditTab.TEXT.ordinal, "Text")
                rail("photo-tools", EditTab.CROP.ordinal, "Crop", tap = true)
                val cropped = owner("Crop", restored.copy(viewport = NativeRegularViewport("CROP", 1f, 0f, 0f)))
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                fun insetCanvas(expanded: Boolean) = bounded("Canvas expanded=$expanded") { budget ->
                    compose.waitForIdle()
                    current()
                    val exposed = bounds(canvas)
                    val upper = bounds(header).bottom
                    val lower = if (expanded) bounds(controls).top else bounds(footer).top
                    assertTrue("Crop needs two 16dp margins and a 48dp tap", lower - upper + 1f >= 80f * density)
                    assertTrue(exposed.height + 1f >= 48f * density)
                    assertTrue(exposed.top >= upper - 1f && exposed.bottom <= lower + 1f)
                    budget.sample(true, "canvas=$exposed limits=$upper..$lower")
                    exposed
                }
                val expanded = insetCanvas(expanded = true)
                touch("Collapse crop", collapse) { footerContact(collapse) }
                assertTrue("Collapsed dock must release the canvas", insetCanvas(expanded = false).height > expanded.height)
                touch("Tools", tools) { footerContact(tools, collapsed = true) }
                val recovered = insetCanvas(expanded = true)
                assertEquals(expanded.top, recovered.top, 1f)
                assertEquals(expanded.bottom, recovered.bottom, 1f)
                owner("Recovered", cropped)
                RegularDngEditor(compose, pickers, fixture.store)
                    .assertLaunchCounts(dng = 0, ordinary = 0, destination = 0)
            }
        } catch (failure: Throwable) {
            unwindNs = System.nanoTime()
            first = failure
            throw failure
        } finally {
            val cleanup = Cleanup(first, unwindNs ?: System.nanoTime())
            val current = workspace
            val retired = cleanup.attempt {
                val owner = scenarioToClose
                check(owner != null || !launchStarted) { "Portrait launch did not return its scenario" }
                // Closing the exact live owner is mandatory even when storage retirement has expired.
                if (owner != null) {
                    owner.close()
                    cleanup.remainingMillis("after Activity close")
                }
                check(opening?.isDestroyed != false && !mounted.get()) { "Portrait owner has not closed" }

                val initial = cleanup.measure("producer state") { lifetime.state() }
                val settled = PhotoEditorProducerLifetime.State(mounted = true, sealed = true, pendingJobs = 0)
                if (exposing) {
                    check(installed && opening?.isDestroyed == true && initial.mounted) {
                        "Portrait exposure unresolved installed=$installed state=$initial"
                    }
                    var firstWaiting: PhotoEditorProducerLifetime.State? = null
                    var latest = initial
                    try {
                        cleanup.measure("producer readiness") {
                            compose.waitUntil(cleanup.remainingMillis("producer readiness")) {
                                val state = cleanup.measure("producer sample") { lifetime.state() }
                                latest = state
                                if (state != settled && firstWaiting == null) firstWaiting = state
                                state == settled
                            }
                        }
                    } catch (failure: Throwable) {
                        failure.addSuppressed(AssertionError(
                            "Portrait producer readiness initial=$initial firstRefusal=$firstWaiting latest=$latest"
                        ))
                        throw failure
                    }
                    cleanup.measure("same-owner terminal receipt") {
                        val terminal = runBlocking { awaitPortraitTerminalReceipt(cleanup, lifetime, latest) }
                        producerProbe?.receipt(terminal, cleanup)
                    }
                } else {
                    check(initial == PhotoEditorProducerLifetime.State(false, false, 0)) {
                        "Portrait producer mounted before isolated exposure: $initial"
                    }
                }

                if (current != null) {
                    var firstLeases: Int? = null
                    var lastLeases: Int? = null
                    try {
                        cleanup.measure("native lease retirement") {
                            runBlocking {
                                withTimeout(cleanup.remainingMillis("native lease retirement")) {
                                    while (true) {
                                        cleanup.remainingMillis("before native lease sample")
                                        val leases = current.store.outstandingStageLeasesForTest()
                                        if (firstLeases == null) firstLeases = leases
                                        lastLeases = leases
                                        cleanup.remainingMillis("after native lease sample")
                                        if (leases == 0) break
                                        kotlinx.coroutines.delay(10L)
                                    }
                                }
                            }
                        }
                    } catch (failure: Throwable) {
                        failure.addSuppressed(AssertionError(
                            "Portrait native leases first=$firstLeases latest=$lastLeases expected=0"
                        ))
                        throw failure
                    }
                }
                if (exposing) {
                    check(cleanup.measure("final producer state") { lifetime.state() } == settled) {
                        "Portrait producer state changed after the terminal receipt"
                    }
                }
                check(!inserting && sourceWrite != SourceWrite.UNRESOLVED) {
                    "Portrait source custody unresolved inserting=$inserting write=$sourceWrite"
                }
            }
            val directory = root
            if (retired && directory != null) {
                if (producerProbe != null) producerProbe.storageEntered = true
                fun checkIdentity(path: Path, expected: android.system.StructStat) {
                    val actual = android.system.Os.lstat(path.toString())
                    check(actual.st_dev == expected.st_dev && actual.st_ino == expected.st_ino &&
                        actual.st_mode == expected.st_mode) { "Portrait fixture path changed: $path" }
                    if (android.system.OsConstants.S_ISREG(actual.st_mode)) {
                        check(actual.st_nlink == 1L) { "Portrait fixture file has another link: $path" }
                    }
                }

                fun checkRoot() {
                    check(directory.parent == target.cacheDir.toPath() &&
                        Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
                    checkIdentity(directory.parent, requireNotNull(cacheIdentity))
                    checkIdentity(directory, requireNotNull(rootIdentity))
                }

                fun inventoryOwnedRoot(): Map<Path, android.system.StructStat> =
                    cleanup.measure("root ownership") {
                        checkRoot()
                        val paths = Files.walk(directory).use { walk ->
                            walk.sorted(Comparator.reverseOrder<Path>()).iterator().asSequence().toList()
                        }
                        if (current == null) {
                            check(paths.all { it == directory || it == directory.resolve("files") ||
                                it == directory.resolve("cache") }) { "Unknown partial fixture entry" }
                        }
                        val entries = paths.asReversed().associateWith { path ->
                            check(path.startsWith(directory) && !Files.isSymbolicLink(path))
                            val stat = android.system.Os.lstat(path.toString())
                            check(stat.st_dev == requireNotNull(rootIdentity).st_dev &&
                                (android.system.OsConstants.S_ISDIR(stat.st_mode) ||
                                    current != null && android.system.OsConstants.S_ISREG(stat.st_mode) &&
                                    stat.st_nlink == 1L)) { "Unexpected Portrait fixture entry: $path" }
                            stat
                        }
                        checkRoot()
                        entries
                    }
                val rootControlReady = !replaceRoot || cleanup.attempt {
                    check(first == null && exposing && installed && opening?.isDestroyed == true &&
                        scenarioToClose != null && current != null) {
                        "Portrait replacement control requires the actual closed and settled editor owner"
                    }
                }
                val rootControlRestored = rootControlReady && (!replaceRoot || checkReplacedRoot(
                    cleanup, directory, ::checkRoot, ::inventoryOwnedRoot
                ))
                val ownedPaths = if (!rootControlRestored) null else try {
                    inventoryOwnedRoot()
                } catch (failure: Throwable) {
                    cleanup.record(failure)
                    null
                }
                if (ownedPaths != null) cleanup.attempt {
                    val sourceRemoval = owned?.let { source ->
                        OwnedRemoval(
                            remove = {
                                if (sourceWrite == SourceWrite.COMPLETE) {
                                    cleanup.measure("source bytes") {
                                        assertArrayEquals(bytes, requireNotNull(current).read(source))
                                    }
                                }
                                val id = cleanup.measure("source identity") {
                                    sourceRow.requirePendingIdentity(resolver, source)
                                }
                                checkRoot()
                                cleanup.remainingMillis("before deleting source row")
                                sourceRow.deletePending(resolver, source, id)
                            },
                            absent = {
                                requireNotNull(resolver.query(source, arrayOf(BaseColumns._ID), null, null, null)) {
                                    "Portrait PNG absence query did not return a cursor"
                                }.use { it.count == 0 }
                            },
                            verified = { if (producerProbe != null) producerProbe.sourceRetired = true }
                        )
                    }
                    val names = synchronized(prefs) { prefs.toList() }
                    val preferenceRemovals = names.map { key ->
                        OwnedRemoval(
                            remove = {
                                check(key in prefs && key.startsWith(directory.fileName.toString() + "-") &&
                                    File(key).name == key)
                                checkRoot()
                                cleanup.remainingMillis("before deleting scoped preference")
                                target.deleteSharedPreferences(key)
                            },
                            absent = {
                                val file = File(File(target.applicationInfo.dataDir, "shared_prefs"), "$key.xml")
                                Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                    Files.notExists(File(file.path + ".bak").toPath(), LinkOption.NOFOLLOW_LINKS)
                            },
                            verified = { check(prefs.remove(key)) { "Portrait preference custody changed" } }
                        )
                    }
                    val rootRemoval = OwnedRemoval(
                        remove = {
                            check(prefs.isEmpty()) { "Scoped preferences remain" }
                            for (path in ownedPaths.keys.toList().asReversed()) {
                                cleanup.measure("owned root deletion") {
                                    checkRoot()
                                    val branch = generateSequence(path) { it.parent }.takeWhile { it != directory }
                                        .toList().asReversed()
                                    for (member in branch) checkIdentity(member, ownedPaths.getValue(member))
                                    cleanup.remainingMillis("before deleting root entry")
                                    Files.delete(path)
                                }
                            }
                        },
                        absent = { Files.notExists(directory, LinkOption.NOFOLLOW_LINKS) },
                        verified = { if (producerProbe != null) producerProbe.rootRetired = true }
                    )
                    retireDependencies(cleanup, namedRetirement, sourceRemoval, preferenceRemovals, rootRemoval)
                }
            }
            cleanup.finish()
        }
    }

    private fun checkReplacedRoot(
        cleanup: Cleanup,
        directory: Path,
        checkOriginal: () -> Unit,
        inventory: () -> Map<Path, android.system.StructStat>,
    ): Boolean = cleanup.attempt {
        val provider = cleanup.measure("replacement control provider") { providerStamp() }
        fun stat(path: Path) = android.system.Os.lstat(path.toString())
        fun requireIdentity(path: Path, expected: android.system.StructStat) {
            val live = stat(path)
            check(live.st_dev == expected.st_dev && live.st_ino == expected.st_ino &&
                live.st_mode == expected.st_mode) { "Portrait replacement-control path changed: $path" }
        }
        val original = cleanup.measure("before replacing fixture root") {
            checkOriginal()
            stat(directory)
        }
        val shelf = cleanup.measure("owned replacement-control shelf") {
            Files.createTempDirectory(directory.parent, "r05-portrait-root-control-")
        }
        val parked = shelf.resolve("original")
        val sentinel = directory.resolve("portrait-replacement-sentinel")
        val content = "portrait replacement fixture sentinel".toByteArray(Charsets.UTF_8)
        val shelfIdentity = cleanup.measure("control shelf identity") { stat(shelf) }
        cleanup.measure("park exact isolated fixture root") {
            checkOriginal()
            requireIdentity(shelf, shelfIdentity)
            cleanup.remainingMillis("before parking original root")
            Files.move(directory, parked)
            requireIdentity(parked, original)
        }
        val replacement = cleanup.measure("create test-owned replacement root") {
            requireIdentity(shelf, shelfIdentity)
            requireIdentity(parked, original)
            check(Files.notExists(directory, LinkOption.NOFOLLOW_LINKS))
            cleanup.remainingMillis("before creating replacement root")
            Files.createDirectory(directory)
            stat(directory).also { check(it.st_ino != original.st_ino || it.st_dev != original.st_dev) }
        }
        val sentinelIdentity = cleanup.measure("write test-owned replacement sentinel") {
            requireIdentity(directory, replacement)
            cleanup.remainingMillis("before writing replacement sentinel")
            Files.write(sentinel, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            stat(sentinel)
        }
        val refusal = runCatching { inventory() }.exceptionOrNull()
        check(refusal is IllegalStateException && refusal.message == "Portrait fixture path changed: $directory") {
            "Portrait real root inventory did not refuse the replacement: $refusal"
        }
        cleanup.measure("prove replacement survived the refusal") {
            requireIdentity(shelf, shelfIdentity)
            requireIdentity(parked, original)
            requireIdentity(directory, replacement)
            requireIdentity(sentinel, sentinelIdentity)
            assertArrayEquals(content, Files.readAllBytes(sentinel))
        }
        Log.i("GzPortraitAdverse", "$provider exactOwnerClosed=true terminalReceipt=true nativeLeases=0 " +
            "rootRefused=true originalDevice=${original.st_dev} originalInode=${original.st_ino} " +
            "replacementDevice=${replacement.st_dev} replacementInode=${replacement.st_ino} " +
            "sha256=${digestControlBytes(content)}")
        cleanup.measure("remove only the verified control sentinel") {
            requireIdentity(directory, replacement)
            requireIdentity(sentinel, sentinelIdentity)
            assertArrayEquals(content, Files.readAllBytes(sentinel))
            cleanup.remainingMillis("before removing replacement sentinel")
            Files.delete(sentinel)
        }
        cleanup.measure("remove only the empty test replacement") {
            requireIdentity(directory, replacement)
            cleanup.remainingMillis("before removing replacement root")
            Files.delete(directory)
        }
        cleanup.measure("restore the verified original fixture root") {
            requireIdentity(shelf, shelfIdentity)
            requireIdentity(parked, original)
            check(Files.notExists(directory, LinkOption.NOFOLLOW_LINKS))
            cleanup.remainingMillis("before restoring original root")
            Files.move(parked, directory)
            checkOriginal()
        }
        cleanup.measure("remove only the empty control shelf") {
            requireIdentity(shelf, shelfIdentity)
            cleanup.remainingMillis("before removing control shelf")
            Files.delete(shelf)
        }
    }

}

