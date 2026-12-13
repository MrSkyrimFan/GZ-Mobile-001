package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.content.ContextWrapper
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCanvasSetup
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProPrecisionBridge
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProMaskArtboardPose
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeKind
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import com.greenezone.gzphotoeditor.ui.ProFixedMaskPositionDialog
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsPanel
import com.greenezone.gzphotoeditor.ui.ProOrderedEffectsTarget
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProGuidanceUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun effectLimitGuidanceDistinguishesLayerProjectAndGroupAtLargeText() {
        var effectScope by mutableStateOf(ProEffectScope.LAYER_CONTENT)
        var count by mutableIntStateOf(ProEffectStack.MAX_EFFECTS)
        var canAdd by mutableStateOf(true)
        val ownerId = UUID.randomUUID().toString()
        val workOwner = UUID.randomUUID().toString()
        val effects = List(ProEffectStack.MAX_EFFECTS) {
            ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
        }
        val commands = mutableListOf<Pair<ProOrderedEffectsTarget, ProPixelEffect>>()
        rule.setContent {
            LargeText {
                Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    val owner = ProEffectOwner(effectScope, ownerId)
                    val target = ProOrderedEffectsTarget(workOwner, 1L, owner, 0L)
                    ProOrderedEffectsPanel(
                        target = target, layerName = "Guidance target",
                        stack = ProEffectStack(owner, effects.take(count)), selectedId = null,
                        enabled = true, canAdd = canAdd, unavailable = null,
                        onAdd = { targetValue, kind -> commands += targetValue to kind },
                        onSelect = {}, onEnabled = { _, _ -> }, onMoveBefore = { _, _ -> },
                        onRemove = {}, onApplyGroupSettings = { _, _ -> true }
                    )
                }
            }
        }
        fun limit(message: String) {
            rule.onNodeWithTag("pro-effects-limit").performScrollTo().assertIsDisplayed().assertTextEquals(message)
            rule.onNodeWithTag("pro-effects-add").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            rule.runOnIdle { assertTrue(commands.isEmpty()) }
        }
        limit("This layer has reached its effect limit.")
        rule.runOnIdle { count = 1; canAdd = false }
        limit("This project has reached its effect limit.")
        rule.runOnIdle { effectScope = ProEffectScope.GROUP_OUTPUT; count = ProEffectStack.MAX_EFFECTS; canAdd = true }
        limit("This group has reached its effect limit.")
        rule.runOnIdle { count = 1; canAdd = false }
        limit("This project has reached its effect limit.")
        rule.runOnIdle { effectScope = ProEffectScope.LAYER_CONTENT; canAdd = true }
        rule.onNodeWithTag("pro-effects-limit").assertDoesNotExist()
        touchTag("pro-effects-add")
        touchTag("pro-effects-add-invert")
        rule.runOnIdle {
            assertEquals(1, commands.size)
            assertEquals(ProEffectOwner(ProEffectScope.LAYER_CONTENT, ownerId), commands.single().first.owner)
            assertEquals(ProPixelEffect.INVERT, commands.single().second)
        }
    }

    @Test fun fixedMaskGuidanceKeepsApplyResetLinkAndCancelDistinctAtLargeText() {
        val pose = ProMaskArtboardPose(.5f, .5f, 1f, 0f)
        var open by mutableStateOf(true)
        var owner by mutableIntStateOf(0)
        val actions = mutableListOf<String>()
        val applied = mutableListOf<ProMaskArtboardPose>()
        rule.setContent {
            LargeText {
                if (open) ProFixedMaskPositionDialog(
                    owner = owner, pose = pose, enabled = true, allowRotation = false,
                    onDismiss = { actions += "cancel"; open = false },
                    onApply = { applied += it; actions += "apply"; open = false },
                    onReset = { actions += "reset"; open = false },
                    onLinkKeepingPosition = { actions += "keep"; open = false }
                )
            }
        }
        fun reopen() = rule.runOnIdle { owner++; open = true }
        fun changePosition() {
            rule.onNodeWithTag("pro-mask-position-x").performScrollTo().assertIsDisplayed()
                .performTextReplacement("75")
            rule.onNodeWithTag("pro-mask-position-link-help").performScrollTo().assertIsDisplayed()
                .assertTextEquals("Link and keep position uses the saved coordinates. Apply or cancel these position changes first.")
            rule.onNodeWithTag("pro-mask-position-keep-position").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            rule.onNodeWithTag("pro-mask-position-actions-help").performScrollTo().assertIsDisplayed()
                .assertTextEquals("Apply position keeps the mask fixed on the artboard. Reset and link to photo returns it to the photo.")
            rule.onNodeWithTag("pro-mask-position-apply").assertIsDisplayed().assertIsEnabled()
        }
        rule.onNodeWithTag("pro-mask-position-link-help").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Link and keep position follows the photo without moving the mask.")
        val keep = rule.onNodeWithTag("pro-mask-position-keep-position").performScrollTo().assertIsEnabled()
        val retiredKeep = requireNotNull(keep.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithTag("pro-mask-position-apply").assertIsNotEnabled()
        changePosition()
        rule.runOnIdle { retiredKeep(); assertTrue(actions.isEmpty()) }
        touchTag("pro-mask-position-apply", scroll = false)
        rule.runOnIdle {
            assertEquals(listOf("apply"), actions)
            assertEquals(listOf(pose.copy(x = .75f)), applied)
        }

        reopen()
        changePosition()
        rule.onNodeWithText("Cancel", substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(listOf("apply", "cancel"), actions) }

        reopen()
        changePosition()
        touchTag("pro-mask-position-link")
        rule.runOnIdle {
            assertEquals(listOf("apply", "cancel", "reset"), actions)
            assertEquals(listOf(pose.copy(x = .75f)), applied)
        }

        reopen()
        rule.onNodeWithTag("pro-mask-position-apply").assertIsNotEnabled()
        touchTag("pro-mask-position-keep-position")
        rule.runOnIdle {
            assertEquals(listOf("apply", "cancel", "reset", "keep"), actions)
            assertEquals(listOf(pose.copy(x = .75f)), applied)
        }
    }

    @Test fun zeroOpacityTransformGuidanceRestoresOnlyItsLayerWithOneUndoableEdit() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-guidance-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        fun shape(name: String, color: Int) = ProLayer(
            uri = "", name = name, kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(kind = ShapeKind.RECTANGLE, color = color, filled = true)
            )))
        ).withNewLayerId()
        val target = shape("Zero opacity shape", Color.RED).copy(opacity = 0f)
        val sibling = shape("Protected sibling", Color.BLUE).copy(x = .2f, y = .2f, scale = .2f)
        val initial = ProDocument(listOf(target, sibling), canvasSize = ProPixelSize(64, 64))
        assertTrue(ProMath.valid(initial))
        var mounted by mutableStateOf(true)
        var document by mutableStateOf(initial)
        var session by mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, selectedLayer = 0, resetDocument = initial
        ))
        try {
            rule.setContent {
                if (mounted) CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = document, onDocument = { document = it },
                            onBack = {}, onSwitch = {}, session = session, onSession = { session = it }
                        )
                    }
                }
            }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-transform-opacity-help").performScrollTo().assertIsDisplayed()
                .assertTextEquals("This layer has 0% opacity. Open Layer properties and raise Opacity to use Transform.")
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("Layer properties", substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val before = rule.runOnIdle { document to session }
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
            rule.waitUntil(15_000) {
                document.layers.first().opacity == 1f &&
                    session.history.undo.size == before.second.history.undo.size + 1
            }
            val revised = rule.runOnIdle { document to session }
            assertEquals(initial.copy(layers = listOf(target.copy(opacity = 1f), sibling)), revised.first)
            assertEquals(before.first, revised.second.history.undo.last().document)
            assertEquals(before.second.history.undo, revised.second.history.undo.dropLast(1))
            assertTrue(revised.second.history.redo.isEmpty())
            assertEquals(before.second.contentRevision + 1L, revised.second.contentRevision)
            assertEquals(before.second.sourceRevision, revised.second.sourceRevision)
            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-transform-opacity-help").assertDoesNotExist()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsEnabled()
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { document == initial }
            rule.onNodeWithTag("pro-transform-opacity-help").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsNotEnabled()
            assertEquals(before.second.history.undo, rule.runOnIdle { session.history.undo })
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { document == revised.first }
            rule.onNodeWithTag("pro-transform-opacity-help").assertDoesNotExist()
            rule.onNodeWithText("Precise transform", substring = false).performScrollTo().assertIsEnabled()
            assertEquals(revised.second.history, rule.runOnIdle { session.history })
            assertEquals(sibling, rule.runOnIdle { document.layers.last() })
        } finally {
            rule.runOnIdle { mounted = false }
            rule.waitForIdle()
            folder.deleteRecursively()
        }
    }


    @Test fun precisionLayerMenusExplainLayeredRefusalsAndKeepEditableWorkAvailable() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-precision-guidance-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val resolver = activity.contentResolver
        var sourceUri: Uri? = null
        var mounted by mutableStateOf(true)
        var contentMounted = false
        try {
            val size = ProPixelSize(96, 64)
            val profile = RegularWorkingProfile.DISPLAY_P3
            val icc = PrecisionWorkingProfiles.bytes(profile.space)
            val sourceBytes = ByteArrayOutputStream().also { output ->
                PrecisionTiff16.writeLinearRgb(size.width, size.height, output, profile.space, icc,
                    hasAlpha = true) { _, row ->
                    for (x in 0 until size.width) {
                        val start = x * 4
                        row[start] = .12f
                        row[start + 1] = .3f
                        row[start + 2] = .5f
                        row[start + 3] = .75f
                    }
                }
            }.toByteArray()
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-pro-guidance-${System.nanoTime()}.tif")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/tiff")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })).also { sourceUri = it }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(sourceBytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            fun originalBytes() = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            assertArrayEquals(sourceBytes, originalBytes())
            val identity = RegularPrecisionSource.Identity(
                NativeWorkFiles.digest(sourceBytes), sourceBytes.size.toLong(), size.width, size.height
            )
            val layer = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = "Precision original", layerId = UUID.randomUUID().toString(),
                    precisionPng16 = ProPrecisionBridge.photoRef(identity, profile,
                        RegularProfileEdits(), RegularPrecisionFormat.TIFF16)), size
            )
            val canvas = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size)
            val initial = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            assertTrue(ProMath.valid(initial))
            var document by mutableStateOf(initial)
            var session by mutableStateOf(ProWorkspaceSession(
                documentEstablished = true, selectedLayer = 0, resetDocument = initial,
                viewportAspect = initial.canvasAspectRatio
            ))
            rule.setContent {
                if (mounted) CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = document, onDocument = { document = it }, onBack = {}, onSwitch = {},
                            session = session, onSession = { session = it }
                        )
                    }
                }
            }
            contentMounted = true
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
            val before = rule.runOnIdle { document to session }
            rule.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            fun refusal(id: String, reason: String) {
                val control = rule.onNodeWithTag("workspace-command-" + id).performScrollTo()
                    .assertIsDisplayed().assertIsNotEnabled().assertTextContains(reason)
                control.performTouchInput { click(center) }
                rule.onNodeWithTag("workspace-command-" + id).assertExists()
                assertEquals("Disabled output must keep the full settled workspace", before,
                    rule.runOnIdle { document to session })
                assertArrayEquals(sourceBytes, originalBytes())
            }
            refusal("export_psd",
                "PSD export does not support 16-bit photo layers. Save a Pro project to keep this work editable.")
            refusal("export_openraster",
                "OpenRaster export does not support 16-bit photo layers. Save a Pro project to keep this work editable.")
            refusal("export", "Bring this work to Regular to export a 16-bit PNG.")
            rule.onNodeWithTag("workspace-command-save").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.onNodeWithText("Save Pro project", substring = false).assertIsDisplayed()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).assertExists()
            rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed()
            assertEquals(before, rule.runOnIdle { document to session })
            assertArrayEquals(sourceBytes, originalBytes())
        } finally {
            if (contentMounted) {
                rule.runOnIdle { mounted = false }
                rule.waitForIdle()
            }
            sourceUri?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun touchTag(tag: String, scroll: Boolean = true) {
        val node = rule.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    @Composable
    private fun LargeText(content: @Composable () -> Unit) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
            MaterialTheme(colorScheme = darkColorScheme()) { content() }
        }
    }
}
