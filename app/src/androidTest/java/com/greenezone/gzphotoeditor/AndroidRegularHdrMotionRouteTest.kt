package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrMotionRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualBracketMotionChoiceChangesNativePixelsAndSurvivesNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val created = linkedSetOf<Uri>()
        try {
            RegularDngWorkspace(context).use { baseline ->
                RegularDngWorkspace(context).use { protected ->
                    val referenceBytes = bracket(false)
                    val shortBytes = bracket(true)
                    val reference = baseline.pngInDownloads("motion-reference", referenceBytes)
                    val short = baseline.pngInDownloads("motion-short", shortBytes)
                    val selection = listOf(reference, short)
                    var first: RegularHdrSource? = null
                    baseline.withEditor(compose) { editor ->
                        enterBracket(editor, selection)
                        compose.onNodeWithText("Balanced").performScrollTo().assertIsDisplayed().assertIsSelected()
                        submit()
                        val balanced = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                        created += balanced.uri
                        val bytes = baseline.read(balanced.uri)
                        assertEquals(1, ByteBuffer.wrap(bytes).getShort(4).toInt())
                        val actual = RegularHdrSource.open(bytes.inputStream(), balanced.precision)
                        assertEquals(RegularHdrMerge.MotionProtection.BALANCED, actual.recipe.motionProtection)
                        assertEquals(0, actual.count(RegularHdrMerge.Decision.MOTION_REFERENCE))
                        assertSamples(actual, .42f)
                        first = actual
                    }

                    val balanced = requireNotNull(first)
                    var retained: Uri? = null
                    protected.withEditor(compose) { editor ->
                        enterBracket(editor, selection)
                        compose.onNodeWithText("Strong").performScrollTo().assertIsDisplayed().assertIsEnabled()
                            .performTouchInput { click(center) }
                        compose.onNodeWithText("Strong").assertIsSelected()
                        submit()
                        val adopted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                        created += adopted.uri
                        val bytes = protected.read(adopted.uri)
                        assertEquals(2, ByteBuffer.wrap(bytes).getShort(4).toInt())
                        assertEquals(1, bytes[6].toInt())
                        val actual = RegularHdrSource.open(bytes.inputStream(), adopted.precision)
                        assertTrue(actual.count(RegularHdrMerge.Decision.MOTION_REFERENCE) >= 20)
                        assertEquals(RegularHdrMerge.MotionProtection.STRONG, actual.recipe.motionProtection)
                        assertEquals(balanced.recipe.inputs, actual.recipe.inputs)
                        assertEquals(balanced.recipe.crop, actual.recipe.crop)
                        assertEquals(balanced.recipe.referenceSha256, actual.recipe.referenceSha256)
                        assertEquals(sha(referenceBytes), actual.recipe.referenceSha256)
                        assertEquals(listOf(sha(shortBytes), sha(referenceBytes)), actual.recipe.inputs.map { it.identity.sha256 })
                        assertNotEquals(balanced.identity, actual.identity)
                        assertSamples(actual, .40f)
                        editor.saveProject(PROJECT)
                        editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef != null }
                        retained = adopted.uri
                    }

                    protected.withEditor(compose) { editor ->
                        val cold = editor.awaitRegular { it.uri == retained && it.savedRef != null }
                        editor.openProject(PROJECT)
                        val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == retained &&
                            it.precision == cold.precision && it.savedRef == cold.savedRef }
                        val actual = RegularHdrSource.open(protected.read(reopened.uri).inputStream(), reopened.precision)
                        assertEquals(RegularHdrMerge.MotionProtection.STRONG, actual.recipe.motionProtection)
                        assertSamples(actual, .40f)
                        enterBracket(editor, selection)
                        val ime = WindowInsetsCompat.Type.ime()
                        val decor = compose.runOnIdle {
                            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().single()
                            val window = activity.window
                            window.decorView.also { WindowCompat.getInsetsController(window, it).hide(ime) }
                        }
                        val cancel = compose.onNodeWithTag("regular-hdr-merge-cancel")
                        var keyboardVisible: Boolean? = null
                        var cancelDisplayed = false
                        try {
                            compose.waitUntil(5_000) {
                                keyboardVisible = compose.runOnUiThread {
                                    ViewCompat.getRootWindowInsets(decor)?.isVisible(ime)
                                }
                                cancelDisplayed = cancel.isDisplayed()
                                keyboardVisible == false && cancelDisplayed
                            }
                        } catch (timeout: ComposeTimeoutException) {
                            throw AssertionError(
                                "HDR Cancel was not ready after dismissing the exposure keyboard. " +
                                    "Keyboard visible: $keyboardVisible. Cancel displayed: $cancelDisplayed.",
                                timeout
                            )
                        }
                        cancel.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        val afterCancel = editor.awaitRegular { it.ownerId == reopened.ownerId && it.uri == reopened.uri }
                        assertEquals(reopened, afterCancel)
                    }
                    assertArrayEquals(referenceBytes, baseline.read(reference))
                    assertArrayEquals(shortBytes, baseline.read(short))
                }
            }
        } finally {
            val directory = File(context.applicationContext.filesDir, "regular-hdr-v1")
            for (uri in created) uri.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzhdr")) }
                ?.let { File(directory, it).delete() }
        }
    }

    @Test fun namedHdrMotionPreviewKeepsTheOriginalAndOpensVerifiedRevisedPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.applicationContext.filesDir, "regular-hdr-v1")
        val originalName = "Motion source"
        val copyName = "Motion revised copy"
        val exposureCopyName = "Bracket exposure revised copy"
        val alignmentCopyName = "Bracket alignment copy"
        val workspace = RegularDngWorkspace(context)
        val created = linkedSetOf<File>()
        fun stages() = directory.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".gzhdr") }.toSet()
        fun touch(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }

        workspace.useOwnedHdrSources(context) { bracketDirectory ->
            fun bracketUri(name: String, bytes: ByteArray): Uri {
                val file = File(bracketDirectory, "$name.png").apply { writeBytes(bytes) }
                return FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
            }

            val referenceBytes = bracket(false)
            val shortBytes = bracket(true, shortMotion = .54f)
            val reference = bracketUri("reference", referenceBytes)
            val short = bracketUri("short", shortBytes)
            val initialFiles = stages()
            var original: NativeRegularState? = null

            fun previewRevision(kept: Set<File>): File {
                touch("regular-hdr-motion-preview-action")
                val previewNodes = compose.onAllNodesWithTag("regular-hdr-motion-preview")
                val statusNodes = compose.onAllNodesWithTag("regular-hdr-motion-status")
                try {
                    compose.waitUntil(15_000) {
                        previewNodes.fetchSemanticsNodes().isNotEmpty() || statusNodes.fetchSemanticsNodes().isNotEmpty()
                    }
                } catch (timeout: ComposeTimeoutException) {
                    throw AssertionError("The HDR motion preview did not load within 15 seconds.", timeout)
                }
                val status = statusNodes.fetchSemanticsNodes()
                assertTrue(status.joinToString { it.config[SemanticsProperties.Text].joinToString { text -> text.text } },
                    status.isEmpty())
                compose.onNodeWithTag("regular-hdr-motion-preview").performScrollTo().assertIsDisplayed()
                return (stages() - kept).single().also { created += it }
            }

            fun renderOff(kept: Set<File>): File {
                touch("regular-hdr-motion-open")
                compose.onNodeWithText("Strong", substring = false).assertIsSelected()
                compose.onNodeWithText("Off", substring = false).assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithText("Off", substring = false).assertIsSelected()
                return previewRevision(kept)
            }

            try {
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    enterBracket(editor, listOf(reference, short))
                    compose.onNodeWithText("Strong", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    submit()
                    val merged = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    created += (stages() - initialFiles).single()
                    assertSamples(RegularHdrSource.open(workspace.read(merged.uri).inputStream(), merged.precision), .40f)
                    editor.saveProject(originalName)
                    original = editor.awaitRegular { it.ownerId == merged.ownerId && it.savedRef != null }
                }, afterRecreate = { editor ->
                    val saved = requireNotNull(original)
                    editor.awaitRegular { it.ownerId == saved.ownerId && it.uri == saved.uri }
                    editor.openProject(originalName)
                    val prior = editor.awaitRegular {
                        it.ownerId != saved.ownerId && it.uri == saved.uri && it.savedRef == saved.savedRef
                    }
                    val priorRoot = runBlocking {
                        val catalog = (workspace.store.recover() as NativeWorkResult.Ok).value
                        val active = requireNotNull(catalog.active).ref
                        (workspace.store.load(active) as NativeWorkResult.Ok).value
                    }
                    assertEquals(prior, priorRoot.state.regular)
                    val oldRecord = requireNotNull(ProjectStore.loadNamed(workspace.storage, originalName))
                    val oldBytes = workspace.read(prior.uri)
                    val kept = stages()

                    val canceled = renderOff(kept)
                    canceled.inputStream().use { assertSamples(RegularHdrSource.open(it), .47f) }
                    assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })
                    touch("regular-hdr-motion-cancel")
                    compose.waitUntil(15_000) { stages() == kept }
                    assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })

                    renderOff(kept)
                    val resolver = context.contentResolver
                    try {
                        requireNotNull(resolver.openOutputStream(short, "wt")).use { it.write(byteArrayOf(7, 17, 27)) }
                        touch("regular-hdr-motion-adopt")
                        editor.waitText("A retained HDR bracket changed or became unavailable. Your HDR merge is unchanged.")
                        compose.onNodeWithText("OK", substring = false).performClick()
                        compose.waitUntil(15_000) { stages() == kept }
                        assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })
                        assertTrue((runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value.drafts.isEmpty())
                    } finally {
                        requireNotNull(resolver.openOutputStream(short, "wt")).use { it.write(shortBytes) }
                    }

                    val revisedBytes = renderOff(kept).readBytes()
                    touch("regular-hdr-motion-adopt")
                    editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                    val revised = editor.awaitRegular { it.ownerId != prior.ownerId && it.uri != prior.uri }
                    assertEquals(prior.document, revised.document)
                    assertEquals(null, revised.savedRef)
                    assertEquals(sha(revisedBytes), revised.precision?.sha256)
                    assertArrayEquals(revisedBytes, workspace.read(revised.uri))
                    assertArrayEquals(oldBytes, workspace.read(prior.uri))
                    val oldSource = RegularHdrSource.open(oldBytes.inputStream(), prior.precision)
                    val newSource = RegularHdrSource.open(revisedBytes.inputStream(), revised.precision)
                    assertEquals(oldSource.recipe.inputs, newSource.recipe.inputs)
                    assertEquals(oldSource.recipe.crop, newSource.recipe.crop)
                    assertEquals(oldSource.recipe.referenceSha256, newSource.recipe.referenceSha256)
                    assertEquals(RegularHdrMerge.MotionProtection.STRONG, oldSource.recipe.motionProtection)
                    assertEquals(RegularHdrMerge.MotionProtection.OFF, newSource.recipe.motionProtection)
                    assertEquals(0, newSource.count(RegularHdrMerge.Decision.MOTION_REFERENCE))
                    assertEquals(0, newSource.count(RegularHdrMerge.Decision.MOTION_ALTERNATE))
                    assertSamples(newSource, .47f)
                    val catalog = (runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value
                    val parked = catalog.drafts.single().ref
                    assertEquals(priorRoot.ref.id, parked.id)
                    assertTrue(parked.revision > priorRoot.ref.revision)
                    val parkedState = (runBlocking { workspace.store.load(parked) } as NativeWorkResult.Ok).value.state
                    assertEquals(priorRoot.state, parkedState)
                    assertEquals(oldRecord.project, ProjectStore.loadNamed(workspace.storage, originalName)?.project)

                    editor.saveProject(copyName)
                    val named = editor.awaitRegular { it.ownerId == revised.ownerId && it.savedRef != null }
                    editor.openProject(copyName)
                    val reopened = editor.awaitRegular {
                        it.ownerId != named.ownerId && it.uri == named.uri && it.savedRef == named.savedRef
                    }
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))
                    assertSamples(RegularHdrSource.open(revisedBytes.inputStream(), reopened.precision), .47f)

                    val beforeExposure = stages()
                    val shortIndex = newSource.recipe.inputs.indexOfFirst { it.uri == short.toString() }
                    assertTrue(shortIndex in newSource.recipe.inputs.indices)
                    assertEquals(-1.0, newSource.recipe.inputs[shortIndex].stops, 0.0)
                    compose.waitUntil(15_000) { compose.onNodeWithTag("regular-hdr-motion-open").isDisplayed() }
                    touch("regular-hdr-motion-open")
                    touch("regular-hdr-bracket-exposures")
                    val exposure = compose.onNodeWithTag("regular-hdr-bracket-exposure-$shortIndex")
                    exposure.performScrollTo().assertIsDisplayed().performTextReplacement("0")
                    compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                    assertEquals(beforeExposure, stages())
                    exposure.performTextReplacement("1")
                    lateinit var departedExposureEdit: (AnnotatedString) -> Boolean
                    exposure.performSemanticsAction(SemanticsActions.SetText) { departedExposureEdit = it }
                    exposure.performImeAction()
                    val exposureStage = previewRevision(beforeExposure)
                    val exposureBytes = exposureStage.readBytes()
                    assertBracketExposurePixels(exposureBytes)
                    compose.runOnIdle { departedExposureEdit(AnnotatedString("2")) }
                    compose.onNodeWithTag("regular-hdr-motion-adopt").assertIsEnabled()
                    assertArrayEquals(exposureBytes, exposureStage.readBytes())
                    assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })

                    touch("regular-hdr-motion-adopt")
                    editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                    val corrected = editor.awaitRegular { it.ownerId != reopened.ownerId && it.uri != reopened.uri }
                    assertEquals(reopened.document, corrected.document)
                    assertEquals(null, corrected.savedRef)
                    assertEquals(sha(exposureBytes), corrected.precision?.sha256)
                    val correctedSource = RegularHdrSource.open(exposureBytes.inputStream(), corrected.precision)
                    assertEquals(newSource.recipe.referenceSha256, correctedSource.recipe.referenceSha256)
                    assertEquals(newSource.recipe.crop, correctedSource.recipe.crop)
                    assertEquals(RegularHdrMerge.MotionProtection.OFF, correctedSource.recipe.motionProtection)
                    val referenceInput = newSource.recipe.inputs.single { it.uri == reference.toString() }
                    val shortInput = newSource.recipe.inputs[shortIndex]
                    assertEquals(listOf(referenceInput, shortInput.copy(stops = 1.0)), correctedSource.recipe.inputs)
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))
                    assertEquals(named.savedRef, ProjectStore.loadNamed(workspace.storage, copyName)?.project)
                    assertArrayEquals(exposureBytes, workspace.read(corrected.uri))
                    assertArrayEquals(oldBytes, workspace.read(prior.uri))

                    editor.saveProject(exposureCopyName)
                    val savedExposure = editor.awaitRegular { it.ownerId == corrected.ownerId && it.savedRef != null }
                    val savedExposureRef = requireNotNull(savedExposure.savedRef)
                    assertEquals("Bracket exposure revised cop", savedExposureRef.name)
                    editor.openProject(savedExposureRef.name)
                    val reopenedExposure = editor.awaitRegular {
                        it.ownerId != savedExposure.ownerId && it.uri == savedExposure.uri && it.savedRef == savedExposureRef
                    }
                    val reopenedBytes = workspace.read(reopenedExposure.uri)
                    assertArrayEquals(exposureBytes, reopenedBytes)
                    assertBracketExposurePixels(reopenedBytes)

                    val beforeAlignment = stages()
                    val referenceIndex = correctedSource.recipe.inputs.indexOf(referenceInput)
                    val alignedShortIndex = correctedSource.recipe.inputs.indexOfFirst { it.uri == short.toString() }
                    val retainedShort = correctedSource.recipe.inputs[alignedShortIndex]
                    assertEquals(short.toString(), retainedShort.uri)
                    assertEquals(RegularHdrAlignment.Offset(3, -2), retainedShort.offset)
                    compose.waitUntil(15_000) { compose.onNodeWithTag("regular-hdr-motion-open").isDisplayed() }
                    touch("regular-hdr-motion-open")
                    touch("regular-hdr-bracket-exposures")
                    compose.onNodeWithTag("regular-hdr-bracket-offset-x-$referenceIndex").assertDoesNotExist()
                    compose.onNodeWithTag("regular-hdr-bracket-offset-y-$referenceIndex").assertDoesNotExist()
                    val xOffset = compose.onNodeWithTag("regular-hdr-bracket-offset-x-$alignedShortIndex")
                    val yOffset = compose.onNodeWithTag("regular-hdr-bracket-offset-y-$alignedShortIndex")
                    xOffset.performScrollTo().assertIsDisplayed().performTextReplacement("4")
                    compose.onNodeWithTag("regular-hdr-bracket-crop-uncovered").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                    assertEquals(beforeAlignment, stages())
                    xOffset.performScrollTo().assertIsDisplayed().performTextReplacement("2")
                    yOffset.performScrollTo().assertIsDisplayed().performTextReplacement("-1")
                    yOffset.performImeAction()
                    val alignmentStage = previewRevision(beforeAlignment)
                    val alignedBytes = alignmentStage.readBytes()
                    assertBracketAlignmentPixels(alignedBytes)

                    // A contained crop is valid only on the new wire and must never extend past its source.
                    val legacy = alignedBytes.copyOfRange(0, 6) + alignedBytes.copyOfRange(7, alignedBytes.size)
                    ByteBuffer.wrap(legacy).putShort(4, 3)
                    assertThrows(IllegalArgumentException::class.java) {
                        RegularHdrSource.open(legacy.inputStream())
                    }
                    val outside = alignedBytes.copyOf()
                    ByteBuffer.wrap(outside).putInt(7, Int.MAX_VALUE)
                    assertThrows(IllegalArgumentException::class.java) {
                        RegularHdrSource.open(outside.inputStream())
                    }

                    touch("regular-hdr-motion-adopt")
                    editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                    val aligned = editor.awaitRegular { it.ownerId != reopenedExposure.ownerId && it.uri != reopenedExposure.uri }
                    val alignedSource = RegularHdrSource.open(alignedBytes.inputStream(), aligned.precision)
                    assertEquals(reopenedExposure.document, aligned.document)
                    assertEquals(null, aligned.savedRef)
                    assertEquals(correctedSource.recipe.crop, alignedSource.recipe.crop)
                    assertEquals(correctedSource.recipe.referenceSha256, alignedSource.recipe.referenceSha256)
                    assertEquals(correctedSource.recipe.motionProtection, alignedSource.recipe.motionProtection)
                    assertEquals(listOf(referenceInput, retainedShort.copy(offset = RegularHdrAlignment.Offset(2, -1))),
                        alignedSource.recipe.inputs)
                    assertEquals(sha(alignedBytes), aligned.precision?.sha256)
                    assertArrayEquals(alignedBytes, workspace.read(aligned.uri))
                    val repacked = ByteArrayOutputStream()
                    alignedSource.writeWithOriginalLocations(repacked, alignedSource.recipe.inputs.map { it.uri })
                    assertArrayEquals(alignedBytes, repacked.toByteArray())
                    assertArrayEquals(exposureBytes, workspace.read(reopenedExposure.uri))
                    assertEquals(savedExposureRef, ProjectStore.loadNamed(workspace.storage, savedExposureRef.name)?.project)

                    editor.saveProject(alignmentCopyName)
                    val savedAlignment = editor.awaitRegular { it.ownerId == aligned.ownerId && it.savedRef != null }
                    val savedAlignmentRef = requireNotNull(savedAlignment.savedRef)
                    assertEquals(alignmentCopyName, savedAlignmentRef.name)
                    editor.openProject(savedAlignmentRef.name)
                    val reopenedAlignment = editor.awaitRegular {
                        it.ownerId != savedAlignment.ownerId && it.uri == savedAlignment.uri && it.savedRef == savedAlignmentRef
                    }
                    val reopenedAlignmentBytes = workspace.read(reopenedAlignment.uri)
                    assertArrayEquals(alignedBytes, reopenedAlignmentBytes)
                    assertBracketAlignmentPixels(reopenedAlignmentBytes)
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                })
            } finally {
                created.forEach { it.delete() }
            }
        }
    }

    @Test fun savedHdrChangesMotionFallbackWithoutMovingItsAlignedBrackets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.applicationContext.filesDir, "regular-hdr-v1")
        val workspace = RegularDngWorkspace(context)
        val originalName = "HDR fallback original"
        val copyName = "HDR fallback revised"
        val created = linkedSetOf<File>()
        fun stages() = directory.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".gzhdr") }.toSet()
        fun touch(tag: String) = compose.onNodeWithTag(tag).let { node ->
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        workspace.useOwnedHdrSources(context) { bracketDirectory ->
            fun bracketUri(name: String, bytes: ByteArray): Uri {
                val file = File(bracketDirectory, "$name.png").apply { writeBytes(bytes) }
                return FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
            }
            val referenceBytes = bracket(false)
            val donorBytes = bracket(true, shortMotion = .54f)
            val reference = bracketUri("fallback-reference", referenceBytes)
            val donor = bracketUri("fallback-donor", donorBytes)
            val referenceSha = sha(referenceBytes)
            val donorSha = sha(donorBytes)
            val initialFiles = stages()
            lateinit var savedOriginal: NativeRegularState
            lateinit var savedCopy: NativeRegularState
            lateinit var oldBytes: ByteArray
            lateinit var revisedBytes: ByteArray
            lateinit var original: RegularHdrSource

            fun assertFallback(source: RegularHdrSource, expectedFallback: String, bytes: ByteArray, motion: Float) {
                assertEquals(original.recipe.crop, source.recipe.crop)
                assertEquals(original.recipe.inputs, source.recipe.inputs)
                assertEquals(referenceSha, source.recipe.referenceSha256)
                assertEquals(expectedFallback, source.recipe.motionReferenceSha256)
                assertEquals(original.recipe.motionProtection, source.recipe.motionProtection)
                assertEquals(original.recipe.motionRegion, source.recipe.motionRegion)
                assertEquals(original.recipe.secondaryMotionRegion, source.recipe.secondaryMotionRegion)
                val wire = ByteBuffer.wrap(bytes)
                assertHdrPixel(wire, 61, 62, 31, 26, motion)
                assertHdrPixel(wire, 61, 62, 13, 17, .30f)
            }
            fun preview(kept: Set<File>): File {
                touch("regular-hdr-motion-preview-action")
                val previewNodes = compose.onAllNodesWithTag("regular-hdr-motion-preview")
                val statusNodes = compose.onAllNodesWithTag("regular-hdr-motion-status")
                compose.waitUntil(15_000) {
                    previewNodes.fetchSemanticsNodes().isNotEmpty() || statusNodes.fetchSemanticsNodes().isNotEmpty()
                }
                val status = statusNodes.fetchSemanticsNodes()
                assertTrue(status.joinToString { it.config[SemanticsProperties.Text].joinToString { text -> text.text } },
                    status.isEmpty())
                compose.onNodeWithTag("regular-hdr-motion-preview").performScrollTo().assertIsDisplayed()
                return (stages() - kept).single().also { created += it }
            }
            fun chooseFallback(index: Int) {
                val tag = "regular-hdr-motion-reference-$index"
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
                    touch("regular-hdr-bracket-exposures")
                }
                touch(tag).assertIsSelected()
            }
            suspend fun readCatalog() = (workspace.store.recover() as NativeWorkResult.Ok).value

            try {
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    enterBracket(editor, listOf(reference, donor))
                    compose.onNodeWithText("Strong", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    submit()
                    val merged = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    created += (stages() - initialFiles).single()
                    editor.saveProject(originalName)
                    val initialNamed = editor.awaitRegular { it.ownerId == merged.ownerId && it.savedRef?.name == originalName }
                    editor.openProject(originalName)
                    savedOriginal = editor.awaitRegular {
                        it.ownerId != initialNamed.ownerId && it.uri == initialNamed.uri && it.savedRef == initialNamed.savedRef
                    }
                    oldBytes = workspace.read(savedOriginal.uri)
                    original = RegularHdrSource.open(oldBytes.inputStream(), savedOriginal.precision)
                    assertEquals(2, ByteBuffer.wrap(oldBytes).getShort(4).toInt())
                    assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), original.recipe.crop)
                    assertFallback(original, referenceSha, oldBytes, .40f)
                    val anchor = original.recipe.inputs.indexOfFirst { it.identity.sha256 == referenceSha }
                    val nonzeroDonor = original.recipe.inputs.indexOfFirst { it.identity.sha256 == donorSha }
                    assertTrue(anchor >= 0 && nonzeroDonor >= 0 && anchor != nonzeroDonor)
                    assertEquals(RegularHdrAlignment.Offset(0, 0), original.recipe.inputs[anchor].offset)
                    assertEquals(RegularHdrAlignment.Offset(3, -2), original.recipe.inputs[nonzeroDonor].offset)
                    val oldRecord = requireNotNull(ProjectStore.loadNamed(workspace.storage, originalName))
                    val priorRoot = runBlocking {
                        val active = requireNotNull(readCatalog().active).ref
                        (workspace.store.load(active) as NativeWorkResult.Ok).value
                    }
                    assertEquals(savedOriginal, priorRoot.state.regular)
                    val kept = stages()

                    touch("regular-hdr-motion-open")
                    compose.onNodeWithText("Strong", substring = false).assertIsSelected()
                    chooseFallback(nonzeroDonor)
                    val retiredBytes = preview(kept).readBytes()
                    assertFallback(RegularHdrSource.open(retiredBytes.inputStream()), donorSha, retiredBytes, .54f)
                    val retiredOpen = requireNotNull(compose.onNodeWithTag("regular-hdr-motion-adopt")
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    chooseFallback(anchor)
                    compose.onNodeWithTag("regular-hdr-motion-adopt").assertDoesNotExist()
                    compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                    compose.waitUntil(15_000) { stages() == kept }
                    compose.runOnIdle { retiredOpen() }
                    assertEquals(savedOriginal, editor.awaitRegular { it.ownerId == savedOriginal.ownerId })
                    assertEquals(kept, stages())

                    chooseFallback(nonzeroDonor)
                    revisedBytes = preview(kept).readBytes()
                    assertEquals(8, ByteBuffer.wrap(revisedBytes).getShort(4).toInt())
                    touch("regular-hdr-motion-adopt")
                    editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                    val revised = editor.awaitRegular { it.ownerId != savedOriginal.ownerId && it.uri != savedOriginal.uri }
                    assertEquals(savedOriginal.document, revised.document)
                    assertEquals(null, revised.savedRef)
                    assertEquals(sha(revisedBytes), revised.precision?.sha256)
                    assertArrayEquals(revisedBytes, workspace.read(revised.uri))
                    val revisedSource = RegularHdrSource.open(revisedBytes.inputStream(), revised.precision)
                    assertFallback(revisedSource, donorSha, revisedBytes, .54f)
                    val rebound = ByteArrayOutputStream()
                    revisedSource.writeWithOriginalLocations(rebound, revisedSource.recipe.inputs.map { it.uri })
                    assertArrayEquals(revisedBytes, rebound.toByteArray())
                    val parked = runBlocking { readCatalog() }.drafts.single().ref
                    assertEquals(priorRoot.ref.id, parked.id)
                    assertTrue(parked.revision > priorRoot.ref.revision)
                    assertEquals(priorRoot.state,
                        (runBlocking { workspace.store.load(parked) } as NativeWorkResult.Ok).value.state)
                    assertEquals(oldRecord.project, ProjectStore.loadNamed(workspace.storage, originalName)?.project)
                    assertArrayEquals(oldBytes, workspace.read(savedOriginal.uri))
                    editor.saveProject(copyName)
                    savedCopy = editor.awaitRegular { it.ownerId == revised.ownerId && it.savedRef?.name == copyName }
                }, afterRecreate = { editor ->
                    editor.awaitRegular { it.ownerId == savedCopy.ownerId && it.uri == savedCopy.uri }
                    editor.openProject(copyName)
                    val reopened = editor.awaitRegular {
                        it.ownerId != savedCopy.ownerId && it.uri == savedCopy.uri && it.savedRef == savedCopy.savedRef
                    }
                    val reopenedBytes = workspace.read(reopened.uri)
                    assertArrayEquals(revisedBytes, reopenedBytes)
                    assertFallback(RegularHdrSource.open(reopenedBytes.inputStream(), reopened.precision), donorSha, reopenedBytes, .54f)
                    editor.openProject(originalName)
                    val reopenedOriginal = editor.awaitRegular {
                        it.ownerId != reopened.ownerId && it.uri == savedOriginal.uri && it.savedRef == savedOriginal.savedRef
                    }
                    val originalBytes = workspace.read(reopenedOriginal.uri)
                    assertArrayEquals(oldBytes, originalBytes)
                    assertFallback(RegularHdrSource.open(originalBytes.inputStream(), reopenedOriginal.precision),
                        referenceSha, originalBytes, .40f)
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(donorBytes, workspace.read(donor))
                })
            } finally {
                created.forEach { it.delete() }
            }
        }
    }

    @Test fun savedHdrAppliesOneLocalMotionPolicyAndKeepsEveryOutsidePixel() {
        verifySavedHdrLocalMotionAreas(useSecondArea = false)
    }

    @Test fun savedHdrAppliesTwoIndependentMotionAreasAndRefusesOverlap() {
        verifySavedHdrLocalMotionAreas(useSecondArea = true)
    }

    private fun verifySavedHdrLocalMotionAreas(useSecondArea: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.applicationContext.filesDir, "regular-hdr-v1")
        val workspace = RegularDngWorkspace(context)
        fun stages() = directory.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".gzhdr") }.toSet()
        val initialFiles = stages()
        fun touch(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        workspace.useOwnedHdrSources(context) { bracketDirectory ->
            fun bracketUri(name: String, bytes: ByteArray): Uri {
                val file = File(bracketDirectory, "$name.png").apply { writeBytes(bytes) }
                return FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
            }
            val referenceBytes = bracket(false)
            val shortBytes = bracket(true, shortMotion = .54f, secondaryMotion = if (useSecondArea) .335f else .30f)
            val reference = bracketUri("local-reference", referenceBytes)
            val short = bracketUri("local-short", shortBytes)
            try {
                workspace.withEditor(compose) { editor ->
                    enterBracket(editor, listOf(reference, short))
                    compose.onNodeWithText("Strong", substring = false).performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    submit()
                    val merged = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    editor.saveProject("HDR local motion original")
                    val saved = editor.awaitRegular { it.ownerId == merged.ownerId && it.savedRef?.name == "HDR local motion original" }
                    val originalBytes = workspace.read(saved.uri)
                    val original = RegularHdrSource.open(originalBytes.inputStream(), saved.precision)
                    assertEquals(null, original.recipe.motionRegion)
                    assertSamples(original, .40f)
                    val kept = stages()

                    val region = RegularHdrMerge.MotionRegion(31, 26, 33, 28, RegularHdrMerge.MotionProtection.OFF)
                    val second = if (useSecondArea) {
                        RegularHdrMerge.MotionRegion(12, 16, 15, 19, RegularHdrMerge.MotionProtection.BALANCED)
                    } else null
                    fun edge(prefix: String, index: Int, value: Int) {
                        compose.onNodeWithTag("$prefix-motion-edge-$index").performScrollTo()
                            .performTextReplacement(value.toString())
                    }
                    fun setEdges(prefix: String, area: RegularHdrMerge.MotionRegion) {
                        listOf(area.left, area.top, area.right, area.bottom).forEachIndexed { index, value ->
                            edge(prefix, index, value)
                        }
                    }
                    fun stageRegion() {
                        touch("regular-hdr-motion-open")
                        compose.onNodeWithTag("regular-hdr-motion-area").performScrollTo()
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        setEdges("regular-hdr", region.copy(right = original.identity.width + 1))
                        compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                        edge("regular-hdr", 2, region.right)
                        if (second != null) {
                            compose.onNodeWithTag("regular-hdr-add-second-motion-area").performScrollTo()
                                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                            setEdges("regular-hdr-second", region)
                            compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                            assertEquals(kept, stages())
                            setEdges("regular-hdr-second", second)
                            compose.onNodeWithTag("regular-hdr-second-local-policy-BALANCED").performScrollTo()
                                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        }
                        touch("regular-hdr-motion-preview-action")
                        val preview = compose.onAllNodesWithTag("regular-hdr-motion-preview")
                        compose.waitUntil(15_000) { preview.fetchSemanticsNodes().isNotEmpty() }
                        compose.onNodeWithTag("regular-hdr-motion-preview").performScrollTo().assertIsDisplayed()
                    }

                    stageRegion()
                    touch("regular-hdr-motion-cancel")
                    compose.waitUntil(15_000) { stages() == kept }
                    assertArrayEquals(originalBytes, workspace.read(saved.uri))
                    stageRegion()
                    val revisedBytes = (stages() - kept).single().readBytes()
                    val wire = ByteBuffer.wrap(revisedBytes)
                    assertEquals(if (second == null) 5 else 6, wire.getShort(4).toInt())
                    val revised = RegularHdrSource.open(revisedBytes.inputStream())
                    assertEquals(region, revised.recipe.motionRegion)
                    assertEquals(second, revised.recipe.secondaryMotionRegion)
                    assertEquals(original.recipe.motionProtection, revised.recipe.motionProtection)
                    assertEquals(original.recipe.crop, revised.recipe.crop)
                    assertEquals(original.recipe.inputs, revised.recipe.inputs)
                    val oldRow = FloatArray(original.identity.width * 3)
                    val newRow = FloatArray(oldRow.size)
                    val channelScale = floatArrayOf(1f, .85f, .70f)
                    for (y in 0 until original.identity.height) {
                        original.readLinearRow(y, oldRow)
                        revised.readLinearRow(y, newRow)
                        for (x in 0 until original.identity.width) {
                            for (channel in 0..2) {
                                val index = x * 3 + channel
                                when {
                                    y in region.top until region.bottom && x in region.left until region.right ->
                                        assertEquals(.47f * channelScale[channel], newRow[index], .00007f)
                                    second != null && y in second.top until second.bottom &&
                                        x in second.left until second.right ->
                                        assertEquals(.3175f * channelScale[channel], newRow[index], .00007f)
                                    else -> assertEquals(oldRow[index], newRow[index], 0f)
                                }
                            }
                        }
                    }
                    val copied = ByteArrayOutputStream()
                    revised.writeWithOriginalLocations(copied, revised.recipe.inputs.map { it.uri }) {}
                    assertArrayEquals(revisedBytes, copied.toByteArray())

                    touch("regular-hdr-motion-adopt")
                    editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                    val opened = editor.awaitRegular { it.ownerId != saved.ownerId && it.uri != saved.uri }
                    assertArrayEquals(revisedBytes, workspace.read(opened.uri))
                    assertArrayEquals(originalBytes, workspace.read(saved.uri))
                    editor.saveProject("HDR local motion copy")
                    val named = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef?.name == "HDR local motion copy" }
                    editor.openProject("HDR local motion copy")
                    val reopened = editor.awaitRegular { it.ownerId != named.ownerId && it.savedRef == named.savedRef }
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))
                    if (second != null) {
                        touch("regular-hdr-motion-open")
                        compose.onNodeWithTag("regular-hdr-local-policy-OFF").performScrollTo().assertIsSelected()
                        compose.onNodeWithTag("regular-hdr-second-local-policy-BALANCED").performScrollTo()
                            .assertIsSelected()
                        compose.onNodeWithTag("regular-hdr-motion-preview-action").assertIsNotEnabled()
                        val twoAreaFiles = stages()

                        fun previewRemoval(): ByteArray {
                            val removeFirst = compose.onNodeWithTag("regular-hdr-motion-area").performScrollTo()
                                .assertIsDisplayed().assertIsEnabled()
                            val heldRemoval = requireNotNull(
                                removeFirst.fetchSemanticsNode().config[SemanticsActions.OnClick].action
                            )
                            removeFirst.performTouchInput { click(center) }
                            compose.runOnIdle { heldRemoval() }
                            compose.onNodeWithTag("regular-hdr-local-policy-BALANCED").performScrollTo()
                                .assertIsSelected()
                            compose.onNodeWithTag("regular-hdr-second-local-policy-BALANCED").assertDoesNotExist()
                            compose.onNodeWithText("Adding a motion area again restores its last bounds and policy.", substring = false)
                                .performScrollTo().assertIsDisplayed()
                            compose.onNodeWithTag("regular-hdr-add-second-motion-area").performScrollTo()
                            touch("regular-hdr-add-second-motion-area")
                            compose.onNodeWithTag("regular-hdr-second-local-policy-OFF").performScrollTo()
                                .assertIsSelected()
                            listOf(region.left, region.top, region.right, region.bottom).forEachIndexed { index, value ->
                                val edge = compose.onNodeWithTag("regular-hdr-second-motion-edge-$index")
                                    .performScrollTo().fetchSemanticsNode()
                                assertEquals(value.toString(), edge.config[SemanticsProperties.EditableText].text)
                            }
                            compose.onNodeWithTag("regular-hdr-add-second-motion-area").performScrollTo()
                            touch("regular-hdr-add-second-motion-area")
                            compose.onNodeWithTag("regular-hdr-local-policy-BALANCED").performScrollTo()
                                .assertIsSelected()
                            touch("regular-hdr-motion-preview-action")
                            val preview = compose.onAllNodesWithTag("regular-hdr-motion-preview")
                            compose.waitUntil(15_000) { preview.fetchSemanticsNodes().isNotEmpty() }
                            compose.onNodeWithTag("regular-hdr-motion-preview").performScrollTo().assertIsDisplayed()
                            return (stages() - twoAreaFiles).single().readBytes()
                        }

                        val cancelled = previewRemoval()
                        touch("regular-hdr-motion-cancel")
                        compose.waitUntil(15_000) { stages() == twoAreaFiles }
                        assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                        assertArrayEquals(revisedBytes, workspace.read(reopened.uri))

                        touch("regular-hdr-motion-open")
                        val removed = previewRemoval()
                        assertArrayEquals(cancelled, removed)
                        assertEquals(5, ByteBuffer.wrap(removed).getShort(4).toInt())
                        val oneArea = RegularHdrSource.open(removed.inputStream())
                        assertEquals(revised.recipe.inputs, oneArea.recipe.inputs)
                        assertEquals(revised.recipe.crop, oneArea.recipe.crop)
                        assertEquals(revised.recipe.motionProtection, oneArea.recipe.motionProtection)
                        assertEquals(second, oneArea.recipe.motionRegion)
                        assertEquals(null, oneArea.recipe.secondaryMotionRegion)
                        val width = original.identity.width
                        val height = original.identity.height
                        assertHdrPixel(ByteBuffer.wrap(removed), width, height, 31, 26, .40f)
                        assertHdrPixel(ByteBuffer.wrap(removed), width, height, 13, 17, .3175f)
                        assertSingleAreaRemovalRaster(width, height, region, originalBytes, revisedBytes, removed)

                        touch("regular-hdr-motion-adopt")
                        editor.waitText("Revised HDR copy opened. Previous HDR merge kept in working drafts.")
                        val removedCopy = editor.awaitRegular { it.ownerId != reopened.ownerId && it.uri != reopened.uri }
                        assertArrayEquals(removed, workspace.read(removedCopy.uri))
                        assertArrayEquals(revisedBytes, workspace.read(reopened.uri))
                        val removedName = "HDR surviving motion"
                        editor.saveProject(removedName)
                        val removedNamed = editor.awaitRegular { it.ownerId == removedCopy.ownerId &&
                            it.savedRef?.name == removedName }
                        editor.openProject(removedName)
                        val restored = editor.awaitRegular { it.ownerId != removedNamed.ownerId &&
                            it.savedRef == removedNamed.savedRef }
                        assertArrayEquals(removed, workspace.read(restored.uri))
                        editor.openProject("HDR local motion copy")
                        val retainedTwoAreas = editor.awaitRegular { it.ownerId != restored.ownerId &&
                            it.savedRef == reopened.savedRef }
                        assertArrayEquals(revisedBytes, workspace.read(retainedTwoAreas.uri))
                        assertArrayEquals(originalBytes, workspace.read(saved.uri))
                    }
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
            } finally {
                (stages() - initialFiles).forEach { it.delete() }
            }
        }
    }

    private fun assertSingleAreaRemovalRaster(
        width: Int, height: Int, removed: RegularHdrMerge.MotionRegion,
        baselineBytes: ByteArray, twoAreaBytes: ByteArray, oneAreaBytes: ByteArray
    ) {
        val bytesPerPixel = 3 * Float.SIZE_BYTES
        val rasterSize = width * height * bytesPerPixel
        val footerSize = RegularHdrMerge.Decision.entries.size * Int.SIZE_BYTES
        fun raster(bytes: ByteArray) = ByteBuffer.wrap(bytes, bytes.size - footerSize - rasterSize, rasterSize).slice()
        val baseline = raster(baselineBytes)
        val twoAreas = raster(twoAreaBytes)
        val oneArea = raster(oneAreaBytes)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val inside = x in removed.left until removed.right && y in removed.top until removed.bottom
                val expected = if (inside) baseline else twoAreas
                val offset = (y * width + x) * bytesPerPixel
                for (channel in 0 until 3) {
                    val sample = offset + channel * Float.SIZE_BYTES
                    assertEquals("Linear sample at ($x, $y), channel $channel", expected.getInt(sample), oneArea.getInt(sample))
                }
            }
        }
    }

    private fun RegularDngWorkspace.useOwnedHdrSources(context: Context, test: (File) -> Unit) = use {
        val root = File(context.filesDir, "collage-package-sources-v1")
        check(root.isDirectory || root.mkdirs())
        val directory = Files.createTempDirectory(root.toPath(), "hdr-motion-").toFile()
        Closeable { check(directory.deleteRecursively()) }.use { test(directory) }
    }

    private fun enterBracket(editor: RegularDngEditor, photos: List<Uri>) {
        editor.chooseHdrBracket(photos)
        editor.waitText("Exposure stops for photo 2")
        compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
            .performScrollTo().performTextReplacement("0")
        compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
            .performScrollTo().performTextReplacement("-1")
    }

    private fun submit() {
        compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun assertSamples(source: RegularHdrSource, contested: Float) {
        assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), source.recipe.crop)
        val row = FloatArray(61 * 3)
        source.readLinearRow(26, row)
        assertEquals(contested, row[31 * 3], .00006f)
        assertEquals(contested * .85f, row[31 * 3 + 1], .00006f)
        assertEquals(contested * .70f, row[31 * 3 + 2], .00006f)
        source.readLinearRow(17, row)
        assertEquals(.30f, row[13 * 3], .00006f)
        assertEquals(.255f, row[13 * 3 + 1], .00006f)
        assertEquals(.21f, row[13 * 3 + 2], .00006f)
    }

    private fun assertBracketExposurePixels(bytes: ByteArray) {
        val wire = ByteBuffer.wrap(bytes)
        assertEquals(0x475A4852, wire.getInt(0))
        assertEquals(3, wire.getShort(4).toInt())
        val width = wire.getInt(14)
        val height = wire.getInt(18)
        assertEquals(61, width)
        assertEquals(62, height)
        // Both captures have full weight. +1 EV applies 0.5 gain to the short capture's stored light.
        assertHdrPixel(wire, width, height, 31, 26, (.40f + .54f * .5f * .5f) / 2)
        assertHdrPixel(wire, width, height, 12, 17, .1875f)
        assertHdrPixel(wire, width, height, 13, 17, (.30f + .30f * .5f * .5f) / 2)
    }

    private fun assertBracketAlignmentPixels(bytes: ByteArray) {
        val wire = ByteBuffer.wrap(bytes)
        assertEquals(0x475A4852, wire.getInt(0))
        assertEquals(4, wire.getShort(4).toInt())
        assertEquals(2, wire.get(6).toInt()) // Motion protection remains Off.
        assertEquals(0, wire.getInt(7))
        assertEquals(2, wire.getInt(11))
        val width = wire.getInt(15)
        val height = wire.getInt(19)
        assertEquals(61, width)
        assertEquals(62, height)
        // Output (12,17) maps to reference (12,19) and new short scene (11,20).
        // The scene values .30 and .572 have full weight. Capture and the corrected EV each halve the short signal.
        assertHdrPixel(wire, width, height, 12, 17, (.30f + .572f * .5f * .5f) / 2)
        assertHdrPixel(wire, width, height, 13, 17, .1875f)
    }

    private fun assertHdrPixel(wire: ByteBuffer, width: Int, height: Int, x: Int, y: Int, red: Float) {
        val bytesPerPixel = 3 * Float.SIZE_BYTES
        val rasterStart = wire.capacity() - RegularHdrMerge.Decision.entries.size * Int.SIZE_BYTES -
            width * height * bytesPerPixel
        val start = rasterStart + (width * y + x) * bytesPerPixel
        assertEquals(red, wire.getFloat(start), .00006f)
        assertEquals(red * .85f, wire.getFloat(start + Float.SIZE_BYTES), .00006f)
        assertEquals(red * .70f, wire.getFloat(start + 2 * Float.SIZE_BYTES), .00006f)
    }

    private fun bracket(short: Boolean, shortMotion: Float = .44f, secondaryMotion: Float = .30f): ByteArray {
        val dx = if (short) 3 else 0
        val dy = if (short) -2 else 0
        val exposure = if (short) .5f else 1f
        val bytes = ByteArrayOutputStream()
        PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, rgb ->
            for (x in 0 until 64) {
                val rx = x - dx
                val ry = y - dy
                val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                val scene = when {
                    rx in 30..33 && ry in 26..30 -> if (short) shortMotion else .40f
                    rx in 12..15 && ry in 18..21 -> if (short) secondaryMotion else .30f
                    else -> .14f + (hash and 127) * .004f
                }
                val red = scene * exposure
                rgb[x * 3] = red
                rgb[x * 3 + 1] = red * .85f
                rgb[x * 3 + 2] = red * .70f
            }
        }
        return bytes.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val PROJECT = "HDR motion protection"
    }
}
