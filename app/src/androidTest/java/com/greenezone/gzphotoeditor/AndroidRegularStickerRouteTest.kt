package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog

@RunWith(AndroidJUnit4::class)
class AndroidRegularStickerRouteTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun actualStickerLayersKeepStableIdentityThroughUndoNamedReopenAndPngExport() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val input = fixture.media("source", original)
            val sentinel = byteArrayOf(28, 95, 11, 6)
            val output = fixture.media("output", sentinel)
            var committed: EditDocument? = null
            var oldOwner: String? = null
            val pickers = Pickers(input)
            withActivity(fixture, pickers) {
                option("New Photo")
                val start = awaitRegular(fixture) { it.uri == input }
                oldOwner = start.ownerId
                selectStickers()
                add("avocado", "1f951")
                val single = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers.size == 1 }
                val avocado = single.document.creative.stickers.single()
                assertEquals(RegularStickerRef("fluent-3d-v1", "1f951"), avocado.artwork)
                assertEquals(AVOCADO_SHA, avocado.pngSha256)
                assertTrue(single.history.undo.single().creative.stickers.isEmpty())

                add("blueberries", "1fad0")
                val pair = awaitRegular(fixture) { it.ownerId == start.ownerId && it.document.creative.stickers.size == 2 }
                val other = pair.document.creative.stickers.last()
                assertEquals(RegularStickerRef("fluent-3d-v1", "1fad0"), other.artwork)
                action(5, "Move sticker down")
                val ordered = awaitRegular(fixture) { it.document.creative.stickers.map { layer -> layer.id } ==
                    listOf(other.id, avocado.id) }
                action(4, "Duplicate sticker")
                val duplicate = awaitRegular(fixture) { it.document.creative.stickers.size == 3 }
                val copied = duplicate.document.creative.stickers.last()
                assertNotEquals(other.id, copied.id)
                assertEquals(other.artwork, copied.artwork)
                assertEquals(other.pngSha256, copied.pngSha256)
                action(7, "Delete sticker")
                awaitRegular(fixture) { it.document == ordered.document }
                pressHistory("Undo")
                awaitRegular(fixture) { it.document == duplicate.document }
                pressHistory("Redo")
                awaitRegular(fixture) { it.document == ordered.document }

                compose.onNodeWithTag("regular-sticker-layers").performScrollToIndex(2)
                tap("Sticker 2")
                action(2, "Flip horizontally")
                awaitRegular(fixture) { state ->
                    state.document.creative.stickers.lastOrNull()?.let { part ->
                        part.id == avocado.id && part.flipHorizontal
                    } == true
                }
                action(0, "Rotate")
                setProgress("Sticker rotation", 28f)
                val rotated = awaitRegular(fixture) { it.document.creative.stickers.lastOrNull()?.rotation == 28f }
                action(1, "Opacity")
                setProgress("Sticker opacity", .84f)
                val final = awaitRegular(fixture) { it.document.creative.stickers.lastOrNull()?.opacity == .84f }
                assertEquals(rotated.document, final.history.undo.last())
                committed = final.document
                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(final.document, saved.content.document)
                awaitRegular(fixture) { it.savedRef == saved.project && it.clean == final.document }
            }

            val coldPickers = Pickers(input)
            val expected = requireNotNull(committed)
            withActivity(fixture, coldPickers) {
                val cold = awaitRegular(fixture) { it.uri == input && it.savedRef != null && it.document == expected }
                assertEquals(oldOwner, cold.ownerId)
                option("Open project…")
                tap(PROJECT)
                tap("Open project")
                awaitRegular(fixture) { it.uri == input && it.ownerId != cold.ownerId && it.document == expected }
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) { coldPickers.output != null }
                assertArrayEquals(sentinel, fixture.read(output))
                compose.runOnIdle { coldPickers.destination(output) }
                waitText("Saved 320 × 320", substring = true)
                val pixels = fixture.read(output)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
                try {
                    assertEquals(BASE, bitmap.getPixel(35, 35))
                    val center = bitmap.getPixel(160, 160)
                    assertTrue(Color.red(center) > Color.blue(center))
                } finally { bitmap.recycle() }
            }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    @Test fun selectedCollageChildAndProCompatibilityKeepTheSameExactStickerArtwork() {
        Fixture(target).use { fixture ->
            val original = originalPng()
            val input = fixture.media("shared-source", original)
            val tile = CollagePhoto(input.toString())
            val sibling = CollagePhoto(input.toString())
            val finished = AtomicReference<CollagePhoto?>()
            withActivity(fixture, Pickers(input), tile, { finished.set(it) }) {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
                selectStickers()
                add("avocado", "1f951")
                val chosen = compose.onNodeWithTag("regular-sticker-layers")
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Sticker 1").fetchSemanticsNodes().isNotEmpty() }
                chosen.performScrollToIndex(1)
                tap("Done")
                compose.waitUntil(15_000) { finished.get() != null }
            }
            val edited = requireNotNull(finished.get())
            assertEquals(tile.id, edited.id)
            assertEquals(tile.uri, edited.uri)
            assertEquals(AVOCADO_SHA, edited.edits.creative.stickers.single().pngSha256)
            val document = CollageDocument(listOf(edited, sibling), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f, cornerRadius = 0f))
            assertTrue(CollageStore.save(fixture.storage, "Sticker tile fixture", document))
            val reopened = requireNotNull(CollageStore.loadNamed(fixture.storage, "Sticker tile fixture")).content
            assertEquals(document, reopened)
            assertTrue(reopened.photos[1].edits.creative.stickers.isEmpty())
            val collage = CollageSourceSnapshots(fixture.storage).use { snapshots ->
                runBlocking { snapshots.render(reopened, 640, 320, preview = false) {} }
            }
            try {
                assertEquals(BASE, collage.getPixel(480, 160))
                assertEquals(BASE, collage.getPixel(40, 40))
                assertTrue(Color.red(collage.getPixel(160, 160)) > Color.blue(collage.getPixel(160, 160)))
            } finally { collage.recycle() }

            val pro = ProDocument(layers = listOf(ProLayer(input.toString(), edits = edited.edits)),
                background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(320, 320))
            val linkedPixels = ProRaster.renderBoundSources(fixture.storage, pro, 320, 320, preview = false)
            try {
                val center = linkedPixels.getPixel(160, 160)
                assertTrue(Color.red(center) > Color.blue(center))
            } finally { linkedPixels.recycle() }
            assertArrayEquals(original, fixture.read(input))
        }
    }

    private fun withActivity(
        fixture: Fixture, pickers: Pickers, tile: CollagePhoto? = null,
        done: ((CollagePhoto) -> Unit)? = null, test: () -> Unit
    ) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { workspace(fixture.isolated(activity), pickers, tile, done) }
            }
            test()
        }
    }

    @Composable
    private fun workspace(context: Context, pickers: Pickers, tile: CollagePhoto?, done: ((CollagePhoto) -> Unit)?) {
        CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides pickers) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PhotoEditorScreen(initialCollagePhoto = tile, onDoneCollagePhoto = done, recoverStandaloneRegular = tile == null)
            }
        }
    }

    private fun add(query: String, id: String) {
        tap("+ Add sticker")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("regular-sticker-query").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("regular-sticker-query").performTextInput(query)
        val ready = hasTestTag("regular-sticker-" + id) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(ready).performClick()
    }

    private fun selectStickers() {
        compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Stickers"))
        tap("Stickers")
    }

    private fun action(index: Int, label: String) {
        compose.onNodeWithTag("regular-sticker-layer-actions").performScrollToIndex(index)
        tap(label)
    }

    private fun setProgress(label: String, value: Float) {
        compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
    }

    private fun pressHistory(label: String) = compose.onNodeWithContentDescription(label).performClick()

    private fun option(label: String) {
        tap("Options")
        tap(label)
    }

    private fun tap(label: String) {
        val command = hasText(label) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(command).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(command).performClick()
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitRegular(fixture: Fixture, predicate: (NativeRegularState) -> Boolean): NativeRegularState {
        var found: NativeRegularState? = null
        compose.waitUntil(15_000) {
            val regular = runBlocking {
                val catalog = (fixture.store.recover() as? NativeWorkResult.Ok)?.value
                val active = catalog?.active?.ref ?: return@runBlocking null
                (fixture.store.load(active) as? NativeWorkResult.Ok)?.value?.state?.regular
            }
            found = regular?.takeIf(predicate)
            found != null
        }
        return requireNotNull(found)
    }

    private class Fixture(private val base: Context) : Closeable {
        private val root = Files.createTempDirectory(base.cacheDir.toPath(), "regular-sticker-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val prefs = mutableSetOf<String>()
        private val uris = mutableListOf<Uri>()
        private val resolver = base.contentResolver
        val storage = isolated(base)
        val store = NativeWorkStore(storage)

        fun isolated(context: Context) = object : ContextWrapper(context) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val isolatedName = root.name + "-" + name
                synchronized(prefs) { prefs += isolatedName }
                return super.getSharedPreferences(isolatedName, mode)
            }
        }

        fun media(role: String, bytes: ByteArray): Uri {
            val item = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-sticker-" + role + "-" + UUID.randomUUID() + ".png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            uris += item
            requireNotNull(resolver.openOutputStream(item, "wt")).use { it.write(bytes) }
            return item
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        override fun close() {
            uris.forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { base.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private class Pickers(private val source: Uri) : ActivityResultRegistryOwner {
        @Volatile var output: Int? = null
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
                        assertEquals("image/png", intent.type)
                        output = requestCode
                    }
                    else -> error("Unexpected picker: " + contract.javaClass.name)
                }
            }
        }

        fun destination(uri: Uri) {
            val selected = requireNotNull(output)
            output = null
            activityResultRegistry.dispatchResult(selected, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private companion object {
        const val PROJECT = "Edited sticker fixture"
        const val AVOCADO_SHA = "526f16895dee591111aa502e6a07e3a8cd6262b4189be7f670c82a76e702f4d2"
        val BASE = Color.rgb(28, 48, 170)

        fun originalPng(): ByteArray = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(BASE)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally { bitmap.recycle() }
        }.toByteArray()
    }
}
