package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CanonCr2Layout
import com.greenezone.gzphotoeditor.editor.CanonCr2Sensor
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanon1000DCr2RouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun eos1000dFullRawDevelopsReopensAndExportsIndependentColorWitnesses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val assets = instrumentation.context.assets
        val original = assets.open("raw_samples/canon_1000d_raw_pixls_1616.cr2").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).toHexString()
        assertEquals("08b0843a7968315b68bd3c71a96c952ebf275d5b5eba4b6094ae8b103522584c", digest)
        assertEquals(10_994_015, original.size)
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_1000D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        assertCaptureSensor(original, identity)
        val anchors = readCanonCr2Anchors(assets, "raw_samples/canon_1000d_color_anchors.json")
        assertEquals(11, anchors.size)
        assertTrue(anchors.any { !it.srgb.contentEquals(it.p3) })
        val witness = CanonCr2Rgb16Witness(WIDTH, HEIGHT)
        val sentinel = byteArrayOf(63, 71, 91, 107)
        val preparedAt = AtomicLong()
        withOwnedOriginal(context, original, beforePublication = {
            preparedAt.set(SystemClock.elapsedRealtime())
        }) { fixture, source ->
            val alias = escapedFileProviderAlias(resolver, source)
            val differentCamera = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use {
                fixture.cr2("canon-1000d-wrong-camera", it.readBytes())
            }
            val png = fixture.pngInDownloads("canon-1000d-srgb-png16", sentinel)
            val tiff = fixture.tiff("canon-1000d-p3-tiff16", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanon1000dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity &&
                    it.precisionFormat == RegularPrecisionFormat.CANON_1000D_CR2 }
                editor.exposureValue("+0.00")
                editor.openCanon1000dCr2(differentCamera)
                editor.waitText("This Canon EOS 1000D CR2 is unsupported or unreadable. Your current work is unchanged.")
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.openCanon1000dCr2(null)
                assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                editor.setExposure(.5f, "+0.50")
                val exposed = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, exposed.history.undo.last())
                editor.saveProject(PROJECT)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef != null &&
                    it.clean == exposed.document }
            }, afterRecreate = { editor ->
                val recreatedAt = SystemClock.elapsedRealtime()
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                val durableAt = SystemClock.elapsedRealtime()
                editor.awaitRecreatedPrecisionPhoto()
                val readyAt = SystemClock.elapsedRealtime()
                Log.i("GzCanon1000dRestore", "Recreated Activity first mounted photo controls " +
                    "after ${readyAt - recreatedAt} ms (durable owner read in ${durableAt - recreatedAt} ms).")
                editor.openMountedPhotoOption("Open project…")
                editor.waitText(PROJECT)
                compose.onNodeWithText(PROJECT, substring = false).performScrollTo().assertIsDisplayed()
                    .performTouchInput { click(center) }
                editor.waitText("Open project")
                preparedAt.set(0L)
                val reopenStarted = SystemClock.elapsedRealtime()
                compose.onNodeWithText("Open project", substring = false).assertIsDisplayed()
                    .assertIsEnabled().performTouchInput { click(center) }
                var observed: NativeRegularState? = null
                val reopened = try {
                    editor.awaitRegular {
                        observed = it
                        it.ownerId != saved.ownerId && it.savedRef == saved.savedRef
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val prepared = preparedAt.get().takeIf { it >= reopenStarted }?.minus(reopenStarted)
                    val openStatus = hasAnyAncestor(isDialog()) or
                        hasText("Could not open that project.", substring = true)
                    val mounted = runCatching {
                        compose.onAllNodes(openStatus).fetchSemanticsNodes()
                            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }.distinct().take(16)
                    }.getOrElse { listOf("Unavailable (${it.javaClass.simpleName})") }
                    val message = "Named Open prepublicationMs=$prepared, savedOwner=${saved.ownerId}, " +
                        "savedRef=${saved.savedRef}, observedOwner=${observed?.ownerId}, " +
                        "observedRef=${observed?.savedRef}, mounted=$mounted"
                    Log.i("GzCanon1000dRestore", message)
                    timeout.addSuppressed(AssertionError(message))
                    throw timeout
                }
                assertEquals(source, reopened.uri)
                assertEquals(saved.document, reopened.document)
                assertEquals(saved.history, reopened.history)
                assertEquals(identity, reopened.precision)
                assertEquals(RegularPrecisionFormat.CANON_1000D_CR2, reopened.precisionFormat)
                assertEquals(reopened.savedRef, ProjectStore.loadNamed(fixture.storage, PROJECT)?.project)
                editor.exposureValue("+0.50")

                editor.openMountedPhotoOption("Export image…")
                lateinit var recipe: String
                editor.deliverPngExport(alias) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(RegularPrecisionFormat.CANON_1000D_CR2, request.precisionFormat)
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertEquals(record.recipe, request.encode())
                    recipe = record.recipe
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                val aliasFailure = "Export failed: Export destination cannot overwrite the original."
                waitForOutput(aliasFailure, journal)
                val rejected = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, rejected.phase)
                assertEquals(recipe, rejected.recipe)
                assertArrayEquals(original, fixture.read(source))
                compose.onNodeWithText("Retry export").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                editor.deliverPngExport(png) {
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(recipe, record.recipe)
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                compose.waitUntil(15_000) { compose.onAllNodesWithText(aliasFailure).fetchSemanticsNodes().isEmpty() }
                waitForOutput("Saved 3888 × 2592 · 16-bit PNG", journal)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)

                lateinit var tiffPicker: PendingExport
                editor.sendTiff("Display P3", tiff) {
                    tiffPicker = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.PICKING, tiffPicker.phase)
                    assertEquals(reopened.ownerId, tiffPicker.nativeOwnerId)
                    val request = requireNotNull(PhotoExportRequest.decode(tiffPicker))
                    assertEquals(identity, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertArrayEquals(sentinel, fixture.read(tiff))
                }
                waitForOutput("Saved 3888 × 2592 · 16-bit TIFF · Display P3", journal) {
                    val current = journal.read(ExportWorkspace.PHOTO)
                    val destination = runCatching {
                        requireNotNull(resolver.openAssetFileDescriptor(tiff, "r")).use { descriptor ->
                            val length = descriptor.length
                            val header = ByteArray(4)
                            val count = descriptor.createInputStream().use { it.read(header) }.coerceAtLeast(0)
                            "$length bytes, header=${header.copyOf(count).toHexString()}"
                        }
                    }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
                    val stages = fixture.storage.cacheDir.listFiles().orEmpty()
                        .filter { it.name.startsWith("gz-image-") && it.extension == "tmp" }
                        .map { it.length() }
                    "TIFF picker=${tiffPicker.id}/${tiffPicker.nativeOwnerId}, " +
                        "journal=${current?.id}/${current?.phase}/${current?.nativeOwnerId}, " +
                        "sameRecipe=${current?.recipe == tiffPicker.recipe}, " +
                        "sameDestination=${current?.destination == tiff.toString()}, " +
                        "destination=$destination, stagingBytes=$stages"
                }
                assertNull(journal.read(ExportWorkspace.PHOTO))
                witness.assertTiff(resolver, tiff, anchors)
                compose.mainClock.advanceTimeBy(5_000L)
                compose.onNodeWithTag("regular-export-completion").assertIsDisplayed()
                    .assertTextEquals("Saved 3888 × 2592 · 16-bit TIFF · Display P3 • Original unchanged")
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
        }

    }

    private fun withOwnedOriginal(
        context: Context,
        bytes: ByteArray,
        beforePublication: () -> Unit,
        run: (RegularDngWorkspace, Uri) -> Unit
    ) {
        val root = File(context.filesDir, "regular-hdr-v1")
        check(root.mkdirs() || root.isDirectory)
        val file = Files.createTempFile(root.toPath(), "canon-1000d-original-", ".cr2").toFile()
        Closeable { check(file.delete()) }.use {
            file.outputStream().use { it.write(bytes) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
            RegularDngWorkspace(context, beforeNativeOpenPublication = { beforePublication() }).use { fixture ->
                run(fixture, uri)
            }
        }
    }

    private fun waitForOutput(
        label: String,
        journal: PendingExportJournal,
        failureDetails: (() -> String)? = null
    ) {
        val failurePrefix = "Export failed:"
        val outcome = hasText(label, substring = true) or hasText(failurePrefix, substring = true)
        val notice = if (failureDetails == null) outcome else outcome or
            hasText("Exporting image…") or hasText("The export destination or recipe could not be restored.") or
            hasText("Could not start the export", substring = true)
        val savedNotice = if (label.startsWith("Saved ")) "$label • Original unchanged" else label
        var lastNotices = emptyList<String>()
        try {
            compose.waitUntil(75_000) {
                val mountedNotices = compose.onAllNodes(notice).fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.distinct()
                if (mountedNotices.isNotEmpty()) lastNotices = mountedNotices
                val firstLines = mountedNotices.map { it.lineSequence().first() }
                if (label in firstLines || savedNotice in firstLines) return@waitUntil true
                if (firstLines.any { it.startsWith(failurePrefix) }) {
                    val phase = journal.read(ExportWorkspace.PHOTO)?.phase
                    throw AssertionError("Expected $label. Export phase is $phase. Displayed notices: $mountedNotices")
                }
                false
            }
        } catch (timeout: ComposeTimeoutException) {
            if (failureDetails != null) {
                val details = runCatching(failureDetails).getOrElse { "Diagnostics unavailable: ${it.javaClass.simpleName}" }
                timeout.addSuppressed(AssertionError("$details. Last export notices: $lastNotices"))
            }
            throw timeout
        }
    }

    private fun assertCaptureSensor(bytes: ByteArray, identity: RegularPrecisionSource.Identity) {
        val sensor = CanonCr2Sensor.open(bytes.inputStream(), CanonCr2Layout.EOS_1000D, identity)
        assertEquals(listOf(1024.0 / 2503, 1.0, 1024.0 / 1407), sensor.asShotNeutral)
        assertEquals(listOf(256, 255, 256, 256), sensor.blackLevels)
        assertEquals(3651, sensor.whiteLevel)
        assertEquals(1547, sensor.rawSample(1963, 1000))
        assertEquals(827, sensor.rawSample(1964, 1000))
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(3948 * 2)
        for (y in 0 until 2622) {
            row.clear()
            for (x in 0 until 3948) row.putShort(sensor.rawSample(x, y).toShort())
            digest.update(row.array())
        }
        assertEquals("7cd016f8b9e6fe23b12612170a3c81e555c76dfddfdd36134077cea9964c1f24",
            digest.digest().toHexString())
    }

    private companion object {
        const val WIDTH = 3888
        const val HEIGHT = 2592
        const val PROJECT = "Canon EOS 1000D fixture"
    }
}
