package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Log
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.readDngEmbeddedPreview
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngPreviewRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun embeddedJpegPreviewOfUnsupportedDngRemainsReadOnlyAndPreservesTheActualEditor() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(target).use { fixture ->
            val rawBytes = RegularDngTestBytes.supported()
            val unsupportedBytes = withPrimaryJpegAndStaggeredCfa(rawBytes)
            val raw = fixture.sensor("working", rawBytes)
            val previewDng = fixture.sensor("embedded-preview", unsupportedBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val png = fixture.png("after-preview", sentinel)
            val originalPermissions = fixture.storage.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
            // Establish codec and Raster evidence independently of Compose event delivery.
            val extracted = runBlocking { readDngEmbeddedPreview(fixture.storage, previewDng) }
            try {
                assertEquals(unsupportedBytes.size.toLong(), extracted.sourceBytes)
                assertEquals(MessageDigest.getInstance("SHA-256").digest(unsupportedBytes)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }, extracted.sourceSha256)
                assertEquals(24, extracted.width)
                assertEquals(40, extracted.height)
                val red = extracted.bitmap.getPixel(12, 10)
                val blue = extracted.bitmap.getPixel(12, 30)
                assertTrue(Color.red(red) > 193 && Color.blue(red) < 62)
                assertTrue(Color.blue(blue) > 193 && Color.red(blue) < 62)
            } finally {
                extracted.bitmap.recycle()
            }
            val mounted = PreviewPickers()
            lateinit var dirty: NativeRegularState
            withEditor(fixture.storage, mounted) {
                fun chooseRaw(uri: Uri) {
                    tap("Options")
                    tap("Open DNG…")
                    compose.waitUntil(15_000) { mounted.inputReady }
                    compose.runOnIdle { mounted.deliverInput(uri) }
                }
                chooseRaw(raw)
                val clean = awaitRegular(fixture.store) { it.uri == raw }
                waitText("+0.00")
                chooseRaw(previewDng)
                val refusal = "This DNG has an unsupported CFA layout. Regular Develop requires rectangular 2 × 2 CFA. " +
                    "If the file contains a JPEG, use View DNG embedded preview. Your current work is unchanged."
                waitText(refusal)
                compose.onNodeWithText(refusal, substring = false).assertIsDisplayed()
                assertEquals(clean, awaitRegular(fixture.store) { it.ownerId == clean.ownerId })

                compose.onNodeWithContentDescription("Adjust Exposure")
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-1f)) }
                val desired = EditDocument(grade = Grade(exposure = -1f))
                dirty = awaitRegular(fixture.store) { it.ownerId == clean.ownerId && it.document == desired }
                assertEquals(listOf(EditDocument()), dirty.history.undo)

                tap("Options")
                compose.onNodeWithTag("workspace-command-view_dng_preview").performScrollTo()
                    .assertIsDisplayed().performTouchInput { click(center) }
                waitText("DNG embedded preview")
                compose.onNodeWithText("View the JPEG saved inside a DNG. This preview does not develop or open the RAW photo for editing.")
                    .assertIsDisplayed()
                fun choosePreview(uri: Uri?) {
                    compose.onNodeWithTag("regular-dng-preview-choose").assertIsDisplayed()
                        .performTouchInput { click(center) }
                    compose.waitUntil(15_000) { mounted.inputReady }
                    compose.runOnIdle { mounted.deliverInput(uri) }
                }

                choosePreview(null)
                compose.onNodeWithTag("regular-dng-preview-result").assertDoesNotExist()
                assertEquals(dirty, awaitRegular(fixture.store) { it.ownerId == dirty.ownerId })
                choosePreview(raw)
                waitText("No supported embedded JPEG preview could be opened.")
                compose.onNodeWithTag("regular-dng-preview-result").assertDoesNotExist()
                choosePreview(previewDng)
                fun ready() = compose.onAllNodesWithTag("regular-dng-preview-result").fetchSemanticsNodes().isNotEmpty()
                fun rejected() = compose.onAllNodesWithTag("regular-dng-preview-status").fetchSemanticsNodes().isNotEmpty()
                compose.waitUntil(15_000) { ready() || rejected() }
                assertTrue("The validated provider preview was rejected in the actual viewer.", ready())
                compose.onNodeWithText("Embedded JPEG · 24 × 40 px").assertIsDisplayed()
                val shot = compose.onNodeWithTag("regular-dng-preview-result").performScrollTo().assertIsDisplayed()
                    .captureToImage().toPixelMap()
                val fit = min(shot.width / 24f, shot.height / 40f)
                val red = shot[shot.width / 2, (shot.height / 2f - 10f * fit).roundToInt()]
                val blue = shot[shot.width / 2, (shot.height / 2f + 10f * fit).roundToInt()]
                assertTrue("Red panel after TIFF clockwise rotation: $red", red.red > .76f && red.blue < .24f)
                assertTrue("Blue panel after TIFF clockwise rotation: $blue", blue.blue > .76f && blue.red < .24f)
                assertTrue(fixture.storage.cacheDir.listFiles().orEmpty().none { it.name.startsWith("dng-embedded-preview-") })
                tap("Close")
                assertEquals(dirty, awaitRegular(fixture.store) { it.ownerId == dirty.ownerId })

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { mounted.outputReady }
                assertArrayEquals(sentinel, fixture.read(png))
                compose.runOnIdle { mounted.deliverOutput(png) }
                waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(fixture.read(png))
            }
            withEditor(fixture.storage, PreviewPickers()) {
                waitText("-1.00")
                assertEquals(dirty, awaitRegular(fixture.store) { it.ownerId == dirty.ownerId })
            }
            assertEquals(originalPermissions, fixture.storage.contentResolver.persistedUriPermissions.map { it.uri }.toSet())
            assertArrayEquals(rawBytes, fixture.read(raw))
            assertArrayEquals(unsupportedBytes, fixture.read(previewDng))
        }
    }

    private fun withEditor(storage: Context, picker: PreviewPickers, test: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val context = object : ContextWrapper(activity) {
                    override fun getFilesDir() = storage.filesDir
                    override fun getCacheDir() = storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            test()
        }
    }

    private fun awaitRegular(store: NativeWorkStore, wanted: (NativeRegularState) -> Boolean): NativeRegularState {
        var result: NativeRegularState? = null
        compose.waitUntil(15_000) {
            result = runBlocking {
                val catalog = (store.recover() as? NativeWorkResult.Ok)?.value ?: return@runBlocking null
                val ref = catalog.active?.ref ?: return@runBlocking null
                (store.load(ref) as? NativeWorkResult.Ok)?.value?.state?.regular?.takeIf(wanted)
            }
            result != null
        }
        return requireNotNull(result)
    }

    private fun waitText(text: String, substring: Boolean = false) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) {
        waitText(text)
        compose.onNodeWithText(text).assertIsDisplayed().performClick()
    }

    /**
     * Copies the known Bayer fixture's IFD0 and sensor bytes, changes its CFA to the defined
     * unsupported staggered layout, and adds a correctly tagged YCbCr8 primary preview SubIFD.
     */
    private fun withPrimaryJpegAndStaggeredCfa(original: ByteArray): ByteArray {
        val jpeg = ByteArrayOutputStream().let { output ->
            val bitmap = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.setPixels(IntArray(40 * 24) { i -> if (i % 40 < 20) Color.RED else Color.BLUE },
                    0, 40, 0, 0, 40, 24)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, output))
                fixtureJpegWithoutIcc(output.toByteArray())
            } finally {
                bitmap.recycle()
            }
        }
        val source = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val initialRoot = source.getInt(4)
        require(initialRoot == 8)
        val firstCount = source.getShort(initialRoot).toInt()
        val fields = sortedMapOf<Int, ByteArray>()
        repeat(firstCount) { index ->
            val entry = 10 + 12 * index
            fields[source.getShort(entry).toInt() and 65535] = original.copyOfRange(entry, entry + 12)
        }
        require(330 !in fields && 50711 !in fields)
        val root = (original.size + 1) and -2
        val child = root + 6 + 12 * (fields.size + 2)
        val bits = child + 6 + 12 * 12
        val raster = bits + 6
        fun longData(tag: Int, value: Int): ByteArray = field(tag, 4, 1, value)
        fun shortData(tag: Int, value: Int): ByteArray = field(tag, 3, 1, value)
        fields[330] = longData(330, child)
        fields[50711] = shortData(50711, 2)
        val preview = sortedMapOf(
            254 to longData(254, 1), 256 to longData(256, 40), 257 to longData(257, 24),
            258 to field(258, 3, 3, bits), 259 to shortData(259, 7), 262 to shortData(262, 6),
            273 to longData(273, raster), 274 to shortData(274, 6), 277 to shortData(277, 3),
            278 to longData(278, 24), 279 to longData(279, jpeg.size), 50970 to longData(50970, 2)
        )
        val result = ByteBuffer.allocate(raster + jpeg.size).order(ByteOrder.LITTLE_ENDIAN)
        result.put(original)
        result.putInt(4, root)
        result.position(root)
        result.putShort(fields.size.toShort())
        fields.values.forEach { result.put(it) }
        result.putInt(0)
        assertEquals(child, result.position())
        result.putShort(preview.size.toShort())
        preview.values.forEach { result.put(it) }
        result.putInt(0)
        assertEquals(bits, result.position())
        repeat(3) { result.putShort(8) }
        result.put(jpeg)
        return result.array()
    }

    private fun fixtureJpegWithoutIcc(jpeg: ByteArray): ByteArray {
        val signature = "ICC_PROFILE\u0000".encodeToByteArray()
        val output = ByteArrayOutputStream(jpeg.size)
        fun unsigned(index: Int) = jpeg[index].toInt() and 255
        check(unsigned(0) == 255 && unsigned(1) == 216)
        output.write(jpeg, 0, 2)
        var next = 2
        var removed = 0
        while (next + 4 <= jpeg.size) {
            val marker = next
            check(unsigned(next++) == 255)
            while (next < jpeg.size && unsigned(next) == 255) next++
            check(next + 2 < jpeg.size)
            val kind = unsigned(next++)
            if (kind == 218) {
                output.write(jpeg, marker, jpeg.size - marker)
                Log.i("DngPreviewFixture", "Removed " + removed + " Skia ICC APP2 segment(s) from fixture.")
                return output.toByteArray()
            }
            val length = (unsigned(next) shl 8) or unsigned(next + 1)
            val data = next + 2
            val end = next + length
            check(length >= 2 && end < jpeg.size)
            if (kind == 226 && end - data >= signature.size && signature.indices.all { jpeg[data + it] == signature[it] }) {
                removed++
            } else output.write(jpeg, marker, end - marker)
            next = end
        }
        error("Fixture JPEG did not contain a baseline scan.")
    }

    private fun field(tag: Int, kind: Int, count: Int, value: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(tag.toShort()).putShort(kind.toShort()).putInt(count).putInt(value).array()

    private class PreviewPickers : ActivityResultRegistryOwner {
        @Volatile private var input: Int? = null
        @Volatile private var output: Int? = null
        val inputReady get() = input != null
        val outputReady get() = output != null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, value: I,
                options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        check((value as Array<*>).contains("image/x-adobe-dng"))
                        check(input == null)
                        input = requestCode
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = value as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        check(output == null)
                        output = requestCode
                    }
                    else -> error("Unexpected DNG preview picker.")
                }
            }
        }

        fun deliverInput(uri: Uri?) {
            val active = requireNotNull(input)
            input = null
            activityResultRegistry.dispatchResult(active, uri)
        }

        fun deliverOutput(uri: Uri) {
            val active = requireNotNull(output)
            output = null
            activityResultRegistry.dispatchResult(active, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
