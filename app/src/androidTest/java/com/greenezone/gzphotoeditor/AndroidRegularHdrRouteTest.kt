package com.greenezone.gzphotoeditor

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.database.Cursor
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.graphics.ColorSpace
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.HDR_PQ_PEAK
import com.greenezone.gzphotoeditor.editor.HDR_PQ_REFERENCE_WHITE
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularLinearRows
import com.greenezone.gzphotoeditor.editor.RegularHdrPqSource
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularProofWarningRange
import com.greenezone.gzphotoeditor.editor.hdrGainmapPreview
import com.greenezone.gzphotoeditor.editor.hdrSdrJpegSettings
import com.greenezone.gzphotoeditor.editor.supportsRegularHdrPreview
import com.greenezone.gzphotoeditor.editor.toneMappedSdrProxy
import com.greenezone.gzphotoeditor.editor.writeHdrPqPng
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularHdrMotionDialog
import com.greenezone.gzphotoeditor.ui.prepareHdrMotionRevision
import com.greenezone.gzphotoeditor.ui.verifyHdrMotionRevision
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun hdrPreviewGainmapKeepsDevelopedHighlightHeadroom() {
        assertFalse(supportsRegularHdrPreview(33, hardwareAccelerated = true, hasHdrDisplay = true))
        assertFalse(supportsRegularHdrPreview(35, hardwareAccelerated = false, hasHdrDisplay = true))
        assertFalse(supportsRegularHdrPreview(35, hardwareAccelerated = true, hasHdrDisplay = false))
        if (Build.VERSION.SDK_INT < 34) {
            assertFalse(supportsRegularHdrPreview(Build.VERSION.SDK_INT, hardwareAccelerated = true, hasHdrDisplay = true))
            return
        }

        assertTrue(supportsRegularHdrPreview(Build.VERSION.SDK_INT, hardwareAccelerated = true, hasHdrDisplay = true))
        val rows = RegularLinearRows(hasAlpha = true) { _, row ->
            floatArrayOf(.125f, .25f, .5f, .5f, 1f, 3f, .5f, 1f).copyInto(row)
        }
        val bitmap = rows.hdrGainmapPreview(2, 1, 2, exposureEv = 1f) {}
        try {
            assertEquals(2, bitmap.width)
            assertEquals(1, bitmap.height)
            assertEquals(ColorSpace.get(ColorSpace.Named.DISPLAY_P3), bitmap.colorSpace)
            val first = bitmap.getColor(0, 0)
            assertEquals(128f / 255f, first.alpha(), .005f)
            assertEquals(137f / 255f, first.red(), .005f)
            assertEquals(188f / 255f, first.green(), .005f)
            assertEquals(1f, first.blue(), .005f)
            assertEquals(AndroidColor.WHITE, bitmap.getPixel(1, 0))
            val gainmap = requireNotNull(bitmap.gainmap)
            val headroom = HDR_PQ_PEAK.toDouble() / HDR_PQ_REFERENCE_WHITE
            assertEquals(1f, gainmap.minDisplayRatioForHdrTransition, 0f)
            assertEquals(headroom.toFloat(), gainmap.displayRatioForFullHdr, 0f)
            assertArrayEquals(floatArrayOf(headroom.toFloat(), headroom.toFloat(), headroom.toFloat()), gainmap.ratioMax, 0f)
            val enhancement = gainmap.gainmapContents
            assertEquals(AndroidColor.BLACK, enhancement.getPixel(0, 0))
            val highlighted = enhancement.getPixel(1, 0)
            assertEquals((255 * ln(2.0) / ln(headroom)).roundToInt(), AndroidColor.red(highlighted))
            assertEquals(255, AndroidColor.green(highlighted))
            assertEquals(0, AndroidColor.blue(highlighted))
        } finally {
            bitmap.recycle()
        }
    }

    private class RevisionCleanup(private val identity: (File) -> Pair<Long, Long>) : Closeable {
        private val actions = ArrayList<() -> Unit>(12)
        fun onClose(action: () -> Unit) { actions.add(action) }

        fun acquired(path: Path): File {
            var key: Pair<Long, Long>? = null
            onClose {
                check(key != null && identity(path.toFile()) == key) { "HDR fixture path changed" }
                Files.delete(path) // Nonrecursive. Leave any unexpected child in place.
            }
            return path.toFile().also { key = identity(it) }
        }

        override fun close() {
            var first: Throwable? = null
            for (release in actions.asReversed()) {
                try {
                    release()
                } catch (failure: Throwable) {
                    val prior = first
                    if (prior == null) first = failure
                    else if (prior !== failure) prior.addSuppressed(failure)
                }
            }
            first?.let { throw it }
        }
    }

    @Test fun stagedHdrMotionPreviewUsesCapturedHighlightsAndDeliversTheRevisedPqPixels() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        RevisionCleanup { file -> Os.lstat(file.path).let { it.st_dev to it.st_ino } }.use { owned ->
            val providerRoot = File(target.filesDir, "regular-hdr-v1").toPath()
            if (!Files.isDirectory(providerRoot, LinkOption.NOFOLLOW_LINKS)) {
                owned.acquired(Files.createDirectory(providerRoot))
            }
            val root = owned.acquired(Files.createTempDirectory(providerRoot, "revision-preview-"))
            fun directory(name: String) = owned.acquired(Files.createDirectory(root.toPath().resolve(name)))
            fun file(name: String) = owned.acquired(Files.createFile(root.toPath().resolve(name)))
            val scratch = directory("scratch")
            val stages = directory("regular-hdr-v1")
            // prepareHdr retires stale parts under applicationContext.filesDir. Never give it the shared folder.
            val scoped = object : ContextWrapper(target) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = root
                override fun getCacheDir(): File = scratch
            }
            val authority = target.packageName + ".hdrmerge"
            fun uri(file: File) = FileProvider.getUriForFile(target, authority, file)
            fun read(location: Uri) = requireNotNull(target.contentResolver.openInputStream(location)).use { it.readBytes() }
            val shortBytes = bracket(-1.0, 3, -2)
            val referenceBytes = bracket(0.0, 0, 0)
            fun original(name: String, bytes: ByteArray) = file(name).apply {
                writeBytes(bytes)
                assertArrayEquals(bytes, read(uri(this)))
            }
            val short = original("short.png", shortBytes)
            val reference = original("reference.png", referenceBytes)
            fun input(file: File, stops: Double) = RegularHdrDevelop.Bracket(uri(file).toString(), stops,
                file.inputStream().use { RegularHdrDevelop.openBracket(it, file.length()) })
            val prepared = RegularHdrDevelop.prepare(listOf(input(short, -1.0), input(reference, 0.0)), reference = 1)
            val saved = file("original.gzhdr")
            saved.outputStream().use { RegularHdrSource.write(it, prepared.recipe, prepared.plan) }
            val retained = RegularHdrSource.open(read(uri(saved)).inputStream())
            assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), retained.recipe.crop)
            assertEquals(listOf(sha(shortBytes), sha(referenceBytes)), retained.recipe.inputs.map { it.identity.sha256 })
            assertEquals(uri(saved), FileProvider.getUriForFile(scoped.applicationContext, authority, saved))
            val document = EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
            val stops = listOf(-.75, 0.0)
            val strong = RegularHdrMerge.MotionProtection.STRONG
            val offsets = retained.recipe.inputs.map { it.offset }
            fun prepare(requested: List<RegularHdrAlignment.Offset>) = runBlocking {
                prepareHdrMotionRevision(scoped, retained, strong, stops, requested, document).also { result ->
                    // The returned stage is ours until submission. This test never submits it.
                    owned.onClose {
                        result.stage.discard()
                        check(requireNotNull(stages.list()).isEmpty()) { "HDR revision stage did not retire" }
                    }
                    owned.onClose { result.image.asAndroidBitmap().recycle() }
                }
            }
            fun checkOriginals() {
                assertEquals(retained.identity.sha256, sha(read(uri(saved))))
                assertArrayEquals(shortBytes, read(uri(short)))
                assertArrayEquals(referenceBytes, read(uri(reference)))
            }

            // Moving the short image one more column would read column 64 of a 64-wide input.
            assertEquals(listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0)), offsets)
            val outside = listOf(RegularHdrAlignment.Offset(4, -2), offsets[1])
            assertThrows(IllegalArgumentException::class.java) { prepare(outside) }
            assertTrue(requireNotNull(stages.list()).isEmpty())
            assertTrue(requireNotNull(scratch.list()).isEmpty())
            checkOriginals()

            val motion = prepare(offsets)
            val stage = motion.stage
            assertEquals(uri(requireNotNull(stages.listFiles()).single()), stage.uri)
            val revised = RegularHdrSource.open(read(stage.uri).inputStream(), stage.identity)
            val image = motion.image.asAndroidBitmap()
            runBlocking { verifyHdrMotionRevision(scoped, stage) }
            assertEquals(strong, revised.recipe.motionProtection)
            assertEquals(stops, revised.recipe.inputs.map { it.stops })
            assertEquals(retained.recipe.crop, revised.recipe.crop)
            assertEquals(retained.recipe.inputs.map { it.offset }, revised.recipe.inputs.map { it.offset })
            val row = FloatArray(61 * 3)
            revised.readLinearRow(26, row)
            assertEquals(1.05112f, row[31 * 3], .00015f)
            revised.readLinearRow(27, row)
            assertEquals(.16f, row[13 * 3], .00015f)
            // Short capture red .625 gains 2^.75, then Highlights reverses that gain.
            // Ignoring the document yields (255,243,223), developing the old merge yields (224,208,191).
            assertEquals(61, image.width)
            assertEquals(62, image.height)
            assertEquals(AndroidColor.rgb(207, 193, 177), image.getPixel(31, 26))
            assertEquals(AndroidColor.rgb(111, 103, 94), image.getPixel(13, 27))

            val output = file("revised.png")
            requireNotNull(target.contentResolver.openOutputStream(uri(output), "wt")).use { stream ->
                revised.writeHdrPqPng(stream, document, scratch)
            }
            val png = read(uri(output))
            fun assertPq(x: Int, y: Int, expected: IntArray) {
                val actual = readHdrPqPixel(png, x, y)
                // Independent ST 2084 values at 203 nits per white, allowing for bracket quantization.
                for (c in 0..2) assertEquals("PQ ($x,$y) channel $c",
                    expected[c].toDouble(), actual[c].toDouble(), 2.0)
            }
            assertPq(31, 26, intArrayOf(34445, 33862, 32686))
            assertPq(13, 27, intArrayOf(25836, 25316, 24275))
            checkOriginals()
        }
    }

    private class DialogBudget {
        // One deadline includes fixture setup. Reserve the final 10 s for cancellation and teardown.
        private val end = SystemClock.elapsedRealtime() + 100_000L
        private val first = AtomicReference<Throwable?>()

        fun record(error: Throwable) {
            if (!first.compareAndSet(null, error)) {
                val cause = requireNotNull(first.get())
                if (cause !== error) cause.addSuppressed(error)
            }
        }

        fun <T> guarded(block: () -> T): T = try {
            block()
        } catch (error: Throwable) {
            record(error)
            throw requireNotNull(first.get())
        }

        fun left() = end - SystemClock.elapsedRealtime()

        fun finished() {
            first.get()?.let { throw it }
            check(left() > 0L) { "HDR cleanup exceeded the route deadline" }
        }

        fun remaining(phase: String): Long {
            first.get()?.let { throw it }
            val available = left() - 10_000L
            if (available <= 0L) throw AssertionError("HDR deadline: $phase")
            return available
        }
    }

    private inner class DialogCalls {
        val pin = AtomicReference<DialogPin?>()
        val first = AtomicInteger()
        val second = AtomicInteger()
        val armed = AtomicBoolean()
        val live = AtomicBoolean()
        val rejected = AtomicReference<Uri?>()

        fun expect(phase: String, count: Int) {
            val one = first.get()
            val two = second.get()
            val active = live.get()
            val recorded = rejected.get() != null
            check(one == 0 && two == count && active == (count == 1) && recorded == (count == 1)) {
                "$phase: expected visits 0/$count and live dispatch only on rejection, " +
                    "got $one/$two live=$active hasStage=$recorded"
            }
        }
    }

    // Only retain safe observations made by this attempt. Never fetch another node on failure.
    private class DialogTrace(val phase: String) {
        private var attempts = 0
        private var completed = 0
        private var first: String? = null
        private var last = "no completed sample"
        private var current = "no sample"
        private var detail = "not started"
        private var owner = "not observed"

        fun owner(value: String) { owner = value }

        fun note(value: String) { detail = value }

        fun begin() {
            attempts++
            current = "partial"
            note("started")
        }

        fun finish(mismatch: String?): Boolean {
            completed++
            if (mismatch != null && first == null) first = "$mismatch ($owner)"
            current = if (mismatch == null) "matched" else "mismatch"
            last = mismatch ?: "matched"
            return mismatch == null
        }

        fun evidence() = "$phase: attempted=$attempts completed=$completed current=$current " +
            "owner=$owner detail=$detail firstMismatch=$first last=$last"

        fun <T> traced(block: () -> T): T = try {
            block()
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out: ${evidence()}", timeout)
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError(evidence()))
            throw failure
        }
    }

    @Test fun mountedHdrMotionShowsCapturedHighlightsAndRejectsStaleAdoption() {
        val budget = DialogBudget()
        budget.guarded { mountHdrDialog(budget) }
        budget.finished()
    }

    // This selector owns only its isolated tree. Failed setup or exercise closes readers
    // but keeps all inputs. Retire nothing until the entire tree is known and quiescent.
    private class DialogInputs(private val budget: DialogBudget) : Closeable {
        private val directories = linkedMapOf<File, Pair<Long, Long>>()
        private val originals = linkedMapOf<File, Original>()

        private class Original(val file: File, val bytes: ByteArray) : Closeable {
            private val key = Os.lstat(file.path).let { it.st_dev to it.st_ino }
            private val input = java.io.FileInputStream(file)
            private var closing = false

            fun checkIdentity() {
                for (stat in listOf(Os.lstat(file.path), Os.fstat(input.fd))) {
                    check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L &&
                        stat.st_size == bytes.size.toLong() && (stat.st_dev to stat.st_ino) == key) {
                        "Dialog input identity changed"
                    }
                }
            }

            fun verify() {
                checkIdentity()
                input.channel.position(0L)
                val actual = ByteArray(bytes.size)
                DataInputStream(input).readFully(actual)
                check(input.read() == -1 && actual.contentEquals(bytes)) { "Dialog input bytes changed" }
                checkIdentity()
            }

            fun unlink() {
                checkIdentity()
                Files.delete(file.toPath())
                check(Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    Os.fstat(input.fd).st_nlink.toLong() == 0L) { "Dialog input not retired" }
                close()
            }

            override fun close() {
                if (closing) return
                closing = true
                val descriptor = input.fd
                input.close()
                check(!descriptor.valid()) { "Dialog reader still open" }
            }
        }

        private fun directoryKey(file: File): Pair<Long, Long> {
            val stat = Os.lstat(file.path)
            check(OsConstants.S_ISDIR(stat.st_mode)) { "Dialog directory replaced" }
            return stat.st_dev to stat.st_ino
        }

        fun directory(path: Path): File = path.toFile().also { directories[it] = directoryKey(it) }

        fun original(root: File, name: String, bytes: ByteArray): File {
            check(bytes.size in 1..65_536)
            val file = Files.write(root.toPath().resolve(name), bytes,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).toFile()
            val original = Original(file, bytes)
            originals[file] = original
            original.verify()
            return file
        }

        fun retire(root: File, stages: File, scratch: File) {
            fun verifyTree() {
                budget.finished()
                for ((dir, key) in directories) {
                    check(directoryKey(dir) == key) { "Dialog directory identity changed" }
                }
                val parent = requireNotNull(root.parentFile)
                if (parent in directories) {
                    check(requireNotNull(parent.listFiles()).singleOrNull() == root) { "Dialog parent changed" }
                }
                for (empty in listOf(stages, scratch)) {
                    check(requireNotNull(empty.list()).isEmpty()) { "Dialog stages still present" }
                }
                check(requireNotNull(root.listFiles()).toSet() == originals.keys + stages + scratch) {
                    "Unexpected dialog inventory"
                }
                for (original in originals.values) original.verify()
                budget.finished()
            }
            check(originals.size == 3)
            for (file in originals.keys.toList().asReversed()) {
                verifyTree()
                originals.getValue(file).unlink()
                originals.remove(file)
            }
            verifyTree()
            for (dir in directories.keys.toList().asReversed()) {
                budget.finished()
                check(directoryKey(dir) == directories.getValue(dir) && requireNotNull(dir.list()).isEmpty()) {
                    "Dialog directory changed or not empty"
                }
                Files.delete(dir.toPath())
                check(Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Directory not retired" }
                directories.remove(dir)
            }
            budget.finished()
        }

        override fun close() {
            // Readers are independent. A reader failure must never trigger more deletion.
            var first: Throwable? = null
            for (original in originals.values) {
                try {
                    original.close()
                } catch (error: Throwable) {
                    val prior = first
                    if (prior == null) first = error else if (prior !== error) prior.addSuppressed(error)
                }
            }
            first?.let { throw it }
        }
    }

    private fun mountHdrDialog(budget: DialogBudget) {
        check(Looper.myLooper() != Looper.getMainLooper())
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var retired = true
        DialogInputs(budget).use { owned ->
            val providerRoot = File(target.filesDir, "regular-hdr-v1").toPath()
            if (!Files.isDirectory(providerRoot, LinkOption.NOFOLLOW_LINKS)) {
                owned.directory(Files.createDirectory(providerRoot))
            }
            val root = owned.directory(Files.createTempDirectory(providerRoot, "motion-dialog-"))
            val scratch = owned.directory(Files.createDirectory(root.toPath().resolve("scratch")))
            val stages = owned.directory(Files.createDirectory(root.toPath().resolve("regular-hdr-v1")))
            val scoped = object : ContextWrapper(target) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = root
                override fun getCacheDir(): File = scratch
            }
            val authority = target.packageName + ".hdrmerge"
            fun uri(file: File) = FileProvider.getUriForFile(target, authority, file)
            fun read(file: File): ByteArray {
                val stat = Os.lstat(file.path)
                check(OsConstants.S_ISREG(stat.st_mode)) { "Expected private regular input" }
                check(stat.st_nlink.toLong() == 1L) { "Expected single-link input" }
                check(stat.st_size in 1L..65_536L) { "Unexpected fixture length ${stat.st_size}" }
                val bytes = ByteArray(stat.st_size.toInt())
                DataInputStream(checkNotNull(target.contentResolver.openInputStream(uri(file)))).use { input ->
                    input.readFully(bytes)
                    check(input.read() == -1) { "Fixture changed during read" }
                }
                return bytes
            }
            val shortBytes = bracket(-1.0, 3, -2)
            val referenceBytes = bracket(0.0, 0, 0)
            val short = owned.original(root, "short.png", shortBytes)
            val reference = owned.original(root, "reference.png", referenceBytes)
            fun input(photo: File, stops: Double) = RegularHdrDevelop.Bracket(uri(photo).toString(), stops,
                RegularHdrDevelop.openBracket(read(photo).inputStream(), photo.length()))
            val prepared = RegularHdrDevelop.prepare(listOf(input(short, -1.0), input(reference, 0.0)), reference = 1)
            val savedBytes = ByteArrayOutputStream().apply {
                RegularHdrSource.write(this, prepared.recipe, prepared.plan)
            }.toByteArray()
            val saved = owned.original(root, "retained.gzhdr", savedBytes)
            assertTrue("Retained URI mismatch", uri(saved) == FileProvider.getUriForFile(scoped, authority, saved))
            val source = RegularHdrSource.open(read(saved).inputStream())
            assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), source.recipe.crop)
            fun plate(file: File, bytes: ByteArray, stops: Double, x: Int, y: Int) =
                RegularHdrSource.Input(uri(file).toString(),
                    RegularPrecisionSource.Identity(sha(bytes), bytes.size.toLong(), 64, 64),
                    stops, RegularHdrAlignment.Offset(x, y), RegularPrecisionFormat.PNG16,
                    PrecisionTiff16.ColorSpace.SRGB)
            val base = plate(short, shortBytes, -1.0, 3, -2)
            val fixed = plate(reference, referenceBytes, 0.0, 0, 0)
            val crop = RegularHdrAlignment.Crop(0, 2, 61, 62)
            val retainedRecipe = RegularHdrSource.Recipe(crop, fixed.identity.sha256, listOf(base, fixed))
            verifyDialogRecipe("Original merge", retainedRecipe, source.recipe)
            val expectedRecipe = RegularHdrSource.Recipe(crop, fixed.identity.sha256,
                listOf(base.copy(stops = -.75), fixed), RegularHdrMerge.MotionProtection.STRONG)
            val document = EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f))
            val showing = mutableIntStateOf(1)
            val dismissed = AtomicInteger()
            val mounted = AtomicBoolean()
            val calls = DialogCalls()
            val owner = SupervisorJob()
            val ui = AndroidUiDispatcher.Main + owner + CoroutineExceptionHandler { _, cause -> budget.record(cause) }
            val parent = Recomposer(ui)
            var closed = true
            Closeable {
                parent.cancel()
                owner.cancel()
                val drained = runBlocking {
                    withTimeoutOrNull(budget.left()) {
                        parent.join()
                        owner.join()
                        true
                    }
                }
                val inTime = budget.left() > 0L
                check(drained == true && closed && !mounted.get() && inTime) {
                    "HDR host retirement: jobs=$drained, closed=$closed, mounted=${mounted.get()}, in time=$inTime"
                }
                retired = true
            }.use {
                retired = false
                budget.guarded {
                    budget.remaining("start runner")
                    val runner = compose.runOnUiThread {
                        budget.remaining("launch recomposer")
                        CoroutineScope(ui).launch(start = CoroutineStart.UNDISPATCHED) {
                            parent.runRecomposeAndApplyChanges()
                        }
                    }
                    fun running(phase: String): Long {
                        val remaining = budget.remaining(phase)
                        val state = parent.currentState.value
                        check(runner.isActive && owner.isActive &&
                            (state == Recomposer.State.Idle || state == Recomposer.State.PendingWork)) {
                            "$phase: runner=${runner.isActive}, owner=${owner.isActive}, state=$state"
                        }
                        return remaining
                    }
                    running("launch activity")
                    closed = false
                    val scenario = ActivityScenario.launch(ComponentActivity::class.java)
                    Closeable { scenario.close(); closed = true }.use {
                        budget.guarded {
                            running("before mounting")
                            lateinit var decor: View
                            scenario.onActivity { activity ->
                                running("attach host")
                                decor = activity.window.decorView
                                val host = object : ContextWrapper(activity) {
                                    override fun getApplicationContext(): Context = scoped
                                    override fun getFilesDir(): File = root
                                    override fun getCacheDir(): File = scratch
                                }
                                activity.setContent(parent = parent) {
                                    DisposableEffect(Unit) {
                                        mounted.set(true)
                                        onDispose { mounted.set(false) }
                                    }
                                    CompositionLocalProvider(LocalContext provides host) {
                                        MaterialTheme(colorScheme = darkColorScheme()) {
                                            val visit = showing.intValue
                                            if (visit != 0) key(visit) {
                                                DisposableEffect(visit) { onDispose { dismissed.set(visit) } }
                                                RegularHdrMotionDialog(source, document,
                                                    ownsRevision = { showing.intValue == visit },
                                                    onCancel = { if (showing.intValue == visit) showing.intValue = 0 },
                                                    onAdopt = { stage ->
                                                        if (visit == 1) {
                                                            calls.first.incrementAndGet()
                                                        } else {
                                                            calls.second.incrementAndGet()
                                                            calls.live.set(visit == 2 && showing.intValue == 2 &&
                                                                dismissed.get() == 1 && calls.armed.get() &&
                                                                Looper.myLooper() == Looper.getMainLooper())
                                                            calls.rejected.set(stage.uri)
                                                            try {
                                                                check(calls.live.get()) { "Unexpected callback owner" }
                                                                running("live entry")
                                                                checkNotNull(calls.pin.get()).capture(
                                                                    stage.uri, stage.identity, stage.revisedRecipe, budget)
                                                                running("live capture")
                                                            } catch (failure: Throwable) {
                                                                // Let the dialog discard its own stage.
                                                                budget.record(failure)
                                                            }
                                                        }
                                                        false
                                                    })
                                            }
                                        }
                                    }
                                }
                            }
                            fun settle(phase: String) {
                                check(Looper.myLooper() != Looper.getMainLooper())
                                val trace = DialogTrace(phase)
                                trace.traced {
                                    val ready = runBlocking {
                                        withTimeoutOrNull(running(phase)) {
                                            trace.owner("showing=${showing.intValue} disposed=${dismissed.get()}")
                                            trace.note("apply notifications")
                                            withContext(AndroidUiDispatcher.Main) {
                                                running(phase)
                                                Snapshot.sendApplyNotifications()
                                            }
                                            trace.note("await idle")
                                            running(phase)
                                            parent.awaitIdle()
                                            trace.note("await frame")
                                            running(phase)
                                            withContext(AndroidUiDispatcher.Main) {
                                                do {
                                                    val visible = withFrameNanos {
                                                        trace.begin()
                                                        running(phase)
                                                        val attached = decor.isAttachedToWindow
                                                        val laidOut = decor.isLaidOut
                                                        val shown = decor.isShown
                                                        val active = mounted.get()
                                                        val width = decor.width
                                                        val height = decor.height
                                                        val frame = "mounted=$active attached=$attached layout=$laidOut " +
                                                            "shown=$shown decor=${width}x$height"
                                                        trace.note(frame)
                                                        val good = attached && laidOut && shown && active &&
                                                            width > 0 && height > 0
                                                        val matched = trace.finish(if (good) null else
                                                            "need mounted attached laid out shown positive size, got $frame")
                                                        running(phase)
                                                        matched
                                                    }
                                                } while (!visible)
                                            }
                                            true
                                        }
                                    }
                                    running(phase)
                                    check(ready == true) { "No settled HDR frame: ${trace.evidence()}" }
                                }
                            }
                            settle("initial mount")
                            exerciseHdrDialog(showing, dismissed, calls, ::running, ::settle,
                                stages, ::uri, ::read, expectedRecipe)
                            settle("final disposal")
                            compose.waitForIdle()
                            running("terminal editor idle")
                        }
                    }
                }
            }
            budget.finished()
            check(retired) { "HDR host did not retire. Preserving its private inputs." }
            calls.expect("after host retirement", 1)
            assertTrue(requireNotNull(stages.list()).isEmpty())
            assertTrue(requireNotNull(scratch.list()).isEmpty())
            check(source.identity.sha256 == sha(read(saved))) { "Retained merge changed" }
            check(shortBytes.contentEquals(read(short))) { "Short plate changed" }
            check(referenceBytes.contentEquals(read(reference))) { "Reference plate changed" }
            owned.retire(root, stages, scratch)
        }
    }

    private class DialogStage(
        val file: File, val uri: Uri, val key: Pair<Long, Long>, val bytes: ByteArray,
        val identity: RegularPrecisionSource.Identity, val recipe: RegularHdrSource.Recipe
    ) {
        fun attributes(phase: String, stat: android.system.StructStat, links: Long) {
            check(OsConstants.S_ISREG(stat.st_mode)) { "$phase expected regular file" }
            check(stat.st_nlink.toLong() == links) { "$phase expected $links links, got ${stat.st_nlink}" }
            check((stat.st_dev to stat.st_ino) == key) { "$phase file key mismatch" }
            check(stat.st_size == bytes.size.toLong()) {
                "$phase expected ${bytes.size} bytes, got ${stat.st_size}"
            }
        }
    }

    private fun verifyDialogRecipe(
        phase: String, expected: RegularHdrSource.Recipe, actual: RegularHdrSource.Recipe
    ) {
        check(actual.crop == expected.crop) { "$phase crop mismatch" }
        check(actual.referenceSha256 == expected.referenceSha256) { "$phase reference mismatch" }
        check(actual.motionReferenceSha256 == expected.motionReferenceSha256) { "$phase motion reference mismatch" }
        check(actual.motionProtection == expected.motionProtection) { "$phase protection mismatch" }
        check(actual.motionRegion == expected.motionRegion) { "$phase local motion mismatch" }
        check(actual.secondaryMotionRegion == expected.secondaryMotionRegion) { "$phase second motion mismatch" }
        check(actual.inputs.size == expected.inputs.size) { "$phase plate count mismatch" }
        expected.inputs.forEachIndexed { index, plate ->
            val current = actual.inputs[index]
            check(current.uri == plate.uri) { "$phase plate $index URI mismatch" }
            check(current.identity == plate.identity) { "$phase plate $index identity mismatch" }
            check(current.stops.toBits() == plate.stops.toBits()) { "$phase plate $index exposure mismatch" }
            check(current.offset == plate.offset) { "$phase plate $index offset mismatch" }
            check(current.format == plate.format) { "$phase plate $index format mismatch" }
            check(current.colorSpace == plate.colorSpace) { "$phase plate $index color space mismatch" }
        }
    }

    // Pin the private file across both actions. Capture exactly one bounded snapshot,
    // allowing positive short reads during dispatch before onAdopt returns false.
    private inner class DialogPin(val stage: DialogStage, private val input: java.io.FileInputStream) {
        private val fd = input.fd
        private val channel = input.channel
        private val bytes = ByteBuffer.allocate(stage.bytes.size + 1)
        private var identity: RegularPrecisionSource.Identity? = null
        private var recipe: RegularHdrSource.Recipe? = null
        @Volatile private var captured = false

        fun linked(phase: String) {
            stage.attributes("$phase path", Os.lstat(stage.file.path), 1L)
            stage.attributes("$phase descriptor", Os.fstat(fd), 1L)
        }

        fun capture(
            uri: Uri, delivered: RegularPrecisionSource.Identity?, revised: RegularHdrSource.Recipe?,
            budget: DialogBudget
        ) {
            check(!captured) { "Duplicate live dispatch" }
            check(uri == stage.uri) { "Live dispatch URI mismatch" }
            linked("Live entry")
            identity = delivered
            recipe = revised
            val size = stage.bytes.size
            while (bytes.position() < size) {
                budget.remaining("live positional read")
                val offset = bytes.position()
                val count = channel.read(bytes, offset.toLong())
                check(count in 1..(size - offset) && bytes.position() == offset + count) {
                    "Live read expected positive progress to $size bytes, offset=$offset count=$count"
                }
            }
            budget.remaining("live positional EOF")
            check(channel.read(bytes, size.toLong()) == -1) { "Live snapshot did not end at $size bytes" }
            check(bytes.asReadOnlyBuffer().apply { flip() } == ByteBuffer.wrap(stage.bytes)) {
                "Live snapshot bytes changed"
            }
            budget.remaining("live snapshot complete")
            linked("Live snapshot")
            captured = true
        }

        fun rejected() {
            check(Looper.myLooper() != Looper.getMainLooper())
            check(captured) { "No live file observation" }
            check(identity == stage.identity) { "Dispatched source identity mismatch" }
            verifyDialogRecipe("Dispatched stage", stage.recipe, checkNotNull(recipe) { "Missing revised recipe" })
            check(bytes.position() == stage.bytes.size &&
                bytes.array().copyOf(stage.bytes.size).contentEquals(stage.bytes)) { "Dispatched bytes changed" }
            check(Files.notExists(stage.file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Rejected path not absent" }
            stage.attributes("Rejected descriptor", Os.fstat(fd), 0L)
            // Positional capture leaves the sequential position at zero.
            val retained = ByteArray(stage.bytes.size)
            DataInputStream(input).readFully(retained)
            check(input.read() == -1) { "Rejected descriptor grew" }
            check(retained.contentEquals(stage.bytes)) { "Rejected descriptor bytes changed" }
            stage.attributes("Rejected EOF", Os.fstat(fd), 0L)
        }
    }

    private enum class MotionUse { VIEW, TOUCH, EDIT }

    // Freeze the visit and its vertical owner, not a text field's own horizontal scroll.
    private class MotionFrame(val row: SemanticsNode, dialog: SemanticsNode, inside: Boolean, use: MotionUse) {
        private val chain = generateSequence(row.parent) { it.parent }.toList()
        private val owners = chain.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
        private val owner = owners.singleOrNull()
        private val axis = owner?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val root = checkNotNull(row.root)
        val viewport = owner?.boundsInRoot
        val scroll = owner?.config?.getOrNull(SemanticsActions.ScrollByOffset)
        val offset = axis?.value?.invoke() ?: 0f
        val limit = axis?.maxValue?.invoke() ?: 0f
        val origin = row.positionInRoot
        val size = row.size
        private val clip = row.boundsInRoot

        private fun same(a: SemanticsNode, b: SemanticsNode) =
            a.id == b.id && a.layoutInfo === b.layoutInfo && a.root === b.root

        init {
            val actual = chain.single { isDialog().matches(it) }
            check(same(actual, dialog)) { "Motion dialog changed" }
            check(owners.size == (if (inside) 1 else 0)) { "Unexpected Motion scroll hierarchy" }
            if (owner != null) {
                check(chain.indexOf(owner) < chain.indexOf(actual) && scroll != null)
                check(!checkNotNull(axis).reverseScrolling && limit.isFinite() && offset in 0f..limit)
            }
            for (node in listOfNotNull(row, owner, actual)) {
                check(node.root === root) { "Motion root changed" }
                check(node.layoutInfo.isAttached) { "Motion target detached" }
                check(node.layoutInfo.isPlaced) { "Motion target not placed" }
            }
            check(SemanticsProperties.Disabled !in row.config) { "Disabled Motion target" }
            when (use) {
                MotionUse.TOUCH -> checkNotNull(row.config.getOrNull(SemanticsActions.OnClick)?.action)
                MotionUse.EDIT -> checkNotNull(row.config.getOrNull(SemanticsActions.SetText)?.action)
                MotionUse.VIEW -> Unit
            }
            check(size.width > 0 && size.height > 0 && origin.x.isFinite() && origin.y.isFinite())
        }

        fun stable(first: MotionFrame) {
            check(same(row, first.row) && root === first.root) { "Motion target changed" }
            if (owner != null) check(same(owner, checkNotNull(first.owner))) { "Motion column changed" }
            check(size == first.size && viewport == first.viewport && limit == first.limit &&
                origin.x == first.origin.x) { "Motion layout changed" }
        }

        fun distance(): Float {
            val area = viewport ?: return 0f
            check(area.height >= size.height && origin.x >= area.left && origin.x + size.width <= area.right) {
                "Motion target cannot fit"
            }
            if (origin.y >= area.top && origin.y + size.height <= area.bottom) return 0f
            val delta = (origin.y + size.height / 2f - area.center.y).coerceIn(-offset, limit - offset)
            check(delta.isFinite() && delta != 0f) { "No Motion scroll available" }
            return delta
        }

        fun displayed() {
            check(distance() == 0f && clip.width == size.width.toFloat() && clip.height == size.height.toFloat()) {
                "Motion target clipped"
            }
        }
    }

    private fun exerciseHdrDialog(
        showing: MutableIntState, dismissed: AtomicInteger, calls: DialogCalls,
        timeLeft: (String) -> Long, frame: (String) -> Unit,
        stages: File, uri: (File) -> Uri, read: (File) -> ByteArray, expected: RegularHdrSource.Recipe
    ) {
        val preview = "regular-hdr-motion-preview"
        val adopt = "regular-hdr-motion-adopt"
        val cancel = "regular-hdr-motion-cancel"
        val status = "regular-hdr-motion-status"
        var visit = 1
        fun running(phase: String) = timeLeft("visit $visit $phase")
        fun settle(phase: String) = frame("visit $visit $phase")
        fun count(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
        fun await(phase: String, sample: DialogTrace.() -> String?) {
            val trace = DialogTrace("visit $visit $phase")
            trace.traced {
                compose.waitUntil(running(phase)) {
                    running(phase)
                    trace.begin()
                    trace.owner("expected visit=$visit showing=${showing.intValue} disposed=${dismissed.get()} " +
                        "consumers=${calls.first.get()}/${calls.second.get()}")
                    val matched = trace.finish(trace.sample())
                    running(phase)
                    matched
                }
                running(phase)
            }
        }
        fun observe(label: String, match: SemanticsMatcher, check: (androidx.compose.ui.semantics.SemanticsNode) -> String?) {
            await(label) {
                note("fetch one $label")
                val found = compose.onAllNodes(match).fetchSemanticsNodes()
                note("expected one $label, got ${found.size}")
                val only = found.singleOrNull()
                if (only == null) "expected one $label, got ${found.size}" else check(only)
            }
        }
        fun present(tag: String) = observe(tag, hasTestTag(tag)) { null }
        lateinit var dialog: SemanticsNode
        class MotionControl(
            val label: String, val match: SemanticsMatcher, val inside: Boolean, val use: MotionUse
        ) {
            private val active = visit
            private val anchor = dialog
            private val trace = DialogTrace("visit $active reveal $label")
            private val first = MotionFrame(compose.onNode(match).fetchSemanticsNode(), anchor, inside, use)
            private var delta = 0f
            private var consumed = 0f
            private var finalOffset = Float.NaN
            private var finalTop = Float.NaN

            private fun live() {
                running("verify $label")
                check(visit == active && showing.intValue == active && dismissed.get() == active - 1) {
                    "Lost Motion visit"
                }
            }

            private fun read(): SemanticsNode {
                live()
                val nodes = first.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                check(nodes.count { isDialog().matches(it) } == 1) { "Missing or duplicate Motion root" }
                return nodes.single { match.matches(it) }
            }

            private fun verify(node: SemanticsNode): Boolean {
                live()
                val after = MotionFrame(node, anchor, inside, use)
                after.stable(first)
                val moved = first.origin.y - after.origin.y
                val travel = after.offset - first.offset
                trace.note("requested=$delta consumed=$consumed offset=$travel movement=$moved")
                if (delta == 0f) {
                    check(travel == 0f && moved == 0f)
                } else {
                    check(travel * delta > 0f && moved == travel &&
                        kotlin.math.abs(travel - consumed) <= .5f && kotlin.math.abs(travel - delta) <= .5f)
                }
                after.displayed()
                if (finalOffset.isNaN()) {
                    finalOffset = after.offset
                    finalTop = after.origin.y
                }
                check(after.offset == finalOffset && after.origin.y == finalTop) { "Motion moved after reveal" }
                live()
                return true
            }

            val action = compose.onNode(SemanticsMatcher("verified Motion $label") {
                match.matches(it) && verify(it)
            })

            init {
                trace.traced {
                    trace.begin()
                    trace.owner("visit=$active inside=$inside")
                    trace.note("column entry")
                    val done = runBlocking {
                        withTimeoutOrNull(running("reveal $label")) {
                            withContext(AndroidUiDispatcher.Main) {
                                val before = MotionFrame(read(), anchor, inside, use)
                                before.stable(first)
                                check(before.offset == first.offset && before.origin == first.origin)
                                delta = before.distance()
                                if (delta != 0f) {
                                    val scroll = checkNotNull(before.scroll)
                                    trace.note("scroll requested=$delta")
                                    live()
                                    val used = scroll(Offset(0f, delta))
                                    consumed = used.y
                                    trace.note("scroll requested=$delta consumed=${used.x}/$consumed")
                                    live()
                                    check(used.x == 0f && delta * consumed > 0f &&
                                        kotlin.math.abs(consumed - delta) <= .5f) { "Motion scroll mismatch" }
                                }
                                true
                            }
                        }
                    }
                    check(done == true) { "Motion reveal timed out" }
                    live()
                    settle("reveal $label")
                    action.assertIsDisplayed().assertIsEnabled()
                    live()
                    trace.finish(null)
                }
            }

            // Input dispatch follows the final node lookup. Validate the live tree again inside
            // the dispatch block, without calling another synchronized Compose test operation.
            fun dispatch() {
                trace.traced {
                    trace.begin()
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        verify(read())
                    } else {
                        val ready = runBlocking {
                            withTimeoutOrNull(running("confirm $label")) {
                                withContext(AndroidUiDispatcher.Main) { verify(read()) }
                            }
                        }
                        check(ready == true) { "Motion dispatch timed out" }
                    }
                    live()
                    trace.finish(null)
                }
            }
        }
        fun touch(target: MotionControl) {
            val label = target.label
            try {
                running("dispatch $label")
                target.action.performTouchInput {
                    target.dispatch()
                    if (label == adopt) {
                        check(visit == 2)
                        calls.expect("before live touch", 0)
                        check(calls.armed.compareAndSet(false, true))
                    }
                    running("inject $label")
                    click(center)
                }
                running("injected $label")
                settle("pressed $label")
            } finally {
                if (label == adopt) calls.armed.set(false)
            }
        }
        fun press(tag: String) {
            present(tag)
            touch(MotionControl(tag, hasTestTag(tag), tag == "regular-hdr-bracket-exposures", MotionUse.TOUCH))
        }
        fun dismiss() {
            press(cancel)
            await("dismiss") {
                val disposed = dismissed.get()
                val showingNow = showing.intValue
                note("disposed=$disposed showing=$showingNow reading dialogs")
                val dialogs = count(cancel)
                note("disposed=$disposed showing=$showingNow dialogs=$dialogs reading stages")
                val roots = compose.onAllNodes(isDialog()).fetchSemanticsNodes().size
                note("disposed=$disposed showing=$showingNow dialogs=$dialogs roots=$roots reading stages")
                val remaining = requireNotNull(stages.list()).size
                if (disposed == visit && showingNow == 0 && dialogs == 0 && roots == 0 && remaining == 0) null
                else "expected disposed=$visit showing=0 dialogs=0 roots=0 files=0, got " +
                    "disposed=$disposed showing=$showingNow dialogs=$dialogs roots=$roots files=$remaining"
            }
        }
        fun singleStage(): File {
            val entries = requireNotNull(stages.listFiles())
            check(entries.size == 1) { "visit $visit expected one stage, found ${entries.size}" }
            return entries.single()
        }
        fun key(file: File): Pair<Long, Long> {
            val stat = Os.lstat(file.path)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L) {
                "visit $visit expected private regular stage"
            }
            return stat.st_dev to stat.st_ino
        }
        fun verifyStage(stage: DialogStage, phase: String) {
            running(phase)
            fun sameFile() {
                val file = singleStage()
                check(file == stage.file) { "$phase: path changed" }
                stage.attributes(phase, Os.lstat(file.path), 1L)
                check(uri(file) == stage.uri) { "$phase: URI changed" }
            }
            sameFile()
            check(read(stage.file).contentEquals(stage.bytes)) { "$phase: stage bytes changed" }
            sameFile()
            running(phase)
        }
        fun render(): DialogStage {
            observe("motion dialog root", isDialog()) { node ->
                dialog = node
                null
            }
            present(cancel)
            val strongLabel = hasText("Strong", substring = false)
            observe("Strong", strongLabel) { null }
            val strong = MotionControl("Strong", strongLabel, true, MotionUse.TOUCH)
            touch(strong)
            observe("Strong selection", strongLabel) { node ->
                val selected = node.config.getOrNull(SemanticsProperties.Selected)
                if (selected == true) null else "Strong selected=$selected"
            }
            compose.onNode(strongLabel).assertIsSelected()
            press("regular-hdr-bracket-exposures")
            val input = "regular-hdr-bracket-exposure-0"
            present(input)
            val field = MotionControl(input, hasTestTag(input), true, MotionUse.EDIT)
            running("set exposure")
            field.action.performSemanticsAction(SemanticsActions.SetText) { set ->
                field.dispatch()
                running("dispatch exposure")
                assertTrue("visit $visit exposure was not handled", set(AnnotatedString("-0.75")))
            }
            settle("exposure edit")
            observe("short exposure", hasTestTag(input)) { node ->
                val value = node.config.getOrNull(SemanticsProperties.EditableText)?.text
                if (value == "-0.75") null else "expected -0.75, present=${value != null} length=${value?.length}"
            }
            press("regular-hdr-motion-preview-action")
            await("revision preview") {
                note("reading status count")
                val errors = count(status)
                note("expected no status, found $errors, reading preview count")
                if (errors != 0) throw AssertionError("Unexpected revision status count=$errors")
                val images = count(preview)
                if (images == 1) null else "expected one image, found $images"
            }
            present(adopt)
            val image = MotionControl(preview, hasTestTag(preview), true, MotionUse.VIEW).action
            settle("before capture")
            observe("unclipped preview", hasTestTag(preview)) { node ->
                val shown = node.boundsInRoot
                val size = node.size
                val details = "size=${size.width}x${size.height} visible=${shown.width}x${shown.height}"
                when {
                    !shown.width.isFinite() || !shown.height.isFinite() -> "need finite bounds, $details"
                    size.width < 61 || size.height < 62 -> "need at least 61 x 62, $details"
                    shown.width + 1f < size.width || shown.height + 1f < size.height ->
                        "need entire image within 1 px, $details"
                    else -> null
                }
            }
            val bounds = image.fetchSemanticsNode().size
            running("capture preview")
            val capture = image.captureToImage()
            Closeable { capture.asAndroidBitmap().recycle() }.use {
                running("preview returned")
                val pixels = capture.toPixelMap()
                assertEquals(bounds.width, pixels.width)
                assertEquals(bounds.height, pixels.height)
                check(pixels.width >= 61 && pixels.height >= 62) { "visit $visit undersized capture" }
                val fit = min(pixels.width / 61f, pixels.height / 62f)
                assertTrue(fit.isFinite() && fit >= 1f)
                val rw = (61 * fit).roundToInt()
                val rh = (62 * fit).roundToInt()
                val ox = ((pixels.width - rw) / 2f).roundToInt()
                val oy = ((pixels.height - rh) / 2f).roundToInt()
                val size = "${pixels.width}x${pixels.height}, fit=${rw}x$rh at ($ox,$oy)"
                check(rw in 61..pixels.width && rh in 62..pixels.height &&
                    ox in 0..(pixels.width - rw) && oy in 0..(pixels.height - rh)) {
                    "visit $visit invalid fit: $size"
                }
                fun point(label: String, x: Int, y: Int, red: Int, green: Int, blue: Int) {
                    val detail = "visit $visit $label ($x,$y) $size"
                    check(x in ox until (ox + rw) && y in oy until (oy + rh)) { detail }
                    val pixel = pixels[x, y]
                    assertEquals("$detail alpha", 1f, pixel.alpha, 0f)
                    assertEquals("$detail red", red.toDouble(), pixel.red * 255.0, 2.0)
                    assertEquals("$detail green", green.toDouble(), pixel.green * 255.0, 2.0)
                    assertEquals("$detail blue", blue.toDouble(), pixel.blue * 255.0, 2.0)
                }
                // The highlight alone also matches the original bracket at global -1 EV.
                point("highlight", ox + (63L * rw / 122).toInt(), oy + (53L * rh / 124).toInt(),
                    207, 193, 177)
                // Fit center of columns 17..18 and rows 22..23. All four developed pixels
                // are (184..185,171..172,157), versus (146..149,136..139,124..127) at -1 EV.
                point("transition", ox + (18L * rw / 61).toInt(), oy + (23L * rh / 62).toInt(),
                    184, 171, 157)
            }
            running("read rendered stage")
            val file = singleStage()
            val id = key(file)
            val bytes = read(file)
            val decoded = RegularHdrSource.open(bytes.inputStream())
            verifyDialogRecipe("Visit $visit decoded", expected, decoded.recipe)
            val stage = DialogStage(file, uri(file), id, bytes, decoded.identity, decoded.recipe)
            verifyStage(stage, "visit $visit rendered")
            return stage
        }

        val first = render()
        val target = MotionControl(adopt, hasTestTag(adopt), false, MotionUse.TOUCH).action
        var retained: (() -> Boolean)? = null
        observe("retain adoption", hasTestTag(adopt)) { node ->
            val verified = target.fetchSemanticsNode()
            check(node.id == verified.id) { "Retained adoption ID changed" }
            check(node.layoutInfo === verified.layoutInfo) { "Retained adoption layout changed" }
            check(node.root === verified.root) { "Retained adoption root changed" }
            val enabled = node.config.getOrNull(SemanticsProperties.Disabled) == null
            val action = node.config.getOrNull(SemanticsActions.OnClick)?.action
            when {
                !enabled || action == null -> "expected enabled with click, enabled=$enabled click=${action != null}"
                !target.isDisplayed() -> "expected displayed adoption, hidden"
                else -> {
                    retained = action
                    null
                }
            }
        }
        val stale = requireNotNull(retained)
        calls.expect("before first dismissal", 0)
        dismiss()
        calls.expect("after first dismissal", 0)
        check(Files.notExists(first.file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "First path not absent" }
        visit = 2
        compose.runOnUiThread {
            running("reopen")
            check(showing.intValue == 0 && dismissed.get() == 1)
            showing.intValue = 2
        }
        settle("remounted dialog")
        val second = render()
        // The first inode may be recycled after unlink. Require a fresh path and URI,
        // then anchor this visit to its own file key and complete retained bytes.
        check(first.file != second.file) { "Second stage reused first path" }
        check(first.uri != second.uri) { "Second stage reused first URI" }
        running("pin second stage")
        second.attributes("Before pin", Os.lstat(second.file.path), 1L)
        val descriptor = java.io.FileInputStream(second.file).use { input ->
            val pin = DialogPin(second, input)
            pin.linked("Second stage")
            calls.expect("before disposed action", 0)
            val handled = compose.runOnUiThread {
                check(Looper.myLooper() == Looper.getMainLooper())
                check(showing.intValue == 2 && dismissed.get() == 1)
                running("disposed action")
                stale()
            }
            running("disposed action returned")
            assertTrue("Retained adoption did not handle the click", handled)
            settle("disposed action returned")
            calls.expect("after disposed action", 0)
            verifyStage(second, "after disposed action")
            compose.onNodeWithTag(status).assertDoesNotExist()
            compose.onNodeWithTag(preview).assertExists()
            pin.linked("Before touch")
            check(calls.pin.compareAndSet(null, pin)) { "Unexpected active pin" }
            try {
                press(adopt)
            } finally {
                calls.pin.set(null)
            }
            calls.expect("after live touch", 1)
            assertTrue("Rejected stage URI mismatch", second.uri == calls.rejected.get())
            running("check rejected descriptor")
            pin.rejected()
            running("rejected EOF")
            input.fd
        }
        check(!descriptor.valid()) { "Private read descriptor still open" }
        running("pin closed")
        present(status)
        val refusal = MotionControl(status, hasTestTag(status), true, MotionUse.VIEW).action
        refusal.assertIsDisplayed().assertTextEquals("This HDR merge changed. Open Motion protection again.")
        check(requireNotNull(stages.list()).isEmpty()) { "Unexpected staged files after rejection" }
        check(Files.notExists(second.file.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Rejected path reappeared" }
        compose.onNodeWithTag(preview).assertDoesNotExist()
        compose.onNodeWithTag(adopt).assertDoesNotExist()
        dismiss()
        calls.expect("after second dismissal", 1)
    }

    @Test fun bracketPickerBuildsSceneLinearFloatAndReopensTheExactNamedWork() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var ownedNative: Uri? = null
        try {
            RegularDngWorkspace(target).use { workspace ->
                val referenceBytes = bracket(0.0, 0, 0)
                val shortBytes = bracket(-1.0, 3, -2)
                val reference = workspace.png("hdr-reference", referenceBytes)
                val short = workspace.png("hdr-short", shortBytes)
                val project = "Scene-linear bracket fixture"
                workspace.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    fun stops(label: String, value: String) = compose.onNode(hasSetTextAction() and hasText(label))
                        .performScrollTo().performTextReplacement(value)
                    editor.waitText("Exposure stops for photo 2")
                    stops("Exposure stops for photo 1", "0")
                    stops("Exposure stops for photo 2", "-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
                        .assertIsEnabled().performClick()
                    editor.waitText("Scene-linear HDR · SDR preview")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    ownedNative = opened.uri
                    assertEquals(EditDocument(), opened.document)
                    assertEquals(target.packageName + ".hdrmerge", opened.uri.authority)
                    val decoded = requireNotNull(target.contentResolver.openInputStream(opened.uri)).use {
                        RegularHdrSource.open(it, opened.precision)
                    }
                    assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), decoded.recipe.crop)
                    assertEquals(listOf(sha(shortBytes), sha(referenceBytes)),
                        decoded.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(listOf(-1.0, 0.0), decoded.recipe.inputs.map { it.stops })
                    assertEquals(listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0)),
                        decoded.recipe.inputs.map { it.offset })
                    assertEquals(sha(referenceBytes), decoded.recipe.referenceSha256)
                    val row = FloatArray(61 * 3)
                    decoded.readLinearRow(26, row)
                    assertEquals(1.25f, row[31 * 3], .00015f)
                    editor.setExposure(-1f, "-1.00")
                    editor.saveProject(project)
                    editor.awaitRegular { it.savedRef != null && it.document.grade.exposure == -1f }
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
                workspace.withEditor(compose) { fresh ->
                    fresh.waitText("Options")
                    fresh.openProject(project)
                    val loaded = fresh.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT &&
                        it.savedRef != null && it.document.grade.exposure == -1f }
                    assertEquals(ownedNative, loaded.uri)
                    assertEquals(61, loaded.precision?.width)
                    assertEquals(62, loaded.precision?.height)
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
            }
        } finally {
            ownedNative?.lastPathSegment?.takeIf {
                it.matches(Regex("[0-9a-f-]{36}\\.gzhdr"))
            }?.let { name -> File(File(target.applicationContext.filesDir, "regular-hdr-v1"), name).delete() }
        }
    }

    @Test fun manualBracketOffsetsCropTheMergeAndSurviveNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var nativeUri: Uri? = null
        try {
            RegularDngWorkspace(context).use { workspace ->
                val referenceBytes = bracket(0.0, 0, 0)
                val shortBytes = bracket(-1.0, 3, -2)
                val reference = workspace.png("manual-hdr-reference", referenceBytes)
                val short = workspace.png("manual-hdr-short", shortBytes)
                val destination = workspace.png("manual-hdr-sdr", byteArrayOf(7, 31))
                val project = "Manually aligned HDR"
                workspace.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    editor.waitText("Exposure stops for photo 2")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                        .performScrollTo().performTextReplacement("0")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                        .performScrollTo().performTextReplacement("-1")
                    compose.onNodeWithText("Manual", substring = false).performScrollTo().performClick()
                    compose.onNodeWithTag("regular-hdr-manual-x-0").assertDoesNotExist()
                    val horizontal = compose.onNodeWithTag("regular-hdr-manual-x-1")
                    val vertical = compose.onNodeWithTag("regular-hdr-manual-y-1")
                    val merge = compose.onNodeWithTag("regular-hdr-merge-submit")
                    horizontal.performScrollTo().performTextReplacement("3")
                    vertical.performScrollTo().performTextReplacement("-2")
                    compose.onNodeWithText("Changing the reference clears all entered alignment offsets.", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    val secondReference = compose.onNodeWithTag("regular-hdr-reference-1")
                    secondReference.performScrollTo().assertIsEnabled().performTouchInput { click(center) }
                    secondReference.assertIsSelected()
                    assertEquals("0", compose.onNodeWithTag("regular-hdr-manual-x-0").performScrollTo()
                        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    assertEquals("0", compose.onNodeWithTag("regular-hdr-manual-y-0").performScrollTo()
                        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    val firstReference = compose.onNodeWithTag("regular-hdr-reference-0")
                    firstReference.performScrollTo().assertIsEnabled().performTouchInput { click(center) }
                    firstReference.assertIsSelected()
                    assertEquals("0", horizontal.performScrollTo()
                        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    assertEquals("0", vertical.performScrollTo()
                        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    horizontal.performScrollTo().performTextReplacement("13")
                    merge.assertIsNotEnabled()
                    horizontal.performScrollTo().performTextReplacement("12")
                    vertical.performScrollTo().performTextReplacement("-12")
                    merge.performScrollTo().assertIsEnabled().performClick()
                    editor.waitText("The aligned bracket has too little common coverage.")

                    // The known automatic alignment is (3,-2). This deliberate extra pixel must
                    // move the sampling and narrow the crop, proving the app uses the entered shift.
                    horizontal.performScrollTo().performTextReplacement("4")
                    vertical.performScrollTo().performTextReplacement("-2")
                    merge.performScrollTo().assertIsEnabled().performClick()
                    editor.waitText("Scene-linear HDR · SDR preview")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    nativeUri = opened.uri
                    val native = RegularHdrSource.open(workspace.read(opened.uri).inputStream(), opened.precision)
                    assertEquals(RegularHdrAlignment.Crop(0, 2, 60, 62), native.recipe.crop)
                    assertEquals(listOf(sha(shortBytes), sha(referenceBytes)),
                        native.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(sha(referenceBytes), native.recipe.referenceSha256)
                    assertEquals(listOf(RegularHdrAlignment.Offset(4, -2), RegularHdrAlignment.Offset(0, 0)),
                        native.recipe.inputs.map { it.offset })
                    val row = FloatArray(60 * 3)
                    native.readLinearRow(26, row)
                    assertEquals(1.25f, row[31 * 3], .00015f)
                    editor.setExposure(-1f, "-1.00")
                    editor.saveProject(project)
                    editor.awaitRegular { it.savedRef?.name == project }
                }
                workspace.withEditor(compose) { editor ->
                    editor.waitText("Options")
                    editor.openProject(project)
                    val reopened = editor.awaitRegular { it.savedRef?.name == project &&
                        it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    assertEquals(nativeUri, reopened.uri)
                    assertEquals(EditDocument(grade = Grade(exposure = -1f)), reopened.document)
                    openToneDialog(editor)
                    selectWhiteProof(editor, 2, intArrayOf(181, 168, 154), width = 60)
                    editor.expectHdrSdrPngDestination()
                    compose.onNodeWithTag("regular-hdr-sdr-export").assertIsEnabled()
                        .performTouchInput { click(center) }
                    editor.deliverPngExport(destination) {
                        assertArrayEquals(byteArrayOf(7, 31), workspace.read(destination))
                    }
                    editor.waitText("Saved 60 × 62 · Tone-mapped SDR · 16-bit PNG", substring = true)
                    val srgb16 = readOpaqueSrgbPixel(workspace.read(destination), 31, 26, width = 60)
                    val expected = intArrayOf(46_412, 43_137, 39_505)
                    expected.indices.forEach { i ->
                        assertEquals(expected[i].toDouble(), srgb16[i].toDouble(), 4.0)
                    }
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
            }
        } finally {
            nativeUri?.lastPathSegment?.takeIf {
                it.matches(Regex("[0-9a-f-]{36}\\.gzhdr"))
            }?.let { name -> File(File(context.applicationContext.filesDir, "regular-hdr-v1"), name).delete() }
        }
    }

    @Test fun mixedProfileBracketKeepsSignedHighlightAndArchivesBothOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originals = listOf(bracket(-1.0, 3, -2, displayP3Tiff = true), bracket(0.0, 0, 0))
        var nativeUri: Uri? = null
        var restoredUri: Uri? = null
        try {
            RegularDngWorkspace(context).use { sender ->
                val short = sender.tiff("mixed-hdr-short", originals[0])
                val reference = sender.png("mixed-hdr-reference", originals[1])
                val archive = sender.photoPackage("mixed-hdr")
                val project = "Mixed profile HDR"
                lateinit var exact: RegularHdrSource
                lateinit var saved: NativeRegularState
                sender.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    editor.waitText("Exposure stops for photo 2")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                        .performScrollTo().performTextReplacement("0")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                        .performScrollTo().performTextReplacement("-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo().assertIsEnabled().performClick()
                    val mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    nativeUri = mounted.uri
                    val native = sender.read(mounted.uri)
                    DataInputStream(native.inputStream()).use {
                        assertEquals(0x475a4852, it.readInt())
                        assertEquals(7, it.readUnsignedShort())
                    }
                    exact = RegularHdrSource.open(native.inputStream(), mounted.precision)
                    assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), exact.recipe.crop)
                    assertEquals(listOf(RegularPrecisionFormat.TIFF16, RegularPrecisionFormat.PNG16),
                        exact.recipe.inputs.map { it.format })
                    assertEquals(listOf(PrecisionTiff16.ColorSpace.DISPLAY_P3, PrecisionTiff16.ColorSpace.SRGB),
                        exact.recipe.inputs.map { it.colorSpace })
                    assertEquals(originals.map(::sha), exact.recipe.inputs.map { it.identity.sha256 })
                    val row = FloatArray(61 * 3)
                    exact.readLinearRow(26, row)
                    // The reference clips. In the -1 EV TIFF, P3 red 0.90 is valid even though
                    // its working-space red is above 1. Keep the signed D65 result at zero EV.
                    val expected = floatArrayOf(1.2249402f, -.0420570f, -.0196376f).map { it * 1.80f }.toFloatArray()
                    assertArrayEquals(expected, row.copyOfRange(31 * 3, 32 * 3), .00015f)
                    assertEquals(20, exact.count(com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Decision.SINGLE_USABLE))
                    editor.setExposure(-1f, "-1.00")
                    editor.saveProject(project, scrollToCommand = true)
                    saved = editor.awaitRegular { it.savedRef?.name == project && it.document.grade.exposure == -1f }
                    assertEquals(saved.savedRef, requireNotNull(ProjectStore.loadNamed(sender.storage, project)).project)
                }
                sender.withEditor(compose) { editor ->
                    editor.waitText("Options")
                    editor.openProject(project, restoredPhoto = true)
                    val named = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                    assertEquals(nativeUri, named.uri)
                    assertEquals(-1f, named.document.grade.exposure)
                    assertPackagedHdr(sender, named, exact, originals)
                    editor.sendPhotoPackage(archive)
                    editor.waitText("Photo package saved")
                }
                val archiveBytes = sender.read(archive)
                sender.removeOwned(short)
                sender.removeOwned(reference)
                RegularDngWorkspace(context).use { receiver ->
                    receiver.withEditor(compose) { editor ->
                        editor.openPhotoPackage(archive)
                        editor.waitText("Photo package opened")
                        val restored = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                        restoredUri = restored.uri
                        assertNotEquals(nativeUri, restored.uri)
                        assertEquals(-1f, restored.document.grade.exposure)
                        assertPackagedHdr(receiver, restored, exact, originals)
                        assertArrayEquals(archiveBytes, sender.read(archive))
                    }
                }
            }
        } finally {
            nativeUri?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzhdr")) }?.let {
                File(File(context.applicationContext.filesDir, "regular-hdr-v1"), it).delete()
            }
            removePackagedHdr(context, restoredUri, originals)
        }
    }

    @Test fun portableHdrRestoresTheVerifiedBracketAndFloatMasterWithoutTheProviders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originals = listOf(bracket(-1.0, 3, -2), bracket(0.0, 0, 0))
        var nativeFile: Uri? = null
        var packagedFile: Uri? = null
        try {
            RegularDngWorkspace(context).use { sending ->
                val short = sending.png("package-short", originals[0])
                val reference = sending.png("package-reference", originals[1])
                val archive = sending.photoPackage("hdr-complete-bracket")
                lateinit var captured: NativeRegularState
                lateinit var exact: RegularHdrSource
                sending.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    editor.waitText("Exposure stops for photo 2")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                        .performScrollTo().performTextReplacement("0")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                        .performScrollTo().performTextReplacement("-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo().assertIsEnabled().performClick()
                    val initial = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    nativeFile = initial.uri
                    exact = sending.read(initial.uri).inputStream().use { RegularHdrSource.open(it, initial.precision) }
                    editor.setExposure(-1f, "-1.00")
                    captured = editor.awaitRegular { it.document.grade.exposure == -1f }
                    editor.sendPhotoPackage(short)
                    editor.waitText("Photo package could not be saved")
                    assertArrayEquals(originals[0], sending.read(short))
                    assertArrayEquals(originals[1], sending.read(reference))
                    editor.sendPhotoPackage(archive, retry = true)
                    editor.waitText("Photo package saved")
                    assertEquals(captured, editor.awaitRegular { it.ownerId == captured.ownerId })
                }
                val archiveBytes = sending.read(archive)
                val magic = "GZREGULAR-PHOTO-4\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, archiveBytes.copyOfRange(0, magic.size))
                for (local in listOf(short, reference, nativeFile)) {
                    assertFalse(archiveBytes.toString(Charsets.UTF_8).contains(checkNotNull(local).toString()))
                }
                val corrupt = sending.photoPackage("hdr-corrupt-last-source", archiveBytes.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
                })
                sending.removeOwned(short)
                sending.removeOwned(reference)
                RegularDngWorkspace(context).use { receiving ->
                    com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile.open(receiving.storage, archive) {}.use { staged ->
                        val files = com.greenezone.gzphotoeditor.editor.NativeWorkFiles(receiving.storage)
                        val identity = requireNotNull(staged.precision)
                        assertTrue(files.ownsRegularManagedSource(staged.uri, identity, RegularPrecisionFormat.HDR_FLOAT))
                        assertFalse(files.ownsRegularManagedSource(staged.uri, identity, RegularPrecisionFormat.FOCUS_FLOAT))
                    }
                    val prior = receiving.png("hdr-receiver-prior", RegularDngTestBytes.regularPng())
                    lateinit var mounted: NativeRegularState
                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(prior)
                        val previous = editor.awaitRegular { it.uri == prior }
                        editor.openPhotoPackage(corrupt)
                        editor.waitText("This photo package could not be opened", substring = true)
                        assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                        editor.openPhotoPackage(archive)
                        editor.waitText("Photo package opened")
                        mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT &&
                            it.document == captured.document }
                        packagedFile = mounted.uri
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertNotEquals(nativeFile, mounted.uri)
                        assertEquals(captured.reset, mounted.reset)
                        assertEquals(captured.history, mounted.history)
                        assertNull(mounted.savedRef)
                        assertPackagedHdr(receiving, mounted, exact, originals)
                        editor.undo()
                        editor.exposureValue("+0.00")
                        editor.redo()
                        editor.exposureValue("-1.00")
                        editor.saveProject("Portable native HDR")
                    }
                    val destination = receiving.png("portable-hdr-sdr-output", byteArrayOf(9, 13, 30))
                    receiving.withEditor(compose) { editor ->
                        editor.openProject("Portable native HDR")
                        val named = editor.awaitRegular { it.ownerId != mounted.ownerId &&
                            it.savedRef?.name == "Portable native HDR" && it.document == captured.document }
                        assertEquals(mounted.uri, named.uri)
                        assertEquals(mounted.precision, named.precision)
                        assertPackagedHdr(receiving, named, exact, originals)
                        val before = receiving.read(named.uri)
                        openToneDialog(editor)
                        selectWhiteProof(editor, 2, intArrayOf(181, 168, 154))
                        editor.expectHdrSdrPngDestination()
                        compose.onNodeWithTag("regular-hdr-sdr-export").assertIsDisplayed().assertIsEnabled()
                            .performTouchInput { click(center) }
                        editor.deliverPngExport(destination) {
                            assertArrayEquals(byteArrayOf(9, 13, 30), receiving.read(destination))
                        }
                        editor.waitText("Saved 61 × 62 · Tone-mapped SDR · 16-bit PNG", substring = true)
                        val srgb16 = readOpaqueSrgbPixel(receiving.read(destination), 31, 26)
                        val expected = intArrayOf(46_412, 43_137, 39_505)
                        for (channel in 0..2) assertEquals(expected[channel].toDouble(), srgb16[channel].toDouble(), 4.0)
                        assertArrayEquals(before, receiving.read(named.uri))
                        assertPackagedHdr(receiving, named, exact, originals)
                        assertArrayEquals(archiveBytes, sending.read(archive))
                    }
                }
            }
        } finally {
            nativeFile?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzhdr")) }?.let {
                File(File(context.applicationContext.filesDir, "regular-hdr-v1"), it).delete()
            }
            removePackagedHdr(context, packagedFile, originals)
        }
    }

    private fun removePackagedHdr(context: Context, packagedUri: Uri?, originals: List<ByteArray>) {
        packagedUri?.let { uri ->
            val segments = uri.pathSegments
            check(uri.authority == context.packageName + ".nativework" && segments.size == 3 &&
                segments.first() == "regular-package-sources" && segments.last() == "original.photo")
            val id = java.util.UUID.fromString(segments[1]).toString()
            check(id == segments[1])
            val directory = File(context.applicationContext.filesDir, "regular-package-sources-v1/$id")
            val allowed = setOf("original.photo", "original.sha256", "managed.format") + originals.map { sha(it) + ".hdr-input" }
            val files = requireNotNull(directory.listFiles())
            assertEquals(allowed, files.map { it.name }.toSet())
            files.forEach { assertTrue(it.delete()) }
            assertTrue(directory.delete())
        }
    }

    @Test fun linkedHdrPackageMatchesAllOriginalsWithoutDependingOnPickerOrder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originals = listOf(bracket(-1.0, 3, -2), bracket(0.0, 0, 0))
        var native: Uri? = null
        var receivingNative: Uri? = null
        try {
            RegularDngWorkspace(context).use { sending ->
                val short = sending.png("linked-hdr-short", originals[0])
                val reference = sending.png("linked-hdr-reference", originals[1])
                val packageUri = sending.photoPackage("linked-hdr-bracket")
                lateinit var captured: NativeRegularState
                lateinit var exact: RegularHdrSource
                sending.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    editor.waitText("Exposure stops for photo 2")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                        .performScrollTo().performTextReplacement("0")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                        .performScrollTo().performTextReplacement("-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo().assertIsEnabled().performClick()
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    native = opened.uri
                    exact = sending.read(opened.uri).inputStream().use { RegularHdrSource.open(it, opened.precision) }
                    val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
                    // The native store can acknowledge before this Activity mounts the developed photo.
                    compose.waitUntil(15_000) { compose.onAllNodes(exposure).fetchSemanticsNodes().size == 1 }
                    editor.exposureValue("+0.00")
                    editor.setExposure(-1f, "-1.00")
                    captured = editor.awaitRegular { it.document.grade.exposure == -1f }
                    editor.sendPhotoPackage(packageUri, withOriginal = false)
                    editor.waitText("Photo package saved")
                    for ((uri, bytes) in listOf(short, reference).zip(originals)) assertArrayEquals(bytes, sending.read(uri))
                }
                val packageBytes = sending.read(packageUri)
                val magic = "GZREGULAR-PHOTO-7\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, packageBytes.copyOfRange(0, magic.size))
                for (original in originals) {
                    assertFalse(packageBytes.toString(Charsets.ISO_8859_1).contains(original.toString(Charsets.ISO_8859_1)))
                }
                sending.removeOwned(short)
                sending.removeOwned(reference)
                RegularDngWorkspace(context).use { receiving ->
                    val previous = receiving.png("linked-hdr-receiver", RegularDngTestBytes.regularPng())
                    val correctShort = receiving.png("separately-named-bracket-short", originals[0])
                    val correctReference = receiving.png("separately-named-bracket-reference", originals[1])
                    val wrong = receiving.png("changed-bracket", originals[0].copyOf().also {
                        it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
                    })
                    lateinit var mounted: NativeRegularState
                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(previous)
                        val state = editor.awaitRegular { it.uri == previous }
                        editor.openPhotoPackage(packageUri)
                        editor.waitText("Original photos needed")
                        editor.choosePackageOriginals(emptyList())
                        editor.waitText("Original photos needed")
                        assertEquals(state, editor.awaitRegular { it.ownerId == state.ownerId })
                        editor.choosePackageOriginals(listOf(correctReference, wrong))
                        editor.waitText("The selected photos do not match all of the package's originals.")
                        assertEquals(state, editor.awaitRegular { it.ownerId == state.ownerId })
                        editor.choosePackageOriginals(listOf(correctReference, correctShort))
                        editor.waitText("Photo package opened")
                        mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT &&
                            it.document == captured.document }
                        receivingNative = mounted.uri
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertEquals(captured.history, mounted.history)
                        receiving.removeOwned(correctShort)
                        receiving.removeOwned(correctReference)
                        assertPackagedHdr(receiving, mounted, exact, originals)
                        editor.saveProject("Portable linked HDR")
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.openProject("Portable linked HDR")
                        val saved = editor.awaitRegular { it.ownerId != mounted.ownerId &&
                            it.savedRef?.name == "Portable linked HDR" && it.document == captured.document }
                        assertEquals(mounted.uri, saved.uri)
                        assertEquals(mounted.precision, saved.precision)
                        assertPackagedHdr(receiving, saved, exact, originals)
                    }
                }
            }
        } finally {
            native?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzhdr")) }?.let {
                File(File(context.applicationContext.filesDir, "regular-hdr-v1"), it).delete()
            }
            receivingNative?.let { uri ->
                val segments = uri.pathSegments
                check(uri.authority == context.packageName + ".nativework" && segments.size == 3 &&
                    segments.first() == "regular-package-sources" && segments.last() == "original.photo")
                val id = java.util.UUID.fromString(segments[1]).toString()
                check(id == segments[1])
                val folder = File(context.applicationContext.filesDir, "regular-package-sources-v1/$id")
                val names = setOf("original.photo", "original.sha256", "managed.format") + originals.map { sha(it) + ".hdr-input" }
                val files = requireNotNull(folder.listFiles())
                assertEquals(names, files.map { it.name }.toSet())
                files.forEach { assertTrue(it.delete()) }
                assertTrue(folder.delete())
            }
        }
    }

    @Test fun linkedHdrPackageKeepsSavedMotionFallbackAcrossRelocatedOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Relocated HDR fallback"
        val originals = listOf(bracket(-1.0, 3, -2, highlightRed = .54f), bracket(0.0, 0, 0, highlightRed = .40f))
        val masterDirectory = File(context.applicationContext.filesDir, "regular-hdr-v1")
        check(masterDirectory.mkdirs() || masterDirectory.isDirectory)
        val masterFile = File(masterDirectory, "${java.util.UUID.randomUUID()}.gzhdr")
        val masterUri = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", masterFile)
        var managedUri: Uri? = null
        try {
            RegularDngWorkspace(context).use { sending ->
                val sentShort = sending.png("fallback-sender-short", originals[0])
                val sentReference = sending.png("fallback-sender-reference", originals[1])
                val sentUris = listOf(sentShort, sentReference)
                val seed = seedHdrWithMotionFallback(sending, masterFile, masterUri, sentUris, originals)
                val masterBytes = sending.read(masterUri)
                assertEquals(8, ByteBuffer.wrap(masterBytes).getShort(4).toInt())
                val exact = masterBytes.inputStream().use { RegularHdrSource.open(it, seed.precision) }
                assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), exact.recipe.crop)
                assertEquals(listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0)),
                    exact.recipe.inputs.map { it.offset })
                assertEquals(sha(originals[1]), exact.recipe.referenceSha256)
                assertEquals(sha(originals[0]), exact.recipe.motionReferenceSha256)
                val packageUri = sending.photoPackage("linked-hdr-motion-fallback")
                lateinit var exported: NativeRegularState

                sending.withEditor(compose) { editor ->
                    val exposure = hasContentDescription("Adjust Exposure", substring = false) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(exposure).fetchSemanticsNodes().size == 1 }
                    editor.exposureValue("+0.00")
                    editor.setExposure(-1f, "-1.00")
                    exported = editor.awaitRegular {
                        it.ownerId == seed.ownerId && it.uri == masterUri && it.document.grade.exposure == -1f
                    }
                    editor.sendPhotoPackage(packageUri, withOriginal = false)
                    editor.waitText("Photo package saved")
                    assertArrayEquals(masterBytes, sending.read(masterUri))
                    sentUris.zip(originals).forEach { (uri, bytes) -> assertArrayEquals(bytes, sending.read(uri)) }
                }
                val packageBytes = sending.read(packageUri)
                val magic = "GZREGULAR-PHOTO-7\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, packageBytes.copyOfRange(0, magic.size))
                val payload = packageBytes.toString(Charsets.ISO_8859_1)
                for (original in originals) assertFalse(payload.contains(original.toString(Charsets.ISO_8859_1)))

                RegularDngWorkspace(context).use { receiving ->
                    val previous = receiving.png("fallback-receiver-active", RegularDngTestBytes.regularPng())
                    val relocatedShort = receiving.png("fallback-receiver-short", originals[0])
                    val relocatedReference = receiving.png("fallback-receiver-reference", originals[1])
                    val relocatedUris = listOf(relocatedShort, relocatedReference)
                    assertTrue(sentUris.intersect(relocatedUris.toSet()).isEmpty())
                    sentUris.forEach(sending::removeOwned)
                    lateinit var mounted: NativeRegularState
                    lateinit var named: NativeRegularState

                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(previous)
                        val prior = editor.awaitRegular { it.uri == previous }
                        editor.openPhotoPackage(packageUri)
                        editor.waitText("Original photos needed")
                        assertEquals(prior.ownerId, editor.awaitRegular { it.uri == previous }.ownerId)
                        editor.choosePackageOriginals(listOf(relocatedReference, relocatedShort))
                        editor.waitText("Photo package opened")
                        mounted = editor.awaitRegular {
                            it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT && it.document == exported.document
                        }
                        managedUri = mounted.uri
                        assertNotEquals(prior.ownerId, mounted.ownerId)
                        assertNotEquals(exported.ownerId, mounted.ownerId)
                        assertNotEquals(exported.uri, mounted.uri)
                        assertNotEquals(exported.precision?.sha256, mounted.precision?.sha256)
                        assertNull(mounted.savedRef)
                        assertEquals(exported.history, mounted.history)
                        relocatedUris.zip(originals).forEach { (uri, bytes) -> assertArrayEquals(bytes, receiving.read(uri)) }
                        relocatedUris.forEach(receiving::removeOwned)
                        val actual = assertPackagedHdr(receiving, mounted, exact, originals)
                        for (input in actual.recipe.inputs) {
                            val retained = Uri.parse(input.uri)
                            assertEquals(mounted.uri.authority, retained.authority)
                            assertEquals(mounted.uri.pathSegments.dropLast(1) + "${input.identity.sha256}.hdr-input",
                                retained.pathSegments)
                        }
                        val row = FloatArray(actual.identity.width * 3)
                        for ((x, y, red) in listOf(Triple(13, 17, .328f), Triple(31, 26, .54f))) {
                            actual.readLinearRow(y, row)
                            assertEquals("Red at ($x, $y)", red, row[x * 3], .00006f)
                            assertEquals("Green at ($x, $y)", red * .85f, row[x * 3 + 1], .00006f)
                            assertEquals("Blue at ($x, $y)", red * .70f, row[x * 3 + 2], .00006f)
                        }
                        editor.saveProject(name)
                        named = editor.awaitRegular { it.ownerId == mounted.ownerId && it.savedRef?.name == name }
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.openProject(name, restoredPhoto = true)
                        val reopened = editor.awaitRegular {
                            it.ownerId != named.ownerId && it.savedRef == named.savedRef && it.document == exported.document
                        }
                        assertEquals(mounted.uri, reopened.uri)
                        assertEquals(mounted.precision, reopened.precision)
                        val reopenedMaster = receiving.read(reopened.uri).inputStream().use {
                            RegularHdrSource.open(it, reopened.precision)
                        }
                        assertEquals(exact.recipe.motionReferenceSha256, reopenedMaster.recipe.motionReferenceSha256)
                    }
                }
            }
        } finally {
            masterFile.delete()
            removePackagedHdr(context, managedUri, originals)
        }
    }

    private fun seedHdrWithMotionFallback(
        workspace: RegularDngWorkspace, masterFile: File, masterUri: Uri, uris: List<Uri>, originals: List<ByteArray>
    ): NativeRegularState {
        val brackets = originals.mapIndexed { index, bytes ->
            val source = bytes.inputStream().use { RegularHdrDevelop.openBracket(it, bytes.size.toLong()) }
            RegularHdrDevelop.Bracket(uris[index].toString(), index - 1.0, source)
        }
        val policy = RegularHdrMerge.MotionProtection.STRONG
        val offsets = listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0))
        val initial = RegularHdrDevelop.prepare(
            brackets, reference = 1, motionProtection = policy, manualOffsets = offsets, checkActive = {}
        )
        val revised = RegularHdrDevelop.revise(
            initial.recipe, brackets, policy, offsets, motionRegion = null, secondaryMotionRegion = null,
            motionReferenceSha256 = brackets.first().source.identity.sha256, checkActive = {}
        )
        masterFile.outputStream().use { RegularHdrSource.write(it, revised.recipe, revised.plan) }
        val identity = masterFile.inputStream().use { RegularHdrSource.open(it).identity }
        val owner = java.util.UUID.randomUUID().toString()
        val edits = EditDocument()
        val regular = NativeRegularState(
            ownerId = owner, sourceId = owner, sourceRevision = 0L, contentRevision = 1L, uri = masterUri,
            document = edits, entry = edits, clean = edits, reset = edits, history = EditHistory(), savedRef = null,
            precision = identity, precisionFormat = RegularPrecisionFormat.HDR_FLOAT
        )
        runBlocking {
            val catalog = workspace.store.recover() as NativeWorkResult.Ok
            check(catalog.value.active == null)
            val prepared = workspace.store.prepare(NativeWorkState(owner, NativeWorkMode.REGULAR, regular,
                pro = null, link = null)) as NativeWorkResult.Ok
            try {
                check(workspace.store.acknowledge(catalog.value.revision, prepared.value) is NativeWorkResult.Ok)
            } finally {
                workspace.store.release(prepared.value)
            }
        }
        return regular
    }

    private fun assertPackagedHdr(
        workspace: RegularDngWorkspace, state: NativeRegularState, expected: RegularHdrSource,
        originals: List<ByteArray>
    ): RegularHdrSource {
        val actual = workspace.read(state.uri).inputStream().use { RegularHdrSource.open(it, state.precision) }
        assertEquals(expected.recipe.crop, actual.recipe.crop)
        assertEquals(expected.recipe.referenceSha256, actual.recipe.referenceSha256)
        assertEquals(expected.recipe.motionProtection, actual.recipe.motionProtection)
        assertEquals(expected.recipe.motionReferenceSha256, actual.recipe.motionReferenceSha256)
        assertEquals(expected.recipe.motionRegion, actual.recipe.motionRegion)
        assertEquals(expected.recipe.secondaryMotionRegion, actual.recipe.secondaryMotionRegion)
        assertEquals(expected.recipe.inputs, actual.recipe.inputs.zip(expected.recipe.inputs).map { (next, prior) ->
            next.copy(uri = prior.uri)
        })
        actual.recipe.inputs.forEachIndexed { i, input ->
            assertArrayEquals(originals[i], workspace.read(Uri.parse(input.uri)))
        }
        for (decision in com.greenezone.gzphotoeditor.editor.RegularHdrMerge.Decision.entries) {
            assertEquals(expected.count(decision), actual.count(decision))
        }
        val expectedRow = FloatArray(expected.identity.width * 3)
        val actualRow = FloatArray(expectedRow.size)
        for (y in 0 until expected.identity.height) {
            expected.readLinearRow(y, expectedRow)
            actual.readLinearRow(y, actualRow)
            assertArrayEquals(expectedRow, actualRow, 0f)
        }
        return actual
    }

    @Test fun explicitSdrWhitePointMatchesTheProofAndColdRetryWithoutReplacingHdr() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val projectName = "Native HDR SDR proof fixture"
        var ownedNative: File? = null
        try {
            RegularDngWorkspace(context).use { workspace ->
                val referenceBytes = bracket(0.0, 0, 0)
                val shortBytes = bracket(-1.0, 3, -2)
                val reference = workspace.png("tone-map-reference", referenceBytes)
                val short = workspace.png("tone-map-short", shortBytes)
                val firstSentinel = byteArrayOf(18, 32, 44, 67)
                val finalSentinel = byteArrayOf(71, 88, 99, 111)
                val protected = workspace.png("hdr-protected-original-destination", firstSentinel)
                val destination = workspace.png("hdr-sdr-retry", finalSentinel)
                val journal = PendingExportJournal(workspace.storage.filesDir)
                lateinit var prior: NativeRegularState
                lateinit var opened: NativeRegularState
                lateinit var exact: ByteArray

                workspace.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    editor.waitText("Exposure stops for photo 2")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                        .performScrollTo().performTextReplacement("0")
                    compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                        .performScrollTo().performTextReplacement("-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
                        .assertIsEnabled().performClick()
                    val state = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    val name = requireNotNull(state.uri.lastPathSegment)
                    assertTrue(name.matches(Regex("[0-9a-f-]{36}\\.gzhdr")))
                    ownedNative = File(File(context.applicationContext.filesDir, "regular-hdr-v1"), name)
                    exact = workspace.read(state.uri)
                    assertEquals(state.precision?.sha256, sha(exact))
                    assertHdrHighlight(exact)

                    // The durable HDR receipt can arrive before the Develop slider is ready.
                    editor.waitText("Scene-linear HDR · SDR preview")
                    editor.waitText("+0.00")
                    val editableExposure = hasContentDescription("Adjust Exposure", substring = false) and
                        SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and isEnabled()
                    val exposure = compose.onNode(editableExposure, useUnmergedTree = true)
                    compose.waitUntil(15_000) { exposure.isDisplayed() }
                    exposure.assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-1f)) }
                    editor.waitText("-1.00")
                    assertEquals(-1f, exposure.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                    prior = editor.awaitRegular { it.ownerId == state.ownerId && it.document.grade.exposure == -1f }
                    openToneDialog(editor)
                    selectWhiteProof(editor, 8, intArrayOf(171, 159, 146))
                    compose.onNodeWithText("Cancel").assertIsDisplayed().performTouchInput { click(center) }
                    compose.onNodeWithTag("regular-hdr-sdr-proof").assertDoesNotExist()
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })
                    assertArrayEquals(firstSentinel, workspace.read(protected))
                    assertArrayEquals(exact, workspace.read(state.uri))
                    editor.saveProject(projectName)
                    prior = editor.awaitRegular { it.ownerId == state.ownerId && it.savedRef != null &&
                        it.clean.grade.exposure == -1f }
                }

                workspace.withEditor(compose) { editor ->
                    val recovered = editor.awaitRegular { it.ownerId == prior.ownerId }
                    assertEquals(prior, recovered)
                    editor.openProject(projectName)
                    opened = editor.awaitRegular { it.ownerId != prior.ownerId && it.savedRef == prior.savedRef &&
                        it.precision == prior.precision && it.document.grade.exposure == -1f }
                    openToneDialog(editor)
                    selectWhiteProof(editor, 2, intArrayOf(181, 168, 154))
                    editor.expectHdrSdrPngDestination()
                    compose.onNodeWithTag("regular-hdr-sdr-export").assertIsDisplayed()
                        .assertIsEnabled().performTouchInput { click(center) }
                    // FileProvider resolves its path irrespective of the URI query.
                    val alias = opened.uri.buildUpon().encodedQuery("same-source=1").build()
                    assertNotEquals(opened.uri, alias)
                    assertArrayEquals(exact, workspace.read(alias))
                    editor.deliverPngExport(alias) {
                        val held = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(RegularHdrWhitePoint.TWO, PhotoExportRequest.decode(held)?.hdrWhitePoint)
                    }
                    editor.waitText("Resume export")
                    val blocked = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.RETRY, blocked.phase)
                    assertEquals(opened.precision, PhotoExportRequest.decode(blocked)?.precision)
                    assertEquals(RegularHdrWhitePoint.TWO, PhotoExportRequest.decode(blocked)?.hdrWhitePoint)
                    assertArrayEquals(exact, workspace.read(opened.uri))
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                    compose.onNodeWithText("Discard request").assertIsEnabled().performClick()
                    assertNull(journal.read(ExportWorkspace.PHOTO))

                    openToneDialog(editor)
                    selectWhiteProof(editor, 2, intArrayOf(181, 168, 154))
                    editor.expectHdrSdrPngDestination()
                    compose.onNodeWithTag("regular-hdr-sdr-export").assertIsDisplayed()
                        .assertIsEnabled().performTouchInput { click(center) }
                    val alternate = changeFirstSceneSample(exact)
                    assertEquals(exact.size, alternate.size)
                    assertNotEquals(sha(exact), RegularHdrSource.open(alternate.inputStream()).identity.sha256)
                    try {
                        editor.deliverPngExport(protected) {
                            val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                            assertEquals(opened.ownerId, record.nativeOwnerId)
                            val request = requireNotNull(PhotoExportRequest.decode(record))
                            assertEquals(opened.precision, request.precision)
                            assertEquals(RegularPrecisionFormat.HDR_FLOAT, request.precisionFormat)
                            assertEquals(opened.document, request.edits)
                            assertEquals(RegularHdrWhitePoint.TWO, request.hdrWhitePoint)
                            assertArrayEquals(firstSentinel, workspace.read(protected))
                            requireNotNull(ownedNative).writeBytes(alternate)
                        }
                        editor.waitText("Resume export")
                        val failed = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(PendingExportPhase.RETRY, failed.phase)
                        assertEquals(RegularHdrWhitePoint.TWO, PhotoExportRequest.decode(failed)?.hdrWhitePoint)
                        assertArrayEquals(firstSentinel, workspace.read(protected))
                        assertArrayEquals(alternate, workspace.read(opened.uri))
                        assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                    } finally {
                        requireNotNull(ownedNative).writeBytes(exact)
                    }
                }

                workspace.withEditor(compose) { editor ->
                    editor.waitText("Resume export")
                    val held = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(opened.ownerId, held.nativeOwnerId)
                    assertEquals(RegularHdrWhitePoint.TWO, PhotoExportRequest.decode(held)?.hdrWhitePoint)
                    editor.expectHdrSdrPngDestination()
                    compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                    editor.deliverPngExport(destination) {
                        assertArrayEquals(firstSentinel, workspace.read(protected))
                        assertArrayEquals(finalSentinel, workspace.read(destination))
                    }
                    editor.waitText("Saved 61 × 62 · Tone-mapped SDR · 16-bit PNG", substring = true)
                    val srgb16 = readOpaqueSrgbPixel(workspace.read(destination), 31, 26)
                    // Independent double precision Eq. 4 at exposed RGB (0.625, 0.53125, 0.4375),
                    // Gray D65 white=2. The known bracket sample quantization accounts for tolerance.
                    val expected = intArrayOf(46_412, 43_137, 39_505)
                    for (channel in 0..2) assertEquals(expected[channel].toDouble(), srgb16[channel].toDouble(), 4.0)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertArrayEquals(firstSentinel, workspace.read(protected))
                    assertArrayEquals(exact, workspace.read(opened.uri))
                    assertHdrHighlight(workspace.read(opened.uri))
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                }

                assertArrayEquals(referenceBytes, workspace.read(reference))
                assertArrayEquals(shortBytes, workspace.read(short))
            }
        } finally {
            ownedNative?.delete()
        }
    }

    @Test fun hdrPqPngExportsEncodedHighlightAndRetainsItsRequestAcrossColdRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val hdrRoot = File(context.filesDir, "regular-hdr-v1")
        val focusRoot = File(context.filesDir, "regular-focus-v1")
        check(hdrRoot.mkdirs() || hdrRoot.isDirectory)
        check(focusRoot.mkdirs() || focusRoot.isDirectory)
        val originals = Files.createTempDirectory(hdrRoot.toPath(), "hdr-pq-originals-").toFile()
        Closeable { check(originals.deleteRecursively()) }.use {
            val outputs = Files.createTempDirectory(focusRoot.toPath(), "hdr-pq-output-").toFile()
            Closeable { check(outputs.deleteRecursively()) }.use {
                fun document(folder: File, name: String, authority: String, bytes: ByteArray): Uri {
                    val file = File(folder, name).apply { check(createNewFile()) }
                    val uri = FileProvider.getUriForFile(context, context.packageName + authority, file)
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    return uri
                }
                val referenceBytes = bracket(0.0, 0, 0)
                val shortBytes = bracket(-1.0, 3, -2)
                val reference = document(originals, "reference.png", ".hdrmerge", referenceBytes)
                val short = document(originals, "short.png", ".hdrmerge", shortBytes)
                val sentinel = byteArrayOf(71, 88, 39, 41)
                val destination = document(outputs, "pq-export.png", ".focusstack", sentinel)
                val projectName = "Named HDR PQ fixture"
                var ownedNative: File? = null
                try {
                    RegularDngWorkspace(context).use { workspace ->
                        val journal = PendingExportJournal(workspace.storage.filesDir)
                        lateinit var opened: NativeRegularState
                        lateinit var exact: ByteArray
                        lateinit var retryRecipe: String
                        workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                            editor.chooseHdrBracket(listOf(reference, short))
                            editor.waitText("Exposure stops for photo 2")
                            compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
                                .performScrollTo().performTextReplacement("0")
                            compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
                                .performScrollTo().performTextReplacement("-1")
                            compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
                                .assertIsEnabled().performClick()
                            val state = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                            val name = requireNotNull(state.uri.lastPathSegment)
                            assertTrue(name.matches(Regex("[0-9a-f-]{36}\\.gzhdr")))
                            ownedNative = File(hdrRoot, name)
                            exact = workspace.read(state.uri)
                            assertHdrHighlight(exact)
                            editor.waitText("Scene-linear HDR · SDR preview")
                            editor.exposureValue("+0.00")
                            val exposure = compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                            compose.waitUntil(15_000) { exposure.isDisplayed() }
                            editor.setExposure(1f, "+1.00")
                            editor.awaitRegular { it.ownerId == state.ownerId && it.document.grade.exposure == 1f }
                            editor.saveProject(projectName)
                            val saved = editor.awaitRegular { it.ownerId == state.ownerId && it.savedRef != null &&
                                it.clean.grade.exposure == 1f }
                            editor.openProject(projectName)
                            opened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                                it.precision == saved.precision && it.document == saved.document }
                            compose.waitForIdle()
                            compose.onNodeWithText("Options").assertIsDisplayed().performClick()
                            compose.onNodeWithTag("workspace-command-export_hdr_pq_png").performScrollTo()
                                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                            editor.waitText("203 nits", substring = true)
                            editor.waitText("1000 nits", substring = true)
                            editor.waitText("preview remains SDR", substring = true)
                            compose.onNodeWithTag("regular-hdr-pq-export").assertIsDisplayed()
                                .assertIsEnabled().performTouchInput { click(center) }
                            val alias = opened.uri.buildUpon().encodedQuery("same-source=1").build()
                            assertNotEquals(opened.uri, alias)
                            assertArrayEquals(exact, workspace.read(alias))
                            editor.deliverPngExport(alias) {
                                val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                                val request = requireNotNull(PhotoExportRequest.decode(record))
                                assertTrue(request.hdrPqOutput)
                                assertNull(request.hdrWhitePoint)
                                assertEquals(opened.ownerId, record.nativeOwnerId)
                                assertEquals(opened.precision, request.precision)
                                assertEquals(opened.document, request.edits)
                                assertEquals(record.recipe, request.encode())
                            }
                            editor.waitText("Choose a destination outside the native HDR source vault.", substring = true)
                            val blocked = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                            assertEquals(PendingExportPhase.RETRY, blocked.phase)
                            retryRecipe = blocked.recipe
                            assertArrayEquals(exact, workspace.read(opened.uri))
                        }, afterRecreate = { editor ->
                            assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                            editor.waitText("Resume export")
                            compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                            editor.deliverPngExport(destination) {
                                val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                                assertEquals(retryRecipe, record.recipe)
                                assertTrue(requireNotNull(PhotoExportRequest.decode(record)).hdrPqOutput)
                                assertArrayEquals(sentinel, workspace.read(destination))
                            }
                            editor.waitText("Saved 61 × 62 · HDR PQ · 16-bit PNG", substring = true)
                            assertNull(journal.read(ExportWorkspace.PHOTO))
                            val exported = workspace.read(destination)
                            val actual = readHdrPqPixel(exported, 31, 26)
                            // Derived from D65 primaries and the PQ inverse EOTF at +1 EV.
                            val expected = intArrayOf(43_990, 43_370, 42_113)
                            for (channel in actual.indices) {
                                assertEquals(expected[channel].toDouble(), actual[channel].toDouble(), 3.0)
                            }
                            editor.openPrecisionPng(destination, scrollToCommand = true)
                            editor.waitText("HDR PNG cannot be opened in 16-bit mode.", substring = true)
                            assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                            editor.openOrdinary(destination, scrollToCommand = true)
                            editor.waitText("HDR PNG cannot be opened as a Regular photo.", substring = true)
                            assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                            assertArrayEquals(exported, workspace.read(destination))
                            assertArrayEquals(exact, workspace.read(opened.uri))
                            assertEquals(opened.savedRef, ProjectStore.loadNamed(workspace.storage, projectName)?.project)
                        })
                        assertArrayEquals(referenceBytes, workspace.read(reference))
                        assertArrayEquals(shortBytes, workspace.read(short))
                    }
                } finally {
                    ownedNative?.delete()
                }
            }
        }
    }

    @Test fun sizedHdrPqPngResamplesLinearLightAndKeepsStraightAlpha() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // 4 × 2 RGBA16 with opaque black, a 1000-nit red, hidden cyan and opaque reference white.
        val originalBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAYAAAAvOKEgAAAABGNJQ1AJEAABTSMj/gAAAB9JREFUeJxjYACD//8PlENoBoYD5SD2lOUgCOITUAAACCEaocB3+AMAAAAASUVORK5CYII="
        )
        val sentinel = byteArrayOf(17, 33, 65, 97)
        val credit = "HDR resize credit"
        RegularDngWorkspace(context).use { workspace ->
            val original = workspace.pngInDownloads("hdr-pq-resize-source", originalBytes)
            val output = workspace.pngInDownloads("hdr-pq-resize-proof", sentinel)
            val journal = PendingExportJournal(workspace.storage.filesDir)
            workspace.withEditor(compose) { editor ->
                editor.openHdrPq(original)
                val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16 }
                assertEquals(original, opened.uri)
                assertEquals(RegularPrecisionSource.Identity(sha(originalBytes), originalBytes.size.toLong(), 4, 2),
                    opened.precision)
                editor.waitText("HDR PQ source · SDR preview", substring = true)
                fun touch(tag: String, scroll: Boolean = false) {
                    val node = compose.onNodeWithTag(tag)
                    if (scroll) node.performScrollTo()
                    node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                touch("workspace-options")
                touch("workspace-command-export_hdr_pq_png", scroll = true)
                touch("regular-hdr-pq-resize")
                touch("regular-batch-size-PNG", scroll = true)
                touch("regular-native-size-custom")
                compose.onNodeWithTag("regular-native-custom-width").performScrollTo().performTextReplacement("8")
                compose.onNodeWithTag("regular-native-custom-height").performScrollTo().performTextReplacement("6")
                compose.onNodeWithText("Output: 8 × 6 pixels").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Add credit and copyright").performScrollTo().assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.onNodeWithTag("regular-native-size-credit").performScrollTo().performTextReplacement(credit)
                touch("regular-native-size-export")

                editor.deliverPngExport(output) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(record.recipe, request.encode())
                    assertEquals(opened.ownerId, record.nativeOwnerId)
                    assertEquals(opened.precision, request.precision)
                    assertEquals(RegularPrecisionFormat.REC2020_PQ_PNG16, request.precisionFormat)
                    assertTrue(request.sizedPrecision)
                    assertTrue(request.hdrPqOutput)
                    assertEquals(opened.document, request.edits)
                    assertEquals(ExportPixelSize(8, 6), request.settings.customSize)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertEquals(credit, request.nativeRights?.creditLine)
                    assertArrayEquals(sentinel, workspace.read(output))
                }
                editor.waitText("Saved 8 × 6 · HDR PQ · 16-bit PNG", substring = true)
                val bytes = workspace.read(output)
                fun pixel(x: Int, y: Int) = readHdrPqPixel(bytes, x, y, 8, 6, hasAlpha = true, credit = credit)
                fun match(x: Int, expected: IntArray) {
                    val actual = pixel(x, 2)
                    for (i in 0..2) assertTrue("RGB channel $i at column $x was ${actual[i]}",
                        actual[i] in (expected[i] - 1)..(expected[i] + 1))
                    assertEquals(expected[3], actual[3])
                }
                for (x in 0..7) {
                    assertArrayEquals(IntArray(4), pixel(x, 0))
                    assertArrayEquals(IntArray(4), pixel(x, 5))
                }
                // Independent ST 2084 reference with Float BT.2020 ↔ BT.709 round-trip rounding.
                // PQ encodes the very small matrix residual in the nominally black channels.
                match(1, intArrayOf(39_489, 9, 4, 65_535))
                match(2, intArrayOf(47_218, 17, 3, 65_535))
                match(3, intArrayOf(49_271, 20, 8, 49_151))
                match(4, intArrayOf(49_271, 20, 8, 16_384))
                match(5, intArrayOf(38_055, 38_055, 38_055, 16_384))
                match(6, intArrayOf(38_055, 38_055, 38_055, 49_151))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                assertArrayEquals(originalBytes, workspace.read(original))
            }
        }
    }

    @Test fun hdrSdrJpegKeepsTheNamedSourceAndFrozenToneMapThroughRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val inputWidth = 1024
        val inputHeight = 32
        val outputSize = ExportPixelSize(inputWidth, inputHeight)
        assertTrue(PrecisionPng16.supportsStandardDimensions(inputWidth, inputHeight))
        val codes = intArrayOf(32_768, 38_055, 38_055, 0)
        val coverage = intArrayOf(65_535, 65_535, 32_768, 0)
        val encoded = ByteArrayOutputStream()
        PrecisionPng16.writeRec2020Pq(inputWidth, inputHeight, encoded, hasAlpha = true, cancelCheck = {}) { _, row ->
            for (x in 0 until inputWidth) {
                val patch = x / (inputWidth / codes.size)
                val at = x * 4
                for (channel in 0..2) row[at + channel] = codes[patch].toShort()
                row[at + 3] = coverage[patch].toShort()
            }
        }
        val originalBytes = encoded.toByteArray()
        val originalId = RegularPrecisionSource.Identity(sha(originalBytes), originalBytes.size.toLong(), inputWidth, inputHeight)
        val sentinel = byteArrayOf(33, 83, 24, 63)
        val name = "Named HDR JPEG source"

        // PQ decoded relative to 203 nits, Reinhard at 2× white, then linear white
        // compositing and sRGB encoding. The third patch has half coverage.
        val expected = intArrayOf(159, 207, 233, 255)
        assertEquals(ExportPixelSize(96, 72), hdrSdrJpegSettings(96, 72).customSize)
        // Oversized delivery planning is separate from the supported imported PQ fixture.
        assertEquals(ExportPixelSize(2048, 64), hdrSdrJpegSettings(2304, 72).customSize)
        val square = requireNotNull(hdrSdrJpegSettings(4096, 4096).customSize)
        assertTrue(square.pixels <= 2_000_000L)

        val root = File(context.filesDir, "regular-focus-v1")
        check(root.mkdirs() || root.isDirectory)
        val directory = Files.createTempDirectory(root.toPath(), "hdr-jpeg-route-").toFile()
        Closeable { check(directory.deleteRecursively()) }.use {
            fun document(filename: String, bytes: ByteArray): Uri {
                val file = File(directory, filename).apply { writeBytes(bytes) }
                return FileProvider.getUriForFile(context, context.packageName + ".focusstack", file)
            }
            val original = document("source.png", originalBytes)
            val alias = escapedFileProviderAlias(context.contentResolver, original)
            val output = document("delivery.jpg", sentinel)
            RegularDngWorkspace(context).use { workspace ->
                val journal = PendingExportJournal(workspace.storage.filesDir)
                lateinit var opened: NativeRegularState
                lateinit var frozen: String
                lateinit var failedId: String

                fun pending() = requireNotNull(journal.read(ExportWorkspace.PHOTO)).also { record ->
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(record.recipe, request.encode())
                    assertEquals(opened.ownerId, record.nativeOwnerId)
                    assertEquals("image/jpeg", record.mime)
                    assertEquals("GZEditorPro_HDR_to_SDR.jpg", record.filename)
                    assertEquals(original, request.source)
                    assertEquals(originalId, request.precision)
                    assertEquals(RegularPrecisionFormat.REC2020_PQ_PNG16, request.precisionFormat)
                    assertEquals(opened.document, request.edits)
                    assertTrue(request.hdrSdrJpeg)
                    assertEquals(RegularHdrWhitePoint.TWO, request.hdrWhitePoint)
                    assertEquals(PrecisionTiff16.ColorSpace.SRGB, request.hdrSdrColorSpace)
                    assertEquals(ImageExportFormat.JPEG, request.settings.format)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.WHITE, request.settings.background)
                    assertEquals(95, request.settings.quality)
                    assertEquals(outputSize, request.settings.customSize)
                }

                workspace.withEditor(compose) { editor ->
                    editor.openHdrPq(original)
                    val first = editor.awaitRegular { it.uri == original && it.precision == originalId }
                    editor.waitText("HDR PQ source · SDR preview")
                    editor.exposureValue("+0.00")
                    editor.saveProject(name, scrollToCommand = true)
                    val named = requireNotNull(ProjectStore.loadNamed(workspace.storage, name))
                    val saved = editor.awaitRegular { it.ownerId == first.ownerId && it.savedRef == named.project }
                    editor.openProject(name, restoredPhoto = true)
                    opened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == named.project &&
                        it.uri == original && it.precision == originalId && it.document == saved.document }
                    editor.exposureValue("+0.00")

                    openToneDialog(editor)
                    val export = compose.onNodeWithTag("regular-hdr-sdr-export")
                    editor.waitText("SDR proof · 4× white")
                    val oldPngAction = requireNotNull(export.assertIsEnabled().fetchSemanticsNode()
                        .config[SemanticsActions.OnClick].action)
                    val jpeg = compose.onNodeWithText("JPEG", substring = false).performScrollTo()
                    jpeg.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    jpeg.assertIsSelected()
                    compose.runOnIdle { oldPngAction() }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    compose.onNodeWithText("sRGB JPEG · White background · 1024 × 32 pixels", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-hdr-sdr-white-2").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("JPEG proof · 2× white")
                    val proof = compose.onNodeWithTag("regular-hdr-sdr-proof").performScrollTo().assertIsDisplayed()
                        .captureToImage().toPixelMap()
                    val fit = min(proof.width / 512f, proof.height / 16f)
                    for ((index, sample) in expected.withIndex()) {
                        val x = (proof.width / 2f + (index - 1.5f) * 128 * fit).toInt()
                        val pixel = proof[x, proof.height / 2]
                        assertEquals(sample.toDouble(), pixel.red * 255.0, 2.0)
                        assertEquals(sample.toDouble(), pixel.green * 255.0, 2.0)
                        assertEquals(sample.toDouble(), pixel.blue * 255.0, 2.0)
                    }
                    editor.expectHdrSdrJpegDestination()
                    export.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.deliverExport(alias) {
                        val record = pending()
                        assertEquals(PendingExportPhase.PICKING, record.phase)
                        val image = requireNotNull(PendingImageRecipe.decode(record.recipe))
                        val oversized = image.copy(settings = image.settings.copy(customSize = ExportPixelSize(2049, 64)))
                        assertNull(PhotoExportRequest.decode(record.copy(recipe = oversized.encode())))
                        assertArrayEquals(originalBytes, workspace.read(original))
                        assertArrayEquals(sentinel, workspace.read(output))
                    }
                    editor.waitText("Resume export")
                    val refused = pending()
                    assertEquals(PendingExportPhase.RETRY, refused.phase)
                    frozen = refused.recipe
                    failedId = refused.id
                    assertArrayEquals(originalBytes, workspace.read(original))
                    assertArrayEquals(sentinel, workspace.read(output))
                }

                workspace.withEditor(compose) { editor ->
                    editor.waitText("Resume export")
                    assertEquals(frozen, pending().recipe)
                    editor.expectHdrSdrJpegDestination()
                    compose.onNodeWithText("Retry export", substring = false)
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.deliverExport(output) {
                        val retry = pending()
                        assertNotEquals(failedId, retry.id)
                        assertEquals(frozen, retry.recipe)
                        assertArrayEquals(sentinel, workspace.read(output))
                    }
                    editor.waitText("Saved 1024 × 32 · Tone-mapped SDR · JPEG · sRGB", substring = true)
                    val delivered = workspace.read(output)
                    assertArrayEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte()), delivered.copyOfRange(0, 2))
                    val info = BitmapFactory.Options()
                    val decoded = requireNotNull(BitmapFactory.decodeByteArray(delivered, 0, delivered.size, info))
                    try {
                        assertEquals("image/jpeg", info.outMimeType)
                        assertEquals(outputSize.width, decoded.width)
                        assertEquals(outputSize.height, decoded.height)
                        val patchWidth = outputSize.width / expected.size
                        for ((index, sample) in expected.withIndex()) {
                            val pixel = decoded.getPixel(index * patchWidth + patchWidth / 2, outputSize.height / 2)
                            assertEquals(255, AndroidColor.alpha(pixel))
                            assertEquals(sample.toDouble(), AndroidColor.red(pixel).toDouble(), 2.0)
                            assertEquals(sample.toDouble(), AndroidColor.green(pixel).toDouble(), 2.0)
                            assertEquals(sample.toDouble(), AndroidColor.blue(pixel).toDouble(), 2.0)
                        }
                    } finally {
                        decoded.recycle()
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertArrayEquals(originalBytes, workspace.read(original))
                    val active = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == opened.savedRef }
                    assertEquals(opened.document, active.document)
                    assertEquals(opened.history, active.history)
                    assertEquals(originalId, active.precision)
                    assertEquals(opened.savedRef, ProjectStore.loadNamed(workspace.storage, name)?.project)
                }
            }
        }
    }

    @Test fun rec2020PqPngImportsEditsReopensAndExportsWithoutChangingTheOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "regular-focus-v1")
        check(root.mkdirs() || root.isDirectory)
        val originals = Files.createTempDirectory(root.toPath(), "pq-import-route-").toFile()
        Closeable { check(originals.deleteRecursively()) }.use {
            fun document(name: String, bytes: ByteArray): Uri {
                val local = File(originals, name).apply { check(createNewFile()) }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".focusstack", local)
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                return uri
            }
            // Independently assembled RGB16 PNG scanlines contain black, code-32768 neutral,
            // a Rec.2020 red at code 38055, and a code-49271 neutral highlight.
            val originalBytes = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEAABTSMj/gAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
            )
            val hlgBytes = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEgABTqf3kAAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
            )
            val original = document("source.png", originalBytes)
            val alias = escapedFileProviderAlias(context.contentResolver, original)
            val hlg = document("unsupported-hlg.png", hlgBytes)
            val sentinel = byteArrayOf(17, 33, 65, 97)
            val output = document("delivery.png", sentinel)
            val name = "Named imported HDR PQ"
            RegularDngWorkspace(context).use { workspace ->
                val journal = PendingExportJournal(workspace.storage.filesDir)
                lateinit var saved: NativeRegularState
                val identity = RegularPrecisionSource.Identity(
                    sha(originalBytes), originalBytes.size.toLong(), 4, 2
                )
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.openHdrPq(original)
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16 }
                    assertEquals(identity, opened.precision)
                    assertEquals(original, opened.uri)
                    editor.waitText("HDR PQ source · SDR preview")
                    editor.openHdrPq(hlg)
                    editor.waitText("Expected one full-range Rec.2020 PQ RGB color declaration", substring = true)
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                    editor.exposureValue("+0.00")
                    val exposure = compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    compose.waitUntil(15_000) { exposure.isDisplayed() }
                    editor.setExposure(1f, "+1.00")
                    editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == 1f }
                    editor.saveProject(name, scrollToCommand = true)
                    saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null &&
                        it.clean.grade.exposure == 1f }
                }, afterRecreate = { editor ->
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                    editor.openProject(name, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                    assertEquals(saved.document, reopened.document)
                    assertEquals(saved.history, reopened.history)
                    assertEquals(identity, reopened.precision)
                    assertEquals(RegularPrecisionFormat.REC2020_PQ_PNG16, reopened.precisionFormat)
                    assertEquals(original, reopened.uri)
                    editor.waitText("HDR PQ source · SDR preview")
                    compose.onNodeWithTag("workspace-options").assertIsDisplayed().performTouchInput { click(center) }
                    compose.onNodeWithTag("workspace-command-export_hdr_pq_png").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("at linear-light 1 after exposure", substring = true)
                    compose.onNodeWithTag("regular-hdr-pq-export").assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    assertArrayEquals(originalBytes, workspace.read(alias))
                    editor.deliverPngExport(alias) {
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val request = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(record.recipe, request.encode())
                        assertEquals(reopened.ownerId, record.nativeOwnerId)
                        assertEquals(RegularPrecisionFormat.REC2020_PQ_PNG16, request.precisionFormat)
                        assertTrue(request.hdrPqOutput)
                        assertEquals(identity, request.precision)
                        assertEquals(reopened.document, request.edits)
                    }
                    editor.waitText("Export destination cannot overwrite the original.", substring = true)
                    assertArrayEquals(originalBytes, workspace.read(original))
                    assertArrayEquals(originalBytes, workspace.read(alias))
                    val rejected = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.RETRY, rejected.phase)
                    compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                    editor.deliverPngExport(output) {
                        assertEquals(rejected.recipe, requireNotNull(journal.read(ExportWorkspace.PHOTO)).recipe)
                        assertArrayEquals(sentinel, workspace.read(output))
                    }
                    editor.waitText("Saved 4 × 2 · HDR PQ · 16-bit PNG", substring = true)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    val exported = workspace.read(output)
                    // BT.2100 inverse EOTF at twice the source nits, with the declared 1,000-nit
                    // delivery cap. The red witness preserves negative working RGB excursions.
                    val expectedPixels = arrayOf(intArrayOf(37_403, 37_403, 37_403), intArrayOf(42_871, 0, 0),
                        intArrayOf(49_271, 49_271, 49_271))
                    expectedPixels.forEachIndexed { x, expected ->
                        val actual = readHdrPqPixel(exported, x + 1, 1, width = 4, height = 2)
                        for (channel in actual.indices) {
                            assertEquals(expected[channel].toDouble(), actual[channel].toDouble(), 1.0)
                        }
                    }
                    assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                    assertEquals(reopened.savedRef, ProjectStore.loadNamed(workspace.storage, name)?.project)
                })
                assertArrayEquals(originalBytes, workspace.read(original))
                assertArrayEquals(hlgBytes, workspace.read(hlg))
            }
        }
    }

    @Test fun pqStaticMetadataOpensEditsAndReopensForToneMappedSrgbDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Rec.2020 PQ RGBA16 with a 1,000-nit P3 mastering display and 250-nit MaxCLL.
        // The mDCV chunk precedes cICP and the cLLI chunk follows it.
        val originalBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAMAAAACEAYAAADN5LpZAAAAGG1EQ1aE0D6AM8KGxB1MC7g9E0BCAJiWgAAAADLyzFvwAAAABGNJ" +
            "Q1AJEAABTSMj/gAAAAhjTExJACYloAAPQkA6GI1SAAAAPUlEQVR4AQEyAM3/AIP4SV010lpNg/hJXTXSAACUp5SnlKf//wCD+Eld" +
            "NdJaTYP4SV010gAAlKeUp5Sn//9gCBlNonwFBQAAAABJRU5ErkJggg=="
        )
        val format = RegularPrecisionFormat.REC2020_PQ_PNG16
        val identity = RegularPrecisionSource.Identity(sha(originalBytes), originalBytes.size.toLong(), 3, 2)
        val project = "HDR mastering metadata"
        RegularDngWorkspace(context).use { workspace ->
            val original = workspace.png("pq-static-metadata", originalBytes)
            val sentinel = byteArrayOf(19, 29, 39, 49)
            val output = workspace.png("pq-static-metadata-sdr", sentinel)
            val journal = PendingExportJournal(workspace.storage.filesDir)
            lateinit var saved: NativeRegularState
            workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openHdrPq(original)
                val opened = editor.awaitRegular { it.precisionFormat == format }
                assertEquals(identity, opened.precision)
                assertEquals(original, opened.uri)
                editor.waitText("HDR PQ source · SDR preview")
                editor.setExposure(1f, "+1.00")
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == 1f }
                editor.saveProject(project, scrollToCommand = true)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null &&
                    it.clean.grade.exposure == 1f }
            }, afterRecreate = { editor ->
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                assertEquals(project, requireNotNull(saved.savedRef).name)
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(saved.document, reopened.document)
                assertEquals(saved.history, reopened.history)
                assertEquals(format, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                assertEquals(original, reopened.uri)
                editor.waitText("HDR PQ source · SDR preview")

                openToneDialog(editor)
                editor.waitText("SDR proof · 4× white")
                editor.expectHdrSdrPngDestination()
                compose.onNodeWithTag("regular-hdr-sdr-export").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                editor.deliverPngExport(output) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(record.recipe, request.encode())
                    assertEquals(original, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(format, request.precisionFormat)
                    assertEquals(reopened.document, request.edits)
                    assertEquals(RegularHdrWhitePoint.FOUR, request.hdrWhitePoint)
                    assertEquals(PrecisionTiff16.ColorSpace.SRGB, request.hdrSdrColorSpace)
                    assertArrayEquals(sentinel, workspace.read(output))
                }
                editor.waitText("Saved 3 × 2 · Tone-mapped SDR · 16-bit PNG", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val samples = independentlyReadProfilePng16(workspace.read(output))
                // Independent BT.2100 EOTF, D65 Rec.2020-to-sRGB transform and 4× white curve at +1 EV.
                val rgb = listOf(intArrayOf(65_535, 20_070, 20_339), intArrayOf(65_535, 20_070, 20_339),
                    intArrayOf(57_724, 57_724, 57_724))
                val alpha = intArrayOf(23_117, 0, 65_535)
                repeat(2) { y ->
                    for (x in rgb.indices) {
                        val offset = y * 12 + x * 4
                        for (channel in 0..2) {
                            assertEquals(rgb[x][channel].toDouble(), samples[offset + channel].toDouble(), 1.0)
                        }
                        assertEquals(alpha[x], samples[offset + 3])
                    }
                }
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(originalBytes, workspace.read(original))
        }
    }

    @Test fun toneMappedDisplayP3PngRetainsStraightAlphaAndColdRetryFromTheNamedHdrSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = File(context.filesDir, "regular-focus-v1")
        check(provider.mkdirs() || provider.isDirectory)
        val directory = Files.createTempDirectory(provider.toPath(), "pq-sdr-p3-").toFile()
        Closeable { check(directory.deleteRecursively()) }.use {
            fun document(name: String, bytes: ByteArray): Uri {
                val file = File(directory, name).apply { check(createNewFile()) }
                val uri = FileProvider.getUriForFile(context, context.packageName + ".focusstack", file)
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                return uri
            }

            // Independently packed Rec.2020 PQ RGBA16. Two identical warm pixels have
            // distinct coverage, including zero, followed by an opaque neutral patch.
            val originalBytes = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAMAAAACEAYAAADN5LpZAAAABGNJQ1AJEAABTSMj/gAAAD1JREFUeAEBMgDN/wCD+EldNdJaTYP4" +
                    "SV010gAAlKeUp5Sn//8Ag/hJXTXSWk2D+EldNdIAAJSnlKeUp///YAgZTaJ8BQUAAAAASUVORK5CYII="
            )
            val original = document("original-pq.png", originalBytes)
            val alias = escapedFileProviderAlias(context.contentResolver, original)
            val sentinel = byteArrayOf(8, 18, 28, 38)
            val changedDestination = document("sdr-p3-source-changed.png", sentinel)
            val destination = document("sdr-p3.png", sentinel)
            val originalFile = File(directory, "original-pq.png")
            val originalStat = Os.stat(originalFile.path)
            val replacement = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAMAAAACEAYAAADN5LpZAAAABGNJQ1AJEAABTSMj/gAAAD1JREFUeAEBMgDN/wCD+UldNdJaTYP4" +
                    "SV010gAAlKeUp5Sn//8Ag/lJXTXSWk2D+EldNdIAAJSnlKeUp///YE8ZTz7nGCAAAAAASUVORK5CYII="
            )
            assertEquals(originalBytes.size, replacement.size)
            assertFalse(originalBytes.contentEquals(replacement))
            val mutatingProvider = HdrWriterOpenFixture(
                mapOf(original to originalFile, changedDestination to File(directory, "sdr-p3-source-changed.png"),
                    destination to File(directory, "sdr-p3.png")),
                changedDestination,
                substituteOriginal = { originalFile.writeBytes(replacement) }
            )
            val project = "HDR PQ for Display P3 SDR"
            val identity = RegularPrecisionSource.Identity(sha(originalBytes), originalBytes.size.toLong(), 3, 2)
            RegularDngWorkspace(context).use { workspace ->
                val journal = PendingExportJournal(workspace.storage.filesDir)
                lateinit var saved: NativeRegularState
                lateinit var frozen: String
                val projectionLabel = "SDR proof · 4× white · sRGB projection of Display P3"
                val warningLabel = "$projectionLabel · gamut warning on"
                val warning = compose.onNodeWithTag("regular-hdr-sdr-gamut-warning")
                val proofSource = RegularHdrPqSource.open(originalBytes.inputStream(), identity) {}
                fun proofPixels(
                    markOutsideSrgb: Boolean, range: RegularProofWarningRange = RegularProofWarningRange.BOTH,
                    exposure: Float = 0f
                ) = proofSource.toneMappedSdrProxy(
                    512, EditDocument(grade = Grade(exposure = exposure)), RegularHdrWhitePoint.FOUR,
                    workspace.storage.cacheDir, PrecisionTiff16.ColorSpace.DISPLAY_P3, markOutsideSrgb, range
                ).straightArgb
                // Independent PQ EOTF, P3 tone map and P3-to-sRGB projection give
                // (.73966, -.01645, .00168) for the warm patch. Its alpha rounds to 90.
                val unmarked = intArrayOf(0x5adf0006, 0x00df0006, 0xffc1c1c1.toInt())
                val warned = intArrayOf(0x5aff00cc, unmarked[1], unmarked[2])
                assertArrayEquals(unmarked + unmarked, proofPixels(markOutsideSrgb = false))
                assertArrayEquals(warned + warned, proofPixels(markOutsideSrgb = true))
                val below = RegularProofWarningRange.BELOW_BLACK
                val above = RegularProofWarningRange.ABOVE_WHITE
                assertArrayEquals(warned + warned, proofPixels(true, below))
                assertArrayEquals(unmarked + unmarked, proofPixels(true, above))

                // At +2 EV the warm patch projects to (1.16951, .21473, .23763).
                // Its transparent twin stays unmarked and the neutral patch stays in range.
                val raised = intArrayOf(0x5aff8086, 0x00ff8086, 0xffffffff.toInt())
                val raisedWarned = intArrayOf(0x5aff00cc, raised[1], raised[2])
                assertArrayEquals(raised + raised, proofPixels(true, below, exposure = 2f))
                assertArrayEquals(raisedWarned + raisedWarned, proofPixels(true, above, exposure = 2f))

                fun assertPending(owner: NativeRegularState) =
                    requireNotNull(journal.read(ExportWorkspace.PHOTO)).also { record ->
                        val request = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(record.recipe, request.encode())
                        assertTrue(record.recipe.contains("pq-png16-to-reinhard-sdr-display-p3-png16-v1"))
                        assertEquals(owner.ownerId, record.nativeOwnerId)
                        assertEquals(identity, request.precision)
                        assertEquals(original, request.source)
                        assertEquals(RegularPrecisionFormat.REC2020_PQ_PNG16, request.precisionFormat)
                        assertEquals(owner.document, request.edits)
                        assertEquals(RegularHdrWhitePoint.FOUR, request.hdrWhitePoint)
                        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, request.hdrSdrColorSpace)
                    }

                workspace.withEditor(compose) { editor ->
                    editor.openHdrPq(original)
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16 }
                    assertEquals(identity, opened.precision)
                    assertEquals(original, opened.uri)
                    editor.waitText("HDR PQ source · SDR preview")
                    editor.saveProject(project, scrollToCommand = true)
                    saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null }

                    openToneDialog(editor)
                    editor.waitText("SDR proof · 4× white")
                    warning.assertDoesNotExist()
                    val export = compose.onNodeWithTag("regular-hdr-sdr-export").assertIsEnabled()
                    val staleSrgbExport = requireNotNull(export.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    val p3 = compose.onNodeWithTag("regular-hdr-sdr-profile-displayP3").performScrollTo().assertIsDisplayed()
                    val selectP3 = requireNotNull(p3.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    compose.runOnIdle {
                        selectP3()
                        staleSrgbExport()
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    editor.waitText(projectionLabel)
                    p3.assertIsSelected()
                    val unmarkedSwatches = hdrProofSwatches()
                    fun selectWarning(current: String, next: String) {
                        compose.onNodeWithText("Warnings · $current", substring = false).performScrollTo()
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        compose.onNodeWithText(current, substring = false).assertIsSelected()
                        compose.onNodeWithText(next, substring = false).assertIsDisplayed().assertIsEnabled()
                            .performTouchInput { click(center) }
                        editor.waitText("$projectionLabel · $next")
                    }
                    fun assertSwatchesMatch(expected: List<Color>) {
                        for ((x, swatch) in hdrProofSwatches().withIndex()) {
                            assertEquals(expected[x].red, swatch.red, .02f)
                            assertEquals(expected[x].green, swatch.green, .02f)
                            assertEquals(expected[x].blue, swatch.blue, .02f)
                        }
                    }
                    val staleUnmarkedExport = requireNotNull(
                        export.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action
                    )
                    warning.performScrollTo().assertIsDisplayed().assertIsNotSelected().assertIsEnabled()
                        .performTouchInput { click(center) }
                    editor.waitText(warningLabel)
                    warning.assertIsSelected()
                    compose.runOnIdle { staleUnmarkedExport() }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    val markedSwatches = hdrProofSwatches()
                    assertTrue(markedSwatches[0].blue > unmarkedSwatches[0].blue + .20f)
                    assertEquals(unmarkedSwatches[0].green, markedSwatches[0].green, .02f)
                    for (x in 1..2) {
                        assertEquals(unmarkedSwatches[x].red, markedSwatches[x].red, .02f)
                        assertEquals(unmarkedSwatches[x].green, markedSwatches[x].green, .02f)
                        assertEquals(unmarkedSwatches[x].blue, markedSwatches[x].blue, .02f)
                    }
                    val staleBothExport = requireNotNull(
                        export.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action
                    )
                    selectWarning("Both limits", "Above sRGB white")
                    assertSwatchesMatch(unmarkedSwatches)
                    compose.runOnIdle { staleBothExport() }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    selectWarning("Above sRGB white", "Below sRGB black")
                    assertSwatchesMatch(markedSwatches)
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })

                    val dismissedP3Export = requireNotNull(
                        export.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action
                    )
                    val cancel = requireNotNull(compose.onNodeWithText("Cancel", substring = false)
                        .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    compose.runOnIdle {
                        cancel()
                        dismissedP3Export()
                    }
                    compose.onNodeWithTag("regular-hdr-sdr-proof").assertDoesNotExist()
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertArrayEquals(originalBytes, workspace.read(original))
                    assertArrayEquals(sentinel, workspace.read(destination))
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })

                    openToneDialog(editor)
                    p3.performScrollTo().assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText(projectionLabel)
                    p3.assertIsSelected()
                    warning.performScrollTo().assertIsNotSelected().assertIsEnabled()
                        .performTouchInput { click(center) }
                    editor.waitText(warningLabel)
                    selectWarning("Both limits", "Below sRGB black")
                    editor.expectHdrSdrPngDestination()
                    export.assertIsEnabled().performTouchInput { click(center) }
                    assertNotEquals(original, alias)
                    assertArrayEquals(originalBytes, workspace.read(alias))
                    editor.deliverPngExport(alias) {
                        frozen = assertPending(saved).recipe
                    }
                    editor.waitText("Export destination cannot overwrite the original.", substring = true)
                    assertEquals(PendingExportPhase.RETRY, assertPending(saved).phase)
                    assertArrayEquals(originalBytes, workspace.read(original))
                    assertArrayEquals(sentinel, workspace.read(destination))
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                }

                withHdrWriterFixture(workspace, mutatingProvider.resolver) { editor ->
                    editor.waitText("Resume export")
                    assertEquals(frozen, assertPending(saved).recipe)
                    try {
                        editor.expectHdrSdrPngDestination()
                        compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                        editor.deliverPngExport(changedDestination) {
                            assertEquals(frozen, assertPending(saved).recipe)
                            assertArrayEquals(originalBytes, originalFile.readBytes())
                            assertFalse(mutatingProvider.mutated.get())
                        }
                        editor.waitText("The HDR original changed while preparing export.", substring = true)
                        assertTrue(mutatingProvider.mutated.get())
                        val blocked = assertPending(saved)
                        assertEquals(PendingExportPhase.RETRY, blocked.phase)
                        assertEquals(changedDestination.toString(), blocked.destination)
                        assertEquals(frozen, blocked.recipe)
                        assertArrayEquals(replacement, originalFile.readBytes())
                        val changedStat = Os.stat(originalFile.path)
                        assertEquals(originalStat.st_dev, changedStat.st_dev)
                        assertEquals(originalStat.st_ino, changedStat.st_ino)
                        assertEquals(originalStat.st_size, changedStat.st_size)
                        assertArrayEquals(sentinel, workspace.read(changedDestination))
                        assertArrayEquals(sentinel, workspace.read(destination))
                    } finally {
                        originalFile.writeBytes(originalBytes)
                    }

                    editor.expectHdrSdrPngDestination()
                    compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                    editor.deliverPngExport(destination) {
                        assertEquals(frozen, assertPending(saved).recipe)
                        assertArrayEquals(sentinel, workspace.read(destination))
                    }
                    editor.waitText("Saved 3 × 2 · Tone-mapped SDR · 16-bit PNG · Display P3", substring = true)
                    assertNull(journal.read(ExportWorkspace.PHOTO))

                    val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
                    assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha(profile))
                    val samples = independentlyReadProfilePng16(workspace.read(destination), profile)
                    // PQ EOTF, Rec.2020-to-P3 matrix, P3 D65 Y and Reinhard gain at 4× white.
                    val rgb = listOf(intArrayOf(52_489, 5_948, 7_707), intArrayOf(52_489, 5_948, 7_707),
                        intArrayOf(49_516, 49_516, 49_516))
                    val alpha = intArrayOf(23_117, 0, 65_535)
                    repeat(2) { y ->
                        for (x in rgb.indices) {
                            val offset = y * 12 + x * 4
                            for (channel in 0..2) {
                                assertEquals(rgb[x][channel].toDouble(), samples[offset + channel].toDouble(), 1.0)
                            }
                            assertEquals(alpha[x], samples[offset + 3])
                        }
                    }
                    assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                    editor.openProject(project, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                    assertEquals(identity, reopened.precision)
                    assertEquals(original, reopened.uri)
                    assertEquals(saved.document, reopened.document)
                    assertEquals(saved.history, reopened.history)
                }
                assertArrayEquals(originalBytes, workspace.read(original))
                assertArrayEquals(originalBytes, workspace.read(alias))
            }
        }
    }

    @Test fun toneMappedTiffUsesSelectedProfileAndRecoversTheFrozenOriginal() =
        verifyToneMappedTiffDelivery(resized = false)

    @Test fun resizedToneMappedTiffFreezesCustomSizeAndKeepsStraightAlpha() =
        verifyToneMappedTiffDelivery(resized = true)

    private fun verifyToneMappedTiffDelivery(resized: Boolean) {
        val width = if (resized) 6 else 3
        val height = if (resized) 6 else 2
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAMAAAACEAYAAADN5LpZAAAABGNJQ1AJEAABTSMj/gAAAD1JREFUeAEBMgDN/wCD+EldNdJaTYP4" +
                "SV010gAAlKeUp5Sn//8Ag/hJXTXSWk2D+EldNdIAAJSnlKeUp///YAgZTaJ8BQUAAAAASUVORK5CYII="
        )
        val identity = RegularPrecisionSource.Identity(sha(originalBytes), originalBytes.size.toLong(), 3, 2)
        val sentinel = byteArrayOf(8, 18, 28, 38)
        val name = "HDR to P3 TIFF"
        RegularDngWorkspace(context).use { workspace ->
            val original = workspace.pngInDownloads("hdr-tiff-original", originalBytes)
            val output = workspace.tiff("hdr-tiff-output", sentinel)
            val journal = PendingExportJournal(workspace.storage.filesDir)
            lateinit var saved: NativeRegularState
            lateinit var frozen: String
            fun pending() = requireNotNull(journal.read(ExportWorkspace.PHOTO)).also { record ->
                val request = requireNotNull(PhotoExportRequest.decode(record))
                assertEquals("image/tiff", record.mime)
                assertEquals(record.recipe, request.encode())
                assertEquals(saved.ownerId, record.nativeOwnerId)
                assertEquals(original, request.source)
                assertEquals(identity, request.precision)
                assertEquals(saved.document, request.edits)
                assertEquals(RegularHdrWhitePoint.FOUR, request.hdrWhitePoint)
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, request.tiffColorSpace)
                assertEquals(resized, request.sizedPrecision)
                assertEquals(if (resized) ExportPixelSize(width, height) else null, request.settings.customSize)
                if (resized) {
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertEquals("HDR proof credit", request.nativeRights?.creditLine)
                }
            }
            workspace.withEditor(compose) { editor ->
                editor.openHdrPq(original)
                val opened = editor.awaitRegular { it.precision == identity }
                editor.saveProject(name, scrollToCommand = true)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef?.name == name }
                openToneDialog(editor)
                val export = compose.onNodeWithTag("regular-hdr-sdr-export")
                val p3 = compose.onNodeWithTag("regular-hdr-sdr-profile-displayP3").performScrollTo()
                p3.assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("SDR proof · 4× white · sRGB projection of Display P3")
                val stalePng = requireNotNull(export.assertIsEnabled().fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                val tiff = compose.onNodeWithText("TIFF", substring = false)
                if (!tiff.isDisplayed()) tiff.performScrollTo()
                tiff.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                tiff.assertIsSelected()
                compose.runOnIdle { stalePng() }
                assertNull(journal.read(ExportWorkspace.PHOTO))
                compose.onNodeWithText("Export 16-bit TIFF", substring = false).assertIsDisplayed()
                if (resized) {
                    compose.onNodeWithTag("regular-hdr-sdr-resize").performScrollTo()
                        .assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithTag("regular-batch-size-TIFF").assertIsDisplayed().performTouchInput { click(center) }
                    compose.onNodeWithTag("regular-native-size-custom").assertIsDisplayed().performTouchInput { click(center) }
                    val widthInput = compose.onNodeWithTag("regular-native-custom-width")
                    val heightInput = compose.onNodeWithTag("regular-native-custom-height")
                    widthInput.performScrollTo().performTextReplacement(width.toString())
                    heightInput.performScrollTo().performTextReplacement("5")
                    val choose = compose.onNodeWithTag("regular-native-size-export")
                    val retired = requireNotNull(choose.assertIsEnabled().fetchSemanticsNode()
                        .config[SemanticsActions.OnClick].action)
                    heightInput.performTextReplacement(height.toString())
                    compose.runOnIdle { retired() }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    compose.onNodeWithText("Output: $width × $height pixels").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Add credit and copyright", substring = false).performScrollTo()
                        .assertIsEnabled().performTouchInput { click(center) }
                    compose.onNodeWithTag("regular-native-size-credit").performScrollTo()
                        .performTextReplacement("HDR proof credit")
                    editor.expectHdrSdrTiffDestination()
                    choose.assertIsEnabled().performTouchInput { click(center) }
                } else {
                    editor.expectHdrSdrTiffDestination()
                    export.assertIsEnabled().performTouchInput { click(center) }
                }
                editor.deliverPngExport(original) { frozen = pending().recipe }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                assertEquals(PendingExportPhase.RETRY, pending().phase)
                assertArrayEquals(originalBytes, workspace.read(original))
                assertArrayEquals(sentinel, workspace.read(output))
            }
            workspace.withEditor(compose) { editor ->
                editor.waitText("Resume export")
                assertEquals(frozen, pending().recipe)
                editor.expectHdrSdrTiffDestination()
                compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                editor.deliverPngExport(output) {
                    assertEquals(frozen, pending().recipe)
                    assertArrayEquals(sentinel, workspace.read(output))
                }
                editor.waitText("Saved $width × $height · Tone-mapped SDR · 16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val bytes = workspace.read(output)
                val tiff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(0x4949, tiff.getShort(0).toInt())
                assertEquals(42, tiff.getShort(2).toInt())
                val directory = tiff.getInt(4)
                val tags = (0 until tiff.getShort(directory).toInt()).associate { index ->
                    val offset = directory + 2 + index * 12
                    (tiff.getShort(offset).toInt() and 65_535) to offset
                }
                fun value(tag: Int) = tiff.getInt(tags.getValue(tag) + 8)
                assertEquals(width, value(256))
                assertEquals(height, value(257))
                assertEquals(2, value(338))
                val profileStart = value(34_675)
                val profileLength = tiff.getInt(tags.getValue(34_675) + 4)
                assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436",
                    sha(bytes.copyOfRange(profileStart, profileStart + profileLength)))
                val strip = value(273)
                val rowSamples = width * 4
                assertEquals(rowSamples * height * 2, value(279))
                if (resized) {
                    val xmp = value(700)
                    val xmpLength = tiff.getInt(tags.getValue(700) + 4)
                    assertTrue(bytes.copyOfRange(xmp, xmp + xmpLength).decodeToString().contains("HDR proof credit"))
                }
                // Known PQ input, independently calculated P3 D65 conversion and Reinhard tone-map.
                val originalRow = intArrayOf(52_489, 5_948, 7_707, 23_117, 52_489, 5_948, 7_707, 0,
                    49_516, 49_516, 49_516, 65_535)
                // A 2x Fit keeps four image rows, one transparent row on each edge, and interpolates alpha.
                val expectedRow = if (resized) intArrayOf(
                    52_489, 5_948, 7_707, 23_117, 52_489, 5_948, 7_707, 17_338, 52_489, 5_948, 7_707, 5_779,
                    49_516, 49_516, 49_516, 16_384, 49_516, 49_516, 49_516, 49_151, 49_516, 49_516, 49_516, 65_535
                ) else originalRow
                for (sample in 0 until rowSamples * height) {
                    val actual = tiff.getShort(strip + sample * 2).toInt() and 65_535
                    val row = sample / rowSamples
                    val expected = if (resized && (row == 0 || row == height - 1)) 0 else expectedRow[sample % rowSamples]
                    if (sample % 4 == 3) assertEquals(expected, actual)
                    else assertEquals(expected.toDouble(), actual.toDouble(), 1.0)
                }
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(saved.document, reopened.document)
                assertEquals(identity, reopened.precision)
                assertEquals(original, reopened.uri)
                assertArrayEquals(originalBytes, workspace.read(original))
            }
        }
    }

    private fun withHdrWriterFixture(
        workspace: RegularDngWorkspace, resolver: ContentResolver, run: (RegularDngEditor) -> Unit
    ) {
        val pickers = RegularDngPickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = workspace.storage.filesDir
                    override fun getCacheDir() = workspace.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        workspace.storage.getSharedPreferences(name, mode)
                    override fun getContentResolver() = resolver
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides pickers) {
                        MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen(recoverStandaloneRegular = true) }
                    }
                }
            }
            run(RegularDngEditor(compose, pickers, workspace.store))
        }
    }

    private class HdrWriterOpenFixture(
        private val files: Map<Uri, File>, private val mutationDestination: Uri, private val substituteOriginal: () -> Unit
    ) : ContentProvider() {
        val resolver: ContentResolver = ContentResolver.wrap(this)
        val mutated = AtomicBoolean()

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = files[uri] ?: throw FileNotFoundException("Unknown HDR export fixture URI")
            val access = when (mode) {
                "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                "rw" -> ParcelFileDescriptor.MODE_READ_WRITE
                else -> throw FileNotFoundException("Unexpected HDR export fixture mode $mode")
            }
            if (uri == mutationDestination && mode == "rw") {
                // The staged renderer has finished when it requests this nontruncating writer.
                substituteOriginal()
                check(mutated.compareAndSet(false, true))
            }
            return ParcelFileDescriptor.open(file, access)
        }

        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException()
    }

    private fun readHdrPqPixel(
        bytes: ByteArray, x: Int, y: Int, width: Int = 61, height: Int = 62,
        hasAlpha: Boolean = false, credit: String? = null
    ): IntArray {
        val channels = if (hasAlpha) 4 else 3
        val image = ByteArrayOutputStream()
        val names = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..bytes.size)
                val type = ByteArray(4).also(png::readFully)
                val payload = ByteArray(size).also(png::readFully)
                val checksum = CRC32().apply { update(type); update(payload) }
                assertEquals(checksum.value.toInt(), png.readInt())
                val name = type.toString(Charsets.US_ASCII)
                names += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        val colorType: Byte = if (hasAlpha) 6 else 2
                        assertArrayEquals(byteArrayOf(16, colorType, 0, 0, 0), it.readBytes())
                    }
                    "cICP" -> assertArrayEquals(byteArrayOf(9, 16, 0, 1), payload)
                    "iTXt" -> assertTrue(payload.decodeToString().contains(requireNotNull(credit)))
                    "IDAT" -> image.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected HDR PNG chunk $name")
                }
            }
        }
        assertEquals(1, names.count { it == "cICP" })
        val chunks = listOf("IHDR", "cICP") + listOfNotNull("iTXt".takeIf { credit != null }) + listOf("IDAT", "IEND")
        assertEquals(chunks, names.distinct())
        val stride = 1 + width * channels * 2
        val rows = ByteArray(stride * height)
        DataInputStream(InflaterInputStream(image.toByteArray().inputStream())).use {
            it.readFully(rows)
            assertEquals(-1, it.read())
        }
        repeat(height) { assertEquals(0, rows[it * stride].toInt()) }
        val samples = ByteBuffer.wrap(rows)
        return IntArray(channels) {
            samples.getShort(y * stride + 1 + (x * channels + it) * 2).toInt() and 65_535
        }
    }

    private fun openToneDialog(editor: RegularDngEditor) {
        compose.onNodeWithText("Options").assertIsDisplayed().performClick()
        compose.onNodeWithText("Export image…", substring = false).assertIsNotEnabled()
        val alternate = compose.onNodeWithTag("workspace-command-export_alternate")
        alternate.performScrollTo()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("workspace-command-export_alternate") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        alternate.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        editor.waitText("Export tone-mapped SDR")
    }

    private fun hdrProofSwatches(): List<Color> {
        val proof = compose.onNodeWithTag("regular-hdr-sdr-proof").performScrollTo().assertIsDisplayed()
            .captureToImage().toPixelMap()
        val fit = min(proof.width / 3f, proof.height / 2f)
        val y = (proof.height / 2f - .5f * fit).toInt()
        return List(3) { x ->
            val center = (proof.width / 2f + (x - 1) * fit).toInt()
            proof[center, y]
        }
    }

    private fun selectWhiteProof(editor: RegularDngEditor, point: Int, rgb8: IntArray, width: Int = 61) {
        compose.onNodeWithTag("regular-hdr-sdr-white-" + point).performScrollTo()
            .assertIsDisplayed().performTouchInput { click(center) }
        editor.waitText("SDR proof · " + point + "× white")
        val proof = compose.onNodeWithTag("regular-hdr-sdr-proof").performScrollTo().assertIsDisplayed()
            .captureToImage().toPixelMap()
        val fit = min(proof.width / width.toFloat(), proof.height / 62f)
        val x = (proof.width / 2f + (31.5f - width / 2f) * fit).toInt()
        val y = (proof.height / 2f + (26.5f - 62f / 2) * fit).toInt()
        val pixel = proof[x, y]
        assertEquals(rgb8[0].toDouble(), pixel.red * 255.0, 2.0)
        assertEquals(rgb8[1].toDouble(), pixel.green * 255.0, 2.0)
        assertEquals(rgb8[2].toDouble(), pixel.blue * 255.0, 2.0)
    }

    private fun assertHdrHighlight(native: ByteArray) {
        val source = RegularHdrSource.open(native.inputStream())
        val row = FloatArray(61 * 3)
        source.readLinearRow(26, row)
        assertEquals(1.25f, row[31 * 3], .00015f)
        assertEquals(1.0625f, row[31 * 3 + 1], .00015f)
        assertEquals(.875f, row[31 * 3 + 2], .00015f)
    }

    private fun changeFirstSceneSample(native: ByteArray): ByteArray {
        val reader = native.inputStream()
        DataInputStream(reader).use { input ->
            assertEquals(0x475a4852, input.readInt())
            assertEquals(1, input.readUnsignedShort())
            repeat(4) { input.readInt() }
            input.readUTF()
            repeat(input.readUnsignedByte()) {
                input.readUTF()
                input.readUTF()
                input.readLong()
                input.readInt()
                input.readInt()
                input.readDouble()
                input.readByte()
                input.readByte()
            }
            val offset = native.size - reader.available()
            return native.copyOf().also { ByteBuffer.wrap(it).putFloat(offset, .31415f) }
        }
    }

    private fun readOpaqueSrgbPixel(bytes: ByteArray, x: Int, y: Int, width: Int = 61): IntArray {
        val idat = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            var sawHeader = false
            var srgb = false
            while (true) {
                val length = png.readInt()
                val chunk = png.readInt()
                val payload = ByteArray(length).also(png::readFully)
                png.readInt()
                when (chunk) {
                    0x49484452 -> {
                        val header = ByteBuffer.wrap(payload)
                        assertEquals(width, header.int)
                        assertEquals(62, header.int)
                        assertEquals(16, header.get().toInt())
                        assertEquals(2, header.get().toInt())
                        sawHeader = true
                    }
                    0x73524742 -> srgb = true
                    0x49444154 -> idat.write(payload)
                    0x49454e44 -> break
                }
            }
            assertTrue(sawHeader && srgb)
            assertEquals(-1, png.read())
        }
        val length = 1 + width * 6
        val rows = ByteArray(length * 62)
        DataInputStream(InflaterInputStream(idat.toByteArray().inputStream())).use { file ->
            file.readFully(rows)
            assertEquals(-1, file.read())
        }
        repeat(62) { assertEquals(0, rows[it * length].toInt()) }
        val data = ByteBuffer.wrap(rows)
        return IntArray(3) { data.getShort(y * length + 1 + x * 6 + it * 2).toInt() and 65_535 }
    }

    private fun bracket(
        stops: Double, dx: Int, dy: Int, displayP3Tiff: Boolean = false,
        highlightRed: Float = if (displayP3Tiff) 1.80f else 1.25f
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        val exposure = 2.0.pow(stops).toFloat()
        val fillRow: (Int, FloatArray) -> Unit = { y, row ->
            for (x in 0 until 64) {
                val rx = x - dx
                val ry = y - dy
                val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                val highlight = rx in 30..33 && ry in 26..30
                val red = (if (highlight) highlightRed else .14f + (hash and 127) * .004f) * exposure
                row[x * 3] = red
                row[x * 3 + 1] = if (displayP3Tiff && highlight) 0f else red * .85f
                row[x * 3 + 2] = if (displayP3Tiff && highlight) 0f else red * .70f
            }
        }
        if (displayP3Tiff) {
            val profile = PrecisionTiff16.ColorSpace.DISPLAY_P3
            PrecisionTiff16.writeLinearRgb(64, 64, bytes, profile, PrecisionWorkingProfiles.bytes(profile),
                fillRow = fillRow)
        } else {
            PrecisionPng16.writeLinearSrgb(64, 64, bytes, fillRow = fillRow)
        }
        return bytes.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

// Continue only the isolated 23-draft adoption, on a fresh host with its own publication receipt.
internal class HdrNamedDelivery(
    private val compose: ComposeTestRule,
    private val pickers: RegularDngPickers,
    private val storage: Context,
    private val target: Context,
    private val store: NativeWorkStore,
    private val left: (String) -> Long,
    private val frames: (String) -> Unit
) {
    private val journal by lazy { PendingExportJournal(storage.filesDir) }
    private val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, PendingExport?>>()
    private val fault = AtomicReference<Throwable?>()
    private var acceptedEvents = 0

    // These notifications straddle the writer's IO and Main dispatches. Sample the journal
    // synchronously at each boundary, but never throw back through the product callback.
    val onExportStage: (String) -> Unit = { stage ->
        try {
            events.add(stage to journal.read(ExportWorkspace.PHOTO))
        } catch (error: Throwable) {
            fault.compareAndSet(null, error)
        }
        Unit
    }

    private fun time(phase: String): Long {
        fault.get()?.let { throw it }
        return left(phase).also { check(it > 0L) { "Expired: $phase" } }
    }

    private fun await(phase: String, sample: () -> String?) {
        var first: String? = null
        var last = "no sample"
        fun state() = "$phase first=$first last=$last events=${events.size}"
        try {
            compose.waitUntil(time(phase)) {
                frames(state())
                time(state())
                val unmet = sample()
                first = first ?: unmet
                last = unmet ?: "matched"
                time(state())
                unmet == null
            }
        } catch (timeout: ComposeTimeoutException) {
            timeout.addSuppressed(AssertionError(state()))
            throw timeout
        }
        time(state())
    }

    private fun show(phase: String, match: SemanticsMatcher, scroll: Boolean = false): SemanticsNodeInteraction {
        val node = compose.onNode(match)
        await(phase) {
            val found = compose.onAllNodes(match).fetchSemanticsNodes().size
            if (found == 1) null else "expected one node, found $found"
        }
        if (scroll) {
            time("scroll $phase")
            node.performScrollTo()
            frames("scrolled $phase")
        }
        await("visible $phase") {
            val count = compose.onAllNodes(match).fetchSemanticsNodes().size
            if (count != 1) "expected one node, found $count" else if (node.isDisplayed()) null else "hidden"
        }
        return node.assertIsDisplayed()
    }

    private fun tap(label: String, tag: Boolean = false, scroll: Boolean = false) {
        val match = if (tag) hasTestTag(label) else hasText(label, substring = false)
        val node = show(label, match and isEnabled(), scroll).assertIsEnabled()
        time("touch $label")
        node.performTouchInput { click(center) }
        frames("touched $label")
        time("returned $label")
    }

    private fun option(label: String, tag: Boolean = false) {
        tap("workspace-options", tag = true)
        tap(label, tag, scroll = true)
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Named HDR work: $reason")
    }

    private data class Active(val catalog: NativeWorkCatalog, val state: NativeWorkState, val leases: Int)

    private fun active(phase: String): Active? {
        try {
            val result = runBlocking {
                withTimeout(time(phase)) {
                    val catalog = store.recover().ok()
                    val ref = checkNotNull(catalog.active).ref
                    val work = when (val loaded = store.load(ref)) {
                        is NativeWorkResult.Ok -> loaded.value.state
                        is NativeWorkResult.Failed -> {
                            check(loaded.reason == NativeWorkFailure.STALE) { "$phase failed: ${loaded.reason}" }
                            return@withTimeout null
                        }
                    }
                    Active(catalog, work, store.outstandingStageLeasesForTest())
                }
            }
            time("returned $phase")
            return result
        } catch (timeout: TimeoutCancellationException) {
            timeout.addSuppressed(AssertionError("Reading active owner: $phase"))
            throw timeout
        }
    }

    private fun expect(
        phase: String, prior: Active, expected: NativeWorkState, reopen: Boolean
    ): Active {
        var receipt: Active? = null
        await(phase) {
            val snapshot = active(phase) ?: return@await "revision changed during read"
            check(snapshot.catalog.drafts == prior.catalog.drafts) { "$phase changed parked roots" }
            val actual = snapshot.state
            val photo = checkNotNull(actual.regular)
            val saved = checkNotNull(expected.regular)
            val rootChanged = actual.id != expected.id
            val ownerChanged = photo.ownerId != saved.ownerId
            val same = actual == expected.copy(id = actual.id, regular = saved.copy(ownerId = photo.ownerId))
            val advanced = snapshot.catalog.revision > prior.catalog.revision
            if (rootChanged == reopen && ownerChanged == reopen && same && advanced && snapshot.leases == 0) {
                receipt = snapshot
                null
            } else "rootChanged=$rootChanged ownerChanged=$ownerChanged reopen=$reopen same=$same " +
                "saved=${photo.savedRef == saved.savedRef} document=${photo.document == saved.document} " +
                "advanced=$advanced leases=${snapshot.leases}"
        }
        return checkNotNull(receipt)
    }

    fun verify(edited: NativeWorkState) {
        time("verify isolated project store")
        val root = storage.dataDir
        check(root.canonicalFile.parentFile == target.cacheDir.canonicalFile &&
            root.canonicalFile != target.dataDir.canonicalFile)
        check(storage.filesDir.canonicalFile == File(root.canonicalFile, "files") &&
            storage.cacheDir.canonicalFile == File(root.canonicalFile, "cache"))
        for (dir in listOf(root, storage.filesDir, storage.cacheDir)) key(dir, true)
        // The legacy index reader goes directly to dataDir/shared_prefs, bypassing getSharedPreferences.
        check(Files.notExists(File(root, "shared_prefs").toPath(), LinkOption.NOFOLLOW_LINKS))
        check(!started)
        started = true
        check(events.isEmpty() && !pickers.destinationReady && pickers.destinationLaunches == 0)
        checkNoJournal()
        val before = checkNotNull(active("adopted work"))
        check(before.catalog.drafts.size == 24 && before.leases == 0 && before.state == edited)
        val photo = checkNotNull(edited.regular)
        check(edited.mode == NativeWorkMode.REGULAR && edited.link == null && edited.pro == null)
        check(photo.savedRef == null && photo.precisionFormat == RegularPrecisionFormat.HDR_FLOAT)
        check(photo.document == EditDocument(precisionTone = RegularPrecisionToneEdits(highlightsEv = -.75f)))
        check(photo.clean == photo.document && photo.entry == photo.document)
        val identity = checkNotNull(photo.precision)
        val master = read(photo.uri)
        val native = RegularHdrSource.open(master.inputStream(), identity)
        check(native.identity == identity && native.recipe.crop == RegularHdrAlignment.Crop(0, 2, 61, 62))
        check(native.recipe.motionProtection == RegularHdrMerge.MotionProtection.STRONG)
        check(native.recipe.inputs.map { it.stops } == listOf(-.75, 0.0))
        check(checkNotNull(ProjectStore.listMetadata(storage)).isEmpty())

        val name = "Revised HDR delivery"
        option("Save project")
        show("name dialog", hasText("Save editable project"))
        val match = hasSetTextAction() and hasAnyAncestor(isDialog())
        val field = show("project name", match).assertIsEnabled()
        time("set project name")
        field.performSemanticsAction(SemanticsActions.SetText) { set -> check(set(AnnotatedString(name))) }
        frames("named text applied")
        await("project text") {
            val nodes = compose.onAllNodes(match).fetchSemanticsNodes()
            val actual = nodes.singleOrNull()?.config?.getOrNull(SemanticsProperties.EditableText)?.text
            if (actual == name) null else "inputs=${nodes.size} expected=$name actual=$actual"
        }
        tap("Save")
        show("named save", hasText("Project saved on your phone"))
        val named = checkNotNull(ProjectStore.loadNamed(storage, name))
        check(named.project.name == name && named.content.linkedWork != null)
        check(named.content.image == photo.uri && named.content.document == photo.document)
        val saved = expect("Save checkpoint", before,
            edited.copy(regular = photo.copy(savedRef = named.project)), reopen = false)

        option("Open project…")
        tap(name, scroll = true)
        tap("Open project")
        val opened = expect("named reopen", saved, saved.state, reopen = true)
        val current = checkNotNull(opened.state.regular)
        check(opened.state.id != current.ownerId) { "Reopened root and Regular owner must be distinct" }
        fun verifyUnchanged() {
            check(active("reopened owner") == opened)
            check(ProjectStore.loadNamed(storage, named.project) == named)
            assertArrayEquals(master, read(current.uri))
            time("named owner verified")
        }
        verifyUnchanged()
        deliver(current, pq = true)
        verifyUnchanged()
        deliver(current, pq = false)
        verifyUnchanged()
        check(outputs.size == 2 && outputs.all { it.known != null })
        verifyReceipts()
        time("both deliveries verified")
    }

    private fun read(uri: Uri): ByteArray =
        checkNotNull(target.contentResolver.openInputStream(uri)).use { it.readBytes() }

    private fun checkNoJournal() {
        val directory = File(storage.filesDir, "pending-exports")
        for (suffix in listOf("", ".new", ".bak")) {
            check(Files.notExists(File(directory, "PHOTO.json$suffix").toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Pending or uncertain photo export"
            }
        }
        check(journal.read(ExportWorkspace.PHOTO) == null)
    }

    private data class Directory(val file: File, val id: Pair<Long, Long>)
    private class Output(val file: File, val id: Pair<Long, Long>, val uri: Uri, var known: ByteArray?)
    private val outputs = mutableListOf<Output>()
    private var provider: Directory? = null
    private var createdProvider = false
    private var folder: Directory? = null
    private var allocating = false
    private var started = false

    private fun key(file: File, directory: Boolean = false): Pair<Long, Long> {
        val stat = Os.lstat(file.absolutePath)
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
        return stat.st_dev to stat.st_ino
    }

    private fun verified(dir: Directory): File {
        check(key(dir.file, true) == dir.id) { "Output directory replaced" }
        return dir.file
    }

    private fun reserve(pq: Boolean): Output {
        allocating = true
        if (provider == null) {
            val root = File(target.filesDir, "regular-focus-v1")
            createdProvider = Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)
            if (createdProvider) Files.createDirectory(root.toPath())
            provider = Directory(root, key(root, true))
            val dir = Files.createTempDirectory(root.toPath(), "hdr-delivery-").toFile()
            folder = Directory(dir, key(dir, true))
        }
        verified(checkNotNull(provider))
        val dir = verified(checkNotNull(folder))
        val file = File(dir, if (pq) "pq.png" else "sdr.png")
        val sentinel = if (pq) byteArrayOf(71, 90, 80) else byteArrayOf(71, 90, 83)
        Files.write(file.toPath(), sentinel, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        val id = key(file)
        val uri = FileProvider.getUriForFile(target, target.packageName + ".focusstack", file)
        check(outputs.none { it.id == id || it.uri == uri })
        val output = Output(file, id, uri, sentinel)
        outputs.add(output)
        allocating = false
        verifyReceipts()
        return output
    }

    private fun checkedBytes(output: Output): ByteArray {
        check(key(output.file) == output.id)
        val length = output.file.length()
        check(length in 1L..65_536L)
        fun readBounded(input: java.io.FileInputStream): ByteArray {
            fun verifyFile() {
                val stat = Os.fstat(input.fd)
                check((stat.st_dev to stat.st_ino) == output.id && stat.st_size == length)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
            }
            verifyFile()
            val data = ByteArray(length.toInt())
            DataInputStream(input).readFully(data)
            check(input.read() == -1) { "HDR destination grew while reading" }
            verifyFile()
            return data
        }
        val bytes = checkNotNull(target.contentResolver.openFileDescriptor(output.uri, "r")).let { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input -> readBounded(input) }
        }
        check(key(output.file) == output.id)
        assertArrayEquals(bytes, output.file.inputStream().use { input -> readBounded(input) })
        check(key(output.file) == output.id && output.file.length() == length)
        return bytes
    }

    private fun verifyReceipts() {
        check(!allocating)
        verified(checkNotNull(provider))
        val dir = verified(checkNotNull(folder))
        check(checkNotNull(dir.listFiles()).toSet() == outputs.map { it.file }.toSet())
        for (output in outputs) assertArrayEquals(checkNotNull(output.known), checkedBytes(output))
    }

    // Called by the fixture only after the second host and every writer have drained.
    fun retire() {
        if (!started) return
        fault.get()?.let { throw it }
        check(!allocating && events.size == acceptedEvents && !pickers.destinationReady)
        checkNoJournal()
        if (provider == null) return
        verifyReceipts()
        for (output in outputs) {
            check(key(output.file) == output.id)
            Files.delete(output.file.toPath())
        }
        Files.delete(verified(checkNotNull(folder)).toPath())
        if (createdProvider) Files.delete(verified(checkNotNull(provider)).toPath())
    }

    private fun deliver(photo: NativeRegularState, pq: Boolean) {
        val title = if (pq) "HDR PQ" else "Tone-mapped SDR"
        val launches = if (pq) 1 else 2
        checkNoJournal()
        check(!pickers.destinationReady && pickers.destinationLaunches == launches - 1)
        val output = reserve(pq)
        if (pq) {
            option("workspace-command-export_hdr_pq_png", tag = true)
            show("PQ range", hasText("203 nits", substring = true) and hasText("1000 nits", substring = true))
            tap("regular-hdr-pq-export", tag = true)
        } else {
            option("workspace-command-export_alternate", tag = true)
            tap("regular-hdr-sdr-white-2", tag = true, scroll = true)
            show("white point", hasText("SDR proof · 2× white"), scroll = true)
            show("SDR render", hasTestTag("regular-hdr-sdr-proof"), scroll = true)
            compose.runOnUiThread {
                time("arm SDR destination")
                pickers.expectHdrSdrDestination = true
            }
            tap("regular-hdr-sdr-export", tag = true)
        }
        await("$title picker") {
            val ready = pickers.destinationReady
            val count = pickers.destinationLaunches
            if (ready && count == launches) null else "ready=$ready launches=$count expected=$launches"
        }
        val pending = checkNotNull(journal.read(ExportWorkspace.PHOTO))
        val filename = if (pq) "GZEditorPro_16bit.png" else "GZEditorPro_HDR_to_SDR.png"
        val request = PhotoExportRequest(photo.uri,
            ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            photo.document, checkNotNull(photo.precision), RegularPrecisionFormat.HDR_FLOAT,
            hdrPqOutput = pq, hdrWhitePoint = if (pq) null else RegularHdrWhitePoint.TWO)
        check(PhotoExportRequest.decode(pending) == request)
        check(pending == PendingExport(ExportWorkspace.PHOTO, pending.id, PendingExportPhase.PICKING,
            "image/png", filename, request.encode(), nativeOwnerId = photo.ownerId))
        check(events.size == acceptedEvents && events.none { it.second?.id == pending.id })
        val claimed = pending.copy(phase = PendingExportPhase.PREPARING, destination = output.uri.toString())
        val expected = listOf(
            "Destination claimed" to claimed,
            "Precision source open and decode started" to claimed,
            "Precision source decoded and verified" to claimed,
            "Develop and encode started" to claimed,
            "Develop and encode finished" to claimed,
            "Stage complete; opening destination" to claimed,
            "Destination write closed" to claimed.copy(phase = PendingExportPhase.COPYING),
            "Completion acknowledged" to null
        )
        verifyReceipts()
        time("dispatch $title")
        compose.runOnUiThread {
            time("return $title destination")
            check(pickers.destinationReady && pickers.destinationLaunches == launches)
            output.known = null
            pickers.deliverDestination(output.uri)
        }
        await("$title writer") {
            val observed = events.drop(acceptedEvents)
            check(observed == expected.take(observed.size)) {
                "$title unexpected writer sequence " + observed.map { it.first to it.second?.phase }
            }
            if (observed.size == expected.size) null else "stages=${observed.size} next=${expected[observed.size].first}"
        }
        val message = "Saved 61 × 62 · $title · 16-bit PNG • Original unchanged"
        show("$title completion", hasTestTag("regular-export-completion") and hasText(message))
        checkNoJournal()
        check(!pickers.destinationReady && pickers.destinationLaunches == launches)
        check(events.drop(acceptedEvents) == expected)
        val bytes = checkedBytes(output)
        provePng(bytes, pq)
        time("decoded $title")
        acceptedEvents += expected.size
        output.known = bytes
        verifyReceipts()
    }

    // Native renders only. This route has no alpha, resize or author metadata.
    private fun provePng(bytes: ByteArray, pq: Boolean) {
        val width = 61
        val height = 62
        val channels = 3
        val image = ByteArrayOutputStream()
        val names = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..bytes.size)
                val type = ByteArray(4).also(png::readFully)
                val name = type.toString(Charsets.US_ASCII)
                if (name == "IDAT") assertTrue(size in 1..16_384)
                val payload = ByteArray(size).also(png::readFully)
                val checksum = CRC32().apply { update(type); update(payload) }
                assertEquals(checksum.value.toInt(), png.readInt())
                names += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "cICP" -> assertArrayEquals(byteArrayOf(9, 16, 0, 1), payload)
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                    "gAMA" -> assertArrayEquals(ByteBuffer.allocate(4).putInt(45_455).array(), payload)
                    "IDAT" -> image.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected HDR PNG chunk $name")
                }
            }
        }
        val signal = if (pq) listOf("cICP") else listOf("sRGB", "gAMA")
        val prefix = listOf("IHDR") + signal
        val dataCount = names.size - prefix.size - 1
        assertTrue(dataCount > 0)
        assertEquals(prefix + List(dataCount) { "IDAT" } + "IEND", names)
        val stride = 1 + width * channels * 2
        val rows = ByteArray(stride * height)
        val compressed = image.toByteArray().inputStream()
        val inflater = java.util.zip.Inflater()
        try {
            DataInputStream(InflaterInputStream(compressed, inflater)).use {
                it.readFully(rows)
                assertEquals(-1, it.read())
                assertTrue(inflater.finished())
                assertEquals(0, inflater.remaining)
                assertEquals(0, compressed.available())
            }
        } finally {
            inflater.end()
        }
        repeat(height) { assertEquals(0, rows[it * stride].toInt()) }
        val samples = ByteBuffer.wrap(rows)
        fun sample(x: Int, y: Int, hdr: IntArray, sdr: IntArray) {
            val expected = if (pq) hdr else sdr
            for (channel in 0..2) {
                val actual = samples.getShort(y * stride + 1 + (x * channels + channel) * 2).toInt() and 65_535
                assertEquals("PQ=$pq ($x,$y) channel $channel", expected[channel].toDouble(),
                    actual.toDouble(), if (pq) 2.0 else 4.0)
            }
        }
        // Independent D65 primary conversion, ST 2084 and 2x-white Reinhard, allowing
        // bracket RGB16 quantization. The first site alone also matches the old -1 EV edit.
        sample(31, 26, intArrayOf(34445, 33862, 32686), intArrayOf(46412, 43138, 39505))
        sample(13, 27, intArrayOf(25836, 25316, 24275), intArrayOf(27348, 25322, 23074))
        sample(17, 22, intArrayOf(32714, 32141, 30988), intArrayOf(42306, 39300, 35965))
    }
}
