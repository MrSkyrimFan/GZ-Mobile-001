package com.greenezone.gzphotoeditor

import android.app.Activity
import android.app.Instrumentation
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AndroidProEffectActionRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver

    private class Work(source: ProDocument) {
        val document = mutableStateOf(source)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = source, resetDocument = source))
        val mounted = mutableStateOf(true)
    }

    @Test
    fun savedOrderedActionReplaysAcrossAnotherNamedDocumentWithExactTargetsPixelsAndSingleUndo() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-effect-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(76, 62, 90))
            val midUri = source(owned, Color.rgb(128, 128, 128))
            val darkUri = source(owned, Color.rgb(17, 17, 17))
            val originals = mapOf(donorUri to bytes(donorUri), midUri to bytes(midUri), darkUri to bytes(darkUri))
            val artboard = ProPixelSize(64, 64)
            val donor = image(1, "Donor photo", donorUri, .5f, .8f).copy(opacity = .5f)
            val invert = ProEffectInstance(id(11), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, .75f)
            val donorDoc = ProDocument(listOf(donor.copy(effectStack = ProEffectStack(requireNotNull(donor.effectOwner()),
                listOf(invert, threshold)))), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            val mid = image(2, "Midtones", midUri, .25f, .375f)
            val dark = image(3, "Shadows", darkUri, .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Unselected marker", layerId = id(4),
                x = .5f, y = .15f, scale = .5f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)
                ))))
            val destination = ProDocument(listOf(mid, dark, marker), background = ProBackground.TRANSPARENT, canvasSize = artboard)
            assertTrue(ProStore.save(storage, "Independent action target", destination))
            val work = Work(donorDoc)
            route = work
            val unknownDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val opaque = File(unknownDirectory, id(70) + ".json")
            val opaqueBytes = JSONObject().put("version", 1).put("id", id(70))
                .put("name", "Future geometry action")
                .put("steps", JSONArray().put(JSONObject().put("type", "perspective"))).toString().toByteArray(Charsets.UTF_8)
            opaque.writeBytes(opaqueBytes)

            mount(work, storage)
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            waitText("Saved actions")
            tag("pro-effect-action-${id(70)}")
            waitText("Step 1 · Ordered effects: This saved action contains an unsupported step.")
            tag("pro-effect-action-save-open")
            waitText("Save effect action")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Studio contrast")
            touch("Save action")
            waitText("These layers already use these ordered effects.")
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(listOf(ProPortableEffect.from(invert), ProPortableEffect.from(threshold)), (action.pattern as ProEffectActionPattern).effects)
            assertEquals(ProEffectScope.LAYER_CONTENT, action.pattern.scope)
            val savedBytes = File(unknownDirectory, action.id + ".json").readText(Charsets.UTF_8)
            assertFalse(savedBytes.contains(donorUri.toString()))
            assertFalse(savedBytes.contains(invert.id))
            assertFalse(savedBytes.contains(threshold.id))
            assertArrayEquals(opaqueBytes, opaque.readBytes())
            assertEquals(donorDoc, rule.runOnIdle { work.document.value })
            tag("pro-photo-opacity-action-save-open")
            waitText("Save photo opacity action")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Half photo opacity")
            touch("Save action")
            waitText("This photo already uses this opacity.")
            val opacityAction = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.action.name == "Half photo opacity" }.action
            assertEquals(ProPhotoOpacityActionPattern(.5f), opacityAction.pattern)
            val largeArtboard = ProPixelSize(2_304, 2_304)
            val clipped = destination.copy(
                canvasSize = largeArtboard,
                layers = listOf(mid, dark.copy(opacity = 0f)),
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3), clippingBase = id(2))))
            )
            assertTrue(ProMath.valid(clipped))
            assertTrue(ProRaster.supportsGroupComposition(clipped, largeArtboard))
            assertEquals(ProActionPreflight.Declined("The resulting photo opacity exceeds the group rendering budget."),
                ProEffectActions.preflight(clipped, setOf(id(3)), opacityAction))
            assertEquals(0f, clipped.layers.last().opacity, 0f)
            val opacityWire = File(unknownDirectory, opacityAction.id + ".json").readText(Charsets.UTF_8)
            assertEquals("""{"version":5,"id":"${opacityAction.id}","name":"Half photo opacity","steps":[{"type":"setPhotoOpacity","opacityBits":1056964608}]}""",
                opacityWire)
            assertTrue(runCatching {
                ProActionCodec.decode(JSONObject(opacityWire).put("version", 4), opacityAction.id)
            }.isFailure)
            assertEquals(donorDoc, rule.runOnIdle { work.document.value })
            touch("Close")

            option("Open project…")
            touch("Independent action target", scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(listOf(Color.rgb(128, 128, 128), Color.rgb(17, 17, 17), Color.BLUE),
                samples(storage, destination))

            selectBoth()
            tag("pro-effect-actions-multi")
            waitText("Saved actions")
            tag("pro-effect-action-${action.id}")
            waitText("Replace ordered effects on 2 of 2 selected layers.")
            waitText("Midtones · 0 → 2 effects")
            waitText("Shadows · 0 → 2 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val result = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, result.second.undo.size)
            assertEquals(destination, result.second.undo.last().document)
            assertSame(before.first.layers.last(), result.first.layers.last())
            assertEquals(destination.layers.take(2), result.first.layers.take(2).map { it.copy(effectStack = null) })
            val authored = result.first.layers.take(2).flatMap { requireNotNull(it.effectStack).effects }
            assertEquals(4, authored.map { it.id }.toSet().size)
            assertTrue(authored.none { it.id == invert.id || it.id == threshold.id || it.maskId != null })
            assertEquals(listOf(Color.BLACK, Color.WHITE, Color.BLUE), samples(storage, result.first))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            assertEquals(listOf(Color.rgb(128, 128, 128), Color.rgb(17, 17, 17), Color.BLUE),
                samples(storage, rule.runOnIdle { work.document.value }))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == result.first }
            val redoHistory = rule.runOnIdle { work.session.value.history }
            selectBoth()
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("These layers already use these ordered effects.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            touch("Close")
            assertEquals(redoHistory, rule.runOnIdle { work.session.value.history })
            assertEquals(result.first, rule.runOnIdle { work.document.value })

            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${opacityAction.id}")
            waitText("Set opacity on 2 of 2 selected photos.")
            waitText("Midtones · 100% → 50%")
            waitText("Shadows · 100% → 50%")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val lowered = result.first.copy(layers = result.first.layers.mapIndexed { index, layer ->
                if (index < 2) layer.copy(opacity = .5f) else layer
            })
            val opacityHistory = rule.runOnIdle { work.session.value.history }
            assertEquals(lowered, rule.runOnIdle { work.document.value })
            assertEquals(redoHistory.undo.size + 1, opacityHistory.undo.size)
            assertEquals(result.first, opacityHistory.undo.last().document)
            val expected = listOf(Color.argb(128, 0, 0, 0), Color.argb(128, 255, 255, 255), Color.BLUE)
            assertEquals(expected, samples(storage, lowered))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == result.first }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == lowered }
            val projectName = "Replayed photo opacity"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == projectName }
            val savedTarget = rule.runOnIdle { work.session.value.saveTarget }
            assertEquals(lowered, ProStore.loadNamed(storage, projectName)?.content?.document)
            option("Open project…")
            touch(projectName, scroll = true)
            rule.waitUntil(15_000) {
                val target = work.session.value.saveTarget
                target.savedRef == savedTarget.savedRef && target.workId != savedTarget.workId
            }
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(lowered, reopened)
            assertEquals(expected, samples(storage, reopened))
            assertArrayEquals(opaqueBytes, opaque.readBytes())
            originals.forEach { (uri, source) -> assertArrayEquals(source, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun appendReviewKeepsAnOwnedMaskAndAddsEffectsAcrossTwoLayersWithUndoAndNamedOpen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-append-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val darkUri = source(owned, Color.rgb(17, 17, 17), rightColor = Color.rgb(128, 128, 128))
            val middleUri = source(owned, Color.rgb(128, 128, 128))
            val darkBytes = bytes(darkUri)
            val middleBytes = bytes(middleUri)
            val dark = image(21, "Masked photo", darkUri, .25f, .375f)
            val middle = image(22, "Second photo", middleUri, .75f, .375f)
            val invert = ProEffectInstance(id(31), ProPixelEffect.INVERT)
            val digest = MessageDigest.getInstance("SHA-256").digest(darkBytes).joinToString("") { "%02x".format(it) }
            val originalSource = ProMaskSourceRef(digest, darkBytes.size.toLong(), ProPixelSize(64, 64))
            val mask = ProPaintedEffectMask(id(32), invert.id, requireNotNull(dark.layerId),
                requireNotNull(dark.nativePlacementId), originalSource, ProMaskCoverage(listOf(
                    ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0)
                )))
            val masked = invert.copy(maskId = mask.id, paintedMask = mask)
            val first = dark.copy(effectStack = ProEffectStack(requireNotNull(dark.effectOwner()), listOf(masked)))
            val ranged = ProEffectInstance(id(33), ProPixelEffect.THRESHOLD, enabled = false,
                brightnessRange = ProEffectBrightnessRange(16, 235))
            val second = middle.copy(effectStack = ProEffectStack(requireNotNull(middle.effectOwner()), listOf(ranged)))
            val document = ProDocument(listOf(first, second), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64))
            val pattern = ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
                listOf(ProPortableEffect(ProPixelEffect.THRESHOLD, .75f, 255, true)))
            val action = library.save("Add threshold", pattern)
            val libraryFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val libraryBytes = libraryFile.readBytes()
            val work = Work(document)
            route = work
            mount(work, storage)
            val before = rule.runOnIdle { work.session.value }

            fun reviewAppend() {
                selectBoth()
                tag("pro-effect-actions-multi")
                waitText("Saved actions")
                tag("pro-effect-action-${action.id}")
                waitText("Masked photo has an owned effect mask. Its stack was kept.")
                rule.onNodeWithText("Masked photo · Step 1 · ${masked.label}").performScrollTo().assertIsDisplayed()
                rule.onNodeWithText("Second photo · Step 1 · ${ranged.label}").performScrollTo().assertIsDisplayed()
                rule.onNodeWithText("Second photo uses an effect brightness range. Its stack was kept.")
                    .performScrollTo().assertIsDisplayed()
                rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
                tag("pro-effect-action-mode-append")
                val mode = rule.onNodeWithTag("pro-effect-action-mode-append")
                mode.assertIsSelected()
                waitText("New effects run after existing effects. Existing effects and their masks are kept.")
                waitText("Append ordered effects to 2 of 2 selected layers.")
                waitText("Masked photo · 1 → 2 effects")
                waitText("Second photo · 1 → 2 effects")
            }

            assertEquals(listOf(Color.rgb(17, 17, 17), Color.rgb(238, 238, 238), Color.rgb(127, 127, 127),
                Color.rgb(128, 128, 128)), appendSamples(storage, document))
            reviewAppend()
            touch("Close")
            assertEquals(document, rule.runOnIdle { work.document.value })
            assertEquals(before.history, rule.runOnIdle { work.session.value.history })
            // Closing Saved actions leaves its exact layer selection available for another review.
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            rule.onNodeWithTag("pro-effect-action-mode-replace").assertIsSelected()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            tag("pro-effect-action-mode-append")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(document, after.history.undo.last().document)
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(document.layers, applied.layers.mapIndexed { index, layer ->
                layer.copy(effectStack = document.layers[index].effectStack)
            })
            val firstEffects = requireNotNull(applied.layers[0].effectStack).effects
            val secondEffects = requireNotNull(applied.layers[1].effectStack).effects
            assertSame(ranged, secondEffects.first())
            assertSame(masked, firstEffects.first())
            assertSame(mask, firstEffects.first().paintedMask)
            assertEquals(listOf(ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD), firstEffects.map { it.kind })
            assertEquals(pattern.effects.single(), ProPortableEffect.from(secondEffects.last()))
            assertEquals(5, setOf(invert.id, mask.id, ranged.id, firstEffects.last().id, secondEffects.last().id).size)
            // On the left, INVERT converts 17 to 238 outside the mask dab before THRESHOLD at 191,
            // making that sample white. On the right, 128 becomes 127 and remains below threshold.
            // Replacing INVERT would make both sides black; running THRESHOLD first makes both white.
            assertEquals(listOf(Color.BLACK, Color.WHITE, Color.BLACK, Color.BLACK), appendSamples(storage, applied))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == document }
            assertEquals(mask, rule.runOnIdle { work.document.value.layers[0].effectStack?.effects?.single()?.paintedMask })
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            val name = "Append protected effects"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(mask, reopened.layers[0].effectStack?.effects?.first()?.paintedMask)
            assertEquals(listOf(Color.BLACK, Color.WHITE, Color.BLACK, Color.BLACK), appendSamples(storage, reopened))
            assertArrayEquals(darkBytes, bytes(darkUri))
            assertArrayEquals(middleBytes, bytes(middleUri))
            assertArrayEquals(libraryBytes, libraryFile.readBytes())
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun savedChannelRangeActionReplaysOrderedPixelsOnIndependentNamedPhotos() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-range-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(22, 40, 61))
            val leftColor = Color.rgb(52, 70, 80)
            val rightColor = Color.rgb(80, 70, 80)
            val leftUri = source(owned, leftColor)
            val rightUri = source(owned, rightColor)
            val originals = listOf(donorUri, leftUri, rightUri).associateWith(::bytes)
            val donor = image(101, "Range donor", donorUri, .5f, .8f)
            val range = ProEffectBrightnessRange(190, 205, 0, ProEffectRangeChannel.RED)
            val invert = ProEffectInstance(id(111), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(112), ProPixelEffect.THRESHOLD, .65f, brightnessRange = range)
            val donorDoc = ProDocument(
                listOf(donor.copy(effectStack = ProEffectStack(requireNotNull(donor.effectOwner()), listOf(invert, threshold)))),
                background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64)
            )
            val destination = donorDoc.copy(layers = listOf(
                image(102, "Inside the red range", leftUri, .25f, .375f),
                image(103, "Outside the red range", rightUri, .75f, .375f)
            ))
            val targetName = "Independent range target"
            assertTrue(ProStore.save(storage, targetName, destination))
            val work = Work(donorDoc)
            route = work
            mount(work, storage)

            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Red-band contrast")
            touch("Save action")
            waitText("These layers already use these ordered effects.")
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(listOf(null, range), (action.pattern as ProEffectActionPattern).effects.map { it.brightnessRange })
            val file = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = file.readBytes()
            val wire = JSONObject(String(actionBytes, Charsets.UTF_8))
            assertEquals(2, wire.getInt("version"))
            assertEquals(action, ProActionCodec.decode(wire, action.id))
            assertFalse(wire.toString().contains(donorUri.toString()))
            assertFalse(wire.toString().contains(threshold.id))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(wire.toString()).put("version", 1), action.id) }.isFailure)
            val missingRange = JSONObject(wire.toString())
            missingRange.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(1).remove("range")
            assertTrue(runCatching { ProActionCodec.decode(missingRange, action.id) }.isFailure)
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination && work.session.value.saveTarget.savedRef != null }
            assertEquals(listOf(leftColor, rightColor, Color.TRANSPARENT), samples(storage, destination))
            selectBoth()
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("Threshold · Red 190–205")
            waitText("Replacing effects also replaces their ranges.")
            waitText("Replace ordered effects on 2 of 2 selected layers.")
            val before = rule.runOnIdle { work.session.value }
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            rule.waitUntil(15_000) {
                work.document.value.layers.all { it.effectStack?.effects?.lastOrNull()?.brightnessRange == range } &&
                    work.session.value.history.undo.size == before.history.undo.size + 1
            }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(destination, after.history.undo.last().document)
            assertEquals(destination.layers, applied.layers.map { it.copy(effectStack = null) })
            val steps = applied.layers.flatMap { requireNotNull(it.effectStack).effects }
            assertEquals(4, steps.map { it.id }.toSet().size)
            assertTrue(steps.none { it.id == invert.id || it.id == threshold.id || it.maskId != null })
            // Invert sends the left red sample to 203, which enters the range and becomes white.
            // The right red sample lands at 175, keeping the inverted color outside the range.
            val expected = listOf(Color.WHITE, Color.rgb(175, 185, 175), Color.TRANSPARENT)
            assertEquals(expected, samples(storage, applied))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            assertEquals(listOf(leftColor, rightColor, Color.TRANSPARENT), samples(storage, destination))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            val resultName = "Applied red-band contrast"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            assertEquals(destination, ProStore.loadNamed(storage, targetName)?.content?.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(expected, samples(storage, rule.runOnIdle { work.document.value }))
            assertArrayEquals(actionBytes, file.readBytes())
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun savedIsolatedGroupActionKeepsOrderedPixelsMaskAndChildrenThroughOneUndo() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-group-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val providerRoot = File(context.filesDir, "collage-package-sources-v1")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val pngFolder = Files.createTempDirectory(providerRoot.toPath(), "group-action-").toFile()
        fun ownedPhoto(name: String, color: Int): Uri {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".nativework", File(pngFolder, "$name.png"))
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            return uri
        }
        var route: Work? = null
        try {
            val midGray = Color.rgb(128, 128, 128)
            val darkGray = Color.rgb(17, 17, 17)
            val donorUri = ownedPhoto("donor", Color.rgb(76, 62, 90))
            val midUri = ownedPhoto("midtones", midGray)
            val darkUri = ownedPhoto("shadows", darkGray)
            val originals = listOf(donorUri, midUri, darkUri).associateWith(::bytes)
            val artboard = ProPixelSize(64, 64)
            val donorGroupId = id(210)
            val donor = image(201, "Donor child", donorUri, .5f, .8f)
            val invert = ProEffectInstance(id(211), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(212), ProPixelEffect.THRESHOLD, .75f,
                brightnessRange = ProEffectBrightnessRange(96, 245, 0, ProEffectRangeChannel.RED))
            val donorGroup = ProLayerNode.Group(donorGroupId, "Contrast donor",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, donorGroupId),
                    listOf(invert, threshold)))
            val donorDocument = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(donorGroup)))

            val groupId = id(220)
            val mid = image(202, "Midtones", midUri, .25f, .375f)
            val dark = image(203, "Shadows", darkUri, .75f, .375f)
            val mask = ProGroupMask(id(221), groupId, artboard, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, .5, 1.0, 1.0)))))
            val group = ProLayerNode.Group(groupId, "Independent group",
                listOf(ProLayerNode.Layer(requireNotNull(mid.layerId)), ProLayerNode.Layer(requireNotNull(dark.layerId))),
                mask = mask)
            val protectedId = id(230)
            val hidden = image(204, "Protected child", donorUri, .5f, .5f).copy(visible = false)
            val bevel = ProEffectInstance(id(231), ProPixelEffect.NONE, enabled = false, groupInsetBevel = true)
            val protectedGroup = ProLayerNode.Group(protectedId, "Beveled group",
                listOf(ProLayerNode.Layer(requireNotNull(hidden.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, protectedId), listOf(bevel)))
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Unselected marker", layerId = id(205),
                x = .5f, y = .15f, scale = .5f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)))))
            val destination = ProDocument(listOf(mid, dark, hidden, marker), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(group, protectedGroup, ProLayerNode.Layer(id(205)))))
            val targetName = "Independent group action target"
            assertTrue(ProStore.save(storage, targetName, destination))
            val work = Work(donorDocument)
            route = work
            mount(work, storage)

            fun openGroupActions(groupId: String) {
                rule.openProTool("Layers")
                tag("pro-group-$groupId")
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }
            fun verifyPixels(document: ProDocument, midColor: Int, darkColor: Int) {
                assertEquals(listOf(midColor, darkColor, Color.BLUE), samples(storage, document))
                val rendered = ProRaster.renderBoundSources(storage, document, 64, 64, preview = false)
                try { assertEquals(Color.TRANSPARENT, rendered.getPixel(16, 28)) }
                finally { rendered.recycle() }
            }
            openGroupActions(donorGroupId)
            waitText("Group · Contrast donor")
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Group contrast")
            touch("Save action")
            waitText("This group already uses these ordered effects.")
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(ProEffectScope.GROUP_OUTPUT, action.pattern.scope)
            assertEquals(listOf(ProPortableEffect.from(invert), ProPortableEffect.from(threshold)), (action.pattern as ProEffectActionPattern).effects)
            val actionFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val savedAction = actionFile.readText(Charsets.UTF_8)
            val wire = JSONObject(savedAction)
            assertEquals(3, wire.getInt("version"))
            assertEquals(savedAction, ProActionCodec.encode(ProActionCodec.decode(wire, action.id)).toString())
            assertFalse(savedAction.contains(donorGroupId) || savedAction.contains(donorUri.toString()) ||
                savedAction.contains(invert.id) || savedAction.contains(threshold.id))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(savedAction).put("version", 2), action.id) }.isFailure)
            val foreignScope = JSONObject(savedAction)
            foreignScope.getJSONArray("steps").getJSONObject(0).put("scope", ProEffectScope.LAYER_CONTENT.name)
            assertTrue(runCatching { ProActionCodec.decode(foreignScope, action.id) }.isFailure)
            val maskedEffect = JSONObject(savedAction)
            maskedEffect.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(0)
                .put("maskId", mask.id)
            assertTrue(runCatching { ProActionCodec.decode(maskedEffect, action.id) }.isFailure)
            val unsupportedEffect = JSONObject(savedAction)
            unsupportedEffect.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(0)
                .put("kind", ProPixelEffect.NONE.name)
            assertTrue(runCatching { ProActionCodec.decode(unsupportedEffect, action.id) }.isFailure)
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            verifyPixels(destination, midGray, darkGray)

            openGroupActions(protectedId)
            val beforeRefusal = rule.runOnIdle { work.document.value to work.session.value.history }
            tag("pro-effect-action-${action.id}")
            waitText("Beveled group has a spatial or masked effect that cannot be replaced by a saved action.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            assertEquals(beforeRefusal, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")

            val plan = (ProEffectActions.preflight(destination, setOf(groupId), action) as ProActionPreflight.Ready).plan
            assertTrue(ProEffectActions.preflight(destination, setOf(groupId, protectedId), action) is ProActionPreflight.Declined)
            assertTrue(ProEffectActions.apply(plan, destination.copy()) is ProActionApplication.Declined)
            var requests = 0
            val collision = ProEffectActions.apply(plan, destination) { if (requests++ == 0) id(299) else bevel.id }
            assertTrue(collision is ProActionApplication.Declined)
            assertEquals(2, requests)
            assertEquals(destination, rule.runOnIdle { work.document.value })

            openGroupActions(groupId)
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            tag("pro-effect-action-${action.id}")
            waitText("Replace ordered effects on the selected group.")
            waitText("Independent group · 0 → 2 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Independent group.")
            val applied = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, applied.second.undo.size)
            assertEquals(before.first, applied.second.undo.last().document)
            assertEquals(destination.layers, applied.first.layers)
            val selected = requireNotNull(applied.first.layerTree).node(groupId) as ProLayerNode.Group
            assertEquals(group, selected.copy(effectStack = null))
            assertSame((before.first.layerTree?.node(groupId) as ProLayerNode.Group).mask, selected.mask)
            assertEquals(protectedGroup, applied.first.layerTree?.node(protectedId))
            val effects = requireNotNull(selected.effectStack).effects
            assertEquals((action.pattern as ProEffectActionPattern).effects, effects.map(ProPortableEffect::from))
            assertEquals(2, effects.map { it.id }.distinct().size)
            assertTrue(effects.none { it.id in setOf(invert.id, threshold.id, bevel.id) })
            // Invert makes 128 become 127 and 17 become 238. Both hit the red range
            // and the threshold sends those tones to black and white, respectively.
            verifyPixels(applied.first, Color.BLACK, Color.WHITE)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            verifyPixels(work.document.value, midGray, darkGray)
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied.first }
            verifyPixels(work.document.value, Color.BLACK, Color.WHITE)
            assertEquals(destination, ProStore.loadNamed(storage, targetName)?.content?.document)
            originals.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            check(pngFolder.deleteRecursively())
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedGroupActionAppliesAtomicallyToSelectedSiblingGroups() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-sibling-group-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val redUri = source(owned, Color.RED)
            val greenUri = source(owned, Color.GREEN)
            val originalSources = owned.associateWith(::bytes)
            val red = image(301, "Red child", redUri, .25f, .375f)
            val green = image(302, "Green child", greenUri, .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Blue child", layerId = id(303),
                x = .5f, y = .15f, scale = .5f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)))))
            val originalInvert = ProEffectInstance(id(321), ProPixelEffect.INVERT)
            val left = ProLayerNode.Group(id(311), "Left group", listOf(ProLayerNode.Layer(id(301))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(311)), listOf(originalInvert)))
            val right = ProLayerNode.Group(id(312), "Right group", listOf(ProLayerNode.Layer(id(302))))
            val readout = ProLayerNode.Group(id(313), "Readout group", listOf(ProLayerNode.Layer(id(303))),
                compositing = ProGroupCompositing.PASS_THROUGH)
            val starting = ProDocument(listOf(red, green, marker), background = ProBackground.TRANSPARENT,
                canvasSize = ProPixelSize(64, 64), layerTree = ProLayerTree(listOf(left, right, readout)))
            val sourceName = "Sibling effects source"
            assertTrue(ProStore.save(storage, sourceName, starting))
            val namedOriginal = requireNotNull(ProStore.loadNamed(storage, sourceName))
            val action = ProActionLibrary(folder).save("Invert groups",
                ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT, listOf(ProPortableEffect.from(originalInvert))))
            val work = Work(starting)
            route = work
            mount(work, storage)
            option("Open project…")
            touch(sourceName, scroll = true)
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef == namedOriginal.project }
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(starting, before.first)
            assertEquals(listOf(Color.CYAN, Color.GREEN, Color.BLUE), samples(storage, before.first))

            rule.openProTool("Layers")
            tag("pro-group-select")
            listOf(left, right, readout).forEach { tag("pro-group-${it.id}") }
            fun review() {
                tag("pro-effect-actions-multi")
                waitText("Saved actions")
                tag("pro-effect-action-${action.id}")
            }
            review()
            waitText("Readout group must use Isolated compositing for saved actions.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            assertEquals(before, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")
            tag("pro-group-${readout.id}")
            review()
            waitText("Replace ordered effects on 1 of 2 selected groups.")
            tag("pro-effect-action-mode-append")
            waitText("Append ordered effects to 2 of 2 selected groups.")
            waitText("Left group · 1 → 2 effects")
            waitText("Right group · 0 → 1 effects")
            assertEquals(before, rule.runOnIdle { work.document.value to work.session.value.history })
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 groups.")

            val (applied, appliedHistory) = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, appliedHistory.undo.size)
            assertEquals(before.first, appliedHistory.undo.last().document)
            assertTrue(appliedHistory.redo.isEmpty())
            assertEquals(starting.layers, applied.layers)
            val result = requireNotNull(applied.layerTree)
            val newLeft = result.node(left.id) as ProLayerNode.Group
            val newRight = result.node(right.id) as ProLayerNode.Group
            assertEquals(left, newLeft.copy(effectStack = left.effectStack))
            assertEquals(right, newRight.copy(effectStack = null))
            assertEquals(readout, result.node(readout.id))
            val leftEffects = requireNotNull(newLeft.effectStack).effects
            val rightEffect = requireNotNull(newRight.effectStack).effects.single()
            assertEquals(originalInvert, leftEffects.first())
            assertEquals((action.pattern as ProEffectActionPattern).effects.single(), ProPortableEffect.from(leftEffects.last()))
            assertEquals((action.pattern as ProEffectActionPattern).effects.single(), ProPortableEffect.from(rightEffect))
            assertEquals(3, listOf(originalInvert.id, leftEffects.last().id, rightEffect.id).distinct().size)
            assertEquals(listOf(Color.RED, Color.MAGENTA, Color.BLUE), samples(storage, applied))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == starting }
            assertEquals(listOf(Color.CYAN, Color.GREEN, Color.BLUE), samples(storage, work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            assertEquals(listOf(Color.RED, Color.MAGENTA, Color.BLUE), samples(storage, work.document.value))
            val reopened = requireNotNull(ProStore.decode(ProStore.encode(applied)))
            assertEquals(applied, reopened)
            assertEquals(listOf(Color.RED, Color.MAGENTA, Color.BLUE), samples(storage, reopened))
            assertEquals(namedOriginal, ProStore.loadNamed(storage, sourceName))
            originalSources.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedIsolatedGroupOpacityReplaysInOneUndoAndDecodesAfterNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-group-opacity-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            assertLegacyActionWires()
            val otherAction = library.save("Removal witness", ProGroupOpacityActionPattern(.75f))
            val artboard = ProPixelSize(64, 64)
            val donor = image(401, "Opacity donor photo", source(owned, Color.YELLOW), .5f, .8f)
            val donorGroup = ProLayerNode.Group(id(411), "Opacity donor", listOf(ProLayerNode.Layer(id(401))),
                opacity = .5f)
            val donorDocument = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(donorGroup)))
            val red = image(402, "Red photo", source(owned, Color.RED), .25f, .375f)
            val green = image(403, "Green photo", source(owned, Color.GREEN), .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Blue marker", layerId = id(404),
                x = .5f, y = .15f, scale = .5f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)))))
            val leftId = id(412)
            val mask = ProGroupMask(id(421), leftId, artboard, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, .45, 1.0, 1.0)))))
            val invert = ProEffectInstance(id(422), ProPixelEffect.INVERT)
            val left = ProLayerNode.Group(leftId, "Left group", listOf(ProLayerNode.Layer(id(402))), mask = mask,
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, leftId), listOf(invert)))
            val right = ProLayerNode.Group(id(413), "Right group", listOf(ProLayerNode.Layer(id(403))),
                opacity = .25f)
            val readout = ProLayerNode.Group(id(414), "Readout group", listOf(ProLayerNode.Layer(id(404))),
                compositing = ProGroupCompositing.PASS_THROUGH)
            val accent = image(405, "Yellow detail", Uri.parse(donor.uri), .5f, .125f).copy(y = .75f)
            val detail = ProLayerNode.Group(id(415), "Detail content", listOf(ProLayerNode.Layer(id(405))))
            val dormant = ProLayerNode.Group(id(416), "Dormant group", listOf(detail), opacity = 0f)
            val originalBytes = owned.associateWith(::bytes)
            val destination = ProDocument(listOf(red, green, marker, accent), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(left, right, readout, dormant)))
            val destinationName = "Opacity action target"
            assertTrue(ProStore.save(storage, destinationName, destination))
            val originalProject = requireNotNull(ProStore.loadNamed(storage, destinationName))
            val work = Work(donorDocument)
            route = work
            mount(work, storage)

            rule.openProTool("Layers")
            tag("pro-group-${donorGroup.id}")
            rule.openProTool("Effects")
            tag("pro-effect-actions-open")
            waitText("Group · Opacity donor")
            rule.onNodeWithTag("pro-effect-action-save-open").assertIsNotEnabled()
            tag("pro-group-opacity-action-save-open")
            waitText("Save group opacity action")
            waitText("Group opacity · 50%")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Half opacity")
            touch("Save action")
            waitText("This group already uses this opacity.")
            assertEquals(donorDocument, rule.runOnIdle { work.document.value })
            val libraryBeforeRemoval = library.read()
            val action = libraryBeforeRemoval.filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == "Half opacity" }.action
            assertEquals(ProGroupOpacityActionPattern(.5f), action.pattern)
            val actionFolder = File(folder, "pro-actions-v1")
            val actionFile = File(actionFolder, action.id + ".json")
            val otherFile = File(actionFolder, otherAction.id + ".json")
            val otherBytes = otherFile.readBytes()
            val actionBytes = actionFile.readBytes()
            val expectedWire = """{"version":4,"id":"${action.id}","name":"Half opacity","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608}]}"""
            assertArrayEquals(expectedWire.toByteArray(Charsets.UTF_8), actionBytes)
            val unknown = JSONObject(expectedWire.replace("setIsolatedGroupOpacity", "unknownGroupStep"))
            val exception = runCatching { ProActionCodec.decode(unknown, action.id) }.exceptionOrNull()
            assertEquals("Step 1 · Isolated group opacity: This saved action contains an unsupported step.", exception?.message)
            val invalid = JSONObject(expectedWire)
            invalid.getJSONArray("steps").getJSONObject(0).put("opacityBits", Float.NaN.toRawBits())
            assertTrue(runCatching { ProActionCodec.decode(invalid, action.id) }.isFailure)

            fun openRemoval(name: String) {
                touch("Remove saved action…", scroll = true)
                waitText("Remove $name from Saved actions?")
            }
            fun retainedClick(label: String): () -> Boolean = requireNotNull(
                rule.onNodeWithText(label, substring = false).fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action
            )

            openRemoval(action.name)
            val oldConfirm = retainedClick("Remove action")
            val oldCancel = retainedClick("Cancel")
            touch("Cancel")
            waitText("Saved actions")
            fun assertRetainedRemovalIgnored(name: String) {
                rule.runOnIdle {
                    oldConfirm()
                    oldCancel()
                }
                rule.onNodeWithText("Remove $name from Saved actions?", substring = false).assertIsDisplayed()
                rule.onNodeWithText("Remove action", substring = false).assertIsEnabled()
                assertEquals(libraryBeforeRemoval, library.read())
                assertArrayEquals(actionBytes, actionFile.readBytes())
                assertArrayEquals(otherBytes, otherFile.readBytes())
            }

            openRemoval(action.name)
            assertRetainedRemovalIgnored(action.name)
            touch("Cancel")
            waitText("Saved actions")
            tag("pro-effect-action-${otherAction.id}")
            openRemoval(otherAction.name)
            assertRetainedRemovalIgnored(otherAction.name)
            touch("Remove action")
            rule.waitUntil(15_000) { library.read() == libraryBeforeRemoval.filter { it.id != otherAction.id } }
            waitText("Saved actions")
            assertFalse(otherFile.exists())
            assertArrayEquals(actionBytes, actionFile.readBytes())
            touch("Close")

            verifyGroupOpacityBudget(work, storage, action, green, accent, right, dormant)
            assertArrayEquals(actionBytes, actionFile.readBytes())
            option("Open project…")
            touch(destinationName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == destination && work.session.value.saveTarget.savedRef == originalProject.project
            }
            val before = rule.runOnIdle { work.session.value }
            val beforePixels = listOf(Color.CYAN, Color.argb(64, 0, 255, 0), Color.BLUE)
            val afterPixels = listOf(Color.argb(128, 0, 255, 255), Color.argb(128, 0, 255, 0), Color.BLUE)
            assertEquals(beforePixels, samples(storage, destination))
            rule.openProTool("Layers")
            tag("pro-group-select")
            listOf(right, left, readout).forEach { tag("pro-group-${it.id}") }
            fun review() {
                tag("pro-effect-actions-multi")
                waitText("Saved actions")
                tag("pro-effect-action-${action.id}")
            }
            review()
            waitText("Readout group must use Isolated compositing for saved actions.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            assertEquals(destination to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")
            tag("pro-group-${readout.id}")
            review()
            val plan = (ProEffectActions.preflight(destination, setOf(right.id, left.id), action) as
                ProActionPreflight.Ready).plan
            assertEquals(listOf(left.id, right.id), plan.targets.map { it.id })
            waitText("Set opacity on 2 of 2 selected groups.")
            waitText("Left group · 100% → 50%")
            waitText("Right group · 25% → 50%")
            rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
            assertEquals(destination to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")
            tag("pro-group-${dormant.id}")
            review()
            waitText("Set opacity on 3 of 3 selected groups.")
            waitText("Dormant group · 0% → 50%")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 3 groups.")

            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(destination, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertEquals(destination.copy(layerTree = ProLayerTree(listOf(
                left.copy(opacity = .5f), right.copy(opacity = .5f), readout, dormant.copy(opacity = .5f)))), applied)
            assertEquals(afterPixels, samples(storage, applied))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            assertEquals(beforePixels, samples(storage, work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val resultName = "Opacity action result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(afterPixels, listOf(decoded.getPixel(16, 32), decoded.getPixel(48, 32), decoded.getPixel(32, 10)))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(16, 24))
                assertEquals(Color.argb(128, 255, 255, 0), decoded.getPixel(32, 48))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(32, 54))
            } finally { decoded.recycle() }
            assertEquals(originalProject, ProStore.loadNamed(storage, destinationName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            originalBytes.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun verifyGroupOpacityBudget(
        work: Work, storage: Context, action: ProEffectAction, green: ProLayer, accent: ProLayer,
        safe: ProLayerNode.Group, dormant: ProLayerNode.Group
    ) {
        val size = ProPixelSize(2049, 2049)
        val document = ProDocument(listOf(green, accent), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = ProLayerTree(listOf(safe, dormant)))
        val changed = document.copy(layerTree = ProLayerTree(listOf(safe.copy(opacity = .5f), dormant.copy(opacity = .5f))))
        val selected = setOf(safe.id, dormant.id)
        // Two live nested groups hold two full RGBA buffers. 2048² fits exactly in 32 MiB.
        val limit = ProPixelSize(2048, 2048)
        assertTrue(ProRaster.supportsGroupComposition(document, size))
        assertFalse(ProRaster.supportsGroupComposition(changed, size))
        assertTrue(ProRaster.supportsGroupComposition(changed, limit))
        val atLimit = document.copy(canvasSize = limit)
        val allowed = (ProEffectActions.preflight(atLimit, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(ProActionApplication.Applied(changed.copy(canvasSize = limit)), ProEffectActions.apply(allowed, atLimit))
        val reason = "The resulting group opacity exceeds the group rendering budget."
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(document, selected, action))
        val unchecked = ProEffectActionPlan(document, action, ProEffectActionMode.REPLACE, allowed.targets)
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(unchecked, document))

        val largeSize = ProPixelSize(4_000, 4_000)
        val exportSize = ProPixelSize(3_172, 3_172)
        val photo = green.copy(x = .5f, y = .5f, scale = .2f)
        val isolated = safe.copy(children = listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), opacity = 0f)
        val large = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT,
            canvasSize = largeSize, layerTree = ProLayerTree(listOf(isolated)))
        val largeChanged = large.copy(layerTree = ProLayerTree(listOf(isolated.copy(opacity = .5f))))
        val isolatedSelection = setOf(isolated.id)
        assertTrue(ProRaster.supportsGroupComposition(large, exportSize))
        assertTrue(ProRaster.supportsGroupComposition(largeChanged, largeSize))
        assertFalse(ProRaster.supportsGroupComposition(largeChanged, exportSize))
        val nativePlan = (ProEffectActions.preflight(large, isolatedSelection, action) as ProActionPreflight.Ready).plan
        assertEquals(ProActionPreflight.Declined(reason),
            ProEffectActions.preflight(large, isolatedSelection, action, exportSize = exportSize))
        val exportPlan = ProEffectActionPlan(large, action, ProEffectActionMode.REPLACE, nativePlan.targets, exportSize)
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(exportPlan, large))

        val name = "Group opacity capacity"
        assertTrue(ProStore.save(storage, name, document))
        val saved = requireNotNull(ProStore.loadNamed(storage, name))
        val digest = MessageDigest.getInstance("SHA-256").digest(ProStore.encodeProject(document, null))
            .joinToString("") { "%02x".format(it) }
        assertEquals(digest, saved.project.version)
        option("Open project…")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        touch(name, scroll = true)
        rule.waitUntil(15_000) {
            work.document.value == document && work.session.value.saveTarget.savedRef == saved.project
        }
        val before = rule.runOnIdle { work.session.value }
        rule.openProTool("Layers")
        tag("pro-group-select")
        listOf(safe, dormant).forEach { tag("pro-group-${it.id}") }
        tag("pro-effect-actions-multi")
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tag("pro-effect-action-${action.id}")
        waitText(reason)
        rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
        touch("Close")
        val after = rule.runOnIdle { work.session.value }
        assertEquals(document, rule.runOnIdle { work.document.value })
        assertEquals(before.history, after.history)
        assertEquals(before.contentRevision, after.contentRevision)
        assertEquals(before.sourceRevision, after.sourceRevision)
        assertEquals(before.saveTarget, after.saveTarget)
        assertEquals(saved, ProStore.loadNamed(storage, name))
    }

    @Test
    fun savedSoftGroupShadowActionReplaysAsAnOwnedNativeEffectAndExportsItsAlpha() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-shadow-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.RED)
            val targetUri = source(owned, Color.GREEN)
            val originals = listOf(donorUri, targetUri).associateWith(::bytes)
            val edge = ProPixelSize(64, 64)
            val donor = image(880, "Donor source", donorUri, .25f, .25f)
            val target = image(881, "Target source", targetUri, .25f, .25f)
            val shadow = ProEffectInstance(id(882), ProPixelEffect.NONE, ProGroupShadow.amount(6), strength = 126,
                groupShadow = true, groupShadowSoftness = 3, groupShadowColor = ProGroupStrokeColor.GOLD)
            val donorGroup = ProLayerNode.Group(id(883), "Shadow donor",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(883)), listOf(shadow)))
            val targetGroup = ProLayerNode.Group(id(884), "Shadow target",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))))
            val initial = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = edge, layerTree = ProLayerTree(listOf(donorGroup)))
            val destination = initial.copy(layers = listOf(target), layerTree = ProLayerTree(listOf(targetGroup)))
            val destinationName = "Independent shadow target"
            assertTrue(ProStore.save(storage, destinationName, destination))
            val destinationRecord = requireNotNull(ProStore.loadNamed(storage, destinationName))
            val work = Work(initial).also { route = it }
            mount(work, storage)

            fun openActions(groupId: String) {
                rule.openProTool("Layers")
                tag("pro-group-$groupId")
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }

            openActions(donorGroup.id)
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Quiet shadow")
            touch("Save action")
            waitText("Offset shadow · 6 px offset · 3 px softness · Gold")
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            val wire = ProActionCodec.encode(action).toString()
            assertEquals(7, JSONObject(wire).getInt("version"))
            assertEquals(action, ProActionCodec.decode(JSONObject(wire), action.id))
            assertFalse(wire.contains(donorGroup.id) || wire.contains(shadow.id) || wire.contains(donorUri.toString()))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(wire).put("version", 3), action.id) }.isFailure)
            val invalidRadius = JSONObject(wire)
            invalidRadius.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(0).put("shadowSoftness", 17)
            assertTrue(runCatching { ProActionCodec.decode(invalidRadius, action.id) }.isFailure)
            val pattern = action.pattern as ProEffectActionPattern
            val legacy = action.copy(pattern = ProEffectActionPattern(pattern.scope,
                pattern.effects.map { it.copy(shadowColor = ProGroupStrokeColor.BLACK) }))
            val legacyWire = ProActionCodec.encode(legacy)
            assertEquals(6, legacyWire.getInt("version"))
            assertFalse(legacyWire.toString().contains("shadowColor"))
            assertEquals(legacy, ProActionCodec.decode(legacyWire, legacy.id))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(wire).put("version", 6), action.id) }.isFailure)
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(legacyWire.toString()).put("version", 7), action.id) }.isFailure)
            val hard = action.copy(pattern = ProEffectActionPattern(pattern.scope,
                pattern.effects.map { it.copy(shadowSoftness = 0) }))
            val large = destination.copy(canvasSize = ProPixelSize(3000, 3000))
            assertTrue(ProMath.valid(large))
            for (candidate in listOf(action, hard)) {
                val refused = ProEffectActions.preflight(large, setOf(targetGroup.id), candidate)
                assertEquals(ProActionPreflight.Declined("The resulting shadows exceed the group rendering budget."), refused)
                val oversizedExport = ProEffectActions.preflight(destination, setOf(targetGroup.id), candidate,
                    exportSize = ProPixelSize(4096, 4096))
                assertEquals(ProActionPreflight.Declined("The resulting shadows exceed the group rendering budget."),
                    oversizedExport)
            }
            touch("Close")

            option("Open project…")
            touch(destinationName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            openActions(targetGroup.id)
            tag("pro-effect-action-${action.id}")
            waitText("Shadow target · 0 → 1 effects")
            val before = rule.runOnIdle { work.session.value }
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Shadow target.")
            val applied = rule.runOnIdle { work.document.value }
            val group = applied.layerTree?.node(targetGroup.id) as ProLayerNode.Group
            val effect = requireNotNull(group.effectStack).effects.single()
            assertTrue(effect.id != shadow.id)
            assertEquals(shadow.copy(id = effect.id), effect)
            assertEquals(destination.layers, applied.layers)
            assertEquals(before.history.undo.size + 1, rule.runOnIdle { work.session.value.history.undo.size })
            assertEquals(destination, rule.runOnIdle { work.session.value.history.undo.last().document })
            assertTrue(ProEffectActions.preflight(applied, setOf(targetGroup.id), action, ProEffectActionMode.APPEND)
                is ProActionPreflight.Declined)
            val pointAction = action.copy(pattern = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT,
                listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))))
            assertEquals(3, ProActionCodec.encode(pointAction).getInt("version"))
            assertTrue(ProEffectActions.preflight(applied, setOf(targetGroup.id), pointAction)
                is ProActionPreflight.Declined)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val resultName = "Soft shadow action"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(Color.GREEN, decoded.getPixel(16, 32))
                // The shifted 7-column kernel overlaps 3 opaque columns at x=30, and 1 at x=32.
                fun assertGoldShadow(alpha: Int, pixel: Int) {
                    assertEquals(alpha, Color.alpha(pixel))
                    // Android's decoded bitmap quantizes premultiplied channels at this alpha.
                    for ((expected, observed) in listOf(248 to Color.red(pixel), 203 to Color.green(pixel),
                        96 to Color.blue(pixel))) {
                        assertTrue(kotlin.math.abs(expected - observed) <= 255 / alpha + 1)
                    }
                }
                assertGoldShadow(54, decoded.getPixel(30, 38))
                assertGoldShadow(18, decoded.getPixel(32, 38))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(33, 38))
            } finally { decoded.recycle() }
            assertEquals(destinationRecord, ProStore.loadNamed(storage, destinationName))
            assertEquals(action, ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action)
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun assertLegacyActionWires() {
        val point = """{"kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}"""
        val range = point.dropLast(1) + ""","range":{"channel":"RED","minimum":16,"maximum":240,"softness":0}}"""
        val cases = listOf(Triple(1, "LAYER_CONTENT", point), Triple(2, "LAYER_CONTENT", range),
            Triple(3, "GROUP_OUTPUT", range))
        for ((version, scope, effect) in cases) {
            val identity = id(480 + version)
            val wire = """{"version":$version,"id":"$identity","name":"Legacy effect","steps":[{"type":"replaceOrderedEffects","scope":"$scope","effects":[$effect]}]}"""
            assertEquals(wire, ProActionCodec.encode(ProActionCodec.decode(JSONObject(wire), identity)).toString())
        }
    }

    private fun appendSamples(storage: Context, document: ProDocument): List<Int> {
        val image = ProRaster.renderBoundSources(storage, document, 64, 64, preview = false)
        try {
            return listOf(image.getPixel(16, 32), image.getPixel(10, 32), image.getPixel(22, 32), image.getPixel(48, 32))
        } finally { image.recycle() }
    }

    private fun mount(work: Work, storage: Context) {
        rule.setContent {
            if (work.mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ProWorkspaceScreenContent(
                        document = work.document.value, onDocument = { work.document.value = it },
                        onBack = {}, onSwitch = {}, session = work.session.value, onSession = { work.session.value = it }
                    )
                }
            }
        }
    }

    private fun selectBoth() {
        rule.openProTool("Layers")
        tag("pro-group-select")
        tag("pro-layer-0")
        tag("pro-layer-1")
    }

    @Test
    fun savedConditionalGroupBevelReplaysOnAnIndependentProjectAndExportsExactPixels() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-bevel-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.RED)
            val targetUri = source(owned, Color.TRANSPARENT, Color.rgb(191, 191, 191))
            val originals = listOf(donorUri, targetUri).associateWith(::bytes)
            val size = ProPixelSize(64, 64)
            val donor = image(890, "Action source", donorUri, .5f, 1f)
            val target = image(891, "Independent source", targetUri, .5f, 1f)
            val effect = ProEffectInstance(id(892), ProPixelEffect.NONE,
                brightnessRange = ProEffectBrightnessRange(150, 191), groupInsetBevel = true)
            val donorGroup = ProLayerNode.Group(id(893), "Bevel donor",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(893)), listOf(effect)))
            val targetGroup = ProLayerNode.Group(id(894), "Bevel target",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))))
            val initial = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = ProLayerTree(listOf(donorGroup)))
            val destination = initial.copy(layers = listOf(target), layerTree = ProLayerTree(listOf(targetGroup)))
            val destinationName = "Independent bevel target"
            assertTrue(ProStore.save(storage, destinationName, destination))
            val originalTarget = requireNotNull(ProStore.loadNamed(storage, destinationName))
            val work = Work(initial).also { route = it }
            mount(work, storage)

            fun openActions(groupId: String) {
                rule.openProTool("Layers")
                tag("pro-group-$groupId")
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }
            openActions(donorGroup.id)
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Conditional bevel")
            touch("Save action")
            waitText("Conditional bevel")
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            val wire = ProActionCodec.encode(action)
            assertEquals(8, wire.getInt("version"))
            assertEquals(action, ProActionCodec.decode(wire, action.id))
            val encoded = wire.toString()
            assertFalse(encoded.contains(donorGroup.id) || encoded.contains(effect.id) || encoded.contains(donorUri.toString()))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(encoded).put("version", 7), action.id) }.isFailure)
            val invalidDirection = JSONObject(encoded)
            invalidDirection.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(0)
                .put("bevelLight", "SIDEWAYS")
            assertTrue(runCatching { ProActionCodec.decode(invalidDirection, action.id) }.isFailure)
            val oversizedExport = ProEffectActions.preflight(destination, setOf(targetGroup.id), action,
                exportSize = ProPixelSize(4096, 4096))
            assertEquals(ProActionPreflight.Declined("The resulting bevels exceed the group rendering budget."),
                oversizedExport)
            touch("Close")

            option("Open project…")
            touch(destinationName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            openActions(targetGroup.id)
            tag("pro-effect-action-${action.id}")
            waitText("Bevel target · 0 → 1 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Bevel target.")
            val applied = rule.runOnIdle { work.document.value }
            val group = applied.layerTree?.node(targetGroup.id) as ProLayerNode.Group
            val replayed = requireNotNull(group.effectStack).effects.single()
            assertNotEquals(effect.id, replayed.id)
            assertEquals(effect.copy(id = replayed.id), replayed)
            assertEquals(destination.layers, applied.layers)
            assertEquals(destination, rule.runOnIdle { work.session.value.history.undo.last().document })
            assertEquals(originalTarget, ProStore.loadNamed(storage, destinationName))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val savedName = "Replayed conditional bevel"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            val png = bytes(output)
            val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(Color.TRANSPARENT, image.getPixel(39, 32))
                assertEquals(Color.rgb(213, 213, 213), image.getPixel(40, 32))
                assertEquals(Color.rgb(191, 191, 191), image.getPixel(46, 32))
            } finally {
                image.recycle()
            }
            for ((uri, expected) in originals) assertArrayEquals(expected, bytes(uri))
        } finally {
            route?.let { rule.runOnIdle { it.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun appendedActionPreservesPlacedGroupBevelMaskAndIndependentOwnership() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-bevel-append-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val photoUri = source(owned, Color.rgb(66, 66, 66))
            val siblingUri = source(owned, Color.BLUE)
            val originals = listOf(photoUri, siblingUri).associateWith(::bytes)
            val artboard = ProPixelSize(64, 64)
            val photo = image(970, "Bevel photo", photoUri, .5f, .5f)
            val sibling = image(971, "Unselected photo", siblingUri, .875f, .125f).copy(y = .875f)
            val groupId = id(972)
            fun rectangle(left: Double, top: Double, right: Double, bottom: Double) =
                ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(left, top, right, bottom))))
            val composition = ProGroupMask(id(973), groupId, artboard, rectangle(0.0, 0.0, 1.0, .625))
            val effectMask = ProGroupMask(id(974), groupId, artboard, rectangle(0.0, 0.0, .5, 1.0),
                coverage = ProMaskCoverage(listOf(
                    ProMaskStroke(listOf(ProMaskPoint(.375f, .25f)), .05f, 128, hardness = 1f))),
                placement = ProGroupMaskPlacement(x = .0625, linked = true))
            val invert = ProEffectInstance(id(975), ProPixelEffect.INVERT)
            val bevel = ProEffectInstance(id(976), ProPixelEffect.NONE, amount = 1f,
                groupInsetBevel = true, maskId = effectMask.id, groupMask = effectMask)
            val group = ProLayerNode.Group(groupId, "Masked bevel",
                listOf(ProLayerNode.Layer(requireNotNull(photo.layerId))), mask = composition,
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(invert, bevel)))
            val initial = ProDocument(listOf(photo, sibling), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(group,
                    ProLayerNode.Layer(requireNotNull(sibling.layerId)))))
            assertEquals(139, JSONObject(ProStore.encode(initial)).getInt("version"))
            val sourceName = "Bevel append source"
            assertTrue(ProStore.save(storage, sourceName, initial))
            val originalNamed = requireNotNull(ProStore.loadNamed(storage, sourceName))
            val pattern = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT,
                listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true)))
            val action = library.save("Invert after bevel", pattern)
            val actionFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = actionFile.readBytes()
            assertEquals(3, JSONObject(String(actionBytes, Charsets.UTF_8)).getInt("version"))
            val work = Work(initial).also { route = it }
            mount(work, storage)
            option("Open project…")
            touch(sourceName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == initial && work.session.value.saveTarget.savedRef == originalNamed.project
            }

            // Use real edits to retain a nonempty history prefix while restoring the
            // exact saved source before the action under review.
            rule.openProTool("Layers")
            tag("pro-group-" + groupId)
            rule.openProTool("Effects")
            tag("pro-effect-instance-" + invert.id)
            val setup = rule.runOnIdle { work.session.value }
            rule.onNodeWithTag("pro-group-effect-toggle").performScrollTo().assertTextContains("Disable Invert")
            tag("pro-group-effect-toggle")
            rule.waitUntil(15_000) {
                val current = work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group
                val history = work.session.value.history
                !current.effectStack!!.effects[0].enabled &&
                    history.undo.size == setup.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == initial &&
                    history.undo.dropLast(1) == setup.history.undo && history.redo.isEmpty()
            }
            val (disabled, disabledSession) = rule.runOnIdle { work.document.value to work.session.value }
            rule.onNodeWithTag("pro-group-effect-toggle").performScrollTo().assertTextContains("Enable Invert")
            tag("pro-group-effect-toggle")
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                work.document.value == initial &&
                    history.undo.size == disabledSession.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == disabled &&
                    history.undo.dropLast(1) == disabledSession.history.undo && history.redo.isEmpty()
            }

            fun openActions() {
                rule.openProTool("Layers")
                tag("pro-group-" + groupId)
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }
            openActions()
            val (beforeDocument, before) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(initial, beforeDocument)
            assertEquals(setup.history.undo.size + 2, before.history.undo.size)
            assertEquals(setup.history.undo, before.history.undo.dropLast(2))
            val beforeGroup = beforeDocument.layerTree!!.node(groupId) as ProLayerNode.Group
            val priorBevel = beforeGroup.effectStack!!.effects[1]
            val priorMask = requireNotNull(priorBevel.groupMask)
            assertEquals(effectMask, priorMask)
            val plan = ProEffectActions.preflight(beforeDocument, setOf(groupId), action,
                ProEffectActionMode.APPEND) as ProActionPreflight.Ready
            var idRequests = 0
            val collision = ProEffectActions.apply(plan.plan, beforeDocument) {
                idRequests++
                priorMask.id
            }
            assertEquals(1, idRequests)
            assertEquals(ProActionApplication.Declined("Could not assign unique effect instances for this action."), collision)
            assertSame(priorMask, beforeGroup.effectStack!!.effects[1].groupMask)

            // Capture is refused at the actual native139 owner; the saved point action stays intact.
            rule.onNodeWithTag("pro-effect-action-save-open").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            val refusal = "Masked bevel has a spatial or masked effect that cannot be replaced by a saved action."
            waitText(refusal)
            rule.onNodeWithText("Masked bevel · Step 2 · Inset bevel").performScrollTo().assertIsDisplayed()
            assertEquals(beforeDocument, rule.runOnIdle { work.document.value })
            assertEquals(before.history, rule.runOnIdle { work.session.value.history })
            tag("pro-effect-action-" + action.id)
            rule.onNodeWithTag("pro-effect-action-mode-replace").performScrollTo().assertIsSelected()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            waitText(refusal)
            tag("pro-effect-action-mode-append")
            rule.onNodeWithTag("pro-effect-action-mode-append").assertIsSelected()
            waitText("Append ordered effects to the selected group.")
            waitText("Masked bevel · 2 → 3 effects")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            touch("Close")
            rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
            val cancelled = rule.runOnIdle { work.session.value }
            assertEquals(beforeDocument, rule.runOnIdle { work.document.value })
            assertEquals(before.history, cancelled.history)
            assertEquals(before.contentRevision, cancelled.contentRevision)
            assertEquals(before.sourceRevision, cancelled.sourceRevision)
            assertEquals(before.saveTarget, cancelled.saveTarget)
            assertEquals(originalNamed, ProStore.loadNamed(storage, sourceName))
            assertArrayEquals(actionBytes, actionFile.readBytes())

            tag("pro-effect-actions-open")
            tag("pro-effect-action-" + action.id)
            rule.onNodeWithTag("pro-effect-action-mode-replace").performScrollTo().assertIsSelected()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            tag("pro-effect-action-mode-append")
            waitText("Masked bevel · 2 → 3 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Masked bevel.")
            // onDocument precedes the SideEffect that publishes the complete history checkpoint.
            rule.waitUntil(15_000) {
                val history = work.session.value.history
                history.undo.size == before.history.undo.size + 1 &&
                    history.undo.lastOrNull()?.document == beforeDocument &&
                    history.undo.dropLast(1) == before.history.undo && history.redo.isEmpty()
            }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            val appliedGroup = applied.layerTree!!.node(groupId) as ProLayerNode.Group
            val effects = appliedGroup.effectStack!!.effects
            assertEquals(3, effects.size)
            assertEquals(listOf(invert.id, bevel.id), effects.take(2).map { it.id })
            assertSame(beforeGroup.effectStack!!.effects[0], effects[0])
            assertSame(priorBevel, effects[1])
            assertSame(priorMask, effects[1].groupMask)
            assertEquals(priorMask.id, effects[1].maskId)
            assertEquals(priorMask.placement, effects[1].groupMask!!.placement)
            assertEquals(priorMask.selection, effects[1].groupMask!!.selection)
            assertEquals(priorMask.coverage, effects[1].groupMask!!.coverage)
            assertEquals(pattern.effects.single(), ProPortableEffect.from(effects.last()))
            assertNull(effects.last().maskId)
            assertNull(effects.last().groupMask)
            assertFalse(effects.last().id in setOf(invert.id, bevel.id, priorMask.id, composition.id, groupId,
                requireNotNull(photo.layerId), requireNotNull(sibling.layerId)))
            assertEquals(beforeGroup, appliedGroup.copy(effectStack = beforeGroup.effectStack))
            assertSame(beforeGroup.mask, appliedGroup.mask)
            assertEquals(beforeDocument.layerTree!!.roots.last(), applied.layerTree!!.roots.last())
            assertEquals(beforeDocument, applied.copy(layerTree = beforeDocument.layerTree))
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.saveTarget, after.saveTarget)
            assertEquals(139, JSONObject(ProStore.encode(applied)).getInt("version"))
            assertEquals(originalNamed, ProStore.loadNamed(storage, sourceName))

            fun exportPixels(): Pair<ByteArray, IntArray> {
                val output = source(owned, Color.BLACK)
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val monitor = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                        if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                            intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                        } else null
                }
                instrumentation.addMonitor(monitor)
                try {
                    option("Export image…")
                    touch("JPEG · JPG  ▾")
                    touch("PNG · Lossless")
                    touch("Save PNG")
                    waitText("Exported 64 × 64. Original media unchanged.")
                    assertEquals(1, monitor.hits)
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
                val png = bytes(output)
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                try {
                    assertEquals(64, decoded.width)
                    assertEquals(64, decoded.height)
                    val pixels = IntArray(64 * 64)
                    decoded.getPixels(pixels, 0, 64, 0, 0, 64, 64)
                    for (y in 0 until 64) for (x in 0 until 64) {
                        val inGroup = x in 16 until 48 && y in 16 until 40
                        val inSibling = x in 52 until 60 && y in 52 until 60
                        val pixel = pixels[y * 64 + x]
                        assertEquals("Independent composition alpha at $x,$y",
                            if (inGroup || inSibling) 255 else 0, Color.alpha(pixel))
                        if (!inGroup && !inSibling) assertEquals(Color.TRANSPARENT, pixel)
                        if (inSibling) assertEquals(Color.BLUE, pixel)
                    }
                    fun gray(x: Int, y: Int, value: Int) =
                        assertEquals("Bevel then appended Invert at $x,$y", Color.rgb(value, value, value), pixels[y * 64 + x])
                    // Invert gives 255 - 66 = 189. At a full lit edge, the radius1 bevel
                    // gives round(189 + (255 - 189) * .35) = 212. Coverage128 gives
                    // round((189 * 127 + 212 * 128) / 255) = 201. The appended Invert
                    // therefore gives 43/54; zero coverage and the interior give66.
                    // The linked +4px placement moves the paint center to (28,16) and
                    // the selection's right edge to x36, independently of composition.
                    gray(16, 24, 43)
                    gray(24, 16, 43)
                    gray(28, 16, 54)
                    gray(35, 16, 43)
                    gray(36, 16, 66)
                    gray(47, 32, 66)
                    gray(32, 32, 66)
                    return png to pixels
                } finally {
                    decoded.recycle()
                }
            }
            val exported = exportPixels()
            history("Undo")
            rule.waitUntil(15_000) {
                work.document.value == beforeDocument &&
                    work.session.value.history.undo == before.history.undo &&
                    work.session.value.history.redo.singleOrNull()?.document == applied
            }
            assertEquals(priorMask, (work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group)
                .effectStack!!.effects[1].groupMask)
            history("Redo")
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.history.undo == after.history.undo &&
                    work.session.value.history.redo.isEmpty()
            }
            assertEquals(before.sourceRevision, rule.runOnIdle { work.session.value.sourceRevision })

            val savedName = "Appended bevel action"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(applied, saved.content.document)
            assertEquals(originalNamed.content.resetDocument, saved.content.resetDocument)
            assertEquals(139, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            val reopened = work.document.value.layerTree!!.node(groupId) as ProLayerNode.Group
            assertEquals(priorMask, reopened.effectStack!!.effects[1].groupMask)
            assertEquals(composition, reopened.mask)
            assertEquals(group.children, reopened.children)
            val reopenedExport = exportPixels()
            assertArrayEquals(exported.first, reopenedExport.first)
            assertArrayEquals(exported.second, reopenedExport.second)
            assertEquals(originalNamed, ProStore.loadNamed(storage, sourceName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { rule.runOnIdle { it.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedRangedOuterStrokeReplaysWithExactPixelsAndKeepsTheNamedSource() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-stroke-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val eligible = Color.rgb(191, 191, 100)
            val excluded = Color.rgb(140, 198, 240)
            val cyan = Color.rgb(120, 225, 238)
            val donorUri = source(owned, eligible)
            val targetUri = source(owned, Color.TRANSPARENT, eligible, excluded)
            val originals = owned.associateWith(::bytes)
            val size = ProPixelSize(64, 64)
            val donor = image(910, "Stroke reference", donorUri, .5f, 1f)
            val target = image(911, "Independent photo", targetUri, .5f, 1f)
            val range = ProEffectBrightnessRange(180, 200, channel = ProEffectRangeChannel.RED)
            val stroke = ProEffectInstance(id(912), ProPixelEffect.NONE, amount = ProGroupStroke.amount(5),
                brightnessRange = range, groupOuterStroke = ProGroupStrokeColor.CYAN)
            val donorGroup = ProLayerNode.Group(id(913), "Stroke donor",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(913)), listOf(stroke)))
            val targetGroup = ProLayerNode.Group(id(914), "Stroke target",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))))
            val initial = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = ProLayerTree(listOf(donorGroup)))
            val destination = initial.copy(layers = listOf(target), layerTree = ProLayerTree(listOf(targetGroup)))
            val destinationName = "Independent stroke target"
            assertTrue(ProStore.save(storage, destinationName, destination))
            val existing = requireNotNull(ProStore.loadNamed(storage, destinationName))
            val work = Work(initial).also { route = it }
            mount(work, storage)

            fun openActions(id: String) {
                rule.openProTool("Layers")
                tag("pro-group-$id")
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }

            openActions(donorGroup.id)
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Ranged cyan stroke")
            touch("Save action")
            waitText("Ranged cyan stroke")
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            val wire = ProActionCodec.encode(action)
            assertEquals(11, wire.getInt("version"))
            assertEquals(action, ProActionCodec.decode(wire, action.id))
            val oversized = ProPixelSize(4096, 4096)
            assertTrue(ProRaster.supportsGroupStroke(size))
            assertFalse(ProRaster.supportsGroupStroke(oversized))
            val rejected = ProEffectActions.preflight(destination, setOf(targetGroup.id), action, exportSize = oversized)
                as ProActionPreflight.Declined
            assertEquals("The resulting strokes exceed the group rendering budget.", rejected.message)
            val packet = wire.toString()
            assertFalse(packet.contains(donorUri.toString()) || packet.contains(donorGroup.id) || packet.contains(stroke.id))
            assertTrue(runCatching { ProActionCodec.decode(JSONObject(packet).put("version", 8), action.id) }.isFailure)
            touch("Close")

            option("Open project…")
            touch(destinationName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            openActions(targetGroup.id)
            tag("pro-effect-action-${action.id}")
            waitText("Outer stroke · 5 px · Cyan")
            waitText("Stroke target · 0 → 1 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Stroke target.")
            val applied = rule.runOnIdle { work.document.value }
            val result = applied.layerTree?.node(targetGroup.id) as ProLayerNode.Group
            val replayed = requireNotNull(result.effectStack).effects.single()
            assertNotEquals(stroke.id, replayed.id)
            assertEquals(stroke.copy(id = replayed.id), replayed)
            assertEquals(targetGroup, result.copy(effectStack = null))
            assertEquals(destination.layers, applied.layers)

            openActions(targetGroup.id)
            tag("pro-effect-action-${action.id}")
            tag("pro-effect-action-mode-append")
            waitText("Stroke target already has an outer stroke. Replace its stack to apply this stroke.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            assertEquals(applied, rule.runOnIdle { work.document.value })
            touch("Close")
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == destination }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val savedName = "Ranged stroke replay"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            val png = bytes(output)
            val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(Color.TRANSPARENT, image.getPixel(34, 20))
                assertEquals(cyan, image.getPixel(35, 20))
                assertEquals(cyan, image.getPixel(39, 20))
                assertEquals(eligible, image.getPixel(40, 20))
                assertEquals(Color.TRANSPARENT, image.getPixel(39, 48))
                assertEquals(excluded, image.getPixel(40, 48))
            } finally {
                image.recycle()
            }
            assertEquals(existing, ProStore.loadNamed(storage, destinationName))
            for ((uri, expected) in originals) assertArrayEquals(expected, bytes(uri))
        } finally {
            route?.let { rule.runOnIdle { it.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedRangedOffsetShadowReplaysWithExactPixelsAfterNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-ranged-shadow-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val library = ProActionLibrary(folder)
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(65, 70, 90))
            val targetUri = source(owned, Color.rgb(64, 64, 155), Color.rgb(83, 64, 155), Color.rgb(115, 57, 15))
            val clipUri = source(owned, Color.CYAN)
            val originals = owned.associateWith(::bytes)
            val artboard = ProPixelSize(64, 64)
            val donor = image(920, "Shadow reference", donorUri, .5f, .5f)
            val target = image(921, "Independent photo", targetUri, .5f, .5f)
            val range = ProEffectBrightnessRange(180, 200, softness = 16, channel = ProEffectRangeChannel.RED)
            val invert = ProEffectInstance(id(922), ProPixelEffect.INVERT)
            val shadow = ProEffectInstance(id(923), ProPixelEffect.NONE, ProGroupShadow.amount(6), strength = 126,
                brightnessRange = range, groupShadow = true, groupShadowSoftness = 3,
                groupShadowColor = ProGroupStrokeColor.GOLD)
            val donorGroup = ProLayerNode.Group(id(924), "Ranged shadow donor",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))),
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(924)), listOf(invert, shadow)))
            val targetGroupId = id(925)
            val mask = ProGroupMask(id(926), targetGroupId, artboard, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 1.0)),
                ProSelectionOperation(ProSelectionCombine.SUBTRACT, ProSelectionShape.Rectangle(.5, .78125, 1.0, 1.0))
            )))
            val targetGroup = ProLayerNode.Group(targetGroupId, "Ranged shadow target",
                listOf(ProLayerNode.Layer(requireNotNull(target.layerId))), mask = mask)
            val clip = ProImageGeometry.recordImport(
                ProLayer(clipUri.toString(), name = "Cyan clip", x = .34375f, y = .859375f,
                    scale = .1875f, layerId = id(927)),
                artboard, placementId = id(1427)
            )
            val clippingNode = ProLayerNode.Layer(requireNotNull(clip.layerId), clippingBase = targetGroupId)
            val initial = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = artboard, layerTree = ProLayerTree(listOf(donorGroup)))
            val destination = initial.copy(layers = listOf(target, clip),
                layerTree = ProLayerTree(listOf(targetGroup, clippingNode)))
            val destinationName = "Independent ranged shadow"
            assertTrue(ProStore.save(storage, destinationName, destination))
            val originalProject = requireNotNull(ProStore.loadNamed(storage, destinationName))
            val work = Work(initial).also { route = it }
            mount(work, storage)

            fun openActions(groupId: String) {
                rule.openProTool("Layers")
                tag("pro-group-$groupId")
                rule.openProTool("Effects")
                tag("pro-effect-actions-open")
                waitText("Saved actions")
            }

            fun assertSamples(bitmap: Bitmap, factor: Int, shadowVisible: Boolean) {
                assertEquals(64 * factor, bitmap.width)
                assertEquals(64 * factor, bitmap.height)
                fun pixel(x: Int, y: Int) = bitmap.getPixel(x * factor, y * factor)
                fun assertGoldShadow(alpha: Int, value: Int) {
                    assertEquals(alpha, Color.alpha(value))
                    for ((expected, observed) in listOf(248 to Color.red(value), 203 to Color.green(value),
                        96 to Color.blue(value))) {
                        assertTrue(kotlin.math.abs(expected - observed) <= 255 / alpha + 1)
                    }
                }

                // The clip can recolor the lower halo, but cannot add coverage beyond it.
                // The group mask removes the equally lit lower-right halo before clipping.
                assertEquals("Group mask", Color.TRANSPARENT, pixel(36, 54))
                assertEquals("Clip overhang", Color.TRANSPARENT, pixel(22, 59))
                assertEquals("Range exclusion", Color.TRANSPARENT, pixel(52, 46))
                assertEquals("Beyond shadow", Color.TRANSPARENT, pixel(57, 28))
                if (shadowVisible) {
                    assertEquals(Color.rgb(191, 191, 100), pixel(28, 28))
                    assertEquals(Color.rgb(172, 191, 100), pixel(44, 28))
                    assertEquals(Color.rgb(140, 198, 240), pixel(44, 46))
                    // At (26,54) and (28,54), three of seven native rows contribute.
                    // The same artboard coordinate at 2× sees six of thirteen rows.
                    val lowerAlpha = if (factor == 1) 54 else 58
                    assertEquals(Color.argb(lowerAlpha, 0, 255, 255), pixel(26, 54))
                    assertGoldShadow(lowerAlpha, pixel(28, 54))
                    if (factor == 1) assertGoldShadow(45, pixel(52, 28))
                } else {
                    assertEquals(Color.rgb(64, 64, 155), pixel(28, 28))
                    assertEquals("Clip before shadow", Color.TRANSPARENT, pixel(26, 54))
                    assertEquals("Halo before shadow", Color.TRANSPARENT, pixel(28, 54))
                }
            }

            fun assertPreview(shadowVisible: Boolean) {
                val document = rule.runOnIdle { work.document.value }
                val preview = ProRaster.renderBoundSources(storage, document, 128, 128, preview = true)
                try { assertSamples(preview, factor = 2, shadowVisible = shadowVisible) }
                finally { preview.recycle() }
            }

            fun assertFinalPng(shadowVisible: Boolean) {
                val output = source(owned, Color.BLACK)
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val monitor = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                        if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                            intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                        } else null
                }
                instrumentation.addMonitor(monitor)
                try {
                    option("Export image…")
                    touch("JPEG · JPG  ▾")
                    touch("PNG · Lossless")
                    touch("Save PNG")
                    waitText("Exported 64 × 64. Original media unchanged.")
                    assertEquals(1, monitor.hits)
                } finally { instrumentation.removeMonitor(monitor) }
                val png = bytes(output)
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                try { assertSamples(decoded, factor = 1, shadowVisible = shadowVisible) }
                finally { decoded.recycle() }
            }

            openActions(donorGroup.id)
            tag("pro-effect-action-save-open")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Ranged gold shadow")
            touch("Save action")
            waitText("Ranged gold shadow")
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            val file = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = file.readBytes()
            val packet = String(actionBytes, Charsets.UTF_8)
            val wire = JSONObject(packet)
            assertEquals(12, wire.getInt("version"))
            assertEquals(packet, ProActionCodec.encode(ProActionCodec.decode(wire, action.id)).toString())
            assertTrue(listOf(donorGroup.id, invert.id, shadow.id, donorUri.toString()).none { packet.contains(it) })
            for (oldVersion in listOf(7, 11)) {
                val failure = runCatching {
                    ProActionCodec.decode(JSONObject(packet).put("version", oldVersion), action.id)
                }.exceptionOrNull()
                assertEquals("Step 1 · Ordered effects · Effect 2: This saved action version does not support Offset shadow ranges.", failure?.message)
            }
            val unqualified = JSONObject(packet)
            unqualified.getJSONArray("steps").getJSONObject(0).getJSONArray("effects").getJSONObject(1).remove("range")
            assertTrue(runCatching { ProActionCodec.decode(unqualified, action.id) }.isFailure)
            val rangedStack = action.pattern as ProEffectActionPattern
            val unrangedAction = action.copy(pattern = ProEffectActionPattern(rangedStack.scope,
                rangedStack.effects.map { it.copy(brightnessRange = null) }))
            assertEquals(7, ProActionCodec.encode(unrangedAction).getInt("version"))
            val budgetFailure = ProActionPreflight.Declined("The resulting shadows exceed the group rendering budget.")
            val large = destination.copy(canvasSize = ProPixelSize(3000, 3000))
            assertTrue(ProMath.valid(large))
            assertEquals(budgetFailure, ProEffectActions.preflight(large, setOf(targetGroup.id), action))
            assertEquals(budgetFailure, ProEffectActions.preflight(destination, setOf(targetGroup.id), action,
                exportSize = ProPixelSize(4096, 4096)))
            touch("Close")

            option("Open project…")
            touch(destinationName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == destination }
            assertPreview(shadowVisible = false)
            assertFinalPng(shadowVisible = false)
            openActions(targetGroup.id)
            tag("pro-effect-action-${action.id}")
            waitText("Ranged shadow target · 0 → 2 effects")
            val (beforeDocument, before) = rule.runOnIdle { work.document.value to work.session.value }
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to Ranged shadow target.")
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            val group = applied.layerTree?.node(targetGroup.id) as ProLayerNode.Group
            val stack = requireNotNull(group.effectStack)
            assertEquals(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, targetGroup.id), stack.owner)
            assertEquals(targetGroup, group.copy(effectStack = null))
            assertSame((beforeDocument.layerTree?.node(targetGroupId) as ProLayerNode.Group).mask, group.mask)
            assertEquals(clippingNode, applied.layerTree?.node(clippingNode.id))
            assertEquals(destination.layers, applied.layers)
            val replayed = stack.effects
            assertEquals(2, replayed.size)
            assertNotEquals(replayed[0].id, replayed[1].id)
            assertTrue(replayed.none { it.id == invert.id || it.id == shadow.id })
            assertEquals(invert.copy(id = replayed[0].id), replayed[0])
            assertEquals(shadow.copy(id = replayed[1].id), replayed[1])
            assertEquals(before.ownerId, after.ownerId)
            assertEquals(before.saveTarget, after.saveTarget)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.contentRevision + 1, after.contentRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(destination, after.history.undo.last().document)
            assertTrue(ProEffectActions.preflight(applied, setOf(targetGroup.id), action, ProEffectActionMode.APPEND)
                is ProActionPreflight.Declined)
            assertTrue(ProEffectActions.preflight(applied, setOf(targetGroup.id), unrangedAction)
                is ProActionPreflight.Declined)
            assertPreview(shadowVisible = true)
            history("Undo")
            rule.waitUntil(15_000) {
                work.document.value == destination && work.session.value.contentRevision == after.contentRevision + 1
            }
            val undone = rule.runOnIdle { work.session.value }
            assertEquals(after.ownerId, undone.ownerId)
            assertEquals(after.saveTarget, undone.saveTarget)
            assertEquals(after.sourceRevision, undone.sourceRevision)
            assertPreview(shadowVisible = false)
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val savedName = "Ranged shadow replay"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            assertFinalPng(shadowVisible = true)
            assertEquals(originalProject, ProStore.loadNamed(storage, destinationName))
            assertArrayEquals(actionBytes, file.readBytes())
            for ((uri, expected) in originals) assertArrayEquals(expected, bytes(uri))
        } finally {
            route?.let { rule.runOnIdle { it.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedPhotoBlendReplaysAcrossNamedPhotosAndExportsTheirCombinedSamples() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-blend-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(160, 160, 160))
            val baseUri = source(owned, Color.rgb(128, 128, 128))
            val leftUri = source(owned, Color.rgb(128, 128, 128))
            val rightUri = source(owned, Color.rgb(64, 64, 64))
            val originals = owned.associateWith(::bytes)
            val size = ProPixelSize(64, 64)
            val donor = image(930, "Blend reference", donorUri, .5f, 1f).copy(blend = ProBlend.MULTIPLY)
            val backdrop = image(931, "Untouched backdrop", baseUri, .5f, 1f)
            val left = image(932, "First photo", leftUri, .25f, .375f)
            val right = image(933, "Second photo", rightUri, .75f, .375f)
            val target = ProDocument(listOf(backdrop, left, right), canvasSize = size)
            assertTrue(ProStore.save(storage, "Independent blend target", target))
            val work = Work(ProDocument(listOf(donor), canvasSize = size))
            route = work
            mount(work, storage)
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            tag("pro-photo-blend-action-save-open")
            waitText("Save photo blend action")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Multiply photos")
            touch("Save action")
            waitText("The selected photos already use this blend mode.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(ProPhotoBlendActionPattern(ProBlend.MULTIPLY), action.pattern)
            val wire = ProActionCodec.encode(action)
            assertEquals(9, wire.getInt("version"))
            assertEquals(action, ProActionCodec.decode(wire, action.id))
            assertTrue(runCatching {
                ProActionCodec.decode(JSONObject(wire.toString()).put("version", 8), action.id)
            }.isFailure)
            touch("Close")

            option("Open project…")
            touch("Independent blend target", scroll = true)
            rule.waitUntil(15_000) { work.document.value == target }
            val beforeHistory = rule.runOnIdle { work.session.value.history }
            val targetIds = setOf(requireNotNull(left.layerId), requireNotNull(right.layerId))
            val oldReview = ProEffectActions.preflight(target, targetIds, action) as ProActionPreflight.Ready
            assertTrue(ProEffectActions.apply(oldReview.plan, target.copy()) is ProActionApplication.Declined)
            assertTrue(ProEffectActions.preflight(target, targetIds, action, ProEffectActionMode.APPEND)
                is ProActionPreflight.Declined)
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("Set blend mode on 2 of 2 selected photos.")
            waitText("First photo · Normal → Multiply")
            waitText("Second photo · Normal → Multiply")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val applied = target.copy(layers = listOf(backdrop, left.copy(blend = ProBlend.MULTIPLY),
                right.copy(blend = ProBlend.MULTIPLY)))
            rule.waitUntil(15_000) { work.document.value == applied }
            val history = rule.runOnIdle { work.session.value.history }
            assertEquals(beforeHistory.undo.size + 1, history.undo.size)
            assertEquals(target, history.undo.last().document)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == target }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }

            val savedName = "Replayed photo blend"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == savedName }
            val priorTarget = rule.runOnIdle { work.session.value.saveTarget }
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                val live = work.session.value.saveTarget
                live.savedRef == priorTarget.savedRef && live.workId != priorTarget.workId &&
                    work.document.value == applied
            }
            assertEquals(target, ProStore.loadNamed(storage, "Independent blend target")?.content?.document)

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            val png = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(Color.rgb(64, 64, 64), decoded.getPixel(16, 32))
                assertEquals(Color.rgb(32, 32, 32), decoded.getPixel(48, 32))
                assertEquals(Color.rgb(128, 128, 128), decoded.getPixel(32, 10))
            } finally {
                decoded.recycle()
            }
            originals.forEach { (uri, source) -> assertArrayEquals(source, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }


    @Test
    fun savedGroupAppearanceReplaysOrderedEffectsAndOpacityAcrossNamedGroups() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-group-appearance-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val size = ProPixelSize(64, 64)
            val donor = image(1600, "Reference child", source(owned, Color.YELLOW), .5f, .8f)
                .copy(opacity = .25f)
            val invert = ProEffectInstance(id(1620), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(1621), ProPixelEffect.THRESHOLD, .75f)
            val sourceId = id(1610)
            val donorMask = ProGroupMask(id(1630), sourceId, size, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(.1, .2, .9, .8)))))
            val sourceGroup = ProLayerNode.Group(sourceId, "Contrast source",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))), opacity = .5f, mask = donorMask,
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, sourceId),
                    listOf(invert, threshold)))
            val sourceDocument = ProDocument(listOf(donor), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = ProLayerTree(listOf(sourceGroup)))
            val left = image(1601, "Dark child", source(owned, Color.rgb(32, 32, 32)), .25f, .375f)
            val hidden = image(1602, "Hidden child", Uri.parse(donor.uri), .25f, .125f)
                .copy(y = .75f, visible = false)
            val right = image(1603, "Midtone child", source(owned, Color.rgb(128, 128, 128)), .75f, .375f)
                .copy(mask = ProSelection(ProSelectionKind.RECTANGLE, centerX = .75f, centerY = .6f,
                    width = .5f, height = .3f))
            val readout = image(1604, "Blue readout", source(owned, Color.BLUE), .5f, .125f)
                .copy(y = 10f / 64f)
            val leftId = id(1611)
            val leftMask = ProGroupMask(id(1631), leftId, size, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE, ProSelectionShape.Rectangle(0.0, .45, 1.0, 1.0)))))
            val leftEffects = listOf(invert.copy(id = id(1622)), threshold.copy(id = id(1623)))
            val leftGroup = ProLayerNode.Group(leftId, "Left group", listOf(
                ProLayerNode.Layer(requireNotNull(left.layerId)),
                ProLayerNode.Layer(requireNotNull(hidden.layerId), locked = true)), mask = leftMask,
                effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, leftId), leftEffects))
            val rightGroup = ProLayerNode.Group(id(1612), "Right group",
                listOf(ProLayerNode.Layer(requireNotNull(right.layerId))), opacity = .25f)
            val readoutGroup = ProLayerNode.Group(id(1613), "Readout group",
                listOf(ProLayerNode.Layer(requireNotNull(readout.layerId))), compositing = ProGroupCompositing.PASS_THROUGH)
            val target = ProDocument(listOf(left, hidden, right, readout), background = ProBackground.TRANSPARENT,
                canvasSize = size, layerTree = ProLayerTree(listOf(leftGroup, rightGroup, readoutGroup)))
            assertTrue(ProMath.valid(sourceDocument))
            assertTrue(ProMath.valid(target))
            val originals = owned.associateWith(::bytes)
            val sourceName = "Group appearance source"
            val targetName = "Group appearance target"
            assertTrue(ProStore.save(storage, sourceName, sourceDocument))
            assertTrue(ProStore.save(storage, targetName, target))
            val originalSource = requireNotNull(ProStore.loadNamed(storage, sourceName))
            val originalTarget = requireNotNull(ProStore.loadNamed(storage, targetName))
            val library = ProActionLibrary(folder)
            val actionDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val point = """{"kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}"""
            val oldWires = mapOf(
                id(1680) to """{"version":3,"id":"${id(1680)}","name":"Legacy group effects","steps":[{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[$point]}]}""",
                id(1681) to """{"version":4,"id":"${id(1681)}","name":"Legacy group opacity","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608}]}""",
                id(1682) to """{"version":10,"id":"${id(1682)}","name":"Legacy photo appearance","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[$point]}]}""",
                id(1683) to """{"version":15,"id":"${id(1683)}","name":"Legacy group visibility","steps":[{"type":"setGroupVisibility","visible":false}]}""",
                id(1684) to """{"version":17,"id":"${id(1684)}","name":"Future group action","steps":[{"type":"futureStep"}]}"""
            )
            oldWires.forEach { (identity, wire) -> File(actionDirectory, "$identity.json").writeText(wire, Charsets.UTF_8) }
            val oldRecords = oldWires.keys.associateWith { File(actionDirectory, "$it.json").readBytes() }
            assertLegacyActionWires()
            val priorLibrary = library.read()
            assertEquals(4, priorLibrary.filterIsInstance<ProActionLibraryEntry.Available>().size)
            assertEquals(1, priorLibrary.filterIsInstance<ProActionLibraryEntry.Unavailable>().size)
            priorLibrary.filterIsInstance<ProActionLibraryEntry.Available>().forEach { entry ->
                assertEquals(oldWires.getValue(entry.id), ProActionCodec.encode(entry.action).toString())
            }

            val work = Work(sourceDocument)
            route = work
            mount(work, storage)
            option("Open project…")
            touch(sourceName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == sourceDocument && work.session.value.saveTarget.savedRef == originalSource.project
            }
            val sourceHistory = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Layers")
            tag("pro-group-${sourceGroup.id}")
            rule.openProTool("Effects")
            tag("pro-effect-actions-open")
            waitText("Group · Contrast source")
            tag("pro-group-appearance-action-save-open")
            waitText("Save group appearance action")
            val actionName = "Half group contrast"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(actionName)
            touch("Save action")
            waitText("The selected groups already use these settings.")
            waitText("Isolated group appearance · 50%")
            waitText("Invert colors → Threshold")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == actionName }.action
            val effects = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT,
                listOf(ProPortableEffect.from(invert), ProPortableEffect.from(threshold)))
            assertEquals(ProGroupAppearanceActionPattern(.5f, effects), action.pattern)
            val actionFile = File(actionDirectory, action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val expectedWire = """{"version":16,"id":"${action.id}","name":"$actionName","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[$point,{"kind":"THRESHOLD","amountBits":1061158912,"strength":255,"enabled":true}]}]}"""
            assertEquals(expectedWire, actionBytes.toString(Charsets.UTF_8))
            assertEquals(action, ProActionCodec.decode(JSONObject(expectedWire), action.id))
            listOf(donor.uri, requireNotNull(donor.layerId), sourceGroup.id, donorMask.id, invert.id, threshold.id)
                .forEach { assertFalse("Action must not capture source ownership: $it", expectedWire.contains(it)) }
            fun malformed(edit: (JSONObject) -> Unit) {
                val candidate = JSONObject(expectedWire).also(edit)
                assertTrue(candidate.toString(), runCatching { ProActionCodec.decode(candidate, action.id) }.isFailure)
            }
            malformed {
                val steps = it.getJSONArray("steps")
                it.put("steps", JSONArray().put(steps.getJSONObject(1)).put(steps.getJSONObject(0)))
            }
            malformed { it.put("version", 15) }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("opacityBits", Float.NaN.toRawBits()) }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("type", "setPhotoOpacity") }
            malformed { it.getJSONArray("steps").getJSONObject(1).put("scope", "LAYER_CONTENT") }
            malformed { it.getJSONArray("steps").getJSONObject(1).put("sourceId", sourceGroup.id) }
            malformed { it.getJSONArray("steps").put(JSONObject().put("type", "setGroupVisibility").put("visible", false)) }
            assertEquals(sourceDocument to sourceHistory, rule.runOnIdle { work.document.value to work.session.value.history })
            assertEquals(originalSource, ProStore.loadNamed(storage, sourceName))
            touch("Close")

            option("Open project…")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasText(targetName) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == target && work.session.value.saveTarget.savedRef == originalTarget.project
            }
            val before = rule.runOnIdle { work.session.value }
            val beforeDocument = rule.runOnIdle { work.document.value }
            val beforePixels = listOf(Color.WHITE, Color.argb(64, 128, 128, 128), Color.BLUE)
            val afterPixels = listOf(Color.argb(128, 255, 255, 255), Color.argb(128, 0, 0, 0), Color.BLUE)
            assertEquals(beforePixels, samples(storage, beforeDocument))
            rule.openProTool("Layers")
            tag("pro-group-select")
            // Tap opposite tree order; the review and atomic replay must retain tree order.
            tag("pro-group-${rightGroup.id}")
            tag("pro-group-${leftGroup.id}")
            fun review() {
                tag("pro-effect-actions-multi")
                waitText("Saved actions")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                tag("pro-effect-action-${action.id}")
            }
            fun checkReview() {
                waitText("Apply ordered effects and opacity to 2 of 2 selected groups.")
                waitText("Invert colors → Threshold")
                listOf("Left group · 2 → 2 effects", "Left group opacity · 100% → 50%",
                    "Right group · 0 → 2 effects", "Right group opacity · 25% → 50%").forEach {
                    rule.onNodeWithText(it).performScrollTo().assertIsDisplayed()
                }
                rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
                rule.onNodeWithText("Readout group · 0 → 2 effects").assertDoesNotExist()
            }
            fun assertUnchanged() {
                val current = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(beforeDocument, current.first)
                assertEquals(before.history, current.second.history)
                assertEquals(before.contentRevision, current.second.contentRevision)
                assertEquals(before.sourceRevision, current.second.sourceRevision)
                assertEquals(before.saveTarget, current.second.saveTarget)
                assertEquals(beforePixels, samples(storage, current.first))
            }
            review()
            checkReview()
            val plan = (ProEffectActions.preflight(beforeDocument, setOf(rightGroup.id, leftGroup.id), action) as
                ProActionPreflight.Ready).plan
            val targets = plan.targets.filterIsInstance<ProGroupAppearanceTarget>()
            assertEquals(listOf(leftGroup.id, rightGroup.id), targets.map { it.id })
            assertEquals(listOf(false, true), targets.map { it.effectTarget.changes })
            assertEquals(listOf(1f, .25f), targets.map { it.opacity.existingOpacity })
            assertEquals(listOf(.5f, .5f), targets.map { it.opacity.resultingOpacity })
            assertEquals(2, plan.changedCount)
            assertTrue(ProEffectActions.apply(plan, beforeDocument.copy()) is ProActionApplication.Declined)
            assertTrue(ProEffectActions.preflight(beforeDocument, setOf(leftGroup.id, rightGroup.id), action,
                ProEffectActionMode.APPEND) is ProActionPreflight.Declined)
            val oldApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            touch("Close")
            tag("pro-group-${readoutGroup.id}")
            review()
            val incompatible = "Readout group must use Isolated compositing for saved actions."
            waitText(incompatible)
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            rule.runOnIdle { oldApply() }
            assertUnchanged()
            rule.onNodeWithText(incompatible).performScrollTo().assertIsDisplayed()
            touch("Close")
            tag("pro-group-${readoutGroup.id}")
            review()
            checkReview()
            rule.runOnIdle { oldApply() }
            assertUnchanged()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 groups.")

            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(beforeDocument, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            beforeDocument.layers.zip(applied.layers).forEach { (original, result) -> assertSame(original, result) }
            val tree = requireNotNull(applied.layerTree)
            val changedLeft = tree.node(leftGroup.id) as ProLayerNode.Group
            val changedRight = tree.node(rightGroup.id) as ProLayerNode.Group
            assertEquals(leftGroup.copy(opacity = .5f), changedLeft)
            assertEquals(rightGroup.copy(opacity = .5f), changedRight.copy(effectStack = null))
            assertEquals(readoutGroup, tree.node(readoutGroup.id))
            val priorLeft = requireNotNull(beforeDocument.layerTree).node(leftGroup.id) as ProLayerNode.Group
            assertSame(priorLeft.effectStack, changedLeft.effectStack)
            assertEquals(leftEffects.map { it.id }, requireNotNull(changedLeft.effectStack).effects.map { it.id })
            val newStack = requireNotNull(changedRight.effectStack)
            assertEquals(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, rightGroup.id), newStack.owner)
            assertEquals(effects.effects, newStack.effects.map(ProPortableEffect::from))
            assertEquals(6, (listOf(invert.id, threshold.id) + leftEffects.map { it.id } +
                newStack.effects.map { it.id }).distinct().size)
            assertEquals(leftMask, changedLeft.mask)
            assertEquals(right.mask, applied.layers[2].mask)
            assertFalse(applied.layers[1].visible)
            assertEquals(leftGroup.children, changedLeft.children)
            // 32 -> 223 -> white; 128 -> 127 -> black at threshold 191.
            // Reversed effects make the right witness white; omitted opacity leaves alpha 255 or 64.
            assertEquals(afterPixels, samples(storage, applied))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == beforeDocument }
            assertEquals(beforePixels, samples(storage, work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            assertEquals(afterPixels, samples(storage, work.document.value))

            val resultName = "Group appearance result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(afterPixels, samples(storage, work.document.value))
            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(afterPixels, listOf(decoded.getPixel(16, 32), decoded.getPixel(48, 32), decoded.getPixel(32, 10)))
                assertEquals("The Group composition mask survives replay", Color.TRANSPARENT, decoded.getPixel(16, 24))
                assertEquals("The photo mask survives replay", Color.TRANSPARENT, decoded.getPixel(48, 24))
                assertEquals("The hidden locked child stays hidden", Color.TRANSPARENT, decoded.getPixel(16, 48))
            } finally { decoded.recycle() }
            assertEquals(originalSource, ProStore.loadNamed(storage, sourceName))
            assertEquals(originalTarget, ProStore.loadNamed(storage, targetName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            assertEquals(action, library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.id == action.id }.action)
            oldRecords.forEach { (identity, content) ->
                assertArrayEquals(content, File(actionDirectory, "$identity.json").readBytes())
            }
            originals.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedPhotoAppearanceAppliesOrderedEffectsBlendAndOpacityAsOneNamedEdit() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-appearance-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(160, 160, 160))
            val leftUri = source(owned, Color.rgb(128, 128, 128))
            val rightUri = source(owned, Color.rgb(64, 64, 64))
            val originals = owned.associateWith(::bytes)
            val size = ProPixelSize(64, 64)
            val donor = image(940, "Appearance donor", donorUri, .5f, .8f)
                .copy(blend = ProBlend.MULTIPLY, opacity = .5f)
            val invert = ProEffectInstance(id(944), ProPixelEffect.INVERT)
            val authored = donor.copy(effectStack = ProEffectStack(requireNotNull(donor.effectOwner()), listOf(invert)))
            val backdrop = image(941, "Untouched backdrop", leftUri, .5f, 1f)
            val left = image(942, "Left photo", leftUri, .25f, .375f)
            val right = image(943, "Right photo", rightUri, .75f, .375f)
            val project = ProDocument(listOf(backdrop, left, right), canvasSize = size)
            val originalName = "Appearance target"
            assertTrue(ProStore.save(storage, originalName, project))
            val work = Work(ProDocument(listOf(authored), canvasSize = size))
            mounted = work
            mount(work, storage)
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            tag("pro-photo-appearance-action-save-open")
            waitText("Save photo appearance action")
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement("Half-strength inverted multiply")
            touch("Save action")
            waitText("The selected photos already use these settings.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            val wire = ProActionCodec.encode(action)
            val steps = wire.getJSONArray("steps")
            assertEquals(10, wire.getInt("version"))
            assertEquals(listOf("setPhotoBlendMode", "setPhotoOpacity", "replaceOrderedEffects"),
                (0 until steps.length()).map { steps.getJSONObject(it).getString("type") })
            assertEquals(action, ProActionCodec.decode(wire, action.id))
            val incorrect = JSONObject(wire.toString()).put("steps", org.json.JSONArray()
                .put(steps.getJSONObject(1)).put(steps.getJSONObject(0)).put(steps.getJSONObject(2)))
            assertTrue(runCatching { ProActionCodec.decode(incorrect, action.id) }.isFailure)
            touch("Close")

            option("Open project…")
            touch(originalName, scroll = true)
            rule.waitUntil(15_000) { work.document.value == project }
            val priorHistory = rule.runOnIdle { work.session.value.history }
            val ids = setOf(requireNotNull(left.layerId), requireNotNull(right.layerId))
            val oldReview = ProEffectActions.preflight(project, ids, action) as ProActionPreflight.Ready
            assertTrue(ProEffectActions.apply(oldReview.plan, project.copy()) is ProActionApplication.Declined)
            assertTrue(ProEffectActions.preflight(project, ids, action, ProEffectActionMode.APPEND) is ProActionPreflight.Declined)

            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("Apply effects, blend and opacity to 2 of 2 selected photos.")
            waitText("Left photo · 0 → 1 effects")
            waitText("Right photo · 0 → 1 effects")
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val edited = rule.runOnIdle {
                val result = work.document.value
                val history = work.session.value.history
                assertEquals(priorHistory.undo.size + 1, history.undo.size)
                assertEquals(project, history.undo.last().document)
                result
            }
            assertEquals(backdrop, edited.layers.first())
            val instanceIds = edited.layers.drop(1).zip(listOf(left, right)).map { (actual, original) ->
                val stack = requireNotNull(actual.effectStack)
                assertEquals(original.copy(blend = ProBlend.MULTIPLY, opacity = .5f), actual.copy(effectStack = null))
                assertEquals(original.effectOwner(), stack.owner)
                val effect = stack.effects.single()
                assertEquals(invert.copy(id = effect.id), effect)
                effect.id
            }
            assertEquals(2, instanceIds.distinct().size)
            assertFalse(invert.id in instanceIds)
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == project }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == edited }

            val savedName = "Replayed photo appearance"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == savedName }
            val saved = rule.runOnIdle { work.session.value.saveTarget }
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                val live = work.session.value.saveTarget
                live.savedRef == saved.savedRef && live.workId != saved.workId && work.document.value == edited
            }
            assertEquals(project, ProStore.loadNamed(storage, originalName)?.content?.document)

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            val png = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(Color.rgb(96, 96, 96), decoded.getPixel(16, 32))
                assertEquals(Color.rgb(112, 112, 112), decoded.getPixel(48, 32))
                assertEquals(Color.rgb(128, 128, 128), decoded.getPixel(32, 10))
            } finally {
                decoded.recycle()
            }
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            mounted?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedHiddenPhotoVisibilityReplaysAcrossNamedSiblingPhotos() =
        replayPhotoVisibility(visible = false)

    @Test
    fun savedShownPhotoVisibilityReplaysMixedSelectionWithOneUndo() =
        replayPhotoVisibility(visible = true)

    private fun replayPhotoVisibility(visible: Boolean) {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-vis-action-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val size = ProPixelSize(64, 64)
            val backdropColor = Color.rgb(32, 64, 96)
            val leftColor = Color.rgb(224, 40, 24)
            val rightColor = Color.rgb(16, 200, 72)
            val donor = image(1100, "Visibility reference", source(owned, Color.YELLOW), .5f, 1f)
                .copy(visible = visible)
            val backdrop = image(1101, "Untouched backdrop", source(owned, backdropColor), .5f, 1f)
            val left = image(1102, "First photo", source(owned, leftColor), .25f, .375f)
                .copy(visible = !visible)
            val right = image(1103, "Second photo", source(owned, rightColor), .75f, .375f)
            val sourceDocument = ProDocument(listOf(donor), canvasSize = size)
            val target = ProDocument(listOf(backdrop, left, right), canvasSize = size,
                layerTree = ProLayerTree(listOf(backdrop, left, right).map {
                    ProLayerNode.Layer(requireNotNull(it.layerId))
                }))
            val originalBytes = owned.associateWith(::bytes)
            val targetName = "Visibility target"
            assertTrue(ProStore.save(storage, targetName, target))
            val originalProject = requireNotNull(ProStore.loadNamed(storage, targetName))
            val library = ProActionLibrary(folder)
            val actionDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val oldWires = mapOf(
                id(1180) to """{"version":1,"id":"${id(1180)}","name":"Legacy invert","steps":[{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[{"kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}]}]}""",
                id(1181) to """{"version":5,"id":"${id(1181)}","name":"Legacy photo opacity","steps":[{"type":"setPhotoOpacity","opacityBits":1056964608}]}""",
                id(1182) to """{"version":15,"id":"${id(1182)}","name":"Future action","steps":[{"type":"futureStep"}]}"""
            )
            oldWires.forEach { (identity, wire) -> File(actionDirectory, "$identity.json").writeText(wire, Charsets.UTF_8) }
            val oldRecords = oldWires.keys.associateWith { File(actionDirectory, "$it.json").readBytes() }
            assertLegacyActionWires()
            val beforeLibrary = library.read()
            assertEquals(2, beforeLibrary.filterIsInstance<ProActionLibraryEntry.Available>().size)
            assertEquals(1, beforeLibrary.filterIsInstance<ProActionLibraryEntry.Unavailable>().size)

            val work = Work(sourceDocument)
            route = work
            mount(work, storage)
            val sourceHistory = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            tag("pro-photo-visibility-action-save-open")
            waitText("Save photo visibility action")
            val label = if (visible) "Shown" else "Hidden"
            waitText("Photo visibility · $label")
            val actionName = if (visible) "Show selected photos" else "Hide selected photos"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(actionName)
            touch("Save action")
            waitText("The selected photos already use this visibility.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == actionName }.action
            assertEquals(ProPhotoVisibilityActionPattern(visible), action.pattern)
            val actionFile = File(actionDirectory, action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val packet = actionBytes.toString(Charsets.UTF_8)
            assertEquals("""{"version":14,"id":"${action.id}","name":"$actionName","steps":[{"type":"setPhotoVisibility","visible":$visible}]}""", packet)
            assertEquals(action, ProActionCodec.decode(JSONObject(packet), action.id))
            assertFalse(packet.contains(donor.uri))
            assertFalse(packet.contains(requireNotNull(donor.layerId)))
            assertFalse(packet.contains(donor.name))
            fun malformed(edit: (JSONObject) -> Unit) {
                val candidate = JSONObject(packet).also(edit)
                assertTrue(candidate.toString(), runCatching { ProActionCodec.decode(candidate, action.id) }.isFailure)
            }
            for (badValue in listOf<Any>("true", "false", 0, 1, JSONObject.NULL)) {
                malformed { it.getJSONArray("steps").getJSONObject(0).put("visible", badValue) }
            }
            malformed { it.getJSONArray("steps").getJSONObject(0).remove("visible") }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("sourceId", donor.layerId) }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("type", "setPhotoOpacity") }
            malformed { it.getJSONArray("steps").put(JSONObject().put("type", "setPhotoVisibility").put("visible", visible)) }
            malformed { it.put("version", 13) }
            malformed { it.put("version", 15) }
            assertEquals(sourceDocument to sourceHistory, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == target && work.session.value.saveTarget.savedRef == originalProject.project
            }
            val before = rule.runOnIdle { work.session.value }
            val beforePixels = listOf(if (visible) backdropColor else leftColor, rightColor, backdropColor)
            val beforeDocument = rule.runOnIdle { work.document.value }
            val afterPixels = if (visible) listOf(leftColor, rightColor, backdropColor)
                else listOf(backdropColor, backdropColor, backdropColor)
            assertEquals(beforePixels, samples(storage, target))
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            val changedCount = if (visible) 1 else 2
            waitText("Set visibility on $changedCount of 2 selected photos.")
            val firstBefore = if (visible) "Hidden" else "Shown"
            rule.onNodeWithText("First photo · $firstBefore → $label").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Second photo · Shown → $label").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
            assertEquals(target to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            tag("pro-effect-action-apply", scroll = false)
            waitText(if (visible) "Action applied to 1 layer." else "Action applied to 2 layers.")
            val expected = target.copy(layers = listOf(backdrop, left.copy(visible = visible), right.copy(visible = visible)))
            rule.waitUntil(15_000) { work.document.value == expected }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(target, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertSame(beforeDocument.layerTree, applied.layerTree)
            assertSame(beforeDocument.layers[0], applied.layers[0])
            assertEquals(beforeDocument.layers[2].copy(visible = visible), applied.layers[2])
            assertEquals(afterPixels, samples(storage, applied))

            // The same selection remains owned after the single commit; a no-op must not add history.
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("The selected photos already use this visibility.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            touch("Close")
            assertEquals(applied to after.history, rule.runOnIdle { work.document.value to work.session.value.history })
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == target }
            assertEquals(beforePixels, samples(storage, work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            assertEquals(afterPixels, samples(storage, work.document.value))

            val savedName = if (visible) "Shown action result" else "Hidden action result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(savedName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(afterPixels, samples(storage, work.document.value))
            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(afterPixels, listOf(decoded.getPixel(16, 32), decoded.getPixel(48, 32), decoded.getPixel(32, 10)))
                for ((x, y) in listOf(4 to 4, 60 to 4, 4 to 60, 60 to 60)) {
                    assertEquals(backdropColor, decoded.getPixel(x, y))
                }
            } finally { decoded.recycle() }
            assertEquals(originalProject, ProStore.loadNamed(storage, targetName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            oldRecords.forEach { (identity, oldBytes) ->
                assertArrayEquals(oldBytes, File(actionDirectory, "$identity.json").readBytes())
            }
            assertEquals(beforeLibrary, library.read().filterNot { it.id == action.id })
            originalBytes.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedPhotoVisibilityKeepsStaleAndIncompatibleTargetsUnchanged() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-vis-guards-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val alternate = image(1200, "Alternate photo", source(owned, Color.BLUE), .5f, 1f)
            val first = image(1201, "First photo", source(owned, Color.RED), .25f, .375f)
            val second = image(1202, "Second photo", source(owned, Color.GREEN), .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Shape marker", layerId = id(1203),
                x = .5f, y = .15f, scale = .25f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.YELLOW, filled = true)))))
            val layers = listOf(alternate, first, second, marker)
            val document = ProDocument(layers, canvasSize = ProPixelSize(64, 64),
                layerTree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }))
            val originals = owned.associateWith(::bytes)
            val action = ProActionLibrary(folder).save("Hide selected photos", ProPhotoVisibilityActionPattern(false))
            val actionFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val work = Work(document)
            route = work
            mount(work, storage)
            val before = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            fun review() {
                tag("pro-effect-actions-multi")
                tag("pro-effect-action-${action.id}")
            }
            review()
            waitText("Set visibility on 2 of 2 selected photos.")
            val oldApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            touch("Close")
            tag("pro-layer-3")
            review()
            waitText("This visibility action needs only native photo layers.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            rule.runOnIdle { oldApply() }
            assertEquals(document to before, rule.runOnIdle { work.document.value to work.session.value.history })
            rule.onNodeWithText("This visibility action needs only native photo layers.").performScrollTo().assertIsDisplayed()
            touch("Close")
            tag("pro-layer-3")
            tag("pro-layer-1")
            tag("pro-layer-0")
            review()
            waitText("Set visibility on 2 of 2 selected photos.")
            rule.onNodeWithText("Alternate photo · Shown → Hidden").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Second photo · Shown → Hidden").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("First photo · Shown → Hidden").assertDoesNotExist()
            rule.runOnIdle { oldApply() }
            assertEquals(document to before, rule.runOnIdle { work.document.value to work.session.value.history })
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val expected = document.copy(layers = listOf(alternate.copy(visible = false), first,
                second.copy(visible = false), marker))
            rule.waitUntil(15_000) { work.document.value == expected }
            val after = rule.runOnIdle { work.session.value.history }
            assertEquals(before.undo.size + 1, after.undo.size)
            assertEquals(document, after.undo.last().document)
            assertSame(first, work.document.value.layers[1])
            assertSame(marker, work.document.value.layers[3])
            assertArrayEquals(actionBytes, actionFile.readBytes())
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }



    @Test
    fun savedHiddenGroupVisibilityReplaysAcrossNamedSiblingGroups() =
        replayGroupVisibility(visible = false)

    @Test
    fun savedShownGroupVisibilityKeepsHiddenChildrenThroughOneUndo() =
        replayGroupVisibility(visible = true)

    private fun replayGroupVisibility(visible: Boolean) {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-group-vis-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val size = ProPixelSize(64, 64)
            val backdropColor = Color.rgb(32, 64, 96)
            val leftColor = Color.rgb(224, 40, 24)
            val rightColor = Color.rgb(16, 200, 72)
            // The Group's own flag deliberately disagrees with its child. Capture must
            // not derive visibility from the child's flag or the rendered result.
            val donor = image(1300, "Reference child", source(owned, Color.YELLOW), .5f, 1f)
                .copy(visible = !visible)
            val donorGroup = ProLayerNode.Group(id(1310), "Visibility reference",
                listOf(ProLayerNode.Layer(requireNotNull(donor.layerId))), visible = visible)
            val sourceDocument = ProDocument(listOf(donor), canvasSize = size,
                layerTree = ProLayerTree(listOf(donorGroup)))
            val backdrop = image(1301, "Untouched backdrop", source(owned, backdropColor), .5f, 1f)
            val left = image(1302, "Left child", source(owned, leftColor), .25f, .375f)
            val hidden = image(1303, "Hidden child", source(owned, Color.YELLOW), .25f, .125f)
                .copy(y = .75f, visible = false)
            val right = image(1304, "Right child", source(owned, rightColor), .75f, .375f)
            val readout = image(1305, "Blue readout", source(owned, Color.BLUE), .5f, .125f)
                .copy(y = 10f / 64f)
            val leftGroup = ProLayerNode.Group(id(1311), "Left group", listOf(
                ProLayerNode.Layer(requireNotNull(left.layerId)),
                ProLayerNode.Layer(requireNotNull(hidden.layerId), locked = true)), visible = !visible)
            val rightGroup = ProLayerNode.Group(id(1312), "Right group",
                listOf(ProLayerNode.Layer(requireNotNull(right.layerId))), compositing = ProGroupCompositing.PASS_THROUGH)
            val readoutGroup = ProLayerNode.Group(id(1313), "Readout group",
                listOf(ProLayerNode.Layer(requireNotNull(readout.layerId))))
            val target = ProDocument(listOf(backdrop, left, hidden, right, readout), canvasSize = size,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(backdrop.layerId)),
                    leftGroup, rightGroup, readoutGroup)))
            assertTrue(ProMath.valid(sourceDocument))
            assertTrue(ProMath.valid(target))
            val originals = owned.associateWith(::bytes)
            val sourceName = "Group visibility source"
            val targetName = "Group visibility target"
            assertTrue(ProStore.save(storage, sourceName, sourceDocument))
            assertTrue(ProStore.save(storage, targetName, target))
            val originalSource = requireNotNull(ProStore.loadNamed(storage, sourceName))
            val originalTarget = requireNotNull(ProStore.loadNamed(storage, targetName))
            val library = ProActionLibrary(folder)
            val actionDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val oldWires = mapOf(
                id(1380) to """{"version":4,"id":"${id(1380)}","name":"Legacy group opacity","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608}]}""",
                id(1381) to """{"version":14,"id":"${id(1381)}","name":"Legacy photo visibility","steps":[{"type":"setPhotoVisibility","visible":false}]}""",
                id(1382) to """{"version":16,"id":"${id(1382)}","name":"Future action","steps":[{"type":"futureStep"}]}"""
            )
            oldWires.forEach { (identity, wire) -> File(actionDirectory, "$identity.json").writeText(wire, Charsets.UTF_8) }
            val oldRecords = oldWires.keys.associateWith { File(actionDirectory, "$it.json").readBytes() }
            assertLegacyActionWires()
            val beforeLibrary = library.read()
            assertEquals(2, beforeLibrary.filterIsInstance<ProActionLibraryEntry.Available>().size)
            assertEquals(1, beforeLibrary.filterIsInstance<ProActionLibraryEntry.Unavailable>().size)
            fun groupPixels(document: ProDocument): List<Int> {
                val rendered = ProRaster.renderBoundSources(storage, document, 64, 64, preview = false)
                try {
                    return listOf(rendered.getPixel(16, 32), rendered.getPixel(48, 32),
                        rendered.getPixel(32, 10), rendered.getPixel(16, 48))
                } finally { rendered.recycle() }
            }

            val work = Work(sourceDocument)
            route = work
            mount(work, storage)
            val sourceHistory = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Layers")
            tag("pro-group-${donorGroup.id}")
            rule.openProTool("Effects")
            tag("pro-effect-actions-open")
            tag("pro-group-visibility-action-save-open")
            waitText("Save group visibility action")
            val label = if (visible) "Shown" else "Hidden"
            waitText("Group visibility · $label")
            val actionName = if (visible) "Show selected groups" else "Hide selected groups"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(actionName)
            touch("Save action")
            waitText("The selected groups already use this visibility.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == actionName }.action
            assertEquals(ProGroupVisibilityActionPattern(visible), action.pattern)
            val actionFile = File(actionDirectory, action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val packet = actionBytes.toString(Charsets.UTF_8)
            assertEquals("""{"version":15,"id":"${action.id}","name":"$actionName","steps":[{"type":"setGroupVisibility","visible":$visible}]}""", packet)
            assertEquals(action, ProActionCodec.decode(JSONObject(packet), action.id))
            assertFalse(packet.contains(donor.uri))
            assertFalse(packet.contains(requireNotNull(donor.layerId)))
            assertFalse(packet.contains(donorGroup.id))
            assertFalse(packet.contains(donorGroup.name))
            fun malformed(edit: (JSONObject) -> Unit) {
                val candidate = JSONObject(packet).also(edit)
                assertTrue(candidate.toString(), runCatching { ProActionCodec.decode(candidate, action.id) }.isFailure)
            }
            for (badValue in listOf<Any>("true", "false", 0, 1, JSONObject.NULL)) {
                malformed { it.getJSONArray("steps").getJSONObject(0).put("visible", badValue) }
            }
            malformed { it.getJSONArray("steps").getJSONObject(0).remove("visible") }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("sourceId", donorGroup.id) }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("type", "setPhotoVisibility") }
            malformed { it.getJSONArray("steps").put(JSONObject().put("type", "setGroupVisibility").put("visible", visible)) }
            malformed { it.put("version", 14) }
            malformed { it.put("version", 16) }
            assertEquals(sourceDocument to sourceHistory, rule.runOnIdle { work.document.value to work.session.value.history })
            assertEquals(originalSource, ProStore.loadNamed(storage, sourceName))
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == target && work.session.value.saveTarget.savedRef == originalTarget.project
            }
            val before = rule.runOnIdle { work.session.value }
            val beforeDocument = rule.runOnIdle { work.document.value }
            val beforePixels = listOf(if (visible) backdropColor else leftColor, rightColor, Color.BLUE, backdropColor)
            val afterPixels = if (visible) listOf(leftColor, rightColor, Color.BLUE, backdropColor)
                else listOf(backdropColor, backdropColor, Color.BLUE, backdropColor)
            assertEquals(beforePixels, groupPixels(beforeDocument))
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-group-${rightGroup.id}")
            tag("pro-group-${leftGroup.id}")
            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            val changedCount = if (visible) 1 else 2
            waitText("Set visibility on $changedCount of 2 selected groups.")
            val firstBefore = if (visible) "Hidden" else "Shown"
            rule.onNodeWithText("Left group · $firstBefore → $label").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Right group · Shown → $label").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Readout group · Shown → $label").assertDoesNotExist()
            rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
            val plan = (ProEffectActions.preflight(beforeDocument, setOf(rightGroup.id, leftGroup.id), action) as
                ProActionPreflight.Ready).plan
            assertEquals(listOf(
                ProGroupVisibilityActionTarget(leftGroup.id, leftGroup.name, !visible, visible),
                ProGroupVisibilityActionTarget(rightGroup.id, rightGroup.name, true, visible)), plan.targets)
            assertEquals(changedCount, plan.changedCount)
            assertEquals(target to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            tag("pro-effect-action-apply", scroll = false)
            waitText(if (visible) "Action applied to 1 group." else "Action applied to 2 groups.")
            val expected = target.copy(layerTree = ProLayerTree(listOf(
                ProLayerNode.Layer(requireNotNull(backdrop.layerId)),
                leftGroup.copy(visible = visible), rightGroup.copy(visible = visible), readoutGroup)))
            rule.waitUntil(15_000) { work.document.value == expected }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(target, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            beforeDocument.layers.zip(applied.layers).forEach { (original, result) -> assertSame(original, result) }
            assertEquals(readoutGroup, requireNotNull(applied.layerTree).node(readoutGroup.id))
            assertEquals(leftGroup.children, (requireNotNull(applied.layerTree).node(leftGroup.id) as ProLayerNode.Group).children)
            assertEquals(rightGroup.compositing,
                (requireNotNull(applied.layerTree).node(rightGroup.id) as ProLayerNode.Group).compositing)
            assertFalse(applied.layers[2].visible)
            assertEquals(afterPixels, groupPixels(applied))

            tag("pro-effect-actions-multi")
            tag("pro-effect-action-${action.id}")
            waitText("The selected groups already use this visibility.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            touch("Close")
            assertEquals(applied to after.history, rule.runOnIdle { work.document.value to work.session.value.history })
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == target }
            assertEquals(beforePixels, groupPixels(work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            assertEquals(afterPixels, groupPixels(work.document.value))

            val resultName = if (visible) "Shown group result" else "Hidden group result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(afterPixels, groupPixels(work.document.value))
            assertFalse(work.document.value.layers[2].visible)
            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(afterPixels, listOf(decoded.getPixel(16, 32), decoded.getPixel(48, 32),
                    decoded.getPixel(32, 10), decoded.getPixel(16, 48)))
                for ((x, y) in listOf(4 to 4, 60 to 4, 4 to 60, 60 to 60)) {
                    assertEquals(backdropColor, decoded.getPixel(x, y))
                }
            } finally { decoded.recycle() }
            assertEquals(originalSource, ProStore.loadNamed(storage, sourceName))
            assertEquals(originalTarget, ProStore.loadNamed(storage, targetName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            oldRecords.forEach { (identity, oldBytes) ->
                assertArrayEquals(oldBytes, File(actionDirectory, "$identity.json").readBytes())
            }
            assertEquals(beforeLibrary, library.read().filterNot { it.id == action.id })
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun savedGroupVisibilityKeepsStaleAndIncompatibleTargetsUnchanged() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-group-vis-guards-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val alternate = image(1400, "Alternate child", source(owned, Color.BLUE), .5f, 1f)
            val first = image(1401, "First child", source(owned, Color.RED), .25f, .375f)
            val second = image(1402, "Second child", source(owned, Color.GREEN), .75f, .375f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Shape marker", layerId = id(1403),
                x = .5f, y = .15f, scale = .25f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.YELLOW, filled = true)))))
            val alternateGroup = ProLayerNode.Group(id(1410), "Alternate group",
                listOf(ProLayerNode.Layer(requireNotNull(alternate.layerId))))
            val firstGroup = ProLayerNode.Group(id(1411), "First group",
                listOf(ProLayerNode.Layer(requireNotNull(first.layerId))))
            val secondGroup = ProLayerNode.Group(id(1412), "Second group",
                listOf(ProLayerNode.Layer(requireNotNull(second.layerId))), compositing = ProGroupCompositing.PASS_THROUGH)
            val document = ProDocument(listOf(alternate, first, second, marker), canvasSize = ProPixelSize(64, 64),
                layerTree = ProLayerTree(listOf(alternateGroup, firstGroup, secondGroup,
                    ProLayerNode.Layer(requireNotNull(marker.layerId)))))
            val originals = owned.associateWith(::bytes)
            val action = ProActionLibrary(folder).save("Hide selected groups", ProGroupVisibilityActionPattern(false))
            val actionFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val work = Work(document)
            route = work
            mount(work, storage)
            val before = rule.runOnIdle { work.session.value }
            val beforePixels = samples(storage, document)
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-group-${firstGroup.id}")
            tag("pro-group-${secondGroup.id}")
            fun review() {
                tag("pro-effect-actions-multi")
                tag("pro-effect-action-${action.id}")
            }
            review()
            waitText("Set visibility on 2 of 2 selected groups.")
            val oldApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            touch("Close")
            tag("pro-layer-3")
            review()
            val incompatible = "This visibility action needs sibling groups. Select only groups at the same level."
            waitText(incompatible)
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            rule.runOnIdle { oldApply() }
            assertEquals(document to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            assertEquals(before.contentRevision, work.session.value.contentRevision)
            assertEquals(before.sourceRevision, work.session.value.sourceRevision)
            assertEquals(before.saveTarget, work.session.value.saveTarget)
            assertEquals(beforePixels, samples(storage, work.document.value))
            rule.onNodeWithText(incompatible).performScrollTo().assertIsDisplayed()
            touch("Close")
            tag("pro-layer-3")
            tag("pro-group-${firstGroup.id}")
            tag("pro-group-${alternateGroup.id}")
            review()
            waitText("Set visibility on 2 of 2 selected groups.")
            rule.onNodeWithText("Alternate group · Shown → Hidden").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Second group · Shown → Hidden").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("First group · Shown → Hidden").assertDoesNotExist()
            rule.runOnIdle { oldApply() }
            assertEquals(document to before.history, rule.runOnIdle { work.document.value to work.session.value.history })
            assertEquals(before.contentRevision, work.session.value.contentRevision)
            assertEquals(before.sourceRevision, work.session.value.sourceRevision)
            assertEquals(beforePixels, samples(storage, work.document.value))
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 groups.")
            val expected = document.copy(layerTree = ProLayerTree(listOf(
                alternateGroup.copy(visible = false), firstGroup, secondGroup.copy(visible = false),
                ProLayerNode.Layer(requireNotNull(marker.layerId)))))
            rule.waitUntil(15_000) { work.document.value == expected }
            val after = rule.runOnIdle { work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(document, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            document.layers.zip(work.document.value.layers).forEach { (original, result) -> assertSame(original, result) }
            assertEquals(firstGroup, requireNotNull(work.document.value.layerTree).node(firstGroup.id))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }


    @Test
    fun savedBlendAndOpacityKeepsEachPhotosEffectsAcrossIndependentNamedReopenAndPng() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-blend-pair-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val size = ProPixelSize(64, 64)
            val donor = image(1800, "Pair reference", source(owned, Color.rgb(160, 160, 160)), .5f, 1f)
                .copy(blend = ProBlend.MULTIPLY, opacity = .5f)
            val donorDocument = ProDocument(listOf(donor), canvasSize = size)
            assertNull(donor.effectStack)
            val backdrop = image(1801, "Untouched backdrop", source(owned, Color.rgb(128, 128, 128)), .5f, 1f)
            val leftBase = image(1802, "Masked photo", source(owned, Color.rgb(64, 64, 64)), .25f, .375f)
            val leftBytes = bytes(Uri.parse(leftBase.uri))
            val digest = MessageDigest.getInstance("SHA-256").digest(leftBytes).joinToString("") { "%02x".format(it) }
            val invert = ProEffectInstance(id(1820), ProPixelEffect.INVERT)
            val effectMask = ProPaintedEffectMask(id(1830), invert.id, requireNotNull(leftBase.layerId),
                requireNotNull(leftBase.nativePlacementId),
                ProMaskSourceRef(digest, leftBytes.size.toLong(), size),
                ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0))))
            val left = leftBase.copy(effectStack = ProEffectStack(requireNotNull(leftBase.effectOwner()),
                listOf(invert.copy(maskId = effectMask.id, paintedMask = effectMask))))
            val rightBase = image(1803, "Threshold photo", source(owned, Color.rgb(64, 64, 64)), .75f, .375f)
                .copy(blend = ProBlend.SCREEN, opacity = .25f,
                    mask = ProSelection(ProSelectionKind.RECTANGLE, centerX = .75f, centerY = .6f,
                        width = .5f, height = .3f))
            val threshold = ProEffectInstance(id(1821), ProPixelEffect.THRESHOLD, .75f)
            val disabled = ProEffectInstance(id(1822), ProPixelEffect.INVERT, enabled = false,
                brightnessRange = ProEffectBrightnessRange(16, 235))
            val right = rightBase.copy(effectStack = ProEffectStack(requireNotNull(rightBase.effectOwner()),
                listOf(threshold, disabled)))
            val readout = image(1804, "Blue readout", source(owned, Color.BLUE), .5f, .125f)
                .copy(y = 10f / 64f)
            val hidden = image(1805, "Hidden original", Uri.parse(donor.uri), .5f, .25f)
                .copy(y = .8f, visible = false)
            val layers = listOf(backdrop, left, right, readout, hidden)
            val target = ProDocument(layers, canvasSize = size,
                layerTree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId),
                    locked = it === hidden) }))
            assertTrue(ProMath.valid(donorDocument))
            assertTrue(ProMath.valid(target))
            val originals = owned.associateWith(::bytes)
            val sourceName = "Blend pair source"
            val targetName = "Blend pair target"
            assertTrue(ProStore.save(storage, sourceName, donorDocument))
            assertTrue(ProStore.save(storage, targetName, target))
            val originalSource = requireNotNull(ProStore.loadNamed(storage, sourceName))
            val originalTarget = requireNotNull(ProStore.loadNamed(storage, targetName))
            val actionDirectory = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val point = """{"kind":"INVERT","amountBits":1056964608,"strength":255,"enabled":true}"""
            val oldWires = mapOf(
                id(1880) to """{"version":5,"id":"${id(1880)}","name":"Legacy opacity","steps":[{"type":"setPhotoOpacity","opacityBits":1056964608}]}""",
                id(1881) to """{"version":9,"id":"${id(1881)}","name":"Legacy blend","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"}]}""",
                id(1882) to """{"version":10,"id":"${id(1882)}","name":"Legacy appearance","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[$point]}]}""",
                id(1883) to """{"version":16,"id":"${id(1883)}","name":"Legacy group look","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[$point]}]}""",
                id(1884) to """{"version":18,"id":"${id(1884)}","name":"Future pair action","steps":[{"type":"futureStep"}]}"""
            )
            oldWires.forEach { (identity, wire) -> File(actionDirectory, "$identity.json").writeText(wire, Charsets.UTF_8) }
            val oldRecords = oldWires.keys.associateWith { File(actionDirectory, "$it.json").readBytes() }
            assertLegacyActionWires()
            val priorLibrary = ProActionLibrary(folder).read()
            assertEquals(4, priorLibrary.filterIsInstance<ProActionLibraryEntry.Available>().size)
            assertEquals(1, priorLibrary.filterIsInstance<ProActionLibraryEntry.Unavailable>().size)
            priorLibrary.filterIsInstance<ProActionLibraryEntry.Available>().forEach {
                assertEquals(oldWires.getValue(it.id), ProActionCodec.encode(it.action).toString())
            }

            val work = Work(donorDocument)
            route = work
            mount(work, storage)
            option("Open project…")
            touch(sourceName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == donorDocument && work.session.value.saveTarget.savedRef == originalSource.project
            }
            val donorHistory = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            waitText("Saved actions")
            rule.onNodeWithTag("pro-photo-appearance-action-save-open").assertDoesNotExist()
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-photo-blend-opacity-action-save-open") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tag("pro-photo-blend-opacity-action-save-open")
            waitText("Save blend and opacity action")
            waitText("Photo blend + opacity · Multiply · 50%")
            val actionName = "Half multiply pair"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(actionName)
            touch("Save action")
            waitText("The selected photos already use this blend mode and opacity.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.name == actionName }.action
            assertEquals(ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, .5f), action.pattern)
            val actionFile = File(actionDirectory, action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val packet = actionBytes.toString(Charsets.UTF_8)
            val expectedWire = """{"version":17,"id":"${action.id}","name":"$actionName","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608}]}"""
            assertEquals(expectedWire, packet)
            assertEquals(action, ProActionCodec.decode(JSONObject(packet), action.id))
            listOf(donor.uri, requireNotNull(donor.layerId), requireNotNull(donor.nativePlacementId))
                .forEach { assertFalse("Action must not capture source ownership: $it", packet.contains(it)) }
            fun malformed(edit: (JSONObject) -> Unit) {
                val candidate = JSONObject(packet).also(edit)
                assertTrue(candidate.toString(), runCatching { ProActionCodec.decode(candidate, action.id) }.isFailure)
            }
            malformed {
                val steps = it.getJSONArray("steps")
                it.put("steps", JSONArray().put(steps.getJSONObject(1)).put(steps.getJSONObject(0)))
            }
            malformed { it.put("version", 16) }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("blend", "FUTURE_BLEND") }
            malformed { it.getJSONArray("steps").getJSONObject(0).put("sourceId", donor.layerId) }
            for (bits in listOf(Float.NaN.toRawBits(), Float.POSITIVE_INFINITY.toRawBits(),
                (-0f).toRawBits(), 1.01f.toRawBits(), (-.01f).toRawBits())) {
                malformed { it.getJSONArray("steps").getJSONObject(1).put("opacityBits", bits) }
            }
            malformed { it.getJSONArray("steps").getJSONObject(1).put("type", "setIsolatedGroupOpacity") }
            malformed { it.getJSONArray("steps").put(JSONObject().put("type", "replaceOrderedEffects")) }
            malformed { it.put("steps", JSONArray().put(it.getJSONArray("steps").getJSONObject(0))) }
            assertEquals(donorDocument to donorHistory, rule.runOnIdle { work.document.value to work.session.value.history })
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == target && work.session.value.saveTarget.savedRef == originalTarget.project
            }
            val before = rule.runOnIdle { work.session.value }
            val beforeDocument = rule.runOnIdle { work.document.value }
            val beforePixels = listOf(Color.rgb(64, 64, 64), Color.rgb(128, 128, 128), Color.BLUE)
            val afterPixels = listOf(Color.rgb(80, 80, 80), Color.rgb(64, 64, 64), Color.BLUE)
            assertEquals(beforePixels, samples(storage, beforeDocument))
            rule.openProTool("Layers")
            tag("pro-group-select")
            // Select opposite order; the review and change must keep document order.
            tag("pro-layer-2")
            tag("pro-layer-1")
            tag("pro-effect-actions-multi")
            waitText("Saved actions")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tag("pro-effect-action-${action.id}")
            waitText("Set blend and opacity on 2 of 2 selected photos.")
            waitText("Each photo keeps its own effects.")
            for (line in listOf("Masked photo blend · Normal → Multiply", "Masked photo opacity · 100% → 50%",
                "Threshold photo blend · Screen → Multiply", "Threshold photo opacity · 25% → 50%")) {
                rule.onNodeWithText(line).performScrollTo().assertIsDisplayed()
            }
            rule.onNodeWithTag("pro-effect-action-mode-append").assertDoesNotExist()
            rule.onNodeWithText("Untouched backdrop blend · Normal → Multiply").assertDoesNotExist()
            val targetIds = setOf(requireNotNull(right.layerId), requireNotNull(left.layerId))
            val plan = (ProEffectActions.preflight(beforeDocument, targetIds, action) as ProActionPreflight.Ready).plan
            val targets = plan.targets.filterIsInstance<ProPhotoBlendOpacityTarget>()
            assertEquals(listOf(left.layerId, right.layerId), targets.map { it.id })
            assertEquals(listOf(ProBlend.NORMAL, ProBlend.SCREEN), targets.map { it.blend.existingBlend })
            assertEquals(listOf(ProBlend.MULTIPLY, ProBlend.MULTIPLY), targets.map { it.blend.resultingBlend })
            assertEquals(listOf(1f, .25f), targets.map { it.opacity.existingOpacity })
            assertEquals(listOf(.5f, .5f), targets.map { it.opacity.resultingOpacity })
            assertTrue(ProEffectActions.apply(plan, beforeDocument.copy()) is ProActionApplication.Declined)
            assertTrue(ProEffectActions.preflight(beforeDocument, targetIds, action, ProEffectActionMode.APPEND)
                is ProActionPreflight.Declined)
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val expected = target.copy(layers = listOf(backdrop,
                left.copy(blend = ProBlend.MULTIPLY, opacity = .5f),
                right.copy(blend = ProBlend.MULTIPLY, opacity = .5f), readout, hidden))
            rule.waitUntil(15_000) { work.document.value == expected }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(beforeDocument, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertSame(beforeDocument.layerTree, applied.layerTree)
            for (index in listOf(0, 3, 4)) assertSame(beforeDocument.layers[index], applied.layers[index])
            for (index in listOf(1, 2)) {
                assertSame(beforeDocument.layers[index].effectStack, applied.layers[index].effectStack)
                assertEquals(beforeDocument.layers[index], applied.layers[index].copy(
                    blend = beforeDocument.layers[index].blend, opacity = beforeDocument.layers[index].opacity))
            }
            assertEquals(effectMask, applied.layers[1].effectStack!!.effects.single().paintedMask)
            assertEquals(listOf(threshold, disabled), applied.layers[2].effectStack!!.effects)
            assertEquals(right.mask, applied.layers[2].mask)
            assertFalse(applied.layers[4].visible)
            // At the painted hole: 64 * 128 / 255 rounds to 32, then half over 128 is 80.
            // The distinct Threshold destination stays black, then half over 128 is 64.
            assertEquals(afterPixels, samples(storage, applied))
            val nativePreview = ProRaster.renderBoundSources(storage, applied, 64, 64, preview = true)
            try {
                assertEquals(afterPixels, listOf(nativePreview.getPixel(16, 32),
                    nativePreview.getPixel(48, 32), nativePreview.getPixel(32, 10)))
                assertEquals(Color.rgb(112, 112, 112), nativePreview.getPixel(10, 32))
                assertEquals(Color.rgb(128, 128, 128), nativePreview.getPixel(48, 24))
            } finally { nativePreview.recycle() }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == beforeDocument }
            assertEquals(beforePixels, samples(storage, work.document.value))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == applied }
            assertEquals(afterPixels, samples(storage, work.document.value))

            val resultName = "Blend pair result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.mounted.value = true
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(resultName, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }
            assertEquals(afterPixels, samples(storage, work.document.value))
            val reopenedHistory = rule.runOnIdle { work.session.value.history }
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            tag("pro-effect-actions-multi")
            waitText("Saved actions")
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            tag("pro-effect-action-${action.id}")
            waitText("The selected photos already use this blend mode and opacity.")
            for (line in listOf("Masked photo blend · Multiply → Multiply", "Masked photo opacity · 50% → 50%",
                "Threshold photo blend · Multiply → Multiply", "Threshold photo opacity · 50% → 50%")) {
                rule.onNodeWithText(line).performScrollTo().assertIsDisplayed()
            }
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            touch("Close")
            assertEquals(applied to reopenedHistory, rule.runOnIdle { work.document.value to work.session.value.history })
            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                waitText("Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                assertEquals(afterPixels, listOf(decoded.getPixel(16, 32), decoded.getPixel(48, 32), decoded.getPixel(32, 10)))
                // Outside the effect-mask hole, Invert still produces 191: Multiply is 96, half over 128 is 112.
                assertEquals(Color.rgb(112, 112, 112), decoded.getPixel(10, 32))
                assertEquals("The photo mask survives the pair action", Color.rgb(128, 128, 128), decoded.getPixel(48, 24))
                assertEquals("The hidden locked sibling stays hidden", Color.rgb(128, 128, 128), decoded.getPixel(32, 51))
            } finally { decoded.recycle() }
            assertEquals(originalSource, ProStore.loadNamed(storage, sourceName))
            assertEquals(originalTarget, ProStore.loadNamed(storage, targetName))
            assertArrayEquals(actionBytes, actionFile.readBytes())
            assertEquals(action, ProActionLibrary(folder).read().filterIsInstance<ProActionLibraryEntry.Available>()
                .single { it.id == action.id }.action)
            oldRecords.forEach { (identity, content) ->
                assertArrayEquals(content, File(actionDirectory, "$identity.json").readBytes())
            }
            originals.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }


    @Test
    fun blendAndOpacityReviewRefusesStaleLockedAndIncompatibleTargetsAtomically() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-pair-guards-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val alternate = image(1900, "Alternate photo", source(owned, Color.BLUE), .5f, 1f)
            val firstBase = image(1901, "First photo", source(owned, Color.RED), .25f, .375f)
            val first = firstBase.copy(effectStack = ProEffectStack(requireNotNull(firstBase.effectOwner()),
                listOf(ProEffectInstance(id(1920), ProPixelEffect.INVERT))))
            val second = image(1902, "Second photo", source(owned, Color.GREEN), .75f, .375f)
                .copy(blend = ProBlend.SCREEN, opacity = .25f)
            val marker = ProLayer("", kind = ProLayerKind.SHAPE, name = "Shape marker", layerId = id(1903),
                x = .5f, y = .15f, scale = .25f, edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                    ShapeOverlay(width = .25f, height = .25f, color = Color.YELLOW, filled = true)))))
            val locked = image(1904, "Locked photo", Uri.parse(alternate.uri), .5f, .125f).copy(visible = false)
            val layers = listOf(alternate, first, second, marker, locked)
            val document = ProDocument(layers, canvasSize = ProPixelSize(64, 64),
                layerTree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId), locked = it === locked) }))
            assertTrue(ProMath.valid(document))
            val originals = owned.associateWith(::bytes)
            val action = ProActionLibrary(folder).save("Half multiply pair", ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, .5f))
            val actionFile = File(File(folder, "pro-actions-v1"), action.id + ".json")
            val actionBytes = actionFile.readBytes()
            val work = Work(document)
            route = work
            mount(work, storage)
            val before = rule.runOnIdle { work.session.value }
            fun assertUnchanged() {
                val current = rule.runOnIdle { work.document.value to work.session.value }
                assertEquals(document, current.first)
                assertEquals(before.history, current.second.history)
                assertEquals(before.contentRevision, current.second.contentRevision)
                assertEquals(before.sourceRevision, current.second.sourceRevision)
                assertEquals(before.saveTarget, current.second.saveTarget)
            }
            assertEquals(ProActionPreflight.Declined("Locked photo is locked."),
                ProEffectActions.preflight(document, setOf(requireNotNull(first.layerId), requireNotNull(locked.layerId)), action))
            assertUnchanged()
            rule.openProTool("Layers")
            tag("pro-group-select")
            tag("pro-layer-1")
            tag("pro-layer-2")
            // A locked row is unavailable to the actual multi-target control.
            rule.onNodeWithTag("pro-layer-4").performScrollTo().assertIsNotEnabled()
            fun review() {
                tag("pro-effect-actions-multi")
                waitText("Saved actions")
                rule.waitUntil(15_000) {
                    rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                tag("pro-effect-action-${action.id}")
            }
            review()
            waitText("Set blend and opacity on 2 of 2 selected photos.")
            rule.onNodeWithText("First photo blend · Normal → Multiply").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Second photo opacity · 25% → 50%").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Locked photo blend · Normal → Multiply").assertDoesNotExist()
            val oldApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            touch("Close")
            tag("pro-layer-3")
            review()
            val incompatible = "This blend and opacity action needs only native photo layers."
            waitText(incompatible)
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            rule.runOnIdle { oldApply() }
            assertUnchanged()
            rule.onNodeWithText(incompatible).performScrollTo().assertIsDisplayed()
            touch("Close")
            tag("pro-layer-3")
            tag("pro-layer-1")
            tag("pro-layer-0")
            review()
            waitText("Set blend and opacity on 2 of 2 selected photos.")
            for (line in listOf("Alternate photo blend · Normal → Multiply", "Alternate photo opacity · 100% → 50%",
                "Second photo blend · Screen → Multiply", "Second photo opacity · 25% → 50%")) {
                rule.onNodeWithText(line).performScrollTo().assertIsDisplayed()
            }
            rule.onNodeWithText("First photo blend · Normal → Multiply").assertDoesNotExist()
            rule.runOnIdle { oldApply() }
            assertUnchanged()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 2 layers.")
            val expected = document.copy(layers = listOf(alternate.copy(blend = ProBlend.MULTIPLY, opacity = .5f),
                first, second.copy(blend = ProBlend.MULTIPLY, opacity = .5f), marker, locked))
            rule.waitUntil(15_000) { work.document.value == expected }
            val after = rule.runOnIdle { work.session.value }
            assertEquals(before.contentRevision + 1L, after.contentRevision)
            assertEquals(before.sourceRevision, after.sourceRevision)
            assertEquals(before.history.undo.size + 1, after.history.undo.size)
            assertEquals(document, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertSame(document.layerTree, work.document.value.layerTree)
            for (index in listOf(1, 3, 4)) assertSame(document.layers[index], work.document.value.layers[index])
            assertArrayEquals(actionBytes, actionFile.readBytes())
            originals.forEach { (uri, original) -> assertArrayEquals(original, bytes(uri)) }
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }


    @Test
    fun sameDialogReviewRebindingKeepsOldApplyCallbacksFromApplyingTheNewPlan() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-action-rebind-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val firstUri = source(owned, Color.rgb(17, 17, 17))
            val secondUri = source(owned, Color.rgb(64, 64, 64))
            val originals = mapOf(firstUri to bytes(firstUri), secondUri to bytes(secondUri))
            val firstPhoto = image(2001, "Selected photo", firstUri, .25f, .375f)
            val secondPhoto = image(2002, "Kept masked photo", secondUri, .75f, .375f)
            val invert = ProEffectInstance(id(2011), ProPixelEffect.INVERT)
            val siblingEffect = ProEffectInstance(id(2012), ProPixelEffect.INVERT)
            val secondBytes = requireNotNull(originals[secondUri])
            val digest = MessageDigest.getInstance("SHA-256").digest(secondBytes)
                .joinToString("") { "%02x".format(it) }
            val mask = ProPaintedEffectMask(
                id(2013), siblingEffect.id, requireNotNull(secondPhoto.layerId),
                requireNotNull(secondPhoto.nativePlacementId),
                ProMaskSourceRef(digest, secondBytes.size.toLong(), ProPixelSize(64, 64)),
                ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0)))
            )
            val masked = siblingEffect.copy(maskId = mask.id, paintedMask = mask)
            val first = firstPhoto.copy(effectStack = ProEffectStack(
                requireNotNull(firstPhoto.effectOwner()), listOf(invert)
            ))
            val second = secondPhoto.copy(effectStack = ProEffectStack(
                requireNotNull(secondPhoto.effectOwner()), listOf(masked)
            ))
            val document = ProDocument(listOf(first, second), background = ProBackground.TRANSPARENT,
                canvasSize = ProPixelSize(64, 64))
            assertTrue(ProMath.valid(document))
            val priorName = "Rebind prior"
            assertTrue(ProStore.save(storage, priorName, document))
            val prior = requireNotNull(ProStore.loadNamed(storage, priorName))
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val earlier = document.copy(layers = listOf(first.copy(opacity = .75f), second))
            val later = document.copy(layers = listOf(first.copy(opacity = .875f), second))
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(earlier, resetDocument = earlier, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = earlier, saveTarget = target))
            )
            val library = ProActionLibrary(folder)
            val a = library.save("Quarter opacity", ProPhotoOpacityActionPattern(.25f))
            val b = library.save("Half opacity", ProPhotoOpacityActionPattern(.5f))
            val threshold = ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
                listOf(ProPortableEffect(ProPixelEffect.THRESHOLD, .75f, 255, true)))
            val c = library.save("Add threshold", threshold)
            val recordBytes = listOf(a, b, c).associate { action ->
                val file = File(File(folder, "pro-actions-v1"), action.id + ".json")
                file to file.readBytes()
            }
            val work = Work(document)
            route = work
            work.session.value = work.session.value.copy(
                history = seededHistory, resetDocument = earlier, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2
            )
            mount(work, storage)

            fun awaitPhase(phase: String, condition: () -> Boolean) {
                try {
                    rule.waitUntil(15_000, condition)
                } catch (failure: Exception) {
                    val actual = rule.runOnIdle {
                        val session = work.session.value
                        "layers=" + work.document.value.layers.map { layer ->
                            "${layer.name}: opacity=${layer.opacity}, effects=" +
                                layer.effectStack?.effects?.map { it.kind to it.id }
                        } + "; undo=${session.history.undo.size}, redo=${session.history.redo.size}" +
                            "; selected=${session.selectedLayer}, contentRevision=${session.contentRevision}" +
                            "; sourceRevision=${session.sourceRevision}, saveTarget=${session.saveTarget}"
                    }
                    throw AssertionError("Timed out during $phase; actual $actual", failure)
                }
            }
            fun awaitText(phase: String, text: String) = awaitPhase("$phase: expected '$text'") {
                rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            fun assertCustody(phase: String) {
                assertEquals("$phase: prior named project", prior, ProStore.loadNamed(storage, priorName))
                recordBytes.forEach { (file, content) ->
                    assertArrayEquals("$phase: action ${file.name}", content, file.readBytes())
                }
                originals.forEach { (uri, content) ->
                    assertArrayEquals("$phase: original $uri", content, bytes(uri))
                }
            }
            fun assertKept(phase: String, expected: ProDocument, session: ProWorkspaceSession) {
                val now = rule.runOnIdle { work.document.value to work.session.value }
                assertSame("$phase: document identity", expected, now.first)
                assertEquals("$phase: history", session.history, now.second.history)
                assertEquals("$phase: selected layer", session.selectedLayer, now.second.selectedLayer)
                assertEquals("$phase: content revision", session.contentRevision, now.second.contentRevision)
                assertEquals("$phase: source revision", session.sourceRevision, now.second.sourceRevision)
                assertEquals("$phase: save target", session.saveTarget, now.second.saveTarget)
                assertSame("$phase: untouched sibling", second, now.first.layers[1])
                assertSame("$phase: sibling mask", mask,
                    now.first.layers[1].effectStack?.effects?.single()?.paintedMask)
                assertCustody(phase)
            }

            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            awaitPhase("initial library: all three supported records enabled") {
                listOf(a, b, c).all { action ->
                    rule.onAllNodes(hasTestTag("pro-effect-action-${action.id}") and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            tag("pro-effect-action-${a.id}")
            awaitText("review A", "Selected photo · 100% → 25%")
            val oldA = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tag("pro-effect-action-${b.id}")
            awaitText("review B in the same dialog", "Selected photo · 100% → 50%")
            rule.onNodeWithTag("pro-effect-action-${b.id}").assertIsSelected()
            val before = rule.runOnIdle { work.session.value }
            assertEquals(seededHistory, before.history)
            rule.runOnIdle { oldA() }
            assertKept("retained A after selecting B", document, before)
            rule.onNodeWithTag("pro-effect-action-${b.id}").assertIsSelected()
            rule.onNodeWithText("Selected photo · 100% → 50%").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            val halfDocument = document.copy(layers = listOf(first.copy(opacity = .5f), second))
            awaitPhase("fresh B: selected photo becomes half opaque") { work.document.value == halfDocument }
            val (afterB, sessionB) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(before.contentRevision + 1L, sessionB.contentRevision)
            assertEquals(before.sourceRevision, sessionB.sourceRevision)
            assertEquals(before.saveTarget, sessionB.saveTarget)
            assertEquals(before.history.undo, sessionB.history.undo.dropLast(1))
            assertEquals(document, sessionB.history.undo.last().document)
            assertTrue(sessionB.history.redo.isEmpty())
            assertSame(first.effectStack, afterB.layers[0].effectStack)
            assertKept("fresh B changes only opacity", afterB, sessionB)

            tag("pro-effect-actions-open")
            awaitPhase("reopened library: threshold record enabled") {
                rule.onAllNodes(hasTestTag("pro-effect-action-${c.id}") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            tag("pro-effect-action-${c.id}")
            awaitText("review C in Replace mode", "Selected photo · 1 → 1 effects")
            rule.onNodeWithTag("pro-effect-action-mode-replace").assertIsSelected()
            val oldReplace = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            tag("pro-effect-action-mode-append")
            awaitText("review C in Append mode in the same dialog", "Selected photo · 1 → 2 effects")
            rule.onNodeWithTag("pro-effect-action-mode-append").assertIsSelected()
            val beforeAppend = rule.runOnIdle { work.session.value }
            rule.runOnIdle { oldReplace() }
            assertKept("retained Replace after selecting Append", afterB, beforeAppend)
            rule.onNodeWithTag("pro-effect-action-mode-append").assertIsSelected()
            rule.onNodeWithText("Selected photo · 1 → 2 effects").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
            tag("pro-effect-action-apply", scroll = false)
            awaitPhase("fresh Append: one threshold follows the kept invert") {
                work.document.value.layers[0].effectStack?.effects?.map { it.kind } ==
                    listOf(ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD)
            }
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            val effects = requireNotNull(applied.layers[0].effectStack).effects
            assertSame(invert, effects.first())
            assertEquals(threshold.effects.single(), ProPortableEffect.from(effects.last()))
            assertFalse(effects.last().id in setOf(invert.id, siblingEffect.id, mask.id))
            assertEquals(afterB, applied.copy(layers = listOf(
                applied.layers[0].copy(effectStack = afterB.layers[0].effectStack), applied.layers[1]
            )))
            assertEquals(beforeAppend.contentRevision + 1L, after.contentRevision)
            assertEquals(beforeAppend.sourceRevision, after.sourceRevision)
            assertEquals(beforeAppend.saveTarget, after.saveTarget)
            assertEquals(beforeAppend.history.undo, after.history.undo.dropLast(1))
            assertEquals(afterB, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertKept("fresh Append changes only the selected effect stack", applied, after)
            val expectedPixels = listOf(Color.argb(128, 255, 255, 255), Color.rgb(64, 64, 64), Color.TRANSPARENT)
            assertEquals(expectedPixels, samples(storage, applied))

            history("Undo")
            awaitPhase("Undo Append: recover the post-B document") { work.document.value == afterB }
            history("Undo")
            awaitPhase("Undo B: recover the initial document") { work.document.value == document }
            assertEquals(before.history.undo, rule.runOnIdle { work.session.value.history.undo })
            history("Redo")
            awaitPhase("Redo B: restore half opacity only") { work.document.value == afterB }
            history("Redo")
            awaitPhase("Redo Append: restore the two-effect stack") { work.document.value == applied }
            assertCustody("after Undo and Redo")

            val resultName = "Rebind result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(resultName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            awaitPhase("Save as: new named project is the current target") {
                work.session.value.saveTarget.savedRef?.name == resultName
            }
            val saved = requireNotNull(ProStore.loadNamed(storage, resultName))
            assertEquals(applied, saved.content.document)
            val savedTarget = rule.runOnIdle { work.session.value.saveTarget }
            option("Open project…")
            touch(resultName, scroll = true)
            awaitPhase("named reopen: independent work owns the persisted document") {
                val current = work.session.value.saveTarget
                current.savedRef == saved.project && current.workId != savedTarget.workId &&
                    work.document.value == applied
            }
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(second, reopened.layers[1])
            assertEquals(mask, reopened.layers[1].effectStack?.effects?.single()?.paintedMask)
            assertEquals(expectedPixels, samples(storage, reopened))

            val output = source(owned, Color.BLACK)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                    if (intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png" &&
                        intent.hasCategory(Intent.CATEGORY_OPENABLE)) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(output))
                    } else null
            }
            instrumentation.addMonitor(monitor)
            try {
                option("Export image…")
                touch("JPEG · JPG  ▾")
                touch("PNG · Lossless")
                touch("Save PNG")
                awaitText("export the reopened named project", "Exported 64 × 64. Original media unchanged.")
                assertEquals(1, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            val png = bytes(output)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                // Invert(17) is 238, then threshold(.75) is white; replacing invert would be black.
                assertEquals(Color.argb(128, 255, 255, 255), decoded.getPixel(16, 32))
                assertEquals("The sibling's mask hole keeps the original pixel",
                    Color.rgb(64, 64, 64), decoded.getPixel(48, 32))
                assertEquals("The sibling's effect stays enabled outside its mask hole",
                    Color.rgb(191, 191, 191), decoded.getPixel(42, 32))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(32, 10))
            } finally { decoded.recycle() }
            assertCustody("after named reopen and independent PNG decode")
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun source(
        owned: MutableList<Uri>, color: Int, rightColor: Int? = null, lowerRightColor: Int? = null
    ): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-action-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            if (rightColor != null) {
                for (y in 0 until image.height) {
                    val band = if (y >= image.height / 2) lowerRightColor ?: rightColor else rightColor
                    for (x in 40 until image.width) image.setPixel(x, y, band)
                }
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally { image.recycle() }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun image(n: Int, name: String, uri: Uri, x: Float, scale: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = scale, layerId = id(n)),
            ProPixelSize(64, 64), placementId = id(500 + n))

    private fun samples(storage: Context, doc: ProDocument): List<Int> {
        val image = ProRaster.renderBoundSources(storage, doc, 64, 64, preview = false)
        try {
            return listOf(image.getPixel(16, 32), image.getPixel(48, 32), image.getPixel(32, 10))
        } finally { image.recycle() }
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label).assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String, scroll: Boolean = true) {
        val item = rule.onNodeWithTag(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(n: Int) = "60000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
