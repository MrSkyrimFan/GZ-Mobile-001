package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Malformed
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.CanonCr2Unsupported
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon40DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun eos40dFullRawDevelopsReopensAndExportsIndependentColorWitnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_40d_raw_pixls_2101.cr2").use { it.readBytes() }
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_40d_color_anchors.json")
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val originalSha = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be", originalSha)
        assertEquals(10_931_826, original.size)
        assertExactSensor(original)
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val identity = RegularPrecisionSource.Identity(originalSha, original.size.toLong(), WIDTH, HEIGHT)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_40D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        val sentinel = byteArrayOf(71, 9, 51, 3)
        val trace = OpenTrace(compose, resolver)
        withCanon40DWorkspace(context, { trace.beforePublication() }) { fixture, owned ->
            val source = fixture.cr2("canon-40d-original", original)
            val rejected = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use {
                fixture.cr2("other-supported-camera", it.readBytes())
            }
            // ColorData version 3 holds the four integer gains after this exact MakerNote offset.
            val green2 = 5778 + 2 * (0x3f + 2)
            val tint = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1171, tint.getShort(green2 - 2).toInt())
            assertEquals(1171, tint.getShort(green2).toInt())
            val unequalGreens = try {
                tint.putShort(green2, 1172)
                fixture.cr2("canon-40d-unequal-green", original)
            } finally {
                tint.putShort(green2, 1171)
            }
            val calibrationError = assertThrows(CanonCr2Unsupported::class.java) {
                requireNotNull(resolver.openInputStream(unequalGreens)).use {
                    CanonCr2Sensor.open(it, CanonCr2Layout.EOS_40D)
                }
            }
            assertEquals("The two Canon green white-balance gains differ.", calibrationError.message)
            val png = owned.create("sRGB", "png", "image/png", sentinel)
            val tiff = owned.create("display-p3", "tif", "image/tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                val opened = trace.open("initial", editor, source, action = { editor.openCanon40dCr2(source) }) {
                    it.uri == source && it.precision == identity
                }
                assertEquals(RegularPrecisionFormat.CANON_40D_CR2, opened.precisionFormat)
                editor.exposureValue("+0.00")
                val rejectedNotice = "This Canon EOS 40D CR2 is unsupported or unreadable. Your current work is unchanged."
                editor.openCanon40dCr2(rejected)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                compose.waitUntil(15_000) { compose.onAllNodesWithText(rejectedNotice).fetchSemanticsNodes().isEmpty() }
                editor.openCanon40dCr2(unequalGreens)
                editor.waitText(rejectedNotice)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon40dCr2(null)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == opened.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == exposed.document }
                editor.saveProject(PROJECT)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(exposed.document, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == exposed.document
                }
            }, afterRecreate = { editor ->
                val restored = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(source, restored.uri)
                val reopened = trace.open("named", editor, source, saved, action = { editor.openProject(PROJECT) }) {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.document == saved.document
                }
                assertEquals(source, reopened.uri)
                assertNotEquals(saved.ownerId, reopened.ownerId)
                assertEquals(saved.history, reopened.history)
                assertEquals(saved.reset, reopened.reset)
                assertEquals(identity, reopened.precision)
                editor.exposureValue("+0.50")
                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.sendExport(png) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_40D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                waitForOutput("Saved 3888 × 2592 · 16-bit PNG", journal)
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3888 × 2592 · 16-bit TIFF · Display P3", journal)
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun withCanon40DWorkspace(
        context: Context,
        beforePublication: suspend () -> Unit,
        body: (RegularDngWorkspace, OutputDocuments) -> Unit
    ) {
        RegularDngWorkspace(context, beforePublication).use { fixture ->
            OutputDocuments(context).use { files -> body(fixture, files) }
        }
    }

    private class OutputDocuments(context: Context) : Closeable {
        private val resolver = context.contentResolver
        private val documents = mutableListOf<Uri>()

        fun create(role: String, extension: String, mime: String, bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-canon40d-$role-${UUID.randomUUID()}.$extension")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            documents += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        override fun close() {
            var failure: Throwable? = null
            for (uri in documents.asReversed()) {
                try {
                    assertEquals("Could not remove owned EOS 40D output $uri", 1, resolver.delete(uri, null, null))
                } catch (error: Throwable) {
                    val first = failure
                    if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
                }
            }
            failure?.let { throw it }
        }
    }

    private class OpenTrace(
        private val compose: ComposeTestRule,
        private val resolver: ContentResolver
    ) {
        private val active = AtomicReference<Attempt?>(null)

        private class Attempt(val phase: String, val startedAt: Long) {
            fun elapsedMs(): Long = SystemClock.elapsedRealtime() - startedAt
            val reachedPreparation = AtomicBoolean(false)
        }

        fun beforePublication() {
            val attempt = active.get() ?: return
            attempt.reachedPreparation.set(true)
            Log.i(TAG, "${attempt.phase} prepared before native owner publication in ${attempt.elapsedMs()}ms")
        }

        fun open(
            phase: String,
            editor: RegularDngEditor,
            source: Uri,
            saved: NativeRegularState? = null,
            action: () -> Unit,
            matches: (NativeRegularState) -> Boolean
        ): NativeRegularState {
            val sourceBefore = sourceReceipt(source)
            val attempted = Attempt(phase, SystemClock.elapsedRealtime())
            check(active.compareAndSet(null, attempted))
            var invoked = false
            var observed: NativeRegularState? = null
            try {
                Log.i(TAG, "$phase before Open: ${sourceBefore}; saved=${saved?.ownerId}/${saved?.savedRef}")
                action()
                invoked = true
                val opened = editor.awaitRegular {
                    observed = it
                    matches(it)
                }
                Log.i(TAG, "$phase committed owner=${opened.ownerId}, ref=${opened.savedRef}, " +
                    "prepared=${attempted.reachedPreparation.get()}, elapsed=${attempted.elapsedMs()}ms")
                return opened
            } catch (timeout: ComposeTimeoutException) {
                val owner = observed
                val message = "$phase Open timed out in ${attempted.elapsedMs()}ms. actionReturned=$invoked, " +
                    "prepared=${attempted.reachedPreparation.get()}, " +
                    "saved=${saved?.ownerId}/${saved?.savedRef}, observed=${owner?.ownerId}/${owner?.savedRef}, " +
                    "observedUriMatches=${owner?.uri == source}, " +
                    "observedDocumentMatches=${saved != null && owner?.document == saved.document}. " +
                    "${sourceReceipt(source)}. ${mountedReceipt()}"
                Log.i(TAG, message)
                timeout.addSuppressed(AssertionError(message))
                throw timeout
            } finally {
                active.compareAndSet(attempted, null)
            }
        }

        private fun sourceReceipt(uri: Uri): String {
            val stat = runCatching {
                requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }.toString()
            }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
            val read = runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var bytes = 0L
                requireNotNull(resolver.openInputStream(uri)).use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        bytes += count
                        check(bytes <= CanonCr2Layout.EOS_40D.sourceLimit.toLong()) { "CR2 source exceeds its bound." }
                        digest.update(buffer, 0, count)
                    }
                }
                "bytes=$bytes sha256=${digest.digest().toHexString()}"
            }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
            return "resolver stat=$stat, read=$read"
        }

        private fun mountedReceipt(): String = runCatching {
            val dialog = compose.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }.distinct().take(8)
            val notices = listOf(
                "Opening photo…",
                "Open precision photos from the standalone Regular workspace.",
                "This Canon EOS 40D CR2 is unsupported or unreadable. Your current work is unchanged.",
                "There is not enough memory to open this photo.",
                "Could not open that project. Your photo is unchanged."
            ).filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            "mounted dialog=$dialog, notices=$notices"
        }.getOrElse { "mounted diagnostic unavailable: ${it.javaClass.simpleName}: ${it.message}" }
    }

    private fun assertExactSensor(original: ByteArray) {
        val layout = CanonCr2Layout.EOS_40D
        val sensor = original.inputStream().use { CanonCr2Sensor.open(it, layout) }
        assertEquals(listOf(1021, 1021, 1021, 1021), sensor.blackLevels)
        assertEquals(16_224, sensor.whiteLevel)
        assertEquals(listOf(1171.0 / 1921, 1.0, 1171.0 / 2241), sensor.asShotNeutral)
        assertEquals(1680, sensor.rawSample(40, 23))
        assertEquals(2288, sensor.rawSample(1951, 1100))
        assertEquals(2046, sensor.rawSample(1952, 1100))
        assertEquals(1510, sensor.rawSample(3927, 2614))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(layout.sensorWidth * 2)
        for (y in 0 until layout.sensorHeight) {
            row.clear()
            for (x in 0 until layout.sensorWidth) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("28cc4f74b967f945d0c2d1542d810c5cdba242d464c37bbc7685bbb1f15ee963",
            digest.digest().toHexString())

        // The JPEG ends before the exact original's one-byte word alignment.
        assertEquals(0.toByte(), original.last())
        original[original.lastIndex] = 1
        try {
            assertThrows(CanonCr2Malformed::class.java) {
                original.inputStream().use { CanonCr2Sensor.open(it, layout) }
            }
        } finally {
            original[original.lastIndex] = 0
        }
    }

    private fun waitForOutput(text: String, journal: PendingExportJournal) {
        try {
            compose.waitUntil(75_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val pending = runCatching { journal.read(ExportWorkspace.PHOTO) }
                .fold({ "phase=${it?.phase}, owner=${it?.nativeOwnerId}" },
                    { "journal unavailable: ${it.javaClass.simpleName}: ${it.message}" })
            val notice = runCatching {
                listOf("Export destination cannot overwrite the original.", "Export failed:", "Exporting image…", "Saved ")
                    .flatMap { compose.onAllNodesWithText(it, substring = true).fetchSemanticsNodes() }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.distinct().take(8)
            }.fold({ "notices=$it" }, { "notices unavailable: ${it.javaClass.simpleName}: ${it.message}" })
            val receipt = "Waiting for $text. $pending, $notice"
            Log.i(TAG, receipt)
            timeout.addSuppressed(AssertionError(receipt))
            throw timeout
        }
    }

    private companion object {
        const val WIDTH = 3888
        const val HEIGHT = 2592
        const val PROJECT = "Canon 40D native fixture"
        const val TAG = "GzCanon40DOpen"
    }
}
