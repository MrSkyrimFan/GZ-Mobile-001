package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.content.FileProvider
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
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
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
        withCanon40DWorkspace(context) { fixture, owned ->
            val source = owned.create("original", ".cr2", original)
            val rejected = assets.open("raw_samples/canon_400d_raw_pixls_1764.cr2").use {
                owned.create("other-supported-camera", ".cr2", it.readBytes())
            }
            // ColorData version 3 holds the four integer gains after this exact MakerNote offset.
            val green2 = 5778 + 2 * (0x3f + 2)
            val tint = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1171, tint.getShort(green2 - 2).toInt())
            assertEquals(1171, tint.getShort(green2).toInt())
            val unequalGreens = try {
                tint.putShort(green2, 1172)
                owned.create("unequal-green", ".cr2", original)
            } finally {
                tint.putShort(green2, 1171)
            }
            val calibrationError = assertThrows(CanonCr2Unsupported::class.java) {
                requireNotNull(resolver.openInputStream(unequalGreens)).use {
                    CanonCr2Sensor.open(it, CanonCr2Layout.EOS_40D)
                }
            }
            assertEquals("The two Canon green white-balance gains differ.", calibrationError.message)
            val png = owned.create("sRGB", ".png", sentinel)
            val tiff = owned.create("display-p3", ".tiff", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openCanon40dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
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
                assertEquals(identity, owned.readIdentity(restored.uri))
                editor.openProject(PROJECT)
                var lastObserved: NativeRegularState? = null
                val reopened = try {
                    editor.awaitRegular {
                        lastObserved = it
                        it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.document == saved.document
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val observed = lastObserved
                    val mounted = runCatching {
                        val dialog = compose.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
                            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }.distinct().take(8)
                        val rejected = compose.onAllNodesWithText("Could not open that project. Your photo is unchanged.")
                            .fetchSemanticsNodes().isNotEmpty()
                        "dialog=$dialog namedRejectionVisible=$rejected"
                    }.getOrElse { "mounted diagnostic unavailable: ${it.javaClass.simpleName}: ${it.message}" }
                    val sourceRead = runCatching { owned.readIdentity(source) }
                        .fold({ "readable bytes=${it.byteLength} sha256=${it.sha256}" },
                            { "unreadable: ${it.javaClass.simpleName}: ${it.message}" })
                    timeout.addSuppressed(AssertionError(
                        "EOS 40D named Open after recreation. Saved owner=${saved.ownerId}, ref=${saved.savedRef}. " +
                            "Last owner=${observed?.ownerId}, ref=${observed?.savedRef}, " +
                            "documentMatches=${observed?.document == saved.document}, " +
                            "sourceMatches=${observed?.uri == source}. Original $sourceRead. $mounted"))
                    throw timeout
                }
                assertEquals(source, reopened.uri)
                assertEquals(identity, owned.readIdentity(reopened.uri))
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
                waitForOutput("Saved 3888 × 2592 · 16-bit PNG")
                witness.assertPng(resolver, png, fixture.storage.cacheDir, anchors)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                editor.sendTiff("Display P3", tiff) { assertArrayEquals(sentinel, fixture.read(tiff)) }
                waitForOutput("Saved 3888 × 2592 · 16-bit TIFF · Display P3")
                witness.assertTiff(resolver, tiff, anchors)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            })
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun withCanon40DWorkspace(
        context: Context,
        body: (RegularDngWorkspace, ProviderFiles) -> Unit
    ) {
        RegularDngWorkspace(context).use { fixture ->
            ProviderFiles(context).use { files -> body(fixture, files) }
        }
    }

    private class ProviderFiles(private val context: Context) : Closeable {
        private val root = File(context.filesDir, "collage-package-sources-v1")
        private val files = mutableListOf<File>()
        private val resolver = context.contentResolver

        init {
            check(root.isDirectory || root.mkdirs()) { "Could not create the existing fixture provider root." }
        }

        fun create(role: String, extension: String, bytes: ByteArray): Uri {
            val file = File.createTempFile("gz-canon40d-$role-", extension, root).also { files.add(it) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        fun readIdentity(uri: Uri): RegularPrecisionSource.Identity {
            val stat = requireNotNull(resolver.openFileDescriptor(uri, "r")).use { it.statSize }
            val limit = CanonCr2Layout.EOS_40D.sourceLimit.toLong()
            check(stat in 1..limit) { "Original resolver stat is outside the CR2 bound: $stat" }
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var bytes = 0L
            requireNotNull(resolver.openInputStream(uri)).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    bytes += read
                    check(bytes <= stat) { "Original resolver read crossed its stat size: $bytes > $stat" }
                    digest.update(buffer, 0, read)
                }
            }
            check(bytes == stat) { "Original resolver read ended at $bytes of $stat bytes" }
            return RegularPrecisionSource.Identity(digest.digest().toHexString(), bytes, WIDTH, HEIGHT)
        }

        override fun close() {
            var failure: IOException? = null
            for (file in files.asReversed()) {
                if (file.exists() && !file.delete()) {
                    val error = IOException("Could not remove owned EOS 40D fixture: ${file.name}")
                    val primary = failure
                    if (primary == null) failure = error else primary.addSuppressed(error)
                }
            }
            failure?.let { throw it }
        }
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

    private fun waitForOutput(text: String) {
        compose.waitUntil(75_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val WIDTH = 3888
        const val HEIGHT = 2592
        const val PROJECT = "Canon 40D native fixture"
    }
}
