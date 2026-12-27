package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.swipe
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
import com.greenezone.gzphotoeditor.ui.isCheckpointReadyFor
import com.greenezone.gzphotoeditor.ui.isDirty
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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

    @Test fun heldNamedSaveKeepsPaintSettingsAndNextStrokeOnTheirOriginalLayer() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-paint-save-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val name = "Paint gate"
        val sibling = ProLayer("", name = "Other ink", kind = ProLayerKind.DRAWING).withNewLayerId()
        val target = ProLayer("", name = "Target ink", kind = ProLayerKind.DRAWING).withNewLayerId()
        val base = ProDocument(listOf(sibling, target), background = ProBackground.TRANSPARENT)
        val entered = CompletableDeferred<Pair<ProDocument, ProWorkspaceSession>>()
        val release = CompletableDeferred<Unit>()
        val started = AtomicInteger()
        val finished = AtomicInteger()
        val admission = Any()
        var attached = false
        var disposed = false
        var closed = false
        var refused = 0
        var requested = 0
        var document by mutableStateOf(base)
        var session by mutableStateOf(ProWorkspaceSession(resetDocument = base, selectedLayer = 1))
        var mounted by mutableStateOf(true)
        var installAttempted = false
        var primary: Throwable? = null
        fun snapshot() = rule.runOnIdle { document to session }
        val expired = java.util.concurrent.atomic.AtomicBoolean(false)
        fun mismatch(key: String, expected: Any, actual: Any): String? =
            if (expected == actual) null else key + " expected=" + expected + " observed=" + actual
        fun await(label: String, start: Long = android.os.SystemClock.elapsedRealtime(), sample: () -> String?) {
            var first: String? = null
            var latestRefusal: String? = null
            var last = "no completed sample"
            var matched = false
            try {
                rule.waitUntil(15_000) {
                    val problem = sample()
                    val elapsed = android.os.SystemClock.elapsedRealtime() - start
                    last = (problem ?: "matched") + " at " + elapsed + " ms"
                    if (first == null) first = last
                    if (problem != null) latestRefusal = last
                    check(elapsed < 15_000) { "Late observation at " + elapsed + " ms" }
                    matched = problem == null
                    matched
                }
                val returned = android.os.SystemClock.elapsedRealtime() - start
                check(returned < 15_000) { "Late wait return at " + returned + " ms" }
                check(matched) { "Wait returned without a successful observation" }
            } catch (failure: Throwable) {
                throw AssertionError(label + " first=" + (first ?: "no completed sample") +
                    " latestRefusal=" + (latestRefusal ?: "none") + " last=" + last +
                    " Save hold expired=" + expired.get(), failure)
            }
        }
        fun button(label: String) = rule.onNodeWithText(label, substring = false)
            .performScrollTo().assertIsDisplayed()
        fun stale(label: String) = requireNotNull(button(label).assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        fun slider(label: String) = rule.onNodeWithContentDescription("Adjust " + label, substring = false)
            .performScrollTo().assertIsDisplayed()
        // A horizontal Paint row cannot bring itself back through the vertical deck.
        // Keep the measured paint box separate from Compose's expanded touch bounds.
        data class PaintContact(
            val node: androidx.compose.ui.semantics.SemanticsNode,
            val row: androidx.compose.ui.semantics.SemanticsNode,
            val deck: androidx.compose.ui.semantics.SemanticsNode,
            val paint: androidx.compose.ui.geometry.Rect,
            val rail: androidx.compose.ui.geometry.Rect,
            val viewport: androidx.compose.ui.geometry.Rect,
            val hit: androidx.compose.ui.geometry.Rect
        )
        class PaintDispatch(
            val checkTime: (String) -> Unit,
            val inspect: (Boolean, Boolean?) -> Unit
        ) {
            fun native(click: Boolean = false, selected: Boolean? = null) = inspect(click, selected)
        }
        data class PaintReading(
            val contact: PaintContact,
            val window: androidx.compose.ui.geometry.Rect,
            val deckBox: androidx.compose.ui.geometry.Rect,
            val sibling: androidx.compose.ui.semantics.SemanticsNode
        )
        fun <T> paintRail(
            label: String, expected: Pair<ProDocument, ProWorkspaceSession>, enabled: Boolean,
            inspectDisabled: Boolean = false,
            use: PaintDispatch.(androidx.compose.ui.test.SemanticsNodeInteraction, androidx.compose.ui.semantics.SemanticsNode) -> T
        ): T {
            val start = android.os.SystemClock.elapsedRealtime()
            val minimum = kotlin.math.floor(48f * activity.resources.displayMetrics.density + .5f)
            var phase = "entry"
            var first: String? = null
            var last = "no completed sample"
            var attempt = "no completed sample"
            fun timely(step: String) {
                phase = step
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                check(elapsed < 15_000L) { "Late " + step + " at " + elapsed + " ms" }
            }
            fun currentOwner() {
                val live = session
                check(mounted) { "Paint mounted expected=true observed=false" }
                check(live.ownerId == expected.second.ownerId) {
                    "Paint owner matches expected=true observed=false"
                }
                check(live.saveTarget == expected.second.saveTarget) {
                    "Paint save target matches expected=true observed=false"
                }
                check(live.selectedLayer == 1) { "Paint target selected expected=true observed=false" }
                check(document.layers.getOrNull(1)?.layerId == target.layerId) {
                    "Paint drawing layer matches expected=true observed=false"
                }
                check(document == expected.first) { "Paint document matches expected=true observed=false" }
                check(live == expected.second) { "Paint session matches expected=true observed=false" }
                synchronized(admission) {
                    check(attached) { "Paint attached expected=true observed=false" }
                    check(!closed) { "Paint admission closed expected=false observed=true" }
                    check(!disposed) { "Paint disposed expected=false observed=true" }
                    val refusals = refused
                    check(refusals == 0) { "Paint refusals expected=0 observed=" + refusals }
                    check(!expired.get()) { "Paint hold expired expected=false observed=true" }
                    if (!enabled) {
                        val requests = requested
                        check(requests == 1) { "Paint requests expected=1 observed=" + requests }
                        val starts = started.get()
                        check(starts == 1) { "Paint writer starts expected=1 observed=" + starts }
                        val finishes = finished.get()
                        check(finishes == 0) { "Paint writer finishes expected=0 observed=" + finishes }
                        check(!release.isCompleted) { "Paint release completed expected=false observed=true" }
                    }
                }
            }
            fun caption(name: String) = if (name == "Red")
                androidx.compose.ui.test.SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription, listOf(name))
            else hasText(name, substring = false)
            val match = caption(label)
            val siblingName = when (label) {
                "Eraser", "Brush dynamics" -> "Paint"
                "Red" -> "Mix color"
                "Mix color" -> "Red"
                "Undo brush stroke" -> "Clear brush"
                "Clear brush" -> "Undo brush stroke"
                else -> error("Unexpected nested Paint control")
            }
            fun box(n: androidx.compose.ui.semantics.SemanticsNode): androidx.compose.ui.geometry.Rect {
                val p = n.positionInRoot
                return androidx.compose.ui.geometry.Rect(p.x, p.y, p.x + n.size.width, p.y + n.size.height)
            }
            fun placed(n: androidx.compose.ui.semantics.SemanticsNode) =
                n.layoutInfo.coordinates.isAttached && n.layoutInfo.isPlaced
            fun same(a: androidx.compose.ui.semantics.SemanticsNode, b: androidx.compose.ui.semantics.SemanticsNode) =
                a.id == b.id && a.layoutInfo === b.layoutInfo && placed(b)
            fun unique(m: androidx.compose.ui.test.SemanticsMatcher, part: String): androidx.compose.ui.semantics.SemanticsNode {
                val nodes = rule.onAllNodes(m).fetchSemanticsNodes()
                attempt = part + " expected=1 observed=" + nodes.size
                check(nodes.size == 1) { part + " expected=1 observed=" + nodes.size }
                return nodes.single()
            }
            val deckTag = androidx.compose.ui.test.SemanticsMatcher.expectValue(
                SemanticsProperties.TestTag, "pro-active-deck")
            // Only the reveal itself may change position, and only along its own axis.
            // No rule calls here. Repeat the checks inside the interaction's matcher.
            fun measure(
                node: androidx.compose.ui.semantics.SemanticsNode,
                deck: androidx.compose.ui.semantics.SemanticsNode,
                prior: PaintReading?, moveX: Boolean, moveY: Boolean, landed: Boolean
            ): PaintReading {
                val parents = generateSequence(node.parent) { it.parent }.toList()
                val rows = parents.filter { SemanticsProperties.HorizontalScrollAxisRange in it.config }
                val vertical = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
                attempt = "id=" + node.id + " deck=" + deck.id + " axes=" + rows.size + "/" + vertical.size
                check(rows.size == 1 && vertical.size == 1 && same(deck, vertical.single())) {
                    "Paint axes expected=1/1 in current deck observed=" + rows.size + "/" + vertical.size +
                        " vertical=" + vertical.map { it.id }
                }
                val row = rows.single()
                check(parents.indexOf(row) < parents.indexOf(vertical.single()) &&
                    listOf(deck, row, node).all(::placed)) { "Detached, unplaced or foreign Paint rail" }
                val children = row.children.toMutableList()
                var index = 0
                while (index < children.size) children.addAll(children[index++].children)
                val siblings = children.filter { caption(siblingName).matches(it) }
                check(siblings.size == 1 && placed(siblings.single())) {
                    "Paint rail sibling expected=1 placed observed=" + siblings.size +
                        " placed=" + siblings.count(::placed)
                }
                val peer = siblings.single()
                val paint = box(node)
                val rail = box(row)
                val viewport = deck.boundsInRoot
                val clip = androidx.compose.ui.geometry.Rect(maxOf(rail.left, viewport.left), viewport.top,
                    minOf(rail.right, viewport.right), viewport.bottom)
                val hit = node.touchBoundsInRoot.intersect(clip)
                val available = SemanticsProperties.Disabled !in node.config
                val selected = SemanticsProperties.Selected in node.config && node.config[SemanticsProperties.Selected]
                val wanted = when (label) {
                    "Eraser" -> expected.second.eraserMode
                    "Brush dynamics" -> expected.second.brushDynamicsEnabled
                    else -> false
                }
                val window = node.boundsInWindow
                val deckBox = box(deck)
                attempt = phase + " id=" + node.id + " row=" + row.id + " paint=" + paint +
                    " rail=" + rail + " viewport=" + viewport + " hit=" + hit + " window=" + window +
                    " minimum=" + minimum + " enabled=" + available + " selected=" + selected
                check(!viewport.isEmpty && !paint.isEmpty && !rail.isEmpty) { "Empty Paint frame" }
                check(available == enabled && selected == wanted && (!enabled ||
                    (SemanticsActions.OnClick in node.config && node.config[SemanticsActions.OnClick].action != null))) {
                    "Paint eligibility expected enabled=" + enabled + " selected=" + wanted
                }
                if (prior != null) {
                    val old = prior.contact
                    check(same(old.node, node) && same(old.row, row) && same(old.deck, deck) &&
                        same(prior.sibling, peer) && viewport == old.viewport && deckBox == prior.deckBox &&
                        paint.size == old.paint.size && rail.size == old.rail.size) {
                        "Paint receiver replaced or resized expected=" + old.node.id + "/" + old.row.id +
                            "/" + old.deck.id + "/" + prior.sibling.id + " observed=" + node.id +
                            "/" + row.id + "/" + deck.id + "/" + peer.id
                    }
                    check(rail.left == old.rail.left && (moveX || paint.left == old.paint.left) &&
                        (moveY || (paint.top == old.paint.top && rail.top == old.rail.top)) &&
                        paint.top - rail.top == old.paint.top - old.rail.top &&
                        (moveX || moveY || (hit == old.hit && window == prior.window))) {
                        "Paint contact moved from " + old.paint + " window=" + prior.window
                    }
                }
                if (landed) {
                    val visible = node.boundsInRoot.intersect(clip)
                    check(visible == paint && !window.isEmpty && window.size == paint.size &&
                        hit.width >= minimum && hit.height >= minimum && hit.contains(paint.center)) {
                        "Clipped Paint receiver visible=" + visible
                    }
                    for (otherNode in children) {
                        if (otherNode.id == node.id || (SemanticsActions.OnClick !in otherNode.config &&
                            SemanticsProperties.Disabled !in otherNode.config)) continue
                        val other = otherNode.touchBoundsInRoot.intersect(clip)
                        check(other.isEmpty || !hit.overlaps(other)) {
                            "Paint hit overlaps peer " + otherNode.id + " " + other
                        }
                    }
                }
                currentOwner()
                return PaintReading(PaintContact(node, row, deck, paint, rail, viewport, hit), window, deckBox, peer)
            }
            fun observe(
                step: String, prior: PaintReading? = null, moveX: Boolean = false, moveY: Boolean = false,
                landed: Boolean = false
            ): PaintReading {
                timely(step)
                val deck = unique(deckTag, "active deck")
                val node = unique(match, "control")
                val sample = measure(node, deck, prior, moveX, moveY, landed)
                last = attempt + " at " + (android.os.SystemClock.elapsedRealtime() - start) + " ms"
                if (first == null) first = last
                timely(step + " return")
                return sample
            }
            fun bound(sample: PaintReading, scrolling: Boolean = false) =
                rule.onNode(match and androidx.compose.ui.test.SemanticsMatcher("verified Paint contact") {
                    // Throw on a second or foreign label. Filtering by identity could hide a duplicate.
                    measure(it, sample.contact.deck, sample, moveX = scrolling, moveY = false, landed = !scrolling)
                    timely(if (scrolling) "horizontal reveal" else "contact revalidation")
                    true
                })
            try {
                rule.waitForIdle()
                val origin = observe("mounted")
                val initial = origin.contact
                val extra = maxOf(0f, (minimum - initial.paint.height) / 2f)
                val top = minOf(initial.rail.top, initial.paint.top - extra)
                val bottom = maxOf(initial.rail.bottom, initial.paint.bottom + extra)
                val dy = when {
                    initial.paint.top >= initial.viewport.top && initial.paint.bottom <= initial.viewport.bottom &&
                        initial.hit.height >= minimum -> 0f
                    top < initial.viewport.top -> kotlin.math.floor(top - initial.viewport.top)
                    bottom > initial.viewport.bottom -> kotlin.math.ceil(bottom - initial.viewport.bottom)
                    else -> 0f
                }
                if (dy != 0f) {
                    val vertical = requireNotNull(initial.deck.config[SemanticsActions.ScrollBy].action)
                    rule.runOnIdle {
                        measure(initial.node, initial.deck, origin, moveX = false, moveY = false, landed = false)
                        timely("reveal Paint row")
                        check(vertical(0f, dy)) { "Deck refused vertical scroll" }
                    }
                    rule.waitForIdle()
                }
                val rowShown = observe("row revealed", origin, moveY = dy != 0f)
                val raised = rowShown.contact
                check(raised.paint.top >= raised.viewport.top && raised.paint.bottom <= raised.viewport.bottom) {
                    "Row still clipped vertically"
                }
                val scroll = raised.paint.left < maxOf(raised.rail.left, raised.viewport.left) ||
                    raised.paint.right > minOf(raised.rail.right, raised.viewport.right) || raised.hit.width < minimum
                if (scroll) {
                    timely("horizontal reveal")
                    bound(rowShown, scrolling = true).performScrollTo()
                }
                rule.waitForIdle()
                val ready = observe("contact", rowShown, moveX = scroll, landed = true)
                val control = bound(ready)
                control.assertIsDisplayed()
                if (enabled) control.assertIsEnabled() else control.assertIsNotEnabled()
                fun native(click: Boolean, selected: Boolean?) {
                    timely("capture Paint window")
                    val node = ready.contact.node
                    val anchor = checkNotNull(NativeWorkspaceControlAnchor.capture(
                        activity, node.id, node.layoutInfo, ready.window
                    )) { "Paint window lost focus" }
                    timely("native inspection")
                    nativeWorkspaceControlWithContact(activity, control, label, enabled, anchor,
                        beforeClick = { timely("native click") }, click = click, selected = selected)
                    timely("native return")
                }
                if (inspectDisabled) {
                    check(!enabled)
                    native(false, null)
                    rule.waitForIdle()
                }
                val fresh = observe("dispatch", ready, landed = true)
                timely("before use")
                val result = PaintDispatch(::timely, ::native).use(control, fresh.contact.node)
                timely("use returned")
                return result
            } catch (failure: Throwable) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                val refusal = phase + " at " + elapsed + " ms " + attempt + " " +
                    failure.javaClass.simpleName + " " + failure.message
                throw AssertionError(label + " first=" + (first ?: refusal) + " latestRefusal=" + refusal +
                    " last=" + last + " elapsed=" + elapsed + " ms holdExpired=" + expired.get(), failure)
            }
        }
        fun stroke() = rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
            val span = minOf(width, height) * .22f
            swipe(center - Offset(span, 0f), center + Offset(span, 0f))
        }
        try {
            assertTrue(ProMath.valid(base))
            assertTrue(ProStore.saveNamed(storage, ProjectSaveIntent.Create(name), base, base)
                is ProjectSaveResult.Saved)
            val previous = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals(name, previous.project.name)
            assertEquals(base, previous.content.document)
            assertEquals(base, previous.content.resetDocument)
            assertNull(previous.content.linkedWork)
            val seed = session.saved(base, previous.project)
            val prior = com.greenezone.gzphotoeditor.editor.ProHistoryEntry(base, base, 1, seed.saveTarget)
            session = seed
            val written = java.util.concurrent.atomic.AtomicReference(previous.project)
            installAttempted = true
            rule.setContent {
                if (mounted) CompositionLocalProvider(LocalContext provides storage) {
                    // Register before the screen so its effects retire before this owner.
                    androidx.compose.runtime.DisposableEffect(storage) {
                        synchronized(admission) {
                            check(!closed && !attached) { "Unexpected Paint owner" }
                            attached = true
                        }
                        onDispose {
                            synchronized(admission) {
                                closed = true
                                disposed = true
                            }
                        }
                    }
                    MaterialTheme {
                        ProWorkspaceScreenContent(
                            document = document, onDocument = { document = it },
                            onBack = { backCalls++ }, onSwitch = { switches += it },
                            session = session, onSession = { session = it },
                            saveCapturedProject = { intent, captured, owner ->
                                val call = synchronized(admission) {
                                    if (!attached || closed) {
                                        refused++
                                        throw java.util.concurrent.CancellationException("Retired Paint writer")
                                    }
                                    started.incrementAndGet()
                                }
                                try {
                                    check(intent is ProjectSaveIntent.Update && owner.saveTarget.savedRef == previous.project)
                                    if (call == 1) {
                                        entered.complete(captured to owner)
                                        if (withTimeoutOrNull(90_000) { release.await() } == null) expired.set(true)
                                        ProNamedSaveOutcome(ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE))
                                    } else {
                                        check(call == 2)
                                        val result = ProStore.saveNamed(storage, intent, captured, owner.resetDocument)
                                        if (result is ProjectSaveResult.Saved) written.set(result.project)
                                        ProNamedSaveOutcome(result)
                                    }
                                } finally {
                                    finished.incrementAndGet()
                                }
                            }
                        )
                    }
                }
            }
            await("Initial editable drawing") {
                mismatch("canvas count", 1, rule.onAllNodesWithTag("pro-canvas").fetchSemanticsNodes().size)
            }
            rule.openProTool("Paint")
            val deck = androidx.compose.ui.test.SemanticsMatcher.expectValue(
                SemanticsProperties.TestTag, "pro-active-deck")
            val hint = hasText("Paint on Target ink. Hold a canvas color to sample it.", substring = false) and
                hasAnyAncestor(deck)
            val dynamics = hasText("Brush dynamics", substring = false) and hasAnyAncestor(deck)
            val opening = android.os.SystemClock.elapsedRealtime()
            var controlId: Int? = null
            fun paintReady(): String? {
                val decks = rule.onAllNodes(deck).fetchSemanticsNodes().size
                val hints = rule.onAllNodes(hint).fetchSemanticsNodes().size
                val controls = rule.onAllNodes(dynamics).fetchSemanticsNodes()
                val node = controls.singleOrNull()
                val problem = mismatch("active decks", 1, decks)
                    ?: mismatch("Target ink Paint hints", 1, hints)
                    ?: mismatch("Brush dynamics controls", 1, controls.size)
                    ?: mismatch("original owner", true, session.ownerId == seed.ownerId)
                    ?: mismatch("selected layer", 1, session.selectedLayer)
                    ?: mismatch("selected drawing", true,
                        document.layers.getOrNull(session.selectedLayer)?.layerId == target.layerId)
                    ?: mismatch("eraser", false, session.eraserMode)
                    ?: mismatch("dynamics", false, session.brushDynamicsEnabled)
                if (problem != null) return problem
                val control = checkNotNull(node)
                if (controlId != null && control.id != controlId) return "Brush dynamics replaced, expected=" +
                    controlId + " observed=" + control.id
                if (SemanticsProperties.Disabled in control.config) return "Brush dynamics disabled"
                if (SemanticsActions.OnClick !in control.config ||
                    control.config[SemanticsActions.OnClick].action == null) return "Brush dynamics missing action"
                controlId = control.id
                return null
            }
            await("Owned Paint deck before Brush dynamics", opening) { paintReady() }
            val dynamicsButton = rule.onNode(dynamics and androidx.compose.ui.test.SemanticsMatcher(
                "mounted Brush dynamics") { it.id == controlId })
            dynamicsButton.performScrollTo().assertIsDisplayed().assertIsEnabled()
            val changed = paintReady()
            check(changed == null) { "Paint changed during reveal: " + changed }
            check(android.os.SystemClock.elapsedRealtime() - opening < 15_000L) { "Late Brush dynamics touch" }
            dynamicsButton.performTouchInput { click(center) }
            rule.onNodeWithContentDescription("Blue", substring = false).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("Blue dynamics selected") {
                mismatch("dynamics", true, session.brushDynamicsEnabled)
                    ?: mismatch("brush color", 0xFF368FFF.toInt(), session.brushColor)
            }
            assertEquals(base, snapshot().first)
            assertTrue(snapshot().second.history.undo.isEmpty())
            stroke()
            await("One settled ink stroke on the named drawing") {
                mismatch("dynamic strokes", 1, document.layers[1].brushDynamics.size)
                    ?: mismatch("matching checkpoint", true, session.isCheckpointReadyFor(document))
            }
            // Give both history branches a real entry. The retry must rebind both to the new version.
            val firstInk = snapshot()
            assertEquals(seed.history.copy(undo = listOf(prior)), firstInk.second.history)
            val once = prior.copy(document = firstInk.first)
            stroke()
            await("Second stroke before Undo") {
                mismatch("dynamic strokes", 2, document.layers[1].brushDynamics.size)
                    ?: mismatch("matching checkpoint", true, session.isCheckpointReadyFor(document))
            }
            val secondInk = snapshot()
            assertEquals(seed.history.copy(undo = listOf(prior, once)), secondInk.second.history)
            val twice = prior.copy(document = secondInk.first)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            await("First stroke restored with a live Redo branch") {
                mismatch("first stroke restored", true, document == firstInk.first)
                    ?: mismatch("matching checkpoint", true, session.isCheckpointReadyFor(document))
            }
            val frozen = snapshot()
            val ink = frozen.first.layers[1]
            val brush = frozen.second
            assertEquals(firstInk.first, frozen.first)
            assertEquals(base, brush.resetDocument)
            assertEquals(seed.saveTarget, brush.saveTarget)
            assertEquals(seed.ownerId, brush.ownerId)
            assertEquals(seed.history.copy(undo = listOf(prior), redo = listOf(twice)), brush.history)
            assertTrue(brush.isDirty(frozen.first))
            assertEquals(1, brush.selectedLayer)
            assertEquals(target.layerId, ink.layerId)
            assertEquals(sibling, frozen.first.layers[0])
            assertEquals(0xFF368FFF.toInt(), brush.brushColor)
            assertTrue(brush.brushDynamicsEnabled)
            assertFalse(brush.eraserMode)
            assertFalse(ink.edits.creative.strokes.single().erase)
            assertEquals(brush.brushSettings, ink.brushDynamics.single().dynamics.settings)
            assertEquals(brush.brushColor, ink.edits.creative.strokes.single().color)

            val oldErase = paintRail("Eraser", frozen, enabled = true) { _, node ->
                requireNotNull(node.config[SemanticsActions.OnClick].action)
            }
            val oldPressure = stale("Stylus pressure")
            val oldFlow = requireNotNull(slider("Flow").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            val oldRed = paintRail("Red", frozen, enabled = true) { _, node ->
                requireNotNull(node.config[SemanticsActions.OnClick].action)
            }
            fun attemptRetiredActions(phase: String) {
                val before = snapshot()
                rule.runOnIdle { oldErase(); oldPressure(); oldRed(); oldFlow(37f) }
                assertEquals(phase + " retained input changed Paint or its owner", before, snapshot())
            }
            rule.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val saveButton = rule.onNodeWithTag("workspace-command-save").performScrollTo()
                .assertIsDisplayed().assertIsEnabled()
            requested = 1
            saveButton.performTouchInput { click(center) }
            await("Live named Save inside its actual writer") { mismatch("entered", true, entered.isCompleted) }
            assertEquals(frozen, runBlocking { entered.await() })
            rule.onNodeWithText("Saving project…", substring = false).assertIsDisplayed()
            val tools = rule.onNodeWithTag("workspace-tools")
            tools.assertIsDisplayed().assertIsNotEnabled()
            rule.onNodeWithTag("pro-active-deck").assertIsDisplayed()
            assertEquals(frozen, snapshot())
            for (label in listOf("Eraser", "Brush dynamics", "Mix color", "Stylus pressure",
                "Stylus tilt", "Undo brush stroke", "Clear brush")) {
                if (label == "Stylus pressure" || label == "Stylus tilt") {
                    val control = button(label).assertIsNotEnabled()
                    if (label == "Stylus pressure") {
                        rule.waitForIdle()
                        nativeWorkspaceControl(activity, control, label, enabled = false)
                    }
                    control.performTouchInput { click(center) }
                } else {
                    paintRail(label, frozen, enabled = false, inspectDisabled = label == "Eraser") { control, _ ->
                        control.performTouchInput {
                            checkTime("disabled touch")
                            click(center)
                        }
                    }
                }
                assertEquals(label + " touch during Save", frozen, snapshot())
            }
            paintRail("Red", frozen, enabled = false, inspectDisabled = true) { red, _ ->
                red.performTouchInput {
                    checkTime("disabled Red touch")
                    click(center)
                }
            }
            assertEquals("Color touch during Save", frozen, snapshot())
            for (label in listOf("Brush size", "Brush opacity", "Flow", "Hardness", "Spacing", "Stabilization")) {
                slider(label).assertIsNotEnabled().performTouchInput { click(center) }
                assertEquals(label + " input during Save", frozen, snapshot())
            }
            attemptRetiredActions("During Save")
            assertEquals(previous, ProStore.loadNamed(storage, name))
            assertEquals(1, started.get())
            assertEquals(0, finished.get())
            assertTrue("Save still held through final disabled action", release.complete(Unit))

            val error = "Could not save. Check available storage and retry."
            await("Named Save refused without overwriting the previous project") {
                mismatch("error count", 1, rule.onAllNodesWithText(error, substring = false).fetchSemanticsNodes().size)
            }
            assertFalse("Named Save timed out before the test released it", expired.get())
            assertEquals(1, finished.get())
            assertEquals(frozen, snapshot())
            assertEquals(previous, ProStore.loadNamed(storage, name))
            val success = "Editable Pro project saved"
            fun notices() = rule.onAllNodesWithText(success, substring = false).fetchSemanticsNodes().size
            val retry = rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled()
            assertEquals("No success before retry", 0, notices())
            assertEquals(previous.project, written.get())
            // The old reference can never acknowledge this update.
            var noticeRef = previous.project
            requested = 2
            val retryStart = android.os.SystemClock.elapsedRealtime()
            retry.performTouchInput { click(center) }
            await("Retry notice and original project binding", retryStart) {
                // The five-second notice and the new binding can arrive in either order.
                val count = notices()
                check(count <= 1) { "Duplicate retry notices observed=" + count }
                val shown = session
                val drawing = document
                val ref = written.get()
                val updated = seed.saveTarget.copy(name = name, savedRef = ref)
                val problem = synchronized(admission) {
                    mismatch("Paint mounted", true, mounted)
                        ?: mismatch("owner attached", true, attached)
                        ?: mismatch("owner disposed", false, disposed)
                        ?: mismatch("admission closed", false, closed)
                        ?: mismatch("late admissions", 0, refused)
                        ?: mismatch("save requests", 2, requested)
                        ?: mismatch("writers admitted", 2, started.get())
                        ?: mismatch("writers completed", 2, finished.get())
                        ?: mismatch("hold expired", false, expired.get())
                } ?: mismatch("updated reference", true, ref != previous.project)
                    ?: mismatch("original project ID", true, ref.id == previous.project.id)
                    ?: mismatch("original project name", true, ref.name == name)
                    ?: mismatch("original owner", true, shown.ownerId == brush.ownerId)
                    ?: mismatch("original work", true, shown.saveTarget.workId == brush.saveTarget.workId)
                    ?: mismatch("original or updated target", true,
                        shown.saveTarget == brush.saveTarget || shown.saveTarget == updated)
                    ?: mismatch("saved revision", true, shown.contentRevision == brush.contentRevision)
                    ?: mismatch("selected drawing", brush.selectedLayer, shown.selectedLayer)
                    ?: mismatch("target layer", true,
                        drawing.layers.getOrNull(shown.selectedLayer)?.layerId == target.layerId)
                    ?: mismatch("current document", true, drawing == frozen.first)
                if (count == 1) {
                    check(problem == null) { "Invalid retry notice: " + problem }
                    check(android.os.SystemClock.elapsedRealtime() - retryStart < 15_000L) { "Late retry notice" }
                    if (noticeRef == previous.project) noticeRef = ref
                }
                problem ?: mismatch("retry notice observed", true, noticeRef != previous.project)
                    ?: mismatch("acknowledged version", true, ref == noticeRef)
                    ?: mismatch("published binding", true,
                        shown.saveTarget == seed.saveTarget.copy(name = name, savedRef = noticeRef))
            }
            val saved = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals("Stored retry version", written.get(), saved.project)
            assertEquals(previous.project.id, saved.project.id)
            assertNotEquals(previous.project, saved.project)
            assertEquals(name, saved.project.name)
            assertEquals(frozen.first, saved.content.document)
            assertEquals(base, saved.content.resetDocument)
            assertNull(saved.content.linkedWork)
            assertEquals(setOf(name), ProStore.names(storage).toSet())
            // Construct the expected state without the publisher's saved() or bindSavedProject().
            val binding = seed.saveTarget.copy(name = name, savedRef = saved.project)
            val rebound = seed.history.copy(
                undo = listOf(prior.copy(saveTarget = binding)),
                redo = listOf(twice.copy(saveTarget = binding))
            )
            val baseline = seed.baselines.getValue(binding.workId)
                .copy(entryDocument = base, savedDocument = frozen.first)
            val expectedClean = brush.copy(saveTarget = binding, history = rebound,
                resetDocument = base, baselines = mapOf(binding.workId to baseline))
            val clean = snapshot()
            assertEquals(frozen.first, clean.first)
            assertEquals("Both history branches retain the layer, Reset and new project version",
                rebound, clean.second.history)
            assertEquals("Save preserves the frozen brush, target and viewer", expectedClean, clean.second)
            assertEquals(target.layerId, clean.first.layers[clean.second.selectedLayer].layerId)
            assertTrue(clean.second.isCheckpointReadyFor(clean.first))
            assertFalse(clean.second.isDirty(clean.first))
            tools.assertIsDisplayed().assertIsEnabled()
            attemptRetiredActions("After retry")
            paintRail("Eraser", clean, enabled = true) { _, _ ->
                native(click = true)
            }
            await("Native Eraser selected") { mismatch("eraser", true, session.eraserMode) }
            paintRail("Eraser", clean.first to clean.second.copy(eraserMode = true), enabled = true) { _, _ ->
                native(selected = true)
            }
            assertEquals(clean.first to clean.second.copy(eraserMode = true), snapshot())
            val pressure = brush.brushSettings.pressure
            button("Stylus pressure").assertIsEnabled().performTouchInput { click(center) }
            await("Touch changed pressure for the next stroke") {
                mismatch("pressure", !pressure, session.brushSettings.pressure)
            }
            val expected = brush.brushSettings.copy(pressure = !pressure)
            assertEquals(clean.first to clean.second.copy(eraserMode = true, brushSettings = expected), snapshot())
            stroke()
            await("One eraser stroke") {
                mismatch("dynamic strokes", 2, document.layers[1].brushDynamics.size)
                    ?: mismatch("matching checkpoint", true, session.isCheckpointReadyFor(document))
            }
            val after = snapshot()
            val revised = after.first.layers[1]
            val eraser = revised.edits.creative.strokes.last()
            assertTrue(eraser.erase)
            assertEquals(brush.brushColor, eraser.color)
            assertEquals(brush.brushSize, eraser.thickness, 0f)
            assertEquals(brush.brushOpacity, eraser.opacity, 0f)
            assertEquals(expected, revised.brushDynamics.last().dynamics.settings)
            assertEquals(2, revised.edits.creative.strokes.size)
            val earlier = revised.edits.creative.copy(strokes = revised.edits.creative.strokes.dropLast(1))
            assertEquals(ink, revised.copy(edits = revised.edits.copy(creative = earlier),
                brushDynamics = revised.brushDynamics.dropLast(1)))
            assertEquals(sibling, after.first.layers[0])
            assertEquals(target.layerId, revised.layerId)
            assertEquals(clean.first.copy(layers = listOf(sibling, revised)), after.first)
            val strokeHistory = rebound.copy(
                undo = rebound.undo + once.copy(saveTarget = binding), redo = emptyList()
            )
            val expectedStroke = expectedClean.copy(eraserMode = true, brushSettings = expected,
                contentRevision = brush.contentRevision + 1, history = strokeHistory, checkpointBinding = null)
            assertTrue(after.second.isCheckpointReadyFor(after.first))
            assertEquals("New stroke replaces the old Redo branch and preserves the Save target",
                expectedStroke, after.second.copy(checkpointBinding = null))
            assertTrue(after.second.isDirty(after.first))
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            await("Touch Undo restored the saved drawing") {
                mismatch("restored document", true, document == clean.first)
                    ?: mismatch("matching checkpoint", true, session.isCheckpointReadyFor(document))
            }
            val undone = snapshot()
            val eraserEntry = prior.copy(document = after.first, saveTarget = binding)
            val restored = expectedStroke.copy(contentRevision = brush.contentRevision + 2,
                history = rebound.copy(redo = listOf(eraserEntry)))
            assertEquals(frozen.first, undone.first)
            assertEquals(base, undone.second.resetDocument)
            assertEquals(binding, undone.second.saveTarget)
            assertEquals(target.layerId, undone.first.layers[undone.second.selectedLayer].layerId)
            assertTrue(undone.second.isCheckpointReadyFor(undone.first))
            assertEquals("Undo returns to saved ink with only the eraser on Redo",
                restored, undone.second.copy(checkpointBinding = null))
            assertFalse(undone.second.isDirty(undone.first))
            assertEquals(saved, ProStore.loadNamed(storage, name))
            assertEquals(2, started.get())
            assertTrue(switches.isEmpty())
            assertEquals(0, backCalls)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                val retiring = android.os.SystemClock.elapsedRealtime()
                synchronized(admission) { closed = true }
                release.complete(Unit)
                if (installAttempted) {
                    rule.runOnIdle { mounted = false }
                    rule.waitForIdle()
                }
                // The screen verifies originals on IO before invoking the writer. A requested
                // save that never entered cannot prove retirement with an empty 0/0 count.
                fun retirementProblem() = mismatch("admission sealed", true, closed)
                    ?: mismatch("owner attached", installAttempted, attached)
                    ?: mismatch("owner disposed", installAttempted, disposed)
                    ?: mismatch("late admissions", 0, refused)
                    ?: mismatch("requested writers", requested, started.get())
                    ?: mismatch("completed writers", requested, finished.get())
                await("Paint owner and requested writers retired", retiring) {
                    synchronized(admission) { retirementProblem() }
                }
                synchronized(admission) {
                    val problem = retirementProblem()
                    check(problem == null) { "Paint cleanup refused: " + problem }
                    check(android.os.SystemClock.elapsedRealtime() - retiring < 15_000L) { "Late Paint cleanup" }
                    check(folder.deleteRecursively()) { "Could not retire isolated Paint storage" }
                }
            } catch (cleanup: Throwable) {
                val first = primary ?: throw cleanup
                if (cleanup !== first) first.addSuppressed(cleanup)
            }
        }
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
                rule.onNodeWithText("Saving project…", substring = false).assertIsDisplayed()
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
