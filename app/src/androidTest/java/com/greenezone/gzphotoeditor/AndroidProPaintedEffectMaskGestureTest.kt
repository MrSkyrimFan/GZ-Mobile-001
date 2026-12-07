package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import java.security.MessageDigest
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedEffectMaskGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val canvas get() = rule.onNodeWithTag("pro-canvas")
    private val resolver get() = rule.activity.contentResolver

    private class Work(val context: Context, val photo: Uri, val name: String) {
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val document = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        var output: Uri? = null
        var pickedPhotos = 0
        var outputPickers = 0
    }

    private data class Snapshot(val document: ProDocument, val session: ProWorkspaceSession) {
        val layer get() = document.layers.single()
        val effects get() = requireNotNull(layer.effectStack).effects
        val mask get() = requireNotNull(effects.single { it.kind == ProPixelEffect.THRESHOLD }.paintedMask)
    }

    @Test fun actualFilterMaskPaintsItsOwnEffectInputAndReopensWithLayerMaskAndOrder() = withWork { work, owned ->
        val source = bytes(work.photo)
        option("New Photo")
        rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
        waitForEditableCanvas()
        rule.openProTool("Select")
        drawStroke(.08f, .08f, .92f, .92f)
        tapText("Apply layer mask", scroll = true)
        rule.waitUntil(15_000) { work.document.value.layers.single().mask != null }

        rule.openProTool("Effects")
        tag("pro-ordered-effects-open")
        tag("pro-effects-add")
        tag("pro-effects-add-invert")
        tag("pro-effects-add")
        tag("pro-effects-add-threshold")
        rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()?.amount == .75f }
        val ordered = snapshot(work)
        assertEquals(listOf(ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD), ordered.effects.map { it.kind })
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == Color.BLACK }

        tag("pro-effect-mask-open")
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()?.paintedMask != null }
        val empty = snapshot(work)
        assertEquals(ordered.session.history.undo.size + 1, empty.session.history.undo.size)
        assertEquals(ordered.document, empty.session.history.undo.last().document)
        assertTrue(empty.mask.coverage.strokes.isEmpty())
        assertNull(empty.effects.first().paintedMask)

        val staleRemove = requireNotNull(rule.onNodeWithTag("pro-effect-mask-remove").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-instance-" + empty.effects.first().id)
        rule.runOnIdle {
            staleRemove()
            assertEquals(empty.document, work.document.value)
            assertEquals(empty.session.history, work.session.value.history)
        }
        tag("pro-effect-instance-" + empty.effects.last().id)
        tag("pro-effect-mask-open")
        drawStroke(.30f, .50f, .67f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()
            ?.paintedMask?.coverage?.strokes?.size == 1 }
        val concealed = snapshot(work)
        assertCheckpoint(empty, concealed)
        assertEquals(ordered.layer.mask, concealed.layer.mask)
        assertNull(concealed.layer.paintedMask)
        assertEquals(ordered.effects.first(), concealed.effects.first())
        assertEquals(empty.mask.id, concealed.mask.id)
        assertEquals(concealed.effects.last().id, concealed.mask.effectId)
        assertEquals(concealed.layer.layerId, concealed.mask.layerId)
        assertEquals(concealed.layer.nativePlacementId, concealed.mask.placementId)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) },
            concealed.mask.source.sha256)
        assertEquals(0, concealed.mask.coverage.strokes.single().target)
        assertTrue(concealed.mask.coverage.strokes.single().points.size > 2)

        // 128 becomes 127 in the preceding invert. Threshold would make it black at .75.
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == PRE_THRESHOLD }
        val pixels = exportPng(work, owned, chooseFormat = true)
        assertEquals(PRE_THRESHOLD, pixels[32 * EDGE + 32])
        assertEquals(Color.BLACK, pixels[16 * EDGE + 46])
        assertEquals(0, Color.alpha(pixels[2 * EDGE + 2]))

        tapText("Reveal effect", scroll = true)
        tapCanvas(.50f, .50f)
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()
            ?.paintedMask?.coverage?.strokes?.size == 2 }
        val revealed = snapshot(work)
        assertCheckpoint(concealed, revealed)
        assertEquals(255, revealed.mask.coverage.strokes.last().target)
        rule.waitUntil(15_000) { canvasPixel(.50f, .50f) == Color.BLACK }
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.50f, .50f) == PRE_THRESHOLD }

        rule.openProTool("Effects")
        tag("pro-ordered-effects-open")
        tag("pro-effect-instance-" + concealed.effects.last().id)
        tag("pro-effects-move-up")
        rule.waitUntil(15_000) {
            work.document.value.layers.single().effectStack?.effects?.firstOrNull()?.id == concealed.effects.last().id &&
                canvasPixel(.72f, .25f) == Color.WHITE
        }
        assertEquals(concealed.mask, snapshot(work).mask)
        assertEquals(concealed.layer.mask, snapshot(work).layer.mask)
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.72f, .25f) == Color.BLACK }

        option("Save project")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
        assertEquals(concealed.document, saved.content.document)
        val wire = JSONObject(ProStore.encode(saved.content.document))
        assertEquals(22, wire.getInt("version"))
        val invalid = JSONObject(wire.toString())
        invalid.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack").getJSONArray("instances")
            .getJSONObject(1).getJSONObject("filterMask").put("effect", concealed.effects.first().id)
        assertNull(ProStore.decode(invalid.toString()))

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
        assertEquals(concealed.mask, snapshot(work).mask)
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(2, work.outputPickers)

        fun openExistingMask() {
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-instance-" + concealed.effects.last().id)
            tag("pro-effect-mask-open")
        }
        openExistingMask()
        val beforeDisable = snapshot(work)
        val toggle = "pro-effect-mask-toggle"
        val staleToggle = requireNotNull(rule.onNodeWithTag(toggle).performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        tag("pro-effect-mask-back")
        tag("pro-effect-mask-open")
        rule.runOnIdle {
            staleToggle()
            assertEquals(concealed.document, work.document.value)
        }
        tag(toggle)
        rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()
            ?.paintedMask?.enabled == false && canvasPixel(.50f, .50f) == Color.BLACK }
        val disabled = snapshot(work)
        assertCheckpoint(beforeDisable, disabled)
        assertEquals(concealed.mask.copy(enabled = false), disabled.mask)
        assertEquals(concealed.effects.first(), disabled.effects.first())
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.50f, .50f) == PRE_THRESHOLD }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == disabled.document && canvasPixel(.50f, .50f) == Color.BLACK }

        val disabledName = work.name + " off"
        option("Save project as…")
        val saveName = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        saveName.performTextReplacement(disabledName)
        saveName.assertIsDisplayed().assert(hasText(disabledName, substring = false))
        rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        rule.waitUntil(15_000) { ProStore.loadNamed(work.context, disabledName)?.content?.document == disabled.document }
        val disabledNative = JSONObject(ProStore.encode(disabled.document))
        assertEquals(102, disabledNative.getInt("version"))
        assertEquals(disabled.document, ProStore.decode(disabledNative.toString()))
        disabledNative.put("version", 22)
        assertNull(ProStore.decode(disabledNative.toString()))
        assertEquals(concealed.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        waitText("Open a photo or create a canvas from Options.")
        option("Open project…")
        tapText(disabledName, scroll = true)
        rule.waitUntil(15_000) { work.document.value == disabled.document && canvasPixel(.50f, .50f) == Color.BLACK }
        val bypassed = exportPng(work, owned, chooseFormat = true)
        assertEquals(Color.BLACK, bypassed[32 * EDGE + 32])
        assertEquals(pixels[2 * EDGE + 2], bypassed[2 * EDGE + 2])
        openExistingMask()
        tag(toggle)
        rule.waitUntil(15_000) { work.document.value == concealed.document && canvasPixel(.50f, .50f) == PRE_THRESHOLD }
        assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = false))
        assertArrayEquals(source, bytes(work.photo))
        assertEquals(1, work.pickedPhotos)
        assertEquals(4, work.outputPickers)
    }

    @Test fun partialEffectBrushKeepsCoverageAndOpacityIndependentThroughNamedReopen() =
        withWork(sourcePixels = { IntArray(EDGE * EDGE) { Color.BLUE } }) { work, owned ->
            val source = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effects-add")
            tag("pro-effects-add-threshold")
            rule.onNodeWithTag("pro-effects-amount").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.single()?.amount == .75f }
            tag("pro-effect-mask-open")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.single()?.paintedMask != null }
            val empty = snapshot(work)
            assertTrue(empty.mask.coverage.strokes.isEmpty())
            rule.waitUntil(15_000) { canvasPixel(.25f, .50f) == Color.BLACK }

            tapText("Partial effect", scroll = true)
            rule.onNodeWithTag("pro-effect-mask-coverage").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(128f) }
            tapCanvas(.25f, .50f)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.single()
                    ?.paintedMask?.coverage?.strokes?.size == 1 &&
                    work.session.value.history.undo.size == empty.session.history.undo.size + 1
            }
            val fullOpacity = snapshot(work)
            assertCheckpoint(empty, fullOpacity)
            val first = fullOpacity.mask.coverage.strokes.single()
            assertEquals(128, first.target)
            assertEquals(100, first.opacityPercent)
            assertEquals(22, JSONObject(ProStore.encode(fullOpacity.document)).getInt("version"))

            rule.onNodeWithTag("pro-effect-mask-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(50f)) }
            tapCanvas(.50f, .50f)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.single()
                    ?.paintedMask?.coverage?.strokes?.size == 2 &&
                    work.session.value.history.undo.size == fullOpacity.session.history.undo.size + 1
            }
            val varied = snapshot(work)
            assertCheckpoint(fullOpacity, varied)
            val last = varied.mask.coverage.strokes.last()
            assertEquals(128, last.target)
            assertEquals(50, last.opacityPercent)
            assertNull(last.pressureSamples)
            assertEquals(fullOpacity.layer.paintedMask, varied.layer.paintedMask)
            assertEquals(fullOpacity.mask.id, varied.mask.id)
            val before = Color.rgb(0, 0, 127)
            val halfway = Color.rgb(0, 0, 63)
            rule.waitUntil(15_000) {
                canvasPixel(.25f, .50f) == before && canvasPixel(.50f, .50f) == halfway
            }
            val pixels = exportPng(work, owned, chooseFormat = true)
            assertEquals(before, pixels[32 * EDGE + 16])
            assertEquals(halfway, pixels[32 * EDGE + 32])
            assertEquals(Color.BLACK, pixels[32 * EDGE + 51])
            assertTrue(pixels.all { Color.alpha(it) == 255 })

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == fullOpacity.document && canvasPixel(.50f, .50f) == Color.BLACK }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == varied.document && canvasPixel(.50f, .50f) == halfway }
            val wire = JSONObject(ProStore.encode(varied.document))
            assertEquals(61, wire.getInt("version"))
            assertEquals(varied.document, ProStore.decode(wire.toString()))
            assertNull(ProStore.decode(JSONObject(wire.toString()).put("version", 22).toString()))
            assertNull(ProStore.decode(JSONObject(ProStore.encode(fullOpacity.document)).put("version", 61).toString()))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(varied.document, saved.content.document)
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
            assertEquals(varied.mask, snapshot(work).mask)
            assertArrayEquals(pixels, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(source, bytes(work.photo))
        }

    @Test fun actualBrightnessRangeFollowsEffectOrderAndKeepsExactNativeIdentity() =
        withWork(sourcePixels = ::brightnessSource) { work, owned ->
            val unchangedSource = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            fun openEffects() {
                rule.openProTool("Effects")
                if (rule.onAllNodesWithTag("pro-ordered-effects-panel").fetchSemanticsNodes().isEmpty()) {
                    tag("pro-ordered-effects-open")
                }
            }
            openEffects()
            repeat(2) {
                tag("pro-effects-add")
                tag("pro-effects-add-invert")
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 2 }
            val ordered = snapshot(work)
            val first = ordered.effects.first()
            val second = ordered.effects.last()
            assertNotEquals(first.id, second.id)
            val oldWire = ProStore.encode(ordered.document)
            assertEquals(15, JSONObject(oldWire).getInt("version"))
            assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
            fun selectEffect(id: String) {
                rule.onNodeWithTag("pro-effects-order").performScrollTo().assertIsDisplayed()
                tag("pro-effect-instance-$id")
            }
            fun setRange() {
                tag("pro-effects-brightness-open")
                for ((control, value) in listOf("min" to 96f, "max" to 160f, "softness" to 32f)) {
                    rule.onNodeWithTag("pro-effects-brightness-$control").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                            assertTrue(it(value))
                        }
                }
            }
            setRange()
            val retainedApply = requireNotNull(rule.onNodeWithTag("pro-effects-brightness-apply")
                .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            selectEffect(first.id)
            selectEffect(second.id)
            rule.runOnIdle { retainedApply() }
            assertEquals(ordered.document, snapshot(work).document)
            assertEquals(ordered.session.history, snapshot(work).session.history)
            setRange()
            tag("pro-effects-brightness-cancel")
            assertEquals(ordered.document, snapshot(work).document)
            assertEquals(ordered.session.history, snapshot(work).session.history)
            setRange()
            val range = ProEffectBrightnessRange(96, 160, 32)
            tag("pro-effects-brightness-apply")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.last()?.brightnessRange == range }
            val authored = snapshot(work)
            assertCheckpoint(ordered, authored)
            assertEquals(listOf(first, second.copy(brightnessRange = range)), authored.effects)
            assertEquals(ordered.layer.copy(effectStack = authored.layer.effectStack), authored.layer)

            fun gray(value: Int) = Color.rgb(value, value, value)
            fun samples(pixels: IntArray) = listOf(4, 13, 22, 31, 40, 49, 58).map { x -> pixels[32 * EDGE + x] }
            val output = exportPng(work, owned, chooseFormat = true)
            // Before the conditional second invert, the inputs are 223,191,159,127,95,63,31.
            // 191 receives 8/255 and 95 receives 247/255. The other witnesses are full or zero.
            assertEquals(listOf(223, 187, 96, 128, 158, 63, 31).map(::gray), samples(output))
            openEffects()
            selectEffect(second.id)
            tag("pro-effects-move-up")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.first()?.id == second.id }
            val reordered = snapshot(work)
            assertCheckpoint(authored, reordered)
            assertEquals(authored.effects.reversed(), reordered.effects)
            val reRendered = exportPng(work, owned, chooseFormat = false)
            assertEquals(gray(191), samples(reRendered)[1])
            assertEquals(gray(160), samples(reRendered)[4])
            assertNotEquals(samples(output), samples(reRendered))

            val owner = requireNotNull(reordered.layer.effectOwner())
            val portable = ProEffectAction("34579af4-2c45-4dff-bae5-324925fb7920", "Plain inversion",
                ProEffectActionPattern(owner.scope, listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))))
            val capture = ProEffectActions.capture(reordered.document, owner.id) as ProActionCapture.Ready
            assertEquals(listOf(range, null), capture.pattern.effects.map { it.brightnessRange })
            assertEquals(reordered.effects.map(ProPortableEffect::from), capture.pattern.effects)
            val replacement = ProEffectActions.preflight(reordered.document, setOf(owner.id), portable)
            assertTrue(replacement is ProActionPreflight.Declined && replacement.message.contains("brightness range"))
            val append = ProEffectActions.preflight(reordered.document, setOf(owner.id), portable, ProEffectActionMode.APPEND)
                as ProActionPreflight.Ready
            val appended = ProEffectActions.apply(append.plan, reordered.document) as ProActionApplication.Applied
            assertEquals(reordered.effects, appended.document.layers.single().effectStack?.effects?.take(2))
            assertEquals(3, appended.document.layers.single().effectStack?.effects?.size)

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == authored.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == reordered.document }
            option("Save project")
            val name = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            name.performTextReplacement(work.name)
            name.assertTextContains(work.name, substring = false)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(reordered.document, saved.content.document)
            val native = ProStore.encode(saved.content.document)
            fun stack(json: JSONObject) = json.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
            assertEquals(47, JSONObject(native).getInt("version"))
            assertEquals(3, stack(JSONObject(native)).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            assertNull(ProStore.decode(JSONObject(native).put("version", 15).toString()))
            assertNull(ProStore.decode(JSONObject(oldWire).put("version", 47).toString()))
            val oldStack = JSONObject(native)
            stack(oldStack).put("version", 1)
            assertNull(ProStore.decode(oldStack.toString()))
            val neutral = JSONObject(native)
            stack(neutral).getJSONArray("instances").getJSONObject(0).getJSONObject("brightnessRange")
                .put("minimum", 0).put("maximum", 255)
            assertNull(ProStore.decode(neutral.toString()))

            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(unchangedSource).joinToString("") { "%02x".format(it) },
                unchangedSource.size.toLong(), requireNotNull(reordered.layer.sourceSize)
            )
            val placement = requireNotNull(reordered.layer.nativePlacementId)
            val maskId = "0cf7298b-5f49-4a61-b7a2-0a2e604d31f4"
            val painted = ProPaintedEffectMask(maskId, second.id, owner.id, placement, source, ProMaskCoverage())
            val bevel = ProEffectInstance("7819bd47-5b98-4461-b81b-8d7815c0af08", ProPixelEffect.NONE,
                insetBevel = ProInsetBevel(placement, source))
            val maskedCondition = reordered.effects.first().copy(maskId = maskId, paintedMask = painted)
            val mixed = reordered.document.copy(layers = listOf(reordered.layer.copy(effectStack =
                ProEffectStack(owner, listOf(maskedCondition, first, bevel)))))
            val mixedNative = ProStore.encode(mixed)
            assertEquals(47, JSONObject(mixedNative).getInt("version"))
            assertEquals(mixed, ProStore.decode(mixedNative))
            assertEquals(mixedNative, ProStore.encode(requireNotNull(ProStore.decode(mixedNative))))
            val bevelOnly = mixed.copy(layers = listOf(reordered.layer.copy(effectStack =
                ProEffectStack(owner, listOf(first, bevel)))))
            val bevelWire = ProStore.encode(bevelOnly)
            assertEquals(36, JSONObject(bevelWire).getInt("version"))
            assertEquals(2, stack(JSONObject(bevelWire)).getInt("version"))
            assertEquals(bevelWire, ProStore.encode(requireNotNull(ProStore.decode(bevelWire))))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == reordered.document && work.session.value.saveTarget.savedRef == saved.project
            }
            assertArrayEquals(reRendered, exportPng(work, owned, chooseFormat = true))
            openEffects()
            selectEffect(second.id)
            val reopening = snapshot(work)
            tag("pro-effects-brightness-open")
            tag("pro-effects-brightness-clear")
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.none {
                it.brightnessRange != null
            } == true }
            val cleared = snapshot(work)
            assertCheckpoint(reopening, cleared)
            assertEquals(listOf(second, first), cleared.effects)
            assertEquals(15, JSONObject(ProStore.encode(cleared.document)).getInt("version"))
            assertArrayEquals(brightnessSource(), exportPng(work, owned, chooseFormat = false))
            assertEquals(reordered.document, ProStore.loadNamed(work.context, work.name)?.content?.document)
            assertArrayEquals(unchangedSource, bytes(work.photo))
        }

    @Test fun actualChannelRangeDistinguishesEqualBrightnessPixelsAndReopensWithExactOrder() =
        withWork(sourcePixels = ::channelRangeSource) { work, owned ->
            val originalSource = bytes(work.photo)
            option("New Photo")
            rule.waitUntil(15_000) { work.document.value.layers.singleOrNull()?.uri == work.photo.toString() }
            waitForEditableCanvas()
            fun openEffects() {
                rule.openProTool("Effects")
                if (rule.onAllNodesWithTag("pro-ordered-effects-panel").fetchSemanticsNodes().isEmpty()) {
                    tag("pro-ordered-effects-open")
                }
            }
            openEffects()
            repeat(2) {
                tag("pro-effects-add")
                tag("pro-effects-add-invert")
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().effectStack?.effects?.size == 2 }
            val ordered = snapshot(work)
            val first = ordered.effects.first()
            val second = ordered.effects.last()
            fun select(id: String) {
                rule.onNodeWithTag("pro-effects-order").performScrollTo().assertIsDisplayed()
                tag("pro-effect-instance-$id")
            }
            fun range(channel: String) {
                tag("pro-effects-brightness-open")
                tag("pro-effects-range-channel-$channel")
                rule.onNodeWithTag("pro-effects-range-channel-$channel").assertIsSelected()
            }
            range("green")
            tag("pro-effects-brightness-cancel")
            assertEquals(ordered.document, snapshot(work).document)
            assertEquals(ordered.session.history, snapshot(work).session.history)
            range("red")
            for ((control, value) in listOf("min" to 150f, "max" to 255f)) {
                rule.onNodeWithTag("pro-effects-brightness-$control").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                        assertTrue(it(value))
                    }
            }
            tag("pro-effects-brightness-apply")
            val range = ProEffectBrightnessRange(150, 255, channel = ProEffectRangeChannel.RED)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.last()?.brightnessRange == range
            }
            val programmed = snapshot(work)
            assertCheckpoint(ordered, programmed)
            assertEquals(listOf(first, second.copy(brightnessRange = range)), programmed.effects)
            val red = Color.rgb(200, 0, 0)
            val green = Color.rgb(0, 60, 0)
            val inverseRed = Color.rgb(55, 255, 255)
            val inverseGreen = Color.rgb(255, 195, 255)
            // Red200 and Green60 both have encoded luma 43. Only the straight red component
            // entering the conditional instance can distinguish them after the first invert.
            rule.waitUntil(15_000) { canvasPixel(.2f, .5f) == inverseRed && canvasPixel(.6f, .5f) == green }
            val before = exportPng(work, owned, chooseFormat = true)
            fun at(pixels: IntArray, x: Int) = pixels[32 * EDGE + x]
            assertEquals(inverseRed, at(before, 12))
            assertEquals(green, at(before, 38))
            assertEquals(128, Color.alpha(at(before, 52)))
            assertEquals(0, Color.alpha(at(before, 60)))

            openEffects()
            select(second.id)
            tag("pro-effects-move-up")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.first()?.id == second.id
            }
            val reordered = snapshot(work)
            assertCheckpoint(programmed, reordered)
            assertEquals(programmed.effects.reversed(), reordered.effects)
            rule.waitUntil(15_000) { canvasPixel(.2f, .5f) == red && canvasPixel(.6f, .5f) == inverseGreen }
            val png = exportPng(work, owned, chooseFormat = false)
            assertEquals(red, at(png, 12))
            assertEquals(inverseGreen, at(png, 38))
            assertEquals(128, Color.alpha(at(png, 52)))
            assertEquals(0, Color.alpha(at(png, 60)))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == programmed.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == reordered.document }

            fun stack(native: JSONObject) = native.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
            val native = ProStore.encode(reordered.document)
            val encoded = JSONObject(native)
            assertEquals(53, encoded.getInt("version"))
            assertEquals(4, stack(encoded).getInt("version"))
            assertEquals(native, ProStore.encode(requireNotNull(ProStore.decode(native))))
            val owner = requireNotNull(reordered.layer.effectOwner())
            val oldRange = ProEffectBrightnessRange(12, 230, 3)
            val luma = first.copy(brightnessRange = oldRange)
            val lumaOnly = reordered.document.copy(layers = listOf(reordered.layer.copy(effectStack =
                ProEffectStack(owner, listOf(luma, first.copy(id = second.id))))))
            val old = ProStore.encode(lumaOnly)
            assertEquals(47, JSONObject(old).getInt("version"))
            assertEquals(3, stack(JSONObject(old)).getInt("version"))
            assertEquals(old, ProStore.encode(requireNotNull(ProStore.decode(old))))
            val mixed = reordered.document.copy(layers = listOf(reordered.layer.copy(effectStack =
                ProEffectStack(owner, listOf(reordered.effects.first(), luma)))))
            val mixedNative = ProStore.encode(mixed)
            assertEquals(mixed, ProStore.decode(mixedNative))
            val mixedEffects = stack(JSONObject(mixedNative)).getJSONArray("instances")
            assertEquals("RED", mixedEffects.getJSONObject(0).getJSONObject("brightnessRange").getString("channel"))
            assertFalse(mixedEffects.getJSONObject(1).getJSONObject("brightnessRange").has("channel"))
            assertNull(ProStore.decode(JSONObject(native).put("version", 52).toString()))
            assertNull(ProStore.decode(JSONObject(old).put("version", 53).toString()))
            val oldNested = JSONObject(native)
            stack(oldNested).put("version", 3)
            assertNull(ProStore.decode(oldNested.toString()))
            for (channel in listOf("BRIGHTNESS", "UNKNOWN")) {
                val bad = JSONObject(native)
                stack(bad).getJSONArray("instances").getJSONObject(0).getJSONObject("brightnessRange")
                    .put("channel", channel)
                assertNull(ProStore.decode(bad.toString()))
            }
            val missingChannel = JSONObject(native)
            stack(missingChannel).getJSONArray("instances").getJSONObject(0).getJSONObject("brightnessRange")
                .remove("channel")
            assertNull(ProStore.decode(missingChannel.toString()))

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(work.name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == work.name }
            val written = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(reordered.document, written.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(work.name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == reordered.document && work.session.value.saveTarget.savedRef == written.project
            }
            assertArrayEquals(png, exportPng(work, owned, chooseFormat = true))
            openEffects()
            select(second.id)
            tag("pro-effects-brightness-open")
            rule.onNodeWithTag("pro-effects-range-channel-red").assertIsSelected()
            tag("pro-effects-brightness-cancel")
            assertArrayEquals(originalSource, bytes(work.photo))
        }

    @Test fun selectedEffectMaskViewsShowOnlyThatPhotoCoverageAndLeaveOrdinaryPngUntouched() =
        withWork { work, owned ->
            fun id(index: Int) = "316f6a0c-c083-4338-ace3-" + index.toString().padStart(12, '0')
            val sourceBytes = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(sourceBytes).joinToString("") { "%02x".format(it) },
                sourceBytes.size.toLong(), size
            )
            val photo = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Inspect input", layerId = id(1), scale = .75f,
                    opacity = .5f), size, placementId = id(2)
            )
            val photoMask = ProPaintedMask(id(3), id(1), id(2), source, ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .08f, 0)
            )))
            val leftMask = ProPaintedEffectMask(id(4), id(5), id(1), id(2), source, ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(.25f, .50f)), .10f, 0),
                ProMaskStroke(listOf(ProMaskPoint(.50f, .28f)), .08f, 96)
            )))
            val rightMask = ProPaintedEffectMask(id(6), id(7), id(1), id(2), source, ProMaskCoverage(listOf(
                ProMaskStroke(listOf(ProMaskPoint(.75f, .50f)), .10f, 0)
            )))
            val invert = ProEffectInstance(id(5), ProPixelEffect.INVERT, strength = 191,
                maskId = leftMask.id, paintedMask = leftMask)
            val threshold = ProEffectInstance(id(7), ProPixelEffect.THRESHOLD, amount = .75f,
                maskId = rightMask.id, paintedMask = rightMask)
            val initial = ProDocument(listOf(photo.copy(paintedMask = photoMask,
                effectStack = ProEffectStack(requireNotNull(photo.effectOwner()), listOf(invert, threshold)))),
                background = ProBackground.BLACK, canvasSize = size)
            assertTrue(ProStore.save(work.context, work.name, initial))

            fun openNamed() {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == initial && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun selectEffect(id: String) {
                rule.onNodeWithTag("pro-effects-order").performScrollTo().assertIsDisplayed()
                tag("pro-effect-instance-$id")
                tag("pro-effect-mask-open")
                rule.onNodeWithTag("pro-effect-mask-view-composite").performScrollTo()
                    .assertIsDisplayed().assertIsSelected()
            }
            fun gray(value: Int) = Color.rgb(value, value, value)
            fun left() = canvasPixel(.3125f, .50f)
            fun right() = canvasPixel(.6875f, .50f)
            fun openStack() {
                rule.openProTool("Effects")
                tag("pro-ordered-effects-open")
            }

            openNamed()
            val baseline = exportPng(work, owned, chooseFormat = true)
            assertEquals(Color.BLACK, baseline[32 * EDGE + 20])
            assertTrue(Color.red(baseline[32 * EDGE + 44]) in 62..65)
            openStack()
            selectEffect(invert.id)
            val before = snapshot(work)
            rule.waitUntil(15_000) { left() == Color.BLACK && Color.red(right()) in 62..65 }
            val rightComposite = right()

            tag("pro-effect-mask-view-overlay")
            rule.onNodeWithTag("pro-effect-mask-view-overlay").assertIsSelected()
            rule.waitUntil(15_000) {
                val rgb = left()
                Color.red(rgb) in 137..140 && Color.green(rgb) in 30..33 && Color.blue(rgb) in 32..36
            }
            assertEquals(rightComposite, right())
            tag("pro-effect-mask-view-mask_only")
            rule.onNodeWithTag("pro-effect-mask-view-mask_only").assertIsSelected()
            rule.waitUntil(15_000) {
                left() == Color.BLACK && right() == Color.WHITE &&
                    canvasPixel(.50f, .335f) == gray(96)
            }
            assertEquals(Color.WHITE, canvasPixel(.50f, .50f))
            assertEquals(Color.BLACK, canvasPixel(.08f, .50f))
            assertArrayEquals(baseline, exportPng(work, owned, chooseFormat = false))
            assertEquals(before.document, snapshot(work).document)
            assertEquals(before.session.history, snapshot(work).session.history)

            rule.onNodeWithContentDescription("Collapse tools", substring = false).assertIsDisplayed()
                .performTouchInput { click(center) }
            rule.onNodeWithContentDescription("Expand tools", substring = false).assertIsDisplayed()
                .performTouchInput { click(center) }
            rule.onNodeWithTag("pro-effect-mask-view-composite").performScrollTo()
                .assertIsDisplayed().assertIsSelected()
            rule.waitUntil(15_000) { right() == rightComposite }
            tag("pro-effect-mask-back")
            selectEffect(threshold.id)
            tag("pro-effect-mask-view-mask_only")
            rule.waitUntil(15_000) { left() == Color.WHITE && right() == Color.BLACK }
            assertEquals(Color.WHITE, canvasPixel(.50f, .335f))
            tag("pro-effect-mask-back")
            selectEffect(invert.id)
            rule.waitUntil(15_000) { right() == rightComposite }

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed()
            openStack()
            selectEffect(threshold.id)
            assertEquals(initial, work.document.value)
            assertArrayEquals(baseline, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(sourceBytes, bytes(work.photo))
        }

    @Test fun refinedPhotoRangeCopiesToTheSelectedFilterAndSurvivesNamedReopen() =
        withWork(sourcePixels = ::refinedRangeSource) { work, owned ->
            fun id(index: Int) = "7bad497a-e7ab-43b8-9d75-" + index.toString().padStart(12, '0')
            fun gray(level: Int) = Color.rgb(level, level, level)
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
                original.size.toLong(), size
            )
            val photo = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Range filter source", layerId = id(1)), size,
                placementId = id(2)
            )
            val selection = ProColorRangeMask.build(
                size, refinedRangeSource(), ProColorRangeSettings(tolerance = 0),
                listOf(ProColorRangePick(11, 27, ProColorRangeOperation.ADD))
            ) {}
            assertEquals(EDGE * EDGE / 2, selection.selectedPixels)
            val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
            val photoMask = ProPaintedMask(id(3), id(1), id(2), source, enabled = false,
                colorRange = selection, colorRangeRefinement = feather)
            val brush = ProMaskStroke(listOf(ProMaskPoint(.20f, .50f)), .08f, 0, hardness = 1f)
            val filterMask = ProPaintedEffectMask(id(4), id(5), id(1), id(2), source, ProMaskCoverage(listOf(brush)))
            val filter = ProEffectInstance(id(5), ProPixelEffect.INVERT, maskId = filterMask.id, paintedMask = filterMask)
            val other = ProEffectInstance(id(6), ProPixelEffect.GRAYSCALE, enabled = false)
            val initial = ProDocument(
                listOf(photo.copy(paintedMask = photoMask,
                    effectStack = ProEffectStack(requireNotNull(photo.effectOwner()), listOf(filter, other)))),
                canvasSize = size
            )
            val legacyWire = ProStore.encode(initial)
            val legacyVersion = JSONObject(legacyWire).getInt("version")
            assertEquals(initial, ProStore.decode(legacyWire))
            assertTrue(ProStore.save(work.context, work.name, initial))

            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun openStack() {
                rule.openProTool("Effects")
                tag("pro-ordered-effects-open")
            }
            fun openSelectedFilter() {
                tag("pro-effect-instance-" + filter.id)
                tag("pro-effect-mask-open")
            }
            fun filterMaskRecord(document: JSONObject) = document.getJSONArray("layers").getJSONObject(0)
                .getJSONObject("effectStack").getJSONArray("instances").getJSONObject(0).getJSONObject("filterMask")

            openNamed(initial)
            openStack()
            openSelectedFilter()
            val copyAction = "pro-effect-mask-copy-refined-range"
            val staleCopy = requireNotNull(rule.onNodeWithTag(copyAction).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val before = snapshot(work)
            tag("pro-effect-mask-back")
            tag("pro-effect-instance-" + other.id)
            rule.runOnIdle {
                staleCopy()
                assertEquals(before.document, work.document.value)
                assertEquals(before.session.history, work.session.value.history)
            }
            openSelectedFilter()
            tag(copyAction)
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.first()?.paintedMask?.refinedRange != null &&
                    work.session.value.contentRevision == before.session.contentRevision + 1L
            }
            val copied = snapshot(work)
            val authored = filterMask.copy(refinedRange = ProEffectMaskRange(selection, feather))
            assertEquals(listOf(filter.copy(paintedMask = authored), other), copied.effects)
            assertEquals(before.layer, copied.layer.copy(effectStack = before.layer.effectStack))
            assertCheckpoint(before, copied)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == copied.document }
            openStack()
            openSelectedFilter()

            tag("pro-effect-mask-view-mask_only")
            rule.waitUntil(15_000) {
                canvasPixel(.20f, .50f) == Color.BLACK && canvasPixel(.39f, .50f) == Color.WHITE &&
                    canvasPixel(.72f, .50f) == Color.BLACK
            }
            val decoded = exportPng(work, owned, chooseFormat = true)
            // Source strip values are 64 and 32. The [1, 2, 1] feather gives 191/64 coverage
            // at columns 31/32 and retains the conceal stroke wholly inside the selected strip.
            fun pixel(x: Int) = decoded[32 * EDGE + x]
            assertEquals(gray(64), pixel(13))
            assertEquals(gray(191), pixel(24))
            assertEquals(gray(159), pixel(31))
            assertEquals(gray(80), pixel(32))
            assertEquals(gray(32), pixel(45))
            option("Save project")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(work.context, work.name))
            assertEquals(copied.document, saved.content.document)
            val wire = ProStore.encode(saved.content.document)
            assertEquals(91, JSONObject(wire).getInt("version"))
            assertNull(ProStore.decode(JSONObject(wire).put("version", legacyVersion).toString()))
            assertNull(ProStore.decode(JSONObject(legacyWire).put("version", 91).toString()))
            val incomplete = JSONObject(wire)
            filterMaskRecord(incomplete).remove("colorRangeRefinement")
            assertNull(ProStore.decode(incomplete.toString()))
            val wrongOriginal = JSONObject(wire)
            filterMaskRecord(wrongOriginal).getJSONObject("source").put("sha256", "a".repeat(64))
            assertNull(ProStore.decode(wrongOriginal.toString()))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(copied.document)
            openStack()
            openSelectedFilter()
            waitText("Base · Refined photo Color range")
            assertArrayEquals(decoded, exportPng(work, owned, chooseFormat = true))

            val probe = 34.5f / EDGE
            val beforeGrow = snapshot(work)
            val applyRefinement = "pro-color-range-refine-apply"
            val refine = "pro-effect-mask-refine-range"
            fun stageGrow() {
                tag(refine)
                waitText("Refine effect range")
                rule.onNodeWithTag("pro-color-range-refine-clear").assertDoesNotExist()
                tag("pro-color-range-refine-grow")
                rule.onNodeWithTag("pro-color-range-refine-radius").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                        assertTrue(it(4f))
                    }
                waitText("Radius · 4 original px")
                rule.waitUntil(15_000) { canvasPixel(probe, .50f) == gray(223) }
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag(applyRefinement) and isEnabled()).fetchSemanticsNodes().size == 1
                }
            }

            tag("pro-effect-mask-view-mask_only")
            rule.waitUntil(15_000) { canvasPixel(probe, .50f) == Color.BLACK }
            stageGrow()
            tag("pro-color-range-refine-before")
            rule.waitUntil(15_000) { canvasPixel(probe, .50f) == gray(32) }
            rule.onNodeWithTag(applyRefinement).assertIsNotEnabled()
            tag("pro-color-range-refine-after")
            rule.waitUntil(15_000) { canvasPixel(probe, .50f) == gray(223) }
            val priorApply = requireNotNull(rule.onNodeWithTag(applyRefinement).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tag("pro-color-range-refine-cancel")
            rule.waitUntil(15_000) { canvasPixel(probe, .50f) == Color.BLACK }
            assertEquals(beforeGrow.document, work.document.value)
            assertEquals(beforeGrow.session.history, work.session.value.history)
            tag("pro-effect-mask-back")
            tag("pro-effect-instance-" + other.id)
            rule.runOnIdle { priorApply() }
            assertEquals(beforeGrow.document, work.document.value)
            assertEquals(beforeGrow.session.history, work.session.value.history)

            openSelectedFilter()
            stageGrow()
            rule.runOnIdle { priorApply() }
            rule.onNodeWithTag(applyRefinement).assertIsEnabled()
            assertEquals(beforeGrow.session.history, work.session.value.history)
            tag(applyRefinement)
            waitText("Effect range refined.")
            val grown = snapshot(work)
            val grow = ProColorRangeRefinement(ProColorRangeRefinementOperation.GROW, 4)
            val grownMask = authored.copy(refinedRange = ProEffectMaskRange(selection, grow))
            assertEquals(listOf(filter.copy(paintedMask = grownMask), other), grown.effects)
            assertEquals(beforeGrow.layer, grown.layer.copy(effectStack = beforeGrow.layer.effectStack))
            assertCheckpoint(beforeGrow, grown)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == copied.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == grown.document }

            option("Save project")
            rule.waitUntil(15_000) {
                val reopened = ProStore.loadNamed(work.context, work.name)
                reopened != null && reopened.content.document == grown.document &&
                    work.session.value.saveTarget.savedRef == reopened.project
            }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(grown.document)
            val grownPixels = exportPng(work, owned, chooseFormat = true)
            // Grow extends the effect by four original pixels past column 31.
            // The donor photo mask remains feathered and the filter's conceal stroke stays in place.
            fun grownPixel(x: Int) = grownPixels[32 * EDGE + x]
            assertEquals(gray(64), grownPixel(13))
            assertEquals(gray(191), grownPixel(24))
            assertEquals(gray(191), grownPixel(31))
            assertEquals(gray(223), grownPixel(32))
            assertEquals(gray(223), grownPixel(35))
            assertEquals(gray(32), grownPixel(36))

            val position = "pro-effect-mask-base-position"
            val fixedMask = grownMask.copy(refinedRange = requireNotNull(grownMask.refinedRange).copy(
                fixedAttachment = ProPaintedMaskAttachment(1f, ProMaskArtboardPose(.625f, .5f, 1f, 0f))
            ))
            fun openBasePosition(setX: Boolean = true, verifyReach: Boolean = false) {
                val button = rule.onNodeWithTag("$position-open").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled()
                if (verifyReach) {
                    val host = (checkNotNull(button.fetchSemanticsNode().root) as ViewRootForTest).view
                    rule.waitUntil(15_000) { rule.runOnUiThread { host.isAttachedToWindow && host.hasWindowFocus() } }
                    val node = button.fetchSemanticsNode()
                    val bounds = node.boundsInRoot
                    val origin = node.positionInRoot
                    val size = node.size
                    val deck = rule.onNodeWithTag("pro-active-deck").fetchSemanticsNode().boundsInRoot
                    val full = abs(bounds.left - origin.x) <= 1f && abs(bounds.top - origin.y) <= 1f &&
                        abs(bounds.width - size.width) <= 1f && abs(bounds.height - size.height) <= 1f &&
                        bounds.left >= deck.left - 1f && bounds.top >= deck.top - 1f &&
                        bounds.right <= deck.right + 1f && bounds.bottom <= deck.bottom + 1f
                    assertTrue("Position button is clipped after scroll. button=$bounds deck=$deck", full)
                    val view = (checkNotNull(node.root) as ViewRootForTest).view
                    val automation = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation)
                    val screenCenter = rule.runOnUiThread {
                        assertTrue("The Position host view is detached.", view.isAttachedToWindow)
                        assertTrue("The Position host window is unfocused.", view.hasWindowFocus())
                        val screenOrigin = IntArray(2).also(view::getLocationOnScreen)
                        bounds.center + Offset(screenOrigin[0].toFloat(), screenOrigin[1].toFloat())
                    }
                    val downTime = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                            screenCenter.x, screenCenter.y, 0)
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue("Android rejected the Position pointer event.",
                                automation.injectInputEvent(event, true))
                        } finally {
                            event.recycle()
                        }
                    }
                } else {
                    button.performTouchInput { click(center) }
                }
                waitText("Position filter mask base")
                if (setX) {
                    rule.onNodeWithTag("$position-x").assertIsDisplayed().performTextReplacement("62.5")
                }
            }

            openStack()
            openSelectedFilter()
            val beforePosition = snapshot(work)
            openBasePosition(verifyReach = true)
            val stalePositionApply = requireNotNull(rule.onNodeWithTag("$position-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().performClick()
            rule.onNodeWithTag("$position-apply").assertDoesNotExist()
            assertEquals(beforePosition, snapshot(work))
            tag("pro-effect-mask-back")
            tag("pro-effect-instance-" + other.id)
            rule.runOnIdle { stalePositionApply() }
            assertEquals(beforePosition.document, snapshot(work).document)
            assertEquals(beforePosition.session.history, snapshot(work).session.history)

            openSelectedFilter()
            openBasePosition()
            rule.runOnIdle { stalePositionApply() }
            assertEquals(beforePosition.document, snapshot(work).document)

            val xField = rule.onNodeWithTag("$position-x")
            val replaceX = requireNotNull(xField.fetchSemanticsNode().config[SemanticsActions.SetText].action)
            val applyBeforeInput = requireNotNull(rule.onNodeWithTag("$position-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.runOnIdle {
                // The old Apply still has a valid parsed pose until the dialog recomposes.
                assertTrue(replaceX(AnnotatedString("")))
                applyBeforeInput()
                assertEquals(beforePosition.document, work.document.value)
                assertEquals(beforePosition.session.history, work.session.value.history)
                assertEquals(beforePosition.session.contentRevision, work.session.value.contentRevision)
            }
            rule.onNodeWithTag("$position-apply").assertIsNotEnabled()
            xField.performTextReplacement("62.5")
            rule.onNodeWithTag("$position-apply").assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base fixed on the artboard.")
            val fixed = snapshot(work)
            assertCheckpoint(beforePosition, fixed)
            assertEquals(listOf(filter.copy(paintedMask = fixedMask), other), fixed.effects)
            assertEquals(beforePosition.layer, fixed.layer.copy(effectStack = beforePosition.layer.effectStack))

            fun maskPixel(column: Int) = canvasPixel((column + .5f) / EDGE, .5f)
            tag("pro-effect-mask-view-mask_only")
            rule.waitUntil(15_000) {
                maskPixel(5) == Color.BLACK && maskPixel(41) == Color.WHITE
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == beforePosition.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == fixed.document }

            val fixedWire = ProStore.encode(fixed.document)
            assertEquals(97, JSONObject(fixedWire).getInt("version"))
            assertEquals(fixed.document, ProStore.decode(fixedWire))
            assertNull(ProStore.decode(JSONObject(fixedWire).put("version", 96).toString()))
            assertNull(ProStore.decode(JSONObject(fixedWire).put("version", 99).toString()))
            val missingFixedBase = JSONObject(fixedWire)
            filterMaskRecord(missingFixedBase).remove("fixedRangeAttachment")
            assertNull(ProStore.decode(missingFixedBase.toString()))
            assertFalse(ProMath.valid(fixed.document.copy(layers = listOf(
                fixed.layer.copy(edits = fixed.layer.edits.copy(quarterTurns = 1))
            ))))

            rule.openProTool("Transform")
            rule.onNodeWithTag("pro-advanced-transform-open").assertDoesNotExist()
            val transformValue = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
            tapText("X", scroll = true)
            val beforeMove = snapshot(work)
            assertEquals(fixed.document, beforeMove.document)
            rule.onNode(transformValue).assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(.75f))
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().x == .75f }
            val moved = snapshot(work)
            assertCheckpoint(beforeMove, moved)
            assertEquals(fixed.layer.copy(x = .75f), moved.layer)
            option("Save project")
            rule.waitUntil(15_000) {
                val reopened = ProStore.loadNamed(work.context, work.name)
                reopened != null && reopened.content.document == moved.document &&
                    work.session.value.saveTarget.savedRef == reopened.project
            }

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(moved.document)
            openStack()
            openSelectedFilter()
            tag("pro-effect-mask-view-mask_only")
            rule.waitUntil(15_000) {
                maskPixel(22) == Color.WHITE && maskPixel(29) == Color.BLACK && maskPixel(48) == Color.BLACK
            }
            val beforeLink = snapshot(work)
            openBasePosition(setX = false)
            rule.onNodeWithTag("$position-link").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base linked to the photo.")
            val linked = snapshot(work)
            assertCheckpoint(beforeLink, linked)
            assertEquals(listOf(filter.copy(paintedMask = grownMask), other), linked.effects)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == moved.document }

            val movedPixels = exportPng(work, owned, chooseFormat = true)
            // The photo and its conceal stroke moved 16 pixels. The copied base stayed at +8.
            assertEquals(gray(191), movedPixels[32 * EDGE + 22])
            assertEquals(gray(64), movedPixels[32 * EDGE + 29])
            assertEquals(gray(191), movedPixels[32 * EDGE + 40])
            assertEquals(gray(32), movedPixels[32 * EDGE + 48])

            rule.openProTool("Transform")
            tapText("Center on canvas", scroll = true)
            rule.waitUntil(15_000) { work.document.value == fixed.document }
            tapText("Rotate", scroll = true)
            val beforeTurn = snapshot(work)
            rule.onNode(transformValue).assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(90f))
            }
            rule.waitUntil(15_000) { work.document.value.layers.single().rotationDegrees == 90f }
            val turned = snapshot(work)
            assertCheckpoint(beforeTurn, turned)
            assertEquals(fixed.layer.copy(rotationDegrees = 90f), turned.layer)

            val turnedWire = ProStore.encode(turned.document)
            assertEquals(99, JSONObject(turnedWire).getInt("version"))
            assertEquals(turned.document, ProStore.decode(turnedWire))
            assertNull(ProStore.decode(JSONObject(turnedWire).put("version", 97).toString()))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == fixed.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == turned.document }

            option("Save project")
            rule.waitUntil(15_000) {
                val reopened = ProStore.loadNamed(work.context, work.name)
                reopened != null && reopened.content.document == turned.document &&
                    work.session.value.saveTarget.savedRef == reopened.project
            }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(turned.document)
            openStack()
            openSelectedFilter()
            tag("pro-effect-mask-view-mask_only")
            fun turnedMaskPixel(x: Int, y: Int) = canvasPixel((x + .5f) / EDGE, (y + .5f) / EDGE)
            rule.waitUntil(15_000) {
                turnedMaskPixel(32, 13) == Color.BLACK && turnedMaskPixel(32, 24) == Color.WHITE &&
                    turnedMaskPixel(48, 24) == Color.BLACK && turnedMaskPixel(32, 52) == Color.WHITE
            }
            val turnedPixels = exportPng(work, owned, chooseFormat = true)
            fun turnedPixel(x: Int, y: Int) = turnedPixels[y * EDGE + x]
            // Rotation makes the source split horizontal and turns the conceal stroke to (32, 13).
            // The grown Filter base still spans artboard columns 8 through 43.
            assertEquals(gray(64), turnedPixel(32, 13))
            assertEquals(gray(191), turnedPixel(32, 24))
            assertEquals(gray(64), turnedPixel(48, 24))
            assertEquals(gray(223), turnedPixel(32, 52))

            rule.openProTool("Transform")
            tapText("Rotate", scroll = true)
            rule.onNode(transformValue).assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(0f))
            }
            rule.waitUntil(15_000) { work.document.value == fixed.document }
            openStack()
            openSelectedFilter()
            val beforeBaseTurn = snapshot(work)
            fun enterBaseRotation(value: String) {
                rule.onNodeWithTag("$position-rotation").performScrollTo().assertIsDisplayed().performTextReplacement(value)
            }
            openBasePosition(setX = false)
            enterBaseRotation("181")
            rule.onNodeWithTag("$position-apply").assertIsNotEnabled()
            enterBaseRotation("90")
            rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performClick()
            assertEquals(beforeBaseTurn, snapshot(work))

            openBasePosition(setX = false)
            enterBaseRotation("90")
            rule.onNodeWithTag("$position-apply").assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base fixed on the artboard.")
            val baseTurn = snapshot(work)
            val fixedRange = requireNotNull(fixedMask.refinedRange)
            val originalBase = requireNotNull(fixedRange.fixedAttachment)
            val rotatedMask = fixedMask.copy(refinedRange = fixedRange.copy(
                fixedAttachment = originalBase.copy(mask = originalBase.mask.copy(rotationDegrees = 90f))
            ))
            assertCheckpoint(beforeBaseTurn, baseTurn)
            assertEquals(listOf(filter.copy(paintedMask = rotatedMask), other), baseTurn.effects)
            assertEquals(beforeBaseTurn.layer, baseTurn.layer.copy(effectStack = beforeBaseTurn.layer.effectStack))
            val baseTurnWire = ProStore.encode(baseTurn.document)
            assertEquals(99, JSONObject(baseTurnWire).getInt("version"))
            assertEquals(baseTurn.document, ProStore.decode(baseTurnWire))
            assertNull(ProStore.decode(JSONObject(baseTurnWire).put("version", 97).toString()))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == fixed.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == baseTurn.document }

            option("Save project")
            rule.waitUntil(15_000) {
                val reopened = ProStore.loadNamed(work.context, work.name)
                reopened != null && reopened.content.document == baseTurn.document &&
                    work.session.value.saveTarget.savedRef == reopened.project
            }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(baseTurn.document)
            val baseTurnPixels = exportPng(work, owned, chooseFormat = true)
            fun baseTurnPixel(x: Int, y: Int) = baseTurnPixels[y * EDGE + x]
            // The fixed base turns about (40, 32). The source, its vertical split and the
            // previously painted conceal stroke at (13, 32) keep their original coordinates.
            assertEquals(gray(64), baseTurnPixel(24, 48))
            assertEquals(gray(223), baseTurnPixel(48, 24))
            assertEquals(gray(64), baseTurnPixel(13, 32))
            verifyFilterLinkKeepingPosition(work, owned, baseTurnPixels,
                openMask = {
                    openStack()
                    openSelectedFilter()
                },
                openPosition = { openBasePosition(setX = false) }, openNamed = ::openNamed)
            assertArrayEquals(original, bytes(work.photo))
        }

    @Test fun refinedPhotoRangeScopesSelectedInsetBevelAndSurvivesNamedReopen() {
        fun gray(value: Int) = Color.rgb(value, value, value)
        val pixels = IntArray(EDGE * EDGE) { index ->
            when (index % EDGE) {
                in 8..9 -> gray(64)
                in 10..31 -> gray(96)
                in 32..55 -> gray(128)
                else -> Color.TRANSPARENT
            }
        }
        withWork(sourcePixels = { pixels }) { work, owned ->
            fun id(index: Int) = "a40bc437-208d-49f2-a8fd-" + index.toString().padStart(12, '0')
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(original).toHexString(), original.size.toLong(), size
            )
            val photo = ProImageGeometry.recordImport(
                ProLayer(work.photo.toString(), name = "Masked bevel source", layerId = id(1)),
                size, placementId = id(2)
            )
            val range = ProColorRangeMask.build(size, pixels, ProColorRangeSettings(tolerance = 0),
                listOf(ProColorRangePick(11, 27, ProColorRangeOperation.ADD))) {}
            assertEquals(22 * EDGE, range.selectedPixels)
            val feather = ProColorRangeRefinement(ProColorRangeRefinementOperation.FEATHER, 1)
            val photoMask = ProPaintedMask(id(3), id(1), id(2), source, enabled = false,
                colorRange = range, colorRangeRefinement = feather)
            val stroke = ProMaskStroke(listOf(ProMaskPoint(11.5f / EDGE, 18.5f / EDGE)), .045f, 0, hardness = 1f)
            val filterMask = ProPaintedEffectMask(id(4), id(5), id(1), id(2), source, ProMaskCoverage(listOf(stroke)))
            val bevel = ProEffectInstance(id(5), ProPixelEffect.NONE, amount = 1f, maskId = filterMask.id,
                paintedMask = filterMask, insetBevel = ProInsetBevel(id(2), source))
            val otherEffect = ProEffectInstance(id(6), ProPixelEffect.GRAYSCALE, enabled = false)
            val initial = ProDocument(
                listOf(photo.copy(paintedMask = photoMask,
                    effectStack = ProEffectStack(requireNotNull(photo.effectOwner()), listOf(bevel, otherEffect)))),
                background = ProBackground.TRANSPARENT, canvasSize = size
            )
            val initialWire = ProStore.encode(initial)
            assertEquals(initial, ProStore.decode(initialWire))
            assertTrue(ProStore.save(work.context, work.name, initial))

            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun openBevelMask() {
                rule.openProTool("Effects")
                tag("pro-ordered-effects-open")
                tag("pro-effect-instance-" + bevel.id)
                tag("pro-effect-mask-open")
            }

            openNamed(initial)
            val before = snapshot(work)
            openBevelMask()
            tag("pro-effect-mask-copy-refined-range")
            val featheredMask = filterMask.copy(refinedRange = ProEffectMaskRange(range, feather))
            rule.waitUntil(15_000) {
                work.document.value.layers.single().effectStack?.effects?.firstOrNull()?.paintedMask == featheredMask
            }
            val copied = snapshot(work)
            assertEquals(listOf(bevel.copy(paintedMask = featheredMask), otherEffect), copied.effects)
            assertEquals(photoMask, copied.layer.paintedMask)
            assertCheckpoint(before, copied)

            val refine = "pro-effect-mask-refine-range"
            val apply = "pro-color-range-refine-apply"
            fun stageGrow() {
                tag(refine)
                waitText("Refine effect range")
                tag("pro-color-range-refine-grow")
                rule.onNodeWithTag("pro-color-range-refine-radius").performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) {
                        assertTrue(it(2f))
                    }
                waitText("Radius · 2 original px")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag(apply) and isEnabled()).fetchSemanticsNodes().size == 1
                }
            }

            stageGrow()
            tag("pro-color-range-refine-cancel")
            assertEquals(copied.document, snapshot(work).document)
            assertEquals(copied.session.history, snapshot(work).session.history)
            stageGrow()
            tag(apply)
            waitText("Effect range refined.")
            val grown = snapshot(work)
            val grow = ProColorRangeRefinement(ProColorRangeRefinementOperation.GROW, 2)
            assertEquals(listOf(bevel.copy(paintedMask = filterMask.copy(refinedRange = ProEffectMaskRange(range, grow))),
                otherEffect), grown.effects)
            assertEquals(photoMask, grown.layer.paintedMask)
            assertCheckpoint(copied, grown)

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == copied.document }
            val feathered = exportPng(work, owned, chooseFormat = true)
            // Four native halo taps cross the left transparent edge. Full bevel raises 64 to
            // 131 at column 9, while one quarter feather coverage raises it only to 81.
            val edge = 32 * EDGE + 9
            assertEquals(gray(81), feathered[edge])
            assertEquals(gray(124), feathered[32 * EDGE + 11])
            assertEquals(gray(96), feathered[18 * EDGE + 11])
            assertEquals(gray(128), feathered[32 * EDGE + 52])
            assertEquals(Color.TRANSPARENT, feathered[32 * EDGE + 7])
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == grown.document }
            val grownPixels = exportPng(work, owned, chooseFormat = false)
            assertEquals(gray(131), grownPixels[edge])
            assertEquals(gray(96), grownPixels[18 * EDGE + 11])
            assertEquals(gray(128), grownPixels[32 * EDGE + 52])
            for (index in pixels.indices) assertEquals(Color.alpha(pixels[index]), Color.alpha(grownPixels[index]))

            option("Save project")
            rule.waitUntil(15_000) {
                val named = ProStore.loadNamed(work.context, work.name)
                named != null && named.content.document == grown.document &&
                    work.session.value.saveTarget.savedRef == named.project
            }
            val wire = ProStore.encode(grown.document)
            assertEquals(129, JSONObject(wire).getInt("version"))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 128).toString()))
            assertNull(ProStore.decode(JSONObject(initialWire).put("version", 129).toString()))
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(grown.document)
            openBevelMask()
            tag(refine)
            waitText("Radius · 2 original px")
            tag("pro-color-range-refine-cancel")
            assertEquals(grown.document, snapshot(work).document)
            assertArrayEquals(grownPixels, exportPng(work, owned, chooseFormat = true))
            assertArrayEquals(original, bytes(work.photo))
        }
    }

    @Test fun horizontalPhotoFlipKeepsTheFilterBaseFixedAndThePaintOnItsSource() =
        withWork(sourcePixels = ::refinedRangeSource) { work, owned ->
            fun id(index: Int) = "4c7e2200-0000-4000-8000-" + index.toString().padStart(12, '0')
            fun gray(value: Int) = Color.rgb(value, value, value)
            val original = bytes(work.photo)
            val size = ProPixelSize(EDGE, EDGE)
            val source = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
                original.size.toLong(), size
            )
            val photo = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), name = "Filter flip",
                layerId = id(1)), size, placementId = id(2))
            val range = ProColorRangeMask.build(size, refinedRangeSource(), ProColorRangeSettings(tolerance = 0),
                listOf(ProColorRangePick(10, 28, ProColorRangeOperation.ADD))) {}
            val anchor = ProPaintedMaskAttachment(1f, ProMaskArtboardPose.photo(photo))
            val fixed = ProEffectMaskRange(range, ProColorRangeRefinement(ProColorRangeRefinementOperation.GROW, 1), anchor)
            val conceal = ProMaskStroke(listOf(ProMaskPoint(45.5f / EDGE, .5f)), .08f, 0, hardness = 1f)
            val mask = ProPaintedEffectMask(id(3), id(4), id(1), id(2), source, ProMaskCoverage(listOf(conceal)), fixed)
            val filter = ProEffectInstance(id(4), ProPixelEffect.INVERT, maskId = mask.id, paintedMask = mask)
            val other = ProEffectInstance(id(5), ProPixelEffect.GRAYSCALE, enabled = false)
            val stack = ProEffectStack(requireNotNull(photo.effectOwner()), listOf(filter, other))
            val initialLayer = photo.copy(effectStack = stack)
            val initial = ProDocument(listOf(initialLayer), canvasSize = size)

            fun record(wire: JSONObject) = wire.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
                .getJSONArray("instances").getJSONObject(0).getJSONObject("filterMask")
            fun openNamed(expected: ProDocument) {
                option("Open project…")
                tapText(work.name, scroll = true)
                rule.waitUntil(15_000) {
                    work.document.value == expected && work.session.value.saveTarget.savedRef?.name == work.name
                }
                waitForEditableCanvas()
            }
            fun openMask() {
                rule.openProTool("Effects")
                tag("pro-ordered-effects-open")
                tag("pro-effect-instance-" + filter.id)
                tag("pro-effect-mask-open")
            }
            fun maskRow(vararg samples: Pair<Int, Int>) {
                tag("pro-effect-mask-view-mask_only")
                rule.waitUntil(15_000) {
                    samples.all { (x, expected) -> canvasPixel((x + .5f) / EDGE, .5f) == expected }
                }
            }
            fun sample(pixels: IntArray, x: Int) = pixels[32 * EDGE + x]
            val originalWire = ProStore.encode(initial)
            assertEquals(97, JSONObject(originalWire).getInt("version"))
            assertFalse(record(JSONObject(originalWire)).has("fixedRangeMirrored"))
            assertEquals(originalWire, ProStore.encode(requireNotNull(ProStore.decode(originalWire))))
            val shadow = ProEffectInstance(id(7), ProPixelEffect.NONE, amount = ProGroupShadow.amount(2),
                groupShadow = true, groupShadowSoftness = 1)
            val group = ProLayerNode.Group(id(6), "Soft shadow", listOf(ProLayerNode.Layer(id(1))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(6)), listOf(shadow)))
            val softWire = ProStore.encode(initial.withLayerTree(ProLayerTree(listOf(group))))
            assertEquals(98, JSONObject(softWire).getInt("version"))
            assertEquals(softWire, ProStore.encode(requireNotNull(ProStore.decode(softWire))))
            val turned = initial.copy(layers = listOf(initialLayer.copy(rotationDegrees = 90f)))
            val rotatedWire = ProStore.encode(turned)
            assertEquals(99, JSONObject(rotatedWire).getInt("version"))
            assertEquals(rotatedWire, ProStore.encode(requireNotNull(ProStore.decode(rotatedWire))))
            assertNull(ProStore.decode(JSONObject(originalWire).put("version", 100).toString()))
            assertTrue(ProStore.save(work.context, work.name, initial))

            openNamed(initial)
            rule.openProTool("Transform")
            val flip = "pro-transform-filter-photo-flip-x"
            val staleFlip = requireNotNull(rule.onNodeWithTag(flip).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.openProTool("Layers")
            val away = snapshot(work)
            rule.runOnIdle { staleFlip() }
            assertEquals(away, snapshot(work))
            rule.openProTool("Transform")
            val before = snapshot(work)
            rule.runOnIdle { staleFlip() }
            assertEquals(before, snapshot(work))
            tag(flip)
            val flippedLayer = initialLayer.copy(edits = initialLayer.edits.copy(mirrored = true))
            val flipped = initial.copy(layers = listOf(flippedLayer))
            rule.waitUntil(15_000) { work.document.value == flipped }
            assertCheckpoint(before, snapshot(work))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == initial }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == flipped }
            val flippedWire = ProStore.encode(flipped)
            assertEquals(100, JSONObject(flippedWire).getInt("version"))
            assertFalse(record(JSONObject(flippedWire)).has("fixedRangeMirrored"))
            for (prior in 97..99) assertNull(ProStore.decode(JSONObject(flippedWire).put("version", prior).toString()))
            assertEquals(flipped, ProStore.decode(flippedWire))
            val rotatedFlip = flipped.copy(layers = listOf(flippedLayer.copy(rotationDegrees = 90f)))
            val rotatedFlipWire = ProStore.encode(rotatedFlip)
            assertEquals(100, JSONObject(rotatedFlipWire).getInt("version"))
            assertEquals(rotatedFlip, ProStore.decode(rotatedFlipWire))
            assertNull(ProStore.decode(JSONObject(rotatedFlipWire).put("version", 99).toString()))

            val sibling = ProImageGeometry.recordImport(ProLayer(work.photo.toString(), layerId = id(8)),
                size, placementId = id(9)).copy(paintedMask = ProPaintedMask(id(10), id(8), id(9), source, density = 73))
            for (previous in listOf(turned, rotatedFlip)) {
                val mixed = previous.copy(layers = previous.layers + sibling)
                val mixedWire = ProStore.encode(mixed)
                assertEquals(101, JSONObject(mixedWire).getInt("version"))
                assertEquals(mixed, ProStore.decode(mixedWire))
            }

            openMask()
            // The copied left half stays fixed. The user's conceal dab moves from source x=45 to x=18.
            maskRow(10 to Color.WHITE, 18 to Color.BLACK, 45 to Color.BLACK)
            val exported = exportPng(work, owned, chooseFormat = true)
            assertEquals(gray(223), sample(exported, 10))
            assertEquals(gray(32), sample(exported, 18))
            assertEquals(gray(64), sample(exported, 45))

            val position = "pro-effect-mask-base-position"
            tag("$position-open")
            rule.onNodeWithTag("$position-link").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base linked to the photo.")
            maskRow(10 to Color.BLACK, 45 to Color.WHITE)
            val linkedPixels = exportPng(work, owned, chooseFormat = false)
            val linked = snapshot(work)
            tag("$position-open")
            rule.onNodeWithTag("$position-apply").assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base fixed on the artboard.")
            assertCheckpoint(linked, snapshot(work))
            val refixed = fixed.copy(fixedBaseMirrored = true)
            val refixedStack = requireNotNull(stack.replace(filter.copy(paintedMask = mask.copy(refinedRange = refixed))))
            val anchored = flipped.copy(layers = listOf(flippedLayer.copy(effectStack = refixedStack)))
            assertEquals(anchored, work.document.value)
            assertArrayEquals(linkedPixels, exportPng(work, owned, chooseFormat = false))
            assertEquals(fixed.copy(fixedAttachment = null),
                refixed.linkKeepingPosition(anchored.layers.single(), 1f))

            tag("$position-open")
            rule.onNodeWithTag("$position-x").assertIsDisplayed().performTextReplacement("62.5")
            rule.onNodeWithTag("$position-rotation").performScrollTo().assertIsDisplayed().performTextReplacement("90")
            rule.onNodeWithTag("$position-apply").assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base fixed on the artboard.")
            val offset = snapshot(work)
            val offsetRange = requireNotNull(offset.effects.first().paintedMask?.refinedRange)
            val offsetFixed = requireNotNull(offsetRange.fixedAttachment)
            assertTrue(offsetRange.fixedBaseMirrored)
            assertEquals(ProMaskArtboardPose(.625f, .5f, 1f, 90f), offsetFixed.mask)
            val offsetPixels = exportPng(work, owned, chooseFormat = false)

            tag("$position-open")
            rule.onNodeWithTag("$position-keep-position").performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Filter mask base linked without moving.")
            val relinked = snapshot(work)
            assertCheckpoint(offset, relinked)
            val linkedRange = requireNotNull(relinked.effects.first().paintedMask?.refinedRange)
            val linkedAttachment = requireNotNull(linkedRange.fixedAttachment)
            assertFalse(linkedRange.fixedBaseMirrored)
            assertTrue(linkedAttachment.linked)
            assertEquals(ProMaskArtboardPose(.375f, .5f, 1f, -90f), linkedAttachment.mask)
            assertEquals(offsetFixed.mask, linkedAttachment.resolve(relinked.layer))
            assertEquals(mask.coverage, relinked.effects.first().paintedMask?.coverage)
            assertArrayEquals(offsetPixels, exportPng(work, owned, chooseFormat = false))
            val relinkedWire = ProStore.encode(relinked.document)
            assertEquals(118, JSONObject(relinkedWire).getInt("version"))
            assertEquals(relinked.document, ProStore.decode(relinkedWire))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == offset.document }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == relinked.document }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == offset.document }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == anchored }

            rule.openProTool("Transform")
            val beforeReturn = snapshot(work)
            tag(flip)
            val restoredPhoto = initial.copy(layers = listOf(initialLayer.copy(effectStack = refixedStack)))
            rule.waitUntil(15_000) { work.document.value == restoredPhoto }
            assertCheckpoint(beforeReturn, snapshot(work))
            val wire = ProStore.encode(restoredPhoto)
            assertEquals(100, JSONObject(wire).getInt("version"))
            assertEquals(true, record(JSONObject(wire)).get("fixedRangeMirrored"))
            assertEquals(restoredPhoto, ProStore.decode(wire))
            for (bad in listOf(false, "true", 1)) {
                val malformed = JSONObject(wire)
                record(malformed).put("fixedRangeMirrored", bad)
                assertNull(ProStore.decode(malformed.toString()))
            }
            val orphan = JSONObject(wire)
            record(orphan).remove("fixedRangeAttachment")
            assertNull(ProStore.decode(orphan.toString()))
            option("Save project")
            rule.waitUntil(15_000) {
                val saved = ProStore.loadNamed(work.context, work.name)
                saved != null && saved.content.document == restoredPhoto && work.session.value.saveTarget.savedRef == saved.project
            }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            openNamed(restoredPhoto)
            openMask()
            // The newly fixed right half stays put while the original photo and its painted dab return.
            maskRow(10 to Color.BLACK, 38 to Color.WHITE, 45 to Color.BLACK)
            val reopened = exportPng(work, owned, chooseFormat = true)
            assertEquals(gray(64), sample(reopened, 10))
            assertEquals(gray(223), sample(reopened, 38))
            assertEquals(gray(32), sample(reopened, 45))
            assertArrayEquals(original, bytes(work.photo))
        }

    private fun refinedRangeSource(): IntArray = IntArray(EDGE * EDGE) { index ->
        val level = if (index % EDGE < EDGE / 2) 64 else 32
        Color.rgb(level, level, level)
    }

    private fun channelRangeSource(): IntArray = IntArray(EDGE * EDGE) { index ->
        when (index % EDGE) {
            in 0..31 -> Color.rgb(200, 0, 0)
            in 32..47 -> Color.rgb(0, 60, 0)
            in 48..55 -> Color.argb(128, 200, 0, 0)
            else -> Color.TRANSPARENT
        }
    }

    private fun verifyFilterLinkKeepingPosition(
        work: Work, owned: MutableList<Uri>, fixedPixels: IntArray,
        openMask: () -> Unit, openPosition: () -> Unit, openNamed: (ProDocument) -> Unit
    ) {
        val position = "pro-effect-mask-base-position"
        val keep = rule.onNodeWithTag("$position-keep-position")
        openMask()
        val before = snapshot(work)
        val filter = before.effects.first()
        val mask = requireNotNull(filter.paintedMask)
        val range = requireNotNull(mask.refinedRange)
        val fixed = requireNotNull(range.fixedAttachment)
        val photoPose = ProMaskArtboardPose(.5f, .5f, 1f, 0f)
        assertEquals(ProMaskArtboardPose(.625f, .5f, 1f, 90f), fixed.mask)
        assertEquals(photoPose, ProMaskArtboardPose.photo(before.layer))
        val aligned = range.copy(fixedAttachment = fixed.copy(mask = photoPose))
        assertEquals(aligned.copy(fixedAttachment = null), aligned.linkKeepingPosition(before.layer, 1f))
        assertNull(range.copy(fixedBaseMirrored = true).linkKeepingPosition(before.layer, 1f))
        assertNull(range.linkKeepingPosition(before.layer.copy(edits = before.layer.edits.copy(mirrored = true)), 1f))

        openPosition()
        val staleKeep = requireNotNull(keep.performScrollTo().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val changeAngle = requireNotNull(rule.onNodeWithTag("$position-rotation")
            .fetchSemanticsNode().config[SemanticsActions.SetText].action)
        rule.runOnIdle {
            assertTrue(changeAngle(AnnotatedString("45")))
            staleKeep()
            assertEquals(before.document, work.document.value)
        }
        keep.assertIsNotEnabled()
        rule.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().performTouchInput { click(center) }
        assertEquals(before, snapshot(work))
        openPosition()
        rule.runOnIdle { staleKeep() }
        assertEquals(before, snapshot(work))
        keep.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Filter mask base linked without moving.")

        val stack = requireNotNull(before.layer.effectStack)
        val linkedMask = mask.copy(refinedRange = range.copy(fixedAttachment = fixed.copy(linkedPhoto = photoPose)))
        val linkedLayer = before.layer.copy(effectStack = requireNotNull(stack.replace(filter.copy(paintedMask = linkedMask))))
        val linked = before.document.copy(layers = listOf(linkedLayer))
        val after = snapshot(work)
        assertCheckpoint(before, after)
        assertEquals(linked, after.document)
        val wire = ProStore.encode(linked)
        assertEquals(103, JSONObject(wire).getInt("version"))
        assertEquals(linked, ProStore.decode(wire))
        for (version in 97..102) assertNull(ProStore.decode(JSONObject(wire).put("version", version).toString()))
        assertNull(ProStore.decode(JSONObject(ProStore.encode(before.document)).put("version", 103).toString()))
        val invalidMirror = JSONObject(wire)
        invalidMirror.getJSONArray("layers").getJSONObject(0).getJSONObject("effectStack")
            .getJSONArray("instances").getJSONObject(0).getJSONObject("filterMask").put("fixedRangeMirrored", true)
        assertNull(ProStore.decode(invalidMirror.toString()))
        val mirroredLayer = linkedLayer.copy(edits = linkedLayer.edits.copy(mirrored = true))
        val mirrored = linked.copy(layers = listOf(mirroredLayer))
        val mirroredWire = ProStore.encode(mirrored)
        assertEquals(118, JSONObject(mirroredWire).getInt("version"))
        assertEquals(mirrored, ProStore.decode(mirroredWire))
        for (version in 103..117) {
            assertNull(ProStore.decode(JSONObject(mirroredWire).put("version", version).toString()))
        }
        assertNull(ProStore.decode(JSONObject(wire).put("version", 118).toString()))
        val turned = requireNotNull(linkedMask.refinedRange?.fixedAttachment)
            .resolve(mirroredLayer.copy(rotationDegrees = 90f))
        assertEquals(.5f, turned.x, .00001f)
        assertEquals(.375f, turned.y, .00001f)
        assertEquals(0f, turned.rotationDegrees, .00001f)
        val bypassed = filter.copy(paintedMask = linkedMask.copy(enabled = false))
        val mixedLayer = linkedLayer.copy(paintedMask = requireNotNull(linkedLayer.paintedMask).copy(density = 91),
            effectStack = requireNotNull(stack.replace(bypassed)))
        val mixed = linked.copy(layers = listOf(mixedLayer))
        val mixedWire = ProStore.encode(mixed)
        assertEquals(103, JSONObject(mixedWire).getInt("version"))
        assertEquals(mixed, ProStore.decode(mixedWire))

        assertArrayEquals(fixedPixels, exportPng(work, owned, chooseFormat = false))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == before.document }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == linked }
        rule.openProTool("Transform")
        val flip = "pro-transform-filter-photo-flip-x"
        rule.onNodeWithTag(flip).performScrollTo().assertIsEnabled()
        tapText("X", scroll = true)
        val beforeMove = snapshot(work)
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.75f)) }
        val moved = linked.copy(layers = listOf(linkedLayer.copy(x = .75f)))
        rule.waitUntil(15_000) { work.document.value == moved }
        assertCheckpoint(beforeMove, snapshot(work))
        option("Save project")
        rule.waitUntil(15_000) {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == moved && work.session.value.saveTarget.savedRef == saved.project
        }
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(moved)
        openMask()
        tag("pro-effect-mask-view-mask_only")
        fun coverage(x: Int, y: Int) = canvasPixel((x + .5f) / EDGE, (y + .5f) / EDGE)
        rule.waitUntil(15_000) {
            coverage(20, 24) == Color.BLACK && coverage(34, 24) == Color.WHITE && coverage(29, 32) == Color.BLACK
        }
        val movedPixels = exportPng(work, owned, chooseFormat = true)
        fun gray(level: Int) = Color.rgb(level, level, level)
        // Photo moved 16 px. The rotated base now starts at x=24, and the source dab moved to x=29.
        assertEquals(gray(191), fixedPixels[24 * EDGE + 20])
        assertEquals(gray(64), movedPixels[24 * EDGE + 20])
        assertEquals(gray(191), movedPixels[24 * EDGE + 34])
        assertEquals(gray(64), movedPixels[32 * EDGE + 29])
        assertEquals(gray(223), movedPixels[24 * EDGE + 48])
        rule.openProTool("Transform")
        tapText("Center on canvas", scroll = true)
        rule.waitUntil(15_000) { work.document.value == linked }
        assertArrayEquals(fixedPixels, exportPng(work, owned, chooseFormat = false))

        val beforeFlip = snapshot(work)
        tag(flip)
        rule.waitUntil(15_000) { work.document.value == mirrored }
        assertCheckpoint(beforeFlip, snapshot(work))
        val reflected = IntArray(fixedPixels.size) { index ->
            fixedPixels[index / EDGE * EDGE + EDGE - 1 - index % EDGE]
        }
        assertArrayEquals(reflected, exportPng(work, owned, chooseFormat = false))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == linked }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == mirrored }
        option("Save project")
        rule.waitUntil(15_000) {
            val saved = ProStore.loadNamed(work.context, work.name)
            saved != null && saved.content.document == mirrored && work.session.value.saveTarget.savedRef == saved.project
        }
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        openNamed(mirrored)
        assertArrayEquals(reflected, exportPng(work, owned, chooseFormat = true))
    }

    private fun brightnessSource(): IntArray = IntArray(EDGE * EDGE) { index ->
        val brightness = when (index % EDGE) {
            in 0..8 -> 32
            in 9..17 -> 64
            in 18..26 -> 96
            in 27..35 -> 128
            in 36..44 -> 160
            in 45..53 -> 192
            else -> 224
        }
        Color.rgb(brightness, brightness, brightness)
    }

    private fun assertCheckpoint(before: Snapshot, after: Snapshot) {
        assertEquals(before.session.history.undo.size + 1, after.session.history.undo.size)
        assertEquals(before.document, after.session.history.undo.last().document)
        assertEquals(before.session.contentRevision + 1L, after.session.contentRevision)
        assertEquals(before.session.sourceRevision, after.session.sourceRevision)
    }

    private fun tapCanvas(x: Float, y: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + Offset((x - .5f) * edge, (y - .5f) * edge))
        }
    }

    private fun tag(id: String) =
        rule.onNodeWithTag(id).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun canvasPixel(x: Float, y: Float): Int {
        val image = canvas.captureToImage()
        val edge = minOf(image.width, image.height).toFloat()
        val pixelX = (image.width / 2f + (x - .5f) * edge).toInt()
        val pixelY = (image.height / 2f + (y - .5f) * edge).toInt()
        return image.toPixelMap()[pixelX, pixelY].toArgb()
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

    private fun snapshot(work: Work) = rule.runOnIdle { Snapshot(work.document.value, work.session.value) }

    private fun drawStroke(x0: Float, y0: Float, x1: Float, y1: Float) {
        canvas.performTouchInput {
            val edge = minOf(width, height).toFloat()
            swipe(center + Offset((x0 - .5f) * edge, (y0 - .5f) * edge),
                center + Offset((x1 - .5f) * edge, (y1 - .5f) * edge), durationMillis = 350)
        }
    }

    private fun waitForEditableCanvas() = rule.waitUntil(15_000) {
        rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun exportPng(work: Work, owned: MutableList<Uri>, chooseFormat: Boolean): IntArray {
        val output = media("output") { it.write(byteArrayOf(31, 47, 59, 71)) }.also { owned += it }
        rule.runOnIdle { work.output = output }
        option("Export image…")
        if (chooseFormat) {
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
        }
        tapText("Save PNG")
        rule.waitUntil(15_000) {
            val png = bytes(output)
            png.size > PNG_END.size && png.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null
        }
        waitText("Exported 64 × 64.", substring = true)
        val image = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(EDGE, image.width)
            assertEquals(EDGE, image.height)
            return IntArray(EDGE * EDGE).also { image.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE) }
        } finally {
            image.recycle()
        }
    }

    private fun withWork(sourcePixels: (() -> IntArray)? = null, test: (Work, MutableList<Uri>) -> Unit) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-painted-effect-mask-gesture-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var fixture: Work? = null
        try {
            val photo = media("source") { out ->
                val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = sourcePixels?.invoke()
                    if (pixels == null) bitmap.eraseColor(Color.rgb(128, 128, 128))
                    else bitmap.setPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally {
                    bitmap.recycle()
                }
            }.also { owned += it }
            val current = Work(context, photo, "Effect mask " + System.nanoTime().toString().takeLast(10))
            val picker = picker(current)
            fixture = current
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
        } finally {
            fixture?.let { current ->
                rule.runOnIdle { current.mounted.value = false }
                rule.waitForIdle()
                ProStore.delete(context, current.name)
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-painted-effect-mask-$role-${System.nanoTime()}.png")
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
            resolver.delete(uri, null, null)
            throw problem
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun picker(work: Work): ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val uri = when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check((input as PickVisualMediaRequest).mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly)
                        work.pickedPhotos++
                        work.photo
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                        work.outputPickers++
                        requireNotNull(work.output)
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private companion object {
        const val EDGE = 64
        val PRE_THRESHOLD = Color.rgb(127, 127, 127)
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
