package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CurvePoints
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageInheritedDevelopTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectedDuplicateTileKeepsItsOwnRgbCurveThroughSeparateSaveBackApplyAndPng() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-curves-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            val sourceFile = File(folder, "original.png")
            val targetFile = File(folder, "collage.png")
            val sentinel = byteArrayOf(19, 37, 61)
            targetFile.writeBytes(sentinel)
            fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
            val source = uri(sourceFile)
            val destination = uri(targetFile)
            val inputColor = Color.rgb(128, 90, 128)
            val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(inputColor)
                sourceFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            val originalBytes = sourceFile.readBytes()
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(128, 128))
            val initial = CollageDocument(
                photos = List(2) { CollagePhoto(source.toString(), sourceIdentity = identity) },
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD)
            )
            val separateEdit = EditDocument(grade = Grade(redCurve = CurvePoints().change(2, .7f)))
            val tileEdit = EditDocument(grade = Grade(blueCurve = CurvePoints().change(2, .3f)))
            val applied = initial.copy(photos = listOf(initial.photos.first(), initial.photos[1].copy(edits = tileEdit)))
            val parentName = "Collage RGB curve"
            val childName = "Photo RGB curve"
            val document = mutableStateOf(initial)
            val epoch = mutableIntStateOf(0)
            val journal = PendingExportJournal(storage.filesDir)
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals("image/png", input.type)
                        dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                    }
                }
            }
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    CompositionLocalProvider(
                        LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker
                    ) {
                        CollageWorkspaceScreen(document.value, { document.value = it }, {})
                    }
                }
            }

            editSecondTile()
            selectCurve("Red").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.7f)) }
            saveProject("Save photo project", childName)
            waitText("Project saved on your phone")
            val separate = requireNotNull(ProjectStore.loadNamed(storage, childName))
            assertEquals(source, separate.content.image)
            assertEquals(separateEdit, separate.content.document)
            rule.runOnIdle { assertEquals(initial, document.value) }

            rule.onNodeWithContentDescription("Back", substring = false).performClick()
            waitText("Apply tile changes?")
            dialogAction("Cancel")
            rule.onNodeWithContentDescription("Adjust Red • Mid", substring = false).assertIsDisplayed()
            tap("Cancel")
            awaitParent()
            rule.runOnIdle { assertEquals(initial, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertEquals(separate, ProjectStore.loadNamed(storage, childName))

            editSecondTile()
            selectCurve("Blue").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.3f)) }
            rule.onNodeWithContentDescription("Back", substring = false).performClick()
            waitText("Apply tile changes?")
            dialogAction("Apply to tile")
            rule.waitUntil(30_000) { document.value == applied }
            awaitParent()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(initial, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, document.value) }
            saveProject("Save project", parentName)
            waitText("Collage project saved")
            val savedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            assertEquals(applied, savedParent.content)

            rule.runOnIdle {
                document.value = CollageDocument()
                epoch.intValue++
            }
            waitText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitText(parentName)
            tap(parentName)
            dialogAction("Open")
            waitText("Saved collage opened")
            rule.runOnIdle { assertEquals(applied, document.value) }
            editSecondTile()
            selectCurve("Blue").assertIsDisplayed()
            rule.onNodeWithText("+0.30", substring = false).assertIsDisplayed()
            tap("Cancel")
            awaitParent()

            option("Export image…")
            tap("JPEG · JPG  ▾")
            tap("PNG · Lossless")
            assertArrayEquals(sentinel, targetFile.readBytes())
            tap("Save PNG")
            rule.waitUntil(45_000) {
                rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                    journal.read(ExportWorkspace.COLLAGE) == null
            }
            val bounds = BitmapFactory.Options()
            val result = requireNotNull(BitmapFactory.decodeFile(targetFile.path, bounds))
            try {
                assertEquals("image/png", bounds.outMimeType)
                assertEquals(CollageQuality.STANDARD.maxEdge, result.width)
                assertEquals(result.width, result.height)
                for (y in listOf(result.height / 4, result.height / 2, result.height * 3 / 4)) {
                    assertEquals(inputColor, result.getPixel(result.width / 4, y))
                    // Hermite interpolation just above the blue midpoint at input 128 gives 77.
                    assertEquals(Color.rgb(128, 90, 77), result.getPixel(result.width * 3 / 4, y))
                }
            } finally { result.recycle() }
            assertEquals(separate, ProjectStore.loadNamed(storage, childName))
            assertEquals(savedParent, CollageStore.loadNamed(storage, parentName))
            assertArrayEquals(originalBytes, sourceFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    private fun editSecondTile() {
        choose("collage-sections", "Photos")
        tap("Photo 2")
        choose("collage-tile-actions", "Edit selected")
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
    }

    private fun selectCurve(channel: String): SemanticsNodeInteraction {
        choose("photo-tools", "Curves")
        tap(channel)
        return rule.onNodeWithContentDescription("Adjust $channel • Mid", substring = false)
            .assertIsDisplayed().assertIsEnabled()
    }

    private fun saveProject(command: String, name: String) {
        option(command)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        dialogAction("Save")
    }

    private fun awaitParent() = rule.waitUntil(20_000) {
        rule.onAllNodesWithTag("collage-sections").fetchSemanticsNodes().isNotEmpty() &&
            rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty()
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        val item = rule.onNodeWithText(label, substring = false)
        if (!item.isDisplayed()) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun choose(tag: String, label: String) {
        val name = hasText(label, substring = false) and hasClickAction()
        rule.onNodeWithTag(tag).performScrollToNode(name)
        rule.onNode(name and hasAnyAncestor(hasTestTag(tag)))
            .assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun dialogAction(label: String) =
        rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()

    private fun waitText(label: String) = rule.waitUntil(20_000) {
        rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tap(label: String) =
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled().performClick()
}
