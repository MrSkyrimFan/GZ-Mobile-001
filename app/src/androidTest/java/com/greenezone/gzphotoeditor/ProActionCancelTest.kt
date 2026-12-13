package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ProActionCancelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver

    @Test
    fun staleSaveCancelAndLibraryCloseKeepTheNewDraftUntilItsOwnCancel() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-action-cancel-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        val mounted = mutableStateOf(true)
        try {
            val firstUri = source(owned, Color.RED)
            val secondUri = source(owned, Color.BLUE)
            val originals = owned.associateWith(::bytes)
            val firstBase = image(1, "Selected photo", firstUri, .25f)
            val effect = ProEffectInstance(id(20), ProPixelEffect.INVERT)
            val first = firstBase.copy(blend = ProBlend.SCREEN, opacity = .8f,
                effectStack = ProEffectStack(requireNotNull(firstBase.effectOwner()), listOf(effect)))
            val second = image(2, "Sibling photo", secondUri, .75f)
            val current = ProDocument(listOf(first, second), background = ProBackground.TRANSPARENT,
                canvasSize = ProPixelSize(64, 64))
            assertTrue(ProMath.valid(current))
            val priorName = "Action cancel prior"
            assertTrue(ProStore.save(storage, priorName, current))
            val prior = requireNotNull(ProStore.loadNamed(storage, priorName))
            assertEquals(priorName, prior.project.name)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val before = current.copy(layers = listOf(first.copy(opacity = 1f), second))
            val after = current.copy(layers = listOf(first.copy(opacity = .5f), second))
            val history = ProHistory(
                undo = listOf(ProHistoryEntry(before, resetDocument = before, saveTarget = target)),
                redo = listOf(ProHistoryEntry(after, resetDocument = before, saveTarget = target))
            )
            val document = mutableStateOf(current)
            val session = mutableStateOf(ProWorkspaceSession(
                documentEstablished = true, selectedLayer = 0, history = history,
                resetDocument = before, entryDocument = current, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2
            ))
            val library = ProActionLibrary(folder)
            val existing = library.save("Kept opacity", ProPhotoOpacityActionPattern(.75f))
            val existingFile = File(File(folder, "pro-actions-v1"), existing.id + ".json")
            val existingBytes = existingFile.readBytes()
            val originalEntries = library.read()
            var backCalls = 0

            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = document.value, onDocument = { document.value = it },
                            onBack = { backCalls++ }, onSwitch = {},
                            session = session.value, onSession = { session.value = it }
                        )
                    }
                }
            }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            fun openActions() {
                tag("pro-effect-actions-open")
                waitText("Saved actions")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-effect-action-" + existing.id) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            openActions()
            val protected = rule.runOnIdle { session.value }
            assertEquals(history, protected.history)
            assertEquals(1, protected.history.undo.size)
            assertEquals(1, protected.history.redo.size)
            fun assertProjectKept() {
                val now = rule.runOnIdle { document.value to session.value }
                assertEquals(current, now.first)
                assertEquals(protected.history, now.second.history)
                assertEquals(protected.selectedLayer, now.second.selectedLayer)
                assertEquals(protected.contentRevision, now.second.contentRevision)
                assertEquals(protected.sourceRevision, now.second.sourceRevision)
                assertEquals(protected.saveTarget, now.second.saveTarget)
                assertEquals(prior, ProStore.loadNamed(storage, priorName))
                assertArrayEquals(existingBytes, existingFile.readBytes())
                originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
                assertEquals(0, rule.runOnIdle { backCalls })
            }
            fun assertLibraryKept() {
                assertEquals(originalEntries, library.read())
                assertProjectKept()
            }
            fun assertDraftName(name: String) {
                val field = rule.onNodeWithTag("pro-effect-action-name").assertIsDisplayed()
                assertEquals(name, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            fun openDraft(name: String) {
                tag("pro-effect-action-save-open")
                waitText("Save effect action")
                rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(name)
                assertDraftName(name)
            }
            fun assertDraft(name: String) {
                rule.onNodeWithText("Save effect action").assertIsDisplayed()
                assertDraftName(name)
                rule.onNodeWithText("Save action").assertIsEnabled()
                assertLibraryKept()
            }
            fun assertLibraryOpen() {
                waitText("Saved actions")
                rule.onNodeWithTag("pro-effect-action-name").assertDoesNotExist()
                rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsEnabled()
                assertLibraryKept()
            }
            fun retainedClick(label: String): () -> Boolean = requireNotNull(
                rule.onNodeWithText(label, substring = false).fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action
            )

            val oldOuterClose = retainedClick("Close")
            openDraft("Draft alpha")
            val oldDraftCancel = retainedClick("Cancel")
            touch("Cancel")
            assertLibraryOpen()
            openDraft("Draft beta")
            rule.runOnIdle { oldDraftCancel() }
            assertDraft("Draft beta")
            rule.runOnIdle { oldOuterClose() }
            assertDraft("Draft beta")
            touch("Cancel")
            assertLibraryOpen()

            openDraft("Draft gamma")
            // Exercise the host's current Back route, separately from the dialog button callbacks.
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            assertLibraryOpen()
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithTag("pro-effect-actions-dialog").assertDoesNotExist()
            rule.onNodeWithTag("pro-effect-actions-open").performScrollTo().assertIsEnabled()
            assertLibraryKept()

            openActions()
            val savedName = "Cancel control"
            openDraft(savedName)
            touch("Save action")
            waitText("These layers already use these ordered effects.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val saved = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == savedName }.action
            assertEquals(ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
                listOf(ProPortableEffect.from(effect))), saved.pattern)
            assertEquals(originalEntries.size + 1, library.read().size)
            assertEquals(originalEntries, library.read().filter { it.id != saved.id })
            touch("Close")
            rule.onNodeWithTag("pro-effect-actions-dialog").assertDoesNotExist()
            assertProjectKept()
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun source(owned: MutableList<Uri>, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz3-" + System.nanoTime() + ".png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally { image.recycle() }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun image(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .375f,
            layerId = id(number)), ProPixelSize(64, 64), placementId = id(500 + number))

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun tag(value: String) {
        rule.onNodeWithTag(value).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun touch(value: String) {
        rule.onNodeWithText(value).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(number: Int) = "65000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
