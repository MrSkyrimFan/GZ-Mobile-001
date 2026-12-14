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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProEffectActionDialog
import com.greenezone.gzphotoeditor.ui.ProEffectActionDialogModel
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ProActionLimitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver

    @Test
    fun fullLibraryExplainsRefusalAndFreesOnlyAnExplicitlyRemovedAction() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-action-limit-").toFile()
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
            val priorName = "Action limit prior"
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
            val supported = List(ProActionLibrary.MAX_ACTIONS - 1) { index ->
                library.save("Stored " + index.toString().padStart(2, '0'),
                    ProPhotoOpacityActionPattern(.75f))
            }
            val removable = supported.first()
            val actionFolder = File(folder, "pro-actions-v1")
            val opaque = File(actionFolder, id(90) + ".json")
            // A recognized first step must never run when the second step is unsupported.
            val opaqueBytes = JSONObject().put("version", 17).put("id", id(90)).put("name", "Future pair")
                .put("steps", JSONArray()
                    .put(JSONObject().put("type", "setPhotoBlendMode").put("blend", "MULTIPLY"))
                    .put(JSONObject().put("type", "futureOpacity").put("opacityBits", .5f.toRawBits())))
                .toString().toByteArray(Charsets.UTF_8)
            opaque.writeBytes(opaqueBytes)
            val originalEntries = library.read()
            assertEquals(64, originalEntries.size)
            assertEquals(1, originalEntries.filterIsInstance<ProActionLibraryEntry.Unavailable>().size)
            val originalRecords = originalEntries.associate { entry ->
                entry.id to File(actionFolder, entry.id + ".json").readBytes()
            }

            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = document.value, onDocument = { document.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it }
                        )
                    }
                }
            }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            fun openActions() {
                tag("pro-effect-actions-open")
                waitText("Saved actions is full (64).")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-effect-action-" + id(90)) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithTag("pro-effect-action-limit-help").performScrollTo().assertTextEquals(
                    "Select an available action and use Remove saved action to make room. Your Pro document is kept."
                )
                rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsNotEnabled()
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
                assertArrayEquals(opaqueBytes, opaque.readBytes())
                originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
            }

            tag("pro-effect-action-" + id(90))
            waitText("Step 2 · Photo opacity: This saved action contains an unsupported step.")
            rule.onNodeWithTag("pro-effect-action-unavailable-help").performScrollTo().assertTextEquals(
                "This action cannot be applied. It remains in Saved actions; your Pro document is unchanged."
            )
            rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
            rule.onNodeWithText("Remove saved action…").assertDoesNotExist()
            assertEquals(originalEntries, library.read())
            assertProjectKept()
            touch("Close")
            rule.onNodeWithTag("pro-effect-actions-dialog").assertDoesNotExist()
            assertProjectKept()

            openActions()
            tag("pro-effect-action-" + removable.id)
            waitText("Set opacity on the selected photo.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            touch("Remove saved action…", scroll = true)
            waitText("Remove " + removable.name + " from Saved actions?")
            touch("Cancel")
            waitText("Saved actions")
            assertEquals(originalEntries, library.read())
            originalRecords.forEach { (identity, original) ->
                assertArrayEquals(original, File(actionFolder, identity + ".json").readBytes())
            }
            assertProjectKept()
            touch("Remove saved action…", scroll = true)
            waitText("Remove " + removable.name + " from Saved actions?")
            touch("Remove action")
            rule.waitUntil(15_000) { library.read().size == ProActionLibrary.MAX_ACTIONS - 1 }
            waitText("Saved actions")
            rule.onNodeWithTag("pro-effect-action-limit").assertDoesNotExist()
            assertFalse(File(actionFolder, removable.id + ".json").exists())
            rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsEnabled()
            assertProjectKept()

            tag("pro-effect-action-save-open")
            waitText("Save effect action")
            val savedName = "Fresh action"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(savedName)
            touch("Save action")
            waitText("These layers already use these ordered effects.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val saved = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == savedName }.action
            assertEquals(ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
                listOf(ProPortableEffect.from(effect))), saved.pattern)
            assertEquals(ProActionLibrary.MAX_ACTIONS, library.read().size)
            assertTrue(library.read().none { it.id == removable.id })
            originalRecords.filterKeys { it != removable.id }.forEach { (identity, original) ->
                assertArrayEquals(original, File(actionFolder, identity + ".json").readBytes())
            }
            touch("Close")
            assertProjectKept()
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun unavailableOnlyLibraryExplainsWhyNoActionCanBeRemoved() {
        val entries = List(ProActionLibrary.MAX_ACTIONS) { index ->
            ProActionLibraryEntry.Unavailable(id(200 + index), "Unavailable " + index,
                "This saved action uses a newer or unsupported version.")
        }
        val pattern = ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
            listOf(ProPortableEffect(ProPixelEffect.INVERT, 1f, 255, true)))
        var events = 0
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ProEffectActionDialog(ProEffectActionDialogModel(
                    entries = entries, selection = entries.first().id,
                    capture = ProActionCapture.Ready(pattern), targetNames = listOf("Selected photo")
                )) { events++ }
            }
        }
        rule.onNodeWithTag("pro-effect-action-limit").performScrollTo()
            .assertTextEquals("Saved actions is full (64).")
        rule.onNodeWithTag("pro-effect-action-limit-help").performScrollTo().assertTextEquals(
            "All saved actions are unavailable. They are kept, and none can be removed here to free a slot."
        )
        rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Remove saved action…").assertDoesNotExist()
        rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
        assertEquals(0, events)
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

    private fun touch(value: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(number: Int) = "64000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
