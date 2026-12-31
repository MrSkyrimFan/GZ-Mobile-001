package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifUndoStack
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifDocumentIdentity
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifProjectSnapshot
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.GifWorkspaceRoute
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class GifEmptyOwnerTest {
    private val rule by lazy { createAndroidComposeRule<ComponentActivity>() }
    private val interrupted = AtomicBoolean()
    private val ready = mutableListOf<Pair<Int, Space>>()

    // Include rule creation, entry, environment shutdown and the actual returned statement.
    // No file is retired on the strength of a body return alone.
    @get:Rule val lifetime: TestRule = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                caller = Thread.currentThread()
                until = now() + 120_000L
                phase = "rule-entry"
                var began = false
                var returned = false
                try {
                    gate()
                    val guarded = rule.apply(object : Statement() {
                        override fun evaluate() {
                            protect {
                                gate()
                                check(Thread.currentThread() === caller && !began)
                                began = true
                                base.evaluate()
                                gate()
                                returned = true
                                phase = "rule-teardown"
                            }
                        }
                    }, description)
                    gate()
                    guarded.evaluate()
                    phase = "rule-return"
                    gate()
                    check(began) { "no rule body" }
                    check(returned) { "missing body return" }
                    check(ready.size == 2) { "owners expected=2 actual=${ready.size}" }
                    for ((number, space) in ready) {
                        owner = number
                        phase = "seal"
                        gate()
                        space.sealForRetirement(if (number == 2) 3 else 4)
                        gate()
                    }
                    for ((number, space) in ready) {
                        owner = number
                        phase = "retire"
                        gate()
                        space.retire()
                        gate()
                    }
                } catch (t: Throwable) {
                    fail(t)
                } finally {
                    try {
                        noticeInterrupt("rule-exit")
                        for ((number, space) in ready) {
                            owner = number
                            phase = "release"
                            space.close()
                        }
                        phase = "handback"
                        noticeInterrupt("handback")
                        if (first.get() == null) gate() else drainReady()
                    } catch (t: Throwable) {
                        fail(t)
                    } finally {
                        noticeInterrupt("final")
                        if (interrupted.get()) caller.interrupt()
                    }
                }
                first.get()?.let { throw it }
                protect { gate() }
            }
        }
    }

    private val first = AtomicReference<Throwable?>()
    private val failureAt = java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE - 15_000L)
    private lateinit var caller: Thread
    @Volatile private var until = 0L
    private var occurrence = 0
    @Volatile private var phase = "setup"
    @Volatile private var dispatch = "none"
    @Volatile private var owner = 0

    private fun now() = SystemClock.elapsedRealtime()
    @Synchronized private fun fail(t: Throwable): Throwable {
        if (caller.isInterrupted || (Thread.currentThread() === caller && t is InterruptedException))
            interrupted.set(true)
        val observed = now()
        if (first.compareAndSet(null, t)) {
            failureAt.set(observed)
            runCatching { t.addSuppressed(AssertionError("owner=$owner phase=$phase dispatch=$dispatch time=$observed limit=$until")) }
            return t
        }
        val head = checkNotNull(first.get())
        if (head !== t) runCatching {
            if (head.suppressed.none { it === t }) head.addSuppressed(t)
        }
        return head
    }

    // Only the caller clears its own flag for mandatory drainage. A caught interrupt can
    // already have cleared it, even when a different throwable won the first-fault race.
    private fun noticeInterrupt(site: String) {
        if (Thread.currentThread() === caller && Thread.interrupted()) {
            interrupted.set(true)
            fail(InterruptedException("caller interrupt during $site"))
        }
    }

    @Synchronized private fun drainStop() =
        if (first.get() == null) until else minOf(until, failureAt.get()) + 15_000L

    private fun drainReady(): Boolean {
        noticeInterrupt("drain")
        val time = now()
        if (time >= until && first.get() == null)
            fail(AssertionError("late return phase=$phase observed=$time limit=$until"))
        val stop = drainStop()
        if (time < stop) return true
        fail(AssertionError("drain expired phase=$phase observed=$time stop=$stop"))
        return false
    }
    private inline fun <T> protect(block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        fail(t)
        throw t
    }

    private fun gate(stop: Long = until, draining: Boolean = false) {
        if (!draining) first.get()?.let { throw it }
        if (Thread.currentThread().isInterrupted || caller.isInterrupted)
            throw InterruptedException("owner=$owner phase=$phase")
        val limit = if (draining) minOf(stop, drainStop()) else stop
        val time = now()
        check(time < limit) { "owner=$owner phase=$phase observed=$time stop=$limit" }
    }

    private class Sample {
        var term = "none"
        var want = "unread"
        var got = "unread"
        var refused: String? = null

        private var photoTerm: String? = null
        private var photoResult = "unread"
        var photoRootCount = -1
        var photoLiveMatches = -1
        var photoLiveScanReturned = false
        var photoFrameCount = -1
        var photoOwnerChildCount = -1
        var photoRunner = "skipped"

        fun photoStep(term: String) {
            photoTerm = term
            photoResult = "incomplete"
        }

        fun photoReturned(result: String) {
            photoResult = result
        }

        inline fun photoCheck(term: String, block: () -> Boolean): Boolean {
            photoStep(term)
            val ok = block()
            photoReturned(if (ok) "true" else "false")
            return ok
        }

        fun photoEvidence(failure: Throwable): String {
            val term = photoTerm ?: return " photoCensus=skipped"
            val liveCount = when {
                photoLiveMatches < 0 -> "skipped"
                photoLiveScanReturned -> photoLiveMatches.toString()
                term == "current-root-single" && photoLiveMatches == 0 &&
                    failure is NoSuchElementException -> "0"
                else -> "prefix:$photoLiveMatches"
            }
            val roots = when {
                photoRootCount >= 0 -> photoRootCount.toString()
                term == "unmerged-root-count" -> "incomplete"
                else -> "skipped"
            }
            val frames = when {
                photoFrameCount >= 0 -> photoFrameCount.toString()
                term == "frame-count" -> "incomplete"
                else -> "skipped"
            }
            val ownerChildren = when {
                photoOwnerChildCount >= 0 -> photoOwnerChildCount.toString()
                term == "owner-child-count" && photoResult == "false" -> "absent"
                term == "owner-child-count" -> "incomplete"
                else -> "skipped"
            }
            val later = if (term == "main-returned") "none" else "not-reached"
            return " photoCensus=$term photoResult=$photoResult photoRootCount=$roots " +
                "photoLiveMatches=$liveCount photoFrameCount=$frames photoCountAt=unknown photoLater=$later " +
                "photoOwnerChildCount=$ownerChildren photoRunner=$photoRunner"
        }

        fun <T> read(name: String, block: () -> T): T {
            term = name
            want = "return"
            got = "incomplete"
            val value = block()
            if (term == name && want == "return" && got == "incomplete") got = "returned"
            return value
        }
        fun <T : Any> present(name: String, block: () -> T?): T {
            val value = read(name, block)
            same(name, true, value != null)
            return checkNotNull(value) { checkNotNull(refused) }
        }
        fun compare(name: String, expected: Any, block: () -> Any): Boolean {
            term = name
            want = expected.toString()
            got = "incomplete"
            return same(name, expected, block())
        }
        fun same(name: String, expected: Any, actual: Any): Boolean {
            term = name
            want = expected.toString()
            got = actual.toString()
            if (expected == actual) return true
            if (refused == null) refused = "$name expected=$expected actual=$actual"
            return false
        }
        fun requireTerm(name: String, expected: Any = true, block: () -> Any) {
            check(compare(name, expected, block)) { checkNotNull(refused) }
        }
        fun requireSame(name: String, expected: Any, actual: Any) {
            check(same(name, expected, actual)) { checkNotNull(refused) }
        }
    }

    // Only labels, counts, time and comparisons. A throwing operation is never a negative sample.
    private fun await(
        label: String, draining: Boolean = false, stop: Long = until,
        reportPhotoFrames: Boolean = false, body: Sample.() -> Boolean
    ) {
        val id = ++occurrence
        phase = label
        val limit = minOf(stop, now() + 15_000L)
        var started = 0
        var finished = 0
        var completedAt = -1L
        var latestAt = -1L
        var latest = "none"
        var earliest = "none"
        var firstAt = -1L
        var state = "none"
        var point = "before"
        var sample = Sample()
        fun report(t: Throwable): Nothing {
            val seen = now()
            fail(t)
            runCatching {
                val photo = if (reportPhotoFrames) sample.photoEvidence(t) else ""
                t.addSuppressed(AssertionError("owner=$owner wait=$label occurrence=$id started=$started " +
                    "finished=$finished state=$state point=$point term=${sample.term} " +
                    "expected=${sample.want} actual=${sample.got} refused=${sample.refused ?: "none"} " +
                    "first=$earliest firstAt=$firstAt last=$latest lastAt=$latestAt " +
                    "completed=$completedAt seen=$seen limit=$limit dispatch=$dispatch$photo"))
            }
            throw t
        }
        try {
            while (true) {
                point = "before"
                gate(limit, draining)
                sample = Sample()
                started++
                state = "incomplete"
                point = "body"
                val ok = sample.body()
                completedAt = now()
                finished++
                state = if (ok) "match" else "refusal"
                if (!ok) {
                    latestAt = completedAt
                    latest = checkNotNull(sample.refused)
                    if (earliest == "none") {
                        earliest = latest
                        firstAt = latestAt
                    }
                }
                point = "returned"
                gate(limit, draining)
                if (ok) return
                point = "sleep"
                Thread.sleep(20)
            }
        } catch (t: ComposeTimeoutException) {
            report(t)
        } catch (t: Throwable) {
            report(t)
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun id() = UUID.randomUUID().toString()

    // Generated input and the two private stores live in one fresh non-cache namespace.
    // No external picker, registered provider, shared project directory or process-wide hook.
    private inner class Space(private val activity: ComponentActivity) {
        private val pins = linkedMapOf<File, Pin>()
        private val handles = mutableListOf<FileDescriptor>()
        private val borrowed = ConcurrentLinkedQueue<FileDescriptor>()
        private val serving = AtomicBoolean(true)
        private val root = Files.createTempDirectory(activity.noBackupFilesDir.canonicalFile.toPath(), "empty-gif-").toFile()
        val files = File(root, "files")
        val cache = File(root, "cache")
        private val projects = File(files, "gz_gif_projects")
        private val identities = File(files, "named-project-identities")
        private val keys = File(identities, "gif")
        private val stages = File(cache, "gz-gif-export")
        private val original = File(root, "original.png")
        val published = File(files, "gz_gif_last_root")
        val uri = Uri.parse("content://empty-gif.invalid/" + id())
        val name = "Empty owner " + id().take(16)
        private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
        private val payload = File(projects, "$key.gzgif")
        private val identity = File(keys, "$key.id")
        private val pixels = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(if (owner == 1) Color.BLUE else Color.GREEN)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            } finally { bitmap.recycle() }
        }
        private val source = ProMaskSourceRef(digest(pixels), pixels.size.toLong(), ProPixelSize(48, 48))
        private val a = GifPhotoFrame(id(), uri.toString(), 270, source)
        private val b = GifPhotoFrame(id(), uri.toString(), 430, source)
        val pair = GifDocument(frames = listOf(a.uri, b.uri), photoTrack = GifPhotoTrack(listOf(a, b)))
        val one = pair.copy(frames = listOf(a.uri), photoTrack = GifPhotoTrack(listOf(a)))
        val zero = pair.copy(frames = emptyList(), photoTrack = GifPhotoTrack(emptyList()))
        lateinit var seed: GifWorkspaceSession
        private lateinit var savedId: String
        private lateinit var originalPin: Pin
        private val resolver = ContentResolver.wrap(object : FileProvider() {
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = protect {
                gate()
                check(serving.get() && uri == this@Space.uri && mode == "r")
                val parcel = ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val fd = parcel.fileDescriptor
                    originalPin.verify()
                    check(originalPin.matches(Os.fstat(fd)))
                    borrowed.add(fd)
                    gate()
                    AssetFileDescriptor(parcel, 0, pixels.size.toLong())
                } catch (t: Throwable) {
                    try { parcel.close() } catch (close: Throwable) { t.addSuppressed(close) }
                    throw t
                }
            }
        })
        val context = object : ContextWrapper(activity) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = this@Space.files
            override fun getCacheDir() = this@Space.cache
            override fun getContentResolver() = this@Space.resolver
        }

        private inner class Pin(val path: File, val directory: Boolean) {
            val fd = Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
                .also { handles.add(it) }
            private val key = Os.fstat(fd)
            fun matches(st: StructStat) = key.st_dev == st.st_dev && key.st_ino == st.st_ino &&
                st.st_ino > 0L && st.st_uid == android.os.Process.myUid() &&
                if (directory) OsConstants.S_ISDIR(st.st_mode)
                else OsConstants.S_ISREG(st.st_mode) && st.st_nlink == 1L && st.st_size == key.st_size
            fun verify() {
                check(fd.valid() && matches(Os.fstat(fd)) && matches(Os.lstat(path.path)))
            }
            fun bytes(): ByteArray {
                verify()
                check(!directory && key.st_size in 1L..1_000_000L)
                val data = ByteArray(key.st_size.toInt())
                var pos = 0
                while (pos < data.size) {
                    gate()
                    val n = Os.pread(fd, data, pos, data.size - pos, pos.toLong())
                    check(n > 0)
                    pos += n
                }
                check(Os.pread(fd, ByteArray(1), 0, 1, pos.toLong()) == 0)
                verify()
                return data
            }
        }

        private fun pin(f: File, directory: Boolean = false): Pin {
            gate()
            check(f !in pins && f.canonicalFile == f)
            val p = Pin(f, directory)
            p.verify()
            pins[f] = p
            return p
        }

        private fun inventory(rendering: Boolean = false) {
            for ((file, pin) in pins) {
                pin.verify()
                if (pin.directory && !(rendering && file == cache)) {
                    val expected = pins.keys.filter { it.parentFile == file }.map { it.name }.toSet()
                    check(checkNotNull(file.list()).toSet() == expected) { "unexpected private roster" }
                }
            }
        }

        fun prepare() {
            gate()
            pin(root, true)
            for (folder in listOf(files, cache, projects, identities, keys, stages)) {
                gate()
                check(folder.mkdir())
                pin(folder, true)
            }
            gate()
            val out = Os.open(original.path, OsConstants.O_CREAT or OsConstants.O_EXCL or
                OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
            try {
                var pos = 0
                while (pos < pixels.size) {
                    gate()
                    val n = Os.write(out, pixels, pos, pixels.size - pos)
                    check(n > 0)
                    pos += n
                }
                gate()
                Os.fsync(out)
                originalPin = pin(original)
                check(originalPin.matches(Os.fstat(out)))
            } catch (t: Throwable) {
                fail(t)
                throw t
            } finally {
                protect { Os.close(out); check(!out.valid()) }
            }
            check(originalPin.bytes().contentEquals(pixels))
            inventory()
            gate()
            check(GifStore.saveProject(context, name, pair, replaceExisting = false) == GifStore.SaveResult.SAVED)
            val canonical = GifStore.encode(pair).toByteArray()
            check(pin(payload).bytes().contentEquals(canonical))
            savedId = pin(identity).bytes().decodeToString()
            inventory()
            gate()
            val saved = checkNotNull(GifStore.loadNamed(context, name))
            check(saved.content == pair && saved.project.id == savedId &&
                saved.project.name == name && saved.project.version == digest(canonical))
            val initial = GifDocumentIdentity(entryDocument = pair, project = saved.project, savedDocument = pair)
            seed = GifWorkspaceSession(route = GifWorkspaceRoute.PHOTOS, photoIndex = 1,
                savedName = name, identity = initial, identities = mapOf(initial.ownerId to initial))
            gate()
        }

        private var version: String? = null
        private var accepted = 0

        private fun sameNamedAndOriginal(rendering: Boolean, sample: Sample = Sample()) = with(sample) {
            read("named-inventory-before") { inventory(rendering) }
            requireTerm("original-bytes") { originalPin.bytes().contentEquals(pixels) }
            val person = present("named-seed-present") { seed.identity }
            val target = present("named-target-present") { person.project }
            val payloadPin = present("named-payload-present") { pins[payload] }
            requireTerm("named-payload-bytes") { payloadPin.bytes().contentEquals(GifStore.encode(pair).toByteArray()) }
            val identityPin = present("named-identity-present") { pins[identity] }
            requireTerm("named-identity-bytes") { identityPin.bytes().decodeToString() == savedId }
            read("named-gate") { gate() }
            val saved = present("named-result-present") { GifStore.loadNamed(context, name) }
            requireTerm("named-project") { saved.project == target }
            requireTerm("named-content") { saved.content == pair }
            read("named-inventory-after") { inventory(rendering) }
        }

        private fun history(revision: Int): GifUndoStack<GifProjectSnapshot> {
            fun entry(doc: GifDocument, selected: String?) =
                GifProjectSnapshot(doc, name, GifWorkspaceRoute.PHOTOS, seed.identity, selected)
            val start = entry(pair, b.id)
            return when (revision) {
                1 -> GifUndoStack(listOf(start))
                2, 4 -> GifUndoStack(listOf(start, entry(one, a.id)))
                3 -> GifUndoStack(listOf(start), listOf(entry(zero, null)))
                else -> error("unexpected revision")
            }
        }

        // Hold each predecessor descriptor across replacement. Never let a recovering reader
        // resolve an ambiguous directory or substitute an older record for the raw candidate.
        fun checkpoint(revision: Int, marker: Boolean = false, advance: Boolean = true) {
            check(revision == accepted + (if (advance) 1 else 0))
            await("committed-$revision-$marker-$advance") {
                synchronized(GifRootRecoveryStore) {
                    read("readiness") { gate() }
                    val prior = pins[published]
                    val listed = read("directory") { checkNotNull(files.list()).contains(published.name) }
                    if (!listed && prior == null && advance) {
                        read("unpublished") { inventory(true) }
                        return@synchronized same("published", true, false)
                    }
                    requireSame("listed", true, listed)
                    if (advance && prior != null) {
                        val links = read("old-links") { Os.fstat(prior.fd).st_nlink }
                        if (links == 1L) {
                            read("unchanged") { inventory(true) }
                            requireTerm("old-bytes") { digest(prior.bytes()) == version }
                            return@synchronized same("replaced", true, false)
                        }
                        requireSame("old-links", 0L, links)
                        requireSame("predecessor", true, pins.remove(published) === prior)
                    }
                    val live = read("descriptor") {
                        if (advance) pin(published) else checkNotNull(prior)
                    }
                    sameNamedAndOriginal(true, this)
                    val raw = read("raw") { live.bytes() }
                    val current = read("digest") { digest(raw) }
                    requireSame("digest-change", advance, current != version)
                    val observed = read("snapshot") { gate(); GifRootRecoveryStore.read(context) }
                    read("unchanged-read") {
                        inventory(true)
                        requireSame("same-version", true, observed.version == current)
                        check(compare("same-raw", true) { raw.contentEquals(live.bytes()) }) { checkNotNull(refused) }
                    }
                    if (marker) {
                        read("retired") {
                            requireSame("retired-revision", 3, revision)
                            requireSame("absent-draft", true, observed.draft == null)
                            val record = read("marker-record") { JSONObject(raw.decodeToString()) }
                            val token = read("marker-token") { record.getString("retired") }
                            requireSame("marker-fields", 2, record.length())
                            check(compare("marker-version", true) { record.get("version") == 1 }) { checkNotNull(refused) }
                            check(compare("marker-id", true) {
                                UUID.fromString(token).let { it.toString() == token && it != UUID(0L, 0L) }
                            }) { checkNotNull(refused) }
                        }
                    } else {
                        val draft = present("draft-present") { observed.draft }
                        val c = read("capture") { draft.capture }
                        val expected = read("history") { history(revision) }
                        val person = read("seed") { checkNotNull(seed.identity) }
                        val sources = read("sources") {
                            mapOf(GifRootRecoveryStore.SourceKey(person.ownerId, uri.toString()) to
                                GifRootRecoveryStore.Fingerprint(pixels.size.toLong(), digest(pixels)))
                        }
                        val doc = if (revision == 2 || revision == 4) zero else one
                        val s = c.session
                        check(same("revision", revision.toLong(), c.revision) &&
                            same("owner", true, s.identity == person) && same("saved", true, s.savedName == name) &&
                            same("binding", true, draft.sources == sources) && same("selection", 0, s.photoIndex) &&
                            same("visits", true, c.document.photoTrack?.frames == doc.photoTrack?.frames) &&
                            same("document", true, c.document == doc) && same("undo", true, s.history.undo == expected.undo) &&
                            same("redo", true, s.history.redo == expected.redo) &&
                            same("session", true, s == seed.copy(photoIndex = 0, history = expected,
                                contentRevision = revision.toLong()))) { checkNotNull(refused) }
                    }
                    accepted = revision
                    version = current
                    true
                }
            }
        }

        fun sealForRetirement(revision: Int) {
            check(accepted == revision)
            check(serving.compareAndSet(true, false))
            check(borrowed.isNotEmpty() && borrowed.none { it.valid() })
        }

        fun retire() {
            gate()
            sameNamedAndOriginal(false)
            check(digest(checkNotNull(pins[published]).bytes()) == version)
            for (f in listOf(published, payload, identity, original, stages, cache, keys,
                    identities, projects, files, root)) {
                phase = "retire-" + pins.size
                gate()
                inventory()
                val live = checkNotNull(pins[f])
                live.verify()
                gate()
                check(f.delete())
                gate()
                check(Files.notExists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                check(Os.fstat(live.fd).st_nlink == 0L)
                check(pins.remove(f) === live)
                inventory()
                gate()
            }
            check(pins.isEmpty())
        }

        fun close() {
            serving.set(false)
            for (fd in handles.asReversed()) {
                if (!drainReady()) break
                try { Os.close(fd); check(!fd.valid()) } catch (t: Throwable) { fail(t) }
                if (!drainReady()) break
            }
        }
    }

    private val owners = mutableSetOf<String>()

    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                throw fail(AssertionError("unexpected external launch"))
            }
        }
    }

    private class MenuContact(
        val match: SemanticsMatcher, val popup: SemanticsNode, val rows: List<SemanticsNode>,
        val listed: List<Pair<String, String>>, val blocked: Map<String, String>
    )

    private class Landing(
        val button: SemanticsNode, val strip: SemanticsNode?, val deck: SemanticsNode,
        val ownerView: android.view.View, val window: android.os.IBinder,
        val roster: List<SemanticsNode>, val boxes: List<Rect>, val density: Float,
        val origin: Offset, val screen: Offset, val visible: Rect, val viewport: Rect,
        val rail: Rect?, val paint: Rect, val hit: Rect, val minimum: Int
    )

    private inner class Route(private val activity: ComponentActivity, private val space: Space) {
        private val delete = owner == 2
        private val tag = "gif-empty-$owner"
        private val home = hasAnyAncestor(hasTestTag(tag))
        private val dialog = hasAnyAncestor(isDialog())
        private val document = mutableStateOf(space.pair)
        private val session = mutableStateOf(space.seed)
        private val changes = if (delete) {
            listOf(space.one, space.zero, GifDocument())
        } else {
            listOf(space.one, space.zero, space.one, space.zero)
        }
        private var calls = 0
        private var video: GifWorkspaceSession? = null
        private val parent = Job()
        private var runner: Job? = null
        private var engine: Recomposer? = null
        private var content: ViewGroup? = null
        private var view: ComposeView? = null
        private var token: android.os.IBinder? = null
        private var entered = false
        private var disposed = false

        private fun attached(): Boolean {
            val child = view ?: return false
            return token != null && child.windowToken === token && child.isAttachedToWindow &&
                child.parent === content && content?.childCount == 1 &&
                activity.findViewById<ViewGroup>(android.R.id.content) === content &&
                !activity.isFinishing && !activity.isDestroyed
        }

        private fun active() {
            gate()
            check(entered && !disposed && attached() && parent.isActive && runner?.isActive == true)
        }

        private fun mount() {
            phase = "mount"
            gate()
            rule.runOnUiThread {
                protect {
                    gate()
                    val host = checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
                    check(host.childCount == 0)
                    content = host
                    token = checkNotNull(host.windowToken)
                    val scope = CoroutineScope(AndroidUiDispatcher.Main + parent +
                        CoroutineExceptionHandler { _, t -> fail(t) })
                    val composer = Recomposer(scope.coroutineContext)
                    engine = composer
                    runner = scope.launch { composer.runRecomposeAndApplyChanges() }
                    val child = ComposeView(activity)
                    view = child
                    child.setParentCompositionContext(composer)
                    child.setContent {
                        DisposableEffect(child) {
                            protect {
                                gate()
                                check(!entered && !disposed)
                                entered = true
                            }
                            onDispose {
                                protect {
                                    check(entered && !disposed)
                                    disposed = true
                                }
                            }
                        }
                        CompositionLocalProvider(LocalContext provides space.context,
                            LocalActivityResultRegistryOwner provides registry) {
                            Box(Modifier.fillMaxSize().testTag(tag)) {
                                GifMakerScreenContent(document.value, onDocument = { next ->
                                    protect {
                                        active()
                                        check(calls < changes.size && next == changes[calls]) {
                                            "wrong document transition $calls"
                                        }
                                        if (!delete && calls == 3) {
                                            check(dispatch == "redo-enqueued" || dispatch == "redo-returned") {
                                                "fourth Photos publication before timely completed Redo enqueue"
                                            }
                                        }
                                        calls++
                                        document.value = next
                                    }
                                }, onBack = { throw fail(AssertionError("unexpected back")) },
                                    onSwitch = { throw fail(AssertionError("unexpected switch")) },
                                    session = session.value, onSession = { next ->
                                        protect {
                                            active()
                                            check(delete) { "session on Undo owner" }
                                            check(calls == 3) { "session expected=3 actual=$calls" }
                                            check(video == null) { "duplicate fresh session" }
                                            val id = checkNotNull(next.identity)
                                            check(owners.add(id.ownerId))
                                            check(id == GifDocumentIdentity(ownerId = id.ownerId,
                                                entryDocument = GifDocument()))
                                            check(next == GifWorkspaceSession(route = GifWorkspaceRoute.VIDEO,
                                                offerExportRecoveryOnEntry = false, identity = id,
                                                identities = mapOf(id.ownerId to id), contentRevision = 3L))
                                            video = next
                                            session.value = next
                                        }
                                    })
                            }
                        }
                    }
                    gate()
                    activity.setContentView(child)
                    gate()
                }
            }
            gate()
        }

        private fun Sample.ownerReady(count: Int): Boolean {
            val events = read("owner") {
                rule.runOnUiThread {
                    requireTerm("scope-parent") { parent.isActive }
                    requireTerm("scope-runner") { runner?.isActive == true }
                    requireTerm("scope-window") { attached() }
                    requireTerm("scope-disposed", false) { disposed }
                    if (!entered) -1 else {
                        if (calls > count) requireSame("document-calls", count, calls)
                        val expected = read("expected-document") {
                            if (calls == 0) space.pair else changes[calls - 1]
                        }
                        requireTerm("scope-document") { document.value == expected }
                        requireTerm("scope-session") { session.value === (video ?: space.seed) }
                        calls
                    }
                }
            }
            return same("document-calls", count, events)
        }

        private fun Sample.scoped(count: Int): Boolean =
            ownerReady(count) && quantity("scope", hasTestTag(tag), 1)

        private fun Sample.quantity(label: String, matcher: SemanticsMatcher, expected: Int): Boolean {
            val n = read(label) { rule.onAllNodes(matcher).fetchSemanticsNodes().size }
            val ok = same(label, expected, n)
            check(n <= maxOf(1, expected)) { checkNotNull(refused) }
            return ok
        }

        private fun Sample.button(label: String, matcher: SemanticsMatcher, enabled: Boolean): Boolean {
            val nodes = read(label) { rule.onAllNodes(matcher).fetchSemanticsNodes() }
            val one = same("$label-count", 1, nodes.size)
            check(nodes.size <= 1) { checkNotNull(refused) }
            if (!one) return false
            val cfg = read("$label-config") { nodes.single().config }
            return (!enabled || compare("$label-action", true) { SemanticsActions.OnClick in cfg }) &&
                compare("$label-enabled", enabled) { SemanticsProperties.Disabled !in cfg }
        }

        private val remove = home and hasText("Remove photo") and hasClickAction()
        private val undo = home and hasContentDescription("Undo")
        private val redo = home and hasContentDescription("Redo")
        val optionTag = hasTestTag("workspace-options") and hasClickAction()
        private val options = home and optionTag and hasText("Options")

        private fun Sample.emptyFooter(fresh: Boolean): Boolean {
            val still = "Add photos to edit"
            val clip = "Open a source to edit"
            val photos = hasText(still)
            val videoHint = hasText(clip)
            val bars = hasTestTag("workspace-tools-bar")
            val hits = read("footer-scope") {
                rule.onAllNodes(home and (bars or photos or videoHint)).fetchSemanticsNodes()
            }
            fun count(label: String, expected: Int, rows: List<SemanticsNode>): Boolean {
                val ok = same(label, expected, rows.size)
                check(rows.size <= 1) { checkNotNull(refused) }
                return ok
            }
            return read("footer-current") {
                rule.runOnUiThread {
                    active()
                    val p = read("tools") { hits.filter { photos.matches(it) } }
                    if (!count("tools", if (fresh) 0 else 1, p)) return@runOnUiThread false
                    val v = read("video-hint") { hits.filter { videoHint.matches(it) } }
                    if (!count("video-hint", if (fresh) 1 else 0, v)) return@runOnUiThread false
                    val rows = read("footer-bars") { hits.filter { bars.matches(it) } }
                    if (!count("footer-bars", 1, rows)) return@runOnUiThread false
                    val bar = rows.single()
                    val target = (if (fresh) v else p).single()
                    val root = read("footer-root") { bar.root as? ViewRootForTest }
                    if (root == null) return@runOnUiThread same("footer-root", true, false)
                    if (!compare("footer-host", true) { root.view.parent === view } ||
                        !compare("footer-window", true) { root.view.windowToken === token } ||
                        !compare("footer-attached", true) { bar.layoutInfo.isAttached } ||
                        !compare("footer-owner", true) { home.matches(bar) } ||
                        !compare("footer-target-root", true) { target.root === root } ||
                        !compare("footer-target-attached", true) { target.layoutInfo.isAttached } ||
                        !compare("footer-parent", true) { target.parent?.let { sameNode(it, bar) } == true } ||
                        !compare("footer-layout", true) { target.layoutInfo.parentInfo === bar.layoutInfo }
                    ) return@runOnUiThread false
                    val direct = read("footer-direct") {
                        bar.children.filter {
                            val cfg = it.config
                            SemanticsActions.OnClick !in cfg && SemanticsProperties.Text in cfg
                        }
                    }
                    count("footer-direct", 1, direct) &&
                        compare("footer-target", true) { sameNode(direct.single(), target) } &&
                        compare("footer-text", true) {
                            target.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ==
                                listOf(if (fresh) clip else still)
                        }
                }
            }
        }

        // This is the census Main hop. Keep the other owner checks on their original route.
        private fun Sample.emptyPhotosOwnerActive() {
            photoStep("owner-gate")
            gate()
            check(photoCheck("owner-entered") { entered } &&
                photoCheck("owner-not-disposed") { !disposed } &&
                emptyPhotosOwnerAttached() &&
                photoCheck("owner-parent-active") { parent.isActive } &&
                photoCheck("owner-runner-active") {
                    photoRunner = "incomplete"
                    val currentRunner = runner
                    if (currentRunner == null) {
                        photoRunner = "absent"
                        false
                    } else {
                        val active = currentRunner.isActive
                        photoRunner = if (active) "true" else "false"
                        active
                    }
                })
        }

        private fun Sample.emptyPhotosOwnerAttached(): Boolean {
            photoStep("owner-child")
            val child = view
            if (child == null) {
                photoReturned("false")
                return false
            }
            photoReturned("true")
            return photoCheck("owner-token-present") { token != null } &&
                photoCheck("owner-child-window") { child.windowToken === token } &&
                photoCheck("owner-child-attached") { child.isAttachedToWindow } &&
                photoCheck("owner-child-parent") { child.parent === content } &&
                photoCheck("owner-child-count") {
                    val host = content
                    if (host == null) false else {
                        val count = host.childCount
                        photoOwnerChildCount = count
                        count == 1
                    }
                } &&
                photoCheck("owner-activity-content") {
                    activity.findViewById<ViewGroup>(android.R.id.content) === content
                } &&
                photoCheck("owner-activity-not-finishing") { !activity.isFinishing } &&
                photoCheck("owner-activity-not-destroyed") { !activity.isDestroyed }
        }

        private fun Sample.emptyPhotoFrames(): Boolean {
            val scope = present("empty-photos-root") {
                photoStep("unmerged-root-fetch")
                val nodes = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
                photoStep("unmerged-root-count")
                val count = nodes.size
                photoRootCount = count
                photoReturned(if (count == 1) "true" else "false")
                if (count == 1) {
                    photoStep("unmerged-root-node")
                    nodes[0]
                } else null
            }
            return read("empty-photos-current-frame-census") {
                photoStep("main-bridge")
                val observed = rule.runOnUiThread {
                    emptyPhotosOwnerActive()
                    photoStep("scope-root")
                    val scopeRoot = scope.root as? ViewRootForTest
                    photoReturned(if (scopeRoot != null) "true" else "false")
                    val root = checkNotNull(scopeRoot)
                    check(photoCheck("root-parent") { root.view.parent === view } &&
                        photoCheck("root-window") { root.view.windowToken === token } &&
                        photoCheck("root-shown") { root.view.isShown } &&
                        photoCheck("root-focus") { root.view.hasWindowFocus() } &&
                        photoCheck("root-resumed") { root.isLifecycleInResumedState })
                    photoStep("current-unmerged-nodes")
                    val current = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                    photoLiveMatches = 0
                    photoStep("current-root-single")
                    // single stops at the second hit. Only retain the prefix if it throws.
                    val live = current.single {
                        photoStep("current-root-match")
                        val matches = hasTestTag(tag).matches(it)
                        if (matches) photoLiveMatches++
                        photoStep("current-root-single")
                        matches
                    }
                    photoLiveScanReturned = true
                    check(photoCheck("live-id") { live.id == scope.id } &&
                        photoCheck("live-layout") { live.layoutInfo === scope.layoutInfo } &&
                        photoCheck("live-attached") { live.layoutInfo.isAttached } &&
                        photoCheck("live-placed") { live.layoutInfo.isPlaced })
                    photoStep("frame-caption")
                    val frameCaption = Regex("Photo [1-9][0-9]*")
                    photoStep("frame-count")
                    val frames = current.count { node ->
                        home.matches(node) && node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                            .any { frameCaption.matches(it.text) }
                    }
                    photoFrameCount = frames
                    photoReturned(if (frames == 0) "true" else "false")
                    requireSame("empty-photos-frame-chips", 0, frames)
                    photoStep("main-body-return")
                    true
                }
                photoStep("main-returned")
                photoReturned("true")
                observed
            }
        }

        private fun surface(count: Int) {
            val fresh = delete && count == 3
            val emptyPhotos = !delete && (count == 2 || count == 4)
            val photos = when (count) { 0 -> 2; 2, 4 -> 0; else -> if (fresh) 0 else 1 }
            await("surface-$count", reportPhotoFrames = emptyPhotos) {
                scoped(count) && quantity("popup", isPopup(), 0) && quantity("dialog", isDialog(), 0) &&
                    button("options", options, true) && button("undo", undo, count > 0 && !fresh) &&
                    button("redo", redo, !delete && count == 3) &&
                    quantity("preview", home and hasContentDescription("Animated GIF frame preview"),
                        if (photos > 0) 1 else 0) &&
                    when {
                        photos > 0 -> button("remove", remove, true) &&
                            quantity("selected", home and hasText("Photo $photos") and isSelected(), 1) &&
                            quantity("second", home and hasText("Photo 2"), if (photos == 2) 1 else 0)
                        else -> quantity("remove", remove, 0) &&
                            quantity("sequence", home and hasText("Photo sequence"), if (fresh) 0 else 1) &&
                            emptyFooter(fresh) && (!emptyPhotos || emptyPhotoFrames()) &&
                            quantity("video", home and hasText("Use Options to open a video, GIF or saved project."),
                                if (fresh) 1 else 0)
                    }
            }
            rule.runOnUiThread {
                active()
                val hasVideo = video != null
                check(hasVideo == fresh) { "video-present expected=$fresh actual=$hasVideo" }
                val observedCalls = calls
                check(observedCalls == count) { "document-calls expected=$count actual=$observedCalls" }
            }
            gate()
        }

        private fun click(label: String, matcher: SemanticsMatcher) {
            phase = label
            dispatch = "$label-ready"
            gate()
            val target = rule.onNode(if (matcher === optionTag) options else matcher)
            target.assertIsDisplayed().assertIsEnabled()
            rule.runOnUiThread { active() }
            gate()
            dispatch = "$label-issued"
            target.performClick()
            dispatch = "$label-returned"
            gate()
        }

        private fun redoRestoredPhoto() {
            phase = "redo-recipient"
            gate()
            val header = home and hasTestTag("workspace-header")
            val target = redo and hasAnyAncestor(header)
            val currentHeader = rule.onNode(header).fetchSemanticsNode()
            val current = rule.onNode(target).fetchSemanticsNode()
            val bounds = rule.runOnUiThread {
                active()
                current.boundsInRoot.also { check(!it.isEmpty) }
            }
            val pinned = target and SemanticsMatcher("current owned Photos Redo receiver") { node ->
                active()
                check(!delete && calls == 3 && document.value == space.one &&
                    session.value === space.seed && video == null) { "Redo requires the restored Photos visit" }
                val host = checkNotNull(node.root as? ViewRootForTest)
                check(node.root === current.root && sameNode(node, current) &&
                    host.view.parent === view && host.view.windowToken === token &&
                    host.view.isShown && host.view.hasWindowFocus() && host.isLifecycleInResumedState)
                val liveHeader = generateSequence(node.parent) { it.parent }.single { header.matches(it) }
                check(sameNode(liveHeader, currentHeader) &&
                    liveHeader.layoutInfo.isAttached && liveHeader.layoutInfo.isPlaced)
                val origin = node.positionInRoot
                val paint = Rect(origin.x, origin.y, origin.x + node.size.width, origin.y + node.size.height)
                check(node.layoutInfo.isAttached && node.layoutInfo.isPlaced && node.boundsInRoot == bounds &&
                    paint == bounds && node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    SemanticsProperties.Disabled !in node.config &&
                    node.config.getOrNull(SemanticsActions.OnClick)?.action != null)
                true
            }
            phase = "redo-admission"
            dispatch = "redo-ready"
            val bound = rule.onNode(pinned)
            bound.assertIsDisplayed().assertIsEnabled()
            gate()
            bound.performTouchInput {
                protect {
                    gate()
                    check(dispatch == "redo-ready") { "Redo touch already started" }
                    gate()
                    dispatch = "redo-enqueue-entered"
                    this.click()
                    dispatch = "redo-enqueue-returned"
                    gate()
                    // Input is flushed during scope disposal, after the queue call returns.
                    dispatch = "redo-enqueued"
                }
            }
            check(dispatch == "redo-enqueued")
            dispatch = "redo-returned"
            gate()
        }

        private var previousRemoval: SemanticsNode? = null

        private fun sameNode(a: SemanticsNode, b: SemanticsNode): Boolean =
            a.id == b.id && a.layoutInfo === b.layoutInfo

        private fun raw(n: SemanticsNode): Rect {
            val p = n.positionInRoot
            return Rect(p.x, p.y, p.x + n.size.width, p.y + n.size.height)
        }

        private fun rowsFor(
            items: List<SemanticsNode>, menu: MenuContact?, count: Int, deck: SemanticsNode,
            strip: SemanticsNode?, button: SemanticsNode
        ): List<SemanticsNode> {
            if (menu != null) {
                val popup = items.single { isPopup().matches(it) }
                check(sameNode(menu.popup, popup)) { "popup replaced" }
                val rows = items.filter {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("workspace-command-") == true
                }
                check(rows.size == menu.rows.size) { "menu expected=${menu.rows.size} actual=${rows.size}" }
                for ((i, n) in rows.withIndex()) {
                    val (key, label) = menu.listed[i]
                    val cfg = n.config
                    val reason = menu.blocked[key]
                    check(sameNode(menu.rows[i], n)) { "menu row $i replaced" }
                    check(cfg.getOrNull(SemanticsProperties.TestTag) == "workspace-command-$key") { "menu key $i" }
                    check(cfg.getOrNull(SemanticsProperties.Text)?.map { it.text } ==
                        listOfNotNull(label, reason)) { "menu label or reason $i" }
                    check((SemanticsProperties.Disabled in cfg) == (reason != null)) { "menu disabled $i" }
                    if (reason == null) check(cfg.getOrNull(SemanticsActions.OnClick)?.action != null) { "menu action $i" }
                    check(generateSequence(n.parent) { it.parent }.any { sameNode(deck, it) }) { "menu deck $i" }
                }
                return rows
            }
            val scoped = items.filter { n -> home.matches(n) &&
                generateSequence(n.parent) { it.parent }.any { sameNode(deck, it) } }
            val photos = 2 - count
            val selected = scoped.filter { isSelected().matches(it) }
            check(selected.size == 2 && selected.count { hasText("Photos").matches(it) } == 1 &&
                selected.count { hasText("Photo $photos").matches(it) } == 1) {
                "photo selection expected=$photos selected-count=${selected.size}"
            }
            check(scoped.count { hasText("Photo 1").matches(it) } == 1 &&
                scoped.count { hasText("Photo 2").matches(it) } == 1 - count) { "photo visits expected=$photos" }
            val row = checkNotNull(strip)
            val children = scoped.filter { candidate ->
                generateSequence(candidate.parent) { it.parent }.any { sameNode(row, it) } &&
                    (SemanticsActions.OnClick in candidate.config || SemanticsProperties.Disabled in candidate.config)
            }
            check(children.size == 3) { "row actions expected=3 actual=${children.size}" }
            val earlier = children.single { hasText("\u2190 Earlier").matches(it) }
            val later = children.single { hasText("Later \u2192").matches(it) }
            check(children.count { sameNode(button, it) } == 1 && earlier.id != later.id &&
                earlier.id != button.id && later.id != button.id) { "ambiguous remove row" }
            check((SemanticsProperties.Disabled !in earlier.config) == (count == 0)) { "Earlier enabled expected=${count == 0}" }
            check(SemanticsProperties.Disabled in later.config) { "Later enabled" }
            if (count == 1) {
                val previous = checkNotNull(previousRemoval)
                check(!previous.layoutInfo.isAttached && previous.id != button.id &&
                    previous.layoutInfo !== button.layoutInfo) { "retired photo action" }
            } else check(count == 0 && previousRemoval == null)
            return listOf(earlier, later, button)
        }

        // Only measured, axis-aligned command geometry in the mounted test window.
        // The preview has a custom action behind this deck. No dispatch-path attribution
        // follows from geometry, window focus or a returned input call alone.
        private fun landing(
            count: Int, menu: MenuContact?, node: SemanticsNode, visit: GifDocument, ready: Boolean
        ): Landing {
            check(Looper.myLooper() === Looper.getMainLooper())
            active()
            check(calls == count && document.value === visit &&
                visit == (if (count == 0) space.pair else changes[count - 1])) { "visit expected=$count actual=$calls" }
            check((video != null) == (count == 3) && session.value === (video ?: space.seed)) { "wrong session" }
            val root = checkNotNull(node.root as? ViewRootForTest)
            val host = root.view
            val window = checkNotNull(host.windowToken)
            check(host.isShown && host.hasWindowFocus() && root.isLifecycleInResumedState) { "inactive command window" }
            val items = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            val parents = generateSequence(node.parent) { it.parent }.toList()
            val horizontal = parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
            val vertical = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
            check(horizontal.size == (if (menu == null) 1 else 0) && vertical.size == 1) {
                "popup=${menu != null} horizontal=${horizontal.size} vertical=${vertical.size}"
            }
            val strip = horizontal.singleOrNull()
            val deck = vertical.single()
            if (menu == null) {
                check(host.parent === view && window === token && parents.count { hasTestTag(tag).matches(it) } == 1)
                check(parents.indexOf(checkNotNull(strip)) < parents.indexOf(deck)) { "axis order" }
            } else {
                check(window !== token && sameNode(menu.popup, parents.single { isPopup().matches(it) }))
            }
            val match = menu?.match ?: remove
            val roster = rowsFor(items, menu, count, deck, strip, node)
            check(sameNode(node, items.single { match.matches(it) }) && roster.count { sameNode(node, it) } == 1)
            check(SemanticsProperties.Disabled !in node.config && node.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            check((roster + listOfNotNull(deck, strip)).all {
                it.root === root && it.layoutInfo.isAttached && it.layoutInfo.isPlaced && !it.layoutInfo.isDeactivated
            })
            check(listOfNotNull(deck, strip).all { it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null })
            val inWindow = IntArray(2)
            val onScreen = IntArray(2)
            host.getLocationInWindow(inWindow)
            host.getLocationOnScreen(onScreen)
            val origin = Offset(inWindow[0].toFloat(), inWindow[1].toFloat())
            val screen = Offset(onScreen[0].toFloat(), onScreen[1].toFloat())
            val visible = android.graphics.Rect()
            check(host.getLocalVisibleRect(visible))
            val display = android.graphics.Rect()
            host.getWindowVisibleDisplayFrame(display)
            fun box(r: android.graphics.Rect) = Rect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            val frame = box(visible).intersect(box(display).translate(-screen))
            val viewport = deck.boundsInRoot.intersect(frame)
            val rail = strip?.let(::raw)
            val paint = raw(node)
            val clip = if (strip == null) viewport else viewport.intersect(strip.boundsInRoot)
            val density = node.layoutInfo.density.density
            val minimum = (density * 48f).roundToInt()
            val hit = node.touchBoundsInRoot.intersect(clip)
            check(!paint.isEmpty && !viewport.isEmpty && minimum > 0) { "empty paint=$paint viewport=$viewport" }
            if (ready) {
                val shown = node.boundsInRoot.intersect(clip)
                val actual = node.boundsInWindow
                check(shown == paint && actual == paint.translate(origin)) {
                    "crop paint=$paint shown=$shown window=$actual origin=$origin viewport=$viewport"
                }
                check(hit.width >= minimum && hit.height >= minimum && hit.contains(paint.center)) {
                    "contact hit=$hit paint=$paint minimum=$minimum"
                }
                val preview = if (menu == null) items.single {
                    (home and hasContentDescription("Animated GIF frame preview")).matches(it)
                } else null
                for (other in items) {
                    if (sameNode(node, other)) continue
                    val cfg = other.config
                    val click = SemanticsActions.OnClick in cfg || SemanticsActions.OnLongClick in cfg ||
                        SemanticsActions.SetProgress in cfg || SemanticsProperties.Disabled in cfg
                    val custom = cfg.getOrNull(SemanticsActions.CustomActions)
                    if (!click && custom == null && SemanticsProperties.ProgressBarRangeInfo !in cfg &&
                        SemanticsProperties.Text !in cfg && SemanticsProperties.ContentDescription !in cfg) continue
                    val area = other.touchBoundsInRoot.intersect(frame)
                    if (area.isEmpty || !hit.overlaps(area)) continue
                    check(!click && preview != null && sameNode(preview, other) &&
                        custom?.singleOrNull()?.label == "Show editing controls" &&
                        hasContentDescription("Animated GIF frame preview").matches(other)) {
                        "competing hit=$hit peer=$area"
                    }
                }
            }
            gate()
            return Landing(node, strip, deck, host, window, roster, roster.map(::raw), density,
                origin, screen, frame, viewport, rail, paint, hit, minimum)
        }

        private fun stable(start: Landing, end: Landing) {
            check(sameNode(start.button, end.button) && sameNode(start.deck, end.deck) &&
                (if (start.strip == null) end.strip == null
                 else end.strip != null && sameNode(start.strip, end.strip))) { "receiver replaced" }
            check(start.ownerView === end.ownerView && start.window === end.window &&
                start.origin == end.origin && start.screen == end.screen && start.density == end.density &&
                start.visible == end.visible && start.viewport == end.viewport) { "window or deck changed" }
            check(start.roster.size == end.roster.size &&
                start.roster.indices.all { sameNode(start.roster[it], end.roster[it]) }) { "command roster changed" }
            val shift = end.paint.topLeft - start.paint.topLeft
            check(start.boxes.indices.all { start.boxes[it].translate(shift) == end.boxes[it] } &&
                start.rail?.translate(Offset(0f, shift.y)) == end.rail) { "nonuniform command travel shift=$shift" }
        }

        private fun travel(low: Float, high: Float, start: Float, end: Float): Float {
            check(high - low <= end - start) { "required=$low..$high available=$start..$end" }
            return when {
                low < start -> kotlin.math.floor(low - start)
                high > end -> kotlin.math.ceil(high - end)
                else -> 0f
            }
        }

        private fun contact(label: String, count: Int, menu: MenuContact? = null) {
            phase = label
            dispatch = "$label-ready"
            gate()
            val visit = rule.runOnUiThread { active(); document.value }
            val match = menu?.match ?: remove
            fun observe(where: String, ready: Boolean = false): Landing {
                phase = "$label-$where"
                gate()
                val overlays = rule.onAllNodes(isPopup() or isDialog()).fetchSemanticsNodes()
                check(if (menu == null) overlays.isEmpty() else
                    overlays.size == 1 && sameNode(menu.popup, overlays.single())) { "unexpected overlay count=${overlays.size}" }
                gate()
                var current: Landing? = null
                rule.onNode(match and SemanticsMatcher("current recipient") { node ->
                    current = landing(count, menu, node, visit, ready)
                    true
                }).fetchSemanticsNode()
                gate()
                return checkNotNull(current)
            }
            fun scroll(from: Landing, vertical: Boolean, delta: Float): Landing {
                if (delta == 0f) return from
                val axis = if (vertical) "deck" else "strip"
                phase = "$label-$axis"
                gate()
                rule.runOnUiThread {
                    val owner = checkNotNull(from.button.root)
                    val button = owner.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single { match.matches(it) }
                    val current = landing(count, menu, button, visit, false)
                    stable(from, current)
                    check(current.paint == from.paint && current.hit == from.hit) { "changed before scroll" }
                    val receiver = if (vertical) current.deck else checkNotNull(current.strip)
                    val key = if (vertical) SemanticsProperties.VerticalScrollAxisRange
                        else SemanticsProperties.HorizontalScrollAxisRange
                    val rtl = !vertical && receiver.layoutInfo.layoutDirection == LayoutDirection.Rtl
                    val signed = if (receiver.config[key].reverseScrolling != rtl) -delta else delta
                    val action = checkNotNull(receiver.config[SemanticsActions.ScrollBy].action)
                    gate()
                    dispatch = "$label-$axis-issued delta=$signed"
                    val accepted = if (vertical) action(0f, signed) else action(signed, 0f)
                    dispatch = "$label-$axis-returned accepted=$accepted"
                    gate()
                    check(accepted) { "scroll refused $axis" }
                }
                gate()
                var result: Landing? = null
                await("$label-$axis-landing") {
                    val current = read("geometry") { observe("$axis-result") }
                    read("identity") { stable(from, current) }
                    val shift = current.paint.topLeft - from.paint.topLeft
                    val actual = if (vertical) shift.y else shift.x
                    requireSame("other-axis", 0f, if (vertical) shift.x else shift.y)
                    requireTerm("directed travel delta=$delta actual=$actual") {
                        actual in minOf(0f, -delta)..maxOf(0f, -delta)
                    }
                    result = current
                    same("travel", -delta, actual)
                }
                return checkNotNull(result)
            }

            if (menu != null) await("$label-popup-layout") {
                val n = read("popup-recipient") { rule.onNode(match).fetchSemanticsNode() }
                read("popup-placement") {
                    rule.runOnUiThread {
                        active()
                        requireTerm("popup-owner") { sameNode(menu.popup,
                            generateSequence(n.parent) { it.parent }.single { isPopup().matches(it) }
                        ) }
                        val host = present("popup-host") { (n.root as? ViewRootForTest)?.view }
                        if (!compare("popup-focus", true) { host.hasWindowFocus() }) false else {
                            val coords = read("coordinates") { n.layoutInfo.coordinates }
                            val span = read("size") { Offset(coords.size.width.toFloat(), coords.size.height.toFloat()) }
                            val measured = read("span") { coords.localToRoot(span) - coords.localToRoot(Offset.Zero) }
                            same("scale-x", span.x, measured.x) && same("scale-y", span.y, measured.y)
                        }
                    }
                }
            }
            val firstFrame = observe("initial")
            val yPad = maxOf(0f, (firstFrame.minimum - firstFrame.paint.height) / 2f)
            val span = firstFrame.rail ?: firstFrame.paint
            val dy = travel(minOf(span.top, firstFrame.paint.top - yPad),
                maxOf(span.bottom, firstFrame.paint.bottom + yPad), firstFrame.viewport.top, firstFrame.viewport.bottom)
            val raised = scroll(firstFrame, true, dy)
            val rail = raised.rail
            val dx = if (rail == null) 0f else {
                val xPad = maxOf(0f, (raised.minimum - raised.paint.width) / 2f)
                travel(raised.paint.left - xPad, raised.paint.right + xPad,
                    maxOf(rail.left, raised.viewport.left), minOf(rail.right, raised.viewport.right))
            }
            val reached = scroll(raised, false, dx)
            val fresh = observe("landed", true)
            stable(reached, fresh)
            check(reached.paint == fresh.paint && reached.hit == fresh.hit) { "moved after reveal" }
            val bound = rule.onNode(match and SemanticsMatcher("verified visible receiver") { node ->
                val current = landing(count, menu, node, visit, true)
                stable(fresh, current)
                check(current.paint == fresh.paint && current.hit == fresh.hit) { "moved before touch" }
                gate()
                true
            })
            phase = "$label-admission"
            bound.assertIsDisplayed().assertIsEnabled()
            gate()
            // Android performClick is performTouchInput { click() }. Keep that one
            // gesture and gate its actual input block after the last selector lookup.
            bound.performTouchInput {
                protect {
                    gate()
                    val point = center
                    check(width == fresh.paint.width.roundToInt() && height == fresh.paint.height.roundToInt())
                    val projected = fresh.paint.topLeft + point
                    check(projected == fresh.paint.center && fresh.hit.contains(projected))
                    gate()
                    dispatch = "$label-issued"
                    this.click(point)
                    dispatch = "$label-enqueued"
                    // Delivery is deferred until scope disposal. A throw or late return
                    // leaves an uncertain effect and never opens a second attempt.
                    gate()
                }
            }
            dispatch = "$label-returned"
            gate()
            if (menu == null) previousRemoval = fresh.button
        }

        private val menus = mutableSetOf<Int>()

        private fun menu(fresh: Boolean): MenuContact {
            val listed = listOf(
                "new" to "New photo sequence",
                "open_media" to "Open video…",
                "open_secondary_media" to "Open GIF…",
                "add_photos" to "Add photos…",
                "open_project" to "Open project…",
                "open_embedded_gif" to "Open GIF package…",
                "recover_gif" to "Recover GIF project…",
                "save" to "Save project",
                "save_as" to "Save project as…",
                "export" to "Export GIF…",
                "export_alternate" to "Save linked GIF project…",
                "export_embedded_gif" to "Save GIF project with originals…",
                "reset" to "Reset all edits",
                "delete" to "Delete",
                "help" to "Help"
            ).filterNot { fresh && it.first in setOf("add_photos", "export_alternate", "export_embedded_gif") }
            val blocked = if (fresh) mapOf(
                "save" to "Open a supported source before saving",
                "save_as" to "Open a supported source before saving",
                "export" to "Open a supported source before exporting.",
                "reset" to "Open a source to reset edits.",
                "delete" to "No active GIF work to delete."
            ) else mapOf(
                "save" to "Choose at least two photos before saving",
                "save_as" to "Choose at least two photos before saving",
                "export" to "Choose at least two photos before exporting.",
                "export_alternate" to "Choose at least two photos before saving.",
                "export_embedded_gif" to "Choose at least two photos before saving.",
                "reset" to "Add photos to reset edits."
            )
            val command = SemanticsMatcher("workspace command") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("workspace-command-") == true
            }
            click("options", optionTag)
            var opening: Int? = null
            var action: MenuContact? = null
            val chosen = if (fresh) "recover_gif" else "delete"
            val all = SemanticsMatcher("GIF command population") { true }
            await("commands-$fresh") {
                if (!ownerReady(if (fresh) 3 else 2)) return@await false
                // One merged population for scope, popup and command membership. No second
                // count from a different popup can complete an earlier, incomplete sample.
                val population = read("population") { rule.onAllNodes(all).fetchSemanticsNodes() }
                val scopes = read("scope") { population.count { hasTestTag(tag).matches(it) } }
                if (scopes > 1) requireSame("scope", 1, scopes)
                if (!same("scope", 1, scopes)) return@await false
                val roots = read("popup") { population.filter { isPopup().matches(it) } }
                if (opening != null || roots.size > 1) requireSame("popup", 1, roots.size)
                if (!same("popup", 1, roots.size)) return@await false
                val popupId = read("popup-id") { roots.single().id }
                requireSame("popup-fresh", true, popupId !in menus)
                if (opening == null) opening = popupId
                requireSame("popup-stable", true, opening == popupId)
                val dialogs = read("dialog") { population.count { isDialog().matches(it) } }
                if (dialogs > 1) requireSame("dialog", 0, dialogs)
                if (!same("dialog", 0, dialogs)) return@await false
                val parent = hasAnyAncestor(isPopup() and SemanticsMatcher("observed popup") { it.id == popupId })
                val nodes = read("commands") { population.filter { command.matches(it) } }
                val inside = read("popup-scope") { nodes.count { parent.matches(it) } }
                requireSame("popup-scope", nodes.size, inside)
                val configs = nodes.mapIndexed { index, node -> read("entry-$index") { node.config } }
                val keys = configs.mapIndexed { index, cfg ->
                    read("key-$index") { cfg.getOrNull(SemanticsProperties.TestTag) }
                }
                val wanted = listed.map { "workspace-command-" + it.first }
                val unexpected = keys.indexOfFirst { it !in wanted }
                val missing = wanted.indexOfFirst { it !in keys }
                if (unexpected >= 0) return@await same("key-$unexpected", "listed", "unknown")
                if (keys.distinct().size != keys.size) return@await same("keys", "unique", "duplicate")
                if (missing >= 0) return@await same("row-$missing", "present", "missing")
                if (!same("count", if (fresh) 12 else 15, nodes.size)) return@await false
                var enabled = 0
                for ((i, entry) in listed.withIndex()) {
                    val (key, label) = entry
                    val cfg = configs[i]
                    val reason = blocked[key]
                    if (!same("key-$i", true, keys[i] == wanted[i])) return@await false
                    val shown = read("text-$i") { cfg.getOrNull(SemanticsProperties.Text)?.map { it.text } }
                    if (!same("label-$i", true, shown?.getOrNull(0) == label) ||
                        !same("reason-$i", true, shown?.drop(1) == listOfNotNull(reason)) ||
                        !compare("disabled-$i", reason != null) { SemanticsProperties.Disabled in cfg })
                        return@await false
                    if (reason == null) {
                        if (!compare("action-$i", true) { SemanticsActions.OnClick in cfg }) return@await false
                        if (key == chosen) {
                            val itemId = read("row-id-$i") { nodes[i].id }
                            val recipient = parent and hasTestTag(wanted[i]) and hasText(label) and
                                hasClickAction() and SemanticsMatcher("observed command") { it.id == itemId }
                            action = MenuContact(recipient, roots.single(), nodes, listed, blocked)
                        }
                        enabled++
                    }
                }
                same("enabled", if (fresh) 7 else 9, enabled)
            }
            check(menus.add(checkNotNull(opening)))
            return checkNotNull(action)
        }

        private fun confirm(cancel: Boolean) {
            val target = menu(false)
            contact("request-delete", 2, target)
            val refuse = dialog and hasText("Cancel") and hasClickAction()
            val accept = dialog and hasText("Delete") and hasClickAction()
            await("confirm-$cancel") {
                scoped(2) && quantity("popup", isPopup(), 0) && quantity("dialog", isDialog(), 1) &&
                    quantity("title", dialog and hasText("Delete current work?"), 1) &&
                    quantity("scope", dialog and hasText("Delete this GIF work? Your source media and saved projects stay on your phone."), 1) &&
                    quantity("preserve", dialog and hasText("Your original media and named saved projects will be kept."), 1) &&
                    button("cancel", refuse, true) && button("delete", accept, true)
            }
            space.checkpoint(2, advance = false)
            if (cancel) click("cancel", refuse) else click("delete", accept)
        }

        fun run() {
            mount()
            surface(0)
            contact("remove-second", 0)
            surface(1)
            space.checkpoint(1)
            contact("remove-last", 1)
            surface(2)
            space.checkpoint(2)
            if (!delete) {
                click("undo", undo)
                surface(3)
                space.checkpoint(3)
                redoRestoredPhoto()
                surface(4)
                space.checkpoint(4)
                return
            }
            confirm(cancel = true)
            surface(2)
            space.checkpoint(2, advance = false)
            confirm(cancel = false)
            surface(3)
            space.checkpoint(3, marker = true)
            val absent = home and hasText("No complete GIF project to recover.")
            await("before-recover") { scoped(3) && quantity("previous", absent, 0) }
            val target = menu(true)
            contact("recover", 3, target)
            await("recovered-none") {
                scoped(3) && quantity("popup", isPopup(), 0) && quantity("dialog", isDialog(), 0) &&
                    quantity("notice", absent, 1)
            }
            rule.onNode(absent).assertIsDisplayed()
            surface(3)
            space.checkpoint(3, marker = true, advance = false)
        }

        // Release jobs admitted by this composition only. No idle-frame or empty-directory
        // inference. Even after a failed guard, cancellation and detachment are attempted.
        private var detached = false
        fun joined() = detached && parent.isCompleted && runner?.isCompleted != false

        fun drain() {
            phase = "dispose"
            fun attempt(action: () -> Unit) {
                if (!drainReady()) return
                try { action() } catch (t: Throwable) { fail(t) } finally { drainReady() }
            }
            attempt {
                rule.runOnUiThread {
                    val child = view
                    if (child != null) {
                        attempt { child.disposeComposition() }
                        attempt {
                            if (child.parent != null) {
                                check(child.parent === content)
                                checkNotNull(content).removeView(child)
                            }
                        }
                    }
                }
            }
            attempt { engine?.cancel() }
            attempt { parent.cancel() }
            if (!drainReady()) return
            val stop = drainStop()
            await("joined", draining = true, stop = stop) {
                compare("runner", true) { runner?.isCompleted != false } &&
                    compare("parent", true) { parent.isCompleted } &&
                    compare("children", true) { parent.children.none() } &&
                    compare("composer", true) {
                        engine?.currentState?.value.let { it == null || it == Recomposer.State.ShutDown }
                    }
            }
            gate(stop, draining = true)
            rule.runOnUiThread {
                check(!entered || disposed) { "missing disposal" }
                check(view?.parent == null) { "parent retained" }
                check(view?.isAttachedToWindow != true) { "window retained" }
                check(content?.childCount.let { it == null || it == 0 }) { "child retained" }
            }
            gate(stop, draining = true)
            detached = true
            if (first.get() == null) {
                check(entered) { "owner never entered" }
                check(disposed) { "owner not disposed" }
                check(runner?.isCompleted == true) { "runner incomplete" }
                check(parent.isCompleted) { "parent incomplete" }
                gate()
            }
        }
    }

    private fun exercise(activity: ComponentActivity, number: Int) {
        owner = number
        phase = "setup"
        dispatch = "none"
        gate()
        val space = Space(activity)
        var route: Route? = null
        var handed = false
        try {
            space.prepare()
            check(owners.add(checkNotNull(space.seed.identity).ownerId))
            val current = Route(activity, space)
            route = current
            current.run()
            gate()
        } catch (t: Throwable) {
            fail(t)
        } finally {
            noticeInterrupt("before-disposal")
            try {
                route?.drain()
                gate()
                space.checkpoint(if (number == 2) 3 else 4, marker = number == 2, advance = false)
                gate()
                ready.add(number to space)
                handed = true
            } catch (t: Throwable) {
                fail(t)
            } finally {
                noticeInterrupt("after-disposal")
                if (!handed) {
                    phase = "release"
                    if (route == null || route.joined()) space.close()
                    else fail(AssertionError("unjoined owner retained"))
                }
            }
        }
        gate()
    }

    @Test fun removedLastPhotoCanUndoWhileDeletedWorkRetiresItsRecoveryOwner() {
        protect {
            gate()
            val activity = rule.activity
            exercise(activity, 1)
            exercise(activity, 2)
            phase = "return"
            check(owners.size == 3)
            gate()
        }
    }
}
