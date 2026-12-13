package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularFocusStack
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularFocusPreviewRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun previewUsesTheAdoptedStageAndRejectsChangedSourcesBeforeReplacingTheOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = context.contentResolver
        val folder = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = folder.listFiles().orEmpty().filter { it.name.endsWith(".gzfocus") }.toSet()
        val inherited = stages()
        val ownedStages = linkedSetOf<File>()
        val firstBytes = source(true, 0, 0)
        val secondBytes = source(false, 2, -1)
        val protected = EditDocument(grade = Grade(exposure = .25f))
        val sentinel = byteArrayOf(11, 27, 91, 52)
        try {
            RegularDngWorkspace(context).use { fixture ->
                val first = fixture.png("focus-preview-left", firstBytes)
                val second = fixture.png("focus-preview-right", secondBytes)
                val output = fixture.png("focus-preview-export", sentinel)
                assertTrue(ProjectStore.save(fixture.storage, PREVIOUS, first, protected))
                lateinit var accepted: NativeRegularState
                mount(fixture) { pickers ->
                    openNamed(PREVIOUS)
                    val prior = awaitRegular(fixture.store) { it.uri == first && it.document == protected && it.savedRef != null }
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(first, second))
                    configureManualRegion()

                    buildPreview()
                    ownedStages += (stages() - inherited).single()
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })
                    val previewedGray = pixel("regular-focus-preview-composite", 16, 21)
                    val expectedGray = srgb(scene(16, 22), 255)
                    for (shift in listOf(0, 8, 16)) assertTrue(abs(((previewedGray ushr shift) and 255) - expectedGray) <= 2)
                    touchText("Source map", scroll = true)
                    val firstColor = if (sha(firstBytes) < sha(secondBytes)) 0xee7766 else 0x66cdee
                    val secondColor = if (firstColor == 0xee7766) 0x66cdee else 0xee7766
                    val manual = ((secondColor and 0xfefefe) ushr 1) + 0x7f7f7f
                    assertEquals(0xff000000.toInt() or manual, pixel("regular-focus-preview-map", 16, 21))
                    assertEquals(0xff000000.toInt() or firstColor, pixel("regular-focus-preview-map", 26, 21))
                    touchTag("regular-focus-preview-discard", scroll = true)
                    compose.onNodeWithTag("regular-focus-preview-ready").assertDoesNotExist()
                    assertEquals(inherited, stages())
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })

                    buildPreview()
                    ownedStages += (stages() - inherited).single()
                    val substituted = changedIntent(secondBytes)
                    assertEquals(secondBytes.size, substituted.size)
                    assertNotEquals(sha(secondBytes), sha(substituted))
                    requireNotNull(provider.openOutputStream(second, "wt")).use { it.write(substituted) }
                    assertArrayEquals(substituted, fixture.read(second))
                    touchTag("regular-focus-stack-submit")
                    waitText("A focus photo changed or is unavailable. Preview the stack again.")
                    compose.waitUntil(15_000) { stages() == inherited }
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })
                    assertArrayEquals(sentinel, fixture.read(output))

                    requireNotNull(provider.openOutputStream(second, "wt")).use { it.write(secondBytes) }
                    configureSecondManualRegion()
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 62 × 63")
                    for (id in 1..2) {
                        compose.onNodeWithTag("regular-focus-preview-manual-$id").performScrollTo().assertIsDisplayed()
                    }
                    val owned = (stages() - inherited).single()
                    ownedStages += owned
                    val exactProof = owned.readBytes()
                    touchTag("regular-focus-stack-submit")
                    accepted = awaitRegular(fixture.store) {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT
                    }
                    assertEquals(owned.name, accepted.uri.lastPathSegment)
                    assertArrayEquals(exactProof, fixture.read(accepted.uri))
                    assertTwoRegionNative(exactProof, accepted, firstBytes, secondBytes)
                    command("save")
                    waitText("Save editable project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(PROJECT)
                    touchText("Save")
                    waitText("Project saved on your phone")
                    accepted = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef != null }
                }
                mount(fixture) { pickers ->
                    val cold = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef == accepted.savedRef }
                    openNamed(PROJECT)
                    val reopened = awaitRegular(fixture.store) { it.ownerId != cold.ownerId && it.uri == cold.uri &&
                        it.savedRef == cold.savedRef && it.precision == cold.precision }
                    assertTwoRegionNative(fixture.read(reopened.uri), reopened, firstBytes, secondBytes)
                    command("export")
                    assertArrayEquals(sentinel, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val pixels = pngSamples(fixture.read(output))
                    assertEquals(srgb(scene(16, 22) + .07f, 65_535), pixels[0])
                    assertEquals(srgb(scene(26, 22) + .07f, 65_535), pixels[1])
                }
                assertArrayEquals(firstBytes, fixture.read(first))
                assertArrayEquals(secondBytes, fixture.read(second))
                assertEquals(protected, ProjectStore.loadNamed(fixture.storage, PREVIOUS)?.content?.document)
            }
        } finally {
            ownedStages.forEach { it.delete() }
        }
    }

    @Test fun manualFocusAlignmentRetiresAnOldPreviewAndReopensTheExactStack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = folder.listFiles().orEmpty().filter { it.name.endsWith(".gzfocus") }.toSet()
        val inherited = stages()
        val owned = linkedSetOf<File>()
        val firstBytes = source(true, 0, 0)
        val secondBytes = source(false, 2, -1)
        val project = "Manual focus alignment"
        val protected = EditDocument(grade = Grade(exposure = .25f))
        try {
            RegularDngWorkspace(context).use { fixture ->
                val first = fixture.png("focus-manual-left", firstBytes)
                val second = fixture.png("focus-manual-right", secondBytes)
                assertTrue(ProjectStore.save(fixture.storage, PREVIOUS, first, protected))
                lateinit var named: NativeRegularState
                lateinit var exact: ByteArray
                mount(fixture) { pickers ->
                    openNamed(PREVIOUS)
                    val prior = awaitRegular(fixture.store) {
                        it.uri == first && it.document == protected && it.savedRef != null
                    }
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(first, second))
                    touchText("Manual", scroll = true)
                    compose.onNodeWithTag("regular-focus-create-0-x-plus").assertDoesNotExist()
                    repeat(2) { touchTag("regular-focus-create-1-x-plus", scroll = true) }
                    touchTag("regular-focus-create-1-y-minus", scroll = true)
                    configureManualRegion()
                    buildPreview()
                    owned += (stages() - inherited).single()
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })

                    val retiredOpen = requireNotNull(compose.onNodeWithTag("regular-focus-stack-submit")
                        .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    touchTag("regular-focus-create-1-x-plus", scroll = true)
                    compose.onNodeWithTag("regular-focus-preview-ready").assertDoesNotExist()
                    compose.runOnIdle { retiredOpen() }
                    compose.onNodeWithTag("regular-focus-preview-build").assertIsEnabled()
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })
                    assertEquals(inherited, stages())
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 61 × 63")
                    val stage = (stages() - inherited).single()
                    owned += stage
                    exact = stage.readBytes()
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT
                    }
                    assertArrayEquals(exact, fixture.read(accepted.uri))
                    val focus = RegularFocusSource.open(exact.inputStream(), accepted.precision)
                    assertEquals(RegularHdrAlignment.Crop(0, 1, 61, 63), focus.recipe.crop)
                    assertEquals(sha(firstBytes), focus.recipe.referenceSha256)
                    assertEquals(RegularHdrAlignment.Offset(3, -1),
                        focus.recipe.inputs.single { it.identity.sha256 == sha(secondBytes) }.offset)
                    assertEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(16, 21).decision)
                    assertEquals(sha(secondBytes), focus.contribution(16, 21).source.identity.sha256)
                    val row = FloatArray(61 * 3)
                    focus.copyRow(21, row)
                    assertEquals(scene(17, 22), row[16 * 3], .0002f)
                    assertTrue(abs(scene(16, 22) - row[16 * 3]) > .005f)
                    command("save")
                    waitText("Save editable project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    touchText("Save")
                    waitText("Project saved on your phone")
                    named = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef?.name == project }
                }
                mount(fixture) {
                    openNamed(project)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != named.ownerId && it.savedRef == named.savedRef
                    }
                    assertEquals(named.precision, reopened.precision)
                    assertArrayEquals(exact, fixture.read(reopened.uri))
                    assertArrayEquals(firstBytes, fixture.read(first))
                    assertArrayEquals(secondBytes, fixture.read(second))
                }
            }
        } finally {
            owned.forEach { it.delete() }
        }
    }

    @Test fun freshManualFocusRotatesOneDonorAndReopensTheExactNamedStack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = folder.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        val owned = linkedSetOf<File>()
        val referenceBytes = source(true, 0, 0)
        val donorBytes = source(false, 1, 1)
        val referenceHash = sha(referenceBytes)
        val donorHash = sha(donorBytes)
        val project = "Fresh focus rotation"
        val protected = EditDocument(grade = Grade(exposure = .25f))
        val marker = byteArrayOf(37, 49, 61)
        try {
            RegularDngWorkspace(context).use { fixture ->
                val reference = fixture.png("focus-fresh-reference", referenceBytes)
                val donor = fixture.png("focus-fresh-donor", donorBytes)
                val output = fixture.png("focus-fresh-rotated", marker)
                assertTrue(ProjectStore.save(fixture.storage, PREVIOUS, reference, protected))
                lateinit var named: NativeRegularState
                lateinit var exact: ByteArray
                mount(fixture) { pickers ->
                    openNamed(PREVIOUS)
                    val prior = awaitRegular(fixture.store) {
                        it.uri == reference && it.document == protected && it.savedRef != null
                    }
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(reference, donor))
                    touchText("Manual", scroll = true)
                    compose.onNodeWithTag("regular-focus-create-0-rotation-plus").assertDoesNotExist()
                    touchTag("regular-focus-create-1-x-plus", scroll = true)
                    touchTag("regular-focus-create-1-y-plus", scroll = true)
                    configureManualRegion()
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 63 × 63")
                    owned += (stages() - inherited).single()
                    val retiredOpen = requireNotNull(compose.onNodeWithTag("regular-focus-stack-submit")
                        .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)

                    val increaseRotation = "regular-focus-create-1-rotation-plus"
                    touchTag(increaseRotation, scroll = true)
                    compose.onNodeWithText("Rotation: 0.25°").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-focus-preview-ready").assertDoesNotExist()
                    compose.onNodeWithText("Open previewed stack").assertDoesNotExist()
                    compose.runOnIdle { retiredOpen() }
                    compose.onNodeWithTag("regular-focus-preview-build").assertIsEnabled()
                    assertEquals(inherited, stages())
                    assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })

                    repeat(7) { touchTag(increaseRotation, scroll = true) }
                    compose.onNodeWithText("Rotation: 2.00°").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag(increaseRotation).assertIsNotEnabled()
                    compose.onNodeWithTag("regular-focus-create-1-rotation-minus").assertIsEnabled()
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 59 × 59")
                    compose.onNodeWithTag("regular-focus-preview-manual").performScrollTo().assertIsDisplayed()
                    val stage = (stages() - inherited).single()
                    owned += stage
                    exact = stage.readBytes()
                    assertEquals(8, exact[5].toInt())
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT
                    }
                    assertEquals(stage.name, accepted.uri.lastPathSegment)
                    assertArrayEquals(exact, fixture.read(accepted.uri))
                    val focus = RegularFocusSource.open(exact.inputStream(), accepted.precision)
                    assertEquals(RegularHdrAlignment.Crop(2, 2, 59, 59), focus.recipe.crop)
                    assertEquals(referenceHash, focus.recipe.referenceSha256)
                    val referenceInput = focus.recipe.inputs.single { it.identity.sha256 == referenceHash }
                    val donorInput = focus.recipe.inputs.single { it.identity.sha256 == donorHash }
                    assertEquals(reference.toString(), referenceInput.uri)
                    assertEquals(RegularHdrAlignment.Offset(0, 0), referenceInput.offset)
                    assertEquals(0, referenceInput.angleQuarterDegrees)
                    assertEquals(donor.toString(), donorInput.uri)
                    assertEquals(RegularHdrAlignment.Offset(1, 1), donorInput.offset)
                    assertEquals(8, donorInput.angleQuarterDegrees)
                    assertEquals(listOf(RegularFocusStack.ManualRegion(donorHash, RegularFocusStack.Region(0, 0, 24, 59))),
                        focus.recipe.manualRegions)
                    assertEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(16, 21).decision)
                    assertEquals(donorHash, focus.contribution(16, 21).source.identity.sha256)
                    command("save")
                    waitText("Save editable project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    touchText("Save")
                    waitText("Project saved on your phone")
                    named = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef?.name == project }
                }
                mount(fixture) { pickers ->
                    val cold = awaitRegular(fixture.store) { it.ownerId == named.ownerId && it.savedRef == named.savedRef }
                    openNamed(project)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != cold.ownerId && it.savedRef == named.savedRef && it.uri == named.uri
                    }
                    assertEquals(named.precision, reopened.precision)
                    assertArrayEquals(exact, fixture.read(reopened.uri))
                    command("export")
                    assertArrayEquals(marker, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 59 × 59 · 16-bit PNG", substring = true)
                }
                val row = focusPng16Row(fixture.read(output), 59, 59, 21)
                val unrotatedDonor = focusPng16Row(donorBytes, 64, 64, 24)
                // The 2° inverse transform maps (16,21) and (17,21) to
                // (18.745868,24.440813) and (19.745259,24.405913) in the original donor.
                // Bilinear interpolation in linear light gives sRGB codes 46321 and 44201.
                listOf(46_321, 44_201).forEachIndexed { index, expected ->
                    for (channel in 0..2) {
                        val actual = focusPngSample(row, 16 + index, channel)
                        assertEquals("Rotated native PNG sample", expected.toDouble(), actual.toDouble(), 1.0)
                        assertTrue(abs(actual - focusPngSample(unrotatedDonor, 19 + index, channel)) > 300)
                    }
                }
                assertArrayEquals(referenceBytes, fixture.read(reference))
                assertArrayEquals(donorBytes, fixture.read(donor))
                assertEquals(protected, ProjectStore.loadNamed(fixture.storage, PREVIOUS)?.content?.document)
            }
        } finally {
            owned.forEach { it.delete() }
        }
    }

    @Test fun changingFocusReferenceExplainsAndClearsAConfiguredPreview() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = folder.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        val referenceBytes = source(true, 0, 0)
        val nextBytes = source(false, 0, 0)
        val movedBytes = source(false, 1, 1)
        val protected = EditDocument(grade = Grade(exposure = .25f))
        val warning = compose.onNodeWithText("Changing the reference clears any manual offsets, rotation and preview. " +
            "The new reference's exposure correction resets to 0 EV.", substring = false)

        RegularDngWorkspace(context).use { fixture ->
            val reference = fixture.png("focus-switch-reference", referenceBytes)
            val next = fixture.png("focus-switch-next", nextBytes)
            val moved = fixture.png("focus-switch-aligned", movedBytes)
            assertTrue(ProjectStore.save(fixture.storage, PREVIOUS, reference, protected))
            val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PREVIOUS))
            mount(fixture) { pickers ->
                openNamed(PREVIOUS)
                val prior = awaitRegular(fixture.store) {
                    it.uri == reference && it.document == protected && it.savedRef == named.project
                }
                command("open_focus")
                touchText("Choose focus photos…", scroll = true)
                deliver(pickers, Pick.BRACKET, listOf(reference, next, moved))
                touchText("Manual", scroll = true)
                warning.assertDoesNotExist()
                touchTag("regular-focus-create-2-x-plus", scroll = true)
                touchTag("regular-focus-create-2-y-plus", scroll = true)
                touchTag("regular-focus-create-2-rotation-plus", scroll = true)

                fun correctExposure(index: Int, stops: Float, label: String) {
                    touchTag("regular-focus-exposure-$index", scroll = true)
                    compose.onNodeWithTag("regular-focus-exposure-slider").performScrollTo().assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(stops)) }
                    compose.onNodeWithText(label, substring = false).assertIsDisplayed()
                    touchTag("regular-focus-exposure-apply")
                    waitText("Exposure correction · $label")
                }

                correctExposure(1, .25f, "+0.25 EV")
                correctExposure(2, -.25f, "-0.25 EV")
                fun previewRecipe(): RegularFocusSource.Recipe {
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview ·", substring = true)
                    compose.onNodeWithTag("regular-focus-preview-ready").performScrollTo().assertIsDisplayed()
                    return (stages() - inherited).single().inputStream().use { RegularFocusSource.open(it).recipe }
                }

                val originalRecipe = previewRecipe()
                assertEquals(sha(referenceBytes), originalRecipe.referenceSha256)
                assertEquals(1, originalRecipe.inputs.single { it.uri == next.toString() }.exposureQuarterStops)
                val originalMoved = originalRecipe.inputs.single { it.uri == moved.toString() }
                assertEquals(RegularHdrAlignment.Offset(1, 1), originalMoved.offset)
                assertEquals(1, originalMoved.angleQuarterDegrees)
                assertEquals(-1, originalMoved.exposureQuarterStops)
                val oldOpen = requireNotNull(compose.onNodeWithTag("regular-focus-stack-submit")
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)

                warning.performScrollTo().assertIsDisplayed()
                val newReference = compose.onNode(hasText("focus-switch-next", substring = true) and hasClickAction())
                newReference.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                newReference.assertIsSelected()
                compose.onNodeWithText("Manual", substring = false).performScrollTo().assertIsSelected()
                compose.onNodeWithText("X offset: 1 px", substring = false).assertDoesNotExist()
                compose.onNodeWithText("Y offset: 1 px", substring = false).assertDoesNotExist()
                compose.onNodeWithText("Rotation: 0.25°", substring = false).assertDoesNotExist()
                compose.onNodeWithTag("regular-focus-exposure-1").assertDoesNotExist()
                compose.onNodeWithText("Exposure correction · -0.25 EV", substring = false)
                    .performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("regular-focus-preview-ready").assertDoesNotExist()
                compose.onNodeWithText("Open previewed stack", substring = false).assertDoesNotExist()
                compose.runOnIdle { oldOpen() }
                assertEquals(inherited, stages())
                assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })

                val rebuilt = previewRecipe()
                assertEquals(sha(nextBytes), rebuilt.referenceSha256)
                assertEquals(RegularHdrAlignment.Crop(0, 0, 64, 64), rebuilt.crop)
                val expectedInputs = listOf(reference, next, moved)
                assertEquals(expectedInputs.map { it.toString() }.toSet(), rebuilt.inputs.map { it.uri }.toSet())
                assertEquals(listOf(0, 0, -1), expectedInputs.map { source ->
                    rebuilt.inputs.single { it.uri == source.toString() }.exposureQuarterStops
                })
                assertTrue(rebuilt.inputs.all { it.offset == RegularHdrAlignment.Offset(0, 0) &&
                    it.angleQuarterDegrees == 0 })
                touchText("Cancel")
                compose.onNodeWithTag("regular-focus-stack-panel").assertDoesNotExist()
                assertEquals(inherited, stages())
                assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })
            }
            assertEquals(named, ProjectStore.loadNamed(fixture.storage, PREVIOUS))
            assertArrayEquals(referenceBytes, fixture.read(reference))
            assertArrayEquals(nextBytes, fixture.read(next))
            assertArrayEquals(movedBytes, fixture.read(moved))
        }
    }

    @Test fun focusCreationCanChangeRegionPriorityWhileKeepingTheCurrentPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = folder.listFiles().orEmpty().filter { it.name.endsWith(".gzfocus") }.toSet()
        val inherited = stages()
        val owned = linkedSetOf<File>()
        val referenceBytes = source(true, 0, 0)
        val otherBytes = source(false, 2, -1)
        val currentEdit = EditDocument(grade = Grade(exposure = .25f))
        try {
            RegularDngWorkspace(context).use { fixture ->
                val reference = fixture.png("priority-reference", referenceBytes)
                val other = fixture.png("priority-donor", otherBytes)
                assertTrue(ProjectStore.save(fixture.storage, PREVIOUS, reference, currentEdit))
                mount(fixture) { pickers ->
                    openNamed(PREVIOUS)
                    val current = awaitRegular(fixture.store) { it.uri == reference && it.document == currentEdit }
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(reference, other))
                    configureManualRegion()
                    configureSecondManualRegion()

                    fun assertOverlapSample(value: Float) {
                        val argb = pixel("regular-focus-preview-composite", 16, 21)
                        val expected = srgb(value, 255)
                        for (shift in listOf(0, 8, 16)) {
                            assertTrue(abs(((argb ushr shift) and 255) - expected) <= 2)
                        }
                    }

                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 62 × 63")
                    val originalPreview = (stages() - inherited).single()
                    owned += originalPreview
                    assertOverlapSample(scene(16, 22) + .07f)

                    val actionTag = "regular-focus-creation-priority"
                    val action = compose.onNodeWithTag(actionTag).performScrollTo().assertIsEnabled()
                    val stale = requireNotNull(action.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    touchTag(actionTag)
                    compose.runOnIdle { stale() }
                    compose.waitUntil(15_000) { stages() == inherited }
                    assertEquals(current, awaitRegular(fixture.store) { it.ownerId == current.ownerId })

                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 62 × 63")
                    val finalPreview = (stages() - inherited).single()
                    owned += finalPreview
                    assertOverlapSample(scene(16, 22))
                    val exactPreview = finalPreview.readBytes()
                    touchTag("regular-focus-stack-submit")
                    val adopted = awaitRegular(fixture.store) {
                        it.ownerId != current.ownerId && it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT
                    }
                    assertArrayEquals(exactPreview, fixture.read(adopted.uri))
                    val focus = RegularFocusSource.open(exactPreview.inputStream(), adopted.precision)
                    assertEquals(listOf(sha(referenceBytes), sha(otherBytes)), focus.recipe.manualRegions.map { it.sourceSha256 })
                    assertEquals(sha(otherBytes), focus.contribution(16, 21).source.identity.sha256)
                    val row = FloatArray(focus.identity.width * 3)
                    focus.copyRow(21, row)
                    assertEquals(scene(16, 22), row[16 * 3], .0002f)
                    assertArrayEquals(referenceBytes, fixture.read(reference))
                    assertArrayEquals(otherBytes, fixture.read(other))
                    assertEquals(currentEdit, ProjectStore.loadNamed(fixture.storage, PREVIOUS)?.content?.document)
                }
            }
        } finally {
            owned.forEach { it.delete() }
        }
    }

    @Test fun savedFocusRegionOpensVerifiedRevisedCopyWithoutChangingTheNamedOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = context.contentResolver
        val storage = File(context.applicationContext.filesDir, "regular-focus-v1")
        fun stages() = storage.listFiles().orEmpty().filter { it.name.endsWith(".gzfocus") }.toSet()
        val inherited = stages()
        val owned = linkedSetOf<File>()
        fun staged(kept: Set<File>): File = (stages() - kept).single().also { owned += it }

        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "focus-revision-").toFile()
        Closeable { check(folder.deleteRecursively()) { "Could not remove the owned focus revision inputs." } }.use {
            fun seed(name: String, bytes: ByteArray): Uri {
                val file = File(folder, name).apply { check(createNewFile()) }
                return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file).also {
                    requireNotNull(provider.openOutputStream(it, "wt")).use { output -> output.write(bytes) }
                }
            }
            val firstBytes = source(true, 0, 0)
            val secondBytes = source(false, 2, -1)
            val first = seed("left.png", firstBytes)
            val second = seed("right.png", secondBytes)
            val sentinel = byteArrayOf(11, 27, 91, 52)
            val output = seed("revised.png", sentinel)
            val originalName = "Saved manual focus"
            val copyName = "Revised focus region"

            fun saveProject(name: String) {
                command("save")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                touchText("Save")
                waitText("Project saved on your phone")
            }
            fun openMap() {
                waitText("Focus stack · Source map retained")
                command("focus_map")
            }
            fun previewRevision(choice: String, kept: Set<File>): File {
                touchTag("regular-focus-region-revise", scroll = true)
                touchTag(choice, scroll = true)
                touchTag("regular-focus-region-revision-preview", scroll = true)
                waitText("Aligned focus preview · 62 × 63")
                compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                return staged(kept)
            }

            try {
                RegularDngWorkspace(context).use { fixture ->
                    lateinit var saved: NativeRegularState
                    mount(fixture) { pickers ->
                        command("open_focus")
                        touchText("Choose focus photos…", scroll = true)
                        deliver(pickers, Pick.BRACKET, listOf(first, second))
                        configureManualRegion()
                        buildPreview()
                        val originalStage = staged(inherited)
                        touchTag("regular-focus-stack-submit")
                        val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                        assertEquals(originalStage.name, accepted.uri.lastPathSegment)
                        assertSingleRegionNative(fixture.read(accepted.uri), accepted, firstBytes, secondBytes)
                        saveProject(originalName)
                        saved = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef != null }
                    }
                    mount(fixture) { pickers ->
                        val cold = awaitRegular(fixture.store) { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                        openNamed(originalName)
                        val prior = awaitRegular(fixture.store) {
                            it.ownerId != cold.ownerId && it.uri == cold.uri && it.savedRef == cold.savedRef
                        }
                        val priorRef = requireNotNull((runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.active).ref
                        val priorRoot = (runBlocking { fixture.store.load(priorRef) } as NativeWorkResult.Ok).value
                        assertEquals(prior, priorRoot.state.regular)
                        val originalBytes = fixture.read(prior.uri)
                        val old = RegularFocusSource.open(originalBytes.inputStream(), prior.precision)
                        val index = old.recipe.inputs.indexOfFirst { it.identity.sha256 == sha(firstBytes) }
                        assertTrue(index >= 0)
                        val chooseFirst = "regular-focus-region-revision-source-$index"
                        val kept = stages()

                        openMap()
                        val automatic = previewRevision("regular-focus-region-revision-auto", kept)
                        automatic.inputStream().use {
                            val exact = RegularFocusSource.open(it)
                            assertEquals(null, exact.recipe.manualRegion)
                            assertEquals(old.recipe.crop, exact.recipe.crop)
                            assertEquals(old.recipe.inputs, exact.recipe.inputs)
                        }
                        touchText("Close")
                        compose.waitUntil(15_000) { stages() == kept }
                        assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })

                        previewRevision(chooseFirst, kept)
                        try {
                            val changed = changedIntent(secondBytes)
                            requireNotNull(provider.openOutputStream(second, "wt")).use { it.write(changed) }
                            assertArrayEquals(changed, fixture.read(second))
                            touchTag("regular-focus-region-revision-adopt", scroll = true)
                            waitText("A retained focus photo changed or became unavailable. Your focus stack is unchanged.")
                            touchText("OK")
                            compose.waitUntil(15_000) { stages() == kept }
                            assertEquals(prior, awaitRegular(fixture.store) { it.ownerId == prior.ownerId })
                            assertArrayEquals(originalBytes, fixture.read(prior.uri))
                        } finally {
                            requireNotNull(provider.openOutputStream(second, "wt")).use { it.write(secondBytes) }
                        }

                        openMap()
                        val revisedStage = previewRevision(chooseFirst, kept).readBytes()
                        touchTag("regular-focus-region-revision-adopt", scroll = true)
                        waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                        val revised = awaitRegular(fixture.store) { it.ownerId != prior.ownerId && it.uri != prior.uri }
                        assertEquals(prior.document, revised.document)
                        assertEquals(null, revised.savedRef)
                        assertArrayEquals(revisedStage, fixture.read(revised.uri))
                        val exact = RegularFocusSource.open(revisedStage.inputStream(), revised.precision)
                        assertEquals(old.recipe.inputs, exact.recipe.inputs)
                        assertEquals(old.recipe.crop, exact.recipe.crop)
                        assertEquals(old.recipe.referenceSha256, exact.recipe.referenceSha256)
                        assertEquals(RegularFocusStack.ManualRegion(sha(firstBytes),
                            RegularFocusStack.Region(0, 0, 25, 63)), exact.recipe.manualRegion)
                        assertEquals(RegularFocusStack.Decision.MANUAL, exact.contribution(16, 21).decision)
                        assertEquals(sha(firstBytes), exact.contribution(16, 21).source.identity.sha256)
                        val catalog = (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value
                        val parked = catalog.drafts.single { it.ref.id == priorRoot.ref.id }.ref
                        assertTrue(parked.revision > priorRoot.ref.revision)
                        assertEquals(priorRoot.state, (runBlocking { fixture.store.load(parked) } as NativeWorkResult.Ok).value.state)

                        saveProject(copyName)
                        val named = awaitRegular(fixture.store) { it.ownerId == revised.ownerId && it.savedRef != null }
                        openNamed(copyName)
                        val reopened = awaitRegular(fixture.store) {
                            it.ownerId != named.ownerId && it.savedRef == named.savedRef && it.uri == named.uri
                        }
                        assertArrayEquals(revisedStage, fixture.read(reopened.uri))
                        command("export")
                        assertArrayEquals(sentinel, fixture.read(output))
                        deliver(pickers, Pick.PNG, output)
                        waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                        assertEquals(listOf(srgb(scene(16, 22) + .07f, 65_535), srgb(scene(26, 22) + .07f, 65_535)),
                            pngSamples(fixture.read(output)))
                        assertEquals(saved.savedRef, ProjectStore.loadNamed(fixture.storage, originalName)?.project)
                        assertArrayEquals(originalBytes, fixture.read(prior.uri))
                        assertArrayEquals(firstBytes, fixture.read(first))
                        assertArrayEquals(secondBytes, fixture.read(second))
                    }
                }
            } finally {
                owned.forEach { it.delete() }
            }
        }
    }

    @Test fun savedFocusBoundsResizeMakesReleasedPixelsAutomaticAndRetainsBothNamedCopies() =
        verifySavedFocusBoundsRevision(addFirstRegion = false)

    @Test fun savedAutomaticFocusAcceptsManualBoundsAndKeepsItsOriginalPixelsAndInputs() =
        verifySavedFocusBoundsRevision(addFirstRegion = true)

    private fun verifySavedFocusBoundsRevision(addFirstRegion: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val inputs = Files.createTempDirectory(providerRoot.toPath(), "focus-region-bounds-").toFile()
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        fun png(name: String, bytes: ByteArray): Uri {
            val file = File(inputs, name).apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
        }
        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }

        try {
            RegularDngWorkspace(context).use { fixture ->
                val firstBytes = source(true, 0, 0)
                val secondBytes = source(false, 2, -1)
                val first = png("first.png", firstBytes)
                val second = png("second.png", secondBytes)
                val marker = byteArrayOf(13, 23, 97)
                val output = png("revised.png", marker)
                val originalName = if (addFirstRegion) "Saved automatic focus" else "Focus region before resize"
                val revisedName = if (addFirstRegion) "Added focus region" else "Focus region after resize"
                val rightEdge = if (addFirstRegion) 25 else 8
                lateinit var original: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                mount(fixture) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(first, second))
                    if (addFirstRegion) {
                        touchTag("regular-focus-preview-build")
                        waitText("Aligned focus preview · 62 × 63")
                    } else {
                        configureManualRegion()
                        buildPreview()
                    }
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    save(originalName)
                    original = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef != null }
                    originalBytes = fixture.read(original.uri)
                    val originalSource = RegularFocusSource.open(originalBytes.inputStream(), original.precision)
                    if (addFirstRegion) {
                        assertEquals(1, originalBytes[5].toInt())
                        assertEquals(null, originalSource.recipe.manualRegion)
                        assertEquals(RegularFocusStack.Decision.SHARPEST, originalSource.contribution(16, 21).decision)
                        assertEquals(sha(firstBytes), originalSource.contribution(16, 21).source.identity.sha256)
                    } else assertSingleRegionNative(originalBytes, original, firstBytes, secondBytes)
                    val priorFiles = stages()
                    val donor = originalSource.recipe.inputs.indexOfFirst { it.identity.sha256 == sha(secondBytes) }
                    val expectedRegion = RegularFocusStack.ManualRegion(
                        sha(secondBytes), RegularFocusStack.Region(0, 0, rightEdge, 63)
                    )

                    fun renderDraftPreview() {
                        touchTag("regular-focus-region-revision-preview", scroll = true)
                        waitText("Aligned focus preview · 62 × 63")
                        compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                        assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                    }

                    fun previewRevision() {
                        if (addFirstRegion) {
                            compose.onNodeWithText("Add focus region…").performScrollTo().assertIsDisplayed()
                        }
                        touchTag("regular-focus-region-revise", scroll = true)
                        if (addFirstRegion) {
                            val selector = compose.onNodeWithTag("regular-focus-region-revision-preview")
                            selector.performScrollTo().assertIsNotEnabled()
                            assertTrue(donor >= 0)
                            touchTag("regular-focus-region-revision-source-$donor", scroll = true)
                            selector.performScrollTo().assertIsNotEnabled()
                        }
                        touchTag("regular-focus-region-revision-bounds", scroll = true)
                        val right = compose.onNodeWithTag("regular-focus-region-bounds-edge-2").performScrollTo()
                        right.performTextReplacement("63")
                        compose.onNodeWithTag("regular-focus-region-bounds-apply").assertIsNotEnabled()
                        right.performTextReplacement(rightEdge.toString())
                        touchTag("regular-focus-region-bounds-apply")
                        compose.onNodeWithText("Region · 0, 0 to $rightEdge, 63 px").performScrollTo().assertIsDisplayed()
                        renderDraftPreview()
                    }

                    command("focus_map")
                    previewRevision()
                    if (addFirstRegion) {
                        compose.onNodeWithText("Region edits stay in this draft.", substring = false)
                            .performScrollTo().assertIsDisplayed()
                        touchText("Clear preview", scroll = true)
                        compose.onNodeWithTag("regular-focus-preview-ready").assertDoesNotExist()
                        compose.onNodeWithTag("regular-focus-region-revision-adopt").assertDoesNotExist()
                        compose.waitUntil(15_000) { stages() == priorFiles }
                        compose.onNodeWithTag("regular-focus-region-revision").assertIsDisplayed()
                        compose.onNodeWithTag("regular-focus-region-revision-source-$donor")
                            .performScrollTo().assertIsDisplayed().assertIsSelected()
                        compose.onNodeWithText("Region · 0, 0 to $rightEdge, 63 px").performScrollTo().assertIsDisplayed()
                        assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                        assertArrayEquals(originalBytes, fixture.read(original.uri))

                        renderDraftPreview()
                        (stages() - priorFiles).single().inputStream().use {
                            assertEquals(listOf(expectedRegion), RegularFocusSource.open(it).recipe.manualRegions)
                        }
                        fun replaceDonor(bytes: ByteArray) {
                            requireNotNull(context.contentResolver.openOutputStream(second, "wt")).use { it.write(bytes) }
                        }
                        try {
                            val changed = changedIntent(secondBytes)
                            replaceDonor(changed)
                            assertArrayEquals(changed, fixture.read(second))
                            touchTag("regular-focus-region-revision-adopt", scroll = true)
                            waitText("A retained focus photo changed or became unavailable. Your focus stack is unchanged.")
                            touchText("OK")
                            compose.waitUntil(15_000) { stages() == priorFiles }
                            assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                            assertArrayEquals(originalBytes, fixture.read(original.uri))
                        } finally {
                            replaceDonor(secondBytes)
                        }
                        command("focus_map")
                        previewRevision()
                    }
                    val staged = (stages() - priorFiles).single().readBytes()
                    touchTag("regular-focus-region-revision-adopt", scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")

                    val adopted = awaitRegular(fixture.store) { it.ownerId != original.ownerId && it.uri != original.uri }
                    revisedBytes = fixture.read(adopted.uri)
                    assertArrayEquals(staged, revisedBytes)
                    assertEquals(2, revisedBytes[5].toInt())
                    val copy = RegularFocusSource.open(revisedBytes.inputStream(), adopted.precision)
                    assertEquals(originalSource.recipe.inputs, copy.recipe.inputs)
                    assertEquals(originalSource.recipe.referenceSha256, copy.recipe.referenceSha256)
                    assertEquals(originalSource.recipe.crop, copy.recipe.crop)
                    assertEquals(expectedRegion, copy.recipe.manualRegion)
                    assertEquals(rightEdge * 63, copy.count(RegularFocusStack.Decision.MANUAL))
                    val inside = if (addFirstRegion) 16 else 4
                    val outside = if (addFirstRegion) 26 else 16
                    assertEquals(RegularFocusStack.Decision.MANUAL, copy.contribution(inside, 21).decision)
                    assertEquals(sha(secondBytes), copy.contribution(inside, 21).source.identity.sha256)
                    assertEquals(RegularFocusStack.Decision.SHARPEST, copy.contribution(outside, 21).decision)
                    assertEquals(sha(firstBytes), copy.contribution(outside, 21).source.identity.sha256)
                    val parked = (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.drafts.single().ref
                    assertEquals(original, (runBlocking { fixture.store.load(parked) } as NativeWorkResult.Ok).value.state.regular)

                    command("export")
                    assertArrayEquals(marker, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val left = scene(16, 22) + if (addFirstRegion) 0f else .07f
                    assertEquals(listOf(srgb(left, 65_535), srgb(scene(26, 22) + .07f, 65_535)),
                        pngSamples(fixture.read(output)))
                    save(revisedName)
                    revised = awaitRegular(fixture.store) { it.ownerId == adopted.ownerId && it.savedRef != null }
                }
                mount(fixture) {
                    openNamed(revisedName)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.uri == revised.uri
                    }
                    assertArrayEquals(revisedBytes, fixture.read(reopened.uri))
                    openNamed(originalName)
                    val restored = awaitRegular(fixture.store) { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(originalBytes, fixture.read(restored.uri))
                    assertEquals(original.savedRef, ProjectStore.loadNamed(fixture.storage, originalName)?.project)
                    assertEquals(revised.savedRef, ProjectStore.loadNamed(fixture.storage, revisedName)?.project)
                }
                assertArrayEquals(firstBytes, fixture.read(first))
                assertArrayEquals(secondBytes, fixture.read(second))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
            inputs.deleteRecursively()
        }
    }

    @Test fun savedFocusCanAppendAnIndependentDonorAndReopenBothNamedRecipes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val inputs = Files.createTempDirectory(providerRoot.toPath(), "focus-second-region-").toFile()
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        fun seed(name: String, bytes: ByteArray): Uri {
            val file = File(inputs, name).apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
        }
        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }
        fun edge(index: Int, value: String) {
            compose.onNodeWithTag("regular-focus-region-bounds-edge-$index")
                .performScrollTo().performTextReplacement(value)
        }

        try {
            RegularDngWorkspace(context).use { fixture ->
                val firstBytes = source(true, 0, 0)
                val secondBytes = source(false, 2, -1)
                val first = seed("first.png", firstBytes)
                val second = seed("second.png", secondBytes)
                val marker = byteArrayOf(23, 56, 79)
                val output = seed("focus.png", marker)
                val originalName = "Focus with one donor"
                val revisedName = "Focus with two donors"
                val firstHash = sha(firstBytes)
                val secondHash = sha(secondBytes)
                val initial = RegularFocusStack.ManualRegion(secondHash, RegularFocusStack.Region(0, 0, 25, 63))
                val added = RegularFocusStack.ManualRegion(firstHash, RegularFocusStack.Region(12, 0, 42, 63), id = 2)
                val edited = initial.copy(region = RegularFocusStack.Region(8, 0, 25, 63))

                lateinit var original: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                mount(fixture) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(first, second))
                    configureManualRegion()
                    buildPreview()
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    save(originalName)
                    original = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef != null }
                    originalBytes = fixture.read(original.uri)
                    val retained = RegularFocusSource.open(originalBytes.inputStream(), original.precision).recipe
                    assertEquals(listOf(initial), retained.manualRegions)
                    val originalRef = requireNotNull(
                        (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.active
                    ).ref
                    val firstPhoto = retained.inputs.indexOfFirst { it.identity.sha256 == firstHash }
                    assertTrue(firstPhoto >= 0)
                    val priorFiles = stages()

                    fun appendDonor(editFirst: Boolean): File {
                        touchTag("regular-focus-region-revise", scroll = true)
                        touchTag("regular-focus-region-revision-append", scroll = true)
                        touchTag("regular-focus-region-revision-source-$firstPhoto", scroll = true)
                        touchTag("regular-focus-region-revision-bounds", scroll = true)
                        edge(0, "12")
                        edge(2, "42")
                        touchTag("regular-focus-region-bounds-apply")
                        if (editFirst) {
                            touchTag("regular-focus-region-revision-slot-1", scroll = true)
                            touchTag("regular-focus-region-revision-bounds", scroll = true)
                            edge(0, "8")
                            touchTag("regular-focus-region-bounds-apply")
                            touchTag("regular-focus-region-revision-preview", scroll = true)
                            waitText("Aligned focus preview · 62 × 63")
                            val priorPreview = (stages() - priorFiles).single()
                            val previewBytes = priorPreview.readBytes()
                            val priority = "regular-focus-region-revision-priority"
                            val stalePriority = requireNotNull(compose.onNodeWithTag(priority).performScrollTo()
                                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                            touchTag("regular-focus-region-revision-slot-2", scroll = true)
                            compose.onNodeWithTag(priority).assertIsNotEnabled()
                            touchTag("regular-focus-region-revision-slot-1", scroll = true)
                            compose.runOnIdle { stalePriority() }
                            compose.onNodeWithTag(priority).assertIsEnabled()
                            compose.onNodeWithTag("regular-focus-region-revision-adopt").assertIsEnabled()
                            assertArrayEquals(previewBytes, priorPreview.readBytes())
                            touchTag(priority, scroll = true)
                            compose.onNodeWithTag(priority).assertIsNotEnabled()
                        }
                        touchTag("regular-focus-region-revision-preview", scroll = true)
                        waitText("Aligned focus preview · 62 × 63")
                        for (id in 1..2) {
                            compose.onNodeWithTag("regular-focus-preview-manual-$id").performScrollTo().assertIsDisplayed()
                        }
                        return (stages() - priorFiles).single()
                    }

                    command("focus_map")
                    val cancelled = appendDonor(editFirst = false).inputStream().use { RegularFocusSource.open(it) }
                    assertEquals(listOf(initial, added), cancelled.recipe.manualRegions)
                    assertEquals(secondHash, cancelled.contribution(4, 21).source.identity.sha256)
                    assertEquals(RegularFocusStack.Decision.MANUAL, cancelled.contribution(16, 21).decision)
                    assertEquals(firstHash, cancelled.contribution(16, 21).source.identity.sha256)
                    touchText("Close")
                    compose.waitUntil(15_000) { stages() == priorFiles }
                    assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                    assertArrayEquals(originalBytes, fixture.read(original.uri))

                    val stage = appendDonor(editFirst = true).readBytes()
                    touchTag("regular-focus-region-revision-adopt", scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val copy = awaitRegular(fixture.store) { it.ownerId != original.ownerId && it.uri != original.uri }
                    assertEquals(original.document, copy.document)
                    assertEquals(null, copy.savedRef)
                    revisedBytes = fixture.read(copy.uri)
                    assertArrayEquals(stage, revisedBytes)
                    assertEquals(4, revisedBytes[5].toInt())
                    val result = RegularFocusSource.open(revisedBytes.inputStream(), copy.precision)
                    assertEquals(retained.inputs, result.recipe.inputs)
                    assertEquals(retained.referenceSha256, result.recipe.referenceSha256)
                    assertEquals(retained.crop, result.recipe.crop)
                    assertEquals(listOf(added, edited), result.recipe.manualRegions)
                    assertEquals(34 * 63, result.count(RegularFocusStack.Decision.MANUAL))
                    for ((x, donor) in listOf(10 to secondHash, 16 to secondHash, 26 to firstHash)) {
                        assertEquals(RegularFocusStack.Decision.MANUAL, result.contribution(x, 21).decision)
                        assertEquals(donor, result.contribution(x, 21).source.identity.sha256)
                    }
                    assertNotEquals(RegularFocusStack.Decision.MANUAL, result.contribution(4, 21).decision)
                    val parked = (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.drafts
                        .single { it.ref.id == originalRef.id }.ref
                    assertEquals(original, (runBlocking { fixture.store.load(parked) } as NativeWorkResult.Ok).value.state.regular)

                    command("export")
                    assertArrayEquals(marker, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    assertEquals(listOf(srgb(scene(16, 22), 65_535), srgb(scene(26, 22) + .07f, 65_535)),
                        pngSamples(fixture.read(output)))
                    save(revisedName)
                    revised = awaitRegular(fixture.store) { it.ownerId == copy.ownerId && it.savedRef != null }
                }
                mount(fixture) {
                    openNamed(revisedName)
                    val restored = awaitRegular(fixture.store) {
                        it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.uri == revised.uri
                    }
                    val reopenedBytes = fixture.read(restored.uri)
                    assertArrayEquals(revisedBytes, reopenedBytes)
                    val reopened = RegularFocusSource.open(reopenedBytes.inputStream(), restored.precision)
                    assertEquals(listOf(added, edited), reopened.recipe.manualRegions)
                    assertEquals(secondHash, reopened.contribution(16, 21).source.identity.sha256)
                    waitText("Focus stack · Source map retained")
                    command("focus_map")
                    for (id in 1..2) {
                        compose.onNodeWithTag("regular-focus-manual-map-$id").performScrollTo().assertIsDisplayed()
                    }
                    touchText("Close")
                    openNamed(originalName)
                    val previous = awaitRegular(fixture.store) { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(originalBytes, fixture.read(previous.uri))
                }
                assertArrayEquals(firstBytes, fixture.read(first))
                assertArrayEquals(secondBytes, fixture.read(second))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
            inputs.deleteRecursively()
        }
    }

    @Test fun savedFocusExposureRevisesOnlyTheSelectedDonorAndKeepsTheNamedOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }

        try {
            RegularDngWorkspace(context).use { fixture ->
                val firstBytes = source(true, 0, 0)
                val secondBytes = source(false, 2, -1)
                val first = fixture.png("focus-reference", firstBytes)
                val second = fixture.png("focus-exposure-donor", secondBytes)
                val sentinel = byteArrayOf(17, 23, 69)
                val beforeOutput = fixture.png("focus-exposure-before", sentinel)
                val afterOutput = fixture.png("focus-exposure-after", sentinel)
                val alignedOutput = fixture.png("focus-alignment-after", sentinel)
                val reference = sha(firstBytes)
                val donor = sha(secondBytes)
                val originalName = "Focus before donor exposure"
                val revisedName = "Focus with darker donor"
                val alignedName = "Focus with revised alignment"
                lateinit var original: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                lateinit var beforeSamples: List<Int>
                mount(fixture) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, listOf(first, second))
                    configureManualRegion()
                    buildPreview()
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    compose.onNodeWithContentDescription("Adjust Exposure")
                        .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-.5f)) }
                    awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.document.grade.exposure == -.5f }
                    compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                    val restored = awaitRegular(fixture.store) {
                        it.ownerId == accepted.ownerId && it.document == EditDocument() && it.history.redo.isNotEmpty()
                    }
                    save(originalName)
                    original = awaitRegular(fixture.store) { it.ownerId == restored.ownerId && it.savedRef != null }
                    assertEquals(restored.history, original.history)
                    originalBytes = fixture.read(original.uri)
                    val retained = RegularFocusSource.open(originalBytes.inputStream(), original.precision).recipe
                    assertEquals(2, originalBytes[5].toInt())
                    assertEquals(reference, retained.referenceSha256)
                    assertEquals(donor, retained.manualRegion?.sourceSha256)
                    val index = retained.inputs.indexOfFirst { it.identity.sha256 == donor }
                    val referenceIndex = retained.inputs.indexOfFirst { it.identity.sha256 == reference }
                    assertTrue(index >= 0 && referenceIndex >= 0)
                    val prior = requireNotNull(
                        (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.active
                    ).ref

                    command("export")
                    assertArrayEquals(sentinel, fixture.read(beforeOutput))
                    deliver(pickers, Pick.PNG, beforeOutput)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    beforeSamples = pngSamples(fixture.read(beforeOutput))
                    assertEquals(listOf(srgb(scene(16, 22), 65_535), srgb(scene(26, 22) + .07f, 65_535)), beforeSamples)

                    val kept = stages()
                    val adoptTag = "regular-focus-exposure-revision-adopt"
                    fun preview(): File {
                        command("focus_map")
                        compose.onNodeWithTag("regular-focus-exposure-revise-$referenceIndex").assertDoesNotExist()
                        touchTag("regular-focus-exposure-revise-$index", scroll = true)
                        compose.onNodeWithTag("regular-focus-exposure-slider").performScrollTo().assertIsDisplayed()
                            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-1f)) }
                        compose.onNodeWithText("-1.00 EV").assertIsDisplayed()
                        touchTag("regular-focus-exposure-apply")
                        waitText("Aligned focus preview · 62 × 63")
                        compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                        return (stages() - kept).single()
                    }

                    preview()
                    val staleAdopt = requireNotNull(compose.onNodeWithTag(adoptTag).performScrollTo()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    val discard = requireNotNull(compose.onNodeWithText("Discard revision", substring = false)
                        .performScrollTo().assertIsDisplayed().assertIsEnabled()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    compose.runOnIdle {
                        assertTrue(discard())
                        staleAdopt()
                    }
                    compose.waitUntil(15_000) { stages() == kept }
                    assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                    assertArrayEquals(originalBytes, fixture.read(original.uri))
                    compose.onNodeWithTag("regular-focus-exposure-revision").assertDoesNotExist()
                    compose.onNodeWithTag("regular-focus-map").assertIsDisplayed()
                    touchText("Close")

                    preview()
                    try {
                        val changed = changedIntent(secondBytes)
                        requireNotNull(context.contentResolver.openOutputStream(second, "wt")).use { it.write(changed) }
                        assertArrayEquals(changed, fixture.read(second))
                        touchTag(adoptTag, scroll = true)
                        waitText("A retained focus photo changed or became unavailable. Your focus stack is unchanged.")
                        touchText("OK")
                        compose.waitUntil(15_000) { stages() == kept }
                        assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                    } finally {
                        requireNotNull(context.contentResolver.openOutputStream(second, "wt")).use { it.write(secondBytes) }
                    }

                    val stage = preview().readBytes()
                    touchTag(adoptTag, scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val copy = awaitRegular(fixture.store) { it.ownerId != original.ownerId && it.uri != original.uri }
                    assertEquals(original.document, copy.document)
                    assertEquals(null, copy.savedRef)
                    revisedBytes = fixture.read(copy.uri)
                    assertArrayEquals(stage, revisedBytes)
                    assertEquals(3, revisedBytes[5].toInt())
                    val result = RegularFocusSource.open(revisedBytes.inputStream(), copy.precision)
                    assertEquals(retained.crop, result.recipe.crop)
                    assertEquals(reference, result.recipe.referenceSha256)
                    assertEquals(retained.manualRegions, result.recipe.manualRegions)
                    assertEquals(retained.inputs.map {
                        if (it.identity.sha256 == donor) it.copy(exposureQuarterStops = -4) else it
                    }, result.recipe.inputs)
                    assertEquals(RegularFocusStack.Decision.MANUAL, result.contribution(16, 21).decision)
                    assertEquals(donor, result.contribution(16, 21).source.identity.sha256)
                    assertEquals(reference, result.contribution(26, 21).source.identity.sha256)
                    val parked = (runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.drafts
                        .single { it.ref.id == prior.id }.ref
                    assertEquals(original, (runBlocking { fixture.store.load(parked) } as NativeWorkResult.Ok).value.state.regular)

                    save(revisedName)
                    revised = awaitRegular(fixture.store) { it.ownerId == copy.ownerId && it.savedRef != null }
                }

                mount(fixture) { pickers ->
                    openNamed(revisedName)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.uri == revised.uri
                    }
                    assertArrayEquals(revisedBytes, fixture.read(reopened.uri))
                    command("focus_map")
                    compose.onNodeWithText(donor.take(8) + " · Exposure -1.00 EV", substring = true)
                        .performScrollTo().assertIsDisplayed()
                    touchText("Close")
                    command("export")
                    assertArrayEquals(sentinel, fixture.read(afterOutput))
                    deliver(pickers, Pick.PNG, afterOutput)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val after = pngSamples(fixture.read(afterOutput))
                    assertTrue(abs(after[0] - srgb(scene(16, 22) * .5f, 65_535)) <= 1)
                    assertTrue(after[0] < beforeSamples[0])
                    assertEquals(beforeSamples[1], after[1])

                    val retained = RegularFocusSource.open(revisedBytes.inputStream(), reopened.precision).recipe
                    val donorIndex = retained.inputs.indexOfFirst { it.identity.sha256 == donor }
                    val referenceIndex = retained.inputs.indexOfFirst { it.identity.sha256 == reference }
                    assertEquals(RegularHdrAlignment.Offset(2, -1), retained.inputs[donorIndex].offset)
                    val kept = stages()
                    command("focus_map")
                    compose.onNodeWithTag("regular-focus-alignment-revise-$referenceIndex").assertDoesNotExist()
                    touchTag("regular-focus-alignment-revise-$donorIndex", scroll = true)
                    waitText("X offset: 2 px")
                    waitText("Y offset: -1 px")
                    val previewTag = "regular-focus-alignment-preview"
                    touchTag("regular-focus-alignment-x-plus", scroll = true)
                    waitText("X offset: 3 px")
                    waitText("This alignment would leave part of the saved crop uncovered.")
                    compose.onNodeWithTag(previewTag).assertIsNotEnabled()
                    assertEquals(kept, stages())
                    assertEquals(reopened, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })

                    touchTag("regular-focus-alignment-x-minus", scroll = true)
                    touchTag("regular-focus-alignment-x-minus", scroll = true)
                    waitText("X offset: 1 px")
                    val retiredAxis = requireNotNull(compose.onNodeWithTag("regular-focus-alignment-x-plus")
                        .performScrollTo().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    val retiredPreview = requireNotNull(compose.onNodeWithTag(previewTag)
                        .performScrollTo().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    touchTag("regular-focus-alignment-x-plus", scroll = true)
                    waitText("X offset: 2 px")
                    touchTag("regular-focus-alignment-x-minus", scroll = true)
                    waitText("X offset: 1 px")
                    compose.runOnIdle { retiredAxis() }
                    compose.onNodeWithText("X offset: 1 px").performScrollTo().assertIsDisplayed()
                    compose.runOnIdle { retiredPreview() }
                    compose.onNodeWithTag("regular-focus-alignment").assertIsDisplayed()
                    compose.onNodeWithTag("regular-focus-alignment-revision").assertDoesNotExist()
                    assertEquals(kept, stages())
                    assertEquals(reopened, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })

                    touchTag(previewTag, scroll = true)
                    waitText("Aligned focus preview · 62 × 63")
                    compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                    val alignedStage = (stages() - kept).single().readBytes()
                    touchTag("regular-focus-alignment-revision-adopt", scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val alignedCopy = awaitRegular(fixture.store) {
                        it.ownerId != reopened.ownerId && it.uri != reopened.uri
                    }
                    assertEquals(reopened.document, alignedCopy.document)
                    assertEquals(null, alignedCopy.savedRef)
                    val alignedBytes = fixture.read(alignedCopy.uri)
                    assertArrayEquals(alignedStage, alignedBytes)
                    assertEquals(5, alignedBytes[5].toInt())
                    val alignedSource = RegularFocusSource.open(alignedBytes.inputStream(), alignedCopy.precision)
                    assertEquals(retained.crop, alignedSource.recipe.crop)
                    assertEquals(reference, alignedSource.recipe.referenceSha256)
                    assertEquals(retained.manualRegions, alignedSource.recipe.manualRegions)
                    assertEquals(retained.inputs.map {
                        if (it.identity.sha256 == donor) it.copy(offset = RegularHdrAlignment.Offset(1, -1)) else it
                    }, alignedSource.recipe.inputs)
                    assertEquals(RegularFocusStack.Decision.MANUAL, alignedSource.contribution(16, 21).decision)
                    assertEquals(donor, alignedSource.contribution(16, 21).source.identity.sha256)
                    assertEquals(reference, alignedSource.contribution(26, 21).source.identity.sha256)

                    save(alignedName)
                    val namedAlignment = awaitRegular(fixture.store) {
                        it.ownerId == alignedCopy.ownerId && it.savedRef != null
                    }
                    openNamed(alignedName)
                    val reopenedAlignment = awaitRegular(fixture.store) {
                        it.ownerId != namedAlignment.ownerId && it.savedRef == namedAlignment.savedRef &&
                            it.uri == namedAlignment.uri
                    }
                    assertArrayEquals(alignedBytes, fixture.read(reopenedAlignment.uri))
                    command("export")
                    assertArrayEquals(sentinel, fixture.read(alignedOutput))
                    deliver(pickers, Pick.PNG, alignedOutput)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val aligned = pngSamples(fixture.read(alignedOutput))
                    assertTrue(abs(aligned[0] - srgb(scene(15, 22) * .5f, 65_535)) <= 1)
                    assertNotEquals(after[0], aligned[0])
                    assertEquals(after[1], aligned[1])

                    val alignmentIdentity = requireNotNull(reopenedAlignment.precision)
                    val packageRecipe = RegularPortablePhotoRecipe(
                        reopenedAlignment.document, reopenedAlignment.reset, reopenedAlignment.history,
                        RegularPrecisionFormat.FOCUS_FLOAT, alignmentIdentity.width, alignmentIdentity.height
                    )
                    val alignmentPackage = fixture.photoPackage("retained-focus-crop")
                    val packageOriginal = RegularPortablePhotoFile.Fingerprint(alignmentIdentity.sha256, alignmentIdentity.byteLength)
                    RegularPortablePhotoFile.create(context, reopenedAlignment.uri, packageRecipe, packageOriginal) {}.use {
                        it.write(context, alignmentPackage) {}
                    }
                    RegularPortablePhotoFile.open(context, alignmentPackage) {}.use { imported ->
                        assertEquals(packageRecipe, imported.recipe)
                        val importedBytes = fixture.read(imported.uri)
                        assertEquals(5, importedBytes[5].toInt())
                        val restored = RegularFocusSource.open(importedBytes.inputStream(), imported.precision)
                        val originalRecipe = alignedSource.recipe
                        assertEquals(originalRecipe.crop, restored.recipe.crop)
                        assertEquals(originalRecipe.referenceSha256, restored.recipe.referenceSha256)
                        assertEquals(originalRecipe.manualRegions, restored.recipe.manualRegions)
                        assertEquals(originalRecipe.inputs.size, restored.recipe.inputs.size)
                        val restoredInputs = originalRecipe.inputs.zip(restored.recipe.inputs)
                            .map { (originalInput, restoredInput) -> originalInput.copy(uri = restoredInput.uri) }
                        assertEquals(restoredInputs, restored.recipe.inputs)
                        val expectedRow = FloatArray(alignmentIdentity.width * 3)
                        val actualRow = FloatArray(expectedRow.size)
                        for (y in 0 until alignmentIdentity.height) {
                            alignedSource.copyRow(y, expectedRow)
                            restored.copyRow(y, actualRow)
                            assertArrayEquals(expectedRow, actualRow, 0f)
                            for (x in 0 until alignmentIdentity.width) {
                                val expected = alignedSource.contribution(x, y)
                                val actual = restored.contribution(x, y)
                                assertEquals(expected.decision, actual.decision)
                                assertEquals(expected.source.identity, actual.source.identity)
                            }
                        }
                        val expectedOriginals = mapOf(sha(firstBytes) to firstBytes, sha(secondBytes) to secondBytes)
                        for (input in restored.recipe.inputs) {
                            val expectedBytes = requireNotNull(expectedOriginals[input.identity.sha256])
                            assertArrayEquals(expectedBytes, fixture.read(Uri.parse(input.uri)))
                        }
                    }

                    openNamed(revisedName)
                    val previousExposure = awaitRegular(fixture.store) { it.savedRef == revised.savedRef && it.uri == revised.uri }
                    assertArrayEquals(revisedBytes, fixture.read(previousExposure.uri))
                    openNamed(originalName)
                    val previous = awaitRegular(fixture.store) { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(originalBytes, fixture.read(previous.uri))
                }
                assertArrayEquals(firstBytes, fixture.read(first))
                assertArrayEquals(secondBytes, fixture.read(second))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
        }
    }

    @Test fun savedFocusAlignsTwoDonorsInOneNamedCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        val originalName = "Focus before alignment"
        val revisedName = "Focus aligned donors"
        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }

        fun photo(dx: Int, dy: Int, reference: Boolean = false): ByteArray = ByteArrayOutputStream().also { bytes ->
            PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
                for (x in 0 until 64) {
                    val detail = if (!reference) 0f else if ((x + y) % 2 == 0) .07f else -.07f
                    repeat(3) { row[x * 3 + it] = scene(x - dx, y - dy) + detail }
                }
            }
        }.toByteArray()

        val originals = listOf(photo(0, 0, reference = true), photo(2, -1), photo(1, -1))
        val (reference, firstHash, secondHash) = originals.map(::sha)
        val firstRegion = RegularFocusStack.ManualRegion(firstHash, RegularFocusStack.Region(0, 0, 25, 63))
        val secondRegion = RegularFocusStack.ManualRegion(secondHash, RegularFocusStack.Region(26, 0, 42, 63), id = 2)
        val regions = listOf(firstRegion, secondRegion)
        val originalOffsets = mapOf(reference to RegularHdrAlignment.Offset(0, 0),
            firstHash to RegularHdrAlignment.Offset(2, -1), secondHash to RegularHdrAlignment.Offset(1, -1))
        val revisedOffsets = originalOffsets + mapOf(
            firstHash to RegularHdrAlignment.Offset(1, -1), secondHash to RegularHdrAlignment.Offset(1, 0))
        val marker = byteArrayOf(19, 11, 68)

        try {
            RegularDngWorkspace(context).use { fixture ->
                val uris = originals.mapIndexed { index, bytes -> fixture.png("focus-align-$index", bytes) }
                val output = fixture.png("focus-align-output", marker)
                lateinit var original: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var beforeBytes: ByteArray
                lateinit var afterBytes: ByteArray

                mount(fixture) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, uris)
                    configureManualRegion()
                    touchTag("regular-focus-region-2", scroll = true)
                    touchTag("regular-focus-region-source-2", scroll = true)
                    listOf("42", "0", "67", "100").forEachIndexed { edge, value ->
                        compose.onNodeWithTag("regular-focus-region-edge-$edge").performScrollTo().performTextReplacement(value)
                    }
                    touchTag("regular-focus-region-apply")
                    waitText("Edit second focus region…")
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 62 × 63")
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    save(originalName)
                    original = awaitRegular(fixture.store) { it.ownerId == accepted.ownerId && it.savedRef?.name == originalName }
                    beforeBytes = fixture.read(original.uri)
                    assertEquals(4, beforeBytes[5].toInt())
                    val before = RegularFocusSource.open(beforeBytes.inputStream(), original.precision)
                    val prior = before.recipe
                    assertEquals(RegularHdrAlignment.Crop(0, 1, 62, 63), prior.crop)
                    assertEquals(regions, prior.manualRegions)
                    assertEquals(originalOffsets, prior.inputs.associate { it.identity.sha256 to it.offset })
                    val firstIndex = prior.inputs.indexOfFirst { it.identity.sha256 == firstHash }
                    val secondIndex = prior.inputs.indexOfFirst { it.identity.sha256 == secondHash }
                    val referenceIndex = prior.inputs.indexOfFirst { it.identity.sha256 == reference }
                    val kept = stages()
                    val preview = "regular-focus-alignment-preview"

                    command("focus_map")
                    compose.onNodeWithTag("regular-focus-alignment-revise-$referenceIndex").assertDoesNotExist()
                    touchTag("regular-focus-alignment-revise-$firstIndex", scroll = true)
                    compose.onNodeWithTag("regular-focus-alignment-source-$referenceIndex").assertDoesNotExist()
                    touchTag("regular-focus-alignment-x-plus", scroll = true)
                    waitText("This alignment would leave part of the saved crop uncovered.")
                    touchTag("regular-focus-alignment-source-$secondIndex", scroll = true)
                    touchTag("regular-focus-alignment-y-plus", scroll = true)
                    waitText("Y offset: 0 px")
                    compose.onNodeWithTag(preview).assertIsNotEnabled()
                    assertEquals(kept, stages())

                    touchTag("regular-focus-alignment-source-$firstIndex", scroll = true)
                    waitText("X offset: 3 px")
                    touchTag("regular-focus-alignment-x-minus", scroll = true)
                    touchTag("regular-focus-alignment-x-minus", scroll = true)
                    waitText("X offset: 1 px")
                    val retiredAxis = requireNotNull(compose.onNodeWithTag("regular-focus-alignment-y-plus")
                        .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    touchTag("regular-focus-alignment-source-$secondIndex", scroll = true)
                    compose.runOnIdle { retiredAxis() }
                    waitText("Y offset: 0 px")
                    assertEquals(original, awaitRegular(fixture.store) { it.ownerId == original.ownerId })
                    touchTag(preview, scroll = true)
                    waitText("Aligned focus preview · 62 × 63")
                    compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                    val stage = (stages() - kept).single().readBytes()

                    touchTag("regular-focus-alignment-revision-adopt", scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val copy = awaitRegular(fixture.store) { it.ownerId != original.ownerId && it.uri != original.uri }
                    assertEquals(original.document, copy.document)
                    assertEquals(null, copy.savedRef)
                    afterBytes = fixture.read(copy.uri)
                    assertArrayEquals(stage, afterBytes)
                    assertEquals(5, afterBytes[5].toInt())
                    val after = RegularFocusSource.open(afterBytes.inputStream(), copy.precision)
                    assertEquals(prior.crop, after.recipe.crop)
                    assertEquals(reference, after.recipe.referenceSha256)
                    assertEquals(regions, after.recipe.manualRegions)
                    assertEquals(prior.inputs.map { it.copy(offset = revisedOffsets.getValue(it.identity.sha256)) },
                        after.recipe.inputs)
                    val beforeRow = FloatArray(prior.crop.width * 3)
                    val afterRow = FloatArray(beforeRow.size)
                    for (y in 0 until prior.crop.height) {
                        before.copyRow(y, beforeRow)
                        after.copyRow(y, afterRow)
                        for (x in 0 until prior.crop.width) {
                            if (regions.any { it.region.contains(x, y) }) continue
                            assertEquals(reference, after.contribution(x, y).source.identity.sha256)
                            for (channel in 0..2) {
                                val at = x * 3 + channel
                                assertEquals(beforeRow[at].toRawBits(), afterRow[at].toRawBits())
                            }
                        }
                    }
                    before.copyRow(21, beforeRow)
                    after.copyRow(21, afterRow)
                    for ((x, donor) in listOf(16 to firstHash, 26 to secondHash)) {
                        val contribution = after.contribution(x, 21)
                        assertEquals(RegularFocusStack.Decision.MANUAL, contribution.decision)
                        assertEquals(donor, contribution.source.identity.sha256)
                        assertNotEquals(beforeRow[x * 3].toRawBits(), afterRow[x * 3].toRawBits())
                    }
                    assertEquals(scene(15, 22), afterRow[16 * 3], .0002f)
                    assertEquals(scene(26, 23), afterRow[26 * 3], .0002f)
                    assertArrayEquals(beforeBytes, fixture.read(original.uri))
                    save(revisedName)
                    revised = awaitRegular(fixture.store) { it.ownerId == copy.ownerId && it.savedRef?.name == revisedName }
                }

                mount(fixture) { pickers ->
                    openNamed(revisedName)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.uri == revised.uri
                    }
                    assertArrayEquals(afterBytes, fixture.read(reopened.uri))
                    command("export")
                    assertArrayEquals(marker, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val expected = listOf(scene(15, 22), scene(26, 23)).map { srgb(it, 65_535) }
                    val samples = pngSamples(fixture.read(output))
                    assertTrue(expected.zip(samples).all { (value, actual) -> abs(value - actual) <= 1 })
                    openNamed(originalName)
                    val previous = awaitRegular(fixture.store) { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(beforeBytes, fixture.read(previous.uri))
                }
                for ((bytes, uri) in originals.zip(uris)) assertArrayEquals(bytes, fixture.read(uri))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
        }
    }

    @Test fun savedFocusRotatesOneCoveredDonorAndReopensNamedAndEmbeddedCopies() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        val originalName = "Focus before rotation"
        val revisedName = "Focus rotated donor"
        val marker = byteArrayOf(37, 19, 59)
        var importedUri: Uri? = null
        val originals = listOf(0, 1, 6).map { offset ->
            ByteArrayOutputStream().also { bytes ->
                PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
                    for (x in 0 until 64) {
                        for (channel in 0..2) row[x * 3 + channel] = scene(x - offset, y - offset) + .025f * channel
                    }
                }
            }.toByteArray()
        }
        val originalByHash = originals.associateBy(::sha)
        val (referenceHash, donorHash, guardHash) = originals.map(::sha)
        val crop = RegularHdrAlignment.Crop(0, 0, 58, 58)
        val regions = listOf(
            RegularFocusStack.ManualRegion(donorHash, RegularFocusStack.Region(0, 0, 24, 58)),
            RegularFocusStack.ManualRegion(referenceHash, RegularFocusStack.Region(29, 0, 50, 58), id = 2)
        )

        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }
        try {
            RegularDngWorkspace(context).use { sender ->
                val uris = originals.mapIndexed { i, bytes -> sender.png("focus-rotation-$i", bytes) }
                val png = sender.png("focus-rotated", marker)
                val archive = sender.photoPackage("focus-rotated")
                lateinit var original: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revised: NativeRegularState
                lateinit var revisedBytes: ByteArray
                mount(sender) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, uris)
                    touchText("Manual", scroll = true)
                    touchTag("regular-focus-create-1-x-plus", scroll = true)
                    touchTag("regular-focus-create-1-y-plus", scroll = true)
                    repeat(6) {
                        touchTag("regular-focus-create-2-x-plus", scroll = true)
                        touchTag("regular-focus-create-2-y-plus", scroll = true)
                    }
                    configureManualRegion()
                    touchTag("regular-focus-region-2", scroll = true)
                    touchTag("regular-focus-region-source-0", scroll = true)
                    listOf("50", "0", "85", "100").forEachIndexed { edge, value ->
                        compose.onNodeWithTag("regular-focus-region-edge-$edge").performScrollTo().performTextReplacement(value)
                    }
                    touchTag("regular-focus-region-apply")
                    waitText("Edit second focus region…")
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 58 × 58")
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(sender.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    save(originalName)
                    original = awaitRegular(sender.store) { it.ownerId == accepted.ownerId && it.savedRef?.name == originalName }
                    originalBytes = sender.read(original.uri)
                }

                assertEquals(4, originalBytes[5].toInt())
                val before = RegularFocusSource.open(originalBytes.inputStream(), original.precision)
                assertEquals(crop, before.recipe.crop)
                assertEquals(referenceHash, before.recipe.referenceSha256)
                assertEquals(regions, before.recipe.manualRegions)
                assertEquals(mapOf(referenceHash to RegularHdrAlignment.Offset(0, 0),
                    donorHash to RegularHdrAlignment.Offset(1, 1), guardHash to RegularHdrAlignment.Offset(6, 6)),
                    before.recipe.inputs.associate { it.identity.sha256 to it.offset })
                val donorIndex = before.recipe.inputs.indexOfFirst { it.identity.sha256 == donorHash }
                val referenceIndex = before.recipe.inputs.indexOfFirst { it.identity.sha256 == referenceHash }
                val preview = "regular-focus-alignment-preview"
                val plus = "regular-focus-alignment-rotation-plus"
                val minus = "regular-focus-alignment-rotation-minus"
                val adopt = "regular-focus-alignment-revision-adopt"
                mount(sender) {
                    openNamed(originalName)
                    val reopened = awaitRegular(sender.store) {
                        it.ownerId != original.ownerId && it.savedRef == original.savedRef && it.uri == original.uri
                    }
                    command("focus_map")
                    compose.onNodeWithTag("regular-focus-alignment-revise-$referenceIndex").assertDoesNotExist()
                    val kept = stages()
                    fun startRotation() {
                        touchTag("regular-focus-alignment-revise-$donorIndex", scroll = true)
                        waitText("Rotation: 0.00°")
                    }
                    startRotation()
                    repeat(8) { touchTag(plus, scroll = true) }
                    waitText("Rotation: 2.00°")
                    waitText("This alignment would leave part of the saved crop uncovered.")
                    compose.onNodeWithTag(preview).performScrollTo().assertIsNotEnabled()
                    assertEquals(kept, stages())
                    assertEquals(reopened, awaitRegular(sender.store) { it.ownerId == reopened.ownerId })

                    repeat(4) { touchTag(minus, scroll = true) }
                    waitText("Rotation: 1.00°")
                    touchTag(preview, scroll = true)
                    waitText("Aligned focus preview · 58 × 58")
                    compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                    val canceled = requireNotNull(compose.onNodeWithTag(adopt).performScrollTo()
                        .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    val close = requireNotNull(compose.onNodeWithText("Close").fetchSemanticsNode()
                        .config[SemanticsActions.OnClick].action)
                    compose.runOnIdle {
                        close()
                        canceled()
                    }
                    compose.waitUntil(15_000L) { stages() == kept }
                    assertEquals(reopened, awaitRegular(sender.store) { it.ownerId == reopened.ownerId })
                    assertArrayEquals(originalBytes, sender.read(original.uri))

                    startRotation()
                    repeat(4) { touchTag(plus, scroll = true) }
                    touchTag(preview, scroll = true)
                    waitText("Aligned focus preview · 58 × 58")
                    compose.onNodeWithTag(adopt).performScrollTo().assertIsEnabled()
                    val staged = (stages() - kept).single().readBytes()
                    touchTag(adopt, scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val copy = awaitRegular(sender.store) { it.ownerId != reopened.ownerId && it.uri != reopened.uri }
                    assertEquals(null, copy.savedRef)
                    assertEquals(reopened.document, copy.document)
                    revisedBytes = sender.read(copy.uri)
                    assertArrayEquals(staged, revisedBytes)
                    assertEquals(8, revisedBytes[5].toInt())
                    assertArrayEquals(originalBytes, sender.read(original.uri))
                    save(revisedName)
                    revised = awaitRegular(sender.store) { it.ownerId == copy.ownerId && it.savedRef?.name == revisedName }
                }

                val expected = RegularFocusSource.open(revisedBytes.inputStream(), revised.precision)
                val uncovered = focusMasterWithUncoveredDonor(revisedBytes, donorHash)
                val failure = runCatching { RegularFocusSource.open(uncovered.inputStream()) }.exceptionOrNull()
                assertEquals("The focus inputs do not cover the saved crop.", failure?.message)
                assertEquals(crop, expected.recipe.crop)
                assertEquals(referenceHash, expected.recipe.referenceSha256)
                assertEquals(regions, expected.recipe.manualRegions)
                assertEquals(before.recipe.inputs.map {
                    if (it.identity.sha256 == donorHash) it.copy(angleQuarterDegrees = 4) else it
                }, expected.recipe.inputs)
                for ((x, hash) in listOf(17 to donorHash, 18 to donorHash, 34 to referenceHash)) {
                    assertEquals(RegularFocusStack.Decision.MANUAL, expected.contribution(x, 21).decision)
                    assertEquals(hash, expected.contribution(x, 21).source.identity.sha256)
                }

                sender.withEditor(compose) { editor ->
                    editor.openProject(originalName, restoredPhoto = true)
                    val prior = editor.awaitRegular { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(originalBytes, sender.read(prior.uri))
                    editor.openProject(revisedName, scrollToCommand = true)
                    val reopened = editor.awaitRegular {
                        it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.uri == revised.uri
                    }
                    assertArrayEquals(revisedBytes, sender.read(reopened.uri))
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(png) { assertArrayEquals(marker, sender.read(png)) }
                    editor.waitText("Saved 58 × 58 · 16-bit PNG", substring = true)
                    editor.sendPhotoPackage(archive)
                    editor.waitText("Photo package saved")
                }
                val output = sender.read(png)
                assertRotatedFocusPng(output, originals[0], originals[1])
                val packageBytes = sender.read(archive)
                val magic = "GZREGULAR-PHOTO-5\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, packageBytes.copyOfRange(0, magic.size))

                RegularDngWorkspace(context).use { receiver ->
                    val portablePng = receiver.png("focus-rotated-rebound", marker)
                    receiver.withEditor(compose) { editor ->
                        editor.openPhotoPackage(archive)
                        editor.waitText("Photo package opened")
                        val imported = editor.awaitRegular {
                            it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT &&
                                it.uri.authority == context.packageName + ".nativework"
                        }
                        importedUri = imported.uri
                        assertNotEquals(revised.ownerId, imported.ownerId)
                        assertEquals(revised.document, imported.document)
                        val restoredBytes = receiver.read(imported.uri)
                        assertEquals(8, restoredBytes[5].toInt())
                        val restored = RegularFocusSource.open(restoredBytes.inputStream(), imported.precision)
                        assertEquals(crop, restored.recipe.crop)
                        assertEquals(referenceHash, restored.recipe.referenceSha256)
                        assertEquals(regions, restored.recipe.manualRegions)
                        assertEquals(expected.recipe.inputs,
                            restored.recipe.inputs.zip(expected.recipe.inputs).map { (actual, written) -> actual.copy(uri = written.uri) })
                        for (input in restored.recipe.inputs) {
                            assertTrue(input.uri !in uris.map(Uri::toString))
                            assertArrayEquals(originalByHash.getValue(input.identity.sha256), receiver.read(Uri.parse(input.uri)))
                        }
                        val expectedRow = FloatArray(crop.width * 3)
                        val restoredRow = FloatArray(expectedRow.size)
                        for (y in 0 until crop.height) {
                            expected.copyRow(y, expectedRow)
                            restored.copyRow(y, restoredRow)
                            assertArrayEquals(expectedRow, restoredRow, 0f)
                            for (x in 0 until crop.width) {
                                val originalWinner = expected.contribution(x, y)
                                val reboundWinner = restored.contribution(x, y)
                                assertEquals(originalWinner.source.identity, reboundWinner.source.identity)
                                assertEquals(originalWinner.decision, reboundWinner.decision)
                            }
                        }
                        editor.openMountedPhotoOption("Export image…")
                        editor.deliverPngExport(portablePng) { assertArrayEquals(marker, receiver.read(portablePng)) }
                        editor.waitText("Saved 58 × 58 · 16-bit PNG", substring = true)
                    }
                    assertArrayEquals(output, receiver.read(portablePng))
                }
                assertArrayEquals(packageBytes, sender.read(archive))
                assertArrayEquals(originalBytes, sender.read(original.uri))
                for ((bytes, uri) in originals.zip(uris)) assertArrayEquals(bytes, sender.read(uri))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
            importedUri?.let { uri ->
                val path = uri.pathSegments
                check(uri.authority == context.packageName + ".nativework" && path.size == 3 &&
                    path.first() == "regular-package-sources" && path.last() == "original.photo")
                val id = UUID.fromString(path[1]).toString()
                check(id == path[1])
                val folder = File(context.filesDir, "regular-package-sources-v1/$id")
                val files = requireNotNull(folder.listFiles())
                val names = setOf("original.photo", "original.sha256", "managed.format") +
                    originalByHash.keys.map { it + ".focus-input" }
                assertEquals(names, files.map { it.name }.toSet())
                files.forEach { assertTrue(it.delete()) }
                assertTrue(folder.delete())
            }
        }
    }

    private fun focusMasterWithUncoveredDonor(bytes: ByteArray, donorHash: String): ByteArray {
        val changed = bytes.copyOf()
        DataInputStream(bytes.inputStream()).use { wire ->
            assertEquals(0x475a4653, wire.readInt())
            assertEquals(8, wire.readUnsignedShort())
            repeat(4) { wire.readInt() }
            wire.readUnsignedByte()
            repeat(wire.readUnsignedByte()) {
                wire.readUTF()
                val sha = wire.readUTF()
                wire.readLong()
                wire.readInt()
                wire.readInt()
                // The signed X/Y/exposure, format and profile bytes precede each donor angle.
                repeat(5) { wire.readByte() }
                val angleIndex = bytes.size - wire.available()
                val angle = wire.readByte().toInt()
                if (sha == donorHash) {
                    assertEquals(4, angle)
                    changed[angleIndex] = 8
                    return changed
                }
            }
        }
        error("The rotated donor is missing from the native fixture.")
    }

    private fun assertRotatedFocusPng(bytes: ByteArray, reference: ByteArray, donor: ByteArray) {
        val output = focusPng16Row(bytes, 58, 58, 21)
        val control = focusPng16Row(reference, 64, 64, 21)
        val donorTop = focusPng16Row(donor, 64, 64, 22)
        val donorBottom = focusPng16Row(donor, 64, 64, 23)
        fun linear(code: Int): Double {
            val value = code / 65_535.0
            return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
        }

        // These inverse source coordinates were calculated from the 64 × 64 donor center, +1° and (+1,+1).
        val points = listOf(17.836258254234526 to 22.23705438291761, 18.836105949390916 to 22.219601976480327)
        for ((i, point) in points.withIndex()) {
            val (sx, sy) = point
            val x0 = sx.toInt()
            val fx = sx - x0
            val fy = sy - 22
            for (channel in 0..2) {
                val a = linear(focusPngSample(donorTop, x0, channel))
                val b = linear(focusPngSample(donorTop, x0 + 1, channel))
                val c = linear(focusPngSample(donorBottom, x0, channel))
                val d = linear(focusPngSample(donorBottom, x0 + 1, channel))
                val bilinear = a * (1 - fx) * (1 - fy) + b * fx * (1 - fy) + c * (1 - fx) * fy + d * fx * fy
                val got = focusPngSample(output, 17 + i, channel)
                assertTrue(abs(srgb(bilinear.toFloat(), 65_535) - got) <= 1)
                assertNotEquals(focusPngSample(donorTop, 18 + i, channel), got)
            }
        }
        for (channel in 0..2) assertEquals(focusPngSample(control, 34, channel), focusPngSample(output, 34, channel))
    }

    @Test fun savedFocusCanExcludeOneUnassignedDonorAndReopenBothNamedStacks() =
        verifySavedFocusExclusion(clearAssignedRegions = false)

    @Test fun savedFocusCanExcludeAnAssignedDonorAndClearOnlyItsManualRegions() =
        verifySavedFocusExclusion(clearAssignedRegions = true)

    private fun verifySavedFocusExclusion(clearAssignedRegions: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-focus-v1")
        fun stages() = nativeRoot.listFiles().orEmpty().filter { it.extension == "gzfocus" }.toSet()
        val inherited = stages()
        val originalName = "Focus before exclusion"
        val copyName = "Focus without one donor"
        val previewTag = "regular-focus-exclusion-revision"
        val sentinel = byteArrayOf(43, 19, 75)

        fun save(name: String) {
            command("save")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            touchText("Save")
            waitText("Project saved on your phone")
        }

        fun source(dx: Int, dy: Int, bias: Float = 0f, sharpBand: Boolean = false) =
            ByteArrayOutputStream().also { bytes ->
                PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
                    for (x in 0 until 64) {
                        val sx = x - dx
                        val sy = y - dy
                        val detail = if (!sharpBand || sx !in 24..43) 0f else if ((sx + sy) % 2 == 0) .07f else -.07f
                        val pixel = scene(sx, sy) + bias + detail
                        repeat(3) { row[x * 3 + it] = pixel }
                    }
                }
            }.toByteArray()

        val originals = listOf(source(0, 0), source(2, -1, bias = .025f), source(1, -1, sharpBand = true))
        val (referenceHash, retainedHash, excludedHash) = originals.map(::sha)
        val retainedRegion = RegularFocusStack.ManualRegion(
            retainedHash, RegularFocusStack.Region(0, 0, 25, 63), id = if (clearAssignedRegions) 2 else 1
        )
        val removedRegion = RegularFocusStack.ManualRegion(excludedHash, RegularFocusStack.Region(26, 0, 42, 63))
        val originalRegions = if (clearAssignedRegions) listOf(removedRegion, retainedRegion) else listOf(retainedRegion)
        val offsets = mapOf(
            referenceHash to RegularHdrAlignment.Offset(0, 0),
            retainedHash to RegularHdrAlignment.Offset(2, -1),
            excludedHash to RegularHdrAlignment.Offset(1, -1)
        )

        try {
            RegularDngWorkspace(context).use { fixture ->
                val uris = originals.mapIndexed { index, bytes -> fixture.png("focus-exclusion-$index", bytes) }
                val output = fixture.png("focus-exclusion-output", sentinel)
                lateinit var original: NativeRegularState
                lateinit var savedCopy: NativeRegularState
                lateinit var copyBytes: ByteArray
                mount(fixture) { pickers ->
                    command("open_focus")
                    touchText("Choose focus photos…", scroll = true)
                    deliver(pickers, Pick.BRACKET, uris)
                    touchText("Manual", scroll = true)
                    repeat(2) { touchTag("regular-focus-create-1-x-plus", scroll = true) }
                    touchTag("regular-focus-create-1-y-minus", scroll = true)
                    touchTag("regular-focus-create-2-x-plus", scroll = true)
                    touchTag("regular-focus-create-2-y-minus", scroll = true)
                    if (clearAssignedRegions) {
                        fun assignRegion(tag: String, index: Int, left: String, right: String) {
                            touchTag(tag, scroll = true)
                            touchTag("regular-focus-region-source-$index", scroll = true)
                            listOf(left, "0", right, "100").forEachIndexed { edge, value ->
                                compose.onNodeWithTag("regular-focus-region-edge-$edge")
                                    .performScrollTo().performTextReplacement(value)
                            }
                            touchTag("regular-focus-region-apply")
                        }
                        assignRegion("regular-focus-region", 2, "42", "67")
                        waitText("Edit focus region…")
                        assignRegion("regular-focus-region-2", 1, "0", "40")
                        waitText("Edit second focus region…")
                    } else {
                        configureManualRegion()
                    }
                    touchTag("regular-focus-preview-build")
                    waitText("Aligned focus preview · 62 × 63")
                    touchTag("regular-focus-stack-submit")
                    val accepted = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    waitText("Focus stack · Source map retained")
                    save(originalName)
                    original = awaitRegular(fixture.store) {
                        it.ownerId == accepted.ownerId && it.savedRef?.name == originalName
                    }
                }

                val originalBytes = fixture.read(original.uri)
                val stack = RegularFocusSource.open(originalBytes.inputStream(), original.precision)
                val recipe = stack.recipe
                assertEquals(RegularHdrAlignment.Crop(0, 1, 62, 63), recipe.crop)
                assertEquals(referenceHash, recipe.referenceSha256)
                assertEquals(originalRegions, recipe.manualRegions)
                assertEquals(offsets, recipe.inputs.associate { it.identity.sha256 to it.offset })
                val originalDonor = stack.contribution(26, 21)
                assertEquals(if (clearAssignedRegions) RegularFocusStack.Decision.MANUAL
                    else RegularFocusStack.Decision.SHARPEST, originalDonor.decision)
                assertEquals(excludedHash, originalDonor.source.identity.sha256)
                val originalRow = FloatArray(recipe.crop.width * 3)
                stack.copyRow(21, originalRow)
                assertEquals(scene(26, 22) + .07f, originalRow[26 * 3], .0002f)

                mount(fixture) {
                    openNamed(originalName)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != original.ownerId && it.savedRef == original.savedRef && it.uri == original.uri
                    }
                    assertArrayEquals(originalBytes, fixture.read(reopened.uri))
                    val existingStages = stages()
                    command("focus_map")
                    fun excludeTag(hash: String, assigned: Boolean = false): String {
                        val prefix = if (assigned) "regular-focus-assigned-exclusion-revise" else "regular-focus-exclusion-revise"
                        return "$prefix-${recipe.inputs.indexOfFirst { it.identity.sha256 == hash }}"
                    }
                    compose.onNodeWithTag(excludeTag(referenceHash)).assertDoesNotExist()
                    compose.onNodeWithTag(excludeTag(referenceHash, assigned = true)).assertDoesNotExist()
                    compose.onNodeWithTag(excludeTag(retainedHash)).assertDoesNotExist()
                    fun showExclusionPreview() {
                        touchTag(excludeTag(excludedHash, assigned = clearAssignedRegions), scroll = true)
                        compose.onNodeWithTag(previewTag).assertIsDisplayed()
                        waitText("Aligned focus preview · 62 × 63")
                        if (clearAssignedRegions) {
                            val photoNumber = recipe.inputs.indexOfFirst { it.identity.sha256 == excludedHash } + 1
                            waitText("Exclude Focus photo $photoNumber and clear its manual regions in this copy. " +
                                "The original stack stays available.")
                        }
                        compose.onNodeWithTag("regular-focus-preview-composite").performScrollTo().assertIsDisplayed()
                    }
                    if (clearAssignedRegions) {
                        compose.onNodeWithTag(excludeTag(excludedHash)).assertDoesNotExist()
                        showExclusionPreview()
                        val staleAdopt = requireNotNull(compose.onNodeWithTag("$previewTag-adopt").performScrollTo()
                            .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                        val close = requireNotNull(compose.onNodeWithText("Close").fetchSemanticsNode()
                            .config[SemanticsActions.OnClick].action)
                        compose.runOnIdle {
                            close()
                            staleAdopt()
                        }
                        compose.waitUntil(15_000) { stages() == existingStages }
                        assertEquals(reopened, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })
                        assertArrayEquals(originalBytes, fixture.read(reopened.uri))
                        compose.onNodeWithTag("regular-focus-map").assertIsDisplayed()
                    }
                    showExclusionPreview()
                    assertEquals(reopened, awaitRegular(fixture.store) { it.ownerId == reopened.ownerId })
                    assertArrayEquals(originalBytes, fixture.read(reopened.uri))
                    val staged = (stages() - existingStages).single().readBytes()
                    touchTag("$previewTag-adopt", scroll = true)
                    waitText("Revised focus copy opened. Previous focus stack kept in working drafts.")
                    val copy = awaitRegular(fixture.store) { it.ownerId != reopened.ownerId && it.uri != reopened.uri }
                    assertEquals(reopened.document, copy.document)
                    assertEquals(null, copy.savedRef)
                    copyBytes = fixture.read(copy.uri)
                    assertArrayEquals(staged, copyBytes)
                    val revised = RegularFocusSource.open(copyBytes.inputStream(), copy.precision)
                    assertEquals(recipe.crop, revised.recipe.crop)
                    assertEquals(referenceHash, revised.recipe.referenceSha256)
                    assertEquals(listOf(retainedRegion), revised.recipe.manualRegions)
                    assertEquals(recipe.inputs.filterNot { it.identity.sha256 == excludedHash }, revised.recipe.inputs)
                    val protected = revised.contribution(16, 21)
                    assertEquals(RegularFocusStack.Decision.MANUAL, protected.decision)
                    assertEquals(retainedHash, protected.source.identity.sha256)
                    val freed = revised.contribution(26, 21)
                    assertNotEquals(RegularFocusStack.Decision.MANUAL, freed.decision)
                    assertEquals(referenceHash, freed.source.identity.sha256)
                    assertArrayEquals(originalBytes, fixture.read(original.uri))
                    save(copyName)
                    savedCopy = awaitRegular(fixture.store) {
                        it.ownerId == copy.ownerId && it.savedRef?.name == copyName
                    }
                }

                mount(fixture) { pickers ->
                    openNamed(copyName)
                    val copied = awaitRegular(fixture.store) {
                        it.ownerId != savedCopy.ownerId && it.savedRef == savedCopy.savedRef && it.uri == savedCopy.uri
                    }
                    assertArrayEquals(copyBytes, fixture.read(copied.uri))
                    command("export")
                    assertArrayEquals(sentinel, fixture.read(output))
                    deliver(pickers, Pick.PNG, output)
                    waitText("Saved 62 × 63 · 16-bit PNG", substring = true)
                    val samples = pngSamples(fixture.read(output))
                    val expected = listOf(scene(16, 22) + .025f, scene(26, 22)).map { srgb(it, 65_535) }
                    assertTrue(expected.zip(samples).all { (value, actual) -> abs(value - actual) <= 1 })
                    openNamed(originalName)
                    val previous = awaitRegular(fixture.store) { it.savedRef == original.savedRef && it.uri == original.uri }
                    assertArrayEquals(originalBytes, fixture.read(previous.uri))
                }
                for ((bytes, uri) in originals.zip(uris)) assertArrayEquals(bytes, fixture.read(uri))
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
        }
    }

    private fun assertTwoRegionNative(bytes: ByteArray, state: NativeRegularState, first: ByteArray, second: ByteArray) {
        assertEquals(4, bytes[5].toInt())
        val focus = RegularFocusSource.open(bytes.inputStream(), state.precision)
        assertEquals(62, focus.identity.width)
        assertEquals(63, focus.identity.height)
        val expectedRegions = listOf(
            RegularFocusStack.ManualRegion(sha(second), RegularFocusStack.Region(0, 0, 25, 63)),
            RegularFocusStack.ManualRegion(sha(first), RegularFocusStack.Region(12, 0, 42, 63), id = 2)
        )
        assertEquals(expectedRegions, focus.recipe.manualRegions)
        for ((x, hash) in listOf(4 to sha(second), 16 to sha(first), 26 to sha(first))) {
            assertEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(x, 21).decision)
            assertEquals(hash, focus.contribution(x, 21).source.identity.sha256)
        }
        val row = FloatArray(62 * 3)
        focus.copyRow(21, row)
        assertEquals(scene(4, 22), row[4 * 3], .0002f)
        assertEquals(scene(16, 22) + .07f, row[16 * 3], .0002f)
        assertEquals(scene(26, 22) + .07f, row[26 * 3], .0002f)
    }

    private fun assertSingleRegionNative(bytes: ByteArray, state: NativeRegularState, first: ByteArray, second: ByteArray) {
        assertEquals(2, bytes[5].toInt())
        val focus = RegularFocusSource.open(bytes.inputStream(), state.precision)
        assertEquals(62, focus.identity.width)
        assertEquals(63, focus.identity.height)
        assertEquals(RegularFocusStack.Region(0, 0, 25, 63), focus.recipe.manualRegion?.region)
        assertEquals(sha(second), focus.recipe.manualRegion?.sourceSha256)
        assertEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(16, 21).decision)
        assertEquals(sha(first), focus.contribution(26, 21).source.identity.sha256)
        val row = FloatArray(62 * 3)
        focus.copyRow(21, row)
        assertEquals(scene(16, 22), row[16 * 3], .0002f)
        assertEquals(scene(26, 22) + .07f, row[26 * 3], .0002f)
    }

    private fun buildPreview() {
        touchTag("regular-focus-preview-build")
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Aligned focus preview · 62 × 63").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("regular-focus-preview-manual").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Manual region · 0, 0 to 25, 63 px").assertIsDisplayed()
    }

    private fun configureManualRegion() {
        waitText("Set focus region…")
        touchTag("regular-focus-region", scroll = true)
        touchTag("regular-focus-region-source-1", scroll = true)
        listOf("0", "0", "40", "100").forEachIndexed { index, value ->
            compose.onNodeWithTag("regular-focus-region-edge-$index").performScrollTo().performTextReplacement(value)
        }
        touchTag("regular-focus-region-apply")
        waitText("Edit focus region…")
    }

    private fun configureSecondManualRegion() {
        touchTag("regular-focus-region-2", scroll = true)
        touchTag("regular-focus-region-source-0", scroll = true)
        listOf("20", "0", "67", "100").forEachIndexed { index, value ->
            compose.onNodeWithTag("regular-focus-region-edge-$index").performScrollTo().performTextReplacement(value)
        }
        touchTag("regular-focus-region-apply")
        waitText("Edit second focus region…")
    }

    private fun pixel(tag: String, x: Int, y: Int): Int {
        val image = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().captureToImage().toPixelMap()
        val scale = minOf(image.width / 62f, image.height / 63f)
        val px = ((image.width - 62 * scale) / 2f + (x + .5f) * scale).toInt()
        val py = ((image.height - 63 * scale) / 2f + (y + .5f) * scale).toInt()
        return image[px, py].toArgb()
    }

    private fun mount(fixture: RegularDngWorkspace, block: (Pickers) -> Unit) {
        val pickers = Pickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val storage = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int) =
                        fixture.storage.getSharedPreferences(name, Context.MODE_PRIVATE)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides storage, LocalActivityResultRegistryOwner provides pickers) {
                        MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen(recoverStandaloneRegular = true) }
                    }
                }
            }
            block(pickers)
        }
    }

    private fun openNamed(name: String) {
        command("open_project")
        touchText(name, scroll = true)
        touchText("Open project")
    }

    private fun command(tag: String) {
        val options = compose.onNodeWithTag("workspace-options")
        compose.waitUntil(30_000) { options.isDisplayed() }
        touchTag("workspace-options")
        touchTag("workspace-command-$tag", scroll = true)
    }

    private fun touchTag(tag: String, scroll: Boolean = false) {
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touchText(label: String, scroll: Boolean = false) {
        waitText(label)
        val node = compose.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitRegular(store: NativeWorkStore, accept: (NativeRegularState) -> Boolean): NativeRegularState {
        var matched: NativeRegularState? = null
        compose.waitUntil(30_000) {
            matched = runBlocking {
                val active = (store.recover() as NativeWorkResult.Ok).value.active?.ref ?: return@runBlocking null
                when (val result = store.load(active)) {
                    is NativeWorkResult.Ok -> result.value.state.regular?.takeIf(accept)
                    is NativeWorkResult.Failed -> {
                        check(result.reason == NativeWorkFailure.STALE)
                        null
                    }
                }
            }
            matched != null
        }
        return requireNotNull(matched)
    }

    private fun deliver(pickers: Pickers, kind: Pick, result: Any) {
        compose.waitUntil(15_000) { pickers.pending != null }
        compose.runOnIdle {
            val (code, actual) = requireNotNull(pickers.pending)
            assertEquals(kind, actual)
            pickers.pending = null
            val delivered = when (kind) {
                Pick.BRACKET -> pickers.activityResultRegistry.dispatchResult(code, result)
                Pick.PNG -> pickers.activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(result as Uri))
            }
            assertTrue(delivered)
        }
    }

    private enum class Pick { BRACKET, PNG }

    private class Pickers : ActivityResultRegistryOwner {
        @Volatile var pending: Pair<Int, Pick>? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(pending == null)
                val kind = when (contract) {
                    is ActivityResultContracts.OpenMultipleDocuments -> {
                        assertEquals(listOf("image/png", "image/tiff", "image/x-tiff"), (input as Array<*>).toList())
                        Pick.BRACKET
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        Pick.PNG
                    }
                    else -> error("Unexpected Focus preview chooser.")
                }
                pending = requestCode to kind
            }
        }
    }

    private fun changedIntent(bytes: ByteArray): ByteArray = bytes.copyOf().also { changed ->
        val header = ByteBuffer.wrap(changed)
        assertEquals(0x73524742, header.getInt(37))
        assertEquals(0, changed[41].toInt())
        changed[41] = 1
        header.putInt(42, CRC32().apply { update(changed, 37, 5) }.value.toInt())
    }

    private fun pngSamples(bytes: ByteArray): List<Int> {
        val raw = focusPng16Row(bytes, 62, 63, 21)
        return listOf(16, 26).map { focusPngSample(raw, it, 0) }
    }

    private fun focusPng16Row(bytes: ByteArray, width: Int, height: Int, y: Int): ByteArray {
        val parts = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            while (true) {
                val count = png.readInt()
                when (val type = png.readInt()) {
                    0x49484452 -> {
                        assertEquals(13, count)
                        assertEquals(width, png.readInt())
                        assertEquals(height, png.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), ByteArray(5).also(png::readFully))
                    }
                    0x49444154 -> parts.write(ByteArray(count).also(png::readFully))
                    0x49454e44 -> break
                    else -> assertEquals("Skip ancillary " + type, count, png.skipBytes(count))
                }
                png.readInt()
            }
        }
        return DataInputStream(InflaterInputStream(parts.toByteArray().inputStream())).use { pixels ->
            val raw = ByteArray(1 + width * 6)
            repeat(y + 1) { pixels.readFully(raw) }
            assertEquals(0, raw[0].toInt())
            raw
        }
    }

    private fun focusPngSample(row: ByteArray, x: Int, channel: Int): Int =
        ByteBuffer.wrap(row).getShort(1 + 6 * x + 2 * channel).toInt() and 0xffff

    private fun srgb(linear: Float, max: Int): Int =
        ((1.055 * linear.toDouble().pow(1.0 / 2.4) - .055) * max).roundToInt()

    private fun scene(x: Int, y: Int): Float =
        (.48 + .12 * sin(.43 * x + .07 * y) + .09 * cos(.35 * y + .07 * x) +
            .055 * sin(.22 * x - .12 * y)).toFloat()

    private fun source(sharpLeft: Boolean, dx: Int, dy: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
            for (x in 0 until 64) {
                val sx = x - dx
                val sy = y - dy
                val detail = if ((sx < 32) != sharpLeft) 0f else if ((sx + sy) % 2 == 0) .07f else -.07f
                repeat(3) { row[x * 3 + it] = scene(sx, sy) + detail }
            }
        }
        return bytes.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val PREVIOUS = "Focus preview baseline"
        const val PROJECT = "Previewed focus stack"
    }
}
