package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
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
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.File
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

                tap("Options")
                tap("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Original dimensions  ▾")
                tap("Custom dimensions")
                val width = compose.onNodeWithTag("export-custom-width").performScrollTo()
                val height = compose.onNodeWithTag("export-custom-height")
                compose.onNodeWithText("Save PNG", substring = false).assertIsNotEnabled()
                width.performTextReplacement("5001")
                height.performTextReplacement("13")
                compose.onNodeWithText("Enter 1–5000 pixels per side within this device's export limit.")
                    .performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Save PNG", substring = false).assertIsNotEnabled()
                width.performScrollTo().performTextReplacement("17")
                compose.onNodeWithText("Output: 17 × 13 pixels").performScrollTo().assertIsDisplayed()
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
                assertArrayEquals(original, fixture.read(source))
                assertPixels(fixture.read(fit), edgeAlpha = 0)
            }
        }
    }

    private fun export(
        fixture: RegularDngWorkspace, pickers: ExportPickers, journal: PendingExportJournal,
        source: Uri, destination: Uri, sentinel: ByteArray, placement: ExportPlacement
    ) {
        compose.waitUntil(15_000) { pickers.waitingForDestination }
        val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
        val frozen = requireNotNull(PhotoExportRequest.decode(pending))
        assertEquals(source, frozen.source)
        assertEquals(ImageExportFormat.PNG, frozen.settings.format)
        assertEquals(ExportPixelSize(17, 13), frozen.settings.customSize)
        assertEquals(ExportBackground.TRANSPARENT, frozen.settings.background)
        assertEquals(placement, frozen.settings.placement)
        val wrapper = JSONObject(pending.recipe)
        val invalid = JSONObject(wrapper.getJSONObject("customSize").toString()).apply { put("width", "17") }
        assertNull(PhotoExportRequest.decode(pending.copy(recipe = wrapper.put("customSize", invalid).toString())))
        val unchangedDefault = requireNotNull(PendingImageRecipe.decode(pending.recipe))
        assertFalse(JSONObject(unchangedDefault.copy(settings = frozen.settings.copy(customSize = null)).encode())
            .has("customSize"))
        assertArrayEquals(sentinel, fixture.read(destination))
        compose.runOnIdle { pickers.deliver(destination) }
        compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO) == null }
    }

    private fun assertPixels(bytes: ByteArray, edgeAlpha: Int) {
        val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(17, png.width)
            assertEquals(13, png.height)
            assertEquals(128, Color.alpha(png.getPixel(8, 6)))
            assertTrue(Color.red(png.getPixel(8, 6)) > 180)
            assertEquals(edgeAlpha, Color.alpha(png.getPixel(8, 0)))
            assertEquals(edgeAlpha, Color.alpha(png.getPixel(8, 12)))
        } finally { png.recycle() }
    }

    private fun tap(label: String) {
        val node = compose.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsEnabled().assertIsDisplayed().performClick()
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
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> source = requestCode
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        assertEquals("GZEditorPro_Edit.png", intent.getStringExtra(Intent.EXTRA_TITLE))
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
