package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularLookFile
import com.greenezone.gzphotoeditor.editor.SavedLooks
import com.greenezone.gzphotoeditor.ui.CollageChildPhotoState
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularLookFileRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun portableLookTransfersBetweenOwnersWithoutImportingSourceHistoryOrGeometry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalA = photo(42)
        val originalB = photo(58)
        val cropAtFit = NativeRegularViewport(tool = EditTab.CROP.name, zoom = 1f, panX = 0f, panY = 0f)
        RegularDngWorkspace(context).use { from ->
            RegularDngWorkspace(context).use { target ->
                val sourceA = from.png("look-source-A", originalA)
                val sourceB = target.png("look-source-B", originalB)
                val file = from.png("protected-look-output", byteArrayOf())
                val neutralPng = target.png("look-before", byteArrayOf())
                val finalPng = target.png("look-after", byteArrayOf())

                mount(from) { picker ->
                    openPhoto(picker, sourceA)
                    val a = awaitRegular(from.store) { it.uri == sourceA }
                    selectTask(EditTab.LIGHT)
                    compose.onNodeWithContentDescription("Adjust Exposure").assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                    val edited = awaitRegular(from.store) { it.ownerId == a.ownerId && it.document.grade.exposure == 1f }
                    selectTask(EditTab.LOOKS)
                    // At-fit Looks has no explicit viewport in the durable Regular state.
                    val editedInLooks = edited.copy(viewport = null)
                    assertEquals(editedInLooks, awaitRegular(from.store) { it.ownerId == a.ownerId && it.viewport == null })
                    saveLook(LOOK)
                    tapTag("regular-look-files")
                    tap(LOOK)
                    tapTag("regular-look-file-export")
                    deliver(picker, Mode.LOOK_EXPORT, sourceA.buildUpon().fragment("alias").build())
                    await("Choose a new, empty document for the look file.")
                    assertArrayEquals(originalA, from.read(sourceA))
                    tapTag("regular-look-file-export")
                    deliver(picker, Mode.LOOK_EXPORT, null)
                    assertTrue(from.read(file).isEmpty())
                    tapTag("regular-look-file-export")
                    deliver(picker, Mode.LOOK_EXPORT, file)
                    await("Saved look file verified.")
                    val data = ByteBuffer.wrap(from.read(file))
                    assertEquals(0x475a4c4b, data.int)
                    assertEquals(1, data.short.toInt())
                    val label = ByteArray(data.short.toInt()).also { data.get(it) }
                    assertEquals(LOOK, label.decodeToString())
                    assertEquals(1f.toRawBits(), data.int)
                    assertEquals(editedInLooks, awaitRegular(from.store) { it.ownerId == a.ownerId })
                    tap("Close")
                }

                val exported = from.read(file)
                val malformed = target.png("damaged-look", exported.copyOf().apply {
                    this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
                })
                lateinit var stored: NativeRegularState
                mount(target) { picker ->
                    openPhoto(picker, sourceB)
                    val b = awaitRegular(target.store) { it.uri == sourceB }
                    saveLook(LOOK.uppercase(java.util.Locale.ROOT))
                    selectTask(EditTab.CROP)
                    tap("Rotate right")
                    val beforeExport = awaitRegular(target.store) {
                        it.ownerId == b.ownerId && it.document.quarterTurns == 1 && it.viewport == cropAtFit
                    }
                    exportPng(picker, neutralPng)
                    assertEquals(beforeExport, awaitRegular(target.store) { it.ownerId == b.ownerId })

                    selectTask(EditTab.LOOKS)
                    val before = beforeExport.copy(viewport = null)
                    assertEquals(before, awaitRegular(target.store) { it.ownerId == b.ownerId && it.viewport == null })
                    tapTag("regular-look-files")
                    tapTag("regular-look-file-import")
                    deliver(picker, Mode.LOOK_IMPORT, null)
                    assertEquals(1, SavedLooks.load(target.storage).size)
                    tapTag("regular-look-file-import")
                    deliver(picker, Mode.LOOK_IMPORT, malformed)
                    await("This saved look file is unsupported or damaged.")
                    assertEquals(before, awaitRegular(target.store) { it.ownerId == b.ownerId })
                    tapTag("regular-look-file-import")
                    deliver(picker, Mode.LOOK_IMPORT, file)
                    await("Review imported look")
                    await("Exposure")
                    tap("Cancel")
                    assertEquals(1, SavedLooks.load(target.storage).size)

                    tapTag("regular-look-file-import")
                    deliver(picker, Mode.LOOK_IMPORT, file)
                    await("Review imported look")
                    tapTag("regular-look-file-confirm")
                    await("A saved look already uses this name. Choose another name.")
                    assertEquals(Grade(), SavedLooks.load(target.storage).single().grade)
                    compose.onNodeWithTag("regular-look-file-name").performTextReplacement(IMPORTED)
                    tapTag("regular-look-file-confirm")
                    await("Saved look imported. Tap its tile to apply it.")
                    assertEquals(before, awaitRegular(target.store) { it.ownerId == b.ownerId })
                    tap("Close")
                    compose.onNodeWithTag("regular-look-tiles").performScrollToKey("saved-$IMPORTED")
                    tap(IMPORTED)

                    val applied = awaitRegular(target.store) { it.ownerId == b.ownerId && it.document.grade.exposure == 1f }
                    assertEquals(before.document.copy(grade = Grade(exposure = 1f)), applied.document)
                    assertEquals(before.document, applied.history.undo.last())
                    assertEquals(before.history.undo.size + 1, applied.history.undo.size)
                    compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                    awaitRegular(target.store) { it.ownerId == b.ownerId && it.document == before.document }
                    compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                    awaitRegular(target.store) { it.ownerId == b.ownerId && it.document == applied.document }

                    option("Save project")
                    await("Save editable project")
                    typeDialogName(PROJECT)
                    tap("Save")
                    await("Project saved on your phone")
                    val saved = requireNotNull(ProjectStore.loadNamed(target.storage, PROJECT))
                    stored = awaitRegular(target.store) { it.ownerId == b.ownerId && it.savedRef == saved.project &&
                        it.document == applied.document && it.clean == applied.document && it.viewport == null }
                }
                mount(target) { picker ->
                    val cold = awaitRegular(target.store) {
                        it.ownerId == stored.ownerId && it.document == stored.document && it.viewport == null
                    }
                    assertEquals(stored, cold)
                    assertEquals(Grade(exposure = 1f), SavedLooks.load(target.storage).single { it.name == IMPORTED }.grade)
                    option("Open project…")
                    await(PROJECT).performScrollTo().performClick()
                    tap("Open project")
                    val reopen = awaitRegular(target.store) { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                        it.uri == sourceB && it.document == cold.document && it.viewport == null }
                    exportPng(picker, finalPng)
                    assertEquals(reopen, awaitRegular(target.store) { it.ownerId == reopen.ownerId })
                }

                assertDoubledGray(target.read(neutralPng), target.read(finalPng))
                assertArrayEquals(originalA, from.read(sourceA))
                assertArrayEquals(originalB, target.read(sourceB))
                assertArrayEquals(exported, from.read(file))
            }
        }
    }

    @Test fun duplicateSavedLookRequiresExactConfirmationAndKeepsThePriorGradeOnFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photo(42)
        val name = "Existing look".padEnd(28, 'x')
        val tooLong = name + "🌿"
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("look-collision-original", original)
            val prefsName = "gzphotoeditor.saved_looks.v1"
            val prefs = fixture.storage.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val failNextCommit = AtomicBoolean(false)
            val withCommitFailure = object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val delegate = prefs.edit()
                    return object : SharedPreferences.Editor by delegate {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            delegate.putString(key, value)
                            return this
                        }

                        override fun commit(): Boolean {
                            if (!failNextCommit.getAndSet(false)) return delegate.commit()
                            delegate.apply()
                            return false
                        }
                    }
                }
            }

            lateinit var beforeSave: NativeRegularState
            mount(fixture, withCommitFailure) { picker ->
                openPhoto(picker, source)
                val opened = awaitRegular(fixture.store) { it.uri == source }
                fun exposure(value: Float) {
                    selectTask(EditTab.LIGHT)
                    compose.onNodeWithContentDescription("Adjust Exposure").assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
                    awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document.grade.exposure == value }
                    selectTask(EditTab.LOOKS)
                }

                exposure(1f)
                saveLook(name)
                val originalLook = SavedLooks.load(fixture.storage).single()
                assertEquals(Grade(exposure = 1f), originalLook.grade)
                exposure(-.5f)
                beforeSave = awaitRegular(fixture.store) {
                    it.ownerId == opened.ownerId && it.document.grade.exposure == -.5f &&
                        (it.viewport == null || it.viewport.tool == EditTab.LOOKS.name)
                }

                tap("Save my look")
                typeDialogName(tooLong)
                val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                assertEquals(tooLong, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                await("Use a name up to 28 characters long.").assertIsDisplayed()
                compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertIsNotEnabled()
                assertEquals(originalLook, SavedLooks.load(fixture.storage).single())

                typeDialogName(name)
                tap("Save")
                await("Replace saved look?").assertIsDisplayed()
                await("Replace “$name” with this photo", substring = true).assertIsDisplayed()
                tap("Cancel")
                compose.onNode(hasText("Save my look", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                assertEquals(originalLook, SavedLooks.load(fixture.storage).single())

                tap("Save")
                await("Replace saved look?").assertIsDisplayed()
                val newer = Grade(exposure = .75f)
                SavedLooks.remove(fixture.storage, name)
                assertEquals(SavedLooks.Import.SAVED, SavedLooks.importNew(fixture.storage, name, newer))
                tap("Replace look")
                await("The saved look changed. Review its name and try again.").assertIsDisplayed()
                assertEquals(newer, SavedLooks.load(fixture.storage).single().grade)

                tap("Save")
                await("Replace saved look?").assertIsDisplayed()
                failNextCommit.set(true)
                tap("Replace look")
                await("Could not save the look. Try again.").assertIsDisplayed()
                assertEquals(newer, SavedLooks.load(fixture.storage).single().grade)

                tap("Save")
                await("Replace saved look?").assertIsDisplayed()
                tap("Replace look")
                await("Custom look replaced").assertIsDisplayed()
                assertEquals(beforeSave.document.grade, SavedLooks.load(fixture.storage).single().grade)
                assertEquals(beforeSave, awaitRegular(fixture.store) { it.ownerId == opened.ownerId })
                assertArrayEquals(original, fixture.read(source))
            }

            mount(fixture) {
                val restored = awaitRegular(fixture.store) { it.ownerId == beforeSave.ownerId && it.uri == source }
                assertEquals(beforeSave.document, restored.document)
                assertEquals(beforeSave.history, restored.history)
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                selectTask(EditTab.LOOKS)
                tapTag("regular-look-files")
                await(name).assertIsDisplayed()
                tap("Close")
            }
            assertEquals(name, SavedLooks.load(fixture.storage).single().name)
            assertEquals(beforeSave.document.grade, SavedLooks.load(fixture.storage).single().grade)
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun sameNamePresetAndSavedLookExposeTheirOwnActionAndSelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photo(52)
        val lookName = "Golden"
        val presetIndex = Looks.all.indexOfFirst { it.name == lookName }
        val presetGrade = Looks.all[presetIndex].grade
        val customGrade = Grade(exposure = -.5f)
        assertTrue(presetGrade != customGrade)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("same-name-look-original", original)
            mount(fixture) { picker ->
                openPhoto(picker, source)
                val opened = awaitRegular(fixture.store) { it.uri == source }
                selectTask(EditTab.LIGHT)
                compose.onNodeWithContentDescription("Adjust Exposure").assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(customGrade.exposure)) }
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document.grade == customGrade }
                selectTask(EditTab.LOOKS)
                saveLook(lookName)
                val row = compose.onNodeWithTag("regular-look-tiles")

                row.performScrollToKey("preset-$presetIndex")
                val preset = compose.onNodeWithContentDescription("Preset look $lookName", substring = false)
                preset.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                preset.assertIsSelected()
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document.grade == presetGrade }

                row.performScrollToKey("saved-$lookName")
                val saved = compose.onNodeWithContentDescription("Saved look $lookName", substring = false)
                saved.assertIsDisplayed().assertIsEnabled().assertIsNotSelected().performTouchInput { click(center) }
                saved.assertIsSelected()
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document.grade == customGrade }

                row.performScrollToKey("preset-$presetIndex")
                preset.assertIsDisplayed().assertIsNotSelected()
                assertEquals(customGrade, SavedLooks.load(fixture.storage).single().grade)
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun sameActivityCollageReplacementRefreshesRegularApplyAndExportWithoutChangingItsOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalRegular = photo(56)
        val originalTile = photo(113)
        val gradeA = Grade(exposure = .75f)
        val gradeB = Grade(exposure = -.5f)
        val regularName = "Regular Look work"
        val collageName = "Collage Look work"
        RegularDngWorkspace(context).use { fixture ->
            val regularSource = fixture.png("same-activity-regular-original", originalRegular)
            val tileSource = fixture.png("same-activity-collage-original", originalTile)
            val file = fixture.png("same-activity-look-output", ByteArray(0))
            fun awaitParent(match: (CollageRootRecoveryStore.Draft) -> Boolean): CollageRootRecoveryStore.Draft {
                var found: CollageRootRecoveryStore.Draft? = null
                compose.waitUntil(30_000) {
                    val root = CollageRootRecoveryStore.read(fixture.storage)
                    found = root.draft?.takeIf { root.version != null && match(it) }
                    found != null
                }
                return requireNotNull(found)
            }
            fun awaitChild(match: (CollageChildRecoveryStore.Draft) -> Boolean): CollageChildPhotoState {
                var found: CollageChildPhotoState? = null
                compose.waitUntil(30_000) {
                    val checkpoint = CollageChildRecoveryStore.read(fixture.storage)
                    found = checkpoint.draft?.takeIf { checkpoint.version != null && match(it) }?.child
                    found != null
                }
                return requireNotNull(found)
            }
            fun exposure(value: Float) {
                selectTask(EditTab.LIGHT)
                compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
            }
            fun savedTile(): SemanticsNodeInteraction {
                compose.onNodeWithTag("regular-look-tiles").performScrollToKey("saved-$LOOK")
                return compose.onNodeWithContentDescription("Saved look $LOOK", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
            }
            fun tapDialog(label: String) {
                val action = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                compose.waitUntil(15_000) { action.isDisplayed() }
                action.assertIsEnabled().performTouchInput { click(center) }
            }

            mount(fixture) { picker ->
                openPhoto(picker, regularSource)
                val opened = awaitRegular(fixture.store) { it.uri == regularSource }
                exposure(gradeA.exposure)
                awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.document.grade == gradeA }
                selectTask(EditTab.LOOKS)
                saveLook(LOOK)
                assertEquals(gradeA, SavedLooks.load(fixture.storage).single { it.name == LOOK }.grade)

                selectTask(EditTab.CROP)
                tap("Rotate right")
                exposure(-.25f)
                selectTask(EditTab.LOOKS)
                val beforeA = awaitRegular(fixture.store) { it.ownerId == opened.ownerId &&
                    it.document.quarterTurns == 1 && it.document.grade.exposure == -.25f && it.viewport == null }
                savedTile().assertIsNotSelected().performTouchInput { click(center) }
                val appliedA = awaitRegular(fixture.store) { it.ownerId == opened.ownerId &&
                    it.document == beforeA.document.copy(grade = gradeA) }
                assertEquals(beforeA.history.undo + beforeA.document, appliedA.history.undo)
                savedTile().assertIsSelected()

                option("Save project")
                await("Save editable project")
                typeDialogName(regularName)
                tapDialog("Save")
                await("Project saved on your phone")
                val namedRegular = requireNotNull(ProjectStore.loadNamed(fixture.storage, regularName))
                assertEquals(regularSource, namedRegular.content.image)
                assertEquals(appliedA.document, namedRegular.content.document)
                val beforeSwitch = awaitRegular(fixture.store) { it.ownerId == opened.ownerId &&
                    it.savedRef == namedRegular.project && it.document == appliedA.document &&
                    it.clean == appliedA.document && it.viewport == null }
                assertEquals(appliedA.history, beforeSwitch.history)
                lateinit var heldApplyA: () -> Boolean
                savedTile().assertIsSelected().performSemanticsAction(SemanticsActions.OnClick) { heldApplyA = it }

                compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                tap("Collage maker")
                option("Add photos…")
                deliverCollagePhotos(picker, listOf(regularSource, tileSource))
                val imported = awaitParent { it.document.photos.map { photo -> photo.uri } ==
                    listOf(regularSource.toString(), tileSource.toString()) }
                val second = imported.document.photos[1]
                val sourceIdentity = requireNotNull(second.sourceIdentity)
                assertEquals(originalTile.size.toLong(), sourceIdentity.bytes)

                compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
                tap("Photos")
                val secondTile = compose.onNode(hasText("Photo 2", substring = false) and
                    hasAnyAncestor(hasTestTag("collage-photos")))
                compose.onNodeWithTag("collage-photos").performScrollToNode(hasText("Photo 2", substring = false))
                secondTile.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                secondTile.assertIsSelected()
                compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
                tap("Edit selected")
                await("Done").assertIsDisplayed()

                exposure(gradeB.exposure)
                selectTask(EditTab.LOOKS)
                val childExpected = second.edits.copy(grade = gradeB)
                val child = awaitChild {
                    it.anchor.parentId == imported.session.documentId && it.anchor.tileId == second.id &&
                        it.child.uri == tileSource.toString() && it.child.edits == childExpected &&
                        it.child.tool == EditTab.LOOKS.name
                }
                assertTrue(child.editorOwner != beforeSwitch.ownerId)
                assertEquals(sourceIdentity, child.source)
                assertEquals(second.edits, child.clean)
                assertEquals(listOf(second.edits), child.history.undo)
                assertTrue(child.history.redo.isEmpty())

                tap("Save my look")
                typeDialogName(LOOK)
                tapDialog("Save")
                await("Replace saved look?").assertIsDisplayed()
                await("Replace “$LOOK” with this photo", substring = true).assertIsDisplayed()
                tapDialog("Replace look")
                await("Custom look replaced").assertIsDisplayed()
                val storedLook = SavedLooks.load(fixture.storage).single { it.name == LOOK }
                assertEquals(gradeB, storedLook.grade)
                assertEquals(child, awaitChild {
                    it.anchor.tileId == second.id && it.child.editorOwner == child.editorOwner &&
                        it.child.revision == child.revision && it.child.tool == EditTab.LOOKS.name
                })
                assertEquals(imported.document, requireNotNull(CollageRootRecoveryStore.read(fixture.storage).draft).document)

                tap("Done")
                val appliedCollage = imported.document.copy(
                    photos = listOf(imported.document.photos.first(), second.copy(edits = childExpected))
                )
                val parent = awaitParent { it.session.documentId == imported.session.documentId &&
                    it.document == appliedCollage }
                assertEquals(imported.session.history.undo + imported.document, parent.session.history.undo)
                assertTrue(parent.session.history.redo.isEmpty())
                compose.onNodeWithContentDescription("Back", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                await("Keep your collage edits?").assertIsDisplayed()
                tapDialog("Save")
                await("Save editable collage").assertIsDisplayed()
                typeDialogName(collageName)
                tapDialog("Save")

                compose.waitUntil(30_000) {
                    compose.onNodeWithTag("regular-look-tiles").isDisplayed() &&
                        CollageStore.loadNamed(fixture.storage, collageName)?.content == appliedCollage
                }
                assertEquals(beforeSwitch, awaitRegular(fixture.store) { it.ownerId == beforeSwitch.ownerId })
                savedTile().assertIsNotSelected()
                compose.runOnIdle { heldApplyA() }
                compose.waitForIdle()
                assertEquals(beforeSwitch, awaitRegular(fixture.store) { it.ownerId == beforeSwitch.ownerId })
                savedTile().assertIsNotSelected().performTouchInput { click(center) }

                val appliedB = awaitRegular(fixture.store) { it.ownerId == beforeSwitch.ownerId &&
                    it.document == beforeSwitch.document.copy(grade = gradeB) && it.viewport == null }
                assertEquals(beforeSwitch.history.undo + beforeSwitch.document, appliedB.history.undo)
                assertTrue(appliedB.history.redo.isEmpty())
                assertEquals(beforeSwitch.savedRef, appliedB.savedRef)
                assertEquals(beforeSwitch.clean, appliedB.clean)
                // While A was the retained document, reapplying it would have been
                // observationally idempotent. After B, the same held event must not restore A.
                compose.runOnIdle { heldApplyA() }
                compose.waitForIdle()
                savedTile().assertIsSelected()

                tapTag("regular-look-files")
                tapDialog(LOOK)
                tapTag("regular-look-file-export")
                assertTrue(fixture.read(file).isEmpty())
                deliver(picker, Mode.LOOK_EXPORT, file)
                await("Saved look file verified.").assertIsDisplayed()
                val exported = fixture.read(file)
                val wire = ByteBuffer.wrap(exported)
                assertEquals(0x475a4c4b, wire.int)
                assertEquals(1, wire.short.toInt())
                val label = ByteArray(wire.short.toInt()).also { wire.get(it) }
                assertEquals(LOOK, label.decodeToString())
                assertEquals(gradeB.exposure.toRawBits(), wire.int)
                assertEquals(storedLook, RegularLookFile.decode(exported.inputStream()))
                assertEquals(appliedB, awaitRegular(fixture.store) { it.ownerId == beforeSwitch.ownerId })
                assertEquals(namedRegular, ProjectStore.loadNamed(fixture.storage, regularName))
                assertArrayEquals(originalRegular, fixture.read(regularSource))
                assertArrayEquals(originalTile, fixture.read(tileSource))
            }
        }
    }

    private fun mount(
        workspace: RegularDngWorkspace,
        lookPreferences: SharedPreferences? = null,
        body: (Pickers) -> Unit
    ) {
        val picker = Pickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = workspace.storage.filesDir
                    override fun getCacheDir() = workspace.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        if (name == "gzphotoeditor.saved_looks.v1" && lookPreferences != null) lookPreferences
                        else workspace.storage.getSharedPreferences(name, mode)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen(recoverStandaloneRegular = true) }
                    }
                }
            }
            body(picker)
        }
    }

    private fun openPhoto(picker: Pickers, source: Uri) {
        option("New Photo")
        deliver(picker, Mode.PHOTO, source)
    }

    private fun exportPng(picker: Pickers, output: Uri) {
        option("Export image…")
        tap("JPEG · JPG  ▾")
        tap("PNG · Lossless")
        tap("Save PNG")
        deliver(picker, Mode.PNG_EXPORT, output)
        await("Original unchanged", substring = true)
    }

    private fun saveLook(name: String) {
        tap("Save my look")
        typeDialogName(name)
        tap("Save")
        await("Custom look saved")
    }

    private fun typeDialogName(value: String) {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(value)
    }

    private fun selectTask(tab: EditTab) {
        compose.onNodeWithTag("photo-tools").performScrollToIndex(tab.ordinal)
        tap(tab.title)
    }

    private fun option(label: String) {
        tap("Options")
        await(label).performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tap(label: String) {
        await(label).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapTag(tag: String) {
        compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun await(label: String, substring: Boolean = false): SemanticsNodeInteraction {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithText(label, substring = substring)
    }

    private fun awaitRegular(store: NativeWorkStore, match: (NativeRegularState) -> Boolean): NativeRegularState {
        var found: NativeRegularState? = null
        compose.waitUntil(30_000) {
            found = runBlocking {
                val value = (store.recover() as NativeWorkResult.Ok).value.active?.ref ?: return@runBlocking null
                when (val result = store.load(value)) {
                    is NativeWorkResult.Ok -> result.value.state.regular?.takeIf(match)
                    is NativeWorkResult.Failed -> {
                        check(result.reason == NativeWorkFailure.STALE)
                        null
                    }
                }
            }
            found != null
        }
        return requireNotNull(found)
    }

    private fun deliver(picker: Pickers, expected: Mode, uri: Uri?) {
        compose.waitUntil(15_000) { picker.pending != null }
        compose.runOnIdle {
            val (code, mode) = requireNotNull(picker.pending)
            assertEquals(expected, mode)
            picker.pending = null
            val dispatched = if (mode == Mode.PNG_EXPORT) {
                val resultCode = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
                picker.activityResultRegistry.dispatchResult(code, resultCode, uri?.let { Intent().setData(it) })
            } else picker.activityResultRegistry.dispatchResult(code, uri)
            assertTrue(dispatched)
        }
    }

    private fun deliverCollagePhotos(picker: Pickers, photos: List<Uri>) {
        compose.waitUntil(15_000) { picker.pending != null }
        compose.runOnIdle {
            val (code, mode) = requireNotNull(picker.pending)
            assertEquals(Mode.COLLAGE_PHOTOS, mode)
            picker.pending = null
            val result = Intent().apply {
                clipData = ClipData.newRawUri("Collage photos", photos.first()).apply {
                    photos.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            assertTrue(picker.activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, result))
        }
    }

    private enum class Mode { PHOTO, COLLAGE_PHOTOS, PNG_EXPORT, LOOK_IMPORT, LOOK_EXPORT }

    private class Pickers : ActivityResultRegistryOwner {
        @Volatile var pending: Pair<Int, Mode>? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?
            ) {
                check(pending == null)
                val mode = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> Mode.PHOTO
                    is ActivityResultContracts.PickMultipleVisualMedia -> {
                        assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly,
                            (input as PickVisualMediaRequest).mediaType)
                        Mode.COLLAGE_PHOTOS
                    }
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(listOf("*/*"), (input as Array<*>).toList())
                        Mode.LOOK_IMPORT
                    }
                    is ActivityResultContracts.CreateDocument -> {
                        assertEquals("$LOOK.gzlook", input)
                        Mode.LOOK_EXPORT
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        Mode.PNG_EXPORT
                    }
                    else -> error("Unexpected chooser contract: " + contract.javaClass.name)
                }
                pending = requestCode to mode
            }
        }
    }

    private fun photo(level: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                val gray = level + x / 3 + y / 3
                bitmap.setPixel(x, y, 0xff000000.toInt() or (gray shl 16) or (gray shl 8) or gray)
            }
            return ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertDoubledGray(before: ByteArray, after: ByteArray) {
        val a = requireNotNull(BitmapFactory.decodeByteArray(before, 0, before.size))
        val b = requireNotNull(BitmapFactory.decodeByteArray(after, 0, after.size))
        try {
            assertEquals(24, a.width)
            assertEquals(32, a.height)
            assertEquals(a.width, b.width)
            assertEquals(a.height, b.height)
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val original = a.getPixel(x, y)
                val exposed = b.getPixel(x, y)
                for (shift in listOf(0, 8, 16)) {
                    val initial = (original ushr shift) and 255
                    assertTrue(initial in 58..75)
                    assertTrue(kotlin.math.abs(2 * initial - ((exposed ushr shift) and 255)) <= 1)
                }
            }
        } finally {
            a.recycle()
            b.recycle()
        }
    }

    private companion object {
        const val LOOK = "Window daylight"
        const val IMPORTED = "Travel light"
        const val PROJECT = "Portable look target"
    }
}
