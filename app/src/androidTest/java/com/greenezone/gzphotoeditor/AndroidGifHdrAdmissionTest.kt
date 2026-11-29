package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.ui.GifMakerScreen
import java.io.OutputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The pinned AVDs lack a Main 10 decoder; both actual source picker attempts must preserve old work. */
@RunWith(AndroidJUnit4::class)
class AndroidGifHdrAdmissionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver

    @Test fun rejectedHdrPickerKeepsTheUnsavedPhotoTimelineForPqAndHlg() {
        val media = mutableListOf<Uri>()
        fun insert(collection: Uri, extension: String, mime: String, write: (OutputStream) -> Unit): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-hdr-gif-admission-" + UUID.randomUUID() + extension)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun photo(color: Int, hold: Int): GifPhotoFrame {
            val uri = insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ".png", "image/png") { output ->
                val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { bitmap.recycle() }
            }
            return GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), hold)
        }
        fun contents(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        var request = 0
        var launches = 0
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.PickVisualMedia)
                    launches++
                    request = requestCode
                }
            }
        }
        val mounted = mutableStateOf(true)
        try {
            val track = GifPhotoTrack(listOf(photo(Color.RED, 210), photo(Color.BLUE, 470)))
            val original = GifDocument(frames = track.frames.map { it.uri }, photoTrack = track)
            val selected = mutableStateOf(original)
            val inputBytes = original.frames.map { bytesAt -> contents(Uri.parse(bytesAt)) }
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    GifMakerScreen(selected.value, { selected.value = it }, {}, {})
                }
            }
            tap("Timing")
            tap("Reverse")
            val protected = original.copy(photoDirection = GifPhotoDirection.REVERSE)
            rule.runOnIdle { assertEquals(protected, selected.value) }
            val sources = listOf("pq10" to MediaFormat.COLOR_TRANSFER_ST2084,
                "hlg10" to MediaFormat.COLOR_TRANSFER_HLG)
            for ((step, source) in sources.withIndex()) {
                val (name, transfer) = source
                val incoming = insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ".mp4", "video/mp4") { output ->
                    instrumentation.context.assets.open("gif-hdr/" + name + ".mp4").use { it.copyTo(output) }
                }
                val before = NamedProjectIdentity.version(contents(incoming))
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, incoming, null)
                    val format = (0 until extractor.trackCount).map(extractor::getTrackFormat).single {
                        it.getString(MediaFormat.KEY_MIME) == "video/hevc"
                    }
                    assertEquals(transfer, format.getInteger(MediaFormat.KEY_COLOR_TRANSFER))
                    assertEquals(MediaFormat.COLOR_STANDARD_BT2020, format.getInteger(MediaFormat.KEY_COLOR_STANDARD))
                } finally { extractor.release() }
                rule.onNodeWithTag("workspace-options").performClick()
                tap("Open video…")
                rule.onNode(hasText("Discard") and hasAnyAncestor(isDialog())).performClick()
                rule.waitUntil(15_000) { launches == step + 1 }
                rule.runOnIdle {
                    picker.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(incoming))
                }
                rule.waitUntil(22_000) {
                    rule.onAllNodesWithText("This device could not decode the HDR video for GIF.",
                        substring = true).fetchSemanticsNodes().isNotEmpty() &&
                        rule.onAllNodes(hasContentDescription("Undo") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                rule.runOnIdle { assertEquals(protected, selected.value) }
                rule.onNodeWithContentDescription("Undo").assertIsEnabled()
                assertEquals(before, NamedProjectIdentity.version(contents(incoming)))
                assertEquals(original.frames, selected.value.frames)
                original.frames.forEachIndexed { index, uri ->
                    assertArrayEquals(inputBytes[index], contents(Uri.parse(uri)))
                }
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(original, selected.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(protected, selected.value) }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }
}
