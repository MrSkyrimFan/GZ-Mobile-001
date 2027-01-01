package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.ProColorRangeMask
import com.greenezone.gzphotoeditor.editor.ProColorRangeOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangePick
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinement
import com.greenezone.gzphotoeditor.editor.ProColorRangeRefinementOperation
import com.greenezone.gzphotoeditor.editor.ProColorRangeSettings
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProSavedSelectionChannel
import com.greenezone.gzphotoeditor.editor.ProSavedSelections
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPhotoRange
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMaskArtboardPose
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskAttachment
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.roundToInt
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProHierarchyGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val blue: Uri, val red: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var singlePickers = 0
        var multiplePickers = 0
        var destinations = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val group get() = requireNotNull(document.layerTree).roots.single() as ProLayerNode.Group
    }

    @Test fun groupsAdjacentPhotosAndPersistsOpacityLockAndUngroupHistory() = withWork { work, owned ->
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
        waitForEditableCanvas()
        val start = snapshot(work)
        assertEquals(listOf(work.blue.toString(), work.red.toString()), start.document.layers.map { it.uri })
        val ids = start.document.layers.map { requireNotNull(it.layerId) }

        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsOn()
        tapTag("pro-layer-0")
        rule.onNodeWithTag("pro-layer-0").assertIsOn()
        assertEquals(start.document, snapshot(work).document)
        assertEquals(start.session.history, snapshot(work).session.history)
        tapTag("pro-group-create")
        waitForGroup(work) { it.name == "Group" }
        val created = snapshot(work)
        val groupId = created.group.id
        assertEquals(ids, requireNotNull(created.document.layerTree).paintOrder)
        assertEquals(ids, created.group.children.map { it.id })
        assertEquals(start.document.layers, created.document.layers)
        assertEquals(1f, created.group.opacity, 0f)
        assertCheckpoint(start, created)
        rule.onNodeWithTag("pro-group-$groupId").performScrollTo().assertIsSelected()

        tapTag("pro-group-opacity")
        waitForGroup(work) { it.opacity in 0.45f..0.55f }
        val opacity = snapshot(work)
        assertTrue("Physical midpoint must commit a half-opacity group", opacity.group.opacity in 0.45f..0.55f)
        assertEquals(created.document.layers, opacity.document.layers)
        assertCheckpoint(created, opacity)

        tapTag("pro-group-rename")
        rule.onNode(hasText("Rename group", substring = false) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        val nameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        nameField.performTextClearance()
        nameField.performTextInput("Quiet stack")
        tapDialogSave()
        waitForGroup(work) { it.name == "Quiet stack" }
        val renamed = snapshot(work)
        assertEquals(groupId, renamed.group.id)
        assertEquals(opacity.group.opacity, renamed.group.opacity, 0f)
        assertCheckpoint(opacity, renamed)

        tapTag("pro-group-lock")
        waitForGroup(work) { it.locked }
        val locked = snapshot(work)
        assertCheckpoint(renamed, locked)
        assertTrue(ids.none(requireNotNull(locked.document.layerTree)::canEdit))
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        rule.onNode(hasText("Locked by group", substring = true) and hasAnyAncestor(hasTestTag("pro-layer-1")),
            useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val hidden = rule.onNodeWithTag("pro-layer-visibility-1").performScrollTo()
            .assertIsDisplayed().assertIsNotEnabled()
        hidden.performTouchInput { click(center) }
        val afterLockedAttempt = snapshot(work)
        assertEquals(locked.document, afterLockedAttempt.document)
        assertEquals(locked.session.history, afterLockedAttempt.session.history)
        assertEquals(locked.session.contentRevision, afterLockedAttempt.session.contentRevision)

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(locked.document, saved.content.document)
        assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
        val alpha = (locked.group.opacity * 255).roundToInt()
        val beforeOpen = exportPng(work, owned, chooseFormat = true)
        assertAllPixels(Color.argb(alpha, 255, 0, 0), beforeOpen)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == saved.content.document && work.session.value.saveTarget.savedRef == saved.project
        }
        waitForEditableCanvas()
        assertEquals(locked.group, snapshot(work).group)
        assertArrayEquals(beforeOpen, exportPng(work, owned, chooseFormat = true))

        rule.openProTool("Layers")
        tapTag("pro-group-$groupId")
        tapTag("pro-group-lock")
        waitForGroup(work) { !it.locked }
        val unlocked = snapshot(work)
        assertEquals(groupId, unlocked.group.id)
        tapTag("pro-group-ungroup")
        rule.waitUntil(15_000) {
            val tree = work.document.value.layerTree
            tree == null || tree.roots.none { it is ProLayerNode.Group }
        }
        val ungrouped = snapshot(work)
        assertEquals(unlocked.document.layers, ungrouped.document.layers)
        assertCheckpoint(unlocked, ungrouped)
        rule.onAllNodesWithTag("pro-group-$groupId").assertCountEquals(0)
        assertAllPixels(Color.RED, exportPng(work, owned, chooseFormat = false))

        rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == unlocked.document }
        val undone = snapshot(work)
        assertEquals(unlocked.group, undone.group)
        assertEquals(unlocked.session.history.undo, undone.session.history.undo)
        assertEquals(listOf(ungrouped.document), undone.session.history.redo.map { it.document })
        assertArrayEquals(beforeOpen, exportPng(work, owned, chooseFormat = false))

        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))
        rule.runOnIdle {
            assertEquals(1, work.singlePickers)
            assertEquals(1, work.multiplePickers)
            assertEquals(4, work.destinations)
        }
    }

    @Test fun replaceRefusesDiscardedGroupUnlockAndAllowsSavedUnlock() = withReplaceWork { work, report ->
        val ids = openReplacementPhotos(work, report)
        report.stage("Create Group touches")
        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        tapTag("pro-layer-0")
        tapTag("pro-group-create")
        waitForReplacementGroup(work, report, "Group created", expectedLock = null)
        val groupId = snapshot(work).group.id
        report.stage("Group lock touch")
        tapTag("pro-group-lock")
        waitForReplacementGroup(work, report, "Group locked", expectedLock = true)
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        rule.onNodeWithText("Replace image", substring = false).assertDoesNotExist()
        saveReplacementBaseline(work, report)

        report.stage("Unsaved group unlock touches")
        tapTag("pro-group-$groupId")
        tapTag("pro-group-lock")
        waitForReplacementGroup(work, report, "Unsaved group unlock", expectedLock = false)
        tapTag("pro-layer-1")
        assertDiscardedUnlockRefused(work, ids.last(), report)

        saveReplacementBaseline(work, report)
        val clean = snapshot(work)
        val receiver = ids.last()
        assertTrue(requireNotNull(clean.document.layerTree).canEdit(receiver))
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        assertReplacementUsesRetainedPhoto(work, clean, clean, discard = false, report = report)
        val replaced = snapshot(work)

        fun receiverIndex(document: ProDocument) = document.layers.withIndex().single {
            it.value.layerId == receiver
        }.index

        val originalIndex = receiverIndex(clean.document)
        val replacedIndex = receiverIndex(replaced.document)
        val original = clean.document.layers[originalIndex]
        val replacement = replaced.document.layers[replacedIndex]
        val originalPlacement = requireNotNull(original.sourcePlacement)
        val replacementPlacement = requireNotNull(replacement.sourcePlacement)
        assertEquals(originalIndex, clean.session.selectedLayer)
        assertEquals(replacedIndex, replaced.session.selectedLayer)
        assertEquals(work.red.toString(), original.uri)
        assertEquals(work.blue.toString(), replacement.uri)
        assertNotEquals(originalPlacement.id, replacementPlacement.id)
        assertEquals(originalPlacement.copy(id = replacementPlacement.id), replacementPlacement)

        val originalEntry = ProHistoryEntry(clean.document, clean.session.resetDocument, originalIndex, clean.session.saveTarget)
        val replacementEntry = ProHistoryEntry(
            replaced.document, replaced.session.resetDocument, replacedIndex, replaced.session.saveTarget
        )
        val afterReplace = ProHistory(undo = (clean.session.history.undo + originalEntry).takeLast(35))
        val afterUndo = ProHistory(undo = afterReplace.undo.dropLast(1), redo = listOf(replacementEntry))
        assertEquals(afterReplace, replaced.session.history)

        fun restore(
            label: String, before: Snapshot, expected: ProHistoryEntry, expectedHistory: ProHistory
        ): Snapshot {
            val mapped = receiverIndex(expected.document)
            assertEquals(mapped, expected.selectedLayer)
            report.stage("$label touch")
            rule.onNode(
                hasContentDescription(label, substring = false) and hasAnyAncestor(hasTestTag("workspace-header"))
            ).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            replaceWait(report, "$label publication",
                listOf("session", "document", "contentRevision", "sourceRevision", "history")) { sample ->
                val published = sample.capture("session", "available") { work.session.value }
                sample.observe("document", "requested $label document") { term ->
                    val matches = work.document.value == expected.document
                    term.result(if (matches) "matches" else "different", matches)
                } && sample.observe("contentRevision", "next revision") { term ->
                    val actual = published.contentRevision
                    val expectedRevision = before.session.contentRevision + 1L
                    term.expected = expectedRevision
                    term.result(actual, actual == expectedRevision)
                } && sample.observe("sourceRevision", "next revision") { term ->
                    val actual = published.sourceRevision
                    val expectedRevision = before.session.sourceRevision + 1L
                    term.expected = expectedRevision
                    term.result(actual, actual == expectedRevision)
                } && sample.observe("history", "ordered $label history") { term ->
                    val matches = published.history == expectedHistory
                    term.result(if (matches) "matches" else "different", matches)
                }
            }
            report.stage("$label settled assertions")
            val after = snapshot(work)
            assertEquals(expected.document, after.document)
            assertEquals(expected.resetDocument, after.session.resetDocument)
            assertEquals(expected.saveTarget, after.session.saveTarget)
            assertEquals(expectedHistory, after.session.history)
            assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
            assertEquals(before.session.sourceRevision + 1L, after.session.sourceRevision)
            val selected = after.session.selectedLayer
            assertEquals(mapped, selected)
            assertEquals(receiver, after.document.layers[selected].layerId)
            assertEquals(expected.document.layers[mapped], after.document.layers[selected])
            assertEquals(clean.document.layers.first(), after.document.layers.first())
            rule.onNodeWithTag("pro-layer-$mapped").assertIsSelected()
            assertEquals(saved, ProStore.loadNamed(work.context, work.name))
            assertArrayEquals(blueBytes, bytes(work.blue))
            assertArrayEquals(redBytes, bytes(work.red))
            rule.runOnIdle {
                assertEquals(2, work.singlePickers)
                assertEquals(1, work.multiplePickers)
            }
            return after
        }

        val undone = restore("Undo", replaced, originalEntry, afterUndo)
        restore("Redo", undone, replacementEntry, afterReplace)
    }

    @Test fun replaceRefusesDiscardedLeafUnlockAndIgnoresLockedSibling() = withReplaceWork { work, report ->
        val ids = openReplacementPhotos(work, report)
        assertEquals(2, ids.distinct().size)
        val (siblingId, targetId) = ids
        val originalBlue = bytes(work.blue)
        val originalRed = bytes(work.red)
        val topologyTerms = listOf(
            "photo count", "photo kind", "photo identities", "layer tree", "root count",
            "sibling direct leaf", "target direct leaf", "root identities",
            "sibling locked", "target locked", "sibling editable", "target editable"
        )

        fun directLeaves(
            document: ProDocument, siblingLocked: Boolean, targetLocked: Boolean, sample: ReplaceSample
        ): Boolean {
            val photos = document.layers
            if (!sample.observe("photo count", 2) { term -> term.result(photos.size, photos.size == 2) }) return false
            if (!sample.observe("photo kind", "two image layers") { term ->
                val matches = photos.all { it.kind == ProLayerKind.IMAGE }
                term.result(if (matches) "two image layers" else "different", matches)
            }) return false
            if (!sample.observe("photo identities", "original sibling then target") { term ->
                val matches = photos.map { it.layerId } == ids
                term.result(if (matches) "matches" else "different", matches)
            }) return false
            val tree = sample.capture("layer tree", "present") { document.layerTree } ?: return false
            val roots = tree.roots
            if (!sample.observe("root count", 2) { term -> term.result(roots.size, roots.size == 2) }) return false
            val sibling = sample.capture("sibling direct leaf", "direct layer", "direct layer", "non-layer") {
                roots[0] as? ProLayerNode.Layer
            } ?: return false
            val target = sample.capture("target direct leaf", "direct layer", "direct layer", "non-layer") {
                roots[1] as? ProLayerNode.Layer
            } ?: return false
            return sample.observe("root identities", "original sibling then target") { term ->
                val matches = sibling.id == siblingId && target.id == targetId
                term.result(if (matches) "matches" else "different", matches)
            } && sample.observe("sibling locked", siblingLocked) { term ->
                val locked = sibling.locked
                term.result(locked, locked == siblingLocked)
            } && sample.observe("target locked", targetLocked) { term ->
                val locked = target.locked
                term.result(locked, locked == targetLocked)
            } && sample.observe("sibling editable", !siblingLocked) { term ->
                val editable = tree.canEdit(siblingId)
                term.result(editable, editable != siblingLocked)
            } && sample.observe("target editable", !targetLocked) { term ->
                val editable = tree.canEdit(targetId)
                term.result(editable, editable != targetLocked)
            }
        }

        fun assertDirectLeaves(phase: String, document: ProDocument, siblingLocked: Boolean, targetLocked: Boolean) {
            report.stage(phase)
            val sample = ReplaceSample(1, topologyTerms)
            val accepted = directLeaves(document, siblingLocked, targetLocked, sample)
            sample.matches = accepted
            if (!accepted) {
                throw AssertionError("$phase ${sample.report()}")
            }
        }

        fun awaitDirectLeaves(phase: String, siblingLocked: Boolean, targetLocked: Boolean) {
            replaceWait(report, phase, topologyTerms) { sample ->
                directLeaves(work.document.value, siblingLocked, targetLocked, sample)
            }
        }

        fun assertSelectedTarget(current: Snapshot) {
            val selected = current.session.selectedLayer
            assertEquals(targetId, current.document.layers.getOrNull(selected)?.layerId)
            rule.onNodeWithTag("pro-layer-$selected").assertIsSelected()
        }

        report.stage("Ordinary photo identities before first Lock")
        val beforeLock = snapshot(work).document
        assertNull("The ordinary photo setup is flat before Lock", beforeLock.layerTree)
        assertEquals(ids, beforeLock.layers.map { it.layerId })
        assertEquals(listOf(work.blue.toString(), work.red.toString()), beforeLock.layers.map { it.uri })
        assertTrue("Expected two ordinary image layers before Lock", beforeLock.layers.all {
            it.kind == ProLayerKind.IMAGE && it.precisionPng16 == null && it.originalIdentity == null
        })
        report.stage("Direct target lock touches")
        tapTag("pro-layer-1")
        tapTag("pro-layer-lock")
        awaitDirectLeaves("Direct target lock publication", false, true)
        rule.onNodeWithText("Replace image", substring = false).assertDoesNotExist()
        saveReplacementBaseline(work, report)
        val locked = snapshot(work)
        assertSelectedTarget(locked)
        val savedLocked = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(savedLocked.project, locked.session.saveTarget.savedRef)
        assertEquals(locked.document, savedLocked.content.document)
        assertDirectLeaves("Save 1 saved direct target lock", savedLocked.content.document, false, true)

        report.stage("Unsaved direct target unlock touch")
        tapTag("pro-layer-lock")
        awaitDirectLeaves("Unsaved direct target unlock publication", false, false)
        val unlocked = snapshot(work)
        assertDirectLeaves("Unsaved unlock live direct leaves", unlocked.document, false, false)
        assertSelectedTarget(unlocked)
        assertEquals(savedLocked.project, unlocked.session.saveTarget.savedRef)
        assertEquals(savedLocked, ProStore.loadNamed(work.context, work.name))
        assertDiscardedUnlockRefused(work, targetId, report)
        assertEquals(savedLocked, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(originalBlue, bytes(work.blue))
        assertArrayEquals(originalRed, bytes(work.red))

        report.stage("Unrelated direct sibling lock touches")
        tapTag("pro-layer-0")
        tapTag("pro-layer-lock")
        awaitDirectLeaves("Unrelated direct sibling lock publication", true, false)
        tapTag("pro-layer-1")
        saveReplacementBaseline(work, report)
        val clean = snapshot(work)
        assertSelectedTarget(clean)
        assertDirectLeaves("Save 2 live sibling-only direct lock", clean.document, true, false)
        val savedBeforeRename = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(savedBeforeRename.project, clean.session.saveTarget.savedRef)
        assertEquals(clean.document, savedBeforeRename.content.document)
        assertDirectLeaves("Save 2 saved sibling-only direct lock", savedBeforeRename.content.document, true, false)
        val cleanTarget = clean.document.layers.last()
        val dirtyName = "Unsaved photo name"
        assertNotEquals(dirtyName, cleanTarget.name)

        report.stage("Unsaved Rename touches")
        tapText("Rename", scroll = true)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(dirtyName)
        tapDialogSave()
        replaceWait(report, "Unsaved Rename publication", topologyTerms + "target name") { sample ->
            val document = work.document.value
            directLeaves(document, true, false, sample) && sample.observe("target name", dirtyName) { term ->
                val matches = document.layers.last().name == dirtyName
                term.result(if (matches) "matches" else "different", matches)
            }
        }
        report.stage("Unsaved Rename and earlier named-record assertions")
        val dirty = snapshot(work)
        assertSelectedTarget(dirty)
        assertEquals(cleanTarget.copy(name = dirtyName), dirty.document.layers.last())
        assertEquals(clean.document.layers.first(), dirty.document.layers.first())
        assertEquals(savedBeforeRename.project, dirty.session.saveTarget.savedRef)
        assertEquals(savedBeforeRename, ProStore.loadNamed(work.context, work.name))
        assertReplacementUsesRetainedPhoto(work, clean, dirty, discard = true, report = report)

        val replaced = snapshot(work)
        assertDirectLeaves("Retained recipient and unchanged direct sibling", replaced.document, true, false)
        assertSelectedTarget(replaced)
        assertEquals(clean.document.layers.first(), replaced.document.layers.first())
        assertEquals(cleanTarget.name, replaced.document.layers.last().name)
        assertEquals(savedBeforeRename.project, replaced.session.saveTarget.savedRef)
        assertEquals(savedBeforeRename, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(originalBlue, bytes(work.blue))
        assertArrayEquals(originalRed, bytes(work.red))
    }

    private fun openReplacementPhotos(work: Work, report: ReplaceReport? = null): List<String> {
        report?.stage("New Photo touch")
        option("New Photo")
        if (report == null) {
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
            waitForEditableCanvas()
        } else {
            replaceWait(report, "First photo publication",
                listOf("photo layers", "layer count", "photo source")) { sample ->
                val layers = sample.capture("photo layers", "present") { work.document.value.layers }
                sample.observe("layer count", 1) { term ->
                    val actual = layers.size
                    term.result(actual, actual == 1)
                } && sample.observe("photo source", "first photo") { term ->
                    val actual = layers[0].uri
                    val matches = actual == work.blue.toString()
                    val observed = when {
                        matches -> "matches"
                        actual.isEmpty() -> "missing"
                        else -> "different"
                    }
                    term.result(observed, matches)
                }
            }
            waitForEditableCanvas(report, "First editable canvas")
        }
        report?.stage("Add Photo touch")
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        if (report == null) {
            rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
            waitForEditableCanvas()
        } else {
            replaceWait(report, "Second photo publication", listOf("layer count")) { sample ->
                sample.observe("layer count", 2) { term ->
                    val actual = work.document.value.layers.size
                    term.result(actual, actual == 2)
                }
            }
            waitForEditableCanvas(report, "Second editable canvas")
        }
        report?.stage("Photo picker and layer assertions")
        val photos = snapshot(work).document.layers
        assertEquals(listOf(work.blue.toString(), work.red.toString()), photos.map { it.uri })
        rule.runOnIdle {
            assertEquals(1, work.singlePickers)
            assertEquals(1, work.multiplePickers)
        }
        return photos.map { requireNotNull(it.layerId) }
    }

    private fun saveReplacementBaseline(work: Work, report: ReplaceReport? = null) {
        val phase = report?.nextSave()
        if (phase != null) report?.stage("$phase capture and touch")
        val capture = snapshot(work)
        option("Save project")
        if (capture.session.saveTarget.savedRef == null) {
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            tapDialogSave()
        }
        if (report == null) {
            waitText("Editable Pro project saved")
            rule.waitUntil(15_000) {
                val ref = work.session.value.saveTarget.savedRef
                ref != null && ref != capture.session.saveTarget.savedRef
            }
        } else {
            waitText("Editable Pro project saved", report = report, phase = "$phase notice")
            replaceWait(report, "$phase reference publication",
                listOf("saved reference", "saved reference change")) { sample ->
                val ref = sample.capture("saved reference", "present") { work.session.value.saveTarget.savedRef }
                ref != null && sample.observe("saved reference change", "different from captured reference") { term ->
                    val changed = ref != capture.session.saveTarget.savedRef
                    term.result(if (changed) "changed" else "stationary", changed)
                }
            }
            report.stage("$phase saved-record assertions")
        }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(capture.document, saved.content.document)
        assertEquals(saved.project, snapshot(work).session.saveTarget.savedRef)
    }

    private fun discardReplacementPrompt() {
        rule.onNode(hasText("Unsaved Pro changes", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        rule.onNode(hasText("Discard", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun assertDiscardedUnlockRefused(work: Work, targetId: String, report: ReplaceReport? = null) {
        report?.stage("Discarded unlock preconditions")
        val before = snapshot(work)
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        assertEquals(targetId, before.document.layers[before.session.selectedLayer].layerId)
        assertTrue(requireNotNull(before.document.layerTree).canEdit(targetId))
        assertFalse(requireNotNull(saved.content.document.layerTree).canEdit(targetId))
        assertEquals(before.document.layers.map { it.layerId }, saved.content.document.layers.map { it.layerId })

        report?.stage("Discarded unlock Replace and Discard touches")
        tapText("Replace image", scroll = true)
        discardReplacementPrompt()
        waitText("The selected image is locked or unavailable in the work being kept. Current work kept.",
            report = report, phase = "Discarded unlock refusal notice")
        report?.stage("Discarded unlock stationary assertions")
        rule.runOnIdle { assertEquals(1, work.singlePickers) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        val after = snapshot(work)
        assertEquals(before.document, after.document)
        assertEquals(before.session.history, after.session.history)
        assertEquals(before.session.saveTarget, after.session.saveTarget)
        assertEquals(before.session.resetDocument, after.session.resetDocument)
        assertEquals(before.session.selectedLayer, after.session.selectedLayer)
        assertEquals(before.session.contentRevision, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))
    }

    private fun assertReplacementUsesRetainedPhoto(
        work: Work, clean: Snapshot, before: Snapshot, discard: Boolean, report: ReplaceReport? = null
    ) {
        report?.stage("Retained Replace preconditions")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        val red = clean.document.layers.last()
        assertEquals(red.layerId, before.document.layers[before.session.selectedLayer].layerId)
        assertEquals(work.red.toString(), red.uri)

        report?.stage("Retained Replace touch")
        tapText("Replace image", scroll = true)
        if (discard) discardReplacementPrompt()
        waitText("Source replaced. Layer edits preserved.", report = report, phase = "Retained Replace notice")
        report?.stage("Retained Replace publication assertions")
        rule.runOnIdle { assertEquals(2, work.singlePickers) }
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        val after = snapshot(work)
        val replacement = after.document.layers.last()
        assertEquals(work.blue.toString(), replacement.uri)
        assertNotEquals(red.nativePlacementId, replacement.nativePlacementId)
        assertEquals(red.copy(uri = replacement.uri, sourcePlacement = replacement.sourcePlacement), replacement)
        assertEquals(clean.document.copy(layers = listOf(clean.document.layers.first(), replacement)), after.document)
        assertEquals(clean.session.saveTarget, after.session.saveTarget)
        assertEquals(clean.session.resetDocument, after.session.resetDocument)
        assertEquals(before.session.selectedLayer, after.session.selectedLayer)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision + 1L, after.session.sourceRevision)
        val undo = after.session.history.undo
        if (discard) assertEquals(1, undo.size)
        else assertEquals(clean.session.history.undo, undo.dropLast(1))
        assertEquals(clean.document, undo.last().document)
        assertEquals(clean.session.resetDocument, undo.last().resetDocument)
        assertTrue(after.session.history.redo.isEmpty())
        assertEquals(saved, ProStore.loadNamed(work.context, work.name))
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))
    }

    @Test fun sameNameVisibilityTargetsKeepLeafFlagsSeparateFromHiddenAndLockedGroups() = withWork { work, _ ->
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
        waitForEditableCanvas()
        val sharedName = "Same photo"
        for (index in 0..1) {
            tapTag("pro-layer-$index")
            tapText("Rename", scroll = true)
            rule.onNode(hasText("Rename layer", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(sharedName)
            tapDialogSave()
            rule.waitUntil(15_000) { work.document.value.layers[index].name == sharedName }
        }
        val flat = snapshot(work)
        assertNull(flat.document.layerTree)
        assertEquals(listOf(sharedName, sharedName), flat.document.layers.map { it.name })
        for (index in 0..1) {
            rule.onNodeWithTag("pro-layer-$index").performScrollTo()
                .assertTextContains("$sharedName, layer ${index + 1}")
            rule.onNodeWithContentDescription("Hide $sharedName, layer ${index + 1}", substring = false)
                .performScrollTo().assertIsDisplayed().assertIsEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Layer visibility on"))
        }
        rule.onNodeWithContentDescription("Hide $sharedName, layer 1", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { !work.document.value.layers[0].visible }
        val flatHidden = snapshot(work)
        assertCheckpoint(flat, flatHidden)
        assertEquals(flat.document.copy(layers = listOf(flat.document.layers[0].copy(visible = false),
            flat.document.layers[1])), flatHidden.document)
        rule.onNodeWithContentDescription("Show $sharedName, layer 1", substring = false)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Layer visibility off"))
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == flat.document }

        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        tapTag("pro-layer-0")
        tapTag("pro-group-create")
        waitForGroup(work) { it.visible && it.children.size == 2 }
        val group = snapshot(work).group
        tapTag("pro-group-visibility")
        waitForGroup(work) { !it.visible }
        tapTag("pro-layer-1")
        rule.waitForIdle()
        for (index in 0..1) {
            rule.onNodeWithTag("pro-layer-$index").performScrollTo()
                .assertTextContains("$sharedName, layer ${index + 1}")
                .assertTextContains("Hidden by group", substring = true)
        }
        val leafOn = snapshot(work)
        assertFalse(leafOn.group.visible)
        assertTrue(leafOn.document.layers.all { it.visible })
        val on = rule.onNodeWithContentDescription("Hide $sharedName, layer 2", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
            .assertTextContains("Visibility on")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "Layer visibility on · Hidden by group"))
        on.performTouchInput { click(center) }
        rule.waitUntil(15_000) { !work.document.value.layers[1].visible }
        val leafOff = snapshot(work)
        assertCheckpoint(leafOn, leafOff)
        assertEquals(leafOn.document.copy(layers = listOf(leafOn.document.layers[0],
            leafOn.document.layers[1].copy(visible = false))), leafOff.document)
        assertEquals(leafOn.group, leafOff.group)
        rule.onNodeWithTag("pro-layer-1").assertTextContains("Hidden by group", substring = true)
        rule.onNodeWithContentDescription("Show $sharedName, layer 2", substring = false)
            .assertIsEnabled().assertTextContains("Visibility off")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "Layer visibility off · Hidden by group"))
        rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == leafOn.document }
        rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == leafOff.document }
        val restoredOff = snapshot(work)
        rule.onNodeWithContentDescription("Show $sharedName, layer 2", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { work.document.value == leafOn.document }
        val restoredOn = snapshot(work)
        assertCheckpoint(restoredOff, restoredOn)
        assertFalse(restoredOn.group.visible)
        assertEquals(leafOn.group, restoredOn.group)

        tapTag("pro-group-${group.id}")
        tapTag("pro-group-lock")
        waitForGroup(work) { it.locked && !it.visible }
        tapTag("pro-layer-1")
        rule.onNodeWithTag("pro-layer-1").assertIsSelected()
        val blocked = rule.onNodeWithContentDescription("Hide $sharedName, layer 2", substring = false)
            .performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "Layer visibility on · Hidden by group"))
        rule.waitForIdle()
        val locked = snapshot(work)
        blocked.performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals(locked, snapshot(work))
        assertEquals(listOf(sharedName, sharedName), locked.document.layers.map { it.name })
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))
    }

    @Test fun actualClipAndIndividualLockKeepTheBaseEdgeAndOneHistoryPerAction() =
        withWork(bluePixel = Color.argb(128, 0, 0, 255)) { work, owned ->
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.blue.toString() }
            waitForEditableCanvas()
            rule.openProTool("Layers")
            tapText("+ Add layer", scroll = true)
            tapText("Add Photo", scroll = true)
            rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
            waitForEditableCanvas()
            tapTag("pro-layer-1")
            val original = snapshot(work)
            val lowerId = requireNotNull(original.document.layers.first().layerId)
            val upperId = requireNotNull(original.document.layers.last().layerId)
            fun upper() = work.document.value.layerTree?.node(upperId) as? ProLayerNode.Layer

            tapTag("pro-layer-clip")
            rule.waitUntil(15_000) { upper()?.clippingBase == lowerId }
            val clipped = snapshot(work)
            assertCheckpoint(original, clipped)
            assertEquals(original.document.layers, clipped.document.layers)
            assertAllPixels(Color.argb(128, 255, 0, 0), exportPng(work, owned, chooseFormat = true))

            tapTag("pro-layer-lock")
            rule.waitUntil(15_000) { upper()?.locked == true }
            val locked = snapshot(work)
            assertCheckpoint(clipped, locked)
            val release = rule.onNodeWithTag("pro-layer-clip").performScrollTo()
                .assertIsDisplayed().assertIsNotEnabled()
            release.performTouchInput { click(center) }
            assertEquals(locked.document, snapshot(work).document)
            assertEquals(locked.session.history, snapshot(work).session.history)

            tapTag("pro-layer-lock")
            rule.waitUntil(15_000) { upper()?.locked == false }
            val unlocked = snapshot(work)
            assertCheckpoint(locked, unlocked)
            tapTag("pro-layer-clip")
            rule.waitUntil(15_000) { upper() != null && upper()?.clippingBase == null }
            val released = snapshot(work)
            assertCheckpoint(unlocked, released)
            assertEquals(original.document.layers, released.document.layers)
            assertAllPixels(Color.RED, exportPng(work, owned, chooseFormat = false))
        }

    @Test fun movingGroupCarriesBothClippingBasesAndKeepsItsMaskAndOpacityThroughNamedOpen() =
        withWork { work, owned ->
            fun id(index: Int) = "3a2d94d6-06ce-4b11-8c26-" + index.toString().padStart(12, '0')
            fun rect(index: Int, name: String, x: Int, y: Int, width: Int, height: Int, color: Int) =
                ProLayer(
                    uri = "", name = name, x = x / 64f, y = y / 64f, kind = ProLayerKind.SHAPE, layerId = id(index),
                    edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay(
                        kind = ShapeKind.RECTANGLE, width = width / 64f, height = height / 64f, color = color, filled = true
                    ))))
                )
            val a = rect(1, "Group red", 24, 32, 32, 32, Color.RED)
            val aClip = rect(2, "Group blue clip", 34, 32, 28, 32, Color.BLUE)
            val b = rect(3, "Neighbor base", 40, 32, 32, 32, Color.GREEN)
            val bClip = rect(4, "Neighbor yellow clip", 44, 32, 16, 32, Color.YELLOW)
            val ordinaryBottom = rect(5, "Corner red", 6, 54, 8, 8, Color.RED)
            val ordinaryTop = rect(6, "Corner magenta", 6, 54, 8, 8, Color.MAGENTA)
            val space = ProPixelSize(64, 64)
            val mask = ProGroupMask(id(8), id(7), space, coverage = ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(32.5f / 64, 32.5f / 64)), .045f, 0)
            )))
            val group = ProLayerNode.Group(id(7), "Masked group", listOf(ProLayerNode.Layer(id(1))),
                opacity = .5f, mask = mask)
            val groupClip = ProLayerNode.Layer(id(2), clippingBase = id(7))
            val neighbor = ProLayerNode.Layer(id(3))
            val neighborClip = ProLayerNode.Layer(id(4), clippingBase = id(3))
            val unaffected = listOf(ProLayerNode.Layer(id(5)), ProLayerNode.Layer(id(6)))
            val tree = ProLayerTree(listOf(group, groupClip, neighbor, neighborClip) + unaffected)
            val initial = ProDocument(listOf(a, aClip, b, bClip, ordinaryBottom, ordinaryTop),
                background = ProBackground.TRANSPARENT, canvasSize = space, layerTree = tree)
            val sourceName = "Clipped group source"
            assertTrue(ProStore.save(work.context, sourceName, initial))
            option("Open project…")
            tapText(sourceName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName
            }
            waitForEditableCanvas()
            val initialPixels = exportPng(work, owned, chooseFormat = true)
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * 64 + x]
            assertEquals(Color.GREEN, at(initialPixels, 28, 32))
            assertEquals(Color.YELLOW, at(initialPixels, 37, 32))
            assertEquals(Color.MAGENTA, at(initialPixels, 6, 54))

            rule.openProTool("Layers")
            tapTag("pro-layer-2")
            tapTag("pro-group-${group.id}")
            rule.onNodeWithTag("pro-group-backward").assertIsNotEnabled()
            val before = snapshot(work)
            assertEquals(id(3), before.document.layers[before.session.selectedLayer].layerId)
            tapTag("pro-group-forward")
            val shiftedIds = listOf(id(3), id(4), id(1), id(2), id(5), id(6))
            rule.waitUntil(15_000) { work.document.value.layerTree?.paintOrder == shiftedIds }
            val shifted = snapshot(work)
            assertCheckpoint(before, shifted)
            assertEquals(id(3), shifted.document.layers[shifted.session.selectedLayer].layerId)
            rule.onNodeWithTag("pro-group-${group.id}").assertIsSelected()
            assertEquals(listOf(neighbor, neighborClip, group, groupClip) + unaffected,
                shifted.document.layerTree?.roots)
            assertEquals(listOf(b, bClip, a, aClip, ordinaryBottom, ordinaryTop), shifted.document.layers)
            assertEquals(mask, (shifted.document.layerTree?.node(id(7)) as ProLayerNode.Group).mask)

            val movedPixels = exportPng(work, owned, chooseFormat = false)
            fun verify(pixels: IntArray, x: Int, y: Int, expected: Int) {
                val actual = at(pixels, x, y)
                assertEquals(Color.alpha(expected), Color.alpha(actual))
                assertTrue("Red at ($x,$y)", kotlin.math.abs(Color.red(expected) - Color.red(actual)) <= 1)
                assertTrue("Green at ($x,$y)", kotlin.math.abs(Color.green(expected) - Color.green(actual)) <= 1)
                assertTrue("Blue at ($x,$y)", kotlin.math.abs(Color.blue(expected) - Color.blue(actual)) <= 1)
            }
            verify(movedPixels, 28, 32, Color.rgb(0, 127, 128))
            verify(movedPixels, 37, 32, Color.rgb(127, 127, 128))
            assertEquals(Color.GREEN, at(movedPixels, 32, 32)) // The moved mask hole still exposes the neighbor.
            assertEquals(0x800000ff.toInt(), at(movedPixels, 21, 32)) // Clip and group opacity once.
            assertEquals(0x80ff0000.toInt(), at(movedPixels, 10, 32)) // Base contribution away from both clips.
            assertEquals(Color.YELLOW, at(movedPixels, 42, 32)) // Group blue never crossed its own base edge.
            assertEquals(Color.GREEN, at(movedPixels, 53, 32))
            assertEquals(Color.TRANSPARENT, at(movedPixels, 58, 32))

            fun history(label: String) {
                rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            assertArrayEquals(initialPixels, exportPng(work, owned, chooseFormat = false))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == shifted.document }
            option("Save project as…")
            val nameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            nameField.performTextReplacement(work.name)
            nameField.assertTextContains(work.name, substring = false)
            tapDialogSave()
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(shifted.document, saved.content.document)
            assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == shifted.document && work.session.value.saveTarget.savedRef == saved.project
            }
            waitForEditableCanvas()
            assertArrayEquals(movedPixels, exportPng(work, owned, chooseFormat = true))

            rule.openProTool("Layers")
            tapTag("pro-layer-5")
            val ordinaryBefore = snapshot(work)
            tapText("↓ Behind", scroll = true)
            rule.waitUntil(15_000) {
                work.document.value.layerTree?.paintOrder == shiftedIds.take(4) + listOf(id(6), id(5))
            }
            val ordinaryAfter = snapshot(work)
            assertCheckpoint(ordinaryBefore, ordinaryAfter)
            assertEquals(id(6), ordinaryAfter.document.layers[ordinaryAfter.session.selectedLayer].layerId)
            assertEquals(shifted.document.layerTree?.roots?.take(4), ordinaryAfter.document.layerTree?.roots?.take(4))
            val afterLeafMove = exportPng(work, owned, chooseFormat = false)
            assertEquals(Color.RED, at(afterLeafMove, 6, 54))
            for (y in 16 until 48) for (x in 0 until 64) {
                assertEquals(at(movedPixels, x, y), at(afterLeafMove, x, y))
            }
        }

    @Test fun hidingGroupsKeepsTheirOwnChildrenMasksAndClippingAndSurvivesNamedOpen() = withWork { work, owned ->
        fun id(n: Int) = "2ca107f2-91bf-4180-a19b-" + n.toString().padStart(12, '0')
        fun rect(n: Int, name: String, x: Int, y: Int, w: Int, h: Int, color: Int) =
            ProLayer("", name = name, x = x / 64f, y = y / 64f, kind = ProLayerKind.SHAPE, layerId = id(n),
                edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay(
                    kind = ShapeKind.RECTANGLE, width = w / 64f, height = h / 64f, color = color, filled = true)))))
        val backdrop = rect(1, "Green backdrop", 32, 32, 48, 48, Color.GREEN)
        val adjust = ProLayer("", name = "Invert below", kind = ProLayerKind.ADJUSTMENT, effect = ProPixelEffect.INVERT,
            layerId = id(2))
        val red = rect(3, "Red base", 18, 32, 24, 24, Color.RED)
        val cyan = rect(4, "Inner cyan", 8, 32, 8, 8, Color.CYAN)
        val blue = rect(5, "Blue clip", 22, 32, 20, 24, Color.BLUE)
        val corner = rect(6, "Yellow corner", 6, 58, 8, 8, Color.YELLOW)
        val size = ProPixelSize(64, 64)
        val pass = ProLayerNode.Group(id(20), "Backdrop adjustment", listOf(ProLayerNode.Layer(id(2))),
            compositing = ProGroupCompositing.PASS_THROUGH)
        val inner = ProLayerNode.Group(id(22), "Inner hidden", listOf(ProLayerNode.Layer(id(4))), visible = false)
        val mask = ProGroupMask(id(23), id(21), size, coverage = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(ProMaskPoint(18.5f / 64, 32.5f / 64)), .045f, 0))))
        val isolated = ProLayerNode.Group(id(21), "Masked group", listOf(ProLayerNode.Layer(id(3)), inner), mask = mask)
        val clip = ProLayerNode.Layer(id(5), clippingBase = isolated.id)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), pass, isolated, clip, ProLayerNode.Layer(id(6))))
        val initial = ProDocument(listOf(backdrop, adjust, red, cyan, blue, corner), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree)
        val sourceName = "Visibility source"
        assertTrue(ProStore.save(work.context, sourceName, initial))
        option("Open project…")
        tapText(sourceName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == initial && work.session.value.saveTarget.savedRef?.name == sourceName }
        waitForEditableCanvas()
        fun at(pixels: IntArray, x: Int, y: Int): Int = pixels[y * 64 + x]
        val visible = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.BLUE, at(visible, 26, 32))
        assertEquals(Color.MAGENTA, at(visible, 18, 32))
        assertEquals(Color.RED, at(visible, 8, 32))
        assertEquals(Color.MAGENTA, at(visible, 48, 36))
        assertEquals(Color.YELLOW, at(visible, 6, 58))
        assertEquals(0, at(visible, 62, 58))

        fun toggle(group: ProLayerNode.Group, visible: Boolean) {
            rule.openProTool("Layers")
            tapTag("pro-group-${group.id}")
            tapTag("pro-group-visibility")
            rule.waitUntil(15_000) {
                (work.document.value.layerTree?.node(group.id) as? ProLayerNode.Group)?.visible == visible
            }
        }
        val first = snapshot(work)
        toggle(isolated, false)
        val oneHidden = snapshot(work)
        assertCheckpoint(first, oneHidden)
        assertEquals(initial.layers, oneHidden.document.layers)
        assertEquals(tree.paintOrder, oneHidden.document.layerTree?.paintOrder)
        val hiddenGroup = oneHidden.document.layerTree?.node(isolated.id) as ProLayerNode.Group
        assertEquals(isolated.copy(visible = false), hiddenGroup)
        assertEquals(clip, oneHidden.document.layerTree?.node(clip.id))
        rule.onNodeWithTag("pro-group-ungroup").assertIsNotEnabled()
        val groupHidden = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.MAGENTA, at(groupHidden, 26, 32))
        assertEquals(Color.MAGENTA, at(groupHidden, 48, 36))
        assertEquals(Color.YELLOW, at(groupHidden, 6, 58))
        assertEquals(0, at(groupHidden, 62, 58))

        toggle(pass, false)
        val bothHidden = snapshot(work)
        assertCheckpoint(oneHidden, bothHidden)
        assertEquals(initial.layers, bothHidden.document.layers)
        assertEquals(inner, bothHidden.document.layerTree?.node(inner.id))
        val hiddenPixels = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.GREEN, at(hiddenPixels, 26, 32))
        assertEquals(Color.GREEN, at(hiddenPixels, 48, 36))
        assertEquals(Color.YELLOW, at(hiddenPixels, 6, 58))
        assertEquals(0, at(hiddenPixels, 62, 58))
        fun history(label: String) {
            rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == oneHidden.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == bothHidden.document }
        option("Save project as…")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
        tapDialogSave()
        rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(bothHidden.document, saved.content.document)
        assertEquals(54, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == bothHidden.document && work.session.value.saveTarget.savedRef == saved.project
        }
        assertArrayEquals(hiddenPixels, exportPng(work, owned, chooseFormat = true))
        toggle(isolated, true)
        assertEquals(inner, work.document.value.layerTree?.node(inner.id))
        assertEquals(mask, (work.document.value.layerTree?.node(isolated.id) as ProLayerNode.Group).mask)
        assertEquals(Color.BLUE, at(exportPng(work, owned, chooseFormat = false), 26, 32))
        toggle(pass, true)
        assertEquals(initial, work.document.value)
        assertArrayEquals(visible, exportPng(work, owned, chooseFormat = false))

        val beforeBulk = snapshot(work)
        tapTag("pro-group-select")
        tapTag("pro-group-${pass.id}")
        tapTag("pro-group-${isolated.id}")
        val hideTag = "pro-selected-layers-hide"
        val showTag = "pro-selected-layers-show"
        val retiredHide = requireNotNull(rule.onNodeWithTag(hideTag).performScrollTo().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tapTag("pro-layer-5")
        fun assertRetainedHideIgnored(action: () -> Boolean) {
            rule.runOnIdle { action() }
            val current = snapshot(work)
            assertEquals(beforeBulk.document, current.document)
            assertEquals(beforeBulk.session.history, current.session.history)
            assertEquals(beforeBulk.session.contentRevision, current.session.contentRevision)
        }
        assertRetainedHideIgnored(retiredHide)
        tapTag("pro-layer-5")
        val obscuredHide = requireNotNull(rule.onNodeWithTag(hideTag).performScrollTo().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        option("Export image…")
        val cancelExport = rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
        cancelExport.assertIsDisplayed()
        assertRetainedHideIgnored(obscuredHide)
        cancelExport.performTouchInput { click(center) }

        tapTag(hideTag)
        rule.waitUntil(15_000) { work.document.value == bothHidden.document }
        val bulkHidden = snapshot(work)
        assertCheckpoint(beforeBulk, bulkHidden)
        assertArrayEquals(hiddenPixels, exportPng(work, owned, chooseFormat = false))
        tapTag(showTag)
        rule.waitUntil(15_000) { work.document.value == initial }
        val bulkShown = snapshot(work)
        assertCheckpoint(bulkHidden, bulkShown)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == bothHidden.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == initial }
        assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)
    }

    @Test fun movingAnAdjacentPhotoThroughAGroupEdgeKeepsItsOwnerAndReplaysMaskTreatment() =
        withWork { work, owned ->
            fun id(n: Int) = "fd63afdd-5982-4b54-9bbe-" + n.toString().padStart(12, '0')
            val originalBlue = bytes(work.blue)
            val originalRed = bytes(work.red)
            val size = ProPixelSize(64, 64)
            val red = ProImageGeometry.recordImport(ProLayer(work.red.toString(), name = "Group red",
                layerId = id(1), x = .25f, y = .5f, scale = .25f), size, placementId = id(5))
            val blue = ProImageGeometry.recordImport(ProLayer(work.blue.toString(), name = "Moving blue",
                layerId = id(2), x = .75f, y = .5f, scale = .5f), size, placementId = id(6))
            val corner = ProLayer("", name = "Independent corner", layerId = id(3), kind = ProLayerKind.SHAPE,
                x = .875f, y = .875f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(kind = ShapeKind.RECTANGLE, width = .125f, height = .125f,
                        color = Color.YELLOW, filled = true)
                ))))
            val mask = ProGroupMask(id(12), id(11), size, coverage = ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(48.5f / 64, 32.5f / 64)), .065f, 0)
            )))
            val group = ProLayerNode.Group(id(11), "Portrait", listOf(ProLayerNode.Layer(id(1))),
                opacity = .5f, mask = mask)
            val outdoors = ProLayerNode.Layer(id(2))
            val cornerNode = ProLayerNode.Layer(id(3))
            val initialTree = ProLayerTree(listOf(group, outdoors, cornerNode))
            val initial = ProDocument(listOf(red, blue, corner), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = initialTree)
            val sourceName = "Group move source"
            assertTrue(ProStore.save(work.context, sourceName, initial))

            fun open(name: String) {
                option("Open project…")
                tapText(name, scroll = true)
                rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == name }
                waitForEditableCanvas()
            }
            fun history(label: String) {
                rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
            }
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * 64 + x]
            fun assertHalfBlue(pixel: Int) {
                assertTrue("Expected 50% group alpha, got ${Color.alpha(pixel)}", Color.alpha(pixel) in 127..128)
                assertEquals(Color.BLUE and 0x00ffffff, pixel and 0x00ffffff)
            }

            open(sourceName)
            assertEquals(initial, work.document.value)
            val beforePixels = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.BLUE, at(beforePixels, 48, 32))
            assertEquals(Color.BLUE, at(beforePixels, 37, 25))
            assertEquals(Color.YELLOW, at(beforePixels, 56, 56))
            assertTrue(Color.alpha(at(beforePixels, 16, 32)) in 127..128)

            rule.openProTool("Layers")
            tapTag("pro-layer-1")
            val inTag = "pro-layer-parent-into_below-${group.id}"
            val staleMove = requireNotNull(rule.onNodeWithTag(inTag).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tapTag("pro-layer-2")
            val otherSelected = snapshot(work)
            rule.runOnIdle { staleMove() }
            assertEquals(otherSelected, snapshot(work))
            tapTag("pro-layer-1")
            val beforeMove = snapshot(work)
            tapTag(inTag)
            val expectedGroup = group.copy(children = group.children + outdoors)
            rule.waitUntil(15_000) { work.document.value.layerTree?.node(group.id) == expectedGroup }
            val inside = snapshot(work)
            assertCheckpoint(beforeMove, inside)
            assertEquals(initial.layers, inside.document.layers)
            assertEquals(initialTree.paintOrder, inside.document.layerTree?.paintOrder)
            assertEquals(listOf(expectedGroup, cornerNode), inside.document.layerTree?.roots)
            assertEquals(blue.layerId, inside.document.layers[inside.session.selectedLayer].layerId)
            val insidePixels = exportPng(work, owned, chooseFormat = false)
            assertEquals(0, at(insidePixels, 48, 32))
            assertHalfBlue(at(insidePixels, 37, 25))
            for (y in 0 until 64) for (x in 0 until 32) {
                assertEquals("Unchanged x=$x y=$y", at(beforePixels, x, y), at(insidePixels, x, y))
            }
            assertEquals(Color.YELLOW, at(insidePixels, 56, 56))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == inside.document }

            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            tapDialogSave()
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(inside.document, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            open(work.name)
            assertEquals(saved.project, work.session.value.saveTarget.savedRef)
            assertEquals(inside.document, work.document.value)
            assertArrayEquals(insidePixels, exportPng(work, owned, chooseFormat = true))

            rule.openProTool("Layers")
            tapTag("pro-layer-1")
            val beforeExit = snapshot(work)
            tapTag("pro-layer-parent-out_above-${group.id}")
            rule.waitUntil(15_000) { work.document.value == initial }
            val afterExit = snapshot(work)
            assertCheckpoint(beforeExit, afterExit)
            assertEquals(blue.layerId, afterExit.document.layers[afterExit.session.selectedLayer].layerId)
            assertArrayEquals(beforePixels, exportPng(work, owned, chooseFormat = false))
            assertArrayEquals(originalBlue, bytes(work.blue))
            assertArrayEquals(originalRed, bytes(work.red))
            assertEquals(initial, ProStore.loadNamed(work.context, sourceName)?.content?.document)
        }

    @Test fun groupMaskPaintsThroughTheCanvasAndPersistsIndependentExportPixels() = withWork { work, owned ->
        val blueBytes = bytes(work.blue)
        val redBytes = bytes(work.red)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
        waitForEditableCanvas()
        rule.openProTool("Layers")
        tapText("+ Add layer", scroll = true)
        tapText("Add Photo", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.size == 2 }
        waitForEditableCanvas()
        tapTag("pro-group-select")
        tapTag("pro-layer-1")
        tapTag("pro-layer-0")
        tapTag("pro-group-create")
        waitForGroup(work) { it.name == "Group" }
        val before = snapshot(work)

        rule.openProTool("Mask")
        tapTag("pro-group-mask-create")
        waitForGroup(work) { it.mask != null }
        val created = snapshot(work)
        assertCheckpoint(before, created)
        tapTag("pro-group-mask-paint")
        rule.onNodeWithTag("pro-canvas").performTouchInput {
            val distance = minOf(width, height) * .20f
            swipe(center.copy(x = center.x - distance), center.copy(x = center.x + distance), 350)
        }
        waitForGroup(work) { it.mask?.coverage?.strokes?.size == 1 }
        val painted = snapshot(work)
        assertCheckpoint(created, painted)
        assertEquals(created.document.layers, painted.document.layers)
        assertEquals(created.group.mask?.id, painted.group.mask?.id)

        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(0, Color.alpha(pixels[32 * 64 + 32]))
        assertEquals(Color.RED, pixels[9 * 64 + 32])
        assertArrayEquals(blueBytes, bytes(work.blue))
        assertArrayEquals(redBytes, bytes(work.red))

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(painted.document, saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == painted.document }
        waitForEditableCanvas()
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
    }

    @Test fun verifiedRefinedPhotoRangeBecomesAFixedEditableGroupMaskThroughNamedReopen() =
        withWork(splitPhoto = true) { work, owned ->
            fun id(index: Int) = "ab76010c-0000-4000-8000-" + index.toString().padStart(12, '0')
            val size = ProPixelSize(64, 64)
            val original = bytes(work.blue)
            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
                original.size.toLong(), size
            )
            val sample = IntArray(64 * 64) { if (it % 64 < 32) Color.BLUE else Color.RED }
            val range = ProColorRangeMask.build(size, sample, ProColorRangeSettings(tolerance = 0),
                listOf(ProColorRangePick(11, 27, ProColorRangeOperation.ADD))) {}
            val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
            fun sourceLayer(index: Int, name: String): ProLayer {
                val layer = ProImageGeometry.recordImport(
                    ProLayer(work.blue.toString(), name = name, layerId = id(index)), size, placementId = id(index + 10))
                return layer.copy(paintedMask = ProPaintedMask(id(index + 20), id(index), id(index + 10), source,
                    enabled = false, colorRange = range, colorRangeRefinement = feather))
            }
            val plate = ProImageGeometry.recordImport(
                ProLayer(work.red.toString(), name = "Red group plate", layerId = id(1)), size)
            val photo = sourceLayer(2, "Refined group photo").copy(x = .375f, scale = .5f, rotationDegrees = 90f)
            val unrelated = sourceLayer(3, "Unrelated refined photo").copy(x = .875f, scale = .25f)
            val mask = ProGroupMask(id(5), id(4), size, coverage = ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(.375f, .34375f)), .03f, 0, hardness = 1f)
            )))
            val group = ProLayerNode.Group(id(4), "Refined group",
                listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2))), mask = mask)
            val tree = ProLayerTree(listOf(group, ProLayerNode.Layer(id(3))))
            val initial = ProDocument(listOf(plate, photo, unrelated), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = tree)
            assertEquals(listOf(photo), ProGroupMaskPhotoRange.sources(initial, group.id))
            val clip = ProLayerNode.Layer(id(2), clippingBase = id(1))
            val clippedTree = ProLayerTree(listOf(group.copy(children = listOf(ProLayerNode.Layer(id(1)), clip)),
                ProLayerNode.Layer(id(3))))
            val clipped = initial.copy(layerTree = clippedTree)
            assertEquals(listOf(photo), ProGroupMaskPhotoRange.sources(clipped, group.id))
            for (absentBase in listOf(plate.copy(visible = false), plate.copy(opacity = 0f))) {
                assertTrue(ProGroupMaskPhotoRange.sources(clipped.copy(layers = listOf(absentBase, photo, unrelated)),
                    group.id).isEmpty())
            }
            val groupBase = ProLayerNode.Group(id(6), "Clip base", listOf(ProLayerNode.Layer(id(1))))
            fun clippedToGroup(base: ProLayerNode.Group): ProDocument = initial.copy(
                layerTree = ProLayerTree(listOf(group.copy(children = listOf(base, clip.copy(clippingBase = base.id))),
                    ProLayerNode.Layer(id(3))))
            )
            assertEquals(listOf(photo), ProGroupMaskPhotoRange.sources(clippedToGroup(groupBase), group.id))
            assertTrue(ProGroupMaskPhotoRange.sources(clippedToGroup(groupBase.copy(visible = false)), group.id).isEmpty())
            assertTrue(ProGroupMaskPhotoRange.sources(clippedToGroup(groupBase.copy(opacity = 0f)), group.id).isEmpty())

            val neutralPose = ProMaskArtboardPose(.5f, .5f, .5f, 0f)
            val offset = ProPaintedMaskAttachment(1f, neutralPose.copy(x = .375f), neutralPose)
            val offsetPhoto = photo.copy(x = .5f, rotationDegrees = 0f,
                paintedMask = requireNotNull(photo.paintedMask).copy(attachment = offset))
            val fixedPhoto = offsetPhoto.copy(
                paintedMask = requireNotNull(offsetPhoto.paintedMask).copy(attachment = offset.copy(linkedPhoto = null))
            )
            assertTrue(ProGroupMaskPhotoRange.sources(initial.copy(layers = listOf(plate, fixedPhoto, unrelated)),
                group.id).isEmpty())
            val fineMask = mask.copy(artboard = ProPixelSize(128, 128))
            val fineDocument = initial.copy(layers = listOf(plate, offsetPhoto, unrelated),
                layerTree = requireNotNull(tree.groupMask(group.id, fineMask)))
            val projected = ProGroupMaskPhotoRange.prepare(work.context, fineDocument, group.id, id(2)) {}
            val projectedBase = requireNotNull(projected.pixelBase)
            // In 64-pixel canvas coordinates the offset mask spans x=8..40 and the photo starts at x=16.
            // The 128-pixel mask must start at x=32 and resolve its own 191/64 feather samples.
            assertEquals(fineMask, projected.copy(pixelBase = null))
            assertEquals(32, projectedBase.left)
            assertEquals(32, projectedBase.top)
            assertEquals(ProPixelSize(48, 64), projectedBase.plane.size)
            val fineCoverage = projectedBase.plane.copySamples()
            fun fineAlpha(x: Int) = fineCoverage[32 * projectedBase.plane.size.width + x - projectedBase.left].toInt() and 255
            assertEquals(255, fineAlpha(32))
            assertEquals(191, fineAlpha(47))
            assertEquals(64, fineAlpha(48))
            assertEquals(0, fineAlpha(54))

            val tooLarge = initial.copy(
                layers = listOf(plate, photo.copy(scale = 1f), unrelated),
                canvasSize = ProPixelSize(1024, 1024),
                layerTree = requireNotNull(tree.groupMask(group.id, null))
            )
            val oversized = runCatching {
                ProGroupMaskPhotoRange.prepare(work.context, tooLarge, group.id, requireNotNull(photo.layerId)) {}
            }.exceptionOrNull()
            assertTrue(oversized is ProGroupMaskPhotoRange.Declined)
            assertEquals("The projected range exceeds this project's group mask pixel limits.", oversized?.message)
            assertTrue(ProStore.save(work.context, work.name, initial))

            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun openGroupMask() {
                rule.openProTool("Layers")
                tapTag("pro-group-${group.id}")
                rule.openProTool("Mask")
            }
            fun currentMask() = (work.document.value.layerTree?.node(group.id) as? ProLayerNode.Group)?.mask
            val picker = "pro-group-mask-photo-ranges"
            val candidate = "pro-group-mask-photo-range-${photo.layerId}"
            fun openPicker() {
                tapTag(picker)
                rule.onNodeWithTag("pro-group-mask-photo-range-${unrelated.layerId}").assertDoesNotExist()
            }

            openNamed(initial)
            openGroupMask()
            val before = snapshot(work)
            val photoRow = rule.onNodeWithTag(candidate)
            fun copyAction(): () -> Boolean = requireNotNull(photoRow.performScrollTo()
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            openPicker()
            val dismissedCopy = copyAction()
            tapTag(picker)
            photoRow.assertDoesNotExist()
            openPicker()
            rule.runOnIdle { dismissedCopy() }
            val staleCopy = copyAction()
            val afterDismissedCopy = snapshot(work)
            assertEquals(before.document, afterDismissedCopy.document)
            assertEquals(before.session.history, afterDismissedCopy.session.history)
            assertEquals(before.session.contentRevision, afterDismissedCopy.session.contentRevision)

            rule.openProTool("Layers")
            tapTag("pro-layer-2")
            rule.runOnIdle {
                staleCopy()
                assertEquals(before.document, work.document.value)
                assertEquals(before.session.history, work.session.value.history)
            }

            openGroupMask()
            try {
                requireNotNull(resolver.openOutputStream(work.blue, "rwt")).use { it.write(bytes(work.red)) }
                openPicker()
                tapTag(candidate)
                waitText("The original photo could not be verified. The group mask was kept.")
                assertEquals(before.document, snapshot(work).document)
                assertEquals(before.session.history, snapshot(work).session.history)
            } finally {
                requireNotNull(resolver.openOutputStream(work.blue, "rwt")).use { it.write(original) }
            }

            openPicker()
            tapTag(candidate)
            rule.waitUntil(15_000) {
                currentMask()?.pixelBase != null &&
                    work.session.value.contentRevision == before.session.contentRevision + 1L
            }
            val copied = snapshot(work)
            val copiedMask = requireNotNull(rule.runOnIdle(::currentMask))
            val base = requireNotNull(copiedMask.pixelBase)
            assertEquals(mask, copiedMask.copy(pixelBase = null))
            assertEquals(8, base.left)
            assertEquals(16, base.top)
            assertEquals(ProPixelSize(32, 32), base.plane.size)
            assertEquals(0, base.plane.outside)
            assertEquals(before.document.layers, copied.document.layers)
            assertEquals(before.document.savedSelections, copied.document.savedSelections)
            assertCheckpoint(before, copied)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value == before.document }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value == copied.document }

            val straight = exportPng(work, owned, chooseFormat = true)
            fun at(pixels: IntArray, x: Int, y: Int) = pixels[y * 64 + x]
            assertEquals(Color.BLUE, at(straight, 16, 20))
            assertEquals(0, Color.alpha(at(straight, 24, 22)))
            assertEquals(255, Color.alpha(at(straight, 24, 26)))
            // A clockwise quarter turn maps the left source range to the top of the group aperture.
            assertEquals(223, Color.alpha(at(straight, 16, 31)))
            assertEquals(32, Color.alpha(at(straight, 16, 32)))
            assertEquals(0, Color.alpha(at(straight, 16, 40)))
            assertEquals(0, Color.alpha(at(straight, 43, 20)))
            assertEquals(Color.BLUE, at(straight, 53, 28))
            assertEquals(Color.RED, at(straight, 62, 34))

            openGroupMask()
            val beforeMove = snapshot(work)
            val positionTag = "pro-group-mask-base-position"
            val oldOpener = requireNotNull(rule.onNodeWithTag(positionTag).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            option("Export image…")
            val cancelExport = rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            cancelExport.assertIsDisplayed()
            rule.runOnIdle { oldOpener() }
            rule.onNodeWithText("Position mask base", substring = false).assertDoesNotExist()
            cancelExport.performTouchInput { click(center) }
            rule.runOnIdle { oldOpener() }
            rule.onNodeWithText("Position mask base", substring = false).assertDoesNotExist()
            tapTag(positionTag)
            waitText("Position mask base")
            val left = rule.onNodeWithTag("pro-group-mask-base-left")
            val applyPosition = rule.onNodeWithTag("pro-group-mask-base-apply")
            left.performTextReplacement("16")
            val oldApply = requireNotNull(applyPosition.assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val setLeft = requireNotNull(left.fetchSemanticsNode().config[SemanticsActions.SetText].action)
            rule.runOnIdle {
                assertTrue(setLeft(AnnotatedString("33")))
                oldApply()
            }
            applyPosition.assertIsNotEnabled()
            val afterInvalid = snapshot(work)
            assertEquals(beforeMove.document, afterInvalid.document)
            assertEquals(beforeMove.session.history, afterInvalid.session.history)
            assertEquals(beforeMove.session.contentRevision, afterInvalid.session.contentRevision)
            left.performTextReplacement("16")
            rule.runOnIdle { oldApply() }
            applyPosition.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { currentMask()?.pixelBase?.left == 16 }
            val moved = snapshot(work)
            val movedMask = requireNotNull(rule.runOnIdle(::currentMask))
            assertCheckpoint(beforeMove, moved)
            assertEquals(copiedMask.copy(pixelBase = base.copy(left = 16)), movedMask)
            assertEquals(beforeMove.document.layers, moved.document.layers)
            assertEquals(moved.document, ProStore.decode(ProStore.encode(moved.document)))
            val translated = exportPng(work, owned, chooseFormat = false)
            assertEquals(255, Color.alpha(at(straight, 12, 20)))
            assertEquals(0, Color.alpha(at(translated, 12, 20)))
            assertEquals(0, Color.alpha(at(straight, 44, 20)))
            assertEquals(Color.RED, at(translated, 44, 20))
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value == beforeMove.document }

            openGroupMask()
            val beforePaint = snapshot(work)
            tapTag("pro-group-mask-paint")
            tapTag("pro-group-mask-paint-conceal")
            rule.onNodeWithTag("pro-canvas").performTouchInput {
                val edge = minOf(width, height).toFloat()
                val y = center.y - edge * .094f
                swipe(center.copy(x = center.x - edge * .18f, y = y),
                    center.copy(x = center.x - edge * .07f, y = y), durationMillis = 350)
            }
            rule.waitUntil(15_000) {
                currentMask()?.coverage?.strokes?.size == mask.coverage.strokes.size + 1 &&
                    work.session.value.contentRevision == beforePaint.session.contentRevision + 1L
            }
            val painted = snapshot(work)
            assertCheckpoint(beforePaint, painted)
            assertEquals(base, rule.runOnIdle(::currentMask)?.pixelBase)
            assertEquals(before.document.layers, painted.document.layers)
            val pixels = exportPng(work, owned, chooseFormat = false)
            assertEquals(0, Color.alpha(at(pixels, 24, 26)))
            assertEquals(at(straight, 16, 31), at(pixels, 16, 31))
            assertEquals(at(straight, 53, 28), at(pixels, 53, 28))
            assertEquals(at(straight, 62, 34), at(pixels, 62, 34))

            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(painted.document, saved.content.document)
            assertEquals(77, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(painted.document)
            openGroupMask()
            waitText("Base · Fixed to canvas")
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(original, bytes(work.blue))
        }

    @Test fun namedGroupMaskViewsUseOnlyTheSelectedMaskAndNeverEnterExport() = withWork { work, owned ->
        val redBytes = bytes(work.red)
        val blueBytes = bytes(work.blue)
        fun id(index: Int) = "20000000-0000-4000-8000-00000000000$index"
        val size = ProPixelSize(64, 64)
        val outsideLayer = ProImageGeometry.recordImport(
            ProLayer(work.red.toString(), name = "Independent photo", x = .1f, y = .1f,
                scale = .15f, layerId = id(1)), size
        )
        val insideLayer = ProImageGeometry.recordImport(
            ProLayer(work.blue.toString(), name = "Group photo", layerId = id(2)), size
        )
        val mask = ProGroupMask(id(3), id(4), size, density = 128, coverage = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .14f, 0)
        )))
        val group = ProLayerNode.Group(id(4), "Inspected group", listOf(ProLayerNode.Layer(id(2))),
            opacity = .5f, mask = mask)
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(0.0, 0.0, .625, 1.0))))
        val channel = ProSavedSelectionChannel(id(5), "Left coverage", selection)
        val source = ProDocument(listOf(outsideLayer, insideLayer), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), group)),
            savedSelections = ProSavedSelections(listOf(channel)))
        assertTrue(ProStore.save(work.context, work.name, source))

        fun openNamed(expected: ProDocument = source) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }
        fun openGroupMask() {
            rule.openProTool("Layers")
            tapTag("pro-group-${group.id}")
            rule.openProTool("Mask")
            rule.onNodeWithTag("pro-group-mask-view-composite").performScrollTo()
                .assertIsDisplayed().assertIsSelected()
        }
        fun sampleCanvas(): Pair<Int, Int> {
            val node = rule.onNodeWithTag("pro-canvas")
            val image = node.captureToImage()
            val pixels = image.toPixelMap()
            val centerX = image.width / 2
            val centerY = image.height / 2
            val dx = (minOf(image.width, image.height) * .27f).roundToInt()
            return pixels[centerX, centerY].toArgb() to pixels[centerX + dx, centerY].toArgb()
        }
        fun gray(value: Int) = Color.rgb(value, value, value)
        fun tint(color: Int, channel: (Int) -> Int): Int =
            (channel(color) * 185 + channel(0xfffc393e.toInt()) * 70 + 127) / 255
        fun near(actual: Int, expected: Int) =
            kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= 2 &&
                kotlin.math.abs(Color.green(actual) - Color.green(expected)) <= 2 &&
                kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) <= 2

        openNamed()
        openGroupMask()
        val before = snapshot(work)
        val composite = sampleCanvas()
        assertNotEquals(gray(127) to Color.WHITE, composite)
        tapTag("pro-group-mask-view-mask_only")
        rule.onNodeWithTag("pro-group-mask-view-mask_only").assertIsSelected()
        // The mask is 127 at the painted center and 255 outside. Group opacity is separate.
        rule.waitUntil(15_000) { sampleCanvas() == (gray(127) to Color.WHITE) }
        tapTag("pro-group-mask-view-overlay")
        rule.onNodeWithTag("pro-group-mask-view-overlay").assertIsSelected()
        val mixed = Color.rgb(tint(composite.first, Color::red), tint(composite.first, Color::green),
            tint(composite.first, Color::blue))
        rule.waitUntil(15_000) {
            val view = sampleCanvas()
            near(view.first, mixed) && near(view.second, composite.second)
        }
        tapTag("pro-group-mask-view-mask_only")
        rule.waitUntil(15_000) { sampleCanvas() == (gray(127) to Color.WHITE) }
        val output = exportPng(work, owned, chooseFormat = true)
        val centerPixel = output[32 * 64 + 32]
        val exteriorPixel = output[32 * 64 + 48]
        assertEquals(64f, Color.alpha(centerPixel).toFloat(), 1f)
        assertEquals(128f, Color.alpha(exteriorPixel).toFloat(), 1f)
        for (pixel in listOf(centerPixel, exteriorPixel)) {
            assertEquals(0, Color.red(pixel))
            assertEquals(0, Color.green(pixel))
            assertEquals(255, Color.blue(pixel))
        }
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        rule.onNodeWithContentDescription("Collapse tools", substring = false)
            .assertIsDisplayed().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-group-mask-view-mask_only").assertDoesNotExist()
        rule.onNodeWithContentDescription("Expand tools", substring = false)
            .assertIsDisplayed().performTouchInput { click(center) }
        rule.onNodeWithTag("pro-group-mask-view-composite").performScrollTo().assertIsSelected()
        tapTag("pro-group-mask-view-mask_only")
        rule.waitUntil(15_000) { sampleCanvas() == (gray(127) to Color.WHITE) }
        rule.openProTool("Layers")
        tapTag("pro-layer-0")
        rule.openProTool("Mask")
        rule.onNodeWithTag("pro-group-mask-view-mask_only").assertDoesNotExist()
        rule.onNodeWithTag("pro-editable-mask-panel").assertIsDisplayed()
        rule.waitUntil(15_000) { near(sampleCanvas().first, composite.first) }
        assertEquals(before.document, snapshot(work).document)
        assertEquals(before.session.history, snapshot(work).session.history)

        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        openNamed()
        openGroupMask()
        assertEquals(mask, (snapshot(work).document.layerTree?.node(group.id) as ProLayerNode.Group).mask)
        tapTag("pro-group-mask-view-mask_only")
        rule.waitUntil(15_000) { sampleCanvas() == (gray(127) to Color.WHITE) }
        assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))

        tapTag("pro-group-mask-view-composite")
        val chooser = "pro-group-mask-channels"
        val row = "pro-group-mask-channel-${channel.id}"
        val beforeSelection = snapshot(work)
        tapTag(chooser)
        val stale = requireNotNull(rule.onNodeWithTag(row).performScrollTo().fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        fun verifyRetiredChannelAction() {
            rule.runOnIdle { stale() }
            val current = snapshot(work)
            assertEquals(beforeSelection.document, current.document)
            assertEquals(beforeSelection.session.history, current.session.history)
            assertEquals(beforeSelection.session.contentRevision, current.session.contentRevision)
        }
        tapTag(chooser)
        rule.onNodeWithTag(row).assertDoesNotExist()
        verifyRetiredChannelAction()
        tapTag(chooser)
        verifyRetiredChannelAction()
        tapTag(row)
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(group.id) as? ProLayerNode.Group)?.mask?.selection == selection
        }
        val applied = snapshot(work)
        assertCheckpoint(beforeSelection, applied)
        val appliedGroup = applied.document.layerTree?.node(group.id) as ProLayerNode.Group
        assertEquals(mask.copy(selection = selection), appliedGroup.mask)
        assertEquals(source.savedSelections, applied.document.savedSelections)
        val clipped = exportPng(work, owned, chooseFormat = false)
        assertEquals(128, Color.alpha(clipped[32 * 64 + 16]))
        // The fixed mask leaves 127 coverage. Canvas applies the group's half alpha in premultiplied space.
        assertEquals(63, Color.alpha(clipped[32 * 64 + 48]))
        assertEquals(255, Color.blue(clipped[32 * 64 + 48]))

        val featherControl = "pro-group-mask-feather"
        val radiusField = "pro-group-mask-feather-radius"
        val applyFeather = "pro-group-mask-feather-apply"
        tapTag(featherControl)
        rule.onNodeWithTag(applyFeather).assertIsNotEnabled()
        rule.onNodeWithTag(radiusField).performTextReplacement("2")
        rule.onNodeWithTag(applyFeather).assertIsEnabled().performClick()
        rule.waitUntil(15_000) {
            (work.document.value.layerTree?.node(group.id) as? ProLayerNode.Group)
                ?.mask?.selection?.refinement?.radiusPx == 2
        }
        val feathered = snapshot(work)
        assertCheckpoint(applied, feathered)
        val refinedMask = requireNotNull((feathered.document.layerTree?.node(group.id) as ProLayerNode.Group).mask)
        val refinedSelection = requireNotNull(refinedMask.selection)
        assertEquals(selection.operations, refinedSelection.operations)
        assertEquals(size, refinedSelection.refinement?.artboard)
        assertEquals(ProAuthoredSelectionStep.FEATHER, refinedSelection.refinement?.step)
        assertEquals(appliedGroup.mask, refinedMask.copy(selection = selection))
        assertEquals(source.savedSelections, feathered.document.savedSelections)
        val soft = exportPng(work, owned, chooseFormat = false)
        assertEquals(clipped[32 * 64 + 16], soft[32 * 64 + 16])
        assertEquals(clipped[32 * 64 + 48], soft[32 * 64 + 48])
        // Radius 2 gives the two boundary pixels 170 and 85 coverage before density and opacity.
        assertEquals(106f, Color.alpha(soft[16 * 64 + 39]).toFloat(), 1f)
        assertEquals(85f, Color.alpha(soft[16 * 64 + 40]).toFloat(), 1f)

        fun history(label: String) {
            rule.onNodeWithContentDescription(label, substring = false)
                .assertIsEnabled().performTouchInput { click(center) }
        }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == beforeSelection.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == applied.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == feathered.document }

        option("Save project")
        waitText("Editable Pro project saved")
        assertEquals(feathered.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(feathered.document)
        openGroupMask()
        assertArrayEquals(soft, exportPng(work, owned, chooseFormat = true))
        tapTag(featherControl)
        rule.onNodeWithTag(applyFeather).assertIsNotEnabled()
        rule.onNodeWithTag(radiusField).performTextReplacement("0")
        rule.onNodeWithTag(applyFeather).assertIsEnabled().performClick()
        rule.waitUntil(15_000) { work.document.value == applied.document }
        assertArrayEquals(clipped, exportPng(work, owned, chooseFormat = false))
        assertArrayEquals(redBytes, bytes(work.red))
        assertArrayEquals(blueBytes, bytes(work.blue))
    }

    @Test fun refinesAndPaintsAnOwnedSavedGroupMask() = withWork { work, owned ->
        val redBytes = bytes(work.red)
        val blueBytes = bytes(work.blue)
        fun id(index: Int) = "21000000-0000-4000-8000-00000000000$index"
        val size = ProPixelSize(64, 64)
        val sibling = ProImageGeometry.recordImport(
            ProLayer(work.red.toString(), name = "Sibling", x = .1f, y = .1f, scale = .15f, layerId = id(1)), size
        )
        val photo = ProImageGeometry.recordImport(
            ProLayer(work.blue.toString(), name = "Group photo", layerId = id(2)), size
        )
        val mask = ProGroupMask(id(3), id(4), size, placement = ProGroupMaskPlacement(x = .0625),
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.375f, .5f)), .05f, 0))))
        val group = ProLayerNode.Group(id(4), "Refined group", listOf(ProLayerNode.Layer(id(2))), mask = mask)
        val hard = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.25, .125, .5, .875))))
        val soft = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.625, .125, .875, .875))),
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1))
        val selection = requireNotNull(hard.combineSaved(soft, ProSelectionCombine.ADD))
        val channel = ProSavedSelectionChannel(id(5), "Two apertures", selection)
        val source = ProDocument(listOf(sibling, photo), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), group)),
            savedSelections = ProSavedSelections(listOf(channel)))
        assertTrue(ProStore.save(work.context, work.name, source))

        fun currentMask(document: ProDocument): ProGroupMask? =
            (document.layerTree?.node(group.id) as? ProLayerNode.Group)?.mask

        fun openNamed(expected: ProDocument) {
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
            }
            waitForEditableCanvas()
        }

        fun applyRadius(action: String, radius: Int) {
            tapTag("pro-group-mask-$action")
            rule.onNodeWithTag("pro-group-mask-$action-radius").performTextReplacement(radius.toString())
            rule.onNodeWithTag("pro-group-mask-$action-apply").assertIsEnabled().performClick()
        }

        fun history(label: String, expected: ProDocument) {
            rule.onNodeWithContentDescription(label, substring = false)
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.document.value == expected }
        }

        openNamed(source)
        rule.openProTool("Layers")
        tapTag("pro-group-${group.id}")
        rule.openProTool("Mask")
        tapTag("pro-group-mask-channels")
        tapTag("pro-group-mask-channel-${channel.id}")
        val attached = mask.copy(selection = selection)
        rule.waitUntil(15_000) { currentMask(work.document.value) == attached }
        val before = snapshot(work)
        val original = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.BLUE, original[32 * 64 + 35])
        assertEquals(0, Color.alpha(original[32 * 64 + 36]))
        assertEquals(0, Color.alpha(original[32 * 64 + 28]))
        assertEquals(Color.BLUE, original[32 * 64 + 52])

        applyRadius("grow", 2)
        val grownSelection = requireNotNull(selection.refineCoverage(
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.GROW, 2)))
        val grownMask = attached.copy(selection = grownSelection)
        rule.waitUntil(15_000) { currentMask(work.document.value) == grownMask }
        val grown = snapshot(work)
        assertCheckpoint(before, grown)
        assertEquals(source.savedSelections, grown.document.savedSelections)
        val expanded = exportPng(work, owned, chooseFormat = false)
        assertEquals(Color.BLUE, expanded[32 * 64 + 37])
        assertEquals(0, Color.alpha(expanded[32 * 64 + 38]))
        assertEquals(0, Color.alpha(expanded[32 * 64 + 28]))
        assertEquals(Color.BLUE, expanded[32 * 64 + 52])

        applyRadius("grow", 0)
        rule.waitUntil(15_000) { work.document.value == before.document }
        tapTag("pro-group-mask-link")
        val linkedMask = attached.copy(placement = attached.placement.copy(linked = true))
        rule.waitUntil(15_000) { currentMask(work.document.value) == linkedMask }
        val linked = snapshot(work)
        applyRadius("shrink", 2)
        val shrunkSelection = requireNotNull(selection.refineCoverage(
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.SHRINK, 2)))
        val shrunkMask = linkedMask.copy(selection = shrunkSelection)
        rule.waitUntil(15_000) { currentMask(work.document.value) == shrunkMask }
        val shrunk = snapshot(work)
        assertCheckpoint(linked, shrunk)

        tapTag("pro-group-mask-paint")
        tapTag("pro-group-mask-paint-conceal")
        rule.onNodeWithTag("pro-canvas").performTouchInput {
            val side = minOf(width, height)
            val x = center.x + side * .0125f
            swipe(center.copy(x = x, y = center.y - side * .25f),
                center.copy(x = x, y = center.y - side * .125f), 350)
        }
        rule.waitUntil(15_000) { currentMask(work.document.value)?.coverage?.strokes?.size == 2 }
        tapTag("pro-group-mask-paint")
        val painted = snapshot(work)
        assertCheckpoint(shrunk, painted)
        val paintedMask = requireNotNull(currentMask(painted.document))
        assertEquals(shrunkMask, paintedMask.copy(coverage = shrunkMask.coverage))
        assertEquals(mask.coverage.strokes, paintedMask.coverage.strokes.take(1))
        assertEquals(source.layers, painted.document.layers)
        assertEquals(source.layerTree?.roots?.first(), painted.document.layerTree?.roots?.first())
        assertEquals(source.savedSelections, painted.document.savedSelections)
        history("Undo", shrunk.document)
        history("Redo", painted.document)
        val output = exportPng(work, owned, chooseFormat = false)
        assertEquals(0, Color.alpha(output[32 * 64 + 34]))
        assertEquals(Color.BLUE, output[32 * 64 + 32])
        assertEquals(Color.BLUE, original[20 * 64 + 32])
        assertEquals(0, Color.alpha(output[20 * 64 + 32]))
        assertEquals(Color.BLUE, output[32 * 64 + 52])
        val siblingPixels = original.indices.filter { original[it] == Color.RED }
        assertTrue(siblingPixels.isNotEmpty())
        assertTrue(siblingPixels.all { output[it] == Color.RED })

        option("Save project")
        waitText("Editable Pro project saved")
        assertEquals(painted.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(painted.document)
        assertArrayEquals(output, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(redBytes, bytes(work.red))
        assertArrayEquals(blueBytes, bytes(work.blue))
    }

    @Test fun subjectGuidesBecomeAnEditableMaskAndSurviveNativeSaveAndExport() =
        withWork(splitPhoto = true) { work, owned ->
            val sourceBytes = bytes(work.blue)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
            waitForEditableCanvas()
            rule.openProTool("Subject")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-subject-keep") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tapTag("pro-subject-keep")
            fun guide(fraction: Float) {
                rule.onNodeWithTag("pro-canvas").performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    click(center.copy(x = center.x + edge * fraction))
                }
            }
            guide(-.25f)
            tapTag("pro-subject-remove")
            guide(.25f)
            tapTag("pro-subject-run")
            rule.waitUntil(20_000) {
                rule.onAllNodes(hasTestTag("pro-subject-apply") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val before = snapshot(work)
            assertNull(before.document.layers.single().paintedMask)
            tapTag("pro-subject-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.singleOrNull()?.paintedMask?.subject != null
            }
            val applied = snapshot(work)
            val appliedMask = requireNotNull(applied.document.layers.single().paintedMask)
            val matte = requireNotNull(appliedMask.subject)
            assertEquals(2, matte.guidance.hints.size)
            assertTrue(appliedMask.coverage.strokes.isEmpty())
            assertEquals(before.document.layers.single().layerId, appliedMask.layerId)
            assertCheckpoint(before, applied)
            assertArrayEquals(sourceBytes, bytes(work.blue))
            val pixels = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.BLUE, pixels[32 * 64 + 16])
            assertEquals(0, Color.alpha(pixels[32 * 64 + 48]))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            tapDialogSave()
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(applied.document, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) { work.document.value == applied.document }
            waitForEditableCanvas()
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        }

    @Test fun orderedEffectsChangeActualExportPixelsAndRetainStableInstances() =
        withWork(bluePixel = Color.rgb(140, 140, 140)) { work, owned ->
            val original = bytes(work.blue)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.size == 1 }
            waitForEditableCanvas()
            rule.openProTool("Effects")
            tapTag("pro-ordered-effects-open")
            tapTag("pro-effects-add")
            tapTag("pro-effects-add-invert")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 1 }
            val first = snapshot(work).document.layers.single().effectStack!!.effects.single()
            tapTag("pro-effects-add")
            tapTag("pro-effects-add-threshold")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 2 }
            val beforeAmount = snapshot(work)
            val second = beforeAmount.document.layers.single().effectStack!!.effects.last()
            assertEquals(first.id, beforeAmount.document.layers.single().effectStack!!.effects.first().id)
            rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsEnabled().performTouchInput {
                click(center.copy(x = width * .75f))
            }
            rule.waitUntil(15_000) {
                val stack = work.document.value.layers.single().effectStack
                val value = stack?.effects?.lastOrNull()?.amount
                value != null && value in .65f.. .85f
            }
            val amount = snapshot(work)
            assertCheckpoint(beforeAmount, amount)
            assertAllPixels(Color.BLACK, exportPng(work, owned, chooseFormat = true))

            tapTag("pro-effects-move-up")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.map { it.id } == listOf(second.id, first.id)
            }
            val moved = snapshot(work)
            assertCheckpoint(amount, moved)
            assertAllPixels(Color.WHITE, exportPng(work, owned, chooseFormat = false))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            tapDialogSave()
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(moved.document, saved.content.document)
            assertArrayEquals(original, bytes(work.blue))
        }

    @Test fun explicitCanvasSavesReopensAndExportsBeforeAddingAnyLayer() = withWork { work, owned ->
        val source = bytes(work.blue)
        option("New Canvas")
        rule.waitUntil(15_000) { work.document.value.canvasSize != null }
        assertTrue(snapshot(work).document.layers.isEmpty())
        rule.openProTool("Canvas")
        tapTag("pro-blank-canvas-size")
        rule.onNodeWithTag("pro-canvas-width").performTextReplacement("80")
        rule.onNodeWithTag("pro-canvas-height").performTextReplacement("40")
        tapText("Apply canvas size")
        rule.waitUntil(15_000) {
            work.document.value.canvasSize == com.greenezone.gzphotoeditor.editor.ProPixelSize(80, 40)
        }
        tapText("Transparent", scroll = true)
        rule.waitUntil(15_000) {
            work.document.value.background == com.greenezone.gzphotoeditor.editor.ProBackground.TRANSPARENT
        }
        val document = snapshot(work).document
        assertTrue(document.layers.isEmpty())
        val v16 = org.json.JSONObject(ProStore.encode(document))
        assertEquals(16, v16.getInt("version"))
        assertEquals(document, ProStore.decode(v16.toString()))
        val bad = org.json.JSONObject(v16.toString())
        bad.getJSONObject("canvasSize").put("width", 0)
        assertNull(ProStore.decode(bad.toString()))

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        tapDialogSave()
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(document, saved.content.document)
        val pixels = exportPng(work, owned, chooseFormat = true, expectedWidth = 80, expectedHeight = 40)
        assertArrayEquals(IntArray(80 * 40), pixels)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(work.name, scroll = true)
        rule.waitUntil(15_000) { work.document.value == document }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true, expectedWidth = 80, expectedHeight = 40))
        assertArrayEquals(source, bytes(work.blue))
    }

    private class ReplaceTerm(val name: String, var expected: Any?) {
        private var observed: Any? = null
        var accepted: Boolean? = null
            private set

        fun result(value: Any?, matches: Boolean): Boolean {
            observed = value
            accepted = matches
            return matches
        }

        fun report() = "$name expected=$expected observed=${observed ?: "unknown"} accepted=${accepted ?: "unknown"}"
    }

    private class ReplaceSample(val occurrence: Int, private val planned: List<String>) {
        private val reached = ArrayList<ReplaceTerm>(5)
        val depth: Int get() = reached.size
        var matches: Boolean? = null
        var completedNs: Long? = null

        fun observe(name: String, expected: Any?, read: (ReplaceTerm) -> Boolean): Boolean =
            read(ReplaceTerm(name, expected).also { reached.add(it) })

        fun <T> capture(
            name: String, expected: String, present: String = "present", missing: String = "missing", read: () -> T
        ): T {
            val term = ReplaceTerm(name, expected).also { reached.add(it) }
            return read().also { term.result(if (it == null) missing else present, it != null) }
        }

        fun report(): String {
            val first = reached.firstOrNull { it.accepted != true }?.name ?: "none reached"
            val skipped = planned.filter { operand -> reached.none { it.name == operand } }
            return "#$occurrence matches=${matches ?: "incomplete"} firstNonpass=$first " +
                "sampleCompletion=${replaceCut(completedNs)} terms=[${reached.joinToString(" | ") { it.report() }}] " +
                "skipped=[${skipped.joinToString()}]"
        }
    }

    private class ReplaceWait(val phase: String, private val planned: List<String>) {
        private var occurrence = 0
        private var current: ReplaceSample? = null
        private var lastCompleted: ReplaceSample? = null
        private var priorCompleted: ReplaceSample? = null
        private var latestRefusal: ReplaceSample? = null
        private var deepestAttempt: ReplaceSample? = null
        var outcome = "entered"
        var returnNs: Long? = null

        fun enter(): ReplaceSample {
            keepDeepestCurrent()
            priorCompleted = lastCompleted
            return ReplaceSample(++occurrence, planned).also { current = it }
        }

        fun complete(sample: ReplaceSample, matches: Boolean, elapsed: Long) {
            sample.matches = matches
            sample.completedNs = elapsed
            lastCompleted = sample
            if (!matches || elapsed >= REPLACE_WAIT_NS) latestRefusal = sample
        }

        private fun keepDeepestCurrent() {
            val attempt = current ?: return
            // Keep the earlier attempt on a tie and count entered, incomplete operands.
            if (attempt.depth > (deepestAttempt?.depth ?: -1)) deepestAttempt = attempt
        }

        fun report(): String {
            keepDeepestCurrent()
            return "$phase outcome=$outcome return=${replaceCut(returnNs)} planned=[${planned.joinToString()}] " +
                "current=${current?.report() ?: "no sample"} priorCompleted=${priorCompleted?.report() ?: "none"} " +
                "latestRefusal=${latestRefusal?.report() ?: "none"} deepest=${deepestAttempt?.report() ?: "none"}"
        }
    }

    private class ReplaceReport {
        private var phase = "fixture setup"
        private var save = 0
        private var pickerOccurrence = 0
        @Volatile private var lastPicker = "none"
        private var currentWait: ReplaceWait? = null
        private var priorCompletedWait: ReplaceWait? = null
        private var cleanup: String? = null

        fun stage(label: String) { phase = label }
        fun nextSave(): String = "Save ${++save}"
        fun pickerEntered() { lastPicker = "#${++pickerOccurrence} entered" }
        fun pickerStep(step: String) { lastPicker = "#$pickerOccurrence $step" }
        fun releaseFailed(step: String) { if (cleanup == null) cleanup = step }

        fun enterWait(label: String, planned: List<String>): ReplaceWait {
            stage(label)
            if (currentWait?.outcome == "returned normally") priorCompletedWait = currentWait
            return ReplaceWait(label, planned).also { currentWait = it }
        }

        fun attach(primary: Throwable) {
            try {
                primary.addSuppressed(AssertionError(
                    "Replace observation phase=$phase picker=$lastPicker cleanup=${cleanup ?: "unobserved"} " +
                        "wait={${currentWait?.report() ?: "none"}} " +
                        "previousReturned={${priorCompletedWait?.report() ?: "none"}}"
                ))
            } catch (_: Throwable) {
                // Diagnostic delivery must never replace the original failure.
            }
        }
    }

    private fun replaceWait(
        report: ReplaceReport, phase: String, planned: List<String>, check: (ReplaceSample) -> Boolean
    ) {
        val wait = report.enterWait(phase, planned)
        var fixtureRefusal: AssertionError? = null
        try {
            // Separate fixture clock. Compose's private start and timeout remain unobserved.
            val start = System.nanoTime()
            rule.waitUntil(15_000) {
                val sample = wait.enter()
                val matches = check(sample)
                val elapsed = System.nanoTime() - start
                wait.complete(sample, matches, elapsed)
                if (elapsed >= REPLACE_WAIT_NS) {
                    val refusal = AssertionError("$phase sample completion ${replaceCut(elapsed)}")
                    fixtureRefusal = refusal
                    throw refusal
                }
                matches
            }
            val elapsed = System.nanoTime() - start
            wait.returnNs = elapsed
            if (elapsed >= REPLACE_WAIT_NS) {
                val refusal = AssertionError("$phase wait returned ${replaceCut(elapsed)}")
                fixtureRefusal = refusal
                throw refusal
            }
            wait.outcome = "returned normally"
        } catch (primary: Throwable) {
            wait.outcome = when {
                primary === fixtureRefusal -> "fixture cutoff"
                primary is ComposeTimeoutException -> "Compose timeout"
                else -> "threw before credit"
            }
            throw primary
        }
    }

    private fun waitForReplacementGroup(
        work: Work, report: ReplaceReport, phase: String, expectedLock: Boolean?
    ) = replaceWait(report, phase,
        listOf("layer tree", "root count", "root type", if (expectedLock == null) "group name" else "group locked")
    ) { sample ->
        val tree = sample.capture("layer tree", "present") { work.document.value.layerTree }
            ?: return@replaceWait false
        val roots = tree.roots
        val single = sample.observe("root count", 1) { term ->
            val actual = roots.size
            term.result(actual, actual == 1)
        }
        if (!single) return@replaceWait false
        val group = sample.capture("root type", "group", present = "group", missing = "non-group") {
            roots[0] as? ProLayerNode.Group
        } ?: return@replaceWait false
        if (expectedLock == null) {
            sample.observe("group name", "Group") { term ->
                val matches = group.name == "Group"
                term.result(if (matches) "matches" else "different", matches)
            }
        } else {
            sample.observe("group locked", expectedLock) { term ->
                val actual = group.locked
                term.result(actual, actual == expectedLock)
            }
        }
    }

    private fun withReplaceWork(test: (Work, ReplaceReport) -> Unit) {
        val report = ReplaceReport()
        try {
            withWork(report = report) { work, _ -> test(work, report) }
        } catch (primary: Throwable) {
            report.attach(primary)
            throw primary
        }
    }

    private fun retainReplaceCleanup(primary: Throwable?, release: Throwable) {
        if (primary == null) throw release
        if (primary !== release) {
            try {
                primary.addSuppressed(release)
            } catch (_: Throwable) {
                // Preserve the primary even when suppression is unavailable.
            }
        }
    }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertTrue(after.session.history.redo.isEmpty())
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun waitForGroup(work: Work, predicate: (ProLayerNode.Group) -> Boolean) {
        rule.waitUntil(15_000) {
            val group = work.document.value.layerTree?.roots?.singleOrNull() as? ProLayerNode.Group
            group != null && predicate(group)
        }
    }

    private fun waitForEditableCanvas(report: ReplaceReport? = null, phase: String = "Editable canvas") {
        if (report == null) {
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
        } else {
            replaceWait(report, phase, listOf("editable composition semantics")) { sample ->
                sample.observe("editable composition semantics", "present") { term ->
                    val present = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
                    term.result(if (present) "present" else "absent", present)
                }
            }
        }
    }

    private fun tapDialogSave() {
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(
        label: String, substring: Boolean = false, report: ReplaceReport? = null, phase: String = "Expected text"
    ) {
        if (report == null) {
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }
        } else {
            replaceWait(report, phase, listOf("expected notice semantics")) { sample ->
                sample.observe("expected notice semantics", "present") { term ->
                    val present = rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
                    term.result(if (present) "present" else "absent", present)
                }
            }
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(
        work: Work, owned: MutableList<Uri>, chooseFormat: Boolean, expectedWidth: Int = 64, expectedHeight: Int = 64
    ): IntArray {
        val uri = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = uri }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(uri)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported $expectedWidth × $expectedHeight.", substring = true)
        val image = requireNotNull(resolver.openInputStream(uri)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(expectedWidth, image.width)
            assertEquals(expectedHeight, image.height)
            return IntArray(image.width * image.height).also {
                image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
            }
        } finally {
            image.recycle()
        }
    }

    private fun assertAllPixels(expected: Int, actual: IntArray) {
        assertArrayEquals(IntArray(64 * 64) { expected }, actual)
    }

    private fun withWork(
        bluePixel: Int = Color.BLUE, splitPhoto: Boolean = false,
        report: ReplaceReport? = null, test: (Work, MutableList<Uri>) -> Unit
    ) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-group-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        var bodyFault: Throwable? = null
        try {
            report?.stage("Fixture source preparation")
            val blue = photo("blue", bluePixel, if (splitPhoto) Color.RED else null, report).also { owned += it }
            val red = photo("red", Color.RED, report = report).also { owned += it }
            val current = Work(context, blue, red, "Groups " + System.nanoTime().toString().takeLast(12))
            val picker = picker(current, report)
            fixture = current
            report?.stage("Fixture content mount")
            rule.setContent {
                if (current.mounted.value) key(current.generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(
                                document = current.document.value, onDocument = { current.document.value = it },
                                onBack = {}, onSwitch = {},
                                session = current.session.value, onSession = { current.session.value = it }
                            )
                        }
                    }
                }
            }
            test(current, owned)
        } catch (problem: Throwable) {
            if (report != null) bodyFault = problem
            throw problem
        } finally {
            var cleanupStep = "unmount fixture"
            try {
                fixture?.let { current ->
                    rule.runOnIdle { current.mounted.value = false }
                    cleanupStep = "await unmount idle"
                    rule.waitForIdle()
                    cleanupStep = "delete generated named record"
                    ProStore.delete(context, current.name)
                }
                cleanupStep = "delete generated media"
                owned.forEach { resolver.delete(it, null, null) }
                cleanupStep = "delete fixture scratch"
                folder.deleteRecursively()
            } catch (release: Throwable) {
                report?.releaseFailed(cleanupStep)
                retainReplaceCleanup(bodyFault, release)
            }
        }
    }

    private fun photo(
        role: String, pixel: Int, secondPixel: Int? = null, report: ReplaceReport? = null
    ): Uri = media(role, report) { out ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        var renderFault: Throwable? = null
        try {
            bitmap.eraseColor(pixel)
            if (secondPixel != null) {
                val paint = android.graphics.Paint().apply { color = secondPixel }
                android.graphics.Canvas(bitmap).drawRect(32f, 0f, 64f, 64f, paint)
            }
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        } catch (problem: Throwable) {
            if (report != null) renderFault = problem
            throw problem
        } finally {
            try {
                bitmap.recycle()
            } catch (release: Throwable) {
                report?.releaseFailed("recycle generated bitmap")
                retainReplaceCleanup(renderFault, release)
            }
        }
    }

    private fun media(role: String, report: ReplaceReport? = null, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-hierarchy-$role-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (problem: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (release: Throwable) {
                report?.releaseFailed("delete partially prepared media")
                retainReplaceCleanup(if (report != null) problem else null, release)
            }
            throw problem
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun picker(work: Work, report: ReplaceReport? = null): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                report?.pickerEntered()
                val result = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        report?.pickerStep("single photo contract reached")
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.singlePickers++
                        Intent().setData(work.blue)
                    }
                    is ActivityResultContracts.PickMultipleVisualMedia -> {
                        report?.pickerStep("multiple photo contract reached")
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.multiplePickers++
                        Intent().apply { clipData = ClipData.newRawUri("Photo", work.red) }
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.destinations++
                        Intent().setData(requireNotNull(work.output))
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                report?.pickerStep("dispatch entered")
                dispatchResult(requestCode, Activity.RESULT_OK, result)
                report?.pickerStep("dispatch returned")
            }
        }
    }

    private companion object {
        const val REPLACE_WAIT_NS = 15_000_000_000L

        fun replaceCut(elapsed: Long?): String = when {
            elapsed == null -> "unobserved"
            elapsed < REPLACE_WAIT_NS -> "before ($elapsed ns)"
            elapsed == REPLACE_WAIT_NS -> "equal ($elapsed ns)"
            else -> "late ($elapsed ns)"
        }

        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
