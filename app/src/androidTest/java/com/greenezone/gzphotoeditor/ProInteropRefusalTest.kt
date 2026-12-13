package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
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
class ProInteropRefusalTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(64, 64)

    private class Work(document: ProDocument) {
        val document = mutableStateOf(document)
        val session = mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, entryDocument = document, resetDocument = document
        ))
        val mounted = mutableStateOf(true)
        var pickerCount = 0
    }

    @Test
    fun namedGroupEffectsRefuseBothFormatsAndSupportedReviewCancelsWithoutChangingWork() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "p3-io-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val source = source(owned)
            val sourceBytes = bytes(source)
            val photo = ProImageGeometry.recordImport(
                ProLayer(source.toString(), name = "Red original", layerId = id(1), x = .25f, scale = .375f),
                size, placementId = id(2)
            )
            val sibling = ProLayer("", kind = ProLayerKind.SHAPE, name = "Blue sibling", layerId = id(3),
                x = .75f, scale = .375f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .5f, height = .5f, color = Color.BLUE, filled = true)
                ))))
            val effect = ProEffectInstance(id(4), ProPixelEffect.NONE, ProGroupShadow.amount(6),
                groupShadow = true)
            assertEquals("Offset shadow", effect.label)
            val group = ProLayerNode.Group(id(5), "Shadow group", listOf(ProLayerNode.Layer(id(1))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(5)), listOf(effect)))
            val initial = ProDocument(listOf(photo, sibling), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = ProLayerTree(listOf(group, ProLayerNode.Layer(id(3)))))
            val supported = initial.copy(layerTree = ProLayerTree(listOf(
                group.copy(name = "Plain group", effectStack = null), ProLayerNode.Layer(id(3))
            )))
            assertTrue(ProMath.valid(initial))
            assertTrue(ProMath.valid(supported))
            val priorName = "Prior Pro"
            val supportedName = "Plain Pro"
            assertTrue(ProStore.save(storage, priorName, initial))
            assertTrue(ProStore.save(storage, supportedName, supported))
            val priorSaved = requireNotNull(ProStore.loadNamed(storage, priorName))
            val supportedSaved = requireNotNull(ProStore.loadNamed(storage, supportedName))
            val journal = PendingExportJournal(folder)
            val stages = File(folder, "ora-exports-v1")
            assertNull(journal.read(ExportWorkspace.PRO))
            val work = Work(initial).also { route = it }
            mount(work, storage)
            openNamed(priorName)
            rule.waitUntil(18_000) {
                work.document.value == initial && work.session.value.saveTarget.savedRef == priorSaved.project
            }

            // Two real edits restore the saved document while retaining a populated history.
            rule.openProTool("Layers")
            tag("pro-group-" + group.id)
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + effect.id)
            val opened = rule.runOnIdle { work.session.value }
            rule.onNodeWithTag("pro-group-effect-toggle").performScrollTo().assertTextContains("Disable Offset shadow")
            tag("pro-group-effect-toggle")
            rule.waitUntil(18_000) {
                val current = work.document.value.layerTree!!.node(group.id) as ProLayerNode.Group
                current.effectStack!!.effects.single().enabled == false &&
                    work.session.value.history.undo.size == opened.history.undo.size + 1
            }
            val disabled = rule.runOnIdle { work.document.value }
            rule.onNodeWithTag("pro-group-effect-toggle").performScrollTo().assertTextContains("Enable Offset shadow")
            tag("pro-group-effect-toggle")
            rule.waitUntil(18_000) {
                work.document.value == initial && work.session.value.history.undo.size == opened.history.undo.size + 2
            }
            rule.selectProLayer("Red original")
            rule.waitForIdle()
            val beforeRefusal = rule.runOnIdle { work.session.value }
            assertEquals(0, beforeRefusal.selectedLayer)
            assertEquals(opened.history.undo, beforeRefusal.history.undo.dropLast(2))
            assertEquals(initial, beforeRefusal.history.undo[beforeRefusal.history.undo.lastIndex - 1].document)
            assertEquals(disabled, beforeRefusal.history.undo.last().document)
            assertTrue(beforeRefusal.history.redo.isEmpty())

            for (format in listOf("OpenRaster", "PSD")) {
                option("Export " + format + "…")
                val reason = format + " cannot keep the editable effects on group Shadow group. Save native work or export PNG."
                waitText(reason)
                rule.onNodeWithText(reason).assertIsDisplayed()
                rule.onNodeWithText("Choose destination…").assertDoesNotExist()
                assertKept(work, initial, beforeRefusal)
                assertEquals(priorSaved, ProStore.loadNamed(storage, priorName))
                assertEquals(supportedSaved, ProStore.loadNamed(storage, supportedName))
                assertArrayEquals(sourceBytes, bytes(source))
                assertNull(journal.read(ExportWorkspace.PRO))
                rule.waitUntil(18_000) { stages.listFiles().orEmpty().isEmpty() }
            }

            // An independent supported document reaches each real review; Cancel publishes nothing.
            openNamed(supportedName)
            rule.waitUntil(18_000) {
                work.document.value == supported && work.session.value.saveTarget.savedRef == supportedSaved.project
            }
            rule.selectProLayer("Red original")
            rule.waitForIdle()
            val beforeCancel = rule.runOnIdle { work.session.value }
            for ((format, reviewTag) in listOf(
                "OpenRaster" to "pro-openraster-review", "PSD" to "pro-psd-review"
            )) {
                option("Export " + format + "…")
                waitText("Export " + format)
                rule.onNodeWithTag(reviewTag).assertIsDisplayed()
                rule.onNodeWithText("Choose destination…").assertIsEnabled()
                assertTrue(stages.listFiles().orEmpty().any { it.isFile })
                touch("Cancel")
                rule.onNodeWithTag(reviewTag).assertDoesNotExist()
                rule.waitUntil(18_000) { stages.listFiles().orEmpty().isEmpty() }
                assertKept(work, supported, beforeCancel)
                assertEquals(priorSaved, ProStore.loadNamed(storage, priorName))
                assertEquals(supportedSaved, ProStore.loadNamed(storage, supportedName))
                assertArrayEquals(sourceBytes, bytes(source))
                assertNull(journal.read(ExportWorkspace.PRO))
            }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun assertKept(work: Work, document: ProDocument, session: ProWorkspaceSession) {
        rule.runOnIdle {
            assertEquals(document, work.document.value)
            assertEquals(session, work.session.value)
            assertEquals(0, work.pickerCount)
        }
    }

    private fun mount(work: Work, storage: Context) {
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    work.pickerCount++
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                }
            }
        }
        rule.setContent {
            if (work.mounted.value) CompositionLocalProvider(
                LocalContext provides storage, LocalActivityResultRegistryOwner provides registryOwner
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ProWorkspaceScreenContent(
                        document = work.document.value, onDocument = { work.document.value = it },
                        onBack = {}, onSwitch = {}, session = work.session.value, onSession = { work.session.value = it }
                    )
                }
            }
        }
        rule.waitUntil(18_000) {
            rule.onAllNodes(hasTestTag("workspace-tools") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openNamed(name: String) {
        option("Open project…")
        rule.waitUntil(18_000) {
            rule.onAllNodes(hasText(name, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        touch(name, scroll = true)
    }

    private fun source(owned: MutableList<Uri>): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "p3-" + System.nanoTime().toString().takeLast(12) + ".png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        val image = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.RED)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun option(label: String) {
        touch("Options")
        rule.waitUntil(18_000) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        touch(label, scroll = true)
    }

    private fun tag(value: String) {
        rule.onNodeWithTag(value).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label, substring = false)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) = rule.waitUntil(18_000) {
        rule.onAllNodesWithText(value, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun id(value: Int) = "93000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
