package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.LinkedGifVideoFile
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidLinkedGifVideoWorkflowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    @Volatile private var current = GifDocument()

    @Test fun linkedAnimationRestoresTheExactOriginalTimingAndEditableNativeProject() =
        exercise("gif_source_timing.gif", "image/gif", isGif = true)

    @Test fun linkedVideoRestoresTheVerifiedOriginalAndReversedTimeline() =
        exercise("gif_sample_2sec_h264.mp4", "video/mp4", isGif = false)

    private fun exercise(asset: String, kind: String, isGif: Boolean) {
        val media = mutableListOf<Uri>()
        val suffix = UUID.randomUUID().toString()
        val name = "Linked GIF " + suffix.take(10)
        fun publish(collection: Uri, label: String, mime: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$suffix-$label")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        try {
            val originalBytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
            val sourceCollection = if (isGif) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val original = publish(sourceCollection, asset, kind, originalBytes)
            val matched = publish(sourceCollection, "copy-$asset", kind, originalBytes)
            val substituted = publish(sourceCollection, "substitute-$asset", kind,
                originalBytes.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
            val occupiedBytes = byteArrayOf(32, 64, 96, 7)
            val occupied = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "occupied.gzgiflink", LinkedGifVideoFile.MIME, occupiedBytes)
            val archive = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "source.gzgiflink", LinkedGifVideoFile.MIME, ByteArray(0))
            val opened = VideoGifSource.document(context, original)
            val clip = requireNotNull(opened.video)
            assertEquals(isGif, clip.isGif)
            assertTrue(clip.sourceTimesMs.size > 2)
            val fingerprint = GifVideoFingerprint(NativeWorkFiles.digest(originalBytes), originalBytes.size.toLong())
            val authored = opened.copy(video = clip.copy(reverse = true, speedPercent = 50, fingerprint = fingerprint))
            assertTrue(GifMath.valid(authored))
            val expectedDelays = GifVideoMath.frameDelaysMs(requireNotNull(authored.video))
            val expectedTimes = GifVideoMath.frameTimesMs(requireNotNull(authored.video))
            val picker = Picker()
            current = authored
            rule.setContent { mount(authored, picker) }
            fun saveLinked(uri: Uri, call: Int) {
                option("Save linked GIF project…")
                rule.waitUntil(45_000) { picker.exports == call }
                rule.runOnIdle { picker.deliver(uri) }
            }
            saveLinked(occupied, 1)
            await("Choose a new, empty document for the linked GIF project.")
            assertArrayEquals(occupiedBytes, bytes(occupied))
            assertEquals(authored, current)
            val sourceAlias = original.buildUpon().appendQueryParameter("fixture-alias", "1").build()
            assertArrayEquals(originalBytes, bytes(sourceAlias))
            val prepared = LinkedGifVideoFile.create(context, authored) {}
            requireNotNull(resolver.openOutputStream(original, "wt")).use { }
            try {
                assertEquals(0, bytes(sourceAlias).size)
                val refusal = assertThrows(IOException::class.java) { prepared.copyTo(context, sourceAlias) {} }
                assertEquals("The destination matches an original source file.", refusal.message)
                assertEquals(0, bytes(original).size)
            } finally {
                requireNotNull(resolver.openOutputStream(original, "wt")).use { it.write(originalBytes) }
            }
            saveLinked(archive, 2)
            await("Linked GIF project saved")
            val archived = bytes(archive)
            assertFalse(archived.toString(Charsets.UTF_8).contains(original.toString()))
            val recipe = LinkedGifVideoFile.open(archived.inputStream()) {}
            assertEquals(fingerprint, recipe.video?.fingerprint)
            assertEquals(expectedTimes, GifVideoMath.frameTimesMs(requireNotNull(recipe.video)))
            assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(requireNotNull(recipe.video)))
            assertThrows(IOException::class.java) {
                LinkedGifVideoFile.open(archived.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }.inputStream()) {}
            }

            val unrelated = if (isGif) {
                val independent = publish(sourceCollection, "independent-$asset", kind, originalBytes)
                VideoGifSource.document(context, independent)
            } else GifDocument()
            val restore = Picker()
            current = unrelated
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(unrelated, restore) } }
            if (isGif) {
                tap("Reverse")
                rule.waitUntil(10_000) { current.video?.reverse == true }
            }
            val beforeOpen = current

            fun openArchive(expectedCount: Int) {
                option("Open project…")
                tap("Open linked GIF project…")
                rule.waitUntil(15_000) { restore.imports == expectedCount }
                rule.runOnIdle { restore.deliver(archive) }
                await("Relink original media")
            }

            fun choose(uri: Uri, expectedCount: Int) {
                tap("Choose original…")
                rule.waitUntil(15_000) { restore.sources == expectedCount }
                rule.runOnIdle { restore.deliver(uri) }
            }

            openArchive(1)
            rule.onNodeWithText("Open linked GIF project", substring = false).assertIsNotEnabled()
            choose(substituted, 1)
            await("Choose the file with the matching original bytes and timing.")
            assertEquals(beforeOpen, current)
            rule.onNodeWithText("Open linked GIF project", substring = false).assertIsNotEnabled()
            choose(matched, 2)
            await("Change original…")
            tap("Open linked GIF project")
            if (isGif) {
                await("Save the current GIF project before leaving these edits?")
                assertEquals(beforeOpen, current)
                tap("Cancel")
                assertEquals("The dirty edit stays on the same source", beforeOpen, current)
                openArchive(2)
                choose(matched, 3)
                await("Change original…")
                tap("Open linked GIF project")
                await("Save the current GIF project before leaving these edits?")
                assertEquals(beforeOpen, current)
                tap("Discard")
            }
            await("Linked GIF project opened")
            val adopted = authored.copy(video = requireNotNull(authored.video).copy(uri = matched.toString()))
            assertEquals(adopted, current)
            assertEquals(expectedTimes, GifVideoMath.frameTimesMs(requireNotNull(current.video)))
            assertEquals(expectedDelays, GifVideoMath.frameDelaysMs(requireNotNull(current.video)))

            option("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            tap("Save")
            rule.waitUntil(25_000) { GifStore.loadNamed(context, name)?.content == adopted }
            current = GifDocument()
            val reopened = Picker()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(GifDocument(), reopened) } }
            option("Open project…")
            tap(name)
            rule.waitUntil(25_000) { current == adopted }
            assertArrayEquals(originalBytes, bytes(original))
            assertArrayEquals(originalBytes, bytes(matched))
            assertArrayEquals(archived, bytes(archive))
            assertArrayEquals(occupiedBytes, bytes(occupied))
        } finally {
            GifStore.loadNamed(context, name)?.project?.let { GifStore.deleteNamed(context, it) }
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun await(text: String) {
        rule.waitUntil(30_000) { rule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String) {
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").assertIsDisplayed().performTouchInput { click(center) }
        rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
    }

    @Composable private fun mount(initial: GifDocument, picker: Picker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
            MaterialTheme {
                var document by remember { mutableStateOf(initial) }
                VideoGifScreen(document, { document = it; current = it }, {}, {}, {})
            }
        }
    }

    private class Picker : ActivityResultRegistryOwner {
        @Volatile var imports = 0
        @Volatile var exports = 0
        @Volatile var sources = 0
        private var code: Int? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(code == null)
                code = requestCode
                when (contract) {
                    is ActivityResultContracts.CreateDocument -> exports++
                    is ActivityResultContracts.OpenDocument -> {
                        if ((input as Array<*>).single() == LinkedGifVideoFile.MIME) imports++ else sources++
                    }
                    else -> error("Unexpected linked GIF picker.")
                }
            }
        }
        fun deliver(uri: Uri) {
            val request = requireNotNull(code)
            code = null
            activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
