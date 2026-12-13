package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.ui.ProNamedSaveOutcome
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.text.AnnotatedString
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.ui.isDirty
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import com.greenezone.gzphotoeditor.ui.WorkspaceMode
import com.greenezone.gzphotoeditor.ui.saved
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Owner F02: actual Pro callbacks must wait for a resolved dirty departure. */
@RunWith(AndroidJUnit4::class)
class AndroidProDepartureContractTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val initial = ProDocument(layers = listOf(
        ProLayer(uri = "", name = "Independent adjustment", kind = ProLayerKind.ADJUSTMENT)
    ))
    private lateinit var current: ProDocument
    private lateinit var currentSession: ProWorkspaceSession
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var backCalls = 0
    private val switches = mutableListOf<WorkspaceMode>()

    private fun mount(
        start: ProDocument = initial,
        startSession: ProWorkspaceSession = ProWorkspaceSession(resetDocument = start)
    ) {
        rule.setContent {
            var document by remember { mutableStateOf(start) }
            var session by remember { mutableStateOf(startSession) }
            current = document
            currentSession = session
            MaterialTheme {
                ProWorkspaceScreenContent(
                    document = document,
                    onDocument = { document = it },
                    onBack = { backCalls++ },
                    onSwitch = { switches += it },
                    session = session,
                    onSession = { session = it }
                )
            }
        }
    }

    private fun openAndEdit() {
        mount()
        rule.onNodeWithContentDescription("Hide Independent adjustment", substring = false)
            .performScrollTo().performClick()
        rule.runOnIdle { assertFalse(current.layers.single().visible) }
    }


    @Test fun staleNamedSaveRequiresExplicitCopyAndKeepsRetryableStorageSeparate() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-stale-save-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val suffix = System.nanoTime().toString().takeLast(8)
        val originalName = "Pro original " + suffix
        val copyName = "Pro separate " + suffix
        val saveCalls = AtomicInteger()
        val failStorage = AtomicInteger()
        var mounted by mutableStateOf(true)
        var generation by mutableIntStateOf(0)
        var document by mutableStateOf(initial)
        var session by mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, resetDocument = initial
        ))
        var contentMounted = false
        fun snapshot() = rule.runOnIdle { document to session }
        fun waitText(text: String) = rule.waitUntil(15_000) {
            rule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        fun button(text: String) = rule.onNode(hasText(text, substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled()
        fun clickButton(text: String) = button(text).performTouchInput { click(center) }
        fun heldButton(text: String) = requireNotNull(button(text)
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        fun option(id: String) {
            rule.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.onNodeWithTag("workspace-command-" + id).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        fun name(value: String) {
            assertTrue(value.length <= 28)
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(value)
        }
        fun departAndSave() {
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            clickButton("Save")
            waitText("Saved Pro project changed")
            button("Save project as")
            rule.onNodeWithText(
                "The saved project changed. Save the current work as a separate project, " +
                    "or cancel and reopen the saved project before replacing it.", substring = false
            ).assertIsDisplayed()
        }
        try {
            rule.setContent {
                if (mounted) key(generation) {
                    CompositionLocalProvider(LocalContext provides storage) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(
                                document = document, onDocument = { document = it },
                                onBack = { backCalls++ }, onSwitch = { switches += it },
                                session = session, onSession = { session = it },
                                saveCapturedProject = { intent, captured, capturedSession ->
                                    saveCalls.incrementAndGet()
                                    if (failStorage.getAndSet(0) > 0) {
                                        ProNamedSaveOutcome(ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE))
                                    } else {
                                        ProNamedSaveOutcome(ProStore.saveNamed(
                                            storage, intent, captured, capturedSession.resetDocument
                                        ))
                                    }
                                }
                            )
                        }
                    }
                }
            }
            contentMounted = true
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            option("save")
            waitText("Save Pro project")
            name(originalName)
            val retiredOrdinarySave = heldButton("Save")
            val retiredOrdinaryText = requireNotNull(
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).fetchSemanticsNode()
                    .config[SemanticsActions.SetText].action)
            clickButton("Save")
            waitText("Editable Pro project saved")
            val original = requireNotNull(ProStore.loadNamed(storage, originalName))
            assertEquals(originalName, original.project.name)
            rule.waitUntil(15_000) { session.saveTarget.savedRef == original.project }
            assertEquals(initial, original.content.document)
            rule.onNodeWithContentDescription("Hide Independent adjustment", substring = false)
                .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val dirty = snapshot()
            assertFalse(dirty.first.layers.single().visible)
            assertTrue(dirty.second.isDirty(dirty.first))
            val externalDocument = initial.copy(background = ProBackground.TRANSPARENT)
            val externalResult = ProStore.saveNamed(storage, ProjectSaveIntent.Update(original.project),
                externalDocument, initial)
            assertTrue(externalResult is ProjectSaveResult.Saved)
            val external = requireNotNull(ProStore.loadNamed(storage, originalName))
            assertEquals(externalDocument, external.content.document)
            assertNotEquals(original.project, external.project)

            departAndSave()
            val canceledCopy = heldButton("Save project as")
            val canceledCancel = heldButton("Cancel")
            val staleCalls = saveCalls.get()
            rule.runOnIdle {
                retiredOrdinaryText(AnnotatedString("Retired form input"))
                retiredOrdinarySave()
            }
            rule.waitForIdle()
            assertEquals(staleCalls, saveCalls.get())
            assertEquals(dirty, snapshot())
            assertEquals(external, ProStore.loadNamed(storage, originalName))
            clickButton("Cancel")
            rule.waitForIdle()
            assertEquals(dirty, snapshot())
            assertEquals(0, backCalls)
            assertTrue(switches.isEmpty())
            rule.runOnIdle {
                canceledCopy(); canceledCancel()
                retiredOrdinaryText(AnnotatedString("Retired form input"))
                retiredOrdinarySave()
            }
            rule.waitForIdle()
            assertTrue(rule.onAllNodesWithText("Save Pro project", substring = false).fetchSemanticsNodes().isEmpty())
            assertTrue(rule.onAllNodesWithText("Saved Pro project changed", substring = false).fetchSemanticsNodes().isEmpty())
            assertEquals(dirty, snapshot())
            assertEquals(staleCalls, saveCalls.get())
            assertEquals(external, ProStore.loadNamed(storage, originalName))

            departAndSave()
            val copiedAction = heldButton("Save project as")
            val copiedCancel = heldButton("Cancel")
            val beforeCopy = saveCalls.get()
            clickButton("Save project as")
            waitText("Save Pro project")
            assertEquals(dirty, snapshot())
            assertEquals(beforeCopy, saveCalls.get())
            assertNull(ProStore.loadNamed(storage, copyName))
            name(copyName)
            rule.runOnIdle {
                copiedAction(); copiedCancel()
                retiredOrdinaryText(AnnotatedString("Retired form input"))
                retiredOrdinarySave()
            }
            rule.waitForIdle()
            assertEquals(copyName, rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(dirty, snapshot())
            assertEquals(beforeCopy, saveCalls.get())
            assertNull(ProStore.loadNamed(storage, "Retired form input"))
            clickButton("Save")
            rule.waitUntil(15_000) {
                ProStore.loadNamed(storage, copyName)?.content?.document == dirty.first &&
                    session.saveTarget.savedRef?.name == copyName
            }
            val separate = requireNotNull(ProStore.loadNamed(storage, copyName))
            assertEquals(copyName, separate.project.name)
            assertNotEquals(external.project.id, separate.project.id)
            assertEquals(external, ProStore.loadNamed(storage, originalName))
            assertEquals(dirty.first, snapshot().first)
            assertEquals(dirty.second.contentRevision, snapshot().second.contentRevision)
            assertEquals(dirty.second.sourceRevision, snapshot().second.sourceRevision)
            assertEquals(dirty.second.history.undo.map { it.document },
                snapshot().second.history.undo.map { it.document })
            assertEquals(0, backCalls)
            assertTrue(switches.isEmpty())

            rule.onNodeWithContentDescription("Show Independent adjustment", substring = false)
                .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val beforeStorageFailure = snapshot()
            failStorage.set(1)
            val beforeStorageCalls = saveCalls.get()
            option("save")
            waitText("Could not save. Check available storage and retry.")
            waitText("Save Pro project")
            button("Save")
            assertTrue(rule.onAllNodesWithText("Saved Pro project changed", substring = false).fetchSemanticsNodes().isEmpty())
            assertEquals(beforeStorageFailure, snapshot())
            assertEquals(separate, ProStore.loadNamed(storage, copyName))
            assertEquals(beforeStorageCalls + 1, saveCalls.get())
            clickButton("Save")
            rule.waitUntil(15_000) {
                val saved = ProStore.loadNamed(storage, copyName)
                saved != null && saved.project != separate.project &&
                    saved.content.document == beforeStorageFailure.first &&
                    session.saveTarget.savedRef == saved.project
            }
            assertEquals(beforeStorageCalls + 2, saveCalls.get())
            val retried = requireNotNull(ProStore.loadNamed(storage, copyName))
            assertEquals(separate.project.id, retried.project.id)
            assertEquals(beforeStorageFailure.first, retried.content.document)
            assertEquals(external, ProStore.loadNamed(storage, originalName))
            assertEquals(0, backCalls)

            rule.runOnIdle { mounted = false }
            rule.waitForIdle()
            rule.runOnIdle {
                document = ProDocument()
                session = ProWorkspaceSession()
                generation++
                mounted = true
            }
            waitText("Open a photo or create a canvas from Options.")
            assertEquals(copyName, retried.project.name)
            option("open_project")
            rule.onNodeWithText(copyName, substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) {
                document == retried.content.document && session.saveTarget.savedRef == retried.project
            }
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
            val reopened = snapshot()
            rule.runOnIdle { copiedAction(); copiedCancel(); canceledCopy(); canceledCancel() }
            rule.waitForIdle()
            assertEquals(reopened, snapshot())
            assertEquals(external, ProStore.loadNamed(storage, originalName))
            assertEquals(retried, ProStore.loadNamed(storage, copyName))
            assertEquals(setOf(originalName, copyName), ProStore.names(storage).toSet())
            assertEquals(0, backCalls)
            assertTrue(switches.isEmpty())
        } finally {
            if (contentMounted) {
                rule.runOnIdle { mounted = false }
                rule.waitForIdle()
            }
            ProStore.delete(storage, originalName)
            ProStore.delete(storage, copyName)
            folder.deleteRecursively()
        }
    }


    @Test fun fullNamedProjectListReturnsToEditsWithoutRetryAndSavesAfterARealSlotIsFreed() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-save-capacity-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val suffix = System.nanoTime().toString().takeLast(8)
        val names = (1..12).map { "Pro cap " + it.toString().padStart(2, '0') + " " + suffix }
        val newName = "Pro cap new " + suffix
        val shape = ProLayer("", name = "Capacity shape", kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(kind = ShapeKind.RECTANGLE, color = 0xFF205060.toInt(), filled = true)
            )))
        ).withNewLayerId()
        val initialWork = ProDocument(listOf(shape))
        assertTrue(ProMath.valid(initialWork))
        var document by mutableStateOf(initialWork)
        var session by mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, resetDocument = initialWork
        ))
        var mounted by mutableStateOf(true)
        var contentMounted = false
        val saveCalls = AtomicInteger()
        fun snapshot() = rule.runOnIdle { document to session }
        fun waitText(text: String) = rule.waitUntil(15_000) {
            rule.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        fun button(text: String) = rule.onNode(hasText(text, substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled()
        fun clickButton(text: String) = button(text).performTouchInput { click(center) }
        try {
            val originals = names.mapIndexed { index, name ->
                assertTrue(name.length <= 28)
                val seed = initialWork.copy(layers = listOf(shape.copy(name = "Saved shape " + (index + 1))))
                assertTrue(ProStore.saveNamed(storage, ProjectSaveIntent.Create(name), seed, seed) is ProjectSaveResult.Saved)
                requireNotNull(ProStore.loadNamed(storage, name)).also { assertEquals(name, it.project.name) }
            }
            assertEquals(names.toSet(), ProStore.names(storage).toSet())
            rule.setContent {
                if (mounted) CompositionLocalProvider(LocalContext provides storage) {
                    MaterialTheme {
                        ProWorkspaceScreenContent(
                            document = document, onDocument = { document = it },
                            onBack = { backCalls++ }, onSwitch = { switches += it },
                            session = session, onSession = { session = it },
                            saveCapturedProject = { intent, captured, capturedSession ->
                                saveCalls.incrementAndGet()
                                ProNamedSaveOutcome(ProStore.saveNamed(
                                    storage, intent, captured, capturedSession.resetDocument
                                ))
                            }
                        )
                    }
                }
            }
            contentMounted = true
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("pro-layer-visibility-0").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val dirty = snapshot()
            assertFalse(dirty.first.layers.single().visible)
            assertTrue(dirty.second.isDirty(dirty.first))
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            clickButton("Save")
            waitText("Save Pro project")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.performTextReplacement(newName)
            val retiredText = requireNotNull(field.fetchSemanticsNode().config[SemanticsActions.SetText].action)
            val retiredSave = requireNotNull(button("Save").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            clickButton("Save")
            waitText("Pro project not saved")
            rule.onNodeWithText(
                "The saved Pro project list is full (12 projects). Return to edits, then use Save project as " +
                    "to choose an existing project explicitly, or delete a saved project to free a slot.",
                substring = false
            ).assertIsDisplayed()
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            rule.onNode(hasText("Retry", substring = false) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            val retiredReturn = requireNotNull(button("Return to edits")
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            assertEquals(dirty, snapshot())
            assertEquals(1, saveCalls.get())
            rule.runOnIdle {
                retiredText(AnnotatedString("Blocked stale name"))
                retiredSave()
            }
            rule.waitForIdle()
            rule.onNodeWithText("Pro project not saved", substring = false).assertIsDisplayed()
            assertEquals(1, saveCalls.get())
            assertEquals(dirty, snapshot())
            assertNull(ProStore.loadNamed(storage, newName))
            assertNull(ProStore.loadNamed(storage, "Blocked stale name"))
            originals.forEach { assertEquals(it, ProStore.loadNamed(storage, it.project.name)) }
            clickButton("Return to edits")
            rule.waitForIdle()
            assertEquals(dirty, snapshot())
            assertEquals(0, backCalls)
            assertTrue(switches.isEmpty())

            assertTrue(ProStore.deleteNamed(storage, originals.first().project))
            assertNull(ProStore.loadNamed(storage, originals.first().project.name))
            rule.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.onNodeWithTag("workspace-command-save").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            waitText("Save Pro project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(newName)
            rule.runOnIdle { retiredReturn() }
            rule.waitForIdle()
            assertEquals(newName, rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(dirty, snapshot())
            clickButton("Save")
            rule.waitUntil(15_000) {
                val saved = ProStore.loadNamed(storage, newName)
                saved != null && saved.content.document == dirty.first && session.saveTarget.savedRef == saved.project
            }
            val saved = requireNotNull(ProStore.loadNamed(storage, newName))
            assertEquals(newName, saved.project.name)
            assertEquals(2, saveCalls.get())
            assertEquals(dirty.first, snapshot().first)
            assertEquals(dirty.second.contentRevision, snapshot().second.contentRevision)
            assertEquals(dirty.second.sourceRevision, snapshot().second.sourceRevision)
            assertEquals(dirty.second.history.undo.map { it.document },
                snapshot().second.history.undo.map { it.document })
            originals.drop(1).forEach { assertEquals(it, ProStore.loadNamed(storage, it.project.name)) }
            assertEquals(names.drop(1).toSet() + newName, ProStore.names(storage).toSet())
            assertEquals(0, backCalls)
            assertTrue(switches.isEmpty())
        } finally {
            if (contentMounted) {
                rule.runOnIdle { mounted = false }
                rule.waitForIdle()
            }
            (names + newName).forEach { ProStore.delete(storage, it) }
            folder.deleteRecursively()
        }
    }

    @Test fun dirtyBackWaitsForCancelOrDiscardAndNeverFallsThrough() {
        openAndEdit()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.runOnIdle { assertEquals("Dirty Back navigated without resolving the work", 0, backCalls) }
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.onNodeWithText("Discard").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle {
            assertEquals(0, backCalls)
            assertFalse(current.layers.single().visible)
        }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Discard").performClick()
        rule.waitUntil(15_000) { backCalls == 1 }
        rule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(initial, current)
        }
    }

    @Test fun dirtyWorkspaceSwitchWaitsForCancelOrDiscard() {
        openAndEdit()
        rule.onNodeWithContentDescription("Choose editing workspace").performClick()
        rule.onNodeWithText("Collage maker").performClick()
        rule.runOnIdle {
            assertEquals("Dirty mode switch bypassed the departure guard", emptyList<WorkspaceMode>(), switches)
        }
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertFalse(current.layers.single().visible) }
        rule.onNodeWithContentDescription("Choose editing workspace").performClick()
        rule.onNodeWithText("Collage maker").performClick()
        rule.onNodeWithText("Discard").performClick()
        rule.waitUntil(15_000) { switches.size == 1 }
        rule.runOnIdle {
            assertEquals(listOf(WorkspaceMode.COLLAGE), switches)
            assertEquals(initial, current)
        }
    }

    @Test fun canceledSaveNamingCannotReviveOldBackWhenAnotherSaveCompletes() {
        val name = "Pro continuation " + System.nanoTime().toString().takeLast(10)
        try {
            openAndEdit()
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithText("Save").performClick()
            rule.onNodeWithText("Save Pro project").assertIsDisplayed()
            rule.onNodeWithText("Cancel").performClick()
            rule.runOnIdle {
                assertEquals(0, backCalls)
                assertFalse(current.layers.single().visible)
            }
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Save project").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(15_000) { ProStore.load(context, name) != null }
            rule.waitForIdle()
            rule.runOnIdle {
                assertEquals(0, backCalls)
                assertEquals(current, ProStore.load(context, name))
                assertFalse(currentSession.isDirty(current))
            }
        } finally { ProStore.delete(context, name) }
    }

    @Test fun unchangedAndUndoToBaselineLeaveWithoutFalseDirtyPrompt() {
        mount()
        rule.onNodeWithContentDescription("Hide Independent adjustment", substring = false)
            .performScrollTo().performClick()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.runOnIdle {
            assertEquals(initial, current)
            assertFalse(currentSession.isDirty(current))
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.runOnIdle { assertEquals(1, backCalls) }
        assertEquals(0, rule.onAllNodesWithText("Unsaved Pro changes").fetchSemanticsNodes().size)
    }

    @Test fun zeroLayerSetupCancelKeepsSetupAndDiscardRestoresEntry() {
        val neutralCanvas = ProDocument()
        mount(neutralCanvas, ProWorkspaceSession(documentEstablished = true, resetDocument = neutralCanvas))
        rule.openProTool("Canvas")
        rule.onNodeWithText("Transparent").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(ProBackground.TRANSPARENT, current.background)
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.onNodeWithText("Unsaved canvas setup").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle {
            assertEquals(0, backCalls)
            assertEquals(ProBackground.TRANSPARENT, current.background)
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.onNodeWithText("Discard setup").performClick()
        rule.waitUntil(15_000) { backCalls == 1 }
        rule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(ProDocument(), current)
            assertEquals(0, current.layers.size)
        }
    }

    @Test fun namedDiscardUsesSavedContentWhileDeleteCurrentWorkKeepsOriginalReset() {
        val name = "Pro baseline " + System.nanoTime().toString().takeLast(10)
        try {
            openAndEdit()
            val saved = initial.copy(layers = listOf(initial.layers.single().copy(visible = false)))
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Save project").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(15_000) { ProStore.load(context, name) == saved }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Show Independent adjustment", substring = false)
                .performScrollTo().performClick()
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithText("Discard").performClick()
            rule.waitUntil(15_000) { backCalls == 1 }
            rule.runOnIdle {
                assertEquals(1, backCalls)
                assertEquals(saved, current)
                assertEquals(saved, ProStore.load(context, name))
            }
            // A no-source adjustment is authored content. Reset keeps its canvas,
            // while Delete clears the working owner and leaves the named save intact.
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithTag("workspace-command-reset").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { current.layers.isEmpty() }
            rule.onNodeWithText("Pro edits reset. Undo restores the previous work.").assertIsDisplayed()
            rule.runOnIdle {
                assertTrue(currentSession.documentEstablished)
                assertEquals(saved, ProStore.load(context, name))
            }
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.runOnIdle { assertEquals(saved, current) }
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("Delete", substring = false).performClick()
            rule.onNode(hasText("Delete", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { current == ProDocument() && !currentSession.documentEstablished }
            rule.runOnIdle { assertEquals(saved, ProStore.load(context, name)) }
        } finally { ProStore.delete(context, name) }
    }

    @Test fun layerCommandsPreserveOwnerAndHistoryWhileNamedSaveIsInFlight() {
        val name = "Pro blocked edit " + System.nanoTime().toString().takeLast(10)
        val bottom = ProLayer("", name = "Bottom", kind = ProLayerKind.ADJUSTMENT)
        val middle = ProLayer("", name = "Middle", kind = ProLayerKind.ADJUSTMENT)
        val top = ProLayer("", name = "Top", kind = ProLayerKind.ADJUSTMENT)
        val clean = ProDocument(layers = listOf(bottom, middle, top))
        val edited = middle.copy(visible = false)
        val dirty = clean.copy(layers = listOf(bottom, edited, top))
        val outcomes = listOf(
            Triple("↓ Behind", listOf(edited, bottom, top), 0),
            Triple("↑ Above", listOf(bottom, top, edited), 2),
            Triple("Duplicate", listOf(bottom, edited, edited.copy(name = "Middle copy"), top), 2),
            Triple("Remove layer", listOf(bottom, top), 1)
        )
        try {
            check(ProStore.save(context, name, clean))
            val ref = requireNotNull(ProStore.loadNamed(context, name)).project
            mount(clean, ProWorkspaceSession(resetDocument = clean, selectedLayer = 1).saved(clean, ref))
            rule.openProTool("Layers")
            rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo().performClick()
            val busyBaseline = rule.runOnIdle {
                assertEquals(dirty, current)
                Triple(current, currentSession.selectedLayer, currentSession.history)
            }
            val queuedClicks = outcomes.associate { (label, _, _) ->
                val node = rule.onNodeWithText(label).performScrollTo().fetchSemanticsNode()
                label to requireNotNull(node.config[SemanticsActions.OnClick].action)
            }

            val tools = rule.onNodeWithTag("workspace-tools")
            val strip = rule.onNodeWithTag("pro-tool-strip")
            val selectPeer = rule.onNodeWithTag("pro-tool-select")
            val toolsBounds = tools.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val stripBounds = strip.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            selectPeer.assertIsDisplayed().assertIsEnabled()

            // Hold the store's synchronized publication so the real named Save stays in flight.
            val (blockedStates, disabledWhileSaving) = synchronized(ProStore) {
                rule.onNodeWithText("Options").performClick()
                rule.onNodeWithText("Save project").performClick()
                rule.onNodeWithText("Opening images…").assertIsDisplayed()
                assertEquals(toolsBounds, tools.assertIsDisplayed().fetchSemanticsNode().boundsInWindow)
                assertEquals(stripBounds, strip.assertIsDisplayed().fetchSemanticsNode().boundsInWindow)
                tools.assertIsNotEnabled()
                selectPeer.assertIsDisplayed().assertIsNotEnabled()
                val states = queuedClicks.mapValues { (_, click) ->
                    rule.runOnIdle { click() }
                    rule.runOnIdle { Triple(current, currentSession.selectedLayer, currentSession.history) }
                }
                states to queuedClicks.keys.all { label ->
                    SemanticsProperties.Disabled in rule.onNodeWithText(label).fetchSemanticsNode().config
                }
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Editable Pro project saved").fetchSemanticsNodes().isNotEmpty()
            }
            blockedStates.forEach { (label, state) ->
                assertEquals("$label must preserve document, selection and history during Save",
                    busyBaseline, state)
            }
            assertTrue("Layer actions must be unavailable while Save owns the document", disabledWhileSaving)
            assertEquals(dirty, ProStore.load(context, name))

            for ((label, expectedLayers, selectedLayer) in outcomes) {
                rule.selectProLayer(middle.name)
                val historySize = rule.runOnIdle { currentSession.history.undo.size }
                rule.onNodeWithText(label).performScrollTo().performClick()
                val expectedWithIdentity = rule.runOnIdle {
                    val expected = if (label == "Duplicate") {
                        val newId = requireNotNull(current.layers[selectedLayer].layerId)
                        expectedLayers.toMutableList().apply {
                            this[selectedLayer] = this[selectedLayer].copy(layerId = newId)
                        }
                    } else expectedLayers
                    assertEquals(expected, current.layers)
                    assertEquals(selectedLayer, currentSession.selectedLayer)
                    assertEquals(historySize + 1, currentSession.history.undo.size)
                    expected
                }
                rule.onNodeWithContentDescription("Undo").performClick()
                rule.runOnIdle {
                    assertEquals(dirty, current)
                    assertEquals(historySize, currentSession.history.undo.size)
                }
                rule.onNodeWithContentDescription("Redo").performClick()
                rule.runOnIdle {
                    assertEquals(expectedWithIdentity, current.layers)
                    assertEquals(historySize + 1, currentSession.history.undo.size)
                }
                rule.onNodeWithContentDescription("Undo").performClick()
            }
        } finally {
            ProStore.delete(context, name)
        }
    }

}
