package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.LinkedCollageFile
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidLinkedCollageWorkflowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    @Volatile private var current = CollageDocument()

    @Test fun linkedFileUsesOneExactOriginalForTwoIndependentTilesAndAdoptsOnlyAfterRelink() {
        val media = mutableListOf<Uri>()
        val suffix = UUID.randomUUID().toString()
        fun publish(collection: Uri, name: String, mime: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        fun raster(color: Int): ByteArray = java.io.ByteArrayOutputStream().let { pixels ->
            val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(color)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, pixels))
                pixels.toByteArray()
            } finally {
                image.recycle()
            }
        }
        fun photo(label: String, data: ByteArray) =
            publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "$suffix-$label.png", "image/png", data)
        fun file(label: String, data: ByteArray) =
            publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "$suffix-$label.gzcollage", LinkedCollageFile.MIME, data)
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val name = "Linked test " + suffix.take(10)
        try {
            val redBytes = raster(Color.RED)
            val blueBytes = raster(Color.BLUE)
            val red = photo("red", redBytes)
            val copy = photo("copy", redBytes)
            val blue = photo("blue", blueBytes)
            val wrong = photo("wrong", raster(Color.GREEN))
            val sentinel = byteArrayOf(20, 81, 77)
            val occupied = file("occupied", sentinel)
            val archive = file("portable", ByteArray(0))
            val original = CollageDocument(
                photos = listOf(CollagePhoto(red.toString(), id = "tile-a"),
                    CollagePhoto(red.toString(), EditDocument(flipVertical = true), id = "tile-b"),
                    CollagePhoto(blue.toString(), id = "tile-c")),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, margin = .03f, gap = .025f)
            )
            val picker = Picker()
            current = original
            rule.setContent { mount(original, picker) }
            fun saveLinked(destination: Uri, call: Int) {
                option("Save linked collage file…")
                rule.waitUntil(30_000) { picker.exportCount == call }
                rule.runOnIdle { picker.deliver(destination) }
            }
            saveLinked(occupied, 1)
            waitFor("Choose a new, empty document for the linked collage.")
            assertArrayEquals(sentinel, bytes(occupied))
            assertEquals(original, current)
            saveLinked(archive, 2)
            waitFor("Linked collage file saved")
            val encoded = bytes(archive)
            assertTrue(encoded.isNotEmpty())
            val asText = encoded.toString(Charsets.UTF_8)
            assertFalse(asText.contains(red.toString()))
            assertFalse(asText.contains(blue.toString()))
            val parsed = LinkedCollageFile.open(context, encoded.inputStream()) {}
            assertEquals(listOf(2, 1), parsed.links.map { it.tileCount })
            assertEquals(original.layout, parsed.document.layout)
            assertEquals(original.photos.map { it.id to it.edits }, parsed.document.photos.map { it.id to it.edits })
            val tampered = encoded.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            assertThrows(IOException::class.java) { LinkedCollageFile.open(context, tampered.inputStream()) {} }

            val restored = Picker()
            current = CollageDocument()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(CollageDocument(), restored) } }
            option("Open project…")
            rule.onNodeWithText("Open linked collage file…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.importCount == 1 }
            rule.runOnIdle { restored.deliver(archive) }
            waitFor("Relink original photos")
            rule.onNodeWithText("Open linked collage", substring = false).assertIsNotEnabled()
            rule.onNodeWithText("Choose original 1…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 1 }
            rule.runOnIdle { restored.deliver(wrong) }
            waitFor("Choose the original photo with the matching bytes.")
            assertTrue(current.photos.isEmpty())
            rule.onNodeWithText("Cancel", substring = false).performClick()
            assertTrue(current.photos.isEmpty())
            option("Open project…")
            rule.onNodeWithText("Open linked collage file…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.importCount == 2 }
            rule.runOnIdle { restored.deliver(archive) }
            waitFor("Relink original photos")
            rule.onNodeWithText("Choose original 1…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 2 }
            rule.runOnIdle { restored.deliver(copy) }
            waitFor("Change photo 1…")
            rule.onNodeWithText("Choose original 2…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 3 }
            rule.runOnIdle { restored.deliver(blue) }
            waitFor("Change photo 2…")
            rule.onNodeWithText("Open linked collage", substring = false).assertIsEnabled().performClick()
            waitFor("Linked collage opened")
            val adopted = current
            assertEquals(listOf(copy, copy, blue).map(Uri::toString), adopted.photos.map { it.uri })
            assertEquals(original.photos.map { it.id to it.edits }, adopted.photos.map { it.id to it.edits })
            assertTrue(adopted.photos.all { it.sourceIdentity != null })
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save", substring = false).performClick()
            rule.waitUntil(15_000) { CollageStore.load(context, name) == adopted }
            assertArrayEquals(encoded, bytes(archive))
            assertArrayEquals(redBytes, bytes(red))
            assertArrayEquals(redBytes, bytes(copy))
            assertArrayEquals(blueBytes, bytes(blue))
            assertArrayEquals(sentinel, bytes(occupied))
        } finally {
            CollageStore.delete(context, name)
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun option(label: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun waitFor(text: String) {
        rule.waitUntil(30_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Composable private fun mount(initial: CollageDocument, picker: Picker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
            MaterialTheme {
                var document by remember { mutableStateOf(initial) }
                CollageWorkspaceScreen(document,
                    onDocument = { document = it; current = it },
                    onBack = {})
            }
        }
    }

    private class Picker : ActivityResultRegistryOwner {
        @Volatile var importCount = 0
        @Volatile var exportCount = 0
        @Volatile var sourceCount = 0
        private var code: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(code == null)
                code = requestCode
                when (contract) {
                    is ActivityResultContracts.CreateDocument -> exportCount++
                    is ActivityResultContracts.OpenDocument -> {
                        val types = input as Array<*>
                        if (types.single() == "image/*") sourceCount++ else importCount++
                    }
                    else -> error("Unexpected linked collage picker.")
                }
            }
        }

        fun deliver(uri: Uri) {
            val pending = requireNotNull(code)
            code = null
            activityResultRegistry.dispatchResult(pending, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
