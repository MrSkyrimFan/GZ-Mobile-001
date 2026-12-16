package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DngColorTransform
import com.greenezone.gzphotoeditor.editor.DngSensor
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments.Scope
import com.greenezone.gzphotoeditor.editor.RegularDevelopLooks
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularDevelopLookTags
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun unsupportedDngBringExplainsRefusalBeforeActionAndKeepsRegularWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = RegularDngTestBytes.supported()
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("bring-unsupported", bytes)
            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                val original = editor.awaitRegular { it.uri == source }
                assertEquals(RegularPrecisionFormat.DNG, original.precisionFormat)
                editor.setExposure(-1f, "-1.00")
                val edited = editor.awaitRegular {
                    it.ownerId == original.ownerId && it.document.grade.exposure == -1f
                }
                assertEquals(listOf(original.document), edited.history.undo)

                val workspace = compose.onNodeWithContentDescription("Choose editing workspace")
                compose.waitUntil(15_000) { workspace.isDisplayed() }
                workspace.assertIsEnabled().performClick()
                compose.onNodeWithText("Photo editing Pro", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performClick()

                val dialog = hasAnyAncestor(isDialog())
                compose.onNode(hasText("Switch to Photo editing Pro?", substring = false) and dialog)
                    .assertIsDisplayed()
                val refusal = hasText("Bring to Pro is unavailable for this work.", substring = true) and dialog
                compose.onAllNodes(refusal).assertCountEquals(1)
                compose.onNode(refusal).performScrollTo().assertIsDisplayed()
                compose.onNode(hasText("Bring current work to continue editing it there.", substring = true) and dialog)
                    .assertDoesNotExist()
                compose.onNode(hasText("Bring current work", substring = false) and dialog)
                    .performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                compose.onNode(hasText("Save current work", substring = false) and dialog)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                compose.onNode(hasText("Cancel", substring = false) and dialog)
                    .assertIsDisplayed().assertIsEnabled().performClick()

                compose.onNodeWithText("Switch to Photo editing Pro?", substring = false).assertDoesNotExist()
                workspace.assertIsEnabled()
                editor.exposureValue("-1.00")
                assertEquals(edited, editor.awaitRegular { it.ownerId == original.ownerId })
                assertArrayEquals(bytes, fixture.read(source))
            }
        }
    }

    @Test fun developLookNamingExplainsLengthAndUnsupportedCharacters() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = RegularDngTestBytes.supported()
        val validName = "RAW exposure and contrast 📷"
        val nameLengthMessage = "Use up to 28 characters. Some symbols, like emoji, count as two."
        val unsupportedMessage = "Remove unsupported characters from the look name."
        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.sensor("develop-look-name", bytes)
            fixture.withEditor(compose) { editor ->
                editor.openDng(input)
                editor.exposureValue("+0.00")
                val before = editor.awaitRegular {
                    it.uri == input && it.precisionFormat == RegularPrecisionFormat.DNG && it.viewport == null
                }
                val library = runBlocking { RegularDevelopLooks.load(fixture.storage) }
                assertTrue(library is RegularDevelopLooks.Result.Ready)
                val looks = compose.onNodeWithText("Looks", substring = false)
                if (!looks.isDisplayed()) looks.performScrollTo()
                looks.assertIsDisplayed().assertIsEnabled().performClick()
                editor.waitText("Save my look")
                compose.onNodeWithText("Save my look", substring = false).assertIsEnabled().performClick()

                val name = compose.onNodeWithTag(RegularDevelopLookTags.NAME)
                val save = compose.onNodeWithTag(RegularDevelopLookTags.SAVE)
                val invalidNames = listOf(
                    "Develop look long name label!" to nameLengthMessage,
                    "Develop look long name labe📷" to nameLengthMessage,
                    "Unsupported\u200Dname" to unsupportedMessage
                )
                for ((proposal, expectedGuidance) in invalidNames) {
                    if (!name.isDisplayed()) name.performScrollTo()
                    name.performTextReplacement(proposal)
                    assertEquals(proposal, name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    val guidance = compose.onNodeWithText(expectedGuidance, useUnmergedTree = true)
                    if (!guidance.isDisplayed()) guidance.performScrollTo()
                    guidance.assertIsDisplayed()
                    val otherGuidance = if (expectedGuidance == unsupportedMessage) nameLengthMessage else unsupportedMessage
                    compose.onNodeWithText(otherGuidance, useUnmergedTree = true).assertDoesNotExist()
                    save.assertIsNotEnabled()
                }
                assertEquals(library, runBlocking { RegularDevelopLooks.load(fixture.storage) })

                if (!name.isDisplayed()) name.performScrollTo()
                name.performTextReplacement(validName)
                assertEquals(28, validName.length)
                assertEquals(validName, name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                compose.onNodeWithText(nameLengthMessage, useUnmergedTree = true).assertDoesNotExist()
                compose.onNodeWithText(unsupportedMessage, useUnmergedTree = true).assertDoesNotExist()
                if (!save.isDisplayed()) save.performScrollTo()
                save.assertIsEnabled().performClick()
                editor.waitText("Develop look saved.")
                val saved = runBlocking { RegularDevelopLooks.load(fixture.storage) } as RegularDevelopLooks.Result.Ready
                assertEquals(validName, saved.looks.single().name)
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })
                assertArrayEquals(bytes, fixture.read(input))
            }
        }
    }

    @Test fun rawDevelopLookSurvivesReopenAndAppliesOnlySelectedCompatibleAdjustments() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val donorBytes = RegularDngTestBytes.supported()
        val recipientBytes = RegularDngTestBytes.linearRaw()
        val recipientIdentity = RegularDngTestBytes.linearRawIdentity
        val reduced = EditDocument(grade = Grade(exposure = -1f))
        val donorName = "Bayer Develop donor"
        val lookName = "RAW exposure and contrast 📷"
        val managedName = "Managed SDR look"
        RegularDngWorkspace(context).use { fixture ->
            val donor = fixture.sensor("look-donor", donorBytes)
            val recipient = fixture.sensor("look-recipient", recipientBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("raw-look-output", sentinel)
            val toneOutput = fixture.png("raw-tone-look-output", sentinel)
            val managed = runBlocking {
                RegularDevelopLooks.save(fixture.storage, managedName, RegularWorkingProfile.SRGB,
                    EditDocument(grade = Grade(exposure = .25f))) { true }
            }
            assertTrue(managed is RegularDevelopLooks.Result.Ready)

            fun selectDevelop(label: String) {
                val control = compose.onNodeWithText(label, substring = false)
                if (!control.isDisplayed()) control.performScrollTo()
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasText(label, substring = false) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                control.assertIsDisplayed().assertIsEnabled().performClick()
            }

            fun setDevelop(label: String, value: Float) {
                selectDevelop(label)
                compose.onNodeWithContentDescription("Adjust $label", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
            }

            fixture.withEditor(compose) { editor ->
                editor.openDng(donor)
                editor.setExposure(-1f, "-1.00")
                setDevelop("Warmth", .25f)
                setDevelop("Contrast", .5f)
                val authored = editor.awaitRegular {
                    it.uri == donor && it.document.precisionWhiteBalance.warmth == .25f &&
                        it.document.precisionTone.contrast == .5f && it.document.grade.exposure == -1f
                }
                selectDevelop("Looks")
                editor.waitText("Save my look")
                selectDevelop("Save my look")
                val nameField = compose.onNodeWithTag(RegularDevelopLookTags.NAME)
                val saveLook = compose.onNodeWithTag(RegularDevelopLookTags.SAVE)
                if (!nameField.isDisplayed()) nameField.performScrollTo()
                nameField.performTextReplacement(lookName)
                assertEquals(28, lookName.length)
                assertEquals(lookName, nameField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                compose.onNodeWithTag(RegularDevelopLookTags.include(Scope.WHITE_BALANCE)).assertDoesNotExist()
                if (!saveLook.isDisplayed()) saveLook.performScrollTo()
                saveLook.assertIsEnabled().performClick()
                editor.waitText("Develop look saved.")
                selectDevelop("Close")
                editor.saveProject(donorName, scrollToCommand = true)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, donorName))
                assertEquals(authored.document, saved.content.document)
                editor.awaitRegular {
                    it.uri == donor && it.savedRef == saved.project && it.document == it.clean &&
                        it.document == authored.document
                }
            }

            val mixed = runBlocking { RegularDevelopLooks.load(fixture.storage) } as RegularDevelopLooks.Result.Ready
            val raw = mixed.looks.single { it.name == lookName }
            assertTrue(raw.raw)
            assertEquals(listOf(Scope.LIGHT, Scope.RAW_TONE, Scope.COLOR, Scope.CURVES), raw.scopes)
            assertEquals(.5f, raw.applyTo(EditDocument()).precisionTone.contrast)
            assertTrue(raw.applyTo(EditDocument()).precisionWhiteBalance.isNeutral)
            assertEquals((managed as RegularDevelopLooks.Result.Ready).looks.single(),
                mixed.looks.single { it.name == managedName })

            fixture.withEditor(compose) { editor ->
                val reopenedDonor = editor.awaitRegular {
                    it.uri == donor && it.savedRef?.name == donorName && it.document == it.clean
                }
                assertEquals(-1f, reopenedDonor.document.grade.exposure)
                editor.openMountedDng(recipient)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == recipient && it.precision == recipientIdentity }
                assertEquals(EditDocument(), opened.document)
                selectDevelop("Looks")
                editor.waitText("$managedName · Different source type")
                compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToKey(managedName)
                compose.onNodeWithTag(RegularDevelopLookTags.look(managedName)).assertIsEnabled().performClick()
                compose.onNodeWithTag(RegularDevelopLookTags.APPLY).assertIsNotEnabled()

                compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToKey(lookName)
                compose.onNodeWithTag(RegularDevelopLookTags.look(lookName)).assertIsEnabled().performClick()
                for (group in listOf(Scope.RAW_TONE, Scope.COLOR, Scope.CURVES)) {
                    val choice = compose.onNodeWithTag(RegularDevelopLookTags.scope(group))
                    if (!choice.isDisplayed()) choice.performScrollTo()
                    choice.assertIsSelected().performClick()
                }
                compose.onNodeWithTag(RegularDevelopLookTags.APPLY).assertIsEnabled().performClick()
                val applied = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == reduced }
                assertEquals(listOf(opened.document), applied.history.undo)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(fixture.read(output),
                    intArrayOf(25_465, 25_465, 25_465))

                editor.undo()
                val beforeTone = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == opened.document &&
                        it.history.redo == listOf(applied.document)
                }
                assertEquals(opened.history.undo, beforeTone.history.undo)
                selectDevelop("Looks")
                compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToKey(lookName)
                compose.onNodeWithTag(RegularDevelopLookTags.look(lookName)).assertIsEnabled().performClick()
                for (group in listOf(Scope.LIGHT, Scope.COLOR, Scope.CURVES)) {
                    val choice = compose.onNodeWithTag(RegularDevelopLookTags.scope(group))
                    if (!choice.isDisplayed()) choice.performScrollTo()
                    choice.assertIsSelected().performClick()
                }
                val rawTone = compose.onNodeWithTag(RegularDevelopLookTags.scope(Scope.RAW_TONE))
                if (!rawTone.isDisplayed()) rawTone.performScrollTo()
                rawTone.assertIsSelected()
                val applyTone = compose.onNodeWithTag(RegularDevelopLookTags.APPLY)
                if (!applyTone.isDisplayed()) applyTone.performScrollTo()
                applyTone.assertIsEnabled().performClick()
                val toneOnly = beforeTone.document.copy(
                    precisionTone = beforeTone.document.precisionTone.copy(contrast = .5f)
                )
                val toned = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == toneOnly }
                assertEquals(beforeTone.history.undo + beforeTone.document, toned.history.undo)
                assertTrue(toned.history.redo.isEmpty())
                assertEquals(opened.uri, toned.uri)
                assertEquals(opened.precisionFormat, toned.precisionFormat)
                assertEquals(recipientIdentity, toned.precision)

                val journal = PendingExportJournal(fixture.storage.filesDir)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(toneOutput) { assertArrayEquals(sentinel, fixture.read(toneOutput)) }
                compose.waitUntil(15_000) {
                    journal.read(ExportWorkspace.PHOTO) == null && fixture.read(toneOutput).size > sentinel.size
                }
                editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                // The calibrated 0.25 linear gray encodes to 36,485 with Contrast, versus 35,199 at neutral.
                RegularDngTestBytes.assertNativePngAtMinusOneEv(fixture.read(toneOutput),
                    intArrayOf(36_485, 36_485, 36_485))
                assertArrayEquals(donorBytes, fixture.read(donor))
                assertArrayEquals(recipientBytes, fixture.read(recipient))
            }
        }
    }

    @Test fun retiredDevelopLookApplyCannotChangeTheCurrentPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = RegularDngTestBytes.linearRaw()
        val identity = RegularDngTestBytes.linearRawIdentity
        val firstLook = "First RAW Look"
        val nextLook = "Next RAW Look"
        val expected = EditDocument(grade = Grade(exposure = -1f))
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("look-apply-source", original)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("look-apply-output", sentinel)
            runBlocking {
                val first = RegularDevelopLooks.save(fixture.storage, firstLook, RegularWorkingProfile.SRGB,
                    EditDocument(grade = Grade(exposure = .5f)), emptySet(), raw = true) { true }
                val second = RegularDevelopLooks.save(fixture.storage, nextLook, RegularWorkingProfile.SRGB,
                    expected.copy(precisionTone = expected.precisionTone.copy(contrast = .5f)),
                    emptySet(), raw = true) { true }
                assertTrue(first is RegularDevelopLooks.Result.Ready)
                assertTrue(second is RegularDevelopLooks.Result.Ready)
            }

            fun openLooks() {
                val chip = compose.onNodeWithText("Looks", substring = false)
                if (!chip.isDisplayed()) chip.performScrollTo()
                chip.assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasText("Save my look", substring = false) and isEnabled())
                        .fetchSemanticsNodes().size == 1
                }
            }

            fun selectLook(name: String) {
                compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToKey(name)
                compose.onNodeWithTag(RegularDevelopLookTags.look(name)).assertIsDisplayed()
                    .assertIsEnabled().performClick()
            }

            val apply = compose.onNodeWithTag(RegularDevelopLookTags.APPLY)
            fun captureApply(): () -> Boolean =
                requireNotNull(apply.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(EditDocument(), opened.document)

                fun assertStillSelectingNext() {
                    apply.assertIsDisplayed().assertIsEnabled()
                    compose.onNodeWithTag(RegularDevelopLookTags.LIST).performScrollToKey(nextLook)
                    compose.onNodeWithTag(RegularDevelopLookTags.look(nextLook)).assertIsSelected()
                    assertEquals(opened, editor.awaitRegular { it.uri == source })
                }

                openLooks()
                selectLook(firstLook)
                val previousLookApply = captureApply()
                selectLook(nextLook)
                compose.runOnIdle { previousLookApply() }
                assertStillSelectingNext()

                val previousDialogApply = captureApply()
                compose.onNodeWithText("Close", substring = false).assertIsDisplayed().assertIsEnabled().performClick()
                apply.assertDoesNotExist()
                openLooks()
                selectLook(nextLook)
                compose.runOnIdle { previousDialogApply() }
                assertStillSelectingNext()

                val previousScopeApply = captureApply()
                for (group in listOf(Scope.RAW_TONE, Scope.COLOR, Scope.CURVES)) {
                    val chip = compose.onNodeWithTag(RegularDevelopLookTags.scope(group))
                    if (!chip.isDisplayed()) chip.performScrollTo()
                    chip.assertIsDisplayed().assertIsSelected().performClick()
                }
                compose.runOnIdle { previousScopeApply() }
                assertStillSelectingNext()
                compose.onNodeWithTag(RegularDevelopLookTags.scope(Scope.LIGHT)).assertIsSelected()

                apply.performClick()
                apply.assertDoesNotExist()
                val applied = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }
                assertEquals(listOf(opened.document), applied.history.undo)
                assertTrue(applied.history.redo.isEmpty())
                editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(fixture.read(output),
                    intArrayOf(25_465, 25_465, 25_465))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun actualDngOpenExposureHistoryAndPng16ExportSurviveNamedReopen() =
        verifyCalibratedDngRoute(RegularDngTestBytes.supported(), RegularDngTestBytes.identity)

    @Test fun actualLosslessJpegDngOpensExportsExactPng16AndReopensWithItsCompressedIdentity() =
        verifyCalibratedDngRoute(RegularDngTestBytes.losslessJpeg(), RegularDngTestBytes.losslessJpegIdentity)

    @Test fun losslessDngWithRenderedPreviewSiblingsUsesTheRawIfdAndRefusesAnAliasedStrip() {
        val source = losslessDngWithRenderedPreviews()
        val rawChild = DngSensor.decode(source)
        val rawRoot = DngSensor.decode(losslessDngWithRenderedPreviews(rawAtRoot = true))
        assertEquals(rawChild.metadata.defaultCrop, rawRoot.metadata.defaultCrop)
        assertEquals(rawChild.rawSample(0, 0), rawRoot.rawSample(0, 0))
        val aliased = losslessDngWithRenderedPreviews(aliasRawStrip = true)
        val failure = assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(aliased) }
        assertTrue(failure.message.orEmpty().contains("overlap in raw strip"))

        // The two 8-bit previews have different gray values and a different size.
        // Only the original SOF3 Bayer samples yield these RGB16 values at -1 EV.
        verifyCalibratedDngRoute(
            source,
            RegularPrecisionSource.Identity("24f3654226681a32bf799066e8b9cf46455dd3fa5fff0e05e1c4749fabf0def8", 916L, 3, 4),
            minusOneEv = intArrayOf(25_939, 35_834, 49_786),
            malformedReplacement = aliased,
            reexportNamed = true
        )
    }

    @Test fun namedNeutralDngReopenRecoversClippedHighlightWithFreshExposure() {
        val sourceBytes = losslessDngWithRenderedPreviews()
        val identity = RegularPrecisionSource.Identity(
            "24f3654226681a32bf799066e8b9cf46455dd3fa5fff0e05e1c4749fabf0def8", 916L, 3, 4
        )
        assertEquals(identity.byteLength, sourceBytes.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(sourceBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("highlight-original", sourceBytes)
            val ordinary = fixture.png("highlight-ordinary", RegularDngTestBytes.regularPng())
            val sentinel = RegularDngTestBytes.destinationSentinel
            val neutralOutput = fixture.png("highlight-neutral", sentinel)
            val recoveredOutput = fixture.png("highlight-recovered", sentinel)
            assertNotEquals(neutralOutput, recoveredOutput)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            val project = "Named DNG highlight"
            val neutral = EditDocument()
            val reduced = neutral.copy(grade = Grade(exposure = -1f))

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(neutral, opened.document)
                assertTrue(opened.history.undo.isEmpty())
                assertTrue(opened.history.redo.isEmpty())

                fun exportPng(work: NativeRegularState, destination: Uri): ByteArray {
                    editor.sendExport(destination) {
                        assertArrayEquals(sentinel, fixture.read(destination))
                        val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        val request = requireNotNull(PhotoExportRequest.decode(pending))
                        assertEquals(work.ownerId, pending.nativeOwnerId)
                        assertEquals(source, request.source)
                        assertEquals(identity, request.precision)
                        assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                        assertEquals(work.document, request.edits)
                    }
                    editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                    compose.waitUntil(15_000) {
                        journal.read(ExportWorkspace.PHOTO) == null && !fixture.read(destination).contentEquals(sentinel)
                    }
                    return fixture.read(destination)
                }

                val clipped = exportPng(opened, neutralOutput)
                assertNeutralDngPngClipsBlue(clipped)
                val afterNeutralExport = editor.awaitRegular { it.ownerId == opened.ownerId }
                assertEquals(neutral, afterNeutralExport.document)
                assertEquals(opened.contentRevision, afterNeutralExport.contentRevision)
                assertEquals(opened.history, afterNeutralExport.history)
                assertEquals(identity, afterNeutralExport.precision)
                assertEquals(source, afterNeutralExport.uri)
                editor.saveProject(project, scrollToCommand = true)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, saved.project.name)
                assertEquals(source, saved.content.image)
                assertEquals(neutral, saved.content.document)
                assertNotNull(saved.content.linkedWork)
                val savedWorking = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == saved.project && it.clean == neutral
                }
                assertEquals(neutral, savedWorking.document)
                assertTrue(savedWorking.history.undo.isEmpty())
                assertTrue(savedWorking.history.redo.isEmpty())

                editor.openOrdinary(ordinary)
                val ordinaryWork = editor.awaitRegular { it.uri == ordinary && it.precision == null }
                editor.openProject(project, scrollToCommand = true)
                editor.exposureValue("+0.00")
                val reopened = editor.awaitRegular {
                    it.savedRef == saved.project && it.uri == source && it.precision == identity
                }
                assertNotEquals(savedWorking.ownerId, reopened.ownerId)
                assertNotEquals(ordinaryWork.ownerId, reopened.ownerId)
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertEquals(neutral, reopened.document)
                assertEquals(neutral, reopened.clean)
                assertTrue(reopened.history.undo.isEmpty())
                assertTrue(reopened.history.redo.isEmpty())

                editor.setExposure(-1f, "-1.00")
                val recovered = editor.awaitRegular { it.ownerId == reopened.ownerId && it.document == reduced }
                assertEquals(reopened.contentRevision + 1, recovered.contentRevision)
                assertEquals(reopened.sourceRevision, recovered.sourceRevision)
                assertEquals(reopened.sourceId, recovered.sourceId)
                assertEquals(source, recovered.uri)
                assertEquals(identity, recovered.precision)
                assertEquals(saved.project, recovered.savedRef)
                assertEquals(neutral, recovered.clean)
                assertEquals(listOf(neutral), recovered.history.undo)
                assertTrue(recovered.history.redo.isEmpty())
                RegularDngTestBytes.assertNativePngAtMinusOneEv(
                    exportPng(recovered, recoveredOutput), intArrayOf(25_939, 35_834, 49_786)
                )
                val afterRecoveryExport = editor.awaitRegular { it.ownerId == reopened.ownerId }
                assertEquals(recovered.contentRevision, afterRecoveryExport.contentRevision)
                assertEquals(reduced, afterRecoveryExport.document)
                assertEquals(recovered.history, afterRecoveryExport.history)
                assertEquals(saved.project, afterRecoveryExport.savedRef)

                editor.undo()
                editor.exposureValue("+0.00")
                val undone = editor.awaitRegular {
                    it.ownerId == reopened.ownerId && it.document == neutral && it.history.redo == listOf(reduced)
                }
                assertTrue(undone.history.undo.isEmpty())
                assertEquals(neutral, undone.clean)
                assertEquals(saved.project, undone.savedRef)
                assertEquals(source, undone.uri)
                assertEquals(identity, undone.precision)
                assertEquals(saved, ProjectStore.loadNamed(fixture.storage, project))
                assertArrayEquals(clipped, fixture.read(neutralOutput))
                assertArrayEquals(sourceBytes, fixture.read(source))
                editor.assertLaunchCounts(dng = 1, ordinary = 1, destination = 2)
            }
        }
    }

    private fun assertNeutralDngPngClipsBlue(bytes: ByteArray) {
        val compressed = ByteArrayOutputStream()
        val chunkNames = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..1024)
                val type = ByteArray(4).also(png::readFully)
                val payload = ByteArray(size).also(png::readFully)
                val crc = CRC32().apply {
                    update(type)
                    update(payload)
                }
                assertEquals(crc.value.toInt(), png.readInt())
                val name = type.toString(Charsets.US_ASCII)
                chunkNames += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use { header ->
                        assertEquals(3, header.readInt())
                        assertEquals(4, header.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), header.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                    "gAMA" -> assertEquals(45_455, DataInputStream(payload.inputStream()).use { it.readInt() })
                    "IDAT" -> compressed.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected neutral DNG PNG chunk $name")
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunkNames)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { pixels ->
            repeat(4) { row ->
                assertEquals(0, pixels.readUnsignedByte())
                repeat(3) { column ->
                    // The exact -1 EV codes bound neutral red and green across their rounding intervals.
                    val red = pixels.readUnsignedShort()
                    val green = pixels.readUnsignedShort()
                    assertTrue("Neutral DNG red at $column,$row: $red", red in 35_831..35_832)
                    assertTrue("Neutral DNG green at $column,$row: $green", green in 49_039..49_040)
                    assertEquals("Neutral DNG blue at $column,$row", 65_535, pixels.readUnsignedShort())
                }
            }
            assertEquals(-1, pixels.read())
        }
    }

    @Test fun actualSubTileBlockDngReopensByItsOriginalIdentityAndExportsExactPng16() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.subTileBlocks(),
            RegularDngTestBytes.subTileIdentity,
            reexportNamed = true
        )

    @Test fun actualDngUsesCapturedAnalogBalanceAndMatchingIndividualCalibrationThroughNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.individualCalibration(),
            RegularDngTestBytes.individualCalibrationIdentity,
            // In this TIFF both CM's diagonal and AsShotNeutral are (1/2, 1, 3/4).
            // Independently expand AB × CC × CM, then Bradford and sRGB at -1 EV.
            intArrayOf(20_486, 30_328, 45_707)
        )

    @Test fun actualDngUsesForwardMatrixWhiteThroughExactNamedReopenAndNativePng() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.forwardMatrix(),
            RegularDngTestBytes.forwardMatrixIdentity,
            // Use this TIFF's captured neutral for reference-white ratios,
            // then apply its diagonal D50 matrix and Bradford adaptation.
            intArrayOf(29_385, 32_571, 50_114)
        )

    @Test fun actualLinearizedDngDevelopsStoredCodesIntoVerifiedPng16AndReopensItsSource() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.linearizedSensor(),
            RegularDngTestBytes.linearizationIdentity,
            // Normalized green = (450 - 64)/(1024 - 64). The fixture neutral is
            // proportional to camera RGB, so Bradford maps it to gray at sRGB D65.
            // A -1 EV step multiplies by .5 before the sRGB transfer and rounding.
            intArrayOf(31_830, 31_830, 31_830)
        )

    @Test fun actualDngAppliesSignedBlackAxesThroughPng16AndRejectsMalformedReplacement() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.blackDeltas(),
            RegularDngTestBytes.blackDeltasIdentity,
            // The brightest black phase is 110 + 15.5 + 4.5 = 130.
            // Each Bayer site stores its own black plus a channel signal in the
            // captured neutral ratios. D65 gray before the transfer is 386 / 894 / 2.
            intArrayOf(32898, 32898, 32898),
            malformedReplacement = RegularDngTestBytes.invalidBlackDeltas()
        )

    @Test fun actualPackedTenBitBayerPreservesRowPaddingAndDefaultWhiteThroughNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedTen(),
            RegularDngTestBytes.packedTenIdentity,
            // The captured-neutral mosaic uses black 16 and default white 1023.
            // At -1 EV the D65 gray is 300 / (1023 - 16) / 2 before the sRGB transfer.
            minusOneEv = intArrayOf(27_668, 27_668, 27_668),
            malformedReplacement = RegularDngTestBytes.invalidPackedTenStrip(),
            reexportNamed = true
        )

    @Test fun actualPackedElevenBitBayerKeepsPaddedRowsAndNamedHighBitOutput() {
        val original = RegularDngTestBytes.packedTen()
        val header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = header.getInt(4)
        val entries = header.getShort(ifd).toInt()
        fun value(tag: Int): Int = (0 until entries).map { ifd + 2 + it * 12 }
            .single { header.getShort(it).toInt() and 65_535 == tag } + 8
        val offsets = header.getInt(value(273))
        val lengths = header.getInt(value(279))
        val bytes = original.copyOf()
        for (strip in 0 until 3) {
            val offset = header.getInt(offsets + strip * 4)
            val length = header.getInt(lengths + strip * 4)
            check(length % 7 == 0)
            for (row in offset until offset + length step 7) {
                val bits = original.slice(row until row + 7).joinToString("") {
                    (it.toInt() and 255).toString(2).padStart(8, '0')
                }
                val elevenBitRow = bits.take(50).chunked(10).joinToString("") { "0$it" } + "1"
                elevenBitRow.chunked(8).forEachIndexed { index, sample ->
                    bytes[row + index] = sample.toInt(2).toByte()
                }
            }
        }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(value(258), 11)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val malformed = bytes.copyOf().apply {
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(lengths, 13)
        }
        verifyCalibratedDngRoute(bytes, RegularPrecisionSource.Identity(digest, bytes.size.toLong(), 3, 4),
            // Neutral-proportional Bayer codes retain black 16 and green residual 300.
            // Default white is 2,047. At -1 EV, the D65 gray is 300 / (2047 - 16) / 2.
            minusOneEv = intArrayOf(19_742, 19_742, 19_742), malformedReplacement = malformed,
            reexportNamed = true)
    }

    @Test fun actualPackedTwelveBitStripsUseRowPaddingAndDefaultWhiteThroughNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedTwelve(),
            RegularDngTestBytes.packedTwelveIdentity,
            // The independently packed sensor uses black 64, a G residual of
            // 1,250 and a neutral-proportional mosaic. Default white is 4,095.
            // D65 gray at -1 EV is 1250 / (4095 - 64) / 2 before the sRGB transfer.
            intArrayOf(28_195, 28_195, 28_195)
        )

    @Test fun actualPackedFourteenBitTileUsesDefaultWhiteAndRejectsShortReplacement() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedFourteen(),
            RegularDngTestBytes.packedFourteenIdentity,
            // The full physical tile uses black 128 and a G residual of 3,000.
            // D65 gray at -1 EV is 3000 / (16383 - 128) / 2, with default white from 14 bits.
            intArrayOf(22_012, 22_012, 22_012),
            malformedReplacement = RegularDngTestBytes.invalidPackedTile()
        )

    @Test fun actualDngWithCapturedWhiteChromaticityRetainsCalibratedPngAndNamedIdentity() {
        val source = whiteChromaticityDng(1, 3, 1, 3)
        val identity = RegularPrecisionSource.Identity(
            "e2e3511b7b41ccaabc59b6eb56dc0062644106c3f970219d5bddf2c33f1d4518", 498L, 3, 4
        )
        // CIE x=y=1/3 gives unit XYZ. The existing camera matrix's diagonal maps
        // that to neutral (1/2, 1, 3/4), so the independent reference RGB16 stays exact.
        verifyCalibratedDngRoute(source, identity, malformedReplacement = whiteChromaticityDng(9, 10, 1, 2))
    }

    @Test fun actualLinearRawDngDevelopsEachPlaneAndKeepsTheSourceAcrossNamedReopen() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.linearRaw(),
            RegularDngTestBytes.linearRawIdentity,
            // Captured unit-Y XYZ white is [2, 1, .5]. The active sample is .25 of it,
            // so D65 adaptation yields linear RGB .25. Minus one EV gives .125,
            // which the sRGB transfer function encodes as 25465 in 16 bits.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = RegularDngTestBytes.invalidLinearRawPlane(),
            reexportNamed = true
        )

    @Test fun actualDngBaselineExposureAndSignedProfileOffsetSurviveNamedDevelopment() {
        val input = dngWithBaselineExposure(2)
        val digest = MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }
        // The unchanged LinearRaw gray is .25. A +1.5 EV baseline and -.5 EV profile
        // offset cancel the user's -1 EV, so independent sRGB16 remains 35199.
        verifyCalibratedDngRoute(
            input, RegularPrecisionSource.Identity(digest, input.size.toLong(), 3, 4),
            minusOneEv = intArrayOf(35_199, 35_199, 35_199),
            malformedReplacement = dngWithBaselineExposure(0), reexportNamed = true
        )
    }

    private fun dngWithBaselineExposure(offsetDenominator: Int): ByteArray {
        val original = RegularDngTestBytes.linearRaw()
        val before = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val originalDirectory = before.getInt(4)
        val count = before.getShort(originalDirectory).toInt() and 0xffff
        val directory = original.size
        val values = directory + 2 + (count + 2) * 12 + 4
        val bytes = original.copyOf(values + 16)
        val output = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val newFields = mapOf(50_730 to values, 51_109 to values + 8)
        val originals = (0 until count).associate { index ->
            val start = originalDirectory + 2 + 12 * index
            (before.getShort(start).toInt() and 0xffff) to start
        }
        require(newFields.keys.none(originals::containsKey))
        output.putInt(4, directory).position(directory)
        output.putShort((count + 2).toShort())
        for (tag in (originals.keys + newFields.keys).sorted()) {
            val pointer = newFields[tag]
            if (pointer == null) {
                output.put(original, originals.getValue(tag), 12)
            } else {
                output.putShort(tag.toShort()).putShort(10.toShort()).putInt(1).putInt(pointer)
            }
        }
        output.putInt(0).putInt(3).putInt(2).putInt(-1).putInt(offsetDenominator)
        check(!output.hasRemaining())
        return bytes
    }

    @Test fun actualLinearRawLensShadingPreservesPlaneMappingAndNamedDevelopment() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.gainMappedLinearRaw(),
            RegularDngTestBytes.gainMappedLinearRawIdentity,
            // The two maps give net .5 gain to all three planes. D65 gray moves from .25 to .125.
            // At -1 EV the independently expected linear value .0625 encodes to 18173.
            minusOneEv = intArrayOf(18_173, 18_173, 18_173),
            malformedReplacement = RegularDngTestBytes.invalidGainMappedLinearRawPlane(),
            reexportNamed = true
        )

    @Test fun directLinearRawResizingDeliversPngAndTiffWithoutReplacingTheOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceBytes = RegularDngTestBytes.gainMappedLinearRaw()
        val identity = RegularDngTestBytes.gainMappedLinearRawIdentity
        val sentinel = RegularDngTestBytes.destinationSentinel
        val name = "LinearRAW resize"
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("raw-resize", sourceBytes)
            val png = fixture.png("raw-sized-png", sentinel)
            val tiff = fixture.tiff("raw-sized-tiff", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            lateinit var frozen: String

            fun tapTag(tag: String) {
                compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun setCustomSize(format: String, width: Int, height: Int) {
                tapTag("regular-batch-size-$format")
                tapTag("regular-native-size-custom")
                compose.onNodeWithTag("regular-native-custom-width").performScrollTo()
                    .performTextReplacement(width.toString())
                compose.onNodeWithTag("regular-native-custom-height").performScrollTo()
                    .performTextReplacement(height.toString())
                compose.onNodeWithText("Output: $width × $height pixels").performScrollTo().assertIsDisplayed()
            }

            fun pending(width: Int, height: Int, tiffSpace: PrecisionTiff16.ColorSpace?) =
                requireNotNull(journal.read(ExportWorkspace.PHOTO)).also { record ->
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(record.recipe, request.encode())
                    assertEquals(saved.ownerId, record.nativeOwnerId)
                    assertEquals(source, request.source)
                    assertEquals(identity, request.precision)
                    assertEquals(saved.document, request.edits)
                    assertEquals(RegularPrecisionFormat.DNG, request.precisionFormat)
                    assertEquals(ExportPixelSize(width, height), request.settings.customSize)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(if (tiffSpace == null) ExportBackground.BLACK else ExportBackground.TRANSPARENT,
                        request.settings.background)
                    assertEquals(tiffSpace, request.tiffColorSpace)
                    assertTrue(request.sizedPrecision)
                    assertFalse(request.displayP3Png)
                }

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                val opened = editor.awaitRegular { it.precision == identity }
                editor.setExposure(-1f, "-1.00")
                editor.saveProject(name, scrollToCommand = true)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef?.name == name }

                editor.openSizedPrecisionExport()
                setCustomSize("PNG", 6, 8)
                compose.onNodeWithTag("regular-batch-background-PNG").performScrollTo()
                tapTag("regular-batch-background-PNG")
                tapTag("regular-batch-background-PNG-BLACK")
                tapTag("regular-native-size-export")
                editor.deliverPngExport(png) {
                    pending(6, 8, null)
                    assertArrayEquals(sentinel, fixture.read(png))
                }
                editor.waitText("Saved 6 × 8 · 16-bit PNG", substring = true)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(
                    fixture.read(png), intArrayOf(18_173, 18_173, 18_173), width = 6, height = 8
                )
                assertNull(journal.read(ExportWorkspace.PHOTO))

                editor.openSizedPrecisionExport()
                tapTag("regular-native-size-format-TIFF")
                compose.onNodeWithText("Display P3", substring = false).performTouchInput { click(center) }
                setCustomSize("TIFF", 8, 8)
                editor.expectTiffDestination()
                tapTag("regular-native-size-export")
                editor.deliverPngExport(source) {
                    frozen = pending(8, 8, PrecisionTiff16.ColorSpace.DISPLAY_P3).recipe
                }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                assertEquals(PendingExportPhase.RETRY, pending(8, 8, PrecisionTiff16.ColorSpace.DISPLAY_P3).phase)
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(sentinel, fixture.read(tiff))
            }

            fixture.withEditor(compose) { editor ->
                editor.waitText("Resume export")
                assertEquals(frozen, pending(8, 8, PrecisionTiff16.ColorSpace.DISPLAY_P3).recipe)
                editor.expectTiffDestination()
                compose.onNodeWithText("Retry export").assertIsEnabled().performClick()
                editor.deliverPngExport(tiff) {
                    assertEquals(frozen, pending(8, 8, PrecisionTiff16.ColorSpace.DISPLAY_P3).recipe)
                }
                editor.waitText("Saved 8 × 8 · 16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val bytes = fixture.read(tiff)
                val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(0x4949, data.getShort(0).toInt())
                assertEquals(42, data.getShort(2).toInt())
                val directory = data.getInt(4)
                val entries = (0 until data.getShort(directory).toInt()).associate { index ->
                    val offset = directory + 2 + index * 12
                    (data.getShort(offset).toInt() and 65_535) to offset
                }
                fun value(tag: Int) = data.getInt(entries.getValue(tag) + 8)
                assertEquals(8, value(256))
                assertEquals(8, value(257))
                assertEquals(2, value(338))
                assertEquals(512, value(279))
                val profile = value(34_675)
                val profileLength = data.getInt(entries.getValue(34_675) + 4)
                val profileHash = MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(profile, profile + profileLength))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                assertEquals("f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", profileHash)
                val strip = value(273)
                // The uniform gray input is .0625 linear after exposure. Fit doubles it to 6 × 8.
                for (y in 0 until 8) for (x in 0 until 8) {
                    val rgba = IntArray(4) { channel ->
                        data.getShort(strip + ((y * 8 + x) * 4 + channel) * 2).toInt() and 65_535
                    }
                    if (x == 0 || x == 7) assertArrayEquals(IntArray(4), rgba)
                    else {
                        assertEquals(65_535, rgba[3])
                        for (channel in 0..2) assertEquals(18_173.0, rgba[channel].toDouble(), 1.0)
                    }
                }
                assertEquals(saved, editor.awaitRegular { it.ownerId == saved.ownerId })
                assertArrayEquals(sourceBytes, fixture.read(source))
            }
        }
    }

    @Test fun actualLinearRawPolynomialFollowsGainMapsThroughNamedDevelopment() {
        val bytes = linearRawWithPolynomial()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularDngTestBytes.gainMappedLinearRawIdentity.copy(
            sha256 = digest, byteLength = bytes.size.toLong())
        verifyCalibratedDngRoute(
            bytes, identity,
            // The raw camera planes after GainMap are .25, .125 and .0625. Applying the polynomial
            // before Bradford adaptation yields signed sRGB. Red clips only at the PNG boundary.
            minusOneEv = intArrayOf(0, 39_661, 27_306),
            malformedReplacement = linearRawWithPolynomial(invalidCoefficient = true),
            reexportNamed = true
        )
    }

    @Test fun actualLinearRawAxisCorrectionsPreserveAlternatingRowsThroughNamedDevelopment() {
        val originalIdentity = RegularDngTestBytes.gainMappedLinearRawIdentity
        fun opcode(id: Int, count: Int, firstPlane: Int, planes: Int, value: (Int) -> Float): ByteArray =
            ByteBuffer.allocate(52 + count * 4).apply {
                putInt(id).putInt(0x01030000).putInt(0).putInt(36 + count * 4)
                putInt(0).putInt(0).putInt(0).putInt(0)
                putInt(firstPlane).putInt(planes).putInt(1).putInt(1)
                putInt(count)
                repeat(count) { index -> putFloat(value(index)) }
            }.array()
        val scale = opcode(12, originalIdentity.height, 0, 3) { index -> if (index % 2 == 0) 1.5f else 1f }
        // Preserve the captured neutral in camera coordinates, where the planes have different gains.
        val redDelta = opcode(11, originalIdentity.width, 0, 1) { -.125f }
        val greenDelta = opcode(11, originalIdentity.width, 1, 1) { -.0625f }
        val blueDelta = opcode(11, originalIdentity.width, 2, 1) { -.03125f }
        val optional = ByteBuffer.allocate(19).apply {
            putInt(99).putInt(0x01030000).putInt(1).putInt(3)
            put(byteArrayOf(1, 2, 3))
        }.array()
        val source = linearRawWithStageTwoOps(scale, redDelta, optional, greenDelta, blueDelta)
        // The third 32-bit opcode-header field contains flags. Clear only the optional bit.
        val required = ByteBuffer.wrap(optional.copyOf()).putInt(2 * Int.SIZE_BYTES, 0).array()
        val requiresUnsupportedOpcode = linearRawWithStageTwoOps(scale, redDelta, required, greenDelta, blueDelta)
        assertEquals(source.size, requiresUnsupportedOpcode.size)
        val flagByte = source.indices.single { source[it] != requiresUnsupportedOpcode[it] }
        assertEquals(1.toByte(), source[flagByte])
        assertEquals(0.toByte(), requiresUnsupportedOpcode[flagByte])
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = originalIdentity.copy(sha256 = digest, byteLength = source.size.toLong())
        val invalid = greenDelta.copyOf().also { ByteBuffer.wrap(it).putInt(48, originalIdentity.width - 1) }
        verifyCalibratedDngRoute(
            source, identity,
            // Gain maps leave .125. Row scales and column deltas yield .125/.0625 before -1 EV.
            minusOneEv = intArrayOf(18_173, 18_173, 18_173),
            oddRowMinusOneEv = intArrayOf(12_710, 12_710, 12_710),
            malformedReplacement = linearRawWithStageTwoOps(scale, redDelta, optional, invalid, blueDelta),
            reexportNamed = true,
            requiredOpcodeReplacement = requiresUnsupportedOpcode
        )
    }

    @Test fun actualLinearRawTableKeepsUnsignedLookupThroughNamedDevelopment() {
        val entries = 16_385
        val table = ByteBuffer.allocate(52 + entries * 2).apply {
            putInt(7).putInt(0x01030000).putInt(0).putInt(36 + entries * 2)
            putInt(0).putInt(0).putInt(0).putInt(0)
            putInt(0).putInt(3).putInt(1).putInt(1)
            putInt(entries)
            repeat(entries) { index ->
                val value = when (index) {
                    4_096 -> 8_192
                    8_192 -> 16_384
                    16_384 -> 32_768
                    else -> index
                }
                putShort(value.toShort())
            }
        }.array()
        val source = linearRawWithStageTwoOps(table)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularDngTestBytes.gainMappedLinearRawIdentity.copy(
            sha256 = digest, byteLength = source.size.toLong())
        val invalid = table.copyOf().also { ByteBuffer.wrap(it).putInt(48, entries - 1) }
        verifyCalibratedDngRoute(
            source, identity,
            // The three exact LUT indices restore the calibrated neutral at 16384 / 65535 before -1 EV.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = linearRawWithStageTwoOps(invalid),
            reexportNamed = true
        )
    }

    @Test fun actualLinearRawStageTwoVignetteFollowsGainMapsAndPrecedesPlaneDeltas() {
        val originalIdentity = RegularDngTestBytes.gainMappedLinearRawIdentity
        fun vignette(centerX: Double): ByteArray {
            val parameterBytes = 7 * Double.SIZE_BYTES
            return ByteBuffer.allocate(16 + parameterBytes).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(3).putInt(0x01030000).putInt(0).putInt(parameterBytes)
                putDouble(1.0)
                repeat(4) { putDouble(0.0) }
                putDouble(centerX).putDouble(.5)
            }.array()
        }

        fun columnDelta(plane: Int, delta: Float): ByteArray {
            val count = originalIdentity.width
            val parameterBytes = 36 + count * Float.SIZE_BYTES
            return ByteBuffer.allocate(16 + parameterBytes).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(11).putInt(0x01030000).putInt(0).putInt(parameterBytes)
                putInt(0).putInt(0).putInt(0).putInt(0)
                putInt(plane).putInt(1).putInt(1).putInt(1)
                putInt(count)
                repeat(count) { putFloat(delta) }
            }.array()
        }

        val deltas = arrayOf(columnDelta(0, .125f), columnDelta(1, .0625f), columnDelta(2, .03125f))
        val source = linearRawWithStageTwoOps(vignette(.5), *deltas)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = originalIdentity.copy(sha256 = digest, byteLength = source.size.toLong())
        // The gain maps leave camera planes (.25, .125, .0625). Apply the radial gain G before
        // the plane offsets so neutral balancing and -1 EV give (G + .5) / 16 in every channel.
        // The active 3 x 4 pixel centers give these sRGB codes. Swapping the deltas before
        // the vignette would give 27_096 at an outer corner instead of 25_586.
        val expected = arrayOf(
            intArrayOf(25_586, 24_599, 25_586),
            intArrayOf(23_562, 22_466, 23_562)
        )
        verifyCalibratedDngRoute(
            source, identity,
            malformedReplacement = linearRawWithStageTwoOps(vignette(Double.NaN), *deltas),
            channelTolerance = 1, reexportNamed = true,
            expectedAtMinusOneEv = { column, row ->
                val sample = expected[minOf(row, identity.height - 1 - row)][column]
                intArrayOf(sample, sample, sample)
            }
        )
    }

    private fun linearRawWithPolynomial(invalidCoefficient: Boolean = false): ByteArray {
        val polynomial = ByteBuffer.allocate(76).apply {
            putInt(8).putInt(0x01030000).putInt(0).putInt(60)
            putInt(0).putInt(0).putInt(0).putInt(0)
            putInt(0).putInt(3).putInt(1).putInt(1)
            putInt(2).putDouble(.125).putDouble(.5)
                .putDouble(if (invalidCoefficient) Double.NaN else .25)
        }.array()
        return linearRawWithStageTwoOps(polynomial)
    }

    private fun linearRawWithStageTwoOps(vararg operations: ByteArray): ByteArray {
        val source = RegularDngTestBytes.gainMappedLinearRaw()
        val input = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
        val directory = input.getInt(4)
        val count = input.getShort(directory).toInt() and 0xffff
        val field = (0 until count).map { directory + 2 + it * 12 }
            .single { (input.getShort(it).toInt() and 0xffff) == 51_009 }
        val originalLength = input.getInt(field + 4)
        val originalOffset = input.getInt(field + 8)
        val newOffset = (source.size + 1) and -2
        val newLength = originalLength + operations.sumOf { it.size }
        val bytes = source.copyOf(newOffset + newLength)
        source.copyInto(bytes, newOffset, originalOffset, originalOffset + originalLength)
        val output = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        output.position(newOffset + originalLength)
        for (operation in operations) output.put(operation)
        output.putInt(field + 4, newLength)
        output.putInt(field + 8, newOffset)
        val list = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        list.putInt(newOffset, list.getInt(newOffset) + operations.size)
        return bytes
    }

    @Test fun actualPackedTenBitLinearRawPreservesDistinctPlanesAndPaddedRows() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedTenLinearRaw(),
            RegularDngTestBytes.packedTenLinearRawIdentity,
            // Alternating calibrated rows represent .25 and .5 of the captured white.
            // Exposure at -1 EV yields linear .125 and .25 with the same D65 adaptation.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            oddRowMinusOneEv = intArrayOf(35_199, 35_199, 35_199),
            malformedReplacement = RegularDngTestBytes.invalidPackedTenLinearRawStrip(),
            reexportNamed = true
        )

    @Test fun orientedLinearRawDngRotatesCalibratedPixelsAndRetainsItsOriginalThroughNamedReopen() {
        val bytes = RegularDngTestBytes.orientedPackedTenLinearRaw(6)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        verifyCalibratedDngRoute(bytes, RegularPrecisionSource.Identity(digest, bytes.size.toLong(), 4, 3),
            // A clockwise rotation turns the original .25/.5 rows into .5/.25 columns.
            minusOneEv = intArrayOf(35_199, 35_199, 35_199),
            oddColumnMinusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = RegularDngTestBytes.orientedPackedTenLinearRaw(9),
            reexportNamed = true)
    }

    @Test fun actualPackedTwelveBitLinearRawDngKeepsItsPlaneValuesAcrossNamedReexport() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedTwelveLinearRaw(),
            RegularDngTestBytes.packedTwelveLinearRawIdentity,
            // Per-plane normalization gives [.5, .25, .125], .25 of the captured unit-Y white.
            // D65 adaptation and -1 EV give .125 in linear sRGB, or 25465 in RGB16.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = RegularDngTestBytes.invalidPackedTwelveLinearRawStrip(),
            reexportNamed = true
        )

    @Test fun actualPackedFourteenBitLinearRawReopensAndPreservesDistinctPaddedRows() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.packedFourteenLinearRaw(),
            RegularDngTestBytes.packedFourteenLinearRawIdentity,
            // D65 adaptation maps the alternating active rows to linear gray .25 and .5.
            // At -1 EV, .125 and .25 encode to 25465 and 35199 respectively.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            oddRowMinusOneEv = intArrayOf(35_199, 35_199, 35_199),
            malformedReplacement = RegularDngTestBytes.invalidPackedFourteenLinearRawStrip(),
            reexportNamed = true
        )

    @Test fun actualLosslessLinearRawDngReopensAndReexportsWithoutReshapingItsPlanes() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.losslessLinearRaw(),
            RegularDngTestBytes.losslessLinearRawIdentity,
            // Unequal stored planes with per-plane black and white levels are .25 of captured unit-Y white.
            // Standard D65 adaptation and minus one EV therefore yield sRGB-encoded 25465 per channel.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = RegularDngTestBytes.mismatchedLosslessLinearRawBlock(),
            reexportNamed = true
        )

    @Test fun actualPredictorFiveLinearRawRetainsHighBitPixelsAndNamedSource() =
        verifyCalibratedDngRoute(
            RegularDngTestBytes.predictorFiveLinearRaw(),
            RegularDngTestBytes.predictorFiveLinearRawIdentity,
            // Predictor 5 reconstructs each active plane as [21000, 14500, 10500].
            // The calibrated white yields .25 linear RGB and -1 EV gives .125, or 25465 in sRGB16.
            minusOneEv = intArrayOf(25_465, 25_465, 25_465),
            malformedReplacement = RegularDngTestBytes.unsupportedLinearRawPointTransform(),
            reexportNamed = true
        )

    private fun losslessDngWithRenderedPreviews(
        rawAtRoot: Boolean = false,
        aliasRawStrip: Boolean = false
    ): ByteArray {
        val original = RegularDngTestBytes.losslessJpeg()
        val input = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val rawIfd = input.getInt(4)
        val entries = (0 until input.getShort(rawIfd).toInt()).associate { index ->
            val offset = rawIfd + 2 + index * 12
            (input.getShort(offset).toInt() and 65_535) to original.copyOfRange(offset, offset + 12)
        }
        val rootTags = setOf(274, 50_706, 50_707, 50_708, 50_721, 50_727, 50_728, 50_778)
        val rawStripOffset = ByteBuffer.wrap(entries.getValue(273)).order(ByteOrder.LITTLE_ENDIAN).getInt(8)

        fun scalar(tag: Int, type: Int, value: Int, count: Int = 1): Pair<Int, ByteArray> =
            tag to ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value).array()

        fun preview(role: Int, offset: Int) = mapOf(
            scalar(254, 4, role), scalar(256, 4, 2), scalar(257, 4, 2), scalar(258, 3, 8),
            scalar(259, 3, 1), scalar(262, 3, 1), scalar(273, 4, offset),
            scalar(277, 3, 1), scalar(278, 4, 2), scalar(279, 4, 4)
        )

        // Keep the compressed sensor, calibration payloads and their offsets. When IFD0
        // is a thumbnail, the rendered preview child deliberately precedes the raw child.
        val subIfds = original.size
        val thumbnailPixels = subIfds + 8
        val alternatePixels = if (rawAtRoot) subIfds else thumbnailPixels + 4
        val alternateIfd = alternatePixels + 4
        val alternateFields = preview(0x10001, if (aliasRawStrip) rawStripOffset else alternatePixels)
        val rootIfd = alternateIfd + 6 + alternateFields.size * 12
        val rootFields = if (rawAtRoot) {
            entries + scalar(330, 4, alternateIfd)
        } else {
            preview(1, thumbnailPixels) + entries.filterKeys { it in rootTags } + scalar(330, 4, subIfds, count = 2)
        }
        val result = original.copyOf(rootIfd + 6 + rootFields.size * 12)
        val output = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        fun writeIfd(offset: Int, fields: Map<Int, ByteArray>) {
            output.position(offset)
            output.putShort(fields.size.toShort())
            fields.toSortedMap().values.forEach { output.put(it) }
            output.putInt(0)
        }

        output.putInt(4, rootIfd)
        if (!rawAtRoot) {
            output.putInt(subIfds, alternateIfd).putInt(subIfds + 4, rawIfd)
            result.fill(23, thumbnailPixels, alternatePixels)
            writeIfd(rawIfd, entries.filterKeys { it !in rootTags })
        }
        result.fill(117, alternatePixels, alternateIfd)
        writeIfd(alternateIfd, alternateFields)
        writeIfd(rootIfd, rootFields)
        return result
    }

    private fun whiteChromaticityDng(xn: Int, xd: Int, yn: Int, yd: Int): ByteArray =
        RegularDngTestBytes.supported().apply {
            val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(50_728, tiff.getShort(250).toInt() and 65_535)
            assertEquals(408, tiff.getInt(258))
            tiff.putShort(250, 50_729.toShort()).putInt(254, 2)
            tiff.position(408)
            tiff.putInt(xn).putInt(xd).putInt(yn).putInt(yd)
        }

    @Test fun actualDngGainMapSurvivesNamedReopenAndKeepsMalformedReplacementOut() {
        val input = dngWithActiveGain(.5f)
        val identity = RegularPrecisionSource.Identity(
            "994b1be8d868e34f5fec181c49c99d4972e7b31ef622a72c791656440511403d", 892L, 3, 4
        )
        // Native camera RGB is (.25, .5, .75) before the .5 gain. Calibrate with
        // the fixture matrix and captured white, then apply another .5 at -1 EV.
        verifyCalibratedDngRoute(input, identity, intArrayOf(18_529, 25_941, 36_393),
            malformedReplacement = dngWithActiveGain(Float.NaN))
    }

    @Test fun actualDngStageThreeGainMapsDevelopDemosaicedPlanesInFileOrder() {
        val input = dngWithActiveGain(51_022, listOf(
            floatArrayOf(1f, .75f, 1.5f),
            floatArrayOf(1f, 1f, .5f)
        ))
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, input.size.toLong(), 3, 4)

        // Raw R/G/B (.25, .5, .75) becomes (.25, .375, 1) before the second map
        // halves blue. Independent camera matrix, Bradford and -1 EV give these PNG16 codes.
        verifyCalibratedDngRoute(input, identity, intArrayOf(39_072, 26_046, 41_530),
            malformedReplacement = dngWithActiveGain(51_022, listOf(floatArrayOf(1f, .75f, Float.NaN))),
            channelTolerance = 1, reexportNamed = true)
    }

    @Test fun actualDngStageThreePointwiseOpcodesDevelopTheSelectedRgbPlanes() {
        fun payload(bytes: Int, plane: Int): ByteBuffer =
            ByteBuffer.allocate(32 + bytes).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(0).putInt(0).putInt(4).putInt(3)
                putInt(plane).putInt(1).putInt(1).putInt(1)
            }
        fun axis(plane: Int, count: Int, amount: Float): ByteArray =
            payload(4 + count * 4, plane).apply {
                putInt(count)
                repeat(count) { putFloat(amount) }
            }.array()

        val lookup = payload(6, 1).putInt(1).putShort(40_960.toShort()).array()
        val polynomial = payload(20, 0).putInt(1).putDouble(.125).putDouble(1.0).array()
        val operations = listOf(
            7 to lookup,
            8 to polynomial,
            10 to axis(2, 4, -.125f),
            11 to axis(1, 3, -.0625f),
            12 to axis(0, 4, .75f),
            13 to axis(2, 3, .75f)
        )
        val source = dngWithActiveOpcodes(51_022, operations)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, source.size.toLong(), 3, 4)
        // RGB becomes .28125, 40960/65535 - .0625 and .46875 before camera color and -1 EV.
        verifyCalibratedDngRoute(source, identity, intArrayOf(36_230, 37_226, 39_246),
            channelTolerance = 1, reexportNamed = true)
    }

    @Test fun actualDngStageThreeVignetteFollowsTheOpticalCenterThroughNamedReopen() {
        fun vignette(centerX: Double): ByteArray {
            val parameters = ByteBuffer.allocate(7 * Double.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
                .putDouble(.5).putDouble(.25).putDouble(0.0).putDouble(0.0).putDouble(0.0)
                .putDouble(centerX).putDouble(.5).array()
            return dngWithActiveOpcodes(51_022, listOf(3 to parameters))
        }
        val source = vignette(.25)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, source.size.toLong(), 3, 4)
        // Independent pixel-center radius, radial gain, clipping, camera matrix and -1 EV.
        val expected = listOf(
            listOf(intArrayOf(27_641, 38_106, 52_862), intArrayOf(28_040, 38_639, 53_583),
                intArrayOf(31_019, 41_438, 56_525)),
            listOf(intArrayOf(26_154, 36_121, 50_174), intArrayOf(26_508, 36_594, 50_814),
                intArrayOf(28_449, 39_185, 54_322))
        )
        verifyCalibratedDngRoute(source, identity, malformedReplacement = vignette(Double.NaN),
            channelTolerance = 1, reexportNamed = true,
            expectedAtMinusOneEv = { column, row -> expected[minOf(row, 3 - row)][column] })
    }

    @Test fun actualDngStageThreeWarpSamplesActiveRgbBeforeTheDefaultCrop() {
        fun axis(firstPlane: Int, planes: Int, values: FloatArray): ByteArray =
            ByteBuffer.allocate(36 + values.size * Float.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(0).putInt(0).putInt(4).putInt(3)
                putInt(firstPlane).putInt(planes).putInt(1).putInt(1)
                putInt(values.size)
                for (value in values) putFloat(value)
            }.array()

        val original = dngWarpGradient()

        fun warped(radial: Double): ByteArray {
            val warp = ByteBuffer.allocate(68).order(ByteOrder.BIG_ENDIAN).putInt(1)
                .putDouble(radial).putDouble(.12).putDouble(-.03).putDouble(.02)
                .putDouble(.04).putDouble(-.06).putDouble(.25).putDouble(.5).array()
            return dngWithActiveOpcodes(51_022, listOf(
                11 to axis(1, 1, floatArrayOf(-.005f, .015f, -.01f)),
                1 to warp,
                12 to axis(0, 3, floatArrayOf(.95f, .85f, .75f, .65f))
            ), original)
        }

        val source = warped(.9)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, source.size.toLong(), 2, 4)
        // Independent Adobe SDK coordinates and cubic phases, with the green delta before warp
        // and row scale after. The first output column reads active pixels outside the default crop.
        val expected = listOf(
            listOf(intArrayOf(0, 22_032, 11_882), intArrayOf(16_915, 12_674, 15_005)),
            listOf(intArrayOf(0, 21_605, 12_311), intArrayOf(17_293, 12_090, 14_997)),
            listOf(intArrayOf(0, 20_771, 12_309), intArrayOf(17_279, 11_331, 14_703)),
            listOf(intArrayOf(0, 19_723, 12_056), intArrayOf(17_056, 10_659, 14_321))
        )
        verifyCalibratedDngRoute(source, identity, malformedReplacement = warped(-1.0),
            channelTolerance = 1, reexportNamed = true,
            expectedAtMinusOneEv = { column, row -> expected[row][column] })
    }

    @Test fun actualDngRectilinearWarpUsesIndependentRgbPlaneCoefficients() {
        val coefficients = listOf(
            doubleArrayOf(.9, .12, -.03, .02, .04, -.06),
            doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(1.16, -.07, .025, -.015, -.024, .019)
        )
        val expected = listOf(
            listOf(intArrayOf(11_541, 14_701, 13_479), intArrayOf(13_682, 16_462, 15_387)),
            listOf(intArrayOf(14_354, 14_580, 14_299), intArrayOf(14_526, 17_339, 16_061)),
            listOf(intArrayOf(14_463, 15_998, 15_383), intArrayOf(13_838, 18_927, 17_003)),
            listOf(intArrayOf(13_969, 17_629, 16_272), intArrayOf(14_787, 19_600, 17_852))
        )
        verifyDngPlaneWarp(1, coefficients, coefficients.take(2), expected)
    }

    @Test fun actualDngFisheyeWarpUsesAngularRadiusOnEachRgbPlane() {
        val coefficients = listOf(
            doubleArrayOf(.94, .07, -.025, .01),
            doubleArrayOf(1.12, -.12, .04, -.015),
            doubleArrayOf(.78, .14, -.04, .015)
        )
        val expected = listOf(
            listOf(intArrayOf(14_263, 12_826, 13_737), intArrayOf(14_902, 15_620, 15_251)),
            listOf(intArrayOf(15_585, 13_382, 14_650), intArrayOf(15_673, 16_577, 15_994)),
            listOf(intArrayOf(14_516, 15_984, 15_162), intArrayOf(15_071, 18_379, 16_507)),
            listOf(intArrayOf(14_405, 17_485, 15_790), intArrayOf(15_021, 19_546, 17_026))
        )
        val folded = coefficients.dropLast(1) + listOf(doubleArrayOf(-1.0, 0.0, 0.0, 0.0))
        verifyDngPlaneWarp(2, coefficients, folded, expected)
    }

    private fun verifyDngPlaneWarp(
        opcode: Int, coefficients: List<DoubleArray>, rejected: List<DoubleArray>,
        expected: List<List<IntArray>>
    ) {
        val original = dngWarpGradient()
        fun withWarp(planes: List<DoubleArray>): ByteArray {
            val data = ByteBuffer.allocate(20 + planes.sumOf { it.size * Double.SIZE_BYTES })
                .order(ByteOrder.BIG_ENDIAN).putInt(planes.size)
            planes.forEach { plane -> plane.forEach { data.putDouble(it) } }
            data.putDouble(.25).putDouble(.5)
            return dngWithActiveOpcodes(51_022, listOf(opcode to data.array()), original)
        }

        // Exact RGB16 values computed from the Adobe source-coordinate model, independent
        // separable cubic taps and the fixture's declared capture and color calibration.
        val source = withWarp(coefficients)
        val digest = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, source.size.toLong(), 2, 4)
        verifyCalibratedDngRoute(source, identity, malformedReplacement = withWarp(rejected),
            channelTolerance = 1, reexportNamed = true,
            expectedAtMinusOneEv = { column, row -> expected[row][column] })
    }

    private fun dngWarpGradient(): ByteArray =
        RegularDngTestBytes.linearRaw().apply {
            val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(320, tiff.getInt(90))
            assertEquals(386, tiff.getInt(246))
            assertEquals(394, tiff.getInt(258))
            tiff.putInt(386, 1).putInt(394, 2)
            for (y in 0..3) for (x in 0..2) {
                val storedY = y + 1
                val start = tiff.getInt(320 + 4 * (storedY / 2))
                val pixel = start + (storedY % 2) * 30 + (x + 1) * 6
                val level = 100 + 40 * x + 20 * y
                tiff.putShort(pixel, (1_000 + 40 * level).toShort())
                tiff.putShort(pixel + 2, (2_000 + 25 * level).toShort())
                tiff.putShort(pixel + 4, (3_000 + 15 * level).toShort())
            }
        }

    private fun dngWithActiveGain(gain: Float): ByteArray =
        dngWithActiveGain(51_009, listOf(floatArrayOf(gain)))

    private fun dngWithActiveGain(tag: Int, maps: List<FloatArray>): ByteArray =
        dngWithActiveOpcodes(tag, maps.map { gains ->
            val data = ByteBuffer.allocate(76 + gains.size * 4).order(ByteOrder.BIG_ENDIAN)
            data.putInt(0).putInt(0).putInt(4).putInt(3)
            data.putInt(0).putInt(gains.size).putInt(1).putInt(1)
            data.putInt(1).putInt(1).putDouble(1.0).putDouble(1.0).putDouble(0.0).putDouble(0.0)
            data.putInt(gains.size)
            for (gain in gains) data.putFloat(gain)
            9 to data.array()
        })

    private fun dngWithActiveOpcodes(
        tag: Int, operations: List<Pair<Int, ByteArray>>, original: ByteArray = RegularDngTestBytes.supported()
    ): ByteArray {
        val tiff = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val originalDirectory = tiff.getInt(4)
        val fields = tiff.getShort(originalDirectory).toInt()
        val newDirectory = original.size
        val newField = newDirectory + 2 + fields * 12
        val payload = newField + 12 + 4
        val listLength = 4 + operations.sumOf { (_, bytes) -> 16 + bytes.size }
        val enlarged = original.copyOf(payload + listLength)
        original.copyInto(enlarged, newDirectory + 2, originalDirectory + 2, originalDirectory + 2 + fields * 12)
        val data = ByteBuffer.wrap(enlarged).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(4, newDirectory).putShort(newDirectory, (fields + 1).toShort())
        data.position(newField)
        data.putShort(tag.toShort()).putShort(7).putInt(listLength).putInt(payload).putInt(0)
        data.order(ByteOrder.BIG_ENDIAN)
        data.putInt(operations.size)
        for ((opcode, bytes) in operations) {
            data.putInt(opcode).putInt(0x01030000).putInt(0).putInt(bytes.size)
            data.put(bytes)
        }
        check(!data.hasRemaining())
        return enlarged
    }

    @Test fun dualIlluminantEndpointsAndInteriorUseIndependentColorAnchors() {
        data class Anchor(val white: DualCaptureWhite, val reversed: Boolean, val srgb: FloatArray, val p3: FloatArray)
        // Adobe DNG 1.7.1 chapter 6, ICC.1:2022 Annex E, and sRGB/P3 primary xy.
        // CIE 1931 1 nm Planck integration gives 2855.481, 4700.010, 6503.471 K
        // for the two standard illuminants and the interior white. Its cool matrix
        // weight is 0.699645935 using reciprocal temperatures (0.505628965 in kelvins).
        // The untouched Bayer codes 256, 512 and 768 yield native RGB .25, .5, .75.
        val anchors = listOf(
            Anchor(DualCaptureWhite.WARM_XY, false,
                floatArrayOf(-.23631103f, .59917977f, 3.26351482f),
                floatArrayOf(-.08797964f, .57144632f, 3.01083755f)),
            Anchor(DualCaptureWhite.INTERIOR_XY, true,
                floatArrayOf(-.23681908f, .67966308f, 1.13715753f),
                floatArrayOf(-.07410864f, .64924119f, 1.08056497f)),
            Anchor(DualCaptureWhite.COOL_XY, false,
                floatArrayOf(-.22396101f, .69196281f, .75744583f),
                floatArrayOf(-.06134970f, .66155945f, .73594002f))
        )
        for ((white, reversed, srgbExpected, p3Expected) in anchors) {
            val source = DngSensor.decode(dualIlluminantDng(white, reverseSlots = reversed))
            val srgb = DngColorTransform.fromVerifiedFrame(source, DngColorTransform.Space.LINEAR_SRGB)
            assertEquals(white.components[0] / 1_000_000.0, srgb.sourceWhite.x, 1e-6)
            assertEquals(white.components[1] / 1_000_000.0, srgb.sourceWhite.y, 1e-6)
            assertEquals(3, srgb.width)
            assertEquals(4, srgb.height)
            val p3 = srgb.inSpace(DngColorTransform.Space.LINEAR_DISPLAY_P3)
            // Interior CCT permits the small difference between a fitted and an integrated locus.
            val tolerance = if (white == DualCaptureWhite.INTERIOR_XY) .002f else 2e-6f
            for ((frame, expected) in listOf(srgb to srgbExpected, p3 to p3Expected)) {
                val row = FloatArray(3 * frame.width)
                val repeated = FloatArray(row.size) { expected[it % 3] }
                for (y in 0 until frame.height) {
                    frame.writeLinearRgbRow(y, row)
                    assertArrayEquals("${white.name} ${frame.space} row $y", repeated, row, tolerance)
                }
            }
        }
    }

    @Test fun actualDualIlluminantDngRetainsPairedCalibrationThroughNamedReopenAndNativePng() {
        val original = dualIlluminantDng(DualCaptureWhite.INTERIOR_NEUTRAL, pairedProfile = true)
        val frame = DngColorTransform.fromVerifiedFrame(DngSensor.decode(original), DngColorTransform.Space.LINEAR_SRGB)
        assertEquals(.354096, frame.sourceWhite.x, .00015)
        assertEquals(.358607, frame.sourceWhite.y, .00015)
        val row = FloatArray(3 * frame.width)
        frame.writeLinearRgbRow(1, row)
        val expected = floatArrayOf(.31606043f, .59957917f, .82786750f)
        assertArrayEquals(FloatArray(row.size) { expected[it % 3] }, row, .002f)
        val incomplete = dualIlluminantDng(DualCaptureWhite.INTERIOR_NEUTRAL,
            pairedProfile = true, omitSecondForwardMatrix = true)
        val rejected = DngSensor.decode(incomplete).metadata.calibrationSupport
        assertTrue(rejected is DngSensor.CalibrationSupport.Unsupported)
        assertTrue((rejected as DngSensor.CalibrationSupport.Unsupported).reason.contains("matched ForwardMatrix pair"))
        // This independently encoded neutral is AB × interpolated CC × CM × XYZ.
        // Then FM × diag(1 / reference neutral) × inverse(AB × CC), Bradford to
        // D65 and -1 EV give these PNG16 codes. A linear-Kelvin blend would yield
        // 24,985 / 39,043 / 44,590; ignoring paired CC and AB would change red to 29,082.
        verifyCalibratedDngRoute(
            original,
            RegularPrecisionSource.Identity(DUAL_PROFILE_SHA256, 1_380L, 3, 4),
            intArrayOf(28_448, 38_249, 44_271),
            malformedReplacement = incomplete,
            channelTolerance = 65,
            reexportNamed = true
        )
    }

    @Test fun actualD50D65DngDevelopsAndReexportsFromItsNamedOriginal() {
        val d50 = DualColorCalibration(23, intArrayOf(50_000, 0, 0, 0, 100_000, 0, 0, 0, 150_000))
        val d65 = DualColorCalibration(21, intArrayOf(62_500, 0, 0, 0, 100_000, 0, 0, 0, 150_000))
        val original = dualIlluminantDng(DualCaptureWhite.D55_XY, warmColor = d50, coolColor = d65)
        val duplicate = dualIlluminantDng(DualCaptureWhite.D55_XY,
            warmColor = d50, coolColor = d65.copy(illuminant = 23))
        val failure = assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(duplicate) }
        assertTrue(failure.message.orEmpty().contains("requires distinct"))

        // The original strip gives camera RGB .25, .5, .75. Using CIE D50/D55/D65
        // temperatures of 5003/5503/6504 K gives a D65 matrix weight of .393704.
        // The inverse of that blended matrix, ICC Bradford adaptation, and sRGB
        // encoding at -1 EV give these 16-bit samples. Treating D50 as D55 gives
        // red 36746 instead. Allow 12 codes for the fitted CCT and rounding.
        verifyCalibratedDngRoute(
            original,
            RegularPrecisionSource.Identity(D50_PROFILE_SHA256, 964L, 3, 4),
            intArrayOf(32_009, 35_966, 36_703),
            malformedReplacement = duplicate,
            channelTolerance = 12,
            reexportNamed = true
        )
    }

    private enum class DualCaptureWhite(val tag: Int, val components: IntArray) {
        WARM_XY(50_729, intArrayOf(447_580, 407_450)),
        INTERIOR_XY(50_729, intArrayOf(354_096, 358_607)),
        COOL_XY(50_729, intArrayOf(312_710, 329_030)),
        D55_XY(50_729, intArrayOf(332_430, 347_440)),
        INTERIOR_NEUTRAL(50_728, intArrayOf(857_068, 932_786, 770_160))
    }

    private data class DualColorCalibration(val illuminant: Int, val matrix: IntArray)

    private data class DngField(val tag: Int, val type: Int, val count: Int, val bytes: ByteArray)

    private fun dualIlluminantDng(
        white: DualCaptureWhite,
        reverseSlots: Boolean = false,
        pairedProfile: Boolean = false,
        omitSecondForwardMatrix: Boolean = false,
        warmColor: DualColorCalibration = DualColorCalibration(
            17, intArrayOf(55_000, -4_000, 3_000, 4_000, 100_000, -1_000, 2_000, 4_000, 72_000)
        ),
        coolColor: DualColorCalibration = DualColorCalibration(
            21, intArrayOf(86_000, 3_000, -2_000, -3_000, 95_000, 4_000, 2_000, 2_000, 92_000)
        )
    ): ByteArray {
        fun rational(tag: Int, type: Int, values: IntArray, denominator: Int) =
            DngField(tag, type, values.size, ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
                .apply { values.forEach { putInt(it).putInt(denominator) } }.array())

        fun matrix(tag: Int, values: IntArray) = rational(tag, 10, values, 100_000)
        val (first, second) = if (reverseSlots) coolColor to warmColor else warmColor to coolColor
        val entries = mutableListOf(
            matrix(50_721, first.matrix),
            matrix(50_722, second.matrix),
            rational(white.tag, 5, white.components, 1_000_000),
            DngField(50_778, 3, 1, byteArrayOf(first.illuminant.toByte(), 0)),
            DngField(50_779, 3, 1, byteArrayOf(second.illuminant.toByte(), 0))
        )
        if (pairedProfile) {
            val warmCamera = intArrayOf(105_000, 2_000, 0, -1_000, 100_000, 0, 0, 1_000, 95_000)
            val coolCamera = intArrayOf(98_000, 0, 2_000, 1_500, 100_000, 0, 0, -2_000, 104_000)
            val warmForward = intArrayOf(65_000, 18_000, 13_430, 15_000, 70_000, 15_000, 8_000, 13_000, 61_510)
            val coolForward = intArrayOf(45_000, 24_000, 27_430, 24_000, 60_000, 16_000, 10_000, 21_000, 51_510)
            val signature = "gz.dual.cal\u0000".toByteArray(Charsets.US_ASCII)
            entries += listOf(
                matrix(50_723, if (reverseSlots) coolCamera else warmCamera),
                matrix(50_724, if (reverseSlots) warmCamera else coolCamera),
                rational(50_727, 5, intArrayOf(110, 95, 105), 100),
                DngField(50_931, 2, signature.size, signature),
                DngField(50_932, 2, signature.size, signature),
                matrix(50_964, if (reverseSlots) coolForward else warmForward)
            )
            if (!omitSecondForwardMatrix) entries += matrix(50_965, if (reverseSlots) warmForward else coolForward)
        }

        // Keep the independently encoded Bayer strip and all geometry fields at
        // their original offsets. Only the appended IFD and calibration tags change.
        val original = RegularDngTestBytes.supported()
        val input = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val originalIfd = input.getInt(4)
        val fields = mutableMapOf<Int, ByteArray>()
        val replacedTags = entries.mapTo(mutableSetOf(50_728, 50_729)) { it.tag }
        repeat(input.getShort(originalIfd).toInt()) { index ->
            val offset = originalIfd + 2 + index * 12
            val tag = input.getShort(offset).toInt() and 65_535
            if (tag !in replacedTags) fields[tag] = original.copyOfRange(offset, offset + 12)
        }
        val newIfd = original.size
        val entryCount = fields.size + entries.size
        var payload = newIfd + 2 + entryCount * 12 + 4
        val result = original.copyOf(payload + entries.sumOf { if (it.bytes.size > 4) it.bytes.size else 0 })
        for (entry in entries) {
            val encoded = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            encoded.putShort(entry.tag.toShort()).putShort(entry.type.toShort()).putInt(entry.count)
            if (entry.bytes.size <= 4) encoded.put(entry.bytes) else {
                encoded.putInt(payload)
                entry.bytes.copyInto(result, payload)
                payload += entry.bytes.size
            }
            fields[entry.tag] = encoded.array()
        }
        check(payload == result.size)
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, newIfd).position(newIfd)
            putShort(entryCount.toShort())
            fields.toSortedMap().values.forEach { put(it) }
            putInt(0)
        }
        return result
    }

    private fun verifyCalibratedDngRoute(
        sourceBytes: ByteArray,
        identity: RegularPrecisionSource.Identity,
        minusOneEv: IntArray = RegularDngTestBytes.standardMinusOneEv,
        malformedReplacement: ByteArray? = null,
        channelTolerance: Int = 0,
        reexportNamed: Boolean = false,
        oddRowMinusOneEv: IntArray? = null,
        oddColumnMinusOneEv: IntArray? = null,
        requiredOpcodeReplacement: ByteArray? = null,
        expectedAtMinusOneEv: ((Int, Int) -> IntArray)? = null
    ) {
        val dimensions = "${identity.width} × ${identity.height}"
        assertEquals(identity.byteLength, sourceBytes.size.toLong())
        assertEquals(identity.sha256, MessageDigest.getInstance("SHA-256").digest(sourceBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.sensor("source", sourceBytes)
            val ordinaryBytes = RegularDngTestBytes.regularPng()
            val ordinary = fixture.png("ordinary", ordinaryBytes)
            val sentinel = RegularDngTestBytes.destinationSentinel
            val output = fixture.png("output", sentinel)
            val initial = EditDocument()
            val reduced = EditDocument(grade = Grade(exposure = -1f))

            fixture.withEditor(compose) { editor ->
                editor.openDng(source)
                editor.exposureValue("+0.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                assertEquals(initial, opened.document)
                assertTrue(opened.history.undo.isEmpty())

                editor.setExposure(-1f, "-1.00")
                editor.undo()
                editor.exposureValue("+0.00")
                editor.redo()
                editor.exposureValue("-1.00")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == reduced }
                assertEquals(listOf(initial), edited.history.undo)
                assertTrue(edited.history.redo.isEmpty())
                assertEquals(identity, edited.precision)

                editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved $dimensions · 16-bit PNG", substring = true)
                val nativePng = fixture.read(output)
                RegularDngTestBytes.assertNativePngAtMinusOneEv(nativePng, minusOneEv, channelTolerance, oddRowMinusOneEv,
                    identity.width, identity.height, oddColumnMinusOneEv, expectedAtMinusOneEv)
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(sourceBytes, fixture.read(source))

                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(source, saved.content.image)
                assertEquals(reduced, saved.content.document)
                val manifest = requireNotNull(saved.content.linkedWork)
                val savedState = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> requireNotNull(result.value.regular)
                        is NativeWorkResult.Failed -> error("Named DNG manifest could not be loaded: " + result.reason)
                    }
                }
                assertEquals(RegularPrecisionFormat.DNG, savedState.precisionFormat)
                assertEquals(identity, savedState.precision)
                assertEquals(saved.project, savedState.savedRef)
                assertEquals(reduced, savedState.clean)
                assertEquals(listOf(initial), savedState.history.undo)
                val savedWorking = editor.awaitRegular { it.savedRef == saved.project && it.clean == reduced }

                if (malformedReplacement != null) {
                    val bad = fixture.sensor("malformed", malformedReplacement)
                    editor.openDng(bad)
                    editor.waitText("This DNG is unsupported or unreadable. Your current work is unchanged.")
                    assertEquals(savedWorking, editor.awaitRegular { it.ownerId == savedWorking.ownerId })
                    assertArrayEquals(malformedReplacement, fixture.read(bad))
                    assertArrayEquals(sourceBytes, fixture.read(source))
                    assertArrayEquals(nativePng, fixture.read(output))
                }

                if (requiredOpcodeReplacement != null) {
                    val required = fixture.sensor("required-opcode", requiredOpcodeReplacement)
                    val brightened = EditDocument(grade = Grade(exposure = 1f))
                    editor.setExposure(1f, "+1.00")
                    editor.undo()
                    editor.exposureValue("-1.00")
                    val before = editor.awaitRegular {
                        it.ownerId == savedWorking.ownerId && it.savedRef == saved.project &&
                            it.uri == source && it.precision == identity && it.document == reduced && it.clean == reduced &&
                            it.viewport == savedWorking.viewport && it.history.undo == listOf(initial) &&
                            it.history.redo == listOf(brightened)
                    }
                    editor.openDng(required)
                    editor.waitText(REQUIRED_OPCODE_REFUSAL)
                    compose.onNodeWithText(REQUIRED_OPCODE_REFUSAL, substring = false).assertIsDisplayed()
                    editor.exposureValue("-1.00")
                    assertEquals("Required opcode refusal preserves the full working state", before,
                        editor.awaitRegular { it.ownerId == before.ownerId })
                    assertEquals(saved, ProjectStore.loadNamed(fixture.storage, PROJECT))
                    assertArrayEquals(requiredOpcodeReplacement, fixture.read(required))
                    assertArrayEquals(sourceBytes, fixture.read(source))
                    assertArrayEquals(nativePng, fixture.read(output))
                }

                editor.openOrdinary(ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                val other = editor.awaitRegular { it.uri == ordinary }
                assertNull(other.precision)
                assertEquals(initial, other.document)
                editor.openProject(PROJECT)
                editor.exposureValue("-1.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val reopened = editor.awaitRegular {
                    it.savedRef == saved.project && it.uri == source && it.precision == identity
                }
                assertEquals(RegularPrecisionFormat.DNG, reopened.precisionFormat)
                assertNotEquals(savedWorking.ownerId, reopened.ownerId)
                assertNotEquals(other.ownerId, reopened.ownerId)
                assertEquals(reduced, reopened.document)
                assertEquals(reduced, reopened.clean)
                assertEquals(listOf(initial), reopened.history.undo)
                assertTrue(reopened.history.redo.isEmpty())
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(ordinaryBytes, fixture.read(ordinary))
                assertArrayEquals(nativePng, fixture.read(output))
                if (reexportNamed) {
                    val reopenedOutput = fixture.png("reopened-output", sentinel)
                    editor.sendExport(reopenedOutput) { assertArrayEquals(sentinel, fixture.read(reopenedOutput)) }
                    editor.waitText("Saved $dimensions · 16-bit PNG", substring = true)
                    compose.waitUntil(15_000) {
                        fixture.read(reopenedOutput).contentEquals(nativePng) &&
                            PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO) == null
                    }
                    assertArrayEquals(nativePng, fixture.read(reopenedOutput))
                    assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                }
                val expectedDngPicks = 1 + listOfNotNull(malformedReplacement, requiredOpcodeReplacement).size
                editor.assertLaunchCounts(dng = expectedDngPicks, ordinary = 1, destination = if (reexportNamed) 2 else 1)
            }
        }
    }

    private companion object {
        const val PROJECT = "Named calibrated DNG fixture"
        const val REQUIRED_OPCODE_REFUSAL = "This DNG requires a RAW correction that Regular Develop does not support. " +
            "Your current work is unchanged. " +
            "Choose another DNG, or use View DNG embedded preview if the file contains a JPEG."
        const val DUAL_PROFILE_SHA256 = "f0ef7dbb04d804355f05facf463507eda357c6a14bf09382492e9a250284be94"
        const val D50_PROFILE_SHA256 = "7771c99464bba7bd2ce0606b521784f2fc77e8caf12f840297fac4cd8f0bc128"
    }
}
