package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularJpegMetadataTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver

    @Test fun selectedExifSurvivesRestoredPickerAndMatchesTheRenderedJpeg() = verifyRoute(changeSource = false)

    @Test fun equalLengthSourceSubstitutionFailsBeforeTheJpegDestinationIsTouched() = verifyRoute(changeSource = true)

    private fun verifyRoute(changeSource: Boolean) {
        val scope = Files.createTempDirectory(target.cacheDir.toPath(), "regular-exif-").toFile()
        val files = File(scope, "files").also { check(it.mkdir()) }
        val cache = File(scope, "cache").also { check(it.mkdir()) }
        val prefs = mutableSetOf<String>()
        fun isolate(base: Context) = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val scopedName = scope.name + "-" + name
                synchronized(prefs) { prefs += scopedName }
                return super.getSharedPreferences(scopedName, mode)
            }
        }
        val journal = PendingExportJournal(files)
        val source = insert("source")
        val output = insert("output")
        val unclaimed = insert("unclaimed")
        try {
            val fixture = sourceJpeg(scope)
            val bytes = fixture.readBytes()
            assertNotNull(ExifInterface(fixture.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            write(source, bytes)
            write(output, SENTINEL)
            write(unclaimed, SENTINEL)

            val picker = FixturePicker(source)
            compose.setContent { editor(isolate(LocalContext.current), picker) }
            tap("Options")
            tap("New Photo")
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
            tap("Options")
            tap("Export image…")
            tap("JPEG metadata…", scroll = true)
            waitText("Source orientation · 90° clockwise")
            tap("Use source fields", scroll = true)
            compose.onNodeWithTag("regular-jpeg-exif-description").performScrollTo()
                .performTextReplacement(EDITED_DESCRIPTION)
            tap("Use selected metadata")
            tap("Save JPG")
            compose.waitUntil(15_000) { picker.code != null }

            val existing = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertEquals(PendingExportPhase.PICKING, existing.phase)
            val frozen = requireNotNull(PhotoExportRequest.decode(existing)?.jpegMetadata)
            assertEquals(RegularJpegMetadata.Source(sha(bytes), bytes.size.toLong()), frozen.source)
            assertEquals(EDITED_DESCRIPTION, frozen.values[RegularJpegMetadata.Field.DESCRIPTION])
            assertEquals(DATE, frozen.values[RegularJpegMetadata.Field.CAPTURE_DATE])
            assertArrayEquals(SENTINEL, read(output))

            val registryState = Bundle()
            val originalActivity = compose.activity
            val code = compose.runOnIdle {
                picker.activityResultRegistry.onSaveInstanceState(registryState)
                requireNotNull(picker.code)
            }
            compose.activityRule.scenario.recreate()
            val restored = FixturePicker(source, code)
            compose.activityRule.scenario.onActivity { activity ->
                assertNotSame(originalActivity, activity)
                restored.activityResultRegistry.onRestoreInstanceState(registryState)
                activity.setContent { editor(isolate(activity), restored) }
            }
            compose.waitForIdle()
            assertEquals(existing.id, journal.read(ExportWorkspace.PHOTO)?.id)
            assertEquals(0, restored.launches)

            if (changeSource) {
                val changed = bytes.copyOf()
                val oldText = ORIGINAL_DESCRIPTION.toByteArray(Charsets.US_ASCII)
                val offset = changed.indices.first { start -> start + oldText.size <= changed.size &&
                    oldText.indices.all { changed[start + it] == oldText[it] } }
                changed[offset] = 'B'.code.toByte()
                assertNotEquals(sha(bytes), sha(changed))
                assertEquals(bytes.size, changed.size)
                write(source, changed)
                compose.runOnIdle { restored.deliver(output) }
                waitText("The JPEG source changed after its metadata was selected.", substring = true)
                val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, retry.phase)
                assertEquals(existing.recipe, retry.recipe)
                assertArrayEquals(SENTINEL, read(output))
                assertArrayEquals(changed, read(source))
                assertArrayEquals(SENTINEL, read(unclaimed))
            } else {
                compose.runOnIdle {
                    restored.deliver(output)
                    restored.deliver(unclaimed)
                }
                waitText("Saved 64 × 120", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val exported = read(output)
                assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), exported.copyOf(3))
                val file = File(scope, "output.jpg").also { it.writeBytes(exported) }
                val exif = ExifInterface(file.path)
                assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
                assertEquals(DATE, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                assertEquals("Fixture Camera", exif.getAttribute(ExifInterface.TAG_MAKE))
                assertEquals("Model 4", exif.getAttribute(ExifInterface.TAG_MODEL))
                assertEquals("Fixture Author", exif.getAttribute(ExifInterface.TAG_ARTIST))
                assertEquals(EDITED_DESCRIPTION, exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
                assertEquals("Fixture Copyright", exif.getAttribute(ExifInterface.TAG_COPYRIGHT))
                assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
                try {
                    assertEquals(64, bitmap.width)
                    assertEquals(120, bitmap.height)
                    val top = bitmap.getPixel(24, 25)
                    val bottom = bitmap.getPixel(24, 94)
                    assertTrue(Color.red(top) > Color.blue(top) + 80)
                    assertTrue(Color.blue(bottom) > Color.red(bottom) + 80)
                } finally { bitmap.recycle() }
                assertArrayEquals(SENTINEL, read(unclaimed))
                assertArrayEquals(bytes, read(source))
            }
        } finally {
            journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
            listOf(source, output, unclaimed).forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            scope.deleteRecursively()
        }
    }

    @Composable
    private fun editor(context: Context, registry: FixturePicker) {
        CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides registry) {
            MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() }
        }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String, scroll: Boolean = false) {
        waitText(label)
        val action = compose.onNodeWithText(label, substring = false)
        if (scroll) action.performScrollTo()
        action.assertIsDisplayed().performClick()
    }

    private fun insert(name: String): Uri = requireNotNull(resolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-exif-" + name + "-" + UUID.randomUUID() + ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    ))

    private fun write(uri: Uri, bytes: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sourceJpeg(root: File): File {
        val fixture = File(root, "source.jpg")
        val pixels = IntArray(120 * 64) { if (it % 120 < 60) Color.RED else Color.BLUE }
        val bitmap = Bitmap.createBitmap(pixels, 120, 64, Bitmap.Config.ARGB_8888)
        try {
            fixture.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(fixture.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DATE)
            setAttribute(ExifInterface.TAG_MAKE, "Fixture Camera")
            setAttribute(ExifInterface.TAG_MODEL, "Model 4")
            setAttribute(ExifInterface.TAG_ARTIST, "Fixture Author")
            setAttribute(ExifInterface.TAG_COPYRIGHT, "Fixture Copyright")
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, ORIGINAL_DESCRIPTION)
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,2/1,3/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        return fixture
    }

    private class FixturePicker(private val source: Uri, started: Int? = null) : ActivityResultRegistryOwner {
        @Volatile var code: Int? = started
            private set
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/jpeg", intent.type)
                        code = requestCode
                        launches++
                    }
                    else -> error("Unexpected JPEG metadata test picker contract")
                }
            }
        }

        fun deliver(destination: Uri) {
            activityResultRegistry.dispatchResult(requireNotNull(code), Activity.RESULT_OK, Intent().setData(destination))
        }
    }

    private companion object {
        const val DATE = "2024:02:29 03:04:05"
        const val ORIGINAL_DESCRIPTION = "Original camera caption"
        const val EDITED_DESCRIPTION = "New export caption"
        val SENTINEL = byteArrayOf(13, 22, 37, 49)
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
