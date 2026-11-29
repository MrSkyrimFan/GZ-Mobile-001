package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.graphics.Color
import android.util.Log
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class AndroidProBrushDynamicsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun dynamicPaintAndEraserRespectPressureCoverageAndNativeRoundTrip() {
        val drawing = ProLayer("", name = "Dynamic paint", kind = ProLayerKind.DRAWING)
        val points = listOf(BrushPoint(.22f, .5f), BrushPoint(.40f, .5f),
            BrushPoint(.64f, .5f), BrushPoint(.78f, .5f))
        val ink = InkStroke(points, Color.RED, .13f, .82f)
        val dynamics = ProBrushDynamics(ProBrushSettings(flow = .52f, hardness = .8f, spacing = .14f, pressure = true),
            listOf(15, 15, 255, 255))
        val painted = drawing.withBrushStroke(ink, dynamics)
        val legacy = ProDocument(listOf(drawing.withBrushStroke(ink)), background = ProBackground.TRANSPARENT)
        val base = legacy.copy(layers = listOf(painted))
        val partialEraser = InkStroke(listOf(BrushPoint(.73f, .5f)), thickness = .09f, opacity = .50f, erase = true)
        val edited = base.copy(layers = listOf(painted.withBrushStroke(partialEraser,
            ProBrushDynamics(ProBrushSettings(flow = .75f, hardness = 1f), listOf(255)))))
        val native = ProStore.encode(edited)
        assertEquals(26, JSONObject(native).getInt("version"))
        assertEquals(edited, ProStore.decode(native))
        assertNull(ProStore.decode(native.replaceFirst("\"index\":0", "\"index\":0.5")))
        assertNull(ProStore.decode(native.replaceFirst("\"index\":0", "\"index\":4294967296")))
        assertNull(ProStore.decode(native.replaceFirst("\"version\":26", "\"version\":25")))
        assertEquals(legacy, ProStore.decode(ProStore.encode(legacy)))
        assertTrue(ProStore.encode(legacy) == ProStore.encode(legacy.copy(
            layers = listOf(legacy.layers.single().copy(brushDynamics = emptyList())))))
        assertEquals(base.layers.single(), edited.layers.single().keepBrushStrokes(1))

        val before = ProRaster.renderWithLoader(base, 160, 160, preview = false) { _, _, _ ->
            error("A drawing must not open another source")
        }
        val after = ProRaster.renderWithLoader(edited, 160, 160, preview = false) { _, _, _ ->
            error("A drawing must not open another source")
        }
        try {
            assertTrue(Color.alpha(before.getPixel(117, 85)) > 90)
            assertEquals(0, Color.alpha(before.getPixel(42, 85)))
            val strong = Color.alpha(before.getPixel(117, 80))
            val erased = Color.alpha(after.getPixel(117, 80))
            assertTrue("Expected partial removal at the selected brush center", erased in 1 until strong)
            assertEquals(before.getPixel(42, 80), after.getPixel(42, 80))
            assertEquals(0, Color.alpha(after.getPixel(10, 10)))
        } finally {
            before.recycle()
            after.recycle()
        }
    }

    @Test fun actualFingerUsesFullPressureAndOwnsOneEditThroughUndoAndNamedSave() {
        val directory = Files.createTempDirectory(target.cacheDir.toPath(), "gz-dynamic-brush-").toFile()
        val context = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = directory
            override fun getCacheDir(): File = File(directory, "cache").also { it.mkdirs() }
        }
        val start = ProDocument(listOf(ProLayer("", name = "Dynamic ink", kind = ProLayerKind.DRAWING)),
            background = ProBackground.TRANSPARENT)
        val document = mutableStateOf(start)
        val title = "Brush proof"
        try {
            rule.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    MaterialTheme { ProWorkspaceScreen(document.value, { document.value = it }, {}, {}) }
                }
            }
            rule.waitUntil(15_000) { rule.onAllNodesWithTag("pro-canvas").fetchSemanticsNodes().isNotEmpty() }
            Log.i("GzBrushOwnerFixture", "canvas mounted")
            rule.openProTool("Paint")
            rule.onNodeWithText("Brush dynamics", substring = false).performScrollTo().performClick()
            rule.onNodeWithText("Stylus pressure", substring = false).performScrollTo().performClick()
            Log.i("GzBrushOwnerFixture", "pressure enabled")
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                val span = minOf(width, height) * .22f
                swipe(center - Offset(span, 0f), center + Offset(span, 0f))
            }
            Log.i("GzBrushOwnerFixture", "finger swipe delivered")
            rule.waitUntil(15_000) { document.value.layers.single().brushDynamics.size == 1 }
            val edited = document.value
            val layer = edited.layers.single()
            val captured = layer.brushDynamics.single().dynamics
            assertTrue(captured.settings.pressure)
            assertEquals(layer.edits.creative.strokes.single().points.size, captured.pressures.size)
            assertTrue(captured.pressures.size > 3 && captured.pressures.all { it == 255 })
            Log.i("GzBrushOwnerFixture", "one owned full-pressure stroke")
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.waitUntil(15_000) { document.value == start }
            rule.onNodeWithContentDescription("Redo").performClick()
            rule.waitUntil(15_000) { document.value == edited }
            Log.i("GzBrushOwnerFixture", "undo and redo verified")
            rule.onNodeWithTag("workspace-options").performClick()
            rule.onNodeWithTag("workspace-command-save").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(title)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            Log.i("GzBrushOwnerFixture", "named save touch delivered")
            rule.waitUntil(15_000) { ProStore.loadNamed(context, title)?.content?.document == edited }
            val reopened = requireNotNull(ProStore.loadNamed(context, title)).content.document
            assertEquals(edited, reopened)
            Log.i("GzBrushOwnerFixture", "named project read back exactly")
        } finally {
            val activity = rule.activity
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity.setContentView(FrameLayout(activity))
            }
            directory.deleteRecursively()
        }
    }
}
