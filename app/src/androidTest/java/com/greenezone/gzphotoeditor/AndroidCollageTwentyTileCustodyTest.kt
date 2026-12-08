package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageTwentyTileCustodyTest {
    @get:Rule val rule = createComposeRule()

    @Test fun twentyVerifiedDuplicateTilesKeepTheirOwnPixelsThroughNamedOpenMoveAndUndo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "collage-twenty-owned-").toFile()
        val isolated = object : ContextWrapper(context) { override fun getFilesDir(): File = folder }
        val resolver = context.contentResolver
        val original = png()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-collage-duplicates-" + UUID.randomUUID() + ".png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(original) }
            val source = ProMaskSourceRef(sha(original), original.size.toLong(), ProPixelSize(32, 32))
            val colors = List(20) { i -> Color.rgb(31 + i * 9, 79 + i * 4, 216 - i * 6) }
            val entries = colors.map { rgb ->
                CollagePhoto(uri.toString(), EditDocument(creative = CreativeDocument(
                    shapes = listOf(ShapeOverlay(color = rgb, filled = true))
                )), sourceIdentity = source)
            }
            val name = "Twenty separate edits"
            val collage = CollageDocument(entries, CollageLayout(gap = 0f, margin = 0f, cornerRadius = 0f))
            assertEquals(20, entries.map { it.id }.toSet().size)
            assertTrue(CollageStore.save(isolated, name, collage))
            val published = requireNotNull(CollageStore.loadNamed(isolated, name))
            assertEquals(collage, published.content)

            var observed = CollageDocument()
            rule.setContent {
                val host = LocalContext.current
                val storage = remember(host) { object : ContextWrapper(host) {
                    override fun getFilesDir(): File = folder
                } }
                var current by remember { mutableStateOf(observed) }
                CompositionLocalProvider(LocalContext provides storage) {
                    CollageWorkspaceScreen(current, { current = it; observed = it }, {})
                }
            }
            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithText("Open project…").performClick()
            rule.waitUntil(15_000) { rule.onAllNodesWithText(name, substring = false).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(name, substring = false).performClick()
            rule.onNodeWithText("Open", substring = false).performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
            }
            val opened = rule.runOnIdle { observed }
            assertEquals(collage, opened)
            assertRendered(isolated, opened, colors)

            rule.onNodeWithText("Photos", substring = false).performClick()
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move right"))
            rule.onNodeWithText("Move right", substring = false).performClick()
            val moved = rule.runOnIdle { observed }
            assertEquals(listOf(entries[1], entries[0]) + entries.drop(2), moved.photos)
            assertRendered(isolated, moved, listOf(colors[1], colors[0]) + colors.drop(2))

            rule.onNodeWithContentDescription("Undo").performClick()
            val undone = rule.runOnIdle { observed }
            assertEquals(collage, undone)
            assertRendered(isolated, undone, colors)
            assertEquals(published, CollageStore.loadNamed(isolated, name))

            fun choose(dock: String, label: String) {
                val matcher = hasText(label, substring = false) and hasClickAction()
                rule.onNodeWithTag(dock).performScrollToNode(matcher)
                rule.onNode(matcher and hasAnyAncestor(hasTestTag(dock)))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            val originalBackground = Color.rgb(24, 28, 128)
            val editedBackground = Color.rgb(24, 28, 77)
            assertRendered(isolated, undone, colors, List(20) { originalBackground })
            choose("collage-photos", "Photo 1")
            choose("collage-tile-actions", "Edit selected")
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
            choose("photo-tools", "Curves")
            rule.onNodeWithText("Blue", substring = false).assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithContentDescription("Adjust Blue • Mid", substring = false)
                .assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.3f)) }

            val firstTile = entries.first()
            val grade = firstTile.edits.grade
            val editedTile = firstTile.copy(edits = firstTile.edits.copy(
                grade = grade.copy(blueCurve = grade.blueCurve.change(2, .3f))
            ))
            val applied = collage.copy(photos = listOf(editedTile) + entries.drop(1))
            val done = rule.onNode(hasText("Done", substring = false) and isEnabled() and hasClickAction())
            rule.waitUntil(20_000) {
                CollageChildRecoveryStore.read(isolated).draft?.child?.edits == editedTile.edits && done.isDisplayed()
            }
            done.performTouchInput { click(center) }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty() }
            assertEquals(applied, rule.runOnIdle { observed })
            assertRendered(isolated, applied, colors, List(20) { if (it == 0) editedBackground else originalBackground })

            choose("collage-tile-actions", "Move right")
            val appliedAndMoved = applied.copy(photos = listOf(entries[1], editedTile) + entries.drop(2))
            assertEquals(appliedAndMoved, rule.runOnIdle { observed })
            rule.onNodeWithTag("collage-photos").performScrollToNode(hasText("Photo 2", substring = false))
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            val movedColors = listOf(colors[1], colors[0]) + colors.drop(2)
            val movedBackgrounds = List(20) { if (it == 1) editedBackground else originalBackground }
            assertRendered(isolated, appliedAndMoved, movedColors, movedBackgrounds)

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertEquals(applied, rule.runOnIdle { observed })
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            assertEquals(appliedAndMoved, rule.runOnIdle { observed })
            assertRendered(isolated, appliedAndMoved, movedColors, movedBackgrounds)
            assertEquals(published, CollageStore.loadNamed(isolated, name))
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
            folder.deleteRecursively()
        }
    }

    private fun assertRendered(
        context: ContextWrapper, document: CollageDocument, expected: List<Int>, backgrounds: List<Int>? = null
    ) {
        runBlocking {
            CollageSourceSnapshots(context).use { frames ->
                val bitmap = frames.render(document, 500, 500, preview = false) {}
                try {
                    expected.forEachIndexed { i, color ->
                        val x = i % 5 * 100 + 50
                        val y = i / 5 * 125 + 62
                        assertEquals("Independent output for tile ${i + 1}", color, bitmap.getPixel(x, y))
                        backgrounds?.let {
                            val outsideShape = bitmap.getPixel(i % 5 * 100 + 8, i / 5 * 125 + 12)
                            assertEquals("Independent Develop output for tile ${i + 1}", it[i], outsideShape)
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun png(): ByteArray {
        val surface = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            surface.eraseColor(Color.rgb(24, 28, 128))
            ByteArrayOutputStream().also {
                check(surface.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally {
            surface.recycle()
        }
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
