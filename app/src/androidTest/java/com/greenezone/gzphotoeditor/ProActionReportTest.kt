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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ProActionReportTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private var lastPhase = "fixture setup"

    private class Work(source: ProDocument) {
        val document = mutableStateOf(source)
        val session = mutableStateOf(ProWorkspaceSession(
            documentEstablished = true, entryDocument = source, resetDocument = source
        ))
        val mounted = mutableStateOf(true)
    }

    @Test
    fun supportedVersionsReportOriginalPositionsAndKeepStoredBytes() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "ar-").toFile()
        val records = File(folder, "pro-actions-v1").apply { check(mkdir()) }
        val library = ProActionLibrary(folder)
        val originals = linkedMapOf<File, ByteArray>()
        try {
            fun write(number: Int, literal: String): Pair<String, JSONObject> {
                val wire = literal.replace("@id@", id(number))
                val file = File(records, id(number) + ".json")
                val bytes = wire.toByteArray(Charsets.UTF_8)
                file.writeBytes(bytes)
                originals[file] = bytes
                return wire to JSONObject(wire)
            }
            fun unavailable(number: Int, literal: String, reason: String) {
                val (_, record) = write(number, literal)
                val failure = runCatching { ProActionCodec.decode(record, id(number)) }.exceptionOrNull()
                assertNotNull("The entire action must be refused: " + record.getString("name"), failure)
                assertEquals(reason, failure?.message)
                val entry = library.read().single { it.id == id(number) }
                assertEquals(ProActionLibraryEntry.Unavailable(id(number), record.getString("name"), reason), entry)
            }

            // These inputs are independent literals, never output from the encoder under test.
            unavailable(1,
                """{"version":17,"id":"@id@","name":"Pair later step","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"futureOpacity","opacityBits":1056964608}]}""",
                "Step 2 · Photo opacity: This saved action contains an unsupported step.")
            unavailable(2,
                """{"version":16,"id":"@id@","name":"Group later step","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"futureEffects"}]}""",
                "Step 2 · Ordered effects: This saved action contains an unsupported step.")
            unavailable(3,
                """{"version":10,"id":"@id@","name":"Photo later step","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"futureEffects"}]}""",
                "Step 3 · Ordered effects: This saved action contains an unsupported step.")
            unavailable(4,
                """{"version":10,"id":"@id@","name":"Photo later effect","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true},{"kind":"FUTURE_EFFECT","amountBits":1065353216,"strength":255,"enabled":true}]}]}""",
                "Step 3 · Ordered effects · Effect 2: This saved action references an unsupported effect.")
            unavailable(5,
                """{"version":16,"id":"@id@","name":"Group later effect","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true},{"kind":"FUTURE_EFFECT","amountBits":1065353216,"strength":255,"enabled":true}]}]}""",
                "Step 2 · Ordered effects · Effect 2: This saved action references an unsupported effect.")
            unavailable(6,
                """{"version":10,"id":"@id@","name":"Photo later range","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true},{"kind":"THRESHOLD","amountBits":1061158912,"strength":255,"enabled":true,"range":{"channel":"FUTURE_CHANNEL","minimum":16,"maximum":240,"softness":0}}]}]}""",
                "Step 3 · Ordered effects · Effect 2: This saved action uses an unsupported effect range channel.")
            unavailable(7,
                """{"version":16,"id":"@id@","name":"Group later range","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true},{"kind":"THRESHOLD","amountBits":1061158912,"strength":255,"enabled":true,"range":{"channel":"FUTURE_CHANNEL","minimum":16,"maximum":240,"softness":0}}]}]}""",
                "Step 2 · Ordered effects · Effect 2: This saved action uses an unsupported effect range channel.")
            unavailable(8,
                """{ "version":18, "id":"@id@", "name":"Future version", "steps":[{"type":"futureStep","opaque":{"keep":[1,2,3]}}] }""",
                "This saved action uses a newer or unsupported version.")
            unavailable(9,
                """{"version":1,"id":"@id@","name":"Legacy unknown step","steps":[{"type":"futureStep"}]}""",
                "Step 1 · Ordered effects: This saved action contains an unsupported step.")

            val invert = ProPortableEffect(ProPixelEffect.INVERT, 1f, 255, true)
            fun available(number: Int, literal: String, pattern: ProActionPattern) {
                val (wire, record) = write(number, literal)
                val expected = ProEffectAction(id(number), record.getString("name"), pattern)
                assertEquals(expected, ProActionCodec.decode(record, id(number)))
                assertEquals("Accepted wire bytes remain unchanged", wire, ProActionCodec.encode(expected).toString())
                assertEquals(ProActionLibraryEntry.Available(expected), library.read().single { it.id == id(number) })
            }
            available(10,
                """{"version":17,"id":"@id@","name":"Compatible pair","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608}]}""",
                ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, .5f))
            available(11,
                """{"version":16,"id":"@id@","name":"Compatible group","steps":[{"type":"setIsolatedGroupOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"GROUP_OUTPUT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true}]}]}""",
                ProGroupAppearanceActionPattern(.5f, ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT, listOf(invert))))
            available(12,
                """{"version":10,"id":"@id@","name":"Compatible photo","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1056964608},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true}]}]}""",
                ProPhotoAppearanceActionPattern(ProBlend.MULTIPLY, .5f,
                    ProEffectActionPattern(ProEffectScope.LAYER_CONTENT, listOf(invert))))
            val (_, malformed) = write(13,
                """{"version":17,"id":"@id@","name":"Malformed pair","steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY","extra":true},{"type":"setPhotoOpacity","opacityBits":1056964608}]}""")
            assertTrue(runCatching { ProActionCodec.decode(malformed, id(13)) }.isFailure)
            assertEquals(ProActionLibraryEntry.Unavailable(id(13), "Malformed pair",
                "The stored action could not be verified."), library.read().single { it.id == id(13) })
            assertEquals(13, library.read().size)
            originals.forEach { (file, bytes) -> assertArrayEquals(file.name, bytes, file.readBytes()) }
        } finally {
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun unavailableReportKeepsNamedWorkAndRecoversWithOneEditableReplay() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "am-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var route: Work? = null
        try {
            val donorUri = source(owned, Color.rgb(160, 160, 160))
            val targetUri = source(owned, Color.rgb(128, 128, 128))
            val siblingUri = source(owned, Color.rgb(64, 64, 64))
            val originals = owned.associateWith(::bytes)
            val donorBase = image(100, "Report donor", donorUri, .5f, .8f).copy(opacity = .5f)
            val invert = ProEffectInstance(id(110), ProPixelEffect.INVERT)
            val threshold = ProEffectInstance(id(111), ProPixelEffect.THRESHOLD, .75f)
            val donorLayer = donorBase.copy(effectStack = ProEffectStack(
                requireNotNull(donorBase.effectOwner()), listOf(invert, threshold)))
            val donor = ProDocument(listOf(donorLayer), background = ProBackground.TRANSPARENT,
                canvasSize = ProPixelSize(64, 64))
            val first = image(101, "Recipient photo", targetUri, .25f, .375f)
            val sibling = image(102, "Kept sibling", siblingUri, .75f, .375f)
            val target = ProDocument(listOf(first, sibling), background = ProBackground.TRANSPARENT,
                canvasSize = ProPixelSize(64, 64))
            assertTrue(ProMath.valid(donor))
            assertTrue(ProMath.valid(target))
            val donorName = "Report donor project"
            val targetName = "Report target project"
            assertTrue(ProStore.save(storage, donorName, donor))
            assertTrue(ProStore.save(storage, targetName, target))
            val namedDonor = requireNotNull(ProStore.loadNamed(storage, donorName))
            val namedTarget = requireNotNull(ProStore.loadNamed(storage, targetName))
            assertEquals(donorName, namedDonor.project.name)
            assertEquals(targetName, namedTarget.project.name)
            val records = File(folder, "pro-actions-v1").apply { check(mkdir()) }
            val opaque = File(records, id(170) + ".json")
            // The two valid outer steps and first effect must never be applied as a prefix.
            val opaqueBytes = """{ "version":10, "id":"@id@", "name":"Future composite", "steps":[{"type":"setPhotoBlendMode","blend":"MULTIPLY"},{"type":"setPhotoOpacity","opacityBits":1048576000},{"type":"replaceOrderedEffects","scope":"LAYER_CONTENT","effects":[{"kind":"INVERT","amountBits":1065353216,"strength":255,"enabled":true},{"kind":"FUTURE_EFFECT","amountBits":1065353216,"strength":255,"enabled":true}]}] }"""
                .replace("@id@", id(170)).toByteArray(Charsets.UTF_8)
            opaque.writeBytes(opaqueBytes)
            val reason = "Step 3 · Ordered effects · Effect 2: This saved action references an unsupported effect."
            val library = ProActionLibrary(folder)
            assertEquals(ProActionLibraryEntry.Unavailable(id(170), "Future composite", reason), library.read().single())
            val work = Work(donor)
            route = work
            work.session.value = work.session.value.copy(
                saveTarget = ProSaveTarget(workId = 1, name = donorName, savedRef = namedDonor.project),
                nextWorkId = 2
            )
            mount(work, storage)
            awaitCondition("mounted donor workspace") {
                rule.onAllNodesWithTag("workspace-tools").fetchSemanticsNodes().isNotEmpty()
            }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            waitText("Saved actions")
            tag("pro-photo-appearance-action-save-open")
            waitText("Save photo appearance action")
            val actionName = "Report contrast"
            rule.onNodeWithTag("pro-effect-action-name").performTextReplacement(actionName)
            touch("Save action")
            waitText("The selected photos already use these settings.")
            rule.onNodeWithTag("pro-effect-action-apply").assertIsNotEnabled()
            val action = library.read().filterIsInstance<ProActionLibraryEntry.Available>().single().action
            assertEquals(actionName, action.name)
            val expectedPattern = ProPhotoAppearanceActionPattern(ProBlend.NORMAL, .5f,
                ProEffectActionPattern(ProEffectScope.LAYER_CONTENT,
                    listOf(ProPortableEffect.from(invert), ProPortableEffect.from(threshold))))
            assertEquals(expectedPattern, action.pattern)
            val actionFile = File(records, action.id + ".json")
            val actionBytes = actionFile.readBytes()
            assertFalse(actionFile.readText().contains(donorUri.toString()))
            assertFalse(actionFile.readText().contains(invert.id))
            assertFalse(actionFile.readText().contains(threshold.id))
            assertEquals(donor, rule.runOnIdle { work.document.value })
            touch("Close")

            option("Open project…")
            touch(targetName, scroll = true)
            awaitCondition("independent named recipient mounted") {
                work.document.value == target && work.session.value.saveTarget.savedRef == namedTarget.project
            }
            val earlier = target.copy(layers = listOf(first.copy(opacity = .75f), sibling))
            val later = target.copy(layers = listOf(first.copy(opacity = .875f), sibling))
            rule.runOnIdle { work.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle {
                val current = work.session.value
                work.session.value = current.copy(
                    history = ProHistory(
                        undo = listOf(ProHistoryEntry(earlier, resetDocument = earlier, saveTarget = current.saveTarget)),
                        redo = listOf(ProHistoryEntry(later, resetDocument = earlier, saveTarget = current.saveTarget))
                    ),
                    resetDocument = earlier
                )
                work.mounted.value = true
            }
            awaitCondition("recipient remounted with seeded Undo and Redo") {
                rule.onAllNodesWithTag("workspace-tools").fetchSemanticsNodes().isNotEmpty() &&
                    work.session.value.history.undo.size == 1 && work.session.value.history.redo.size == 1
            }
            rule.openProTool("Effects")
            tag("pro-ordered-effects-open")
            tag("pro-effect-actions-open")
            waitText("Saved actions")
            tag("pro-effect-action-" + action.id)
            waitText("Apply effects, blend and opacity to 1 of 1 selected photos.")
            val oldApply = requireNotNull(rule.onNodeWithTag("pro-effect-action-apply").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val protected = rule.runOnIdle { work.session.value }
            assertEquals(1, protected.history.undo.size)
            assertEquals(1, protected.history.redo.size)
            assertEquals(earlier, protected.history.undo.single().document)
            assertEquals(later, protected.history.redo.single().document)
            val protectedDocument = rule.runOnIdle { work.document.value }
            val entries = library.read()
            fun custody(phase: String) {
                assertEquals(phase + ": original donor project", namedDonor, ProStore.loadNamed(storage, donorName))
                assertEquals(phase + ": original recipient project", namedTarget, ProStore.loadNamed(storage, targetName))
                assertEquals(phase + ": saved action entries", entries, library.read())
                assertArrayEquals(phase + ": unavailable record bytes", opaqueBytes, opaque.readBytes())
                assertArrayEquals(phase + ": valid record bytes", actionBytes, actionFile.readBytes())
                originals.forEach { (uri, original) -> assertArrayEquals(phase + ": source " + uri, original, bytes(uri)) }
            }
            fun kept(phase: String) {
                val now = rule.runOnIdle { work.document.value to work.session.value }
                assertSame(phase + ": live document", protectedDocument, now.first)
                assertEquals(phase + ": complete settled session", protected, now.second)
                assertEquals(target, now.first)
                custody(phase)
            }

            tag("pro-effect-action-" + id(170))
            waitText(reason)
            rule.onNodeWithText(reason).performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("pro-effect-action-" + id(170)).assertIsSelected()
            rule.onNodeWithTag("pro-effect-action-unavailable-help").performScrollTo().assertTextEquals(
                "This action cannot be applied. It remains in Saved actions; your Pro document is unchanged.")
            rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
            rule.onNodeWithText("Remove saved action…").assertDoesNotExist()
            kept("unavailable selection")
            rule.runOnIdle { oldApply() }
            kept("retained Apply from the prior available selection")
            rule.onNodeWithTag("pro-effect-action-apply").assertDoesNotExist()
            touch("Close")
            kept("close unavailable review")

            tag("pro-effect-actions-open")
            waitText("Saved actions")
            tag("pro-effect-action-" + action.id)
            waitText("Apply effects, blend and opacity to 1 of 1 selected photos.")
            rule.onNodeWithTag("pro-effect-action-" + action.id).assertIsSelected()
            tag("pro-effect-action-apply", scroll = false)
            waitText("Action applied to 1 layer.")
            val (applied, after) = rule.runOnIdle { work.document.value to work.session.value }
            assertEquals(protected.history.undo.size + 1, after.history.undo.size)
            assertEquals(protected.history.undo, after.history.undo.dropLast(1))
            assertEquals(target, after.history.undo.last().document)
            assertTrue(after.history.redo.isEmpty())
            assertEquals(protected.contentRevision + 1L, after.contentRevision)
            assertEquals(protected.sourceRevision, after.sourceRevision)
            assertEquals(protected.saveTarget, after.saveTarget)
            assertEquals(target.copy(layers = listOf(first.copy(opacity = .5f), sibling)),
                applied.copy(layers = listOf(applied.layers[0].copy(effectStack = null), applied.layers[1])))
            val stack = requireNotNull(applied.layers[0].effectStack)
            assertEquals(first.effectOwner(), stack.owner)
            assertEquals(expectedPattern.effects.effects, stack.effects.map { ProPortableEffect.from(it) })
            assertEquals(2, stack.effects.map { it.id }.toSet().size)
            assertTrue(stack.effects.none { it.id == invert.id || it.id == threshold.id || it.maskId != null })
            assertSame(protectedDocument.layers[1], applied.layers[1])
            custody("single fresh apply")

            history("Undo")
            awaitCondition("one Undo restores the recipient") { work.document.value == target }
            assertEquals(protected.history.undo, rule.runOnIdle { work.session.value.history.undo })
            history("Redo")
            awaitCondition("one Redo restores the entire action") { work.document.value == applied }
            assertEquals(after.history.undo, rule.runOnIdle { work.session.value.history.undo })
            assertTrue(rule.runOnIdle { work.session.value.history.redo.isEmpty() })
            custody("Undo and Redo")

            val savedName = "Report replay result"
            option("Save project as…")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(savedName)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            awaitCondition("Save As establishes the exact new named target") {
                work.session.value.saveTarget.savedRef?.name == savedName
            }
            val saved = requireNotNull(ProStore.loadNamed(storage, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(applied, saved.content.document)
            val savedTarget = rule.runOnIdle { work.session.value.saveTarget }
            option("Open project…")
            touch(savedName, scroll = true)
            awaitCondition("named reopen restores independent editable work") {
                val current = work.session.value.saveTarget
                current.savedRef == saved.project && current.workId != savedTarget.workId &&
                    work.document.value == applied
            }
            val reopened = rule.runOnIdle { work.document.value }
            assertEquals(ProBlend.NORMAL, reopened.layers[0].blend)
            assertEquals(.5f, reopened.layers[0].opacity, 0f)
            assertEquals(stack, reopened.layers[0].effectStack)
            assertEquals(sibling, reopened.layers[1])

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
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), png.copyOf(8))
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            try {
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)
                // Independent arithmetic: invert(128)=127, then threshold(.75)=black.
                // Reversing the effects gives threshold(128)=0, then invert(0)=255.
                assertEquals(Color.argb(128, 0, 0, 0), decoded.getPixel(16, 32))
                assertEquals(Color.rgb(64, 64, 64), decoded.getPixel(48, 32))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(32, 10))
            } finally {
                decoded.recycle()
            }
            custody("named reopen and independent PNG")
        } finally {
            route?.let { work -> rule.runOnIdle { work.mounted.value = false } }
            rule.waitForIdle()
            owned.forEach { resolver.delete(it, null, null) }
            check(folder.deleteRecursively())
        }
    }

    private fun mount(work: Work, storage: Context) {
        rule.setContent {
            if (work.mounted.value) CompositionLocalProvider(LocalContext provides storage) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ProWorkspaceScreenContent(
                        document = work.document.value, onDocument = { work.document.value = it },
                        onBack = {}, onSwitch = {},
                        session = work.session.value, onSession = { work.session.value = it }
                    )
                }
            }
        }
    }

    private fun source(owned: MutableList<Uri>, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "g5-" + System.nanoTime() + ".png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally {
            bitmap.recycle()
        }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun image(number: Int, name: String, uri: Uri, x: Float, scale: Float): ProLayer =
        ProImageGeometry.recordImport(
            ProLayer(uri.toString(), name = name, x = x, scale = scale, layerId = id(number)),
            ProPixelSize(64, 64), placementId = id(500 + number))

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun awaitCondition(unmet: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000, condition)
            lastPhase = unmet
        } catch (failure: Exception) {
            throw AssertionError("Last reached: " + lastPhase + "; unmet condition: " + unmet, failure)
        }
    }

    private fun waitText(value: String) = awaitCondition("visible text: " + value) {
        rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tag(value: String, scroll: Boolean = true) {
        awaitCondition("enabled control: " + value) {
            rule.onAllNodes(hasTestTag(value) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val item = rule.onNodeWithTag(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        lastPhase = "clicked " + value
    }

    private fun touch(value: String, scroll: Boolean = false) {
        awaitCondition("enabled text control: " + value) {
            rule.onAllNodes(hasText(value, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val item = rule.onNodeWithText(value, substring = false)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        lastPhase = "clicked " + value
    }

    private fun option(value: String) {
        touch("Options")
        touch(value, scroll = true)
    }

    private fun history(value: String) {
        rule.onNodeWithContentDescription(value).assertIsEnabled().performTouchInput { click(center) }
        lastPhase = "clicked history " + value
    }

    private fun id(number: Int) = "67000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
