package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.NumberFormat
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCustomExportSizeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun customFitAndFillUseExactDimensionsRestoreTheFrozenRecipeAndKeepSourceAlpha() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = translucentPhoto()
        val sentinel = byteArrayOf(23, 56, 81)
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("custom-size-source", original)
            val fit = fixture.png("custom-fit-output", sentinel)
            val fill = fixture.png("custom-fill-output", sentinel)
            val pickers = ExportPickers()
            val journal = PendingExportJournal(fixture.storage.filesDir)

            withPhotoEditor(fixture, source, pickers) {

                tap("Options")
                tap("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Original dimensions  ▾")
                tap("Custom dimensions")
                val width = compose.onNodeWithTag("export-custom-width").performScrollTo()
                val height = compose.onNodeWithTag("export-custom-height")
                val save = compose.onNodeWithText("Save PNG", substring = false)
                save.assertIsNotEnabled()

                fun assertSizeRejected(message: String) {
                    compose.onNodeWithText(message, substring = false).performScrollTo().assertIsDisplayed()
                    save.assertIsNotEnabled()
                    assertFalse(pickers.waitingForDestination)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                }

                val maxEdge = ExportPixelSize.MAX_EDGE
                width.performTextReplacement((maxEdge + 1).toString())
                height.performTextReplacement("13")
                assertSizeRejected("Enter a width from 1 to $maxEdge pixels.")

                width.performScrollTo().performTextReplacement("17")
                height.performTextReplacement("0")
                assertSizeRejected("Enter a height from 1 to $maxEdge pixels.")

                val memoryClass = (target.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
                val pixelLimit = minOf(GeometryMath.safeExportPixels(memoryClass), ExportPixelSize.MAX_PIXELS)
                val withinEdge = maxEdge - 1
                assertTrue(withinEdge.toLong() * withinEdge > pixelLimit)
                width.performScrollTo().performTextReplacement(withinEdge.toString())
                height.performTextReplacement(withinEdge.toString())
                val numbers = NumberFormat.getIntegerInstance()
                val formattedLimit = numbers.format(pixelLimit)
                val maxHeight = numbers.format(pixelLimit / withinEdge)
                val pixelLimitMessage = "This device can export up to $formattedLimit total pixels. " +
                    "At this width, enter a height of $maxHeight pixels or less."
                assertSizeRejected(pixelLimitMessage)

                width.performScrollTo().performTextReplacement("17")
                height.performTextReplacement("13")
                compose.onNodeWithText(pixelLimitMessage, substring = false).assertDoesNotExist()
                compose.onNodeWithText("Output: 17 × 13 pixels").performScrollTo().assertIsDisplayed()
                save.assertIsEnabled()
                tap("Black  ▾")
                tap("Transparent")
                tap("Save PNG")
                export(fixture, pickers, journal, source, fit, sentinel, ExportPlacement.FIT)
                assertPixels(fixture.read(fit), edgeAlpha = 0)

                tap("Options")
                tap("Export image…")
                compose.onNodeWithText("Output: 17 × 13 pixels").performScrollTo().assertIsDisplayed()
                tap("Fit entire image  ▾")
                tap("Fill frame, crop edges")
                tap("Save PNG")
                export(fixture, pickers, journal, source, fill, sentinel, ExportPlacement.FILL)
                assertPixels(fixture.read(fill), edgeAlpha = 128)

                val fixedEffort = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                val lossless = ImageExportFormat.WEBP_LOSSLESS
                val webp = requireNotNull(target.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "gz-custom-webp-${System.nanoTime()}.webp")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/webp")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                ))
                try {
                    requireNotNull(target.contentResolver.openOutputStream(webp, "wt")).use { it.write(sentinel) }
                    tap("Options", touch = true)
                    tap("Export image…", touch = true)
                    tap("PNG · Lossless  ▾", touch = true)
                    tap(lossless.label, touch = true)
                    val effort = compose.onNodeWithText("WebP compression effort", substring = false)
                    val fixed = compose.onNodeWithText("Lossless WebP uses fixed compression on this device.", substring = false)
                    val chosenEffort = if (fixedEffort) {
                        fixed.performScrollTo().assertIsDisplayed()
                        effort.assertDoesNotExist()
                        compose.onNodeWithText("80", substring = false).assertDoesNotExist()
                        null
                    } else {
                        fixed.assertDoesNotExist()
                        effort.assertExists()
                        // Scroll the vertical dialog via the notice below the horizontal effort row.
                        compose.onNodeWithText("New file only. No watermark.", substring = true)
                            .performScrollTo().assertIsDisplayed()
                        val effortOption = compose.onNodeWithText("80", substring = false)
                        effortOption.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        effortOption.assertIsSelected()
                        80
                    }
                    compose.runOnIdle { pickers.expectedFormat = lossless }
                    tap("Save WEBP", touch = true)
                    export(fixture, pickers, journal, source, webp, sentinel, ExportPlacement.FILL, lossless, chosenEffort)
                    val encoded = fixture.read(webp)
                    assertLosslessWebp(encoded)
                    assertPixels(encoded, edgeAlpha = 128)
                } finally {
                    target.contentResolver.delete(webp, null, null)
                }
                assertArrayEquals(original, fixture.read(source))
                assertPixels(fixture.read(fit), edgeAlpha = 0)
                assertPixels(fixture.read(fill), edgeAlpha = 128)
            }
        }
    }

    @Test fun customPdfKeepsPageSizeAndWhiteMatte() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        val size = ExportPixelSize(1600, 1000)
        val original = translucentPhoto()
        val sentinel = byteArrayOf(23, 56, 81)
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("pdf-source", original)
            val destination = requireNotNull(resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-pdf-${System.nanoTime().toString(36)}.pdf")
                    put(MediaStore.MediaColumns.MIME_TYPE, ImageExportFormat.PDF.mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ))
            try {
                requireNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(sentinel) }
                val pickers = ExportPickers().apply { expectedFormat = ImageExportFormat.PDF }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                withPhotoEditor(fixture, source, pickers) {
                    tap("Options")
                    tap("Export image…")
                    tap("JPEG · JPG  ▾")
                    tap(ImageExportFormat.PDF.label)
                    tap("Original dimensions  ▾")
                    tap("Custom dimensions")
                    compose.onNodeWithTag("export-custom-width").performScrollTo().performTextReplacement("1600")
                    compose.onNodeWithTag("export-custom-height").performTextReplacement("1000")
                    compose.onNodeWithText("Output: 1600 × 1000 pixels").performScrollTo().assertIsDisplayed()
                    tap("Black  ▾")
                    tap("Transparent")
                    tap("Save PDF")
                    export(fixture, pickers, journal, source, destination, sentinel, ExportPlacement.FIT,
                        ImageExportFormat.PDF, size = size)
                }

                val descriptor = requireNotNull(resolver.openFileDescriptor(destination, "r"))
                PdfRenderer(descriptor).use { pdf ->
                    assertEquals(1, pdf.pageCount)
                    pdf.openPage(0).use { page ->
                        assertEquals(size.width, page.width)
                        assertEquals(size.height, page.height)
                        val preview = Bitmap.createBitmap(16, 10, Bitmap.Config.ARGB_8888)
                        try {
                            page.render(preview, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            assertEquals(Color.WHITE, preview.getPixel(8, 0))
                            assertEquals(Color.WHITE, preview.getPixel(8, 9))
                            val center = preview.getPixel(8, 5)
                            assertEquals(255, Color.alpha(center))
                            assertEquals(237f, Color.red(center).toFloat(), 5f)
                            assertEquals(142f, Color.green(center).toFloat(), 5f)
                            assertEquals(157f, Color.blue(center).toFloat(), 5f)
                        } finally {
                            preview.recycle()
                        }
                    }
                }
                assertArrayEquals(original, fixture.read(source))
            } finally {
                resolver.delete(destination, null, null)
            }
        }
    }

    @Test fun originalPdfReportsTheDeliveredPageSize() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = target.contentResolver
        val image = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
        val original = try {
            image.eraseColor(Color.rgb(34, 119, 157))
            ByteArrayOutputStream().use { output ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally { image.recycle() }
        val sentinel = byteArrayOf(19, 33, 67)
        RegularDngWorkspace(target).use { fixture ->
            val source = fixture.png("orig-pdf-photo", original)
            val destination = requireNotNull(resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-orig-" + System.nanoTime().toString(36) + ".pdf")
                    put(MediaStore.MediaColumns.MIME_TYPE, ImageExportFormat.PDF.mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ))
            try {
                requireNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(sentinel) }
                val pickers = ExportPickers().apply { expectedFormat = ImageExportFormat.PDF }
                val journal = PendingExportJournal(fixture.storage.filesDir)
                withPhotoEditor(fixture, source, pickers) {
                    tap("Options")
                    tap("Export image…")
                    tap("JPEG · JPG  ▾")
                    tap(ImageExportFormat.PDF.label)
                    tap("Save PDF")
                    compose.waitUntil(15_000) { pickers.waitingForDestination }
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(source, request.source)
                    assertEquals(ImageExportFormat.PDF, request.settings.format)
                    assertEquals(SocialPreset.ORIGINAL, request.settings.preset)
                    assertNull(request.settings.customSize)
                    assertArrayEquals(sentinel, fixture.read(destination))
                    compose.runOnIdle { pickers.deliver(destination) }
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 1440 × 900 • Original unchanged", substring = false)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                }
                PdfRenderer(requireNotNull(resolver.openFileDescriptor(destination, "r"))).use { pdf ->
                    assertEquals(1, pdf.pageCount)
                    pdf.openPage(0).use { page ->
                        assertEquals(1440, page.width)
                        assertEquals(900, page.height)
                    }
                }
                assertArrayEquals(original, fixture.read(source))
            } finally {
                resolver.delete(destination, null, null)
            }
        }
    }

    private fun withPhotoEditor(
        fixture: RegularDngWorkspace, source: Uri, pickers: ExportPickers, test: () -> Unit
    ) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir(): File = fixture.storage.filesDir
                    override fun getCacheDir(): File = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                activity.setContent {
                    CompositionLocalProvider(
                        LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides pickers
                    ) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }

            tap("Options")
            tap("New Photo")
            compose.waitUntil(15_000) { pickers.waitingForSource }
            compose.runOnIdle { pickers.deliver(source) }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
            test()
        }
    }

    private fun export(
        fixture: RegularDngWorkspace, pickers: ExportPickers, journal: PendingExportJournal,
        source: Uri, destination: Uri, sentinel: ByteArray, placement: ExportPlacement,
        format: ImageExportFormat = ImageExportFormat.PNG, quality: Int? = null,
        size: ExportPixelSize = ExportPixelSize(17, 13)
    ) {
        compose.waitUntil(15_000) { pickers.waitingForDestination }
        val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
        val frozen = requireNotNull(PhotoExportRequest.decode(pending))
        assertEquals(source, frozen.source)
        assertEquals(format, frozen.settings.format)
        quality?.let { assertEquals(it, frozen.settings.quality) }
        assertEquals(size, frozen.settings.customSize)
        assertEquals(ExportBackground.TRANSPARENT, frozen.settings.background)
        assertEquals(placement, frozen.settings.placement)
        val wrapper = JSONObject(pending.recipe)
        val invalid = JSONObject(wrapper.getJSONObject("customSize").toString()).apply {
            put("width", size.width.toString())
        }
        assertNull(PhotoExportRequest.decode(pending.copy(recipe = wrapper.put("customSize", invalid).toString())))
        val unchangedDefault = requireNotNull(PendingImageRecipe.decode(pending.recipe))
        assertFalse(JSONObject(unchangedDefault.copy(settings = frozen.settings.copy(customSize = null)).encode())
            .has("customSize"))
        assertArrayEquals(sentinel, fixture.read(destination))
        compose.runOnIdle { pickers.deliver(destination) }
        compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO) == null }
    }

    private fun assertLosslessWebp(bytes: ByteArray) {
        assertTrue("Expected a complete WebP image.", bytes.size >= 20)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals("WEBP", bytes.decodeToString(8, 12))
        val riff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(bytes.size - 8, riff.getInt(4))
        var offset = 12
        var lossless = 0
        while (offset <= bytes.size - 8) {
            val kind = bytes.decodeToString(offset, offset + 4)
            val size = riff.getInt(offset + 4)
            val end = offset.toLong() + 8 + size + (size and 1)
            assertTrue("Invalid WebP chunk length for $kind.", size >= 0 && end <= bytes.size)
            when (kind) {
                "VP8L" -> {
                    assertTrue("Missing lossless bitstream header.", size >= 5 && bytes[offset + 8] == 0x2F.toByte())
                    lossless++
                }
                "VP8 ", "ANIM", "ANMF" -> fail("Expected a single lossless image. Found WebP chunk '$kind'.")
            }
            offset = end.toInt()
        }
        assertEquals("Complete padded RIFF chunks.", bytes.size, offset)
        assertEquals("Expected one actual lossless bitstream.", 1, lossless)
    }

    private fun assertPixels(bytes: ByteArray, edgeAlpha: Int) {
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(17, image.width)
            assertEquals(13, image.height)
            assertEquals(128, Color.alpha(image.getPixel(8, 6)))
            assertTrue(Color.red(image.getPixel(8, 6)) > 180)
            assertEquals(edgeAlpha, Color.alpha(image.getPixel(8, 0)))
            assertEquals(edgeAlpha, Color.alpha(image.getPixel(8, 12)))
        } finally { image.recycle() }
    }

    private fun tap(label: String, touch: Boolean = false) {
        val node = compose.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsEnabled().assertIsDisplayed()
        if (touch) node.performTouchInput { click(center) } else node.performClick()
    }

    private fun translucentPhoto(): ByteArray {
        val photo = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        try {
            photo.eraseColor(Color.argb(128, 220, 30, 60))
            return ByteArrayOutputStream().also {
                assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally { photo.recycle() }
    }

    private class ExportPickers : ActivityResultRegistryOwner {
        @Volatile private var source: Int? = null
        @Volatile private var destination: Int? = null
        val waitingForSource: Boolean get() = source != null
        val waitingForDestination: Boolean get() = destination != null
        var expectedFormat = ImageExportFormat.PNG
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> source = requestCode
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals(expectedFormat.mime, intent.type)
                        assertEquals("GZEditorPro_Edit.${expectedFormat.extension}", intent.getStringExtra(Intent.EXTRA_TITLE))
                        destination = requestCode
                    }
                    else -> error("Unexpected export picker type " + contract.javaClass.name)
                }
            }
        }

        fun deliver(uri: Uri) {
            val code = requireNotNull(source ?: destination)
            source = null
            destination = null
            activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
