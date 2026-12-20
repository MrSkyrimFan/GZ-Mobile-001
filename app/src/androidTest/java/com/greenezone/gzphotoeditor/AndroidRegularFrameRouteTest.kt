package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PhotoProjectFiles
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularFrame
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.ui.CollageChildRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageRootRecoveryStore
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.DevelopDockTarget
import com.greenezone.gzphotoeditor.ui.EditTab
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularFrameRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun regularFrameWidthIsEditableAcrossNativeUndoAndNamedColdReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidPng()
        val custom = RegularFrame(width = .08f)
        val name = "Editable frame fixture"
        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("regular-frame", original)
            lateinit var savedState: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(uri)
                val plain = editor.awaitRegular { it.uri == uri }
                assertNull(plain.document.creative.frame)
                selectFrames()
                tap("+ Add frame")
                val added = editor.awaitRegular { it.ownerId == plain.ownerId &&
                    it.document.creative.frame == RegularFrame() }
                assertEquals(plain.document, added.history.undo.last())
                setWidth(8f)
                val edited = editor.awaitRegular { it.ownerId == plain.ownerId &&
                    it.document.creative.frame == custom }
                assertEquals(added.document, edited.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == plain.ownerId && it.document == added.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == plain.ownerId && it.document == edited.document }
                editor.saveProject(name)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(edited.document, project.content.document)
                savedState = editor.awaitRegular {
                    it.ownerId == plain.ownerId && it.uri == uri && it.savedRef == project.project &&
                        it.document == edited.document && it.clean == edited.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val current = editor.awaitRegular {
                    it.ownerId == savedState.ownerId && it.uri == uri && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                editor.openProject(name)
                val reopened = editor.awaitRegular {
                    it.ownerId != current.ownerId && it.uri == uri && it.savedRef == savedState.savedRef &&
                        it.document == savedState.document && it.clean == savedState.clean
                }
                selectFrames()
                compose.onNodeWithTag("regular-frame-controls")
                    .performScrollToNode(hasText("Remove frame", substring = false))
                tap("Remove frame")
                val removed = editor.awaitRegular { it.ownerId == reopened.ownerId && it.document.creative.frame == null }
                assertEquals(reopened.document, removed.history.undo.last())
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun ordinaryVerticalUprightRetainsCropPrivacyAndOriginalAcrossNamedReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 201
        val height = 125
        val background = Color.rgb(112, 131, 152)
        val upper = Color.rgb(226, 63, 145)
        val lower = Color.rgb(43, 206, 104)
        val middle = Color.rgb(58, 175, 230)
        val pixels = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            when {
                x in 47..53 && y in 4..11 -> upper
                x in 137..143 && y in 103..106 -> lower
                x in 97..103 && y in 59..65 -> middle
                else -> background
            }
        }
        val original = ByteArrayOutputStream().also { bytes ->
            val source = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                source.recycle()
            }
        }.toByteArray()
        val sentinel = byteArrayOf(28, 92, 51)
        val name = "Upright photo fixture"

        fun selectTool(label: String) {
            compose.onNodeWithTag("photo-tools").performScrollToNode(hasText(label, substring = false))
            tap(label)
        }

        fun awaitEnabled(match: SemanticsMatcher) {
            compose.waitUntil(15_000) {
                val nodes = compose.onAllNodes(match).fetchSemanticsNodes()
                nodes.size == 1 && !nodes.single().config.contains(SemanticsProperties.Disabled) &&
                    compose.onNode(match).isDisplayed()
            }
        }

        fun tapCropControl(label: String) {
            val match = hasText(label, substring = false) and hasClickAction()
            awaitEnabled(match)
            compose.onNode(match).assertIsDisplayed().assertIsEnabled().performClick()
        }

        fun setAdjustment(label: String, value: Float) {
            val match = hasContentDescription("Adjust $label", substring = false) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
            awaitEnabled(match)
            compose.onNode(match).assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(value)) }
        }

        fun awaitCropPreview() {
            compose.waitUntil(15_000) { compose.onNodeWithTag("crop-frame").isDisplayed() }
        }

        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("upright-source", original)
            val output = fixture.png("upright-output", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(uri)
                val opened = editor.awaitRegular { it.uri == uri }
                assertNull(opened.precision)

                selectTool("Blur & cover")
                val addBar = hasText("+ Black bar", substring = false)
                compose.onNodeWithTag("privacy-edits").performScrollToNode(addBar)
                tap("+ Black bar")
                editor.awaitRegular { it.document.privacy.singleOrNull()?.kind == PrivacyKind.BLACK_BAR }
                val privacyControls = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText("Width", substring = false))
                compose.onNode(privacyControls).performScrollToNode(hasText("Position Y", substring = false))
                tap("Position Y")
                setAdjustment("Position Y", .18f)
                val authored = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.privacy.singleOrNull()?.centerY == .18f
                }
                val bar = authored.document.privacy.single()
                assertEquals(.5f, bar.centerX, 0f)
                assertEquals(.45f, bar.width, 0f)
                assertEquals(.16f, bar.height, 0f)

                selectTool("Crop")
                awaitCropPreview()
                val ratios = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText(CropRatio.ORIGINAL.label, substring = false))
                compose.waitUntil(15_000) { compose.onAllNodes(ratios).fetchSemanticsNodes().size == 1 }
                compose.onNode(ratios).performSemanticsAction(SemanticsActions.ScrollToIndex) { scroll ->
                    assertTrue(scroll(CropRatio.FREE.ordinal))
                }
                tapCropControl(CropRatio.FREE.label)
                val free = editor.awaitRegular { it.document.crop == CropRatio.FREE }
                awaitCropPreview()
                awaitEnabled(hasText(CropRatio.FREE.label, substring = false) and hasClickAction())
                val crop = compose.onNodeWithTag("crop-frame")
                val size = crop.fetchSemanticsNode().size
                val inset = 16f * target.resources.displayMetrics.density
                val fittedWidth = minOf((size.width - 2 * inset) / width, (size.height - 2 * inset) / height) * width
                crop.performTouchInput {
                    down(center)
                    moveTo(center + Offset(fittedWidth * .05f, 0f))
                    up()
                }
                val cropped = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.cropFrame != free.document.cropFrame &&
                        (it.document.cropFrame?.left ?: 0f) > .10f
                }
                assertEquals(bar.copy(authoringGeometry = PhotoGeometry.from(authored.document)),
                    cropped.document.privacy.single())

                val uprightChip = hasText("Vertical Upright", substring = false)
                compose.onNodeWithTag("crop-transforms").performScrollToNode(uprightChip)
                tapCropControl("Vertical Upright")
                setAdjustment("Vertical Upright", 100f)
                val corrected = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.verticalUpright == 1f
                }
                assertEquals(cropped.document.copy(verticalUpright = 1f), corrected.document)
            val authoredUpright = PhotoGeometry.from(corrected.document)
            val uprightAnchorOnly = corrected.document.copy(
                verticalUpright = 0f,
                privacy = corrected.document.privacy.map { it.copy(authoringGeometry = authoredUpright) }
            )
            assertEquals(uprightAnchorOnly, EditDocumentCodec.decode(EditDocumentCodec.encode(uprightAnchorOnly)))
                assertEquals(cropped.history.undo + cropped.document, corrected.history.undo)
                assertTrue(corrected.history.redo.isEmpty())
                // The crop overlay is present only for the matching edited preview, never for Before.
                awaitCropPreview()
                tap("Before")
                compose.onNodeWithTag("crop-frame").assertDoesNotExist()
                tap("Edited")
                awaitCropPreview()

                editor.undo()
                val undone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == cropped.document &&
                        it.history.redo.lastOrNull() == corrected.document
                }
                assertEquals(cropped.history.undo, undone.history.undo)
                editor.redo()
                editor.awaitRegular { it.document == corrected.document && it.history == corrected.history }
                editor.saveProject(name)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(corrected.document, project.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == uri && it.savedRef == project.project &&
                        it.document == corrected.document && it.clean == corrected.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val current = editor.awaitRegular { it.uri == uri && it.savedRef == saved.savedRef }
                editor.openProject(name)
                val reopened = editor.awaitRegular {
                    it.ownerId != current.ownerId && it.uri == uri && it.savedRef == saved.savedRef &&
                        it.document == saved.document && it.clean == saved.document
                }
                val frame = requireNotNull(reopened.document.cropFrame)
                val left = (frame.left * width).roundToInt()
                val top = (frame.top * height).roundToInt()
                val croppedWidth = (frame.right * width).roundToInt() - left
                val croppedHeight = (frame.bottom * height).roundToInt() - top
                assertTrue("Crop must move off center", left > width - left - croppedWidth)
                assertTrue("All fixed sample points must remain inside the crop",
                    left <= 32 && top <= 11 && left + croppedWidth > 148 && top + croppedHeight > 112)

                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                val complete = "Saved $croppedWidth × $croppedHeight • Original unchanged"
                compose.waitUntil(45_000) { compose.onNodeWithText(complete, substring = false).isDisplayed() }
                val bytes = fixture.read(output)
                val options = BitmapFactory.Options()
                val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                try {
                    assertEquals("image/png", options.outMimeType)
                    assertEquals(croppedWidth, png.width)
                    assertEquals(croppedHeight, png.height)
                    fun sample(x: Int, y: Int) = png.getPixel(x - left, y - top)
                    // Independent inverse landmarks at +100: (59,17) <- (50,7.12), (148,112) <- (140,103.67).
                    assertEquals("Upper landmark, which crop-first or no warp misses", upper, sample(59, 17))
                    assertEquals("Lower landmark", lower, sample(148, 112))
                    assertEquals("Fixed center", middle, sample(100, 62))
                    assertEquals("Uncovered edge", 0, Color.alpha(sample(32, 11)))
                    assertEquals("Warped point stays covered by its authored black bar", Color.BLACK, sample(100, 34))
                    assertEquals("Point outside the warped bar stays visible", background, sample(100, 16))
                } finally {
                    png.recycle()
                }
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun ordinaryHorizontalUprightCombinesWithVerticalAndUndoesOnlyTheLastAxis() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 153
        val height = 203
        val background = Color.rgb(57, 83, 109)
        val orange = Color.rgb(235, 109, 43)
        val violet = Color.rgb(95, 46, 194)
        val mint = Color.rgb(43, 217, 165)
        val gold = Color.rgb(246, 205, 53)
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            when {
                x in 12..16 && y in 153..158 -> orange
                x in 122..127 && y in 45..49 -> violet
                x in 73..79 && y in 98..104 -> mint
                x in 7..12 && y in 4..10 -> gold
                else -> background
            }
        }
        val original = ByteArrayOutputStream().also { bytes ->
            val image = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            } finally {
                image.recycle()
            }
        }.toByteArray()
        val sentinel = byteArrayOf(49, 16, 81)

        fun awaitCropPreview() {
            compose.waitUntil(15_000) { compose.onNodeWithTag("crop-frame").isDisplayed() }
        }

        fun awaitEnabled(match: SemanticsMatcher) {
            compose.waitUntil(15_000) {
                val nodes = compose.onAllNodes(match).fetchSemanticsNodes()
                nodes.size == 1 && !nodes.single().config.contains(SemanticsProperties.Disabled) &&
                    compose.onNode(match).isDisplayed()
            }
        }

        fun clickReady(label: String) {
            val action = hasText(label, substring = false) and hasClickAction()
            awaitEnabled(action)
            compose.onNode(action).assertIsDisplayed().assertIsEnabled().performClick()
        }

        fun setUpright(axis: String) {
            val label = "$axis Upright"
            compose.onNodeWithTag("crop-transforms").performScrollToNode(hasText(label, substring = false))
            clickReady(label)
            val slider = hasContentDescription("Adjust $label", substring = false) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
            awaitEnabled(slider)
            compose.onNode(slider).assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(100f)) }
        }

        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("horizontal-upright-source", original)
            val horizontalOutput = fixture.png("horizontal-upright-output", sentinel)
            val combinedOutput = fixture.png("combined-upright-output", sentinel)
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(uri)
                val opened = editor.awaitRegular { it.uri == uri }
                assertNull(opened.precision)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Crop", substring = false))
                clickReady("Crop")
                awaitCropPreview()
                val cropRatios = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText(CropRatio.ORIGINAL.label, substring = false))
                compose.waitUntil(15_000) { compose.onAllNodes(cropRatios).fetchSemanticsNodes().size == 1 }
                compose.onNode(cropRatios).performSemanticsAction(SemanticsActions.ScrollToIndex) { scroll ->
                    assertTrue(scroll(CropRatio.FREE.ordinal))
                }
                clickReady(CropRatio.FREE.label)
                val free = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.crop == CropRatio.FREE }
                awaitCropPreview()
                awaitEnabled(hasText(CropRatio.FREE.label, substring = false) and hasClickAction())
                val crop = compose.onNodeWithTag("crop-frame")
                val size = crop.fetchSemanticsNode().size
                val inset = 16f * target.resources.displayMetrics.density
                val scale = minOf((size.width - 2 * inset) / width, (size.height - 2 * inset) / height)
                crop.performTouchInput {
                    down(center)
                    moveTo(center + Offset(0f, scale * height * .045f))
                    up()
                }
                val cropped = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.history.undo.lastOrNull() == free.document &&
                        (it.document.cropFrame?.top ?: 0f) > .10f
                }
                val frame = requireNotNull(cropped.document.cropFrame)
                val left = (frame.left * width).roundToInt()
                val top = (frame.top * height).roundToInt()
                val croppedWidth = (frame.right * width).roundToInt() - left
                val croppedHeight = (frame.bottom * height).roundToInt() - top
                assertTrue("Crop must move down off center", top > height - top - croppedHeight)
                assertTrue("Fixed witnesses must stay inside the crop",
                    left <= 13 && top <= 36 && left + croppedWidth > 134 && top + croppedHeight > 146)

                fun exportAndRead(destination: Uri, check: (Bitmap) -> Unit) {
                    editor.sendOrdinaryPng(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                    val saved = "Saved $croppedWidth × $croppedHeight • Original unchanged"
                    compose.waitUntil(45_000) {
                        compose.onNodeWithText(saved, substring = false).isDisplayed() &&
                            fixture.read(destination).size > sentinel.size
                    }
                    val bytes = fixture.read(destination)
                    val options = BitmapFactory.Options()
                    val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                    try {
                        assertEquals("image/png", options.outMimeType)
                        assertEquals(croppedWidth, image.width)
                        assertEquals(croppedHeight, image.height)
                        check(image)
                    } finally {
                        image.recycle()
                    }
                }

                setUpright("Horizontal")
                val horizontal = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.horizontalUpright == 1f &&
                        it.history.undo == cropped.history.undo + cropped.document
                }
                assertEquals(cropped.document.copy(horizontalUpright = 1f), horizontal.document)
                awaitCropPreview()
                exportAndRead(horizontalOutput) { image ->
                    fun sample(x: Int, y: Int) = image.getPixel(x - left, y - top)
                    // Independent output-to-source witnesses at +100 horizontal.
                    assertEquals("Left landmark (13.35, 155.21)", orange, sample(24, 146))
                    assertEquals("Right landmark (124.76, 47.20)", violet, sample(134, 37))
                    assertEquals("Fixed center", mint, sample(76, 101))
                    assertEquals("Uncovered left edge", 0, Color.alpha(sample(13, 103)))
                    assertEquals("Second axis has not been applied", background, sample(30, 36))
                }

                setUpright("Vertical")
                val combined = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.verticalUpright == 1f &&
                        it.history.undo == horizontal.history.undo + horizontal.document
                }
                assertEquals(horizontal.document.copy(verticalUpright = 1f), combined.document)
                awaitCropPreview()
                exportAndRead(combinedOutput) { image ->
                    // The two-axis preimage is (9.29, 6.74); the individual axes both miss the gold patch.
                    assertEquals("Both corrections contribute", gold, image.getPixel(30 - left, 36 - top))
                    assertEquals("Fixed center with both axes", mint, image.getPixel(76 - left, 101 - top))
                }

                editor.undo()
                val undone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == horizontal.document &&
                        it.history.redo.singleOrNull() == combined.document
                }
                assertEquals(horizontal.history.undo, undone.history.undo)
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun ordinaryEdgeLighteningSurvivesNamedReopenAndExportsInSourceCoordinates() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 201
        val height = 125
        val sourceAlpha = 128
        val original = solidPng(width, height, Color.argb(sourceAlpha, 112, 112, 112))
        val sentinel = byteArrayOf(38, 17, 65)
        val name = "Edge lightening test"

        fun enabledNode(match: SemanticsMatcher): SemanticsNodeInteraction {
            compose.waitUntil(15_000) {
                val nodes = compose.onAllNodes(match).fetchSemanticsNodes()
                nodes.size == 1 && !nodes.single().config.contains(SemanticsProperties.Disabled) &&
                    compose.onNode(match).isDisplayed()
            }
            return compose.onNode(match).assertIsDisplayed().assertIsEnabled()
        }

        fun selectTool(label: String) {
            val chip = hasText(label, substring = false) and hasClickAction()
            compose.waitUntil(15_000) { compose.onNodeWithTag("photo-tools").isDisplayed() }
            compose.onNodeWithTag("photo-tools").performScrollToNode(chip)
            enabledNode(chip).performClick()
        }

        fun selectEffect(label: String): SemanticsNodeInteraction {
            val effects = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                hasAnyDescendant(hasText("Fade", substring = false) or hasText("Vignette", substring = false) or
                    hasText("Grain", substring = false) or hasText("Edge lightening", substring = false))
            compose.waitUntil(15_000) { compose.onAllNodes(effects).fetchSemanticsNodes().size == 1 }
            val chip = hasText(label, substring = false) and hasClickAction()
            compose.onNode(effects).performScrollToNode(chip)
            enabledNode(chip).performClick()
            return enabledNode(hasContentDescription("Adjust $label", substring = false) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        }

        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("edge-lightening-source", original)
            val output = fixture.png("edge-lightening-export", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(uri)
                val opened = editor.awaitRegular { it.uri == uri }
                assertNull(opened.precision)
                assertEquals(0f, opened.document.edgeLightening, 0f)

                selectTool("Crop")
                val crop = compose.onNodeWithTag("crop-frame")
                compose.waitUntil(15_000) { crop.isDisplayed() }
                val ratios = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText(CropRatio.ORIGINAL.label, substring = false))
                compose.waitUntil(15_000) { compose.onAllNodes(ratios).fetchSemanticsNodes().size == 1 }
                compose.onNode(ratios).performSemanticsAction(SemanticsActions.ScrollToIndex) { scroll ->
                    assertTrue(scroll(CropRatio.FREE.ordinal))
                }
                val freeform = hasText(CropRatio.FREE.label, substring = false) and hasClickAction()
                enabledNode(freeform).performClick()
                val free = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.crop == CropRatio.FREE }
                compose.waitUntil(15_000) { crop.isDisplayed() }
                enabledNode(freeform)
                val size = crop.fetchSemanticsNode().size
                val inset = 16f * target.resources.displayMetrics.density
                val fittedWidth = minOf((size.width - 2 * inset) / width, (size.height - 2 * inset) / height) * width
                crop.performTouchInput {
                    down(center)
                    moveTo(center + Offset(fittedWidth * .05f, 0f))
                    up()
                }
                val cropped = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.history.undo.lastOrNull() == free.document &&
                        (it.document.cropFrame?.left ?: 0f) > .10f
                }

                selectTool("Effects")
                val vignette = selectEffect("Vignette")
                assertEquals("Creative Vignette still opens at neutral", 0f,
                    vignette.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                selectEffect("Edge lightening").performSemanticsAction(SemanticsActions.SetProgress) { set ->
                    assertTrue(set(1f))
                }
                val expected = cropped.document.copy(edgeLightening = 1f)
                val corrected = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == expected
                }
                assertEquals(cropped.history.undo + cropped.document, corrected.history.undo)
                assertTrue(corrected.history.redo.isEmpty())

                editor.undo()
                val undone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == cropped.document &&
                        it.history.redo.lastOrNull() == expected
                }
                assertEquals(cropped.history.undo, undone.history.undo)
                editor.redo()
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == expected && it.history == corrected.history
                }

                editor.saveProject(name, scrollToCommand = true)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(expected, project.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == uri && it.savedRef == project.project &&
                        it.document == expected && it.clean == expected
                }
            }
            fixture.withEditor(compose) { editor ->
                val current = editor.awaitRegular { it.uri == uri && it.savedRef == saved.savedRef }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != current.ownerId && it.uri == uri && it.savedRef == saved.savedRef &&
                        it.document == saved.document && it.clean == saved.document
                }
                val frame = requireNotNull(reopened.document.cropFrame)
                val left = (frame.left * width).roundToInt()
                val top = (frame.top * height).roundToInt()
                val croppedWidth = (frame.right * width).roundToInt() - left
                val croppedHeight = (frame.bottom * height).roundToInt() - top
                assertTrue("Crop must move off center", left > width - left - croppedWidth)
                assertTrue("Sample points must remain inside the crop",
                    left <= 32 && top <= 11 && left + croppedWidth > 148 && top + croppedHeight > 112)

                enabledNode(hasTestTag("workspace-options"))
                editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                val complete = "Saved $croppedWidth × $croppedHeight • Original unchanged"
                compose.waitUntil(45_000) { compose.onNodeWithText(complete, substring = false).isDisplayed() }
                val bytes = fixture.read(output)
                val options = BitmapFactory.Options()
                val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                try {
                    assertEquals("image/png", options.outMimeType)
                    assertEquals(croppedWidth, png.width)
                    assertEquals(croppedHeight, png.height)
                    fun assertSample(x: Int, y: Int, expected: Int) {
                        val pixel = png.getPixel(x - left, y - top)
                        val channels = listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                        assertTrue("Source ($x, $y) expected RGB $expected ±1, got $channels",
                            channels.all { it in (expected - 1)..(expected + 1) })
                        assertEquals("Source ($x, $y) alpha", sourceAlpha, Color.alpha(pixel))
                    }
                    // These targets use the original 201 × 125 coordinate system.
                    assertSample(32, 11, 131)
                    assertSample(100, 62, 112)
                    assertSample(148, 112, 126)
                } finally {
                    png.recycle()
                }
            }
            assertArrayEquals(original, fixture.read(uri))

            data class NamedBytes(
                val ref: NamedProjectRef,
                val index: ByteArray,
                val cutover: ByteArray,
                val payload: ByteArray,
                val generation: String
            )

            val sidecars = listOf(".bak", ".new", ".save-pending", ".save-previous",
                ".save-pending.bak", ".save-pending.new", ".save-previous.bak", ".save-previous.new")
            fun assertAbsent(file: File) {
                assertTrue("Expected raw absence of " + file.path,
                    Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            }

            fun rawFile(file: File): ByteArray {
                sidecars.forEach { assertAbsent(File(file.path + it)) }
                assertTrue("Expected settled raw file " + file.path,
                    Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                return file.readBytes()
            }

            fun rawNamed(storage: Context, projectName: String, onlyRow: Boolean = false): NamedBytes =
                synchronized(ProjectStore) {
                    val indexFile = PhotoProjectFiles.indexFile(storage)
                    val index = rawFile(indexFile)
                    val cutover = rawFile(File(indexFile.parentFile, "cutover"))
                    assertArrayEquals("gzphotoeditor.projects.v2\n".toByteArray(), cutover)
                    val parsed = JSONObject(index.toString(Charsets.UTF_8))
                    assertEquals(1, parsed.getInt("version"))
                    val rows = parsed.getJSONArray("rows")
                    if (onlyRow) assertEquals(1, rows.length())
                    val row = (0 until rows.length()).map(rows::getJSONObject)
                        .single { it.getString("name") == projectName }
                    val generation = row.getString("generation")
                    assertTrue(row.getBoolean("readable"))
                    val payload = rawFile(PhotoProjectFiles.payloadFile(storage, generation))
                    assertEquals(row.getLong("byteCount"), payload.size.toLong())
                    val version = NamedProjectIdentity.version(payload)
                    assertEquals(row.getString("version"), version)
                    val reference = requireNotNull(NamedProjectIdentity.existingReference(
                        storage, ProjectKind.PHOTO, projectName, version
                    ))
                    assertEquals(row.getString("id"), reference.id)
                    NamedBytes(reference, index, cutover, payload, generation)
                }

            fun assertNamed(expected: NamedBytes, actual: NamedBytes) {
                assertEquals(expected.ref, actual.ref)
                assertEquals(expected.generation, actual.generation)
                assertArrayEquals(expected.index, actual.index)
                assertArrayEquals(expected.cutover, actual.cutover)
                assertArrayEquals(expected.payload, actual.payload)
            }

            val inheritedNamed = rawNamed(fixture.storage, name)
            assertEquals(saved.savedRef, inheritedNamed.ref)
            val inheritedDelivery = fixture.read(output)
            val continuation = RegularDngWorkspace(target)
            val privateRoot = requireNotNull(continuation.storage.filesDir.parentFile)
            val dataDirectory = File(privateRoot, "data")
            val journal = File(continuation.storage.filesDir, "pending-exports/PHOTO.json")
            val continuationName = "Noise reduction edge fixture"

            fun assertJournalCleared() {
                assertAbsent(journal)
                sidecars.forEach { assertAbsent(File(journal.path + it)) }
            }

            fun assertInheritedCustody() {
                assertNamed(inheritedNamed, rawNamed(fixture.storage, name))
                assertArrayEquals(original, fixture.read(uri))
                assertArrayEquals(inheritedDelivery, fixture.read(output))
            }

            data class OwnedMount(val view: ComposeView, val recomposer: Recomposer, val lifetime: Job)

            var drainedMounts = 0
            fun withOwnedEditor(
                stage: ((String) -> Unit)? = null,
                test: (RegularDngEditor, () -> Unit) -> Unit
            ) {
                val pickers = RegularDngPickers()
                val attachedFrame = CountDownLatch(1)
                val ownedFrame = AtomicBoolean(false)
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    var mount: OwnedMount? = null
                    var allocatedLifetime: Job? = null
                    var firstFailure: Throwable? = null
                    try {
                        scenario.onActivity { host ->
                            val storage = object : ContextWrapper(host) {
                                override fun getDataDir() = dataDirectory
                                override fun getFilesDir() = continuation.storage.filesDir
                                override fun getCacheDir() = continuation.storage.cacheDir
                                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                                    continuation.storage.getSharedPreferences(name, mode)
                            }
                            val view = ComposeView(host)
                            val lifetime = Job().also { allocatedLifetime = it }
                            val recomposer = view.createLifecycleAwareWindowRecomposer(
                                coroutineContext = lifetime, lifecycle = host.lifecycle
                            )
                            val owned = OwnedMount(view, recomposer, lifetime)
                            mount = owned
                            view.setParentCompositionContext(recomposer)
                            view.setContent {
                                LaunchedEffect(owned) {
                                    val effectJob = currentCoroutineContext()[Job]
                                    val underLifetime = lifetime.children.any { parent ->
                                        parent.children.any { it === effectJob }
                                    }
                                    withFrameNanos {
                                        ownedFrame.set(underLifetime && view.isAttachedToWindow &&
                                            Looper.myLooper() == Looper.getMainLooper())
                                        attachedFrame.countDown()
                                    }
                                }
                                CompositionLocalProvider(
                                    LocalContext provides storage,
                                    LocalActivityResultRegistryOwner provides pickers
                                ) {
                                    MaterialTheme(colorScheme = darkColorScheme()) {
                                        PhotoEditorScreen(
                                            recoverStandaloneRegular = true, onNativeExportStage = stage
                                        )
                                    }
                                }
                            }
                            host.setContentView(view)
                        }
                        assertTrue("Private Regular mount did not draw an owned Android frame",
                            attachedFrame.await(15, TimeUnit.SECONDS) && ownedFrame.get())
                        val active = checkNotNull(mount)
                        test(RegularDngEditor(compose, pickers, continuation.store)) {
                            scenario.onActivity {
                                check(mount === active && active.view.isAttachedToWindow) {
                                    "The owned Regular mount is no longer attached"
                                }
                                Snapshot.sendApplyNotifications()
                            }
                            runBlocking { withTimeout(15_000L) { active.recomposer.awaitIdle() } }
                        }
                    } catch (failure: Throwable) {
                        firstFailure = failure
                        throw failure
                    } finally {
                        try {
                            val owned = mount
                            if (owned == null) {
                                allocatedLifetime?.cancel()
                            } else {
                                try {
                                    scenario.onActivity {
                                        try {
                                            (owned.view.parent as? ViewGroup)?.removeView(owned.view)
                                            owned.view.disposeComposition()
                                        } finally {
                                            owned.recomposer.cancel()
                                            owned.lifetime.cancel()
                                        }
                                    }
                                } finally {
                                    owned.recomposer.cancel()
                                    owned.lifetime.cancel()
                                }
                                runBlocking {
                                    withTimeout(15_000L) {
                                        owned.recomposer.currentState.first { it == Recomposer.State.ShutDown }
                                        owned.lifetime.join()
                                    }
                                }
                                drainedMounts++
                            }
                        } catch (failure: Throwable) {
                            val primary = firstFailure
                            if (primary == null) throw failure
                            if (primary !== failure) primary.addSuppressed(failure)
                        }
                    }
                }
            }

            try {
                check(dataDirectory.mkdir())
                assertJournalCleared()
                val edgePixels = IntArray(width * height) { i ->
                    val x = i % width
                    val y = i / width
                    when {
                        x in 80..83 && y in 48..55 -> Color.argb(if (y < 52) 255 else 128, 50, 50, 50)
                        x in 84..87 && y in 48..55 -> Color.TRANSPARENT
                        x in 97..103 && y in 59..65 -> Color.rgb(58, 175, 230)
                        else -> Color.rgb(112, 131, 152)
                    }
                }
                val edgeOriginal = ByteArrayOutputStream().also { bytes ->
                    val image = Bitmap.createBitmap(edgePixels, width, height, Bitmap.Config.ARGB_8888)
                    try {
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                    } finally {
                        image.recycle()
                    }
                }.toByteArray()
                val edgeUri = continuation.png("denoise-edge-source", edgeOriginal)
                val edgeSentinel = byteArrayOf(71, 29, 8)
                val edgeOutput = continuation.png("denoise-edge-export", edgeSentinel)
                assertEquals(4, setOf(uri, output, edgeUri, edgeOutput).size)
                assertArrayEquals(edgeOriginal, continuation.read(edgeUri))
                val expected = EditDocument(grade = Grade(denoise = 1f))
                lateinit var namedEdge: NamedBytes
                lateinit var savedEdge: NativeRegularState
                withOwnedEditor { editor, awaitOwnedIdle ->
                    editor.openOrdinary(edgeUri)
                    val opened = editor.awaitRegular { it.uri == edgeUri && it.precision == null }
                    assertEquals(EditDocument(), opened.document)
                    selectTool("Detail")
                    val reduction = hasText("Noise reduction", substring = false) and hasClickAction()
                    val controls = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                        hasAnyDescendant(hasText("Clarity", substring = false) or
                            hasText("Texture", substring = false) or hasText("Sharpen", substring = false) or reduction)
                    compose.waitUntil(15_000) { compose.onAllNodes(controls).fetchSemanticsNodes().size == 1 }
                    compose.onNode(controls).performScrollToNode(reduction)
                    enabledNode(reduction).performClick()
                    val adjustment = hasContentDescription("Adjust Noise reduction", substring = false) and
                        SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
                    val slider = enabledNode(adjustment)
                    val range = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                    assertEquals(0f, range.current, 0f)
                    assertEquals(1f, range.range.endInclusive, 0f)
                    slider.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                    awaitOwnedIdle()
                    val maximum = enabledNode(adjustment).fetchSemanticsNode()
                        .config[SemanticsProperties.ProgressBarRangeInfo]
                    assertEquals(1f, maximum.current, 0f)
                    assertEquals(1f, maximum.range.endInclusive, 0f)
                    enabledNode(hasText("+1.00", substring = false) and hasAnyAncestor(
                        hasTestTag("regular-adjustment-summary") and
                            hasAnyDescendant(hasText("Noise reduction", substring = false))))
                    val edited = editor.awaitRegular {
                        it.ownerId == opened.ownerId && it.uri == edgeUri && it.document == expected
                    }
                    assertEquals(opened.history.undo + opened.document, edited.history.undo)
                    assertTrue(edited.history.redo.isEmpty())
                    assertEquals(opened.sourceId, edited.sourceId)
                    editor.saveProject(continuationName, scrollToCommand = true)
                    namedEdge = rawNamed(continuation.storage, continuationName, onlyRow = true)
                    val decoded = requireNotNull(ProjectStore.decodeRecord(
                        continuationName, namedEdge.payload.toString(Charsets.UTF_8), null
                    ))
                    assertEquals(edgeUri, decoded.image)
                    assertEquals(expected, decoded.document)
                    assertInheritedCustody()
                    assertArrayEquals(edgeOriginal, continuation.read(edgeUri))
                    assertArrayEquals(edgeSentinel, continuation.read(edgeOutput))
                    savedEdge = editor.awaitRegular {
                        it.ownerId == edited.ownerId && it.savedRef == namedEdge.ref &&
                            it.uri == edgeUri && it.document == expected && it.clean == expected
                    }
                }

                assertEquals(1, drainedMounts)
                val settledNamed = rawNamed(continuation.storage, continuationName, onlyRow = true)
                assertNamed(namedEdge, settledNamed)
                assertJournalCleared()

                val stages = AtomicReference<List<String>>(emptyList())
                val claim = AtomicReference<Result<JSONObject>?>(null)
                withOwnedEditor(stage = { event ->
                    if (event == "Destination claimed") {
                        claim.set(runCatching { JSONObject(rawFile(journal).toString(Charsets.UTF_8)) })
                    }
                    stages.updateAndGet { it + event }
                }) { editor, awaitOwnedIdle ->
                    assertNamed(namedEdge, rawNamed(continuation.storage, continuationName, onlyRow = true))
                    assertJournalCleared()
                    val restored = editor.awaitRegular {
                        it.ownerId == savedEdge.ownerId && it.savedRef == namedEdge.ref &&
                            it.uri == edgeUri && it.document == expected && it.clean == expected
                    }
                    editor.openProject(continuationName, restoredPhoto = true)
                    val openAction = compose.onNodeWithText("Open project", substring = false)
                    val restoredNotice = compose.onNodeWithText("Project restored", substring = false)
                    compose.waitUntil(15_000) { !openAction.isDisplayed() && restoredNotice.isDisplayed() }
                    assertNamed(namedEdge, rawNamed(continuation.storage, continuationName, onlyRow = true))
                    assertInheritedCustody()
                    assertArrayEquals(edgeOriginal, continuation.read(edgeUri))
                    val reopened = editor.awaitRegular {
                        it.ownerId != restored.ownerId && it.savedRef == namedEdge.ref &&
                            it.uri == edgeUri && it.precision == null && it.document == expected && it.clean == expected
                    }
                    awaitOwnedIdle()
                    enabledNode(hasTestTag("workspace-options"))
                    val success = compose.onNodeWithText("Saved $width × $height • Original unchanged", substring = false)
                    assertFalse("The new mount already showed an export completion", success.isDisplayed())
                    lateinit var picking: JSONObject
                    editor.sendOrdinaryPng(edgeOutput) {
                        assertTrue(stages.get().isEmpty())
                        assertArrayEquals(edgeSentinel, continuation.read(edgeOutput))
                        picking = JSONObject(rawFile(journal).toString(Charsets.UTF_8))
                        assertEquals("PHOTO", picking.getString("workspace"))
                        assertEquals("PICKING", picking.getString("phase"))
                        assertEquals("image/png", picking.getString("mime"))
                        assertEquals(reopened.ownerId, picking.getString("nativeOwnerId"))
                        assertFalse(picking.has("destination"))
                        val recipe = requireNotNull(PendingImageRecipe.decode(picking.getString("recipe")))
                        assertEquals(SocialPreset.ORIGINAL, recipe.settings.preset)
                        val photo = JSONObject(recipe.payload)
                        assertEquals(edgeUri.toString(), photo.getString("source"))
                        assertEquals(expected, EditDocumentCodec.decode(photo.getString("edits")))
                    }
                    compose.waitUntil(45_000) { success.isDisplayed() }
                    assertEquals(listOf("Destination claimed", "Completion acknowledged"), stages.get())
                    val claimed = requireNotNull(claim.get()).getOrThrow()
                    assertEquals(picking.getString("id"), claimed.getString("id"))
                    assertEquals("PHOTO", claimed.getString("workspace"))
                    assertEquals("PREPARING", claimed.getString("phase"))
                    assertEquals(reopened.ownerId, claimed.getString("nativeOwnerId"))
                    assertEquals(picking.getString("recipe"), claimed.getString("recipe"))
                    assertEquals(edgeOutput.toString(), claimed.getString("destination"))
                    assertJournalCleared()
                    val delivered = continuation.read(edgeOutput)
                    assertFalse("Export left the destination sentinel intact", delivered.contentEquals(edgeSentinel))
                    assertNamed(namedEdge, rawNamed(continuation.storage, continuationName, onlyRow = true))
                    assertInheritedCustody()
                    assertArrayEquals(edgeOriginal, continuation.read(edgeUri))
                    val info = BitmapFactory.Options()
                    val png = requireNotNull(BitmapFactory.decodeByteArray(delivered, 0, delivered.size, info))
                    try {
                        assertEquals("image/png", info.outMimeType)
                        assertEquals(width, png.width)
                        assertEquals(height, png.height)
                        // Both gray neighborhoods retain 50 after alpha-zero neighbors are excluded.
                        assertEquals(Color.rgb(50, 50, 50), png.getPixel(81, 49))
                        assertEquals(Color.rgb(50, 50, 50), png.getPixel(83, 49))
                        for (x in listOf(81, 83)) {
                            val sample = png.getPixel(x, 54)
                            assertEquals(128, Color.alpha(sample))
                            assertTrue(listOf(Color.red(sample), Color.green(sample), Color.blue(sample))
                                .all { it in 49..51 })
                        }
                        assertEquals(0, Color.alpha(png.getPixel(84, 49)))
                        assertEquals(0, Color.alpha(png.getPixel(84, 54)))
                        // Independently calculated straight-edge blends and a flat interior control.
                        assertEquals(Color.rgb(103, 138, 165), png.getPixel(96, 62))
                        assertEquals(Color.rgb(67, 168, 217), png.getPixel(97, 62))
                        assertEquals(Color.rgb(58, 175, 230), png.getPixel(100, 62))
                    } finally {
                        png.recycle()
                    }
                }

                assertEquals(2, drainedMounts)
                assertJournalCleared()
                assertNamed(namedEdge, rawNamed(continuation.storage, continuationName, onlyRow = true))
                assertInheritedCustody()
                assertArrayEquals(edgeOriginal, continuation.read(edgeUri))
                continuation.removeOwned(edgeOutput)
                continuation.removeOwned(edgeUri)
                continuation.close()
                assertAbsent(privateRoot)
            } catch (failure: Throwable) {
                Log.w("GzRegularDenoise", "Retaining unresolved continuation state in $privateRoot", failure)
                throw failure
            }
        }
    }

    @Test fun selectedDuplicateCollageTileKeepsItsOwnFrameAcrossParentUndoAndColdReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val original = solidPng()
        val name = "Independent tile frame fixture"
        val childName = "Independent framed photo"
        val sentinel = byteArrayOf(11, 29, 47)
        val frame = RegularFrame(width = .09f)
        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("collage-frame", original)
            val destination = fixture.png("collage-frame-export", sentinel)
            val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
            val source = ProMaskSourceRef(digest, original.size.toLong(), ProPixelSize(240, 160))
            val first = CollagePhoto(uri.toString(), EditDocument(grade = Grade(exposure = -.15f)),
                sourceIdentity = source)
            val second = CollagePhoto(uri.toString(), sourceIdentity = source)
            val unframed = CollageDocument(listOf(first, second), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, gap = 0f, margin = 0f,
                cornerRadius = 0f, quality = CollageQuality.STANDARD
            ))
            val framed = unframed.copy(photos = listOf(first, second.copy(
                edits = second.edits.copy(creative = second.edits.creative.copy(frame = frame))
            )))
            assertTrue(CollageStore.save(fixture.storage, name, unframed))
            mountCollage(fixture) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == unframed }
                editSecondTile()
                selectFrames()
                tap("+ Add frame")
                val width = compose.onNodeWithContentDescription("Adjust Frame width", substring = false)
                val reset = compose.onNodeWithText("Reset", substring = false)
                setWidth(8f)
                val earlierWidth = requireNotNull(width.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
                val earlierReset = requireNotNull(reset.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.onNodeWithTag("regular-frame-controls")
                    .performScrollToNode(hasText("Remove frame", substring = false))
                val earlierRemove = requireNotNull(compose.onNodeWithText("Remove frame", substring = false)
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                setWidth(9f)
                compose.runOnIdle {
                    earlierWidth(12f)
                    earlierReset()
                    earlierRemove()
                }
                width.assertIsDisplayed()
                compose.onNodeWithText("+9.00%", substring = false).assertIsDisplayed()
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                compose.onNodeWithText("+8.00%", substring = false).assertIsDisplayed()
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                compose.onNodeWithText("+9.00%", substring = false).assertIsDisplayed()
                reset.assertIsEnabled().performClick()
                val defaultWidth = String.format(java.util.Locale.US, "%+.2f%%", RegularFrame().width * 100f)
                compose.onNodeWithText(defaultWidth, substring = false).assertIsDisplayed()
                setWidth(9f)

                val retiredWidth = requireNotNull(width.fetchSemanticsNode().config[SemanticsActions.SetProgress].action)
                val retiredReset = requireNotNull(compose.onNodeWithText("Reset", substring = false)
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.onNodeWithTag("regular-frame-controls")
                    .performScrollToNode(hasText("Inset", substring = false))
                tap("Inset")
                compose.runOnIdle {
                    retiredWidth(12f)
                    retiredReset()
                }
                compose.onNodeWithContentDescription("Adjust Frame inset", substring = false).assertIsDisplayed()
                compose.onNodeWithText("+0.00%", substring = false).assertIsDisplayed()
                compose.onNodeWithTag("regular-frame-controls")
                    .performScrollToNode(hasText("Width", substring = false))
                tap("Width")
                compose.onNodeWithText("+9.00%", substring = false).assertIsDisplayed()

                compose.onNodeWithTag("regular-frame-controls")
                    .performScrollToNode(hasText("Remove frame", substring = false))
                val retiredRemove = requireNotNull(compose.onNodeWithText("Remove frame", substring = false)
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Light", substring = false))
                tap("Light")
                selectFrames()
                compose.runOnIdle { retiredRemove() }
                width.assertIsDisplayed()
                compose.onNodeWithText("+9.00%", substring = false).assertIsDisplayed()
                assertEquals(unframed, observed.get())
                chooseCommand("Save photo project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(childName)
                dialogAction("Save")
                compose.waitUntil(15_000) {
                    ProjectStore.loadNamed(fixture.storage, childName)?.content?.document == framed.photos[1].edits &&
                        compose.onAllNodesWithText("Project saved on your phone", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                }
                val child = requireNotNull(ProjectStore.loadNamed(fixture.storage, childName))
                assertEquals(uri, child.content.image)
                assertEquals(framed.photos[1].edits, child.content.document)
                assertEquals(unframed, observed.get())
                assertEquals(unframed, CollageStore.loadNamed(fixture.storage, name)?.content)
                tap("Done")
                compose.waitUntil(15_000) { observed.get() == framed }

                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == unframed }
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == framed }
                chooseCommand("Save project")
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, name)?.content == framed }
            }
            mountCollage(fixture, destination) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == framed }
                chooseCommand("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                assertArrayEquals(sentinel, fixture.read(destination))
                tap("Save PNG")
                compose.waitUntil(45_000) {
                    compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                        fixture.read(destination).size > sentinel.size
                }
                val bytes = fixture.read(destination)
                val options = BitmapFactory.Options()
                val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                try {
                    assertEquals("image/png", options.outMimeType)
                    val y = png.height / 2
                    val sibling = png.getPixel(png.width / 4, y)
                    assertNotEquals(Color.WHITE, sibling)
                    assertEquals(sibling, png.getPixel(png.width / 50, y))
                    assertEquals(sibling, png.getPixel(png.width / 2 - png.width / 50, y))
                    assertEquals(Color.WHITE, png.getPixel(png.width / 2 + png.width / 50, y))
                    assertEquals(Color.rgb(30, 59, 85), png.getPixel(3 * png.width / 4, y))
                } finally {
                    png.recycle()
                }
                assertEquals(framed.photos[1].edits, ProjectStore.loadNamed(fixture.storage, childName)?.content?.document)
                editSecondTile()
                selectFrames()
                compose.onNodeWithContentDescription("Adjust Frame width", substring = false).assertIsDisplayed()
                compose.onNodeWithText("+9.00%", substring = false).assertIsDisplayed()
                assertEquals(framed, observed.get())
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun selectedDuplicateCollageTileKeepsEdgeLighteningThroughCropUndoAndPng() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceWidth = 64
        val sourceHeight = 128
        val gray = Color.rgb(112, 112, 112)
        val original = solidPng(sourceWidth, sourceHeight, gray)
        val sentinel = byteArrayOf(53, 29, 41)
        val name = "Tile edge lightening"
        RegularDngWorkspace(target).use { fixture ->
            val uri = fixture.png("collage-edge-original", original)
            val destination = fixture.png("collage-edge-output", sentinel)
            val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
            val proof = ProMaskSourceRef(digest, original.size.toLong(), ProPixelSize(sourceWidth, sourceHeight))
            val first = CollagePhoto(uri.toString(), sourceIdentity = proof)
            val second = CollagePhoto(uri.toString(), sourceIdentity = proof)
            assertNotEquals(first.id, second.id)
            val initial = CollageDocument(listOf(first, second), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.SQUARE,
                gap = 0f, margin = 0f, cornerRadius = 0f, quality = CollageQuality.STANDARD
            ))
            val cropped = second.edits.copy(crop = CropRatio.FREE, cropFrame = CropFrame(.08f, .08f, .92f, .92f))
            val corrected = cropped.copy(edgeLightening = 1f)
            val expected = initial.copy(photos = listOf(first, second.copy(edits = corrected)))
            assertTrue(CollageStore.save(fixture.storage, name, initial))
            val named = requireNotNull(CollageStore.loadNamed(fixture.storage, name))

            fun checkpoint(edits: EditDocument): CollageChildRecoveryStore.Draft {
                var matched: CollageChildRecoveryStore.Draft? = null
                compose.waitUntil(20_000) {
                    val draft = CollageChildRecoveryStore.read(fixture.storage).draft
                    if (draft != null && draft.anchor.tileId == second.id && draft.child.edits == edits) matched = draft
                    matched != null
                }
                return requireNotNull(matched)
            }

            mountCollage(fixture, destination) { observed ->
                openCollage(name)
                compose.waitUntil(15_000) { observed.get() == initial }
                editSecondTile()

                fun selectTool(label: String) {
                    compose.onNodeWithTag("photo-tools").performScrollToNode(hasText(label, substring = false))
                    tap(label)
                }

                selectTool("Crop")
                compose.waitUntil(15_000) { compose.onNodeWithTag("crop-frame").isDisplayed() }
                val ratios = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText(CropRatio.ORIGINAL.label, substring = false))
                compose.waitUntil(15_000) { compose.onAllNodes(ratios).fetchSemanticsNodes().size == 1 }
                compose.onNode(ratios).performSemanticsAction(SemanticsActions.ScrollToIndex) { scroll ->
                    assertTrue(scroll(CropRatio.FREE.ordinal))
                }
                val freeform = hasText(CropRatio.FREE.label, substring = false) and hasClickAction() and isEnabled()
                compose.waitUntil(15_000) { compose.onNode(freeform).isDisplayed() }
                compose.onNode(freeform).assertIsDisplayed().assertIsEnabled().performClick()
                val cropCheckpoint = checkpoint(cropped)
                assertEquals(listOf(second.edits), cropCheckpoint.child.history.undo)
                assertEquals(initial, observed.get())

                selectTool("Effects")
                val effects = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    hasAnyDescendant(hasText("Fade", substring = false) or hasText("Vignette", substring = false) or
                        hasText("Grain", substring = false) or hasText("Edge lightening", substring = false))
                val edgeChip = hasText("Edge lightening", substring = false) and hasClickAction()
                compose.waitUntil(15_000) { compose.onAllNodes(effects).fetchSemanticsNodes().size == 1 }
                compose.onNode(effects).performScrollToNode(edgeChip)
                compose.onNode(edgeChip).assertIsDisplayed().assertIsEnabled().performClick()
                val slider = hasContentDescription("Adjust Edge lightening", substring = false) and
                    SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and isEnabled()
                compose.waitUntil(15_000) { compose.onNode(slider).isDisplayed() }
                compose.onNode(slider).assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set ->
                    assertTrue(set(1f))
                }
                val edgeCheckpoint = checkpoint(corrected)
                assertEquals(cropCheckpoint.child.editorOwner, edgeCheckpoint.child.editorOwner)
                assertEquals(cropCheckpoint.child.revision + 1, edgeCheckpoint.child.revision)
                assertEquals(listOf(second.edits, cropped), edgeCheckpoint.child.history.undo)
                assertTrue(edgeCheckpoint.child.history.redo.isEmpty())
                assertEquals(DevelopDockTarget.Slider(EditTab.EFFECTS, "Edge lightening"),
                    edgeCheckpoint.child.developTarget)

                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                val undone = checkpoint(cropped)
                assertEquals(cropCheckpoint.child.history.undo, undone.child.history.undo)
                assertEquals(listOf(corrected), undone.child.history.redo)
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                assertEquals(edgeCheckpoint.child.history, checkpoint(corrected).child.history)
                assertEquals(initial, observed.get())
                assertEquals(named, CollageStore.loadNamed(fixture.storage, name))

                tap("Done")
                compose.waitUntil(20_000) { observed.get() == expected }
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == initial }
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsNotEnabled()
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == expected }

                chooseCommand("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                assertArrayEquals(sentinel, fixture.read(destination))
                tap("Save PNG")
                compose.waitUntil(45_000) {
                    compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                        fixture.read(destination).size > sentinel.size
                }
                val bytes = fixture.read(destination)
                val options = BitmapFactory.Options()
                val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                try {
                    assertEquals("image/png", options.outMimeType)
                    assertEquals(CollageQuality.STANDARD.maxEdge, png.width)
                    assertEquals(png.width, png.height)
                    val cellWidth = png.width / 2
                    // Freeform rounds to [5, 59) × [10, 118). Both tile content aspects match their cells.
                    fun checkSource(x: Int, y: Int, selectedGray: Int) {
                        val untouched = png.getPixel(((x + .5) * cellWidth / sourceWidth).toInt(),
                            ((y + .5) * png.height / sourceHeight).toInt())
                        val selected = png.getPixel(cellWidth + ((x - 5 + .5) * cellWidth / 54).toInt(),
                            ((y - 10 + .5) * png.height / 108).toInt())
                        assertEquals("Photo 1 source ($x, $y)", gray, untouched)
                        val channels = listOf(Color.red(selected), Color.green(selected), Color.blue(selected))
                        assertTrue("Photo 2 source ($x, $y) expected RGB $selectedGray ±1, got $channels",
                            channels.all { it in (selectedGray - 1)..(selectedGray + 1) })
                        assertEquals("Photo 2 source ($x, $y) alpha", 255, Color.alpha(selected))
                    }
                    // Independent linear-sRGB gain at the original pixel centers. Crop-first edges would be 144 and 141.
                    checkSource(7, 14, 132)
                    checkSource(32, 64, 112)
                    checkSource(55, 112, 130)
                } finally {
                    png.recycle()
                }
                assertEquals(expected, observed.get())
                assertEquals(named, CollageStore.loadNamed(fixture.storage, name))
            }
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    @Test fun regularFrameMovesBehindShapeAndKeepsInsetAcrossNamedReopenAndPng() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val source = solidPng()
        val legacy = orderedFrameFixture()
        val sentinel = byteArrayOf(7, 23, 67)
        val baselineName = "Legacy frame overlap"
        val orderedName = "Ordered frame overlap"
        RegularDngWorkspace(target).use { fixture ->
            val original = fixture.png("frame-order-original", source)
            val baselinePng = fixture.png("legacy-frame", sentinel)
            val behindPng = fixture.png("behind-frame", sentinel)
            val frontPng = fixture.png("front-frame", sentinel)
            assertTrue(ProjectStore.save(fixture.storage, baselineName, original, legacy))
            val baseline = requireNotNull(ProjectStore.loadNamed(fixture.storage, baselineName))
            val baselineBytes = EditDocumentCodec.encode(baseline.content.document)
            lateinit var saved: NativeRegularState

            fixture.withEditor(compose) { editor ->
                editor.openProject(baselineName, restoredPhoto = true)
                val opened = editor.awaitRegular {
                    it.uri == original && it.savedRef == baseline.project && it.document == legacy
                }
                assertNull(opened.document.creative.frameShapeOrder)
                exportOrderedRegularFrame(editor, fixture, baselinePng, sentinel, Color.RED, movedInset = false)

                selectFrames()
                selectFrameOrder("Behind Rectangle 1", selected = "Bring frame to front")
                val behind = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.shapeInFrontOfFrame != null
                }
                val frameId = requireNotNull(behind.document.creative.frame?.id)
                val shapeId = requireNotNull(behind.document.creative.shapes.single().id)
                assertEquals(shapeId, behind.document.creative.shapeInFrontOfFrame)
                assertNotEquals(frameId, shapeId)
                assertEquals(legacy.creative.frame, behind.document.creative.frame?.copy(id = null))
                assertEquals(legacy.creative.shapes.single(), behind.document.creative.shapes.single().copy(id = null))
                assertEquals(opened.history.undo + legacy, behind.history.undo)

                setOrderedFrameInset()
                val changed = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document.creative.frame?.inset == .15f
                }
                val expected = behind.document.copy(creative = behind.document.creative.withFrame(
                    requireNotNull(behind.document.creative.frame).copy(inset = .15f)))
                assertEquals(expected, changed.document)
                assertEquals(behind.history.undo + behind.document, changed.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == behind.document }
                editor.undo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == legacy }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == behind.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }

                editor.openMountedPhotoOption("Save project as…")
                val saveDialog = hasAnyAncestor(isDialog())
                compose.onNode(hasSetTextAction() and saveDialog).assertIsDisplayed().performTextReplacement(orderedName)
                dialogAction("Save")
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Project saved on your phone", substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, orderedName))
                assertEquals(orderedName, named.project.name)
                assertNull("Ordinary Frame Save creates a plain named record", named.content.linkedWork)
                assertEquals(expected, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                assertEquals(expected, saved.clean)
            }

            fixture.withEditor(compose) { editor ->
                val undo = hasContentDescription("Undo", substring = false)
                compose.waitUntil(15_000) { compose.onAllNodes(undo and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(undo).assertIsDisplayed().assertIsEnabled()
                val restored = editor.awaitRegular { it.uri == original && it.savedRef == saved.savedRef }
                assertEquals(saved.document, restored.document)
                assertEquals("Working recovery keeps exact history", saved.history, restored.history)
                editor.openProject(orderedName, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != restored.ownerId && it.uri == original && it.savedRef == saved.savedRef
                }
                assertEquals(saved.document, reopened.document)
                assertEquals("Explicit plain named Open starts fresh working history", EditHistory(), reopened.history)
                compose.onNode(undo).assertIsDisplayed().assertIsNotEnabled()
                exportOrderedRegularFrame(editor, fixture, behindPng, sentinel, Color.GREEN, movedInset = true)
                selectFrames()
                selectFrameOrder("Bring frame to front", selected = "Behind Rectangle 1")
                val front = editor.awaitRegular {
                    it.ownerId == reopened.ownerId && it.document.creative == reopened.document.creative.bringFrameToFront()
                }
                assertEquals(reopened.document.copy(creative = reopened.document.creative.bringFrameToFront()), front.document)
                assertEquals(reopened.history.undo + reopened.document, front.history.undo)
                exportOrderedRegularFrame(editor, fixture, frontPng, sentinel, Color.RED, movedInset = true)
            }
            assertEquals(baseline, ProjectStore.loadNamed(fixture.storage, baselineName))
            assertEquals(baselineBytes, EditDocumentCodec.encode(requireNotNull(
                ProjectStore.loadNamed(fixture.storage, baselineName)).content.document))
            assertArrayEquals(source, fixture.read(original))
        }
    }

    @Test fun selectedCollageFrameOrderAndInsetKeepFitFillBorderAndSiblingThroughNamedPng() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val source = solidPng()
        val legacy = orderedFrameFixture()
        val sentinel = byteArrayOf(7, 23, 67)
        val baselineName = "Legacy tile frame"
        val orderedName = "Ordered tile frame"
        RegularDngWorkspace(target).use { fixture ->
            val original = fixture.png("tile-frame-order-original", source)
            val fitPng = fixture.png("fit-frame-order", sentinel)
            val fillPng = fixture.png("fill-frame-order", sentinel)
            val identity = ProMaskSourceRef(MessageDigest.getInstance("SHA-256").digest(source).toHexString(),
                source.size.toLong(), ProPixelSize(240, 160))
            val first = CollagePhoto(original.toString(), legacy, sourceIdentity = identity)
            val second = CollagePhoto(original.toString(), legacy, sourceIdentity = identity)
            assertNotEquals(first.id, second.id)
            val baseline = CollageDocument(listOf(first, second), CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.SQUARE,
                gap = 0f, margin = 0f, cornerRadius = 0f, border = .015f,
                cellMode = CollageCellMode.FIT, quality = CollageQuality.STANDARD))
            assertTrue(CollageStore.save(fixture.storage, baselineName, baseline))
            val untouched = requireNotNull(CollageStore.loadNamed(fixture.storage, baselineName))
            lateinit var ordered: CollageDocument

            mountCollage(fixture) { observed ->
                openCollage(baselineName)
                compose.waitUntil(15_000) { observed.get() == baseline }
                editSecondTile()
                selectFrames()
                assertNull("Selecting Frames leaves the clean child without a draft",
                    CollageChildRecoveryStore.read(fixture.storage).draft)
                selectFrameOrder("Behind Rectangle 1", selected = "Bring frame to front")
                val behind = awaitOrderedTile(fixture, second.id, "Frame sent behind the Shape") {
                    it.creative.shapeInFrontOfFrame != null && it.creative.frame?.inset == .05f
                }
                val frameId = requireNotNull(behind.child.edits.creative.frame?.id)
                val shapeId = requireNotNull(behind.child.edits.creative.shapes.single().id)
                assertEquals(shapeId, behind.child.edits.creative.shapeInFrontOfFrame)
                assertEquals(listOf(legacy), behind.child.history.undo)

                setOrderedFrameInset()
                val expected = behind.child.edits.copy(creative = behind.child.edits.creative.withFrame(
                    requireNotNull(behind.child.edits.creative.frame).copy(inset = .15f)))
                val edited = awaitOrderedTile(fixture, second.id, "Frame inset acknowledged") { it == expected }
                assertEquals(frameId, edited.child.edits.creative.frame?.id)
                assertEquals(shapeId, edited.child.edits.creative.shapes.single().id)
                assertEquals(behind.child.editorOwner, edited.child.editorOwner)
                assertEquals(listOf(legacy, behind.child.edits), edited.child.history.undo)
                assertEquals(baseline, observed.get())

                val done = hasText("Done", substring = false) and hasClickAction() and isEnabled() and
                    !hasAnyAncestor(isDialog())
                compose.onNode(done).assertIsDisplayed().performTouchInput { click(center) }
                ordered = baseline.copy(photos = listOf(first, second.copy(edits = expected)))
                compose.waitUntil(15_000) {
                    val root = CollageRootRecoveryStore.read(fixture.storage).draft
                    observed.get() == ordered && root != null && root.document == ordered &&
                        root.session.documentId == behind.anchor.parentId &&
                        root.session.history.undo == listOf(baseline) && root.session.history.redo.isEmpty()
                }
                assertNull(CollageChildRecoveryStore.read(fixture.storage).draft)
                compose.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == baseline }
                compose.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
                compose.waitUntil(15_000) { observed.get() == ordered }

                chooseCommand("Save project as…")
                val saveDialog = hasAnyAncestor(isDialog())
                compose.onNode(hasSetTextAction() and saveDialog).assertIsDisplayed().performTextReplacement(orderedName)
                dialogAction("Save")
                compose.waitUntil(15_000) { CollageStore.loadNamed(fixture.storage, orderedName)?.content == ordered }
                assertEquals(orderedName, CollageStore.loadNamed(fixture.storage, orderedName)?.project?.name)
            }
            val named = requireNotNull(CollageStore.loadNamed(fixture.storage, orderedName))
            mountCollage(fixture, fitPng) { observed ->
                openCollage(orderedName)
                compose.waitUntil(15_000) { observed.get() == ordered }
                exportOrderedCollageFrame(fixture, fitPng, sentinel, CollageCellMode.FIT)
            }
            mountCollage(fixture, fillPng) { observed ->
                openCollage(orderedName)
                compose.waitUntil(15_000) { observed.get() == ordered }
                val strip = hasTestTag("collage-sections")
                val style = hasText("Style", substring = false) and hasAnyAncestor(strip)
                compose.onNode(strip).performScrollToNode(style)
                compose.onNode(style).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithText("Fit whole photos", substring = false).assertIsSelected()
                tap("Fill tiles")
                compose.onNodeWithText("Fill tiles", substring = false).assertIsSelected()
                compose.waitUntil(15_000) {
                    observed.get() == ordered.copy(layout = ordered.layout.copy(cellMode = CollageCellMode.FILL))
                }
                exportOrderedCollageFrame(fixture, fillPng, sentinel, CollageCellMode.FILL)
            }
            assertEquals(named, CollageStore.loadNamed(fixture.storage, orderedName))
            assertEquals(untouched, CollageStore.loadNamed(fixture.storage, baselineName))
            assertArrayEquals(source, fixture.read(original))
        }
    }

    private fun orderedFrameFixture() = EditDocument(
        crop = CropRatio.FREE, cropFrame = CropFrame(.1f, .25f, .6f, .75f),
        creative = CreativeDocument(
            shapes = listOf(ShapeOverlay(x = .3f, width = .56f, height = .5f, color = Color.GREEN, filled = true)),
            frame = RegularFrame(color = Color.RED, width = .1f, inset = .05f)
        )
    )

    private fun selectFrameOrder(label: String, selected: String) {
        val controls = hasTestTag("regular-frame-controls")
        val trigger = hasTestTag("regular-frame-order") and hasAnyAncestor(controls)
        val row = compose.onNode(controls).assertIsDisplayed()
        row.performScrollToNode(trigger)
        val target = compose.onNode(trigger).assertIsDisplayed().assertIsEnabled()
        val node = target.fetchSemanticsNode()
        val rowBounds = row.fetchSemanticsNode().boundsInRoot
        val visible = node.boundsInRoot.intersect(rowBounds)
        val reachable = node.touchBoundsInRoot.intersect(visible)
        val minimum = (48f * InstrumentationRegistry.getInstrumentation().targetContext
            .resources.displayMetrics.density).roundToInt().toFloat()
        assertTrue("Frame order needs 48 dp of visible touch area, found $reachable in $rowBounds",
            reachable.width >= minimum && reachable.height >= minimum)
        assertEquals("Frame order left edge must be fully visible", node.positionInRoot.x, visible.left, .5f)
        assertEquals("Frame order top edge must be fully visible", node.positionInRoot.y, visible.top, .5f)
        assertEquals("Frame order visible width", node.size.width.toFloat(), visible.width, .5f)
        assertEquals("Frame order visible height", node.size.height.toFloat(), visible.height, .5f)
        assertTrue("Frame order center must be reachable by touch", reachable.contains(visible.center))
        target.performTouchInput { click(center) }
        val action = compose.onNodeWithText(label, substring = false)
        try {
            compose.waitUntil(15_000) { action.isDisplayed() }
        } catch (failure: ComposeTimeoutException) {
            failure.addSuppressed(AssertionError("Frame order menu did not show $label after touching Frame order"))
            throw failure
        }
        compose.onNodeWithText(selected, substring = false).assertIsDisplayed().assertIsSelected()
        action.assertIsEnabled().performTouchInput { click(center) }
    }

    private fun setOrderedFrameInset() {
        val inset = hasText("Inset", substring = false)
        compose.onNodeWithTag("regular-frame-controls").performScrollToNode(inset)
        compose.onNode(inset).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        compose.onNode(inset).assertIsSelected()
        compose.onNodeWithContentDescription("Adjust Frame inset", substring = false).assertIsDisplayed()
            .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(15f)) }
    }

    private fun awaitOrderedTile(fixture: RegularDngWorkspace, tileId: String, phase: String,
        matches: (EditDocument) -> Boolean): CollageChildRecoveryStore.Draft {
        var observed: CollageChildRecoveryStore.Draft? = null
        try {
            compose.waitUntil(15_000) {
                val snapshot = CollageChildRecoveryStore.read(fixture.storage)
                observed = snapshot.draft
                snapshot.version != null && observed?.let { it.anchor.tileId == tileId && matches(it.child.edits) } == true
            }
        } catch (failure: ComposeTimeoutException) {
            failure.addSuppressed(AssertionError("$phase: tile matches=${observed?.anchor?.tileId == tileId}, " +
                "revision=${observed?.child?.revision}, inset=${observed?.child?.edits?.creative?.frame?.inset}, " +
                "shape present above frame=${observed?.child?.edits?.creative?.shapeInFrontOfFrame != null}"))
            throw failure
        }
        return requireNotNull(observed)
    }

    private fun exportOrderedRegularFrame(editor: RegularDngEditor, fixture: RegularDngWorkspace, output: Uri,
        sentinel: ByteArray, overlap: Int, movedInset: Boolean) {
        editor.sendOrdinaryPng(output) { assertArrayEquals(sentinel, fixture.read(output)) }
        val complete = "Saved 120 × 80 • Original unchanged"
        compose.waitUntil(45_000) { compose.onNodeWithText(complete, substring = false).isDisplayed() }
        val bytes = fixture.read(output)
        val options = BitmapFactory.Options()
        val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        try {
            assertEquals("image/png", options.outMimeType)
            assertEquals(120, png.width)
            assertEquals(80, png.height)
            val x = if (movedInset) 16 else 8
            assertEquals("Cropped frame/shape overlap", overlap, png.getPixel(x, 40))
            assertEquals("Frame only", Color.RED, png.getPixel(x, 16))
            assertEquals("Shape only", Color.GREEN, png.getPixel(28, 40))
            if (movedInset) assertEquals("Previous frame band cleared", Color.rgb(30, 59, 85), png.getPixel(8, 16))
        } finally {
            png.recycle()
        }
    }

    private fun exportOrderedCollageFrame(fixture: RegularDngWorkspace, output: Uri, sentinel: ByteArray,
        mode: CollageCellMode) {
        chooseCommand("Export image…")
        tap("JPEG · JPG  ▾")
        tap("PNG · Lossless")
        assertArrayEquals(sentinel, fixture.read(output))
        tap("Save PNG")
        compose.waitUntil(45_000) {
            compose.onAllNodesWithText("Collage saved", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                fixture.read(output).size > sentinel.size
        }
        val bytes = fixture.read(output)
        val options = BitmapFactory.Options()
        val png = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        try {
            assertEquals("image/png", options.outMimeType)
            assertEquals(CollageQuality.STANDARD.maxEdge, png.width)
            assertEquals(png.width, png.height)
            val cellWidth = png.width / 2
            // Post-crop aspect 3:2. Fit uses an inscribed rectangle and Fill clips a taller placement.
            val visibleHeight = if (mode == CollageCellMode.FIT) cellWidth / 1.5f else png.height.toFloat()
            val frameShorter = minOf(cellWidth.toFloat(), visibleHeight)
            val selectedX = cellWidth + (.20f * frameShorter).roundToInt()
            val siblingX = (.10f * frameShorter).roundToInt()
            val frameY = ((png.height - visibleHeight) / 2 + .20f * visibleHeight).roundToInt()
            assertEquals("$mode selected overlap", Color.GREEN, png.getPixel(selectedX, png.height / 2))
            assertEquals("$mode selected frame-only", Color.RED, png.getPixel(selectedX, frameY))
            assertEquals("$mode sibling legacy front", Color.RED, png.getPixel(siblingX, png.height / 2))
            assertEquals("$mode sibling independent frame", Color.RED, png.getPixel(siblingX, frameY))
            val border = png.getPixel(cellWidth / 2, 2)
            assertEquals("$mode separate matching layout border", border, png.getPixel(cellWidth + cellWidth / 2, 2))
            assertTrue("$mode layout border remains painted", Color.red(border) > 30)
        } finally {
            png.recycle()
        }
    }

    private fun mountCollage(
        fixture: RegularDngWorkspace, destination: Uri? = null, test: (AtomicReference<CollageDocument>) -> Unit
    ) {
        val initial = CollageDocument()
        val observed = AtomicReference(initial)
        val document = mutableStateOf(initial)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir(): File = fixture.storage.filesDir
                    override fun getCacheDir(): File = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                val registry: ActivityResultRegistryOwner = if (destination == null) activity else object : ActivityResultRegistryOwner {
                    override val activityResultRegistry = object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                        ) {
                            check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                            assertEquals("image/png", input.type)
                            dispatchResult(code, Activity.RESULT_OK, Intent().setData(destination))
                        }
                    }
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides registry) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CollageWorkspaceScreen(document.value, { document.value = it; observed.set(it) }, {})
                        }
                    }
                }
            }
            test(observed)
        }
    }

    private fun openCollage(name: String) {
        chooseCommand("Open project…")
        dialogAction(name)
        dialogAction("Open")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Photo collage preview").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun editSecondTile() {
        compose.onNodeWithTag("collage-sections").performScrollToNode(hasText("Photos", substring = false))
        tap("Photos")
        tap("Photo 2")
        compose.onNodeWithTag("collage-tile-actions").performScrollToNode(hasText("Edit selected", substring = false))
        tap("Edit selected")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun selectFrames() {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Frames", substring = false))
        tap("Frames")
    }

    private fun setWidth(percent: Float) {
        compose.onNodeWithContentDescription("Adjust Frame width", substring = false).assertIsDisplayed()
            .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(percent)) }
    }

    private fun tap(label: String) =
        compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()

    private fun chooseCommand(label: String) {
        compose.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun dialogAction(label: String) {
        val match = hasText(label, substring = false) and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(match).assertIsEnabled().performClick()
    }

    private fun solidPng(
        width: Int = 240,
        height: Int = 160,
        color: Int = Color.rgb(30, 59, 85)
    ): ByteArray = ByteArrayOutputStream().also { bytes ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        } finally { bitmap.recycle() }
    }.toByteArray()
}
