package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.AutoEnhanceMath
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.BrushStroke
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.CurvePoints
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import com.greenezone.gzphotoeditor.ui.DevelopDockTarget
import com.greenezone.gzphotoeditor.ui.EditTab
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.UUID
import java.util.zip.CRC32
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
            var destination = uri(targetFile)
            val inputColor = Color.rgb(128, 90, 128)
            // Hermite interpolation just above the blue midpoint at input 128 gives 77.
            val editedColor = Color.rgb(128, 90, 77)
            val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(inputColor)
                // Vary the histogram outside the sampled centers, with the same RGB cast for Auto WB.
                val canvas = Canvas(image)
                val paint = Paint()
                paint.color = Color.rgb(82, 44, 82)
                canvas.drawRect(0f, 0f, 16f, image.height.toFloat(), paint)
                paint.color = Color.rgb(176, 138, 176)
                canvas.drawRect(112f, 0f, image.width.toFloat(), image.height.toFloat(), paint)
                val tone = AutoEnhanceMath.autoTone(ImagePipeline.luminanceHistogram(image))
                assertTrue("The fixture must give Auto tone a non-neutral correction", tone.exposure != 0f)
                sourceFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            val pixelsPng = sourceFile.readBytes()
            fun withSourceMarker(marker: Char): ByteArray {
                val text = "custody\u0000$marker".toByteArray(Charsets.US_ASCII)
                val chunk = "tEXt".toByteArray(Charsets.US_ASCII) + text
                val end = pixelsPng.size - 12
                return ByteBuffer.allocate(pixelsPng.size + text.size + 12).put(pixelsPng, 0, end)
                    .putInt(text.size).put(chunk).putInt(CRC32().apply { update(chunk) }.value.toInt())
                    .put(pixelsPng, end, 12).array()
            }
            val originalBytes = withSourceMarker('A').also(sourceFile::writeBytes)
            val changedBytes = withSourceMarker('B')
            assertEquals(originalBytes.size, changedBytes.size)
            assertNotEquals(NamedProjectIdentity.version(originalBytes), NamedProjectIdentity.version(changedBytes))
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(128, 128))
            val initial = CollageDocument(
                photos = List(2) { CollagePhoto(source.toString(), sourceIdentity = identity) },
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD)
            )
            assertEquals(initial.photos[0].uri, initial.photos[1].uri)
            assertNotEquals(initial.photos[0].id, initial.photos[1].id)
            val separateEdit = EditDocument(grade = Grade(redCurve = CurvePoints().change(2, .7f)))
            val tileEdit = EditDocument(grade = Grade(blueCurve = CurvePoints().change(2, .3f)))
            val applied = initial.copy(photos = listOf(initial.photos.first(), initial.photos[1].copy(edits = tileEdit)))
            val parentName = "Collage RGB curve"
            val childName = "Photo RGB curve"
            val document = mutableStateOf(initial)
            val epoch = mutableIntStateOf(0)
            val journal = PendingExportJournal(storage.filesDir)
            val addResult = mutableStateOf<(() -> Unit)?>(null)
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        if (contract is ActivityResultContracts.PickMultipleVisualMedia) {
                            check(input is PickVisualMediaRequest && addResult.value == null)
                            addResult.value = { dispatchResult(code, Activity.RESULT_OK, Intent().setData(source)) }
                            return
                        }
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

            fun remountAndOpen(name: String) {
                rule.runOnIdle {
                    document.value = CollageDocument()
                    epoch.intValue++
                }
                waitText("Use Options to add photos or open a saved project.")
                option("Open project…")
                waitText(name)
                tap(name)
                dialogAction("Open")
                waitText("Saved collage opened")
            }

            fun verifyPng(file: File, left: Int, right: Int, rightCenter: Int = right) {
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                assertArrayEquals(sentinel, file.readBytes())
                tap("Save PNG")
                rule.waitUntil(45_000) {
                    file.length() > sentinel.size &&
                        rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                        journal.read(ExportWorkspace.COLLAGE) == null
                }
                val bounds = BitmapFactory.Options()
                val result = requireNotNull(BitmapFactory.decodeFile(file.path, bounds))
                try {
                    assertEquals("image/png", bounds.outMimeType)
                    assertEquals(CollageQuality.STANDARD.maxEdge, result.width)
                    assertEquals(result.width, result.height)
                    for (y in listOf(result.height / 4, result.height / 2, result.height * 3 / 4)) {
                        assertEquals(left, result.getPixel(result.width / 4, y))
                        assertEquals(if (y == result.height / 2) rightCenter else right,
                            result.getPixel(result.width * 3 / 4, y))
                    }
                } finally { result.recycle() }
            }

            choose("collage-sections", "Photos")
            tap("Photo 2")
            val edit = hasText("Edit selected", substring = false) and hasClickAction()
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(edit)
            val staleEdit = requireNotNull(rule.onNode(edit).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            for (tile in listOf("Photo 1", "Photo 2")) {
                tap(tile)
                rule.runOnIdle { staleEdit() }
                rule.onNodeWithText(tile, substring = false).assertIsSelected()
                rule.onNode(edit).assertIsDisplayed().assertIsEnabled()
                rule.onNodeWithTag("photo-tools").assertDoesNotExist()
                assertEquals(initial, document.value)
            }
            val stalePanelEdit = requireNotNull(rule.onNode(edit).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            choose("collage-sections", "Style")
            rule.onNode(edit).assertDoesNotExist()
            choose("collage-sections", "Photos")
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(edit)
            rule.runOnIdle { stalePanelEdit() }
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            rule.onNodeWithTag("photo-tools").assertDoesNotExist()
            assertEquals(initial, document.value)
            rule.onNode(edit).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
            val baselineEdit = EditDocument(grade = Grade(redCurve = CurvePoints().change(2, .6f)))
            selectCurve("Red").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.6f)) }
            val untouchedChild = requireNotNull(childCheckpoint(storage, baselineEdit).draft).child
            val green = selectCurve("Green")
            green.performTouchInput {
                down(0, center)
                moveTo(0, Offset(width * .32f, center.y), delayMillis = 60)
                moveTo(0, Offset(width * .18f, center.y), delayMillis = 60)
            }
            val retiredGreenReset = try {
                val draftValue = green.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                assertTrue("The held Green drag must change the live midpoint.", draftValue < .5f)
                val reset = requireNotNull(rule.onNode(
                    hasText("Reset", substring = false) and hasAnyAncestor(hasTestTag("regular-curve-channels"))
                ).assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                rule.onNodeWithText("Blue", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { select -> assertTrue(select()) }
                rule.onNodeWithText("Blue", substring = false).assertIsSelected()
                reset
            } finally {
                rule.onRoot().performTouchInput { up(0) }
            }
            rule.waitForIdle()
            val afterSwitch = requireNotNull(childCheckpoint(storage, untouchedChild.edits).draft).child
            assertEquals(untouchedChild.revision, afterSwitch.revision)
            assertEquals(untouchedChild.history, afterSwitch.history)
            assertEquals(initial, document.value)

            val expectedBlueChild = afterSwitch.copy(developTarget = DevelopDockTarget.Curve(CurveChannel.BLUE, 2))
            assertEquals("The selected child's Curves deck owns the Back check", EditTab.CURVES.name, afterSwitch.tool)
            assertNotEquals("Photo 2 must have the committed Red edit before Back", afterSwitch.clean, afterSwitch.edits)
            var acknowledgedBlue: CollageChildRecoveryStore.Snapshot? = null
            rule.waitUntil("Photo 2 has a durable Blue Mid target and the exact dirty Red work", 20_000) {
                val checkpoint = CollageChildRecoveryStore.read(storage)
                val draft = checkpoint.draft
                if (checkpoint.version != null && draft != null && draft.anchor.tileId == initial.photos[1].id &&
                    draft.child == expectedBlueChild) {
                    acknowledgedBlue = checkpoint
                }
                acknowledgedBlue != null
            }
            val beforeBack = requireNotNull(acknowledgedBlue)
            val parentBeforeBack = CollageRootRecoveryStore.read(storage)
            val completedBeforeBack = CollageTileRecoveryStore.read(storage)
            fun namedPayloads() = listOf("gz-photo-projects-v2", "gz_collages", "named-project-identities")
                .flatMap { directory -> File(files, directory).walkTopDown().filter { it.isFile }.toList() }
                .associate { it.relativeTo(files).path to NamedProjectIdentity.version(it.readBytes()) }
            val namedBeforeBack = namedPayloads()
            val blueMid = rule.onNodeWithContentDescription("Adjust Blue • Mid", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            fun blueMidpoint(): Float =
                blueMid.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
            fun assertBackCustody(step: String, expectedChild: CollageChildRecoveryStore.Snapshot = beforeBack) {
                assertEquals("$step changed the completed-tile checkpoint", completedBeforeBack,
                    CollageTileRecoveryStore.read(storage))
                assertEquals("$step changed the Photo 2 owner, revision, target, history or tile anchor",
                    expectedChild, CollageChildRecoveryStore.read(storage))
                assertEquals("$step changed the mounted parent or sibling", initial, rule.runOnIdle { document.value })
                assertEquals("$step changed the durable parent", parentBeforeBack, CollageRootRecoveryStore.read(storage))
                assertArrayEquals("$step changed the original shared by both tiles", originalBytes, sourceFile.readBytes())
                assertEquals("$step changed the named project files", namedBeforeBack, namedPayloads())
            }

            val instrumentation = InstrumentationRegistry.getInstrumentation()
            fun sendFocusedBack(step: String) {
                rule.waitUntil("$step requires a focused Photo 2 activity window", 15_000) {
                    rule.runOnIdle { activity.window.decorView.hasWindowFocus() }
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }

            rule.onAllNodes(isDialog()).assertCountEquals(0)
            assertEquals("Blue Mid before the held movement", .5f, blueMidpoint(), 0f)
            val root = rule.onRoot().fetchSemanticsNode()
            val touchRoot = rule.onNode(isRoot() and SemanticsMatcher("original Collage activity root") { it.id == root.id })
            val blueNode = blueMid.fetchSemanticsNode()
            val sliderBounds = blueNode.boundsInRoot
            fun blueTrack(fraction: Float): Offset {
                val point = Offset(sliderBounds.left + sliderBounds.width * fraction, sliderBounds.center.y)
                assertTrue("Blue Mid touch point $point must be reachable in ${blueNode.touchBoundsInRoot}",
                    blueNode.touchBoundsInRoot.contains(point))
                return point - root.boundsInRoot.topLeft
            }
            val heldStart = blueTrack(.50f)
            val heldMid = blueTrack(.32f)
            val heldEnd = blueTrack(.18f)
            val staleEnd = blueTrack(.82f)
            try {
                touchRoot.performTouchInput {
                    check(currentPosition(0) == null) { "The earlier Green gesture left pointer 0 down" }
                    down(0, heldStart)
                    moveTo(0, heldMid, delayMillis = 60)
                    moveTo(0, heldEnd, delayMillis = 60)
                }
                val heldBlue = blueMidpoint()
                assertTrue("Held Blue drag should lower Mid below .5, observed $heldBlue", heldBlue < .5f)
                assertBackCustody("Held Blue drag before Back")
                sendFocusedBack("Back while Blue is held")
                rule.waitUntil("Held Back restores Blue Mid to .5", 15_000) { blueMidpoint() == .5f }
                rule.onAllNodes(isDialog()).assertCountEquals(0)
                assertBackCustody("First native Back with the pointer held")
                touchRoot.performTouchInput {
                    check(currentPosition(0) != null) { "Pointer 0 must remain down for the stale MOVE" }
                    moveTo(0, staleEnd, delayMillis = 60)
                }
                assertBackCustody("Stale Blue MOVE before UP")
                assertEquals("Stale Blue MOVE must preserve Mid before release", .5f, blueMidpoint(), 0f)
                rule.onAllNodes(isDialog()).assertCountEquals(0)
                touchRoot.performTouchInput {
                    check(currentPosition(0) != null) { "The original pointer must still be down before its only UP" }
                    up(0)
                }
            } catch (first: Throwable) {
                try {
                    touchRoot.performTouchInput { if (currentPosition(0) != null) cancel() }
                } catch (cleanup: Throwable) {
                    if (cleanup !== first) first.addSuppressed(cleanup)
                }
                throw first
            }
            assertEquals("Stale Blue UP must preserve Mid", .5f, blueMidpoint(), 0f)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            assertBackCustody("Stale Blue MOVE and UP")

            sendFocusedBack("Later Back after pointer release")
            val cancelBack = tileExitButton("Cancel")
            rule.onAllNodes(isDialog()).assertCountEquals(1)
            rule.onAllNodesWithText("Apply tile changes?", substring = false).assertCountEquals(1)
            assertBackCustody("Distinct native Back at the tile decision")
            cancelBack.performTouchInput { click(center) }
            rule.waitUntil("Cancel closes the tile decision and returns to Blue Mid", 20_000) {
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && blueMid.isDisplayed()
            }
            rule.onNodeWithText("Blue", substring = false).assertIsSelected()
            assertEquals("Canceled Back must keep the same Blue Mid control", .5f, blueMidpoint(), 0f)
            assertBackCustody("Cancel after the later native Back")

            val blueBeforeFresh = requireNotNull(beforeBack.draft)
            fun awaitBlueRevision(step: String, expected: CollageChildRecoveryStore.Draft): CollageChildRecoveryStore.Snapshot {
                var observed = CollageChildRecoveryStore.read(storage)
                rule.waitUntil("$step must acknowledge Photo 2 revision ${expected.child.revision}", 20_000) {
                    observed = CollageChildRecoveryStore.read(storage)
                    (observed.draft?.child?.revision ?: -1L) >= expected.child.revision
                }
                assertNotNull("$step must have an acknowledged checkpoint version", observed.version)
                assertEquals("$step must preserve Photo 2 and acknowledge exactly the expected edit and history",
                    expected, observed.draft)
                return observed
            }

            blueMid.assertIsDisplayed().assertIsEnabled().performTouchInput {
                check(currentPosition(0) == null) { "The canceled gesture left pointer 0 down before the fresh drag" }
                down(0, center)
                moveTo(0, Offset(width * .64f, center.y), delayMillis = 60)
                moveTo(0, Offset(width * .80f, center.y), delayMillis = 60)
                up(0)
            }
            val freshBlueMid = blueMidpoint()
            assertTrue("Fresh Blue Mid drag must settle in (.55, 1], observed $freshBlueMid",
                freshBlueMid > .55f && freshBlueMid <= 1f)
            val originalGrade = blueBeforeFresh.child.edits.grade
            val blueEdits = blueBeforeFresh.child.edits.copy(
                grade = originalGrade.copy(blueCurve = originalGrade.blueCurve.change(2, freshBlueMid)))
            val freshBlueDraft = blueBeforeFresh.copy(child = blueBeforeFresh.child.copy(
                revision = blueBeforeFresh.child.revision + 1L, edits = blueEdits,
                history = blueBeforeFresh.child.history.copy(
                    undo = blueBeforeFresh.child.history.undo + blueBeforeFresh.child.edits, redo = emptyList())))
            val freshBlue = awaitBlueRevision("Fresh Blue Mid drag", freshBlueDraft)
            assertNotEquals("Fresh Blue Mid must publish one new checkpoint", beforeBack.version, freshBlue.version)
            rule.onNodeWithText("Blue", substring = false).assertIsSelected()
            assertBackCustody("Fresh Blue Mid drag", freshBlue)

            rule.onNodeWithContentDescription("Undo", substring = false)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val undoneBlueDraft = blueBeforeFresh.copy(child = blueBeforeFresh.child.copy(
                revision = freshBlueDraft.child.revision + 1L,
                history = blueBeforeFresh.child.history.copy(redo = listOf(blueEdits))))
            val undoneBlue = awaitBlueRevision("Undo of the fresh Blue Mid drag", undoneBlueDraft)
            assertNotEquals("Undo must publish one new checkpoint", freshBlue.version, undoneBlue.version)
            rule.onNodeWithText("Blue", substring = false).assertIsSelected()
            assertEquals("One Undo must restore the acknowledged Blue midpoint", .5f, blueMidpoint(), 0f)
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
            assertBackCustody("Undo of the fresh Blue Mid drag", undoneBlue)
            val beforeLaterRed = requireNotNull(undoneBlue.draft).child

            selectCurve("Red").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.7f)) }
            val fresh = requireNotNull(childCheckpoint(storage, separateEdit).draft).child
            assertEquals(beforeLaterRed.revision + 1, fresh.revision)
            assertEquals(beforeLaterRed.history.undo + beforeLaterRed.edits, fresh.history.undo)
            assertEquals("The new Red edit must retire the undone Blue redo", emptyList<EditDocument>(), fresh.history.redo)
            rule.runOnIdle { retiredGreenReset() }
            val editingCheckpoint = childCheckpoint(storage, separateEdit)
            assertEquals(initial.photos[1].id, editingCheckpoint.draft?.anchor?.tileId)
            assertEquals(fresh, requireNotNull(editingCheckpoint.draft).child)
            saveProject("Save photo project", childName)
            waitText("Project saved on your phone")
            val separate = requireNotNull(ProjectStore.loadNamed(storage, childName))
            assertEquals(source, separate.content.image)
            assertEquals(separateEdit, separate.content.document)
            rule.runOnIdle { assertEquals(initial, document.value) }

            rule.onNodeWithContentDescription("Back", substring = false).performClick()
            val staleApply = requireNotNull(tileExitButton("Apply to tile").fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action)
            tileExitAction("Cancel")
            rule.onNodeWithContentDescription("Adjust Red • Mid", substring = false).assertIsDisplayed()

            cancelMountedTile("Cancel after declining Back")
            val retired = CollageChildRecoveryStore.read(storage)
            assertNull(retired.draft)
            assertNotEquals(editingCheckpoint.version, retired.version)
            verifyMountedRetirement(storage, File(folder, "retirement-proof"), requireNotNull(editingCheckpoint.draft))
            rule.runOnIdle { assertEquals(initial, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertEquals(separate, ProjectStore.loadNamed(storage, childName))

            val cleanName = "Clean tile photo"
            assertTrue(ProjectStore.save(storage, cleanName, source, EditDocument()))
            val clean = requireNotNull(ProjectStore.loadNamed(storage, cleanName))
            editSecondTile()
            selectCurve("Red").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.7f)) }
            val replacedChild = requireNotNull(childCheckpoint(storage, separateEdit).draft)
            val whiteBalance = hasText("Auto white balance", substring = false) and hasClickAction()
            choose("photo-tools", "Color")
            val staleWhiteBalance = requireNotNull(rule.onNode(whiteBalance)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            option("Open photo project…")
            waitText("Unsaved changes")
            dialogAction("Discard")
            waitText(cleanName)
            dialogAction(cleanName)
            dialogAction("Open project")
            val lookFiles = rule.onNode(hasTestTag("regular-look-files") and isEnabled() and hasClickAction())
            rule.waitUntil(20_000) {
                lookFiles.isDisplayed() && rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
            selectCurve("Red")
            rule.onNodeWithText("+0.50", substring = false).assertIsDisplayed()
            assertEquals(replacedChild.child.editorOwner, CollageChildRecoveryStore.read(storage).draft?.child?.editorOwner)

            choose("photo-tools", "Color")
            rule.runOnIdle { staleWhiteBalance() }
            rule.waitUntil(20_000) {
                rule.onAllNodes(whiteBalance and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()

            val staleColorAction = requireNotNull(rule.onNode(whiteBalance)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            choose("photo-tools", "Light")
            rule.onNode(whiteBalance).assertDoesNotExist()
            rule.runOnIdle { staleColorAction() }
            val autoTone = hasText("Auto tone", substring = false) and hasClickAction()
            rule.waitUntil(20_000) {
                rule.onAllNodes(autoTone and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()

            choose("photo-tools", "Color")
            rule.onNode(whiteBalance).assertIsDisplayed().assertIsEnabled()
            rule.runOnIdle { staleColorAction() }
            rule.waitUntil(20_000) {
                rule.onAllNodes(whiteBalance and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()

            choose("photo-tools", "Light")
            val staleLightAction = requireNotNull(rule.onNode(autoTone)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            choose("photo-tools", "Color")
            rule.onNode(autoTone).assertDoesNotExist()
            rule.runOnIdle { staleLightAction() }
            rule.waitUntil(20_000) {
                rule.onAllNodes(whiteBalance and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()

            choose("photo-tools", "Light")
            rule.onNode(autoTone).assertIsDisplayed().assertIsEnabled()
            rule.runOnIdle { staleLightAction() }
            rule.waitUntil(20_000) {
                rule.onAllNodes(autoTone and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()

            val untouchedName = "Tile Develop remains neutral"
            saveProject("Save photo project as…", untouchedName)
            waitText("Project saved on your phone")
            val untouched = requireNotNull(ProjectStore.loadNamed(storage, untouchedName))
            assertEquals(source, untouched.content.image)
            assertEquals(EditDocument(), untouched.content.document)
            cancelMountedTile("Cancel clean named replacement")
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            rule.runOnIdle { assertEquals(initial, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertEquals(clean, ProjectStore.loadNamed(storage, cleanName))

            editSecondTile()
            choose("photo-tools", "Color")
            rule.onNode(whiteBalance).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val whiteBalanced = EditDocument(grade = Grade(tint = .32f))
            val balancedChild = requireNotNull(childCheckpoint(storage, whiteBalanced).draft)
            assertEquals(initial.photos[1].id, balancedChild.anchor.tileId)
            assertNotEquals(replacedChild.child.editorOwner, balancedChild.child.editorOwner)
            val previousCompletedTile = CollageTileRecoveryStore.read(storage)
            val done = rule.onNodeWithText("Done", substring = false)
            val doneBeforeSave = requireNotNull(done.assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val guardedName = "Guarded collage tile"
            option("Save photo project as…")
            val nameField = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            nameField.assertIsDisplayed().performTextReplacement(guardedName)
            val save = requireNotNull(rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            // If the retained Done takes the foreground, it sets busy before Save can claim its own dialog.
            rule.runOnIdle {
                doneBeforeSave()
                save()
            }
            rule.waitUntil(20_000) { ProjectStore.loadNamed(storage, guardedName) != null }
            val guardedSave = requireNotNull(ProjectStore.loadNamed(storage, guardedName))
            assertEquals(source, guardedSave.content.image)
            assertEquals(whiteBalanced, guardedSave.content.document)
            rule.waitUntil(20_000) {
                CollageChildRecoveryStore.read(storage).draft?.child?.saved == guardedSave.project
            }
            val savedChild = requireNotNull(childCheckpoint(storage, whiteBalanced).draft)
            assertEquals(balancedChild.child.editorOwner, savedChild.child.editorOwner)
            assertEquals(previousCompletedTile, CollageTileRecoveryStore.read(storage))
            rule.runOnIdle { assertEquals(initial, document.value) }

            waitText("Project saved on your phone")
            rule.mainClock.autoAdvance = false
            try {
                val currentDone = requireNotNull(done.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                rule.runOnIdle {
                    currentDone()
                    activity.onBackPressedDispatcher.onBackPressed()
                }
            } finally {
                rule.mainClock.autoAdvance = true
            }
            val canceled = "Tile apply canceled. Your edits are still open."
            try {
                rule.waitUntil(timeoutMillis = 1_500L) {
                    rule.onAllNodesWithText(canceled, substring = false).fetchSemanticsNodes().size == 1
                }
            } catch (timeout: ComposeTimeoutException) {
                val parentChanged = rule.runOnIdle { document.value != initial }
                val childMounted = rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                val checking = rule.onAllNodesWithText("Checking the tile source…", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
                val dialogOpen = rule.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()
                throw AssertionError(
                    "Tile cancellation was missing. Parent changed=$parentChanged, child mounted=$childMounted, " +
                        "verification visible=$checking, dialog open=$dialogOpen.", timeout
                )
            }
            rule.onNodeWithText(canceled, substring = false).assertExists()
            rule.waitUntil(20_000) {
                rule.onAllNodes(hasText("Done", substring = false) and isEnabled()).fetchSemanticsNodes().size == 1
            }
            assertEquals(previousCompletedTile, CollageTileRecoveryStore.read(storage))
            assertEquals(savedChild, childCheckpoint(storage, whiteBalanced).draft)
            rule.runOnIdle { assertEquals(initial, document.value) }
            try {
                sourceFile.writeBytes(changedBytes)
                rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                waitText("The tile source changed. Your edits are still open.")
                rule.onNodeWithTag("photo-tools").assertIsDisplayed()
                rule.onNodeWithText("Done", substring = false).assertIsEnabled()
                rule.runOnIdle { assertEquals(initial, document.value) }
                assertEquals(previousCompletedTile, CollageTileRecoveryStore.read(storage))
                assertEquals(savedChild, childCheckpoint(storage, whiteBalanced).draft)
                assertEquals(separate, ProjectStore.loadNamed(storage, childName))
                assertArrayEquals(changedBytes, sourceFile.readBytes())
            } finally {
                sourceFile.writeBytes(originalBytes)
            }
            val recoverable = requireNotNull(childCheckpoint(storage, whiteBalanced).draft)
            val verifiedParent = CollageChildRecoveryStore.verify(storage, recoverable) {}
            assertEquals(initial, verifiedParent.restored.draft?.document)
            assertEquals(savedChild, recoverable)
            tap("Done")
            val balancedParent = initial.copy(
                photos = listOf(initial.photos[0], initial.photos[1].copy(edits = whiteBalanced))
            )
            rule.waitUntil(30_000) { document.value == balancedParent }
            awaitParent("Apply white balance to tile")
            val balancedFile = File(folder, "white-balanced-tile.png").apply { writeBytes(sentinel) }
            rule.runOnIdle { destination = uri(balancedFile) }
            // Tint adds .0128 to red and blue and subtracts .0256 from green before 8-bit rounding.
            verifyPng(balancedFile, inputColor, Color.rgb(131, 83, 131))
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(initial, document.value)
                destination = uri(targetFile)
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            assertArrayEquals(originalBytes, sourceFile.readBytes())
            assertEquals(untouched, ProjectStore.loadNamed(storage, untouchedName))

            editSecondTile()
            selectCurve("Blue").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.3f)) }
            val liveBlue = childCheckpoint(storage, tileEdit)
            assertNotEquals(editingCheckpoint.draft?.child?.editorOwner, liveBlue.draft?.child?.editorOwner)
            rule.onNodeWithContentDescription("Back", substring = false).performClick()
            tileExitButton("Apply to tile")
            rule.runOnIdle { staleApply() }
            assertEquals("A canceled child must not retire the new draft", liveBlue, CollageChildRecoveryStore.read(storage))
            tileExitAction("Apply to tile")
            rule.waitUntil(30_000) { document.value == applied }
            awaitParent("Apply to tile")
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(initial, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, document.value) }
            saveProject("Save project", parentName)
            waitText("Collage project saved")
            val savedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            assertEquals(applied, savedParent.content)

            remountAndOpen(parentName)
            rule.runOnIdle { assertEquals(applied, document.value) }
            editSecondTile()
            selectCurve("Blue").assertIsDisplayed()
            rule.onNodeWithText("+0.30", substring = false).assertIsDisplayed()
            cancelMountedTile("Cancel reopened tile")

            verifyPng(targetFile, inputColor, editedColor)
            val firstExport = targetFile.readBytes()
            assertEquals(separate, ProjectStore.loadNamed(storage, childName))
            assertEquals(savedParent, CollageStore.loadNamed(storage, parentName))
            assertArrayEquals(originalBytes, sourceFile.readBytes())

            fun mountedMove(label: String): SemanticsNodeInteraction {
                val button = hasText(label, substring = false) and hasClickAction()
                val row = hasTestTag("collage-tile-actions")
                rule.onNode(row).performScrollToNode(button)
                return rule.onNode(button and hasAnyAncestor(row)).assertIsDisplayed().assertIsEnabled()
            }

            fun captureMove(label: String) =
                requireNotNull(mountedMove(label).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

            val moved = applied.copy(photos = applied.photos.reversed())
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            val staleLeft = captureMove("Move left")
            for (tile in listOf("Photo 1", "Photo 2")) {
                tap(tile)
                rule.runOnIdle {
                    staleLeft()
                    assertEquals("A stale Move left must preserve both tiles", applied, document.value)
                }
                rule.onNodeWithText(tile, substring = false).assertIsSelected()
            }
            val staleDeckMove = captureMove("Move left")
            choose("collage-sections", "Style")
            rule.onNodeWithTag("collage-tile-actions").assertDoesNotExist()
            choose("collage-sections", "Photos")
            val stalePickerMove = captureMove("Move left")
            rule.runOnIdle {
                staleDeckMove()
                assertEquals(applied, document.value)
            }
            option("Add photos…")
            rule.waitUntil(20_000) { addResult.value != null }
            rule.runOnIdle {
                stalePickerMove()
                assertEquals(applied, document.value)
            }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            editSelectedTile()
            selectCurve("Blue").assertIsDisplayed()
            rule.onNodeWithText("+0.30", substring = false).assertIsDisplayed()
            cancelMountedTile("Cancel edit with Add photos pending")
            assertNotNull(addResult.value)

            mountedMove("Move left").performTouchInput { click(center) }
            rule.runOnIdle {
                assertEquals(moved, document.value)
                val deliverAdd = requireNotNull(addResult.value)
                addResult.value = null
                deliverAdd()
            }
            rule.waitForIdle()
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            val staleRight = captureMove("Move right")
            tap("Photo 2")
            tap("Photo 1")
            rule.runOnIdle {
                staleRight()
                assertEquals("A stale Move right and a late Add result must preserve both tiles", moved, document.value)
            }
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithText("Photo 2", substring = false).assertIsSelected()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(moved, document.value) }
            rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            editSelectedTile()
            selectCurve("Blue").assertIsDisplayed()
            rule.onNodeWithText("+0.30", substring = false).assertIsDisplayed()
            cancelMountedTile("Cancel reordered tile")

            val movedName = "Reordered Collage RGB curve"
            saveProject("Save project as…", movedName)
            waitText("Collage project saved")
            val savedMoved = requireNotNull(CollageStore.loadNamed(storage, movedName))
            assertEquals(moved, savedMoved.content)
            remountAndOpen(movedName)
            rule.runOnIdle { assertEquals(moved, document.value) }
            choose("collage-sections", "Photos")
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()

            val movedFile = File(folder, "reordered-collage.png").apply { writeBytes(sentinel) }
            rule.runOnIdle { destination = uri(movedFile) }
            verifyPng(movedFile, editedColor, inputColor)

            val remove = hasText("Remove photo", substring = false) and hasClickAction()
            rule.onNodeWithTag("collage-tile-actions").performScrollToNode(remove)
            val staleRemove = requireNotNull(rule.onNode(remove).assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            for (tile in listOf("Photo 2", "Photo 1")) {
                tap(tile)
                rule.runOnIdle {
                    staleRemove()
                    assertEquals("A stale Remove must leave both tile owners intact", moved, document.value)
                }
                rule.onNodeWithText(tile, substring = false).assertIsSelected()
            }

            tap("Photo 2")
            choose("collage-tile-actions", "Remove photo")
            val remaining = moved.copy(photos = listOf(moved.photos.first()))
            rule.runOnIdle { assertEquals(remaining, document.value) }
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(moved, document.value) }
            rule.onNodeWithText("Photo 1", substring = false).assertIsSelected()
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(remaining, document.value) }

            val remainingName = "Remaining Collage RGB curve"
            saveProject("Save project as…", remainingName)
            waitText("Collage project saved")
            val savedRemaining = requireNotNull(CollageStore.loadNamed(storage, remainingName))
            assertEquals(remaining, savedRemaining.content)
            remountAndOpen(remainingName)
            rule.runOnIdle { assertEquals(remaining, document.value) }
            val remainingFile = File(folder, "remaining-collage.png").apply { writeBytes(sentinel) }
            rule.runOnIdle { destination = uri(remainingFile) }
            verifyPng(remainingFile, editedColor, editedColor)
            assertEquals(savedRemaining, CollageStore.loadNamed(storage, remainingName))

            fun stroke(x: Float, y: Float) = BrushStroke(listOf(BrushPoint(x, y)))
            val firstMark = PrivacyEdit(kind = PrivacyKind.BLACK_BRUSH, brushSize = .10f,
                strokes = listOf(stroke(.5f, .5f)))
            val secondMark = PrivacyEdit(kind = PrivacyKind.BLACK_BRUSH, brushSize = .10f,
                strokes = listOf(stroke(.25f, .25f), stroke(.75f, .75f)))
            val originalChild = initial.photos[1].edits
            val seededChild = originalChild.copy(privacy = listOf(firstMark, secondMark))
            val seeded = initial.copy(photos = listOf(initial.photos[0], initial.photos[1].copy(edits = seededChild)))
            val privacyOrigin = "Two privacy marks on the second tile"
            assertTrue(CollageStore.save(storage, privacyOrigin, seeded))
            remountAndOpen(privacyOrigin)
            editSecondTile()
            choose("photo-tools", EditTab.PRIVACY.title)
            val firstLabel = "${PrivacyKind.BLACK_BRUSH.title} 1"
            val secondLabel = "${PrivacyKind.BLACK_BRUSH.title} 2"
            choose("privacy-edits", firstLabel)
            val commands = listOf("Remove", "Undo stroke", "Clear paint")
            val held = commands.map { label ->
                val action = hasText(label, substring = false) and hasClickAction()
                rule.onNodeWithTag("privacy-edits").performScrollToNode(action)
                requireNotNull(rule.onNode(action and hasAnyAncestor(hasTestTag("privacy-edits")))
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            }

            for (label in listOf(secondLabel, firstLabel)) {
                choose("privacy-edits", label)
                rule.runOnIdle { held.forEach { it() } }
                rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
                rule.onNodeWithTag("privacy-edits").performScrollToNode(hasText(label, substring = false))
                rule.onNodeWithText(label, substring = false).assertIsSelected()
            }

            choose("privacy-edits", secondLabel)
            choose("privacy-edits", "Undo stroke")
            childCheckpoint(storage, seededChild.copy(privacy = listOf(firstMark,
                secondMark.copy(strokes = secondMark.strokes.take(1)))))
            choose("privacy-edits", "Clear paint")
            childCheckpoint(storage, seededChild.copy(privacy = listOf(firstMark, secondMark.copy(strokes = emptyList()))))
            choose("privacy-edits", "Remove")
            val appliedEdits = seededChild.copy(privacy = listOf(firstMark))
            childCheckpoint(storage, appliedEdits)
            val covered = seeded.copy(photos = listOf(seeded.photos[0], seeded.photos[1].copy(edits = appliedEdits)))
            tap("Done")
            awaitParent("Apply retained Privacy mark")
            rule.runOnIdle { assertEquals(covered, document.value) }
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(seeded, document.value) }
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(covered, document.value) }

            val privacyName = "One privacy mark"
            saveProject("Save project as…", privacyName)
            waitText("Collage project saved")
            assertEquals(covered, CollageStore.loadNamed(storage, privacyName)?.content)
            remountAndOpen(privacyName)
            rule.runOnIdle { assertEquals(covered, document.value) }
            val privacyPng = File(folder, "privacy-collage.png").apply { writeBytes(sentinel) }
            rule.runOnIdle { destination = uri(privacyPng) }
            verifyPng(privacyPng, inputColor, inputColor, rightCenter = Color.BLACK)
            assertEquals(seeded, CollageStore.loadNamed(storage, privacyOrigin)?.content)

            assertEquals(separate, ProjectStore.loadNamed(storage, childName))
            assertEquals(savedParent, CollageStore.loadNamed(storage, parentName))
            assertEquals(savedMoved, CollageStore.loadNamed(storage, movedName))
            assertArrayEquals(firstExport, targetFile.readBytes())
            assertArrayEquals(originalBytes, sourceFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun tileLightResetStaysWithItsMountedControlAndRevision() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "rst-").toFile()
        val mounted = mutableStateOf(true)
        val mountEpoch = mutableIntStateOf(0)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            fun uri(file: File) = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
            val sourceFile = File(folder, "original.png")
            val output = File(folder, "done.png")
            val inputColor = Color.rgb(128, 90, 128)
            val orange = Color.rgb(255, 128, 0)
            val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(inputColor)
                Canvas(image).apply {
                    drawRect(0f, 0f, 128f, 32f, Paint().apply { color = orange })
                    drawRect(44f, 56f, 52f, 72f, Paint().apply { color = Color.GREEN })
                }
                sourceFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            val original = sourceFile.readBytes()
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                ProPixelSize(128, 128))
            val source = uri(sourceFile).toString()
            val retainedGrade = Grade(blueCurve = CurvePoints().change(2, .3f))
            val seededEdit = EditDocument(grade = retainedGrade.copy(exposure = .75f, contrast = .5f))
            val sibling = CollagePhoto(source, sourceIdentity = identity)
            val selected = CollagePhoto(source, edits = seededEdit, sourceIdentity = identity)
            val originalParent = CollageDocument(photos = listOf(sibling, selected),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD))
            val document = mutableStateOf(originalParent)
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals("image/png", input.type)
                        dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri(output)))
                    }
                }
            }
            rule.setContent {
                if (mounted.value) key(mountEpoch.intValue) {
                    CompositionLocalProvider(
                        LocalContext provides storage, LocalActivityResultRegistryOwner provides picker
                    ) {
                        CollageWorkspaceScreen(document.value, { document.value = it }, {})
                    }
                }
            }

            fun mountedFlip(): SemanticsNodeInteraction {
                val transforms = hasTestTag("crop-transforms")
                val flip = hasText("Flip horizontal", substring = false) and hasClickAction()
                rule.onNode(transforms).performScrollToNode(flip)
                return rule.onNode(flip and hasAnyAncestor(transforms)).assertIsDisplayed().assertIsEnabled()
            }

            fun resetButton() = rule.onNode(hasText("Reset", substring = false) and hasClickAction())
                .assertIsDisplayed().assertIsEnabled()
            fun retainReset() = requireNotNull(resetButton().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            fun displayedExposure(value: String) {
                rule.onNodeWithContentDescription("Adjust Exposure", substring = false).assertIsDisplayed()
                rule.onNodeWithText(value, substring = false).assertIsDisplayed()
            }
            fun editLight() {
                editSecondTile()
                choose("photo-tools", "Light")
                displayedExposure("+0.75")
            }

            editLight()
            rule.onNodeWithContentDescription("Adjust Exposure", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            val beforeLooks = seededEdit.copy(grade = seededEdit.grade.copy(exposure = 1f))
            val lookChild = requireNotNull(childCheckpoint(storage, beforeLooks).draft).child
            choose("photo-tools", "Looks")
            val natural = rule.onNode(hasText("Natural", substring = false) and hasClickAction())
                .assertIsDisplayed().assertIsEnabled()
            val retiredLook = requireNotNull(natural.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            choose("photo-tools", "Light")
            choose("photo-tools", "Looks")
            rule.runOnIdle { assertTrue(retiredLook()) }
            choose("photo-tools", "Light")
            displayedExposure("+1.00")
            val afterRemount = requireNotNull(childCheckpoint(storage, beforeLooks).draft).child
            assertEquals(lookChild.revision, afterRemount.revision)
            assertEquals(lookChild.history, afterRemount.history)

            tap("Contrast")
            rule.onNodeWithContentDescription("Adjust Contrast", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
            val nextGrade = beforeLooks.copy(grade = beforeLooks.grade.copy(contrast = .25f))
            val beforeFreshLook = requireNotNull(childCheckpoint(storage, nextGrade).draft).child
            choose("photo-tools", "Looks")
            rule.runOnIdle { assertTrue(retiredLook()) }
            choose("photo-tools", "Light")
            displayedExposure("+1.00")
            val afterNewRevision = requireNotNull(childCheckpoint(storage, nextGrade).draft).child
            assertEquals(beforeFreshLook.revision, afterNewRevision.revision)
            assertEquals(beforeFreshLook.history, afterNewRevision.history)

            choose("photo-tools", "Looks")
            natural.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            val expectedLook = nextGrade.copy(grade = Looks.all.single { it.name == "Natural" }.grade)
            assertNotEquals(nextGrade, expectedLook)
            val appliedLook = requireNotNull(childCheckpoint(storage, expectedLook).draft)
            assertEquals(beforeFreshLook.revision + 1, appliedLook.child.revision)
            assertNotEquals(beforeFreshLook.history, appliedLook.child.history)
            assertEquals(selected.id, appliedLook.anchor.tileId)
            cancelMountedTile("Cancel mounted Looks")
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()

            editLight()
            resetButton().performTouchInput { click(center) }
            val canceledEdit = seededEdit.copy(grade = seededEdit.grade.copy(exposure = 0f))
            assertEquals(selected.id, childCheckpoint(storage, canceledEdit).draft?.anchor?.tileId)
            cancelMountedTile("Cancel Light Reset")
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()

            editLight()
            choose("photo-tools", "Crop")
            val retiredFlip = requireNotNull(mountedFlip().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            choose("photo-tools", "Light")
            tap("Contrast")
            rule.onNodeWithContentDescription("Adjust Contrast", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
            val activeEdit = seededEdit.copy(grade = seededEdit.grade.copy(contrast = .25f))
            val beforeRetiredFlip = requireNotNull(childCheckpoint(storage, activeEdit).draft)
            choose("photo-tools", "Crop")
            rule.runOnIdle { assertTrue(retiredFlip()) }
            choose("photo-tools", "Light")
            tap("Contrast")
            rule.onNodeWithText("+0.25", substring = false).assertIsDisplayed()
            val afterRetiredFlip = requireNotNull(childCheckpoint(storage, activeEdit).draft)
            assertEquals(beforeRetiredFlip.anchor, afterRetiredFlip.anchor)
            assertEquals(beforeRetiredFlip.child.editorOwner, afterRetiredFlip.child.editorOwner)
            assertEquals(beforeRetiredFlip.child.revision, afterRetiredFlip.child.revision)
            assertEquals(beforeRetiredFlip.child.history, afterRetiredFlip.child.history)
            assertEquals(activeEdit, afterRetiredFlip.child.edits)
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            tap("Exposure")
            val switchedReset = retainReset()
            tap("Contrast")
            rule.runOnIdle { switchedReset() }
            rule.onNodeWithText("+0.25", substring = false).assertIsDisplayed()
            childCheckpoint(storage, activeEdit)
            tap("Exposure")
            displayedExposure("+0.75")
            rule.runOnIdle { switchedReset() }
            displayedExposure("+0.75")
            childCheckpoint(storage, activeEdit)

            val collapsedReset = retainReset()
            rule.onNodeWithContentDescription("Collapse tools", substring = false).assertIsDisplayed().performClick()
            rule.onNodeWithContentDescription("Expand tools", substring = false).assertIsDisplayed().performClick()
            displayedExposure("+0.75")
            rule.runOnIdle { collapsedReset() }
            displayedExposure("+0.75")

            val beforeHeldLight = requireNotNull(childCheckpoint(storage, activeEdit).draft).child
            val exposureSlider = rule.onNodeWithContentDescription("Adjust Exposure", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            val retiredExposure = requireNotNull(
                exposureSlider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action
            )
            exposureSlider.performTouchInput {
                down(0, center)
                moveTo(0, Offset(width * .36f, center.y), delayMillis = 60)
                moveTo(0, Offset(width * .22f, center.y), delayMillis = 60)
            }
            try {
                val liveExposure = exposureSlider.fetchSemanticsNode()
                    .config[SemanticsProperties.ProgressBarRangeInfo].current
                assertTrue("The held Exposure drag must change the live draft.", liveExposure < .75f)
                rule.onNodeWithText("Contrast", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            } finally {
                rule.onRoot().performTouchInput { up(0) }
            }
            rule.runOnIdle { retiredExposure(-1f) }
            val afterHeldLight = requireNotNull(childCheckpoint(storage, activeEdit).draft).child
            assertEquals(beforeHeldLight.revision, afterHeldLight.revision)
            assertEquals(beforeHeldLight.history, afterHeldLight.history)
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            rule.onNodeWithContentDescription("Adjust Contrast", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
            childCheckpoint(storage, activeEdit.copy(grade = activeEdit.grade.copy(contrast = .5f)))

            resetButton().performTouchInput { click(center) }
            val contrastReset = activeEdit.copy(grade = activeEdit.grade.copy(contrast = 0f))
            childCheckpoint(storage, contrastReset)
            tap("Exposure")
            val previousRevisionReset = retainReset()
            rule.onNodeWithContentDescription("Adjust Exposure", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            childCheckpoint(storage, contrastReset.copy(grade = contrastReset.grade.copy(exposure = 1f)))
            rule.runOnIdle { previousRevisionReset() }
            displayedExposure("+1.00")

            resetButton().performTouchInput { click(center) }
            val lightReset = seededEdit.copy(grade = retainedGrade)
            childCheckpoint(storage, lightReset)

            fun displayedMix(control: String, value: String): SemanticsNodeInteraction {
                rule.onNodeWithText(value, substring = false).assertIsDisplayed()
                return rule.onNodeWithContentDescription("Adjust $control", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
            }
            fun mixedEdit(redHue: Float) = lightReset.copy(grade = retainedGrade.copy(
                colorMix = ColorBand.entries.map { band ->
                    when (band) {
                        ColorBand.RED -> ColorMix(hue = redHue)
                        ColorBand.ORANGE -> ColorMix(saturation = -1f)
                        else -> ColorMix()
                    }
                }
            ))

            choose("photo-tools", "Mix")
            tap("Orange")
            tap("Saturation")
            displayedMix("Orange saturation", "+0.00")
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-1f)) }
            childCheckpoint(storage, mixedEdit(0f))
            tap("Red")
            tap("Hue")
            displayedMix("Red hue", "+0.00")
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
            val beforeHeldMix = requireNotNull(childCheckpoint(storage, mixedEdit(.5f)).draft).child
            tap("Orange")
            tap("Saturation")
            val orangeSlider = displayedMix("Orange saturation", "-1.00")
            val retiredProgress = requireNotNull(orangeSlider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            orangeSlider.performTouchInput {
                down(0, center)
                moveTo(0, Offset(width * .67f, center.y), delayMillis = 60)
                moveTo(0, Offset(width * .84f, center.y), delayMillis = 60)
            }
            try {
                val liveValue = orangeSlider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                assertTrue("The held Orange drag must change live saturation.", liveValue > -1f)
                rule.onNodeWithText("Red", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
                rule.onNodeWithText("Hue", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            } finally {
                rule.onRoot().performTouchInput { up(0) }
            }
            rule.runOnIdle { retiredProgress(-.25f) }
            displayedMix("Red hue", "+0.50")
            val afterHeldMix = requireNotNull(childCheckpoint(storage, mixedEdit(.5f)).draft).child
            assertEquals(beforeHeldMix.revision, afterHeldMix.revision)
            assertEquals(beforeHeldMix.history, afterHeldMix.history)
            rule.runOnIdle { assertEquals(originalParent, document.value) }

            val beforeBandChange = retainReset()
            tap("Orange")
            rule.runOnIdle { beforeBandChange() }
            tap("Red")
            displayedMix("Red hue", "+0.50")
            rule.runOnIdle { beforeBandChange() }
            displayedMix("Red hue", "+0.50")

            val beforeAxisChange = retainReset()
            tap("Saturation")
            rule.runOnIdle { beforeAxisChange() }
            tap("Hue")
            displayedMix("Red hue", "+0.50")
            rule.runOnIdle { beforeAxisChange() }
            displayedMix("Red hue", "+0.50")

            val beforeCollapse = retainReset()
            rule.onNodeWithContentDescription("Collapse tools", substring = false).assertIsDisplayed().performClick()
            rule.onNodeWithContentDescription("Expand tools", substring = false).assertIsDisplayed().performClick()
            rule.runOnIdle { beforeCollapse() }
            val slider = displayedMix("Red hue", "+0.50")
            val beforeMixerEdit = retainReset()
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
            childCheckpoint(storage, mixedEdit(.75f))
            rule.runOnIdle { beforeMixerEdit() }
            displayedMix("Red hue", "+0.75")

            resetButton().performTouchInput { click(center) }
            displayedMix("Red hue", "+0.00")
            val beforeFlip = requireNotNull(childCheckpoint(storage, mixedEdit(0f)).draft)
            choose("photo-tools", "Crop")
            mountedFlip().performTouchInput { click(center) }
            val edited = mixedEdit(0f).copy(mirrored = true)
            val flipped = requireNotNull(childCheckpoint(storage, edited).draft)
            assertEquals(selected.id, flipped.anchor.tileId)
            assertEquals(beforeFlip.anchor, flipped.anchor)
            assertEquals(beforeFlip.child.editorOwner, flipped.child.editorOwner)
            assertEquals(beforeFlip.child.revision + 1, flipped.child.revision)
            assertEquals(beforeFlip.child.history.undo.size + 1, flipped.child.history.undo.size)
            assertEquals(mixedEdit(0f), flipped.child.history.undo.last())
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            choose("photo-tools", "Mix")
            tap("Done")
            awaitParent("Apply Light Reset")
            val applied = originalParent.copy(photos = listOf(sibling, selected.copy(edits = edited)))
            rule.runOnIdle { assertEquals(applied, document.value) }
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(originalParent, document.value) }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, document.value) }

            val projectName = "Tile Light Reset"
            saveProject("Save project", projectName)
            waitText("Collage project saved")
            assertEquals(applied, CollageStore.loadNamed(storage, projectName)?.content)
            rule.runOnIdle {
                document.value = CollageDocument()
                mountEpoch.intValue++
            }
            waitText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitText(projectName)
            tap(projectName)
            dialogAction("Open")
            waitText("Saved collage opened")
            rule.runOnIdle { assertEquals(applied, document.value) }

            val journal = PendingExportJournal(storage.filesDir)
            option("Export image…")
            tap("JPEG · JPG  ▾")
            tap("PNG · Lossless")
            tap("Save PNG")
            rule.waitUntil(45_000) {
                output.length() > 32 && journal.read(ExportWorkspace.COLLAGE) == null &&
                    rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val decoded = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(CollageQuality.STANDARD.maxEdge, decoded.width)
                assertEquals(inputColor, decoded.getPixel(decoded.width / 4, decoded.height / 2))
                assertEquals(orange, decoded.getPixel(decoded.width / 4, decoded.height / 8))
                // Full Orange desaturation turns its near-center hue at full value white.
                assertEquals(Color.WHITE, decoded.getPixel(decoded.width * 3 / 4, decoded.height / 8))
                // The retained blue midpoint maps input 128 to 77 when Light is neutral.
                val developedColor = Color.rgb(128, 90, 77)
                assertEquals(developedColor, decoded.getPixel(decoded.width * 3 / 4, decoded.height / 2))
                assertEquals(Color.GREEN, decoded.getPixel(decoded.width / 8, decoded.height / 2))
                assertEquals(developedColor, decoded.getPixel(decoded.width * 5 / 8, decoded.height / 2))
                assertEquals(Color.GREEN, decoded.getPixel(decoded.width * 7 / 8, decoded.height / 2))
            } finally { decoded.recycle() }
            assertArrayEquals(original, sourceFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun selectedTileSharpenAppliesOnlyAfterDoneAndSurvivesNamedPng() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-sharpen-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            val photoWidth = 800
            val photoHeight = 1600
            val edge = photoWidth / 2
            val dark = Color.rgb(96, 96, 96)
            val light = Color.rgb(160, 160, 160)
            val sourceFile = File(folder, "original.png")
            val bitmap = Bitmap.createBitmap(photoWidth, photoHeight, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(dark)
                Canvas(bitmap).drawRect(edge.toFloat(), 0f, photoWidth.toFloat(), photoHeight.toFloat(),
                    Paint().apply { color = light })
                sourceFile.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val original = sourceFile.readBytes()
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", sourceFile)
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                ProPixelSize(photoWidth, photoHeight))
            val sibling = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), sourceIdentity = identity)
            assertNotEquals(sibling.id, selected.id)
            val parent = CollageDocument(photos = listOf(sibling, selected),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD))
            val edited = selected.edits.copy(grade = selected.edits.grade.copy(sharpen = .75f))
            val applied = parent.copy(photos = listOf(sibling, selected.copy(edits = edited)))
            val originalName = "Detail original collage"
            val sharpenedName = "Detail sharpened collage"
            assertTrue(CollageStore.save(storage, originalName, parent))
            val namedOriginal = requireNotNull(CollageStore.loadNamed(storage, originalName))

            val output = File(folder, "sharpened.png")
            val sentinel = byteArrayOf(12, 27, 39)
            output.writeBytes(sentinel)
            val destination = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", output)
            var launches = 0
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals("image/png", input.type)
                        launches++
                        dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                    }
                }
            }
            val document = mutableStateOf(CollageDocument())
            val session = mutableStateOf(CollageWorkspaceSession())
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalContext provides storage, LocalActivityResultRegistryOwner provides picker
                ) {
                    CollageWorkspaceScreenContent(document.value, { document.value = it }, {}, {},
                        session.value, { session.value = it })
                }
            }

            fun openNamed(name: String, expected: CollageDocument) {
                val saved = requireNotNull(CollageStore.loadNamed(storage, name))
                assertEquals(expected, saved.content)
                val previousOwner = rule.runOnIdle { session.value.documentId }
                option("Open project…")
                waitText(name)
                tap(name)
                dialogAction("Open")
                rule.waitUntil(20_000) {
                    val opened = session.value
                    opened.documentId != previousOwner && opened.savedProject == saved.project &&
                        document.value == expected
                }
                waitText("Saved collage opened")
                rule.runOnIdle {
                    assertNotEquals(previousOwner, session.value.documentId)
                    assertEquals(saved.project, session.value.savedProject)
                    assertEquals(expected, session.value.savedDocument)
                    assertEquals(expected, document.value)
                }
            }

            val target = DevelopDockTarget.Slider(EditTab.DETAIL, "Sharpen")
            // Installing a fresh child advances its revision once. Finishing one Sharpen edit advances it again.
            val editedRevision = 2L
            fun awaitSharpenedChild(phase: String, parentOwner: String): CollageChildRecoveryStore.Draft {
                var last: CollageChildRecoveryStore.Snapshot? = null
                try {
                    rule.waitUntil(20_000) {
                        val snapshot = CollageChildRecoveryStore.read(storage)
                        last = snapshot
                        val draft = snapshot.draft
                        draft != null && snapshot.version != null && draft.anchor.parentId == parentOwner &&
                            draft.anchor.tileId == selected.id && draft.child.tool == EditTab.DETAIL.name &&
                            draft.child.developTarget == target && draft.child.revision == editedRevision &&
                            draft.child.edits == edited
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val draft = last?.draft
                    val child = draft?.child
                    val detail = if (draft == null) "last draft absent" else
                        "version present=${last?.version != null}, parent matches=${draft.anchor.parentId == parentOwner}, " +
                            "tile matches=${draft.anchor.tileId == selected.id}, owner=${child?.editorOwner}, " +
                            "revision=${child?.revision}, tool=${child?.tool}, target=${child?.developTarget}, " +
                            "Sharpen=${child?.edits?.grade?.sharpen}, recipe matches=${child?.edits == edited}, " +
                            "undo=${child?.history?.undo?.size}, redo=${child?.history?.redo?.size}"
                    timeout.addSuppressed(AssertionError("$phase Sharpen checkpoint after one edit. $detail"))
                    throw timeout
                }
                return requireNotNull(last?.draft)
            }

            fun sharpenSlider() = rule.onNodeWithContentDescription("Adjust Sharpen", substring = false)
                .assertIsDisplayed().assertIsEnabled()

            fun mountSharpen(parentOwner: String) {
                choose("collage-sections", "Photos")
                choose("collage-photos", "Photo 2")
                rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()
                editSelectedTile()
                choose("photo-tools", "Detail")
                val controls = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText("Clarity", substring = false) and hasClickAction())
                val sharpen = hasText("Sharpen", substring = false) and hasClickAction()
                rule.onNode(controls).performScrollToNode(sharpen)
                val chip = rule.onNode(sharpen)
                chip.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                chip.assertIsSelected()
                assertEquals(0f, sharpenSlider().fetchSemanticsNode()
                    .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                assertNull("Selecting a control on a clean child must leave the recovery draft absent",
                    CollageChildRecoveryStore.read(storage).draft)
                rule.runOnIdle {
                    assertEquals(parentOwner, session.value.documentId)
                    assertEquals(namedOriginal.project, session.value.savedProject)
                    assertEquals(parent, document.value)
                }
            }

            fun adjustSharpen(phase: String, parentOwner: String): CollageChildRecoveryStore.Draft {
                sharpenSlider().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
                val after = awaitSharpenedChild(phase, parentOwner)
                val child = after.child
                assertEquals(uri.toString(), child.uri)
                assertEquals(identity, child.source)
                assertEquals(selected.edits, child.clean)
                assertEquals("custom", child.activeLook)
                assertEquals(listOf(selected.edits), child.history.undo)
                assertTrue(child.history.redo.isEmpty())
                assertNull(child.saved)
                assertNull(child.savedOriginalUri)
                assertEquals(parent, after.parent.document)
                assertEquals(1, after.parent.session.selectedPhoto)
                assertEquals(namedOriginal.project, after.parent.session.savedProject)
                assertEquals(parentOwner, after.parent.session.documentId)
                assertEquals(after.parent.session.tileRevisions[selected.id] ?: 0L, after.anchor.tileRevision)
                val summary = hasAnyAncestor(hasTestTag("regular-adjustment-summary"))
                rule.onNode(hasText("+0.75", substring = false) and summary).assertIsDisplayed()
                rule.runOnIdle { assertEquals(parent, document.value) }
                return after
            }

            openNamed(originalName, parent)
            val parentOwner = rule.runOnIdle { session.value.documentId }
            mountSharpen(parentOwner)
            val first = adjustSharpen("First", parentOwner)
            val beforeRoot = CollageRootRecoveryStore.read(storage)
            assertEquals(first.anchor.parentVersion, beforeRoot.version)
            assertEquals(first.parent, beforeRoot.draft)
            assertTrue(first.parent.session.history.undo.isEmpty())
            assertTrue(first.parent.session.history.redo.isEmpty())
            cancelMountedTile("Cancel selected-tile Sharpen")
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(beforeRoot, CollageRootRecoveryStore.read(storage))
            rule.runOnIdle { assertEquals(parent, document.value) }
            assertEquals(namedOriginal, CollageStore.loadNamed(storage, originalName))

            mountSharpen(parentOwner)
            val fresh = adjustSharpen("Fresh", parentOwner)
            assertNotEquals(first.child.editorOwner, fresh.child.editorOwner)
            assertEquals(first.copy(child = first.child.copy(editorOwner = fresh.child.editorOwner)), fresh)
            assertEquals(beforeRoot, CollageRootRecoveryStore.read(storage))
            val done = hasText("Done", substring = false) and hasClickAction() and isEnabled() and
                !hasAnyAncestor(isDialog())
            rule.waitUntil(20_000) { rule.onAllNodes(done).fetchSemanticsNodes().size == 1 }
            rule.onNode(done).assertIsDisplayed().performTouchInput { click(center) }
            awaitParent("Apply selected-tile Sharpen")

            val entry = first.parent
            fun assertRoot(expected: CollageDocument, steps: Long,
                undo: List<CollageDocument>, redo: List<CollageDocument>) {
                val expectedSession = entry.session.copy(
                    history = entry.session.history.copy(undo = undo, redo = redo),
                    contentRevision = entry.session.contentRevision + steps,
                    tileRevisions = entry.session.tileRevisions +
                        (selected.id to ((entry.session.tileRevisions[selected.id] ?: 0L) + steps))
                )
                var actual: CollageRootRecoveryStore.Draft? = null
                rule.waitUntil(20_000) {
                    val draft = CollageRootRecoveryStore.read(storage).draft
                    if (draft != null && draft.session.documentId == expectedSession.documentId &&
                        draft.session.contentRevision == expectedSession.contentRevision &&
                        draft.document == expected) actual = draft
                    actual != null
                }
                assertEquals(entry.copy(document = expected, session = expectedSession), actual)
                rule.runOnIdle { assertEquals(expected, document.value) }
            }

            assertRoot(applied, 1L, listOf(parent), emptyList())
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(entry.session.documentId, completed.ownerId)
            assertEquals(selected.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertRoot(parent, 2L, emptyList(), listOf(applied))
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            assertRoot(applied, 3L, listOf(parent), emptyList())

            saveProject("Save project as…", sharpenedName)
            waitText("Collage project saved")
            val namedSharpened = requireNotNull(CollageStore.loadNamed(storage, sharpenedName))
            assertEquals(applied, namedSharpened.content)
            assertEquals(namedOriginal, CollageStore.loadNamed(storage, originalName))
            openNamed(originalName, parent)
            openNamed(sharpenedName, applied)

            val journal = PendingExportJournal(storage.filesDir)
            option("Export image…")
            tap("JPEG · JPG  ▾")
            tap("PNG · Lossless")
            assertArrayEquals(sentinel, output.readBytes())
            tap("Save PNG")
            rule.waitUntil(45_000) {
                output.length() > sentinel.size && journal.read(ExportWorkspace.COLLAGE) == null &&
                    rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle { assertEquals(1, launches) }
            val bounds = BitmapFactory.Options()
            val decoded = requireNotNull(BitmapFactory.decodeFile(output.path, bounds))
            try {
                assertEquals("image/png", bounds.outMimeType)
                assertEquals(photoWidth * 2, decoded.width)
                assertEquals(photoHeight, decoded.height)
                val row = IntArray(decoded.width)
                // A one-pixel neighbor across the 64-level edge shifts the 3x3 mean by 64/3.
                // At .75 Sharpen and zero threshold, the response is (64/3) * .75 * 1.12 = 17.92.
                val darkEdge = Color.rgb(78, 78, 78)
                val lightEdge = Color.rgb(178, 178, 178)
                for (y in listOf(photoHeight / 4, photoHeight / 2, photoHeight * 3 / 4)) {
                    decoded.getPixels(row, 0, row.size, 0, y, row.size, 1)
                    for (x in 0 until photoWidth) {
                        val originalPixel = if (x < edge) dark else light
                        assertEquals("Unedited sibling at ($x, $y)", originalPixel, row[x])
                        val expected = when (x) {
                            edge - 1 -> darkEdge
                            edge -> lightEdge
                            else -> originalPixel
                        }
                        assertEquals("Sharpened tile at ($x, $y)", expected, row[photoWidth + x])
                    }
                }
            } finally {
                decoded.recycle()
            }
            assertEquals(namedSharpened, CollageStore.loadNamed(storage, sharpenedName))
            assertEquals(namedOriginal, CollageStore.loadNamed(storage, originalName))
            assertArrayEquals(original, sourceFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun selectedTileGradingAndVignetteKeepOnlyTheirOwnEditsThroughNamedPng() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-grade-vignette-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            val photoWidth = 800
            val photoHeight = 1600
            val gray = Color.rgb(128, 128, 128)
            val originalFile = File(folder, "original.png")
            val bitmap = Bitmap.createBitmap(photoWidth, photoHeight, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(gray)
                originalFile.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val original = originalFile.readBytes()
            val authority = activity.packageName + ".nativework"
            val uri = FileProvider.getUriForFile(activity, authority, originalFile)
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                ProPixelSize(photoWidth, photoHeight))
            val sibling = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), sourceIdentity = identity)
            assertNotEquals(sibling.id, selected.id)
            val parent = CollageDocument(photos = listOf(sibling, selected),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD))
            val graded = selected.edits.copy(grade = selected.edits.grade.copy(midRed = .5f))
            val edited = graded.copy(grade = graded.grade.copy(vignette = .75f))
            val applied = parent.copy(photos = listOf(sibling, selected.copy(edits = edited)))
            val originalName = "Grade original collage"
            val editedName = "Grade and vignette"
            assertTrue(CollageStore.save(storage, originalName, parent))
            val namedOriginal = requireNotNull(CollageStore.loadNamed(storage, originalName))

            val output = File(folder, "graded.png")
            val sentinel = byteArrayOf(12, 27, 39)
            output.writeBytes(sentinel)
            val destination = FileProvider.getUriForFile(activity, authority, output)
            var launches = 0
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                        assertEquals("image/png", input.type)
                        launches++
                        dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                    }
                }
            }
            val document = mutableStateOf(CollageDocument())
            val session = mutableStateOf(CollageWorkspaceSession())
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalContext provides storage, LocalActivityResultRegistryOwner provides picker
                ) {
                    CollageWorkspaceScreenContent(document.value, { document.value = it }, {}, {},
                        session.value, { session.value = it })
                }
            }

            fun openNamed(name: String, expected: CollageDocument) {
                val saved = requireNotNull(CollageStore.loadNamed(storage, name))
                assertEquals(expected, saved.content)
                val previousOwner = rule.runOnIdle { session.value.documentId }
                option("Open project…")
                waitText(name)
                tap(name)
                dialogAction("Open")
                rule.waitUntil(20_000) {
                    session.value.documentId != previousOwner && session.value.savedProject == saved.project &&
                        document.value == expected
                }
                waitText("Saved collage opened")
                rule.runOnIdle { assertEquals(expected, session.value.savedDocument) }
            }

            openNamed(originalName, parent)
            val parentOwner = rule.runOnIdle { session.value.documentId }
            val midtone = DevelopDockTarget.Slider(EditTab.GRADE, "Midtone red")
            val vignette = DevelopDockTarget.Slider(EditTab.EFFECTS, "Vignette")

            fun selectSlider(target: DevelopDockTarget.Slider, first: String): SemanticsNodeInteraction {
                choose("photo-tools", target.tab.title)
                val controls = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText(first, substring = false) and hasClickAction())
                val item = hasText(target.name, substring = false) and hasClickAction()
                rule.onNode(controls).performScrollToNode(item)
                rule.onNode(item).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                rule.onNode(item).assertIsSelected()
                val slider = rule.onNodeWithContentDescription("Adjust ${target.name}", substring = false)
                rule.waitUntil(20_000) { slider.isDisplayed() }
                slider.assertIsEnabled()
                assertEquals("Untouched ${target.name}", 0f, slider.fetchSemanticsNode()
                    .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                return slider
            }

            fun awaitEditedChild(phase: String, target: DevelopDockTarget.Slider, revision: Long,
                expected: EditDocument, undo: List<EditDocument>): CollageChildRecoveryStore.Draft {
                var last: CollageChildRecoveryStore.Snapshot? = null
                try {
                    rule.waitUntil(20_000) {
                        val snapshot = CollageChildRecoveryStore.read(storage)
                        last = snapshot
                        val draft = snapshot.draft
                        draft != null && snapshot.version != null && draft.anchor.parentId == parentOwner &&
                            draft.anchor.tileId == selected.id && draft.child.tool == target.tab.name &&
                            draft.child.developTarget == target && draft.child.revision == revision &&
                            draft.child.edits == expected && draft.child.history.undo == undo &&
                            draft.child.history.redo.isEmpty()
                    }
                } catch (timeout: ComposeTimeoutException) {
                    val observed = last?.draft
                    val child = observed?.child
                    val detail = if (observed == null) "draft absent" else
                        "version=${last?.version != null}, matching parent/tile=" +
                            "${observed.anchor.parentId == parentOwner}/${observed.anchor.tileId == selected.id}, " +
                            "rev=${child?.revision}, target=${child?.developTarget}, " +
                            "red=${child?.edits?.grade?.midRed}, vignette=${child?.edits?.grade?.vignette}, " +
                            "recipe matches=${child?.edits == expected}, undo=${child?.history?.undo?.size}, " +
                            "redo=${child?.history?.redo?.size}"
                    timeout.addSuppressed(AssertionError("$phase ${target.name} expected revision $revision. $detail"))
                    throw timeout
                }
                return requireNotNull(last?.draft)
            }

            fun editGradeAndVignette(phase: String): CollageChildRecoveryStore.Draft {
                choose("collage-sections", "Photos")
                choose("collage-photos", "Photo 2")
                rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()
                editSelectedTile()
                val redSlider = selectSlider(midtone, "Shadow red")
                assertNull("Selecting Grading on a clean child must not create a draft",
                    CollageChildRecoveryStore.read(storage).draft)
                rule.runOnIdle {
                    assertEquals(parentOwner, session.value.documentId)
                    assertEquals(namedOriginal.project, session.value.savedProject)
                    assertEquals(parent, document.value)
                }
                redSlider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
                val afterRed = awaitEditedChild(phase, midtone, 2L, graded, listOf(selected.edits))

                val vignetteSlider = selectSlider(vignette, "Fade")
                vignetteSlider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
                val afterBoth = awaitEditedChild(phase, vignette, 3L, edited, listOf(selected.edits, graded))
                val child = afterBoth.child
                assertEquals(afterRed.child.editorOwner, child.editorOwner)
                assertEquals(afterRed.anchor, afterBoth.anchor)
                assertEquals(uri.toString(), child.uri)
                assertEquals(identity, child.source)
                assertEquals(selected.edits, child.clean)
                assertNull(child.saved)
                assertNull(child.savedOriginalUri)
                assertEquals(parent, afterBoth.parent.document)
                assertEquals(namedOriginal.project, afterBoth.parent.session.savedProject)
                assertEquals(1, afterBoth.parent.session.selectedPhoto)
                assertEquals(afterBoth.parent.session.tileRevisions[selected.id] ?: 0L, afterBoth.anchor.tileRevision)
                rule.runOnIdle { assertEquals(parent, document.value) }
                return afterBoth
            }

            val first = editGradeAndVignette("Before Cancel")
            val entryRoot = CollageRootRecoveryStore.read(storage)
            assertEquals(first.anchor.parentVersion, entryRoot.version)
            assertEquals(first.parent, entryRoot.draft)
            assertTrue(first.parent.session.history.undo.isEmpty())
            assertTrue(first.parent.session.history.redo.isEmpty())
            cancelMountedTile("Cancel selected-tile Grading and Vignette")
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(entryRoot, CollageRootRecoveryStore.read(storage))
            rule.runOnIdle { assertEquals(parent, document.value) }
            assertEquals(namedOriginal, CollageStore.loadNamed(storage, originalName))

            val fresh = editGradeAndVignette("Before Done")
            assertNotEquals(first.child.editorOwner, fresh.child.editorOwner)
            assertEquals(first.copy(child = first.child.copy(editorOwner = fresh.child.editorOwner)), fresh)
            assertEquals(entryRoot, CollageRootRecoveryStore.read(storage))
            val done = hasText("Done", substring = false) and hasClickAction() and isEnabled() and
                !hasAnyAncestor(isDialog())
            rule.waitUntil(20_000) { rule.onAllNodes(done).fetchSemanticsNodes().size == 1 }
            rule.onNode(done).assertIsDisplayed().performTouchInput { click(center) }
            awaitParent("Apply selected-tile Grading and Vignette")

            fun assertRoot(expected: CollageDocument, steps: Long,
                undo: List<CollageDocument>, redo: List<CollageDocument>) {
                val entry = first.parent
                val expectedSession = entry.session.copy(
                    history = entry.session.history.copy(undo = undo, redo = redo),
                    contentRevision = entry.session.contentRevision + steps,
                    tileRevisions = entry.session.tileRevisions +
                        (selected.id to ((entry.session.tileRevisions[selected.id] ?: 0L) + steps))
                )
                val wanted = entry.copy(document = expected, session = expectedSession)
                var actual: CollageRootRecoveryStore.Draft? = null
                try {
                    rule.waitUntil(20_000) {
                        actual = CollageRootRecoveryStore.read(storage).draft
                        actual == wanted
                    }
                } catch (timeout: ComposeTimeoutException) {
                    timeout.addSuppressed(AssertionError("Root step $steps: owner matches=" +
                        "${actual?.session?.documentId == parentOwner}, revision=${actual?.session?.contentRevision}, " +
                        "selected tile recipe matches=${actual?.document?.photos?.getOrNull(1) == expected.photos[1]}"))
                    throw timeout
                }
                rule.runOnIdle { assertEquals(expected, document.value) }
            }

            assertRoot(applied, 1L, listOf(parent), emptyList())
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(parentOwner, completed.ownerId)
            assertEquals(selected.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            assertRoot(parent, 2L, emptyList(), listOf(applied))
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            assertRoot(applied, 3L, listOf(parent), emptyList())

            saveProject("Save project as…", editedName)
            waitText("Collage project saved")
            val namedEdited = requireNotNull(CollageStore.loadNamed(storage, editedName))
            assertEquals(applied, namedEdited.content)
            openNamed(originalName, parent)
            openNamed(editedName, applied)

            val journal = PendingExportJournal(storage.filesDir)
            option("Export image…")
            tap("JPEG · JPG  ▾")
            tap("PNG · Lossless")
            assertArrayEquals(sentinel, output.readBytes())
            tap("Save PNG")
            rule.waitUntil(45_000) {
                output.length() > sentinel.size && journal.read(ExportWorkspace.COLLAGE) == null &&
                    rule.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnIdle { assertEquals(1, launches) }
            val bounds = BitmapFactory.Options()
            val decoded = requireNotNull(BitmapFactory.decodeFile(output.path, bounds))
            try {
                assertEquals("image/png", bounds.outMimeType)
                assertEquals(photoWidth * 2, decoded.width)
                assertEquals(photoHeight, decoded.height)
                // At gray 128 the midtone weight is one. Midtone red adds .5 * .16 * 255 = 20.4.
                assertEquals("Grading at the undimmed center", Color.rgb(148, 128, 128),
                    decoded.getPixel(photoWidth + photoWidth / 2, photoHeight / 2))
                assertEquals("Unedited sibling center", gray, decoded.getPixel(photoWidth / 2, photoHeight / 2))
                // At (40,80) the cell-local radius is about 1.27147 and the .75 vignette factor is .57983.
                // Quantize the shaded channels after grading, giving (86,74,74).
                assertEquals("Creative vignette on the selected tile", Color.rgb(86, 74, 74),
                    decoded.getPixel(photoWidth + 40, 80))
                assertEquals("Unedited sibling off center", gray, decoded.getPixel(40, 80))
            } finally {
                decoded.recycle()
            }
            assertEquals(namedEdited, CollageStore.loadNamed(storage, editedName))
            assertEquals(namedOriginal, CollageStore.loadNamed(storage, originalName))
            assertArrayEquals(original, originalFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun retiredStickerSlidersCannotOverwriteTheSelectedTileOrFinishAnotherControl() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-sticker-sliders-").toFile()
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
            val image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.rgb(45, 73, 112))
                sourceFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            val original = sourceFile.readBytes()
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", sourceFile)
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                ProPixelSize(64, 48))
            val artwork = requireNotNull(RegularStickerLibrary.load(activity)
                .entry(RegularStickerRef(RegularStickerLibrary.PACK_ID, "1f951")))
            val first = StickerOverlay(UUID.randomUUID(), artwork.ref, artwork.sha256, x = .3f,
                rotation = -15f, opacity = .72f)
            val second = first.copy(id = UUID.randomUUID(), x = .7f, rotation = 12f, opacity = .83f)
            val seeded = EditDocument(grade = Grade(exposure = .25f))
            fun withStickers(edits: EditDocument, target: StickerOverlay) =
                edits.copy(creative = edits.creative.copy(stickers = listOf(target, second)))
            val originalEdit = withStickers(seeded, first)
            val sibling = CollagePhoto(uri.toString(), edits = EditDocument(mirrored = true), sourceIdentity = identity)
            val selected = CollagePhoto(uri.toString(), edits = originalEdit, sourceIdentity = identity)
            assertNotEquals(sibling.id, selected.id)
            val parent = CollageDocument(photos = listOf(sibling, selected),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            val parentName = "Sticker slider parent"
            val photoName = "Independent tile photo"
            assertTrue(CollageStore.save(storage, parentName, parent))
            assertTrue(ProjectStore.save(storage, photoName, uri, sibling.edits))
            val savedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            val savedPhoto = requireNotNull(ProjectStore.loadNamed(storage, photoName))
            val document = mutableStateOf(CollageDocument())
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                    CollageWorkspaceScreen(document.value, { document.value = it }, {})
                }
            }

            fun awaitChild(edits: EditDocument, tab: EditTab): CollageChildRecoveryStore.Draft {
                var matched: CollageChildRecoveryStore.Draft? = null
                rule.waitUntil(20_000) {
                    val draft = CollageChildRecoveryStore.read(storage).draft
                    if (draft != null && draft.child.edits == edits && draft.child.tool == tab.name) matched = draft
                    matched != null
                }
                return requireNotNull(matched).also { draft ->
                    assertEquals(selected.id, draft.anchor.tileId)
                    assertEquals(parent, draft.parent.document)
                    assertEquals(uri.toString(), draft.child.uri)
                    assertEquals(identity, draft.child.source)
                    assertEquals(originalEdit, draft.child.clean)
                    assertNull(draft.child.saved)
                    assertEquals(first.id, draft.child.creative.stickerId)
                    assertTrue(draft.child.history.redo.isEmpty())
                    rule.runOnIdle { assertEquals(parent, document.value) }
                }
            }
            fun slider(label: String) = rule.onNodeWithContentDescription("Adjust $label", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            fun progress(slider: SemanticsNodeInteraction) =
                slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
            fun retainProgress(slider: SemanticsNodeInteraction) =
                requireNotNull(slider.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
            fun chooseStickerControl(label: String) = choose("regular-sticker-layer-actions", label)
            fun assertCustody() {
                assertEquals(savedParent, CollageStore.loadNamed(storage, parentName))
                assertEquals(savedPhoto, ProjectStore.loadNamed(storage, photoName))
                assertArrayEquals(original, sourceFile.readBytes())
            }

            waitText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitText(parentName)
            tap(parentName)
            dialogAction("Open")
            waitText("Saved collage opened")
            editSecondTile()
            choose("photo-tools", "Stickers")
            choose("regular-sticker-layers", "Sticker 1")
            rule.onNodeWithText("Sticker 1", substring = false).assertIsSelected()

            val rotatedSticker = first.copy(rotation = 32f)
            val rotated = withStickers(originalEdit, rotatedSticker)
            val firstRotation = slider("Sticker rotation")
            val previousRevision = retainProgress(firstRotation)
            firstRotation.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(32f)) }
            val beforeSwitch = awaitChild(rotated, EditTab.STICKERS)
            assertEquals(listOf(originalEdit), beforeSwitch.child.history.undo)
            rule.runOnIdle { assertTrue(previousRevision(110f)) }
            assertEquals(32f, progress(slider("Sticker rotation")), 0f)
            assertEquals(beforeSwitch, awaitChild(rotated, EditTab.STICKERS))
            val retiredRotation = retainProgress(slider("Sticker rotation"))
            chooseStickerControl("Opacity")
            val opacity = slider("Sticker opacity")
            assertEquals(first.opacity, progress(opacity), 0f)
            opacity.performTouchInput {
                down(0, center)
                moveTo(0, Offset(width * .3f, center.y), delayMillis = 60)
                moveTo(0, Offset(width * .42f, center.y), delayMillis = 60)
            }
            try {
                val firstMove = progress(opacity)
                assertTrue("The live opacity drag must change the sticker", firstMove < first.opacity)
                rule.runOnIdle { assertTrue(retiredRotation(-110f)) }
                assertEquals("The retired rotation must preserve the opacity draft", firstMove, progress(opacity), 0f)
                opacity.performTouchInput { moveTo(0, Offset(width * .58f, center.y), delayMillis = 60) }
                assertTrue("The current opacity gesture must accept another move", progress(opacity) > firstMove)
                rule.onNode(hasText("Rotate", substring = false) and hasClickAction() and
                    hasAnyAncestor(hasTestTag("regular-sticker-layer-actions")))
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            } finally {
                rule.onRoot().performTouchInput { up(0) }
            }
            assertEquals(32f, progress(slider("Sticker rotation")), 0f)
            val retiredDockSlider = retainProgress(slider("Sticker rotation"))
            chooseStickerControl("Opacity")
            assertEquals("Changing controls cancels the unsettled opacity drag", first.opacity,
                progress(slider("Sticker opacity")), 0f)
            assertEquals(beforeSwitch, awaitChild(rotated, EditTab.STICKERS))

            choose("photo-tools", "Light")
            tap("Contrast")
            slider("Contrast").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
            val contrasted = rotated.copy(grade = rotated.grade.copy(contrast = .25f))
            val beforeRetiredDock = awaitChild(contrasted, EditTab.LIGHT)
            assertEquals(beforeSwitch.child.revision + 1, beforeRetiredDock.child.revision)
            assertEquals(listOf(originalEdit, rotated), beforeRetiredDock.child.history.undo)
            rule.runOnIdle { assertTrue(retiredDockSlider(-135f)) }
            assertEquals(.25f, progress(slider("Contrast")), 0f)
            assertEquals(beforeRetiredDock, awaitChild(contrasted, EditTab.LIGHT))

            choose("photo-tools", "Stickers")
            rule.onNodeWithText("Sticker 1", substring = false).assertIsSelected()
            chooseStickerControl("Opacity")
            slider("Sticker opacity").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.625f)) }
            val edited = withStickers(contrasted, rotatedSticker.copy(opacity = .625f))
            val finalChild = awaitChild(edited, EditTab.STICKERS)
            assertEquals(beforeRetiredDock.anchor, finalChild.anchor)
            assertEquals(beforeRetiredDock.child.editorOwner, finalChild.child.editorOwner)
            assertEquals(beforeRetiredDock.child.revision + 1, finalChild.child.revision)
            assertEquals(listOf(originalEdit, rotated, contrasted), finalChild.child.history.undo)
            assertCustody()

            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            awaitParent("Apply selected Sticker slider edit")
            val applied = parent.copy(photos = listOf(sibling, selected.copy(edits = edited)))
            rule.runOnIdle { assertEquals(applied, document.value) }
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(selected.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            val undo = rule.onNodeWithContentDescription("Undo", substring = false)
            val redo = rule.onNodeWithContentDescription("Redo", substring = false)
            undo.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(parent, document.value) }
            undo.assertIsNotEnabled()
            redo.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(applied, document.value) }
            redo.assertIsNotEnabled()
            assertCustody()
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun keptTileDraftResumesAfterAcknowledgedParentReorderAndAppliesOnlyAtItsNewSlot() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-kept-reorder-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }
            val sourceFile = File(folder, "shared.png")
            fun writeSource(color: Int) {
                val image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(color)
                    sourceFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
            }
            writeSource(Color.rgb(45, 73, 112))
            val original = sourceFile.readBytes()
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".nativework", sourceFile)
            val identity = ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(),
                ProPixelSize(64, 48))
            val tile = CollagePhoto(uri.toString(), sourceIdentity = identity)
            val sibling = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.25f)),
                sourceIdentity = identity)
            val parent = CollageDocument(photos = listOf(tile, sibling),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD))
            val moved = parent.copy(photos = listOf(sibling, tile))
            val edited = tile.edits.copy(grade = Looks.all.single { it.name == "Golden" }.grade)
            val applied = moved.copy(photos = listOf(sibling, tile.copy(edits = edited)))
            val parentName = "Parent before reorder"
            val photoName = "Separate tile photo"
            assertTrue(CollageStore.save(storage, parentName, parent))
            val namedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            val document = mutableStateOf(CollageDocument())
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                    CollageWorkspaceScreen(document.value, { document.value = it }, {})
                }
            }
            fun awaitRoot(expected: CollageDocument): CollageRootRecoveryStore.Snapshot {
                var result: CollageRootRecoveryStore.Snapshot? = null
                rule.waitUntil(20_000) {
                    val read = CollageRootRecoveryStore.read(storage)
                    if (read.draft?.document == expected) result = read
                    result != null
                }
                return requireNotNull(result)
            }

            waitText("Use Options to add photos or open a saved project.")
            option("Open project…")
            waitText(parentName)
            tap(parentName)
            dialogAction("Open")
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            choose("collage-photos", "Photo 1")
            editSelectedTile()
            waitText("Golden")
            tap("Golden")
            val dirty = requireNotNull(childCheckpoint(storage, edited).draft)
            assertEquals(tile.id, dirty.anchor.tileId)
            assertEquals(listOf(tile.edits), dirty.child.history.undo)
            saveProject("Save photo project", photoName)
            waitText("Project saved on your phone")
            val namedChild = requireNotNull(ProjectStore.loadNamed(storage, photoName))
            assertEquals(uri, namedChild.content.image)
            assertEquals(edited, namedChild.content.document)
            rule.waitUntil(20_000) {
                CollageChildRecoveryStore.read(storage).draft?.child?.saved == namedChild.project
            }
            rule.onNodeWithText("Done", substring = false).assertIsDisplayed().assertIsEnabled()
            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            val keep = hasText("Keep tile draft", substring = false) and hasAnyAncestor(isDialog())
            rule.waitUntil(24_000) { rule.onAllNodes(keep and isEnabled()).fetchSemanticsNodes().size == 1 }
            val kept = CollageChildRecoveryStore.read(storage)
            val before = requireNotNull(kept.draft)
            val initialRoot = awaitRoot(parent)
            val initialHistory = requireNotNull(initialRoot.draft).session.history
            val completedBefore = CollageTileRecoveryStore.read(storage)
            assertEquals(before.parent, initialRoot.draft)
            assertEquals(before.anchor.parentVersion, initialRoot.version)
            assertEquals(namedChild.project, before.child.saved)
            assertEquals(edited, before.child.clean)
            rule.onNode(keep).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Tile draft kept. Choose Resume tile editing to continue.")
            awaitParent("Keep the draft before reordering")
            assertEquals(kept, CollageChildRecoveryStore.read(storage))

            choose("collage-tile-actions", "Move right")
            rule.onNodeWithText("Photo 2", substring = false).assertIsDisplayed().assertIsSelected()
            val reordered = awaitRoot(moved)
            val reorderedParent = requireNotNull(reordered.draft)
            assertEquals(before.anchor.parentId, reorderedParent.session.documentId)
            assertEquals(before.parent.session.contentRevision + 1, reorderedParent.session.contentRevision)
            assertEquals(before.parent.session.tileRevisions, reorderedParent.session.tileRevisions)
            assertEquals(initialHistory.undo + parent, reorderedParent.session.history.undo)
            assertTrue(reorderedParent.session.history.redo.isEmpty())
            assertEquals(kept, CollageChildRecoveryStore.read(storage))

            writeSource(Color.rgb(170, 76, 33))
            try {
                option("Resume tile editing…")
                waitText("The tile draft or its source no longer matches the saved parent. Your current collage is unchanged.")
                assertEquals(kept, CollageChildRecoveryStore.read(storage))
                assertEquals(reordered, CollageRootRecoveryStore.read(storage))
                assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
                rule.runOnIdle { assertEquals(moved, document.value) }
                dialogAction("Keep editing")
            } finally { sourceFile.writeBytes(original) }

            option("Resume tile editing…")
            waitText("Tile draft resumed")
            val resumed = CollageChildRecoveryStore.read(storage)
            val rebased = requireNotNull(resumed.draft)
            assertNotEquals(kept.version, resumed.version)
            assertEquals(before.child, rebased.child)
            assertEquals(before.anchor.copy(parentVersion = checkNotNull(reordered.version)), rebased.anchor)
            assertEquals(reorderedParent, rebased.parent)
            assertEquals(reordered, CollageRootRecoveryStore.read(storage))
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            rule.runOnIdle { assertEquals(moved, document.value) }

            tap("Done")
            val appliedRoot = requireNotNull(awaitRoot(applied).draft)
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isEmpty() }
            assertEquals(reorderedParent.session.history.undo + moved, appliedRoot.session.history.undo)
            assertTrue(appliedRoot.session.history.redo.isEmpty())
            assertEquals(before.anchor.parentId, appliedRoot.session.documentId)
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(applied, completed.document)
            assertEquals(tile.id, completed.selectedTileId)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            awaitRoot(moved)
            rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
            awaitRoot(applied)
            assertEquals(namedParent, CollageStore.loadNamed(storage, parentName))
            assertEquals(namedChild, ProjectStore.loadNamed(storage, photoName))
            assertArrayEquals(original, sourceFile.readBytes())
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    @Test fun keptTileDraftRefusesTargetChangesAndRecoversAfterExplicitParentDiscard() {
        val activity = rule.activity
        val providerRoot = File(activity.filesDir, "collage-package-sources-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "collage-kept-conflict-").toFile()
        val mounted = mutableStateOf(true)
        try {
            val files = File(folder, "work").apply { check(mkdir()) }
            val cache = File(folder, "cache").apply { check(mkdir()) }
            val storage = object : ContextWrapper(activity) {
                override fun getDataDir(): File = folder
                override fun getFilesDir(): File = files
                override fun getCacheDir(): File = cache
            }

            fun fixturePhoto(name: String, color: Int): File = File(folder, name).also { file ->
                val image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(color)
                    file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
            }

            val source = fixturePhoto("shared.png", Color.rgb(45, 73, 112))
            val replacement = fixturePhoto("replacement.png", Color.rgb(173, 89, 47))
            val originalBytes = source.readBytes()
            val replacementBytes = replacement.readBytes()
            fun providerUri(file: File) =
                FileProvider.getUriForFile(activity, activity.packageName + ".nativework", file)
            fun proof(bytes: ByteArray) =
                ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), ProPixelSize(64, 48))

            val uri = providerUri(source)
            val replacementUri = providerUri(replacement)
            val origin = proof(originalBytes)
            val tile = CollagePhoto(uri.toString(), EditDocument(mirrored = true), sourceIdentity = origin)
            val sibling = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.25f)),
                sourceIdentity = origin)
            assertNotEquals(tile.id, sibling.id)
            val parent = CollageDocument(photos = listOf(tile, sibling),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                    cornerRadius = 0f, quality = CollageQuality.STANDARD))
            val replaced = parent.copy(photos = listOf(tile.copy(uri = replacementUri.toString(),
                edits = EditDocument(), sourceIdentity = proof(replacementBytes)), sibling))
            val removed = parent.copy(photos = listOf(sibling))
            val other = parent.copy(photos = listOf(sibling.copy(edits = EditDocument(quarterTurns = 1))))
            val edited = tile.edits.copy(grade = Looks.all.single { it.name == "Golden" }.grade)
            val applied = parent.copy(photos = listOf(tile.copy(edits = edited), sibling))
            val parentName = "Parent before conflict"
            val otherName = "Separate collage"
            val photoName = "Separate tile photo"
            assertTrue(CollageStore.save(storage, parentName, parent))
            assertTrue(CollageStore.save(storage, otherName, other))
            val namedParent = requireNotNull(CollageStore.loadNamed(storage, parentName))
            val namedOther = requireNotNull(CollageStore.loadNamed(storage, otherName))
            assertEquals(parentName, namedParent.project.name)
            assertEquals(otherName, namedOther.project.name)
            val document = mutableStateOf(CollageDocument())
            val launches = mutableIntStateOf(0)
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.PickVisualMedia && input is PickVisualMediaRequest)
                        launches.intValue++
                        dispatchResult(code, Activity.RESULT_OK, Intent().setData(replacementUri))
                    }
                }
            }
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalContext provides storage, LocalActivityResultRegistryOwner provides picker
                ) {
                    CollageWorkspaceScreen(document.value, { document.value = it }, {})
                }
            }

            fun selectNamedCollage(name: String) {
                option("Open project…")
                waitText(name)
                tap(name)
                dialogAction("Open")
            }

            waitText("Use Options to add photos or open a saved project.")
            selectNamedCollage(parentName)
            waitText("Saved collage opened")
            choose("collage-sections", "Photos")
            choose("collage-photos", "Photo 1")
            editSelectedTile()
            waitText("Golden")
            saveProject("Save photo project", photoName)
            waitText("Project saved on your phone")
            val namedChild = requireNotNull(ProjectStore.loadNamed(storage, photoName))
            assertEquals(uri, namedChild.content.image)
            assertEquals(tile.edits, namedChild.content.document)
            tap("Golden")
            val dirty = requireNotNull(childCheckpoint(storage, edited).draft)
            assertEquals(tile.id, dirty.anchor.tileId)
            assertEquals(listOf(tile.edits), dirty.child.history.undo)
            assertEquals(namedChild.project, dirty.child.saved)

            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            val keep = hasText("Keep tile draft", substring = false) and hasAnyAncestor(isDialog())
            rule.waitUntil(24_000) { rule.onAllNodes(keep and isEnabled()).fetchSemanticsNodes().size == 1 }
            val parked = CollageChildRecoveryStore.read(storage)
            val kept = requireNotNull(parked.draft)
            val baseRoot = CollageRootRecoveryStore.read(storage)
            val completedBefore = CollageTileRecoveryStore.read(storage)
            assertNull(completedBefore.draft)
            assertEquals(kept.parent, baseRoot.draft)
            assertEquals(kept.anchor.parentVersion, baseRoot.version)
            assertEquals(dirty, kept)
            rule.onNode(keep).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Tile draft kept. Choose Resume tile editing to continue.")
            awaitParent("Keep draft before changing the target")

            fun awaitRoot(expected: CollageDocument, steps: Long): CollageRootRecoveryStore.Snapshot {
                var result: CollageRootRecoveryStore.Snapshot? = null
                rule.waitUntil(20_000) {
                    val read = CollageRootRecoveryStore.read(storage)
                    val draft = read.draft
                    if (draft != null && draft.document == expected && draft.session.documentId == kept.anchor.parentId &&
                        draft.session.contentRevision == kept.parent.session.contentRevision + steps) result = read
                    result != null
                }
                return requireNotNull(result)
            }

            fun assertCustody() {
                assertEquals(namedParent, CollageStore.loadNamed(storage, parentName))
                assertEquals(namedOther, CollageStore.loadNamed(storage, otherName))
                assertEquals(namedChild, ProjectStore.loadNamed(storage, photoName))
                assertArrayEquals(originalBytes, source.readBytes())
                assertArrayEquals(replacementBytes, replacement.readBytes())
            }

            fun assertResumeRefused(expected: CollageDocument, steps: Long) {
                val current = awaitRoot(expected, steps)
                val session = requireNotNull(current.draft).session
                assertEquals(kept.anchor.tileRevision + steps, requireNotNull(session.tileRevisions[tile.id]))
                assertEquals(kept.parent.session.tileRevisions[sibling.id], session.tileRevisions[sibling.id])
                option("Resume tile editing…")
                waitText("The tile draft or its source no longer matches the saved parent. Your current collage is unchanged.")
                assertEquals("Parent after refusal at revision step $steps", current, CollageRootRecoveryStore.read(storage))
                assertEquals("Parked draft after refusal at revision step $steps", parked, CollageChildRecoveryStore.read(storage))
                assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
                rule.runOnIdle {
                    assertEquals(expected, document.value)
                    assertEquals(sibling, document.value.photos.single { it.id == sibling.id })
                }
                rule.onNodeWithTag("photo-tools").assertDoesNotExist()
                assertCustody()
                dialogAction("Keep editing")
                // The tile actions row can still be scrolled to Remove. The next
                // action uses the parent header, so wait for that control instead.
                val parentOptions = rule.onNodeWithTag("workspace-options")
                rule.waitUntil(20_000) {
                    rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && parentOptions.isDisplayed()
                }
                parentOptions.assertIsEnabled()
            }

            choose("collage-tile-actions", "Replace")
            waitText("Replace selected photo?")
            dialogAction("Choose photo")
            assertResumeRefused(replaced, 1L)
            rule.runOnIdle { assertEquals(1, launches.intValue) }

            rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
            assertResumeRefused(parent, 2L)

            choose("collage-tile-actions", "Remove photo")
            assertResumeRefused(removed, 3L)

            // A conflicting same-owner root still blocks Resume. Explicitly
            // discard its unsaved changes when opening the other named collage.
            selectNamedCollage(otherName)
            waitText("Keep your collage edits?")
            dialogAction("Discard")
            rule.waitUntil(20_000) {
                document.value == other && CollageRootRecoveryStore.read(storage).draft == null
            }
            assertEquals(parked, CollageChildRecoveryStore.read(storage))
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            assertCustody()

            option("Resume tile editing…")
            waitText("Tile draft resumed")
            val done = hasText("Done", substring = false) and isEnabled()
            rule.waitUntil(20_000) { rule.onAllNodes(done).fetchSemanticsNodes().size == 1 }
            rule.onNodeWithTag("photo-tools").assertExists()
            val resumed = requireNotNull(childCheckpoint(storage, edited).draft)
            assertEquals(kept.anchor.tileId, resumed.anchor.tileId)
            assertEquals(kept.anchor.parentId, resumed.anchor.parentId)
            assertEquals(kept.child, resumed.child)
            rule.onNodeWithContentDescription("Undo").assertIsDisplayed().assertIsEnabled()
            assertEquals(parent, awaitRoot(parent, 0L).draft?.document)
            assertEquals(completedBefore, CollageTileRecoveryStore.read(storage))
            rule.onNode(done).assertIsDisplayed().performClick()
            val adopted = requireNotNull(awaitRoot(applied, 1L).draft)
            assertEquals(kept.parent.session.history.undo + parent, adopted.session.history.undo)
            assertTrue(adopted.session.history.redo.isEmpty())
            assertEquals(sibling, adopted.document.photos[1])
            val completed = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
            assertEquals(tile.id, completed.selectedTileId)
            assertEquals(applied, completed.document)
            assertNull(CollageChildRecoveryStore.read(storage).draft)
            assertCustody()
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            check(folder.deleteRecursively())
        }
    }

    private fun editSecondTile() {
        choose("collage-sections", "Photos")
        tap("Photo 2")
        editSelectedTile()
    }

    private fun editSelectedTile() {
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

    private fun childCheckpoint(storage: Context, edits: EditDocument): CollageChildRecoveryStore.Snapshot {
        var checkpoint: CollageChildRecoveryStore.Snapshot? = null
        rule.waitUntil(20_000) {
            val current = CollageChildRecoveryStore.read(storage)
            if (current.draft?.child?.edits == edits) checkpoint = current
            checkpoint != null
        }
        return requireNotNull(checkpoint)
    }

    private fun verifyMountedRetirement(storage: Context, folder: File, draft: CollageChildRecoveryStore.Draft) {
        check(folder.mkdir())
        val isolated = object : ContextWrapper(storage) {
            override fun getFilesDir(): File = folder
        }
        val store = CollageChildRecoveryStore
        val anchor = draft.anchor
        val editorOwner = draft.child.editorOwner
        val revision = draft.child.revision + 1
        fun retire(mount: CollageChildRecoveryStore.MountedCheckpoint, confirmed: Long = revision) =
            store.retireMounted(isolated, mount, anchor.parentId, anchor.tileId, anchor.tileRevision, editorOwner, confirmed)

        val emptyMount = CollageChildRecoveryStore.MountedCheckpoint(null)
        assertNull(retire(emptyMount))
        assertNull(store.publishMounted(isolated, emptyMount, null, draft) {})
        assertNull(store.read(isolated).version)

        val creatingMount = CollageChildRecoveryStore.MountedCheckpoint(null)
        val first = requireNotNull(store.publishMounted(isolated, creatingMount, null, draft) {})
        val winner = CollageChildRecoveryStore.MountedCheckpoint(first)
        val competing = CollageChildRecoveryStore.MountedCheckpoint(first)
        val advanced = draft.copy(child = draft.child.copy(tool = EditTab.COLOR.name, revision = revision))
        val latest = requireNotNull(store.publishMounted(isolated, winner, first.version, advanced) {})
        assertNotEquals(first.version, latest.version)
        assertThrows(IOException::class.java) { retire(competing) }
        assertThrows(IOException::class.java) { retire(winner, confirmed = revision - 1) }
        store.undoMountedRetirement(isolated, winner, null)
        assertEquals(latest, store.read(isolated))

        val retirement = requireNotNull(retire(winner))
        assertEquals(latest, retirement.previous)
        assertNull(store.publishMounted(isolated, winner, latest.version, advanced) {})
        assertEquals(CollageChildRecoveryStore.Snapshot(null, retirement.version), store.read(isolated))
        store.undoMountedRetirement(isolated, winner, retirement)
        assertEquals(latest, store.read(isolated))
    }

    private fun tileExitButton(label: String): SemanticsNodeInteraction {
        val title = rule.onNodeWithText("Apply tile changes?", substring = false)
        rule.waitUntil(20_000) { title.isDisplayed() }
        return rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled()
    }

    private fun tileExitAction(label: String) {
        tileExitButton(label).performTouchInput { click(center) }
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText("Apply tile changes?", substring = false).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun cancelMountedTile(operation: String) {
        val cancel = rule.onNode(hasText("Cancel", substring = false) and hasClickAction() and !hasAnyAncestor(isDialog()))
        rule.waitUntil(20_000) {
            cancel.isDisplayed() && rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        cancel.assertIsEnabled().performTouchInput { click(center) }
        awaitParent(operation)
    }

    private fun awaitParent(operation: String) {
        val ready = rule.onNode(hasText("Edit selected", substring = false) and isEnabled() and
            hasAnyAncestor(hasTestTag("collage-tile-actions")))
        val conflict = rule.onNodeWithText("Work preserved", substring = false)
        val child = rule.onAllNodesWithTag("photo-tools")
        val dialogs = rule.onAllNodes(isDialog())
        try {
            rule.waitUntil(20_000) {
                if (conflict.isDisplayed()) {
                    val text = rule.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .joinToString(limit = 6) { it.text }
                    throw AssertionError("$operation raised a preservation dialog. $text")
                }
                ready.isDisplayed() && child.fetchSemanticsNodes().isEmpty() && dialogs.fetchSemanticsNodes().isEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            timeout.addSuppressed(AssertionError("$operation had no ready parent. " +
                "Edit selected visible=${ready.isDisplayed()}, photo-tools=${child.fetchSemanticsNodes().size}, " +
                "dialogs=${dialogs.fetchSemanticsNodes().size}."))
            throw timeout
        }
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
