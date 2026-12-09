package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCanon500dTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun canon500dDevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_500d_raw_pixls_911.cr2", 19_156_997,
            RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14.sampleSha256,
            "canon500d_anchors.json", verifyWrongCamera = true)

    @Test fun rebelT1iDevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_t1i_pixls_1222.cr2", 23_440_801,
            "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3",
            "canon_t1i_anchors.json")

    @Test fun kissX3DevelopsAndReopensWithVerifiedSizedNativeOutputs() =
        verifyCamera("canon_kiss_pixls_1258.cr2", 22_438_430,
            "bf089ee834e39316d803488b404ca39846e4ba65a6d65603ffc57052cfdebd3e",
            "canon_kiss_anchors.json")

    private fun verifyCamera(
        rawAsset: String, rawBytes: Int, expectedSha: String, anchorAsset: String,
        verifyWrongCamera: Boolean = false
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val wrongCamera = "raw_samples/canon_350d_raw_pixls_758.cr2".takeIf { verifyWrongCamera }
        val identity = RegularPrecisionSource.Identity(expectedSha, rawBytes.toLong(), 4752, 3168)
        val size = ExportPixelSize(528, 352)
        assertTrue(PrecisionPng16.supportsStandardDimensions(size.width, size.height))
        val points = readCanonCr2Anchors(assets, "raw_samples/$anchorAsset")
        val witness = CanonCr2Rgb16Witness(size.width, size.height)
        val project = "EOS 500D fixture"
        val sentinel = byteArrayOf(16, 52, 73, 96)

        fun touchTag(tag: String) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = assets.open("raw_samples/$rawAsset").use { fixture.cr2("canon-500d", it) }
            val rejected = wrongCamera?.let { name ->
                assets.open(name).use { fixture.cr2("canon-other-model", it) }
            }
            fun verifyOriginal() {
                val observed = requireNotNull(context.contentResolver.openInputStream(source)).use(::fingerprint)
                assertEquals(rawBytes.toLong() to expectedSha, observed)
            }
            verifyOriginal()
            val png = fixture.png("canon-500d-rgb16", sentinel)
            val tiff = fixture.tiff("canon-500d-p3", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openCanon500dCr2(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.CANON_500D_CR2, opened.precisionFormat)
                if (rejected != null) {
                    editor.openCanon500dCr2(rejected)
                    editor.waitText("This Canon 500D family CR2 is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(opened, editor.awaitRegular { it.ownerId == opened.ownerId })
                }
                editor.setExposure(.5f, "+0.50")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == .5f }
                assertEquals(opened.document, edited.history.undo.last())
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == edited.document && it.clean == edited.document }
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                assertEquals(saved, recovered)
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != recovered.ownerId &&
                    it.uri == source && it.savedRef == saved.savedRef && it.document == saved.document }
                assertEquals(RegularPrecisionFormat.CANON_500D_CR2, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)

                fun deliver(format: ImageExportFormat, destination: Uri) {
                    val wide = format == ImageExportFormat.TIFF
                    val outputSpace = PrecisionTiff16.ColorSpace.DISPLAY_P3.takeIf { wide }
                    editor.openMountedPhotoOption("Export resized 16-bit…")
                    if (wide) {
                        touchTag("regular-native-size-format-TIFF")
                        compose.onNodeWithText("Display P3", substring = false).assertIsEnabled()
                            .performTouchInput { click(center) }
                    }
                    touchTag("regular-batch-size-${format.name}")
                    touchTag("regular-native-size-custom")
                    compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
                        .performTextReplacement(size.width.toString())
                    compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
                        .performTextReplacement(size.height.toString())
                    val sizeLabel = "Output: ${size.width} × ${size.height} pixels"
                    editor.waitText(sizeLabel)
                    compose.onNodeWithText(sizeLabel).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-batch-background-${format.name}").performScrollTo()
                    touchTag("regular-batch-background-${format.name}")
                    touchTag("regular-batch-background-${format.name}-BLACK")
                    if (wide) editor.expectTiffDestination()
                    touchTag("regular-native-size-export")
                    editor.deliverPngExport(destination) {
                        val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val request = requireNotNull(PhotoExportRequest.decode(record))
                        assertEquals(record.recipe, request.encode())
                        assertEquals(reopened.ownerId, record.nativeOwnerId)
                        assertEquals(identity, request.precision)
                        assertEquals(RegularPrecisionFormat.CANON_500D_CR2, request.precisionFormat)
                        assertEquals(reopened.document, request.edits)
                        assertEquals(format, request.settings.format)
                        assertEquals(size, request.settings.customSize)
                        assertEquals(ExportBackground.BLACK, request.settings.background)
                        assertEquals(outputSpace, request.tiffColorSpace)
                        assertTrue(request.sizedPrecision)
                        assertArrayEquals(sentinel, fixture.read(destination))
                    }
                    compose.waitUntil(60_000) {
                        compose.onAllNodesWithText("Saved 528 × 352 · 16-bit ${format.name}", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                }

                deliver(ImageExportFormat.PNG, png)
                witness.assertPng(context.contentResolver, png, fixture.storage.cacheDir, points)
                deliver(ImageExportFormat.TIFF, tiff)
                witness.assertTiff(context.contentResolver, tiff, points)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
            }
            verifyOriginal()
            if (rejected != null) {
                val expectedWrong = assets.open(requireNotNull(wrongCamera)).use(::fingerprint)
                val actualWrong = requireNotNull(context.contentResolver.openInputStream(rejected)).use(::fingerprint)
                assertEquals(expectedWrong, actualWrong)
            }
        }
    }

    private fun fingerprint(input: java.io.InputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            check(size > 0) { "Fixture provider stream made no progress." }
            bytes += size
            digest.update(buffer, 0, size)
        }
        return bytes to digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
