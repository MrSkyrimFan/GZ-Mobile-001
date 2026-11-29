package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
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
class AndroidProEffectActionRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver

    private class Work(source: ProDocument) {
        val document = mutableStateOf(source)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = source, resetDocument = source))
        val mounted = mutableStateOf(true)
    }

    @Test
    fun savedOrderedActionReplaysAcrossAnotherNamedDocumentWithExactTargetsPixelsAndSingleUndo() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-effect-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(76, 62, 90))
            val midUri = source(owned, Color.rgb(128, 128, 128))
            val darkUri = source(owned, Color.rgb(17, 17, 17))
            val originals = mapOf(donorUri to bytes(donorUri), midUri to bytes(midUri), darkUri to bytes(darkUri))
            val artboard = ProPixelSize(64, 64)
            val donor = image(1, "Donor photo", donorUri, .5f, .8f)
            val invert = ProEffectInstance(id(11), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, .75f)
            val donorDoc = ProDocument(listOf(donor.copy(effectStack = ProEffectStack(requireNotNull(donor.effectOwner()),
                listOf(invert, threshold)))), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val mid = image(2, "Midtones", midUri, .25f, .375f)
            val dark = image(3, "Shadows", darkUri, .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Unselected marker", layerId = id(4),
                x = .5f, y = .15f, scale = .5f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)
                ))))
            val destination = ProDocument(listOf(mid, dark, marker), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            assertTrue(ProStore.save(storage, "Independent action target", destination))
            val work = Work(donorDoc)
            route = work
            val unknownDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val opaque = File(unknownDirectory, id(70) + ".json")
            val opaqueBytes = JSONObject().put("version", 1).put("id", id(70))
                .put("name", "Future geometry action")
                .put("steps", JSONArray().put(JSONObject().put("type", "perspective"))).toString().toByteArray(Charsets.UTF_8)
            opaque.writeBytes(opaqueBytes)

            mount(work, storage)
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            waitText("Saved actions")
            tag("pro-effect-action-${id(70)}")
            waitText("This saved action contains an unsupported step.")
            tag("pro-effect-action-save-open")
            waitText("Save effect action")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Studio contrast")
            touch("Save action")
            waitText("These layers already use these ordered effects.")
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(listOf(ProPortableEffect.from(invert), ProPortableEffect.from(threshold)), action.pattern.effects)
            assertEquals(ProEffectScope.LAYER_CONTENT, action.pattern.scope)
            val savedBytes = File(unknownDirectory, action.id + ".json").readText(Charsets.UTF_8)
            assertFalse(savedBytes.contains(donorUri.toString()))
            assertFalse(savedBytes.contains(invert.id))
            assertFalse(savedBytes.contains(threshold.id))
            assertArrayEquals(opaqueBytes, opaque.readBytes())
            assertEquals(donorDoc, rule.runOnIdle { work.document.value })
            touch("Close")

            option("Open project…")
            touch("Independent action target", scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(listOf(Color.rgb(128, 128, 128), Color.rgb(17, 17, 17), Color.BLUE),
                samples(storage, destination))

            selectBoth()
            tag("pro-effect-actions-multi")
            waitText("Saved actions")
            tag("pro-effect-action-${action.id}")
            waitText("Replace ordered effects on 2 of 2 selected layers.")
            waitText("Midtones · 0 → 2 effects")
            waitText("Shadows · 0 → 2 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val result = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, result.second.undo.size)
            assertEquals(destination, result.second.undo.last().document)
            assertSame(before.first.layers.last(), result.first.layers.last())
            assertEquals(destination.layers.take(2), result.first.layers.take(2).map { it.copy(effectStack = null) })
            val authored = result.first.layers.take(2).flatMap { requireNotNull(it.effectStack).effects }
            assertEquals(4, authored.map { it.id }.toSet().size)
            assertTrue(authored.none { it.id == invert.id || it.id == threshold.id || it.maskId != null })
            assertEquals(listOf(Color.BLACK, Color.WHITE, Color.BLUE), samples(storage, result.first))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            assertEquals(listOf(Color.rgb(128, 128, 128), Color.rgb(17, 17, 17), Color.BLUE),
                samples(storage, rule.runOnIdle { work.document.value }))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == result.first }
            val redoHistory = rule.runOnIdle { work.session.value.history }
            selectBoth()
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("These layers already use these ordered effects.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            touch("Close")
            assertEquals(redoHistory, rule.runOnIdle { work.session.value.history })
            assertEquals(result.first, rule.runOnIdle { work.document.value })
            assertArrayEquals(opaqueBytes, opaque.readBytes())
            originals.forEach { (uri, source) -> assertArrayEquals(source, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun mount(work: Work, storage: Context) {
        rule.setContent {
            if (work.mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ProWorkspaceScreenContent(
                        document = work.document.value, onDocument = { work.document.value = it },
                        onBack = {}, onSwitch = {}, session = work.session.value, onSession = { work.session.value = it }
                    )
                }
            }
        }
    }

    private fun selectBoth() {
        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-layer-1")
    }

    private fun source(owned: MutableList<Uri>, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-action-${System.nanoTime()}.png")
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

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun image(n: Int, name: String, uri: Uri, x: Float, scale: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = scale, layerId = id(n)),
            ProPixelSize(64, 64), placementId = id(500 + n))

    private fun samples(storage: Context, doc: ProDocument): List<Int> {
        val image = ProRaster.renderBoundSources(storage, doc, 64, 64, preview = false)
        try {
            return listOf(image.getPixel(16, 32), image.getPixel(48, 32), image.getPixel(32, 10))
        } finally { image.recycle() }
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label).assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String, scroll: Boolean = true) {
        val item = rule.onNodeWithTag(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(n: Int) = "60000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
