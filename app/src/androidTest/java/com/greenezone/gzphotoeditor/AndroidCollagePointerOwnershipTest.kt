package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.ui.CollagePreviewTap
import com.greenezone.gzphotoeditor.ui.CollageSection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollagePointerOwnershipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun boundaryTapUsesDownTileAndMarginTapKeepsSelection() = withCollage { initial, current ->
        val preview = rule.onNodeWithContentDescription("Photo collage preview")
        val canvas = rule.onNodeWithContentDescription("Collage canvas. Tap to hide or show tools.")
        assertSelected(second = true)

        preview.performTouchInput {
            down(center - Offset(2f, 0f))
            moveTo(center + Offset(2f, 0f))
            up()
        }
        rule.onNodeWithTag("workspace-header").assertDoesNotExist()
        canvas.performClick()
        assertSelected(second = false)

        preview.performTouchInput {
            click(center + Offset(minOf(width, height) * .24f, 0f))
        }
        rule.onNodeWithTag("workspace-header").assertDoesNotExist()
        preview.performTouchInput {
            click(center - Offset(minOf(width, height) * .47f, 0f))
        }
        rule.onNodeWithTag("workspace-header").assertIsDisplayed()
        assertSelected(second = true)

        preview.performTouchInput {
            click(center + Offset(minOf(width, height) * .24f, 0f))
        }
        rule.onNodeWithTag("workspace-header").assertDoesNotExist()
        preview.performTouchInput {
            click(center + Offset(minOf(width, height) * .24f, 0f))
        }
        rule.onNodeWithTag("workspace-header").assertIsDisplayed()
        assertSelected(second = true)
        assertUnchanged(initial, current)
    }

    @Test fun dragSecondPointerAndCancellationLeaveChromeAndSelectionIntact() = withCollage { initial, current ->
        val preview = rule.onNodeWithContentDescription("Photo collage preview")
        val header = rule.onNodeWithTag("workspace-header")
        preview.performTouchInput {
            val shift = Offset(minOf(width, height) * .24f, 0f)
            down(center + shift)
            moveTo(center - shift)
            up()
        }
        header.assertIsDisplayed()
        assertSelected(second = true)

        preview.performTouchInput {
            val shift = Offset(minOf(width, height) * .24f, 0f)
            down(0, center - shift)
            down(1, center + shift)
            up(1)
            up(0)
        }
        header.assertIsDisplayed()
        assertSelected(second = true)

        preview.performTouchInput {
            down(center - Offset(minOf(width, height) * .24f, 0f))
            cancel()
        }
        header.assertIsDisplayed()
        assertSelected(second = true)
        assertUnchanged(initial, current)
    }

    @Test fun selectedDuplicateTileKeepsItsOwnerWhileReorderedPreviewCatchesUp() {
        val releaseRender = CompletableDeferred<Unit>()
        val renderCount = AtomicInteger()
        val taps = mutableListOf<CollagePreviewTap>()
        withCollage(beforePreviewRender = {
            if (renderCount.getAndIncrement() > 0) releaseRender.await()
        }, onPreviewTap = { taps.add(it) }) { initial, current ->
            try {
                val first = rule.onNodeWithText("Photo 1")
                val second = rule.onNodeWithText("Photo 2")
                val preview = rule.onNodeWithContentDescription("Photo collage preview")
                val canvas = rule.onNodeWithContentDescription("Collage canvas. Tap to hide or show tools.")
                val header = rule.onNodeWithTag("workspace-header")
                val undo = rule.onNodeWithContentDescription("Undo")
                val redo = rule.onNodeWithContentDescription("Redo")
                val reordered = initial.copy(photos = initial.photos.reversed())
                val offset = .24f
                fun previewTileColors(): Pair<Int, Int> {
                    val pixels = preview.captureToImage().toPixelMap()
                    val x = pixels.width / 2
                    val y = pixels.height / 2
                    val shift = (minOf(pixels.width, pixels.height) * offset).toInt()
                    return pixels[x - shift, y].toArgb() to pixels[x + shift, y].toArgb()
                }
                val originalColors = previewTileColors()
                assertNotEquals(originalColors.first, originalColors.second)
                second.assertIsSelected()
                val heldSecond = requireNotNull(second.fetchSemanticsNode().config[SemanticsActions.OnClick].action)

                rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move left"))
                rule.onNodeWithText("Move left").performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText(" Updating…").fetchSemanticsNodes().isNotEmpty()
                }
                rule.runOnIdle {
                    assertEquals(reordered, current())
                    heldSecond()
                }
                first.assertIsSelected()

                fun tapRightPhoto(): CollagePreviewTap {
                    val count = rule.runOnIdle { taps.size }
                    preview.performTouchInput { click(center + Offset(minOf(width, height) * offset, 0f)) }
                    header.assertDoesNotExist()
                    canvas.performClick()
                    return rule.runOnIdle {
                        assertEquals("Expected one completed physical tap. Taps: " + taps, count + 1, taps.size)
                        taps.last()
                    }
                }

                val staleTap = tapRightPhoto()
                first.assertIsSelected()
                assertEquals(originalColors, previewTileColors())
                releaseRender.complete(Unit)
                val reorderedColors = originalColors.second to originalColors.first
                rule.waitUntil(15_000) { previewTileColors() == reorderedColors }

                val freshTap = tapRightPhoto()
                try {
                    second.assertIsSelected()
                } catch (failure: AssertionError) {
                    throw AssertionError("Fresh canvas tap: " + freshTap + "\nStale canvas tap: " + staleTap, failure)
                }
                undo.performClick()
                rule.runOnIdle { assertEquals(initial, current()) }
                first.assertIsSelected()
                redo.performClick()
                rule.runOnIdle { assertEquals(reordered, current()) }
                second.assertIsSelected()
                first.performClick()
                first.assertIsSelected()
            } finally {
                releaseRender.complete(Unit)
            }
        }
    }

    private fun assertUnchanged(initial: CollageDocument, current: () -> CollageDocument) {
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(initial, current()) }
    }

    private fun assertSelected(second: Boolean) {
        rule.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Move left"))
        val moveLeft = rule.onNodeWithText("Move left")
        if (second) moveLeft.assertIsEnabled() else moveLeft.assertIsNotEnabled()
    }

    private fun waitForPreview() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty() &&
            rule.onAllNodesWithText(" Updating…").fetchSemanticsNodes().isEmpty()
    }

    private fun withCollage(
        beforePreviewRender: suspend () -> Unit = {},
        onPreviewTap: ((CollagePreviewTap) -> Unit)? = null,
        check: (CollageDocument, () -> CollageDocument) -> Unit
    ) = withCollageTestImage(rule.activity) { image ->
        val source = image.toString()
        val initial = CollageDocument(
            photos = listOf(CollagePhoto(source), CollagePhoto(source, edits = EditDocument(grade = Grade(exposure = .5f)))),
            layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = .08f)
        )
        val activity = rule.activity
        val resolver = activity.contentResolver
        val originalBytes = requireNotNull(resolver.openInputStream(image)).use { it.readBytes() }
        val directory = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-pointer-").toFile()
        val files = File(directory, "files").apply { kotlin.check(mkdir()) }
        val cache = File(directory, "cache").apply { kotlin.check(mkdir()) }
        val storage = object : ContextWrapper(activity) {
            override fun getDataDir(): File = directory
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
        }
        val mounted = mutableStateOf(true)
        var observed = initial
        rule.setContent {
            if (mounted.value) {
                var document by remember { mutableStateOf(initial) }
                val session = remember {
                    CollageWorkspaceSession(selectedPhoto = 1, section = CollageSection.TILES)
                }
                MaterialTheme {
                    CompositionLocalProvider(LocalContext provides storage) {
                        CollageWorkspaceScreenContent(
                            document, { document = it; observed = it }, {}, {},
                            session, {}, beforePreviewRender = beforePreviewRender, onPreviewTap = onPreviewTap
                        )
                    }
                }
            }
        }
        try {
            waitForPreview()
            check(initial) { observed }
            assertArrayEquals(originalBytes, requireNotNull(resolver.openInputStream(image)).use { it.readBytes() })
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            kotlin.check(directory.deleteRecursively())
        }
    }
}

internal fun withCollageTestImage(context: Context, check: (Uri) -> Unit) {
    val root = File(context.filesDir, "collage-package-sources-v1")
    kotlin.check(root.mkdirs() || root.isDirectory)
    val file = File.createTempFile("gz-collage-gesture-", ".png", root)
    val cleanup = Closeable {
        kotlin.check(!file.exists() || file.delete()) { "Could not remove the owned Collage test image." }
    }
    cleanup.use {
        val image = FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(36, 92, 143))
            requireNotNull(context.contentResolver.openOutputStream(image, "wt")).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        check(image)
    }
}
