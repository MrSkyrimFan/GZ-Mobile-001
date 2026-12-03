package com.greenezone.gzphotoeditor

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.ui.ProViewport
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable

@RunWith(AndroidJUnit4::class)
class AndroidBackRotationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private suspend fun catalog(store: NativeWorkStore): NativeWorkCatalog =
        when (val result = store.recover()) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> error("Rotation fixture cannot read recovery: ${result.reason}")
        }

    private fun retireRotationCanvas(store: NativeWorkStore, id: String) {
        runBlocking {
            repeat(3) {
                val current = catalog(store)
                val ref = requireNotNull(current.active?.ref)
                assertEquals("Only the rotation fixture's working canvas can be retired", id, ref.id)
                when (val result = store.delete(current.revision, ref, clearRoute = true)) {
                    is NativeWorkResult.Ok -> {
                        assertNull(result.value.active)
                        assertNull(result.value.route)
                        assertEquals(current.drafts, result.value.drafts)
                        assertTrue(id in result.value.retiredOwnerIds)
                        return@runBlocking
                    }
                    is NativeWorkResult.Failed -> check(result.reason == NativeWorkFailure.STALE) {
                        "Could not retire the rotation fixture's canvas: ${result.reason}"
                    }
                }
            }
            error("The rotation fixture's canvas kept changing during retirement.")
        }
    }

    @Test fun rotationRetainsProSelectedToolViewportAndUndo() {
        val initialOrientation = rule.activity.resources.configuration.orientation
        val requested = if (initialOrientation == Configuration.ORIENTATION_PORTRAIT) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val expected = if (initialOrientation == Configuration.ORIENTATION_PORTRAIT) {
            Configuration.ORIENTATION_LANDSCAPE
        } else {
            Configuration.ORIENTATION_PORTRAIT
        }

        val store = NativeWorkStore(rule.activity.applicationContext)
        val baseline = runBlocking { catalog(store) }
        assertNull("The rotation fixture must start without another working root", baseline.active)
        assertNull("The rotation fixture must start without a retained route", baseline.route)
        var fixtureId: String? = null
        Closeable {
            val restore = if (initialOrientation == Configuration.ORIENTATION_PORTRAIT) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            try {
                rule.runOnIdle { rule.activity.requestedOrientation = restore }
                rule.waitUntil(15_000) {
                    rule.activity.resources.configuration.orientation == initialOrientation
                }
            } finally {
                fixtureId?.let { retireRotationCanvas(store, it) }
            }
        }.use {
            rule.onNodeWithContentDescription("Choose editing workspace").performClick()
            rule.onNodeWithText("Photo editing Pro").performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithText("Photo Pro ▾").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Options").performClick()
            rule.onNodeWithText("New Canvas").performClick()
            rule.waitUntil("the rotation fixture's new blank Pro canvas", 15_000) {
                val loaded = runBlocking {
                    val ref = catalog(store).active?.ref ?: return@runBlocking null
                    (store.load(ref) as? NativeWorkResult.Ok)?.value
                } ?: return@waitUntil false
                val ref = loaded.ref
                val pro = loaded.state.pro
                if (loaded.state.mode == NativeWorkMode.PRO && pro != null &&
                    pro.ownerId == ref.id && pro.saveTarget.savedRef == null &&
                    pro.documentEstablished && ProMath.sizedBlankCanvas(pro.document)
                ) {
                    fixtureId = ref.id
                    true
                } else false
            }
            rule.openProTool("Layers")
            rule.onNodeWithText("+ Add layer").performScrollTo().performClick()
            rule.onNodeWithText("Paint layer", substring = false).performClick()
            rule.openProTool("Layers")
            rule.onNodeWithText("+ Add layer").performScrollTo().performClick()
            rule.onNodeWithText("Shape layer", substring = false).performClick()
            rule.onNodeWithText("Shapes · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.openProTool("Transform")
            rule.onNodeWithText("Transform · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            val canvas = rule.onNodeWithTag("pro-canvas")
            canvas.performTouchInput {
                val radius = minOf(width, height) * .13f
                down(0, center - Offset(radius, 0f))
                down(1, center + Offset(radius, 0f))
                updatePointerTo(0, center - Offset(2 * radius, 0f))
                updatePointerTo(1, center + Offset(2 * radius, 0f))
                move()
                up(0)
                up(1)
            }
            rule.waitUntil(15_000) {
                canvas.fetchSemanticsNode().config[ProViewportSemanticsKey] !=
                    ProViewport()
            }
            val viewport =
                canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]

            rule.runOnIdle { rule.activity.requestedOrientation = requested }
            rule.waitUntil(15_000) {
                rule.activity.resources.configuration.orientation == expected
            }

            rule.onNodeWithText("Photo Pro ▾").assertIsDisplayed()
            rule.onNodeWithTag("pro-canvas").assert(SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription, "Selected Shape layer 2, Shape"))
            rule.onNodeWithText("Transform · Shape layer 2 · Shape", substring = false).assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").assertIsEnabled()
            assertEquals(
                viewport,
                rule.onNodeWithTag("pro-canvas").fetchSemanticsNode()
                    .config[ProViewportSemanticsKey]
            )
        }
    }
}