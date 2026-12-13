package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorGradeEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionGradeRgb
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularToneRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun separateToneBandsSurviveNamedOpenAndAColdUnansweredExportPicker() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val name = "Native tone ranges"
        val sentinel = byteArrayOf(14, 61, 28, 77)
        val shadow = RegularPrecisionToneEdits(shadowsEv = .75f)
        val both = RegularPrecisionToneEdits(highlightsEv = -.75f, shadowsEv = .75f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("tone-rgba16-original", original)
            val output = fixture.png("tone-rgba16-edited", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            lateinit var reopened: NativeRegularState
            lateinit var waiting: PendingExport
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                setControl("Shadows", .75f)
                val lifted = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionTone == shadow }
                assertEquals(before.history.undo + before.document, lifted.history.undo)
                setControl("Highlights", -.75f)
                val edited = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionTone == both }
                assertEquals(lifted.document.copy(precisionTone = both), edited.document)
                assertEquals(lifted.history.undo + lifted.document, edited.history.undo)
                assertEquals(identity, edited.precision)
                assertThrows(IllegalArgumentException::class.java) { edited.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == lifted.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == edited.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == edited.ownerId && it.savedRef == named.project &&
                    it.document == edited.document && it.clean == edited.document }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                touchText("Options")
                touchText("Export image…", scroll = true)
                compose.waitUntil(15_000) {
                    journal.read(ExportWorkspace.PHOTO)?.phase == PendingExportPhase.PICKING
                }
                waiting = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(waiting))
                assertEquals(reopened.document, request.edits)
                assertEquals(identity, request.precision)
                assertEquals(reopened.ownerId, waiting.nativeOwnerId)
                assertNull(waiting.destination)
                assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                val encoded = requireNotNull(PendingImageRecipe.decode(waiting.recipe))
                val invalid = JSONObject(encoded.payload).put("tone", "0,0")
                assertNull(PhotoExportRequest.decode(waiting.copy(
                    recipe = encoded.copy(payload = invalid.toString()).encode()
                )))
                editor.assertLaunchCounts(dng = 0, ordinary = 0, destination = 1)
                assertArrayEquals(sentinel, fixture.read(output))
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == reopened.ownerId && it.savedRef == reopened.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == reopened.document }
                editor.waitText("Retry export")
                assertEquals(waiting, journal.read(ExportWorkspace.PHOTO))
                touchText("Retry export")
                editor.deliverPngExport(output) {
                    val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertNotEquals(waiting.id, retry.id)
                    assertEquals(waiting.recipe, retry.recipe)
                    assertEquals(recovered.ownerId, retry.nativeOwnerId)
                    assertEquals(recovered.document, PhotoExportRequest.decode(retry)?.edits)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent linear-luminance and sRGB-transfer evaluation of every source pixel.
                assertRows(fixture.read(output), intArrayOf(
                    11045, 11045, 11045, 32768, 32769, 32769, 32769, 65535,
                    45376, 45376, 45376, 50000, 51639, 51639, 51639, 65535,
                    64000, 59000, 45000, 0, 56568, 42327, 19185, 12345
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(recovered, editor.awaitRegular { it.ownerId == recovered.ownerId })
            }
        }
    }

    @Test fun nativeContrastResetsAndExportsExactSamplesAfterNamedReopen() =
        verifyToneControls("Native Contrast", listOf("Contrast" to 1f), RegularPrecisionToneEdits(contrast = 1f),
            RegularPrecisionToneEdits(), intArrayOf(
                1794, 1794, 1794, 32768, 34047, 34047, 34047, 65535,
                65535, 65535, 65535, 50000, 65535, 65535, 65535, 65535,
                64000, 59000, 45000, 0, 65535, 57755, 26840, 12345
            ))

    @Test fun nativeWhitesBlacksAndGammaStayEditableThroughNamedReopen() =
        verifyToneControls("Native tone endpoints", listOf("Blacks" to -.75f, "Whites" to -.75f, "Gamma" to 1f),
            RegularPrecisionToneEdits(whitesEv = -.75f, blacksEv = -.75f, gamma = 1f),
            RegularPrecisionToneEdits(whitesEv = -.75f, blacksEv = -.75f), intArrayOf(
                22472, 22472, 22472, 32768, 46544, 46544, 46544, 65535,
                58819, 58819, 58819, 50000, 60980, 60980, 60980, 65535,
                64000, 59000, 45000, 0, 65535, 54135, 25044, 12345
            ))

    private fun verifyToneControls(
        name: String, controls: List<Pair<String, Float>>, tone: RegularPrecisionToneEdits,
        resetTone: RegularPrecisionToneEdits, expected: IntArray
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("tone-controls-rgba16-original", original)
            val output = fixture.png("tone-controls-rgba16-edited", byteArrayOf(28, 44, 13))
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision != null }
                editor.exposureValue("+0.00")
                var edited = before
                for ((control, value) in controls) {
                    val previous = edited
                    setControl(control, value)
                    edited = editor.awaitRegular { it.ownerId == before.ownerId && it.document != previous.document &&
                        it.history.undo.size == previous.history.undo.size + 1 }
                    assertEquals(previous.history.undo + previous.document, edited.history.undo)
                }
                assertEquals(before.document.copy(precisionTone = tone), edited.document)

                touchText("Reset")
                editor.awaitRegular {
                    it.ownerId == edited.ownerId && it.document == before.document.copy(precisionTone = resetTone)
                }
                editor.undo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == edited.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == edited.ownerId && it.savedRef == named.project }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == saved.precision && it.document == saved.document }
                editor.exposureValue("+0.00")
                touchText("Options")
                touchText("Export image…", scroll = true)
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO)?.phase == PendingExportPhase.PICKING }
                val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(reopened.document, request.edits)
                assertEquals(reopened.precision, request.precision)
                editor.deliverPngExport(output) {
                    assertArrayEquals(byteArrayOf(28, 44, 13), fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independently evaluated linear-luminance adjustments and sRGB transfer.
                assertRows(fixture.read(output), expected)
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun nativeColorGradeKeepsAllThreeTonalBandsThroughResetNamedOpenAndPng16() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val shadow = RegularPrecisionColorGradeEdits(shadows = RegularPrecisionGradeRgb(red = 1f))
        val midtone = shadow.copy(midtones = RegularPrecisionGradeRgb(green = 1f))
        val highlights = midtone.copy(highlights = RegularPrecisionGradeRgb(blue = 1f))
        val name = "Native Color grade"
        fun select(tag: String, label: String) {
            compose.onNode(hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(hasTestTag(tag)))
                .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun raise(label: String) {
            val slider = compose.onNodeWithContentDescription("Adjust $label", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
            assertEquals(1f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        }

        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("native-color-grade-original", original)
            val sentinel = byteArrayOf(29, 56, 87)
            val output = fixture.png("native-color-grade-edited", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val originalState = editor.awaitRegular { it.uri == uri && it.precision != null }
                editor.exposureValue("+0.00")
                touchText("Color grade", scroll = true)
                raise("Shadows red")
                val afterShadow = editor.awaitRegular { it.ownerId == originalState.ownerId &&
                    it.document.precisionTone.colorGrade == shadow }
                assertEquals(originalState.history.undo + originalState.document, afterShadow.history.undo)
                select("regular-color-grade-bands", "Midtones")
                select("regular-color-grade-channels", "Green")
                raise("Midtones green")
                editor.awaitRegular { it.ownerId == originalState.ownerId && it.document.precisionTone.colorGrade == midtone }
                select("regular-color-grade-bands", "Highlights")
                select("regular-color-grade-channels", "Blue")
                raise("Highlights blue")
                val edited = editor.awaitRegular { it.ownerId == originalState.ownerId &&
                    it.document.precisionTone.colorGrade == highlights }
                assertEquals(originalState.history.undo.size + 3, edited.history.undo.size)
                assertEquals(originalState.document.copy(precisionTone = RegularPrecisionToneEdits(colorGrade = highlights)),
                    edited.document)
                touchText("Reset")
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document.precisionTone.colorGrade == midtone }
                editor.undo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == edited.document }
                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == edited.ownerId && it.savedRef == named.project }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == saved.precision && it.document == saved.document }
                editor.exposureValue("+0.00")
                touchText("Options")
                touchText("Export image…", scroll = true)
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO)?.phase == PendingExportPhase.PICKING }
                val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                assertEquals(reopened.document, request.edits)
                assertEquals(reopened.precision, request.precision)
                editor.deliverPngExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                assertRows(fixture.read(output), intArrayOf(
                    12083, 8280, 8192, 32768, 32769, 44860, 32901, 65535,
                    55555, 57630, 65535, 50000, 65000, 65000, 65535, 65535,
                    64000, 59000, 45000, 0, 64000, 54469, 28118, 12345
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun resetsTheEntireNativeColorGradeInOneUndoWithoutChangingExposure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val neutral = RegularPrecisionColorGradeEdits.NEUTRAL
        val shadows = neutral.copy(shadows = RegularPrecisionGradeRgb(red = 1f))
        val midtones = shadows.copy(midtones = RegularPrecisionGradeRgb(green = 1f))
        val highlights = midtones.copy(highlights = RegularPrecisionGradeRgb(blue = 1f))
        val name = "Neutral grade export"

        fun gradeChip(row: String, label: String) = compose.onNode(
            hasText(label, substring = false) and hasAnyAncestor(hasTestTag("regular-color-grade-$row"))
        )
        fun authorGrade(band: String, channel: String) {
            gradeChip("bands", band).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            gradeChip("channels", channel).performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            val label = "$band ${channel.lowercase(java.util.Locale.ROOT)}"
            val slider = compose.onNodeWithContentDescription("Adjust $label", substring = false)
                .assertIsDisplayed().assertIsEnabled()
            slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
            assertEquals(1f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        }

        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("color-grade-reset-original", original)
            val sentinel = byteArrayOf(63, 51, 17)
            val output = fixture.png("color-grade-reset-export", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val opened = editor.awaitRegular { it.uri == uri && it.precision != null }
                editor.exposureValue("+0.00")
                editor.setExposure(1f, "+1.00")
                val exposed = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == opened.document.copy(
                        grade = opened.document.grade.copy(exposure = 1f)
                    )
                }
                touchText("Color grade", scroll = true)
                val resetGrade = gradeChip("channels", "Reset color grade")
                resetGrade.performScrollTo().assertIsDisplayed().assertIsNotEnabled()

                fun awaitGrade(grade: RegularPrecisionColorGradeEdits): NativeRegularState {
                    val expected = exposed.document.copy(
                        precisionTone = exposed.document.precisionTone.copy(colorGrade = grade)
                    )
                    return editor.awaitRegular { it.ownerId == opened.ownerId && it.uri == uri &&
                        it.precision == opened.precision && it.document == expected &&
                        it.viewport?.precisionControl == DevelopControl.COLOR_GRADE }
                }
                authorGrade("Shadows", "Red")
                awaitGrade(shadows)
                authorGrade("Midtones", "Green")
                awaitGrade(midtones)
                authorGrade("Highlights", "Blue")
                val graded = awaitGrade(highlights)
                assertEquals(exposed.history.undo.size + 3, graded.history.undo.size)

                resetGrade.performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                val cleared = awaitGrade(neutral)
                assertEquals(exposed.document, cleared.document)
                assertEquals(graded.history.undo + graded.document, cleared.history.undo)
                assertEquals(emptyList<EditDocument>(), cleared.history.redo)
                assertEquals(graded.viewport, cleared.viewport)
                resetGrade.assertIsDisplayed().assertIsNotEnabled()
                val selectedSlider = compose.onNodeWithContentDescription("Adjust Highlights blue", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                assertEquals(0f, selectedSlider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)

                editor.undo()
                val undone = awaitGrade(highlights)
                assertEquals(graded.history.undo, undone.history.undo)
                assertEquals(listOf(cleared.document), undone.history.redo)
                resetGrade.assertIsDisplayed().assertIsEnabled()

                editor.redo()
                val redone = awaitGrade(neutral)
                assertEquals(cleared.history, redone.history)
                assertEquals(cleared.viewport, redone.viewport)
                resetGrade.assertIsDisplayed().assertIsNotEnabled()
                editor.saveProject(name, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(exposed.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project &&
                    it.document == exposed.document && it.precision == opened.precision }
            }
            fixture.withEditor(compose) { editor ->
                editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == saved.precision && it.document == saved.document }
                editor.openMountedPhotoOption("Export image…")
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO)?.phase == PendingExportPhase.PICKING }
                val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                assertEquals(reopened.document, request.edits)
                assertEquals(reopened.precision, request.precision)
                editor.deliverPngExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independently decode sRGB to linear light, multiply by two, clip, then encode.
                assertRows(fixture.read(output), intArrayOf(
                    12142, 12142, 12142, 32768, 44948, 44948, 44948, 65535,
                    65535, 65535, 65535, 50000, 65535, 65535, 65535, 65535,
                    65535, 65535, 61275, 0, 65535, 65279, 30573, 12345
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun manualToneBandResetsKeepExposureSaturationAndOtherBands() {
        data class Band(
            val label: String,
            val edit: Float,
            val update: (RegularPrecisionToneEdits, Float) -> RegularPrecisionToneEdits
        )

        val bands = listOf(
            Band("Shadows", .75f) { tone, amount -> tone.copy(shadowsEv = amount) },
            Band("Highlights", -.75f) { tone, amount -> tone.copy(highlightsEv = amount) },
            Band("Blacks", -.75f) { tone, amount -> tone.copy(blacksEv = amount) },
            Band("Whites", -.75f) { tone, amount -> tone.copy(whitesEv = amount) }
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val name = "Reset native tone bands"
        val sentinel = byteArrayOf(95, 47, 13)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("tone-band-reset-original", original)
            val output = fixture.png("tone-band-reset-output", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                editor.exposureValue("+0.00")
                val initial = editor.awaitRegular { it.uri == uri && it.precision != null }
                editor.setExposure(-1f, "-1.00")
                val exposed = editor.awaitRegular {
                    it.ownerId == initial.ownerId &&
                        it.document == initial.document.copy(grade = initial.document.grade.copy(exposure = -1f))
                }

                fun awaitEdit(prior: NativeRegularState, expected: EditDocument): NativeRegularState {
                    val next = editor.awaitRegular {
                        it.ownerId == prior.ownerId && it.document == expected &&
                            it.history.undo == prior.history.undo + prior.document
                    }
                    assertEquals(prior.contentRevision + 1, next.contentRevision)
                    assertEquals(initial.sourceId, next.sourceId)
                    assertEquals(initial.sourceRevision, next.sourceRevision)
                    assertEquals(initial.precision, next.precision)
                    assertEquals(uri, next.uri)
                    assertEquals(0, next.history.redo.size)
                    return next
                }

                setControl("Saturation", -1f)
                val documentWithSaturation = exposed.document.copy(
                    precisionSaturation = exposed.document.precisionSaturation.copy(amount = -1f)
                )
                val independentEdits = awaitEdit(exposed, documentWithSaturation)
                var current = independentEdits
                for (band in bands) {
                    setControl(band.label, band.edit)
                    current = awaitEdit(current, current.document.copy(
                        precisionTone = band.update(current.document.precisionTone, band.edit)
                    ))
                }

                for (band in bands) {
                    touchText(band.label, scroll = true)
                    val slider = compose.onNodeWithContentDescription("Adjust ${band.label}", substring = false)
                        .assertIsDisplayed().assertIsEnabled()
                    assertEquals(band.edit, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                    touchText("Reset")
                    assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                    current = awaitEdit(current, current.document.copy(
                        precisionTone = band.update(current.document.precisionTone, 0f)
                    ))
                }
                assertEquals(independentEdits.document, current.document)

                val lastUnreset = current.history.undo.last()
                editor.undo()
                editor.awaitRegular { it.ownerId == current.ownerId && it.document == lastUnreset &&
                    it.history.redo == listOf(independentEdits.document) }
                editor.redo()
                editor.awaitRegular { it.ownerId == current.ownerId && it.document == independentEdits.document &&
                    it.history == current.history }

                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(name, named.project.name)
                assertEquals(uri, named.content.image)
                assertEquals(independentEdits.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == initial.ownerId && it.savedRef == named.project &&
                    it.document == independentEdits.document && it.clean == independentEdits.document }
            }
            fixture.withEditor(compose) { editor ->
                fun assertMountedExposure() {
                    editor.awaitRecreatedPrecisionPhoto()
                    val exposure = hasText("Exposure", substring = false) and hasClickAction() and isEnabled() and
                        hasAnyAncestor(hasTestTag("regular-develop-tools"))
                    compose.waitUntil(15_000) { compose.onAllNodes(exposure).fetchSemanticsNodes().size == 1 }
                    val chip = compose.onNode(exposure)
                    chip.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    chip.assertIsSelected()
                    editor.exposureValue("-1.00")
                }

                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == saved.precision && it.document == saved.document }
                assertMountedExposure()
                editor.openProject(name, restoredPhoto = true)
                editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == saved.precision && it.document == saved.document }
                assertMountedExposure()
                editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent linear sRGB luminance, half exposure, and transfer. Transparent RGB skips saturation.
                assertRows(fixture.read(output), intArrayOf(
                    5233, 5233, 5233, 32768, 23645, 23645, 23645, 65535,
                    40715, 40715, 40715, 50000, 47791, 47791, 47791, 65535,
                    47042, 43296, 32808, 0, 37152, 37152, 37152, 12345
                ))
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(uri))
            }
        }
    }

    private fun touchText(label: String, scroll: Boolean = false) {
        val node = compose.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun setControl(label: String, target: Float) {
        touchText(label, scroll = true)
        val slider = compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .assertIsDisplayed().assertIsEnabled()
        slider.performTouchInput {
            swipe(center, Offset(if (target < 0f) 1f else width - 1f, center.y), durationMillis = 360)
        }
        assertEquals("Physical " + label + " drag", target,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
    }

    private fun photoRgba16(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.writeLong(PNG_MAGIC)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(WIDTH)
            writeInt(HEIGHT)
            write(byteArrayOf(16, 6, 0, 0, 0))
        }
        chunk(output, "IHDR", header.toByteArray())
        chunk(output, "sRGB", byteArrayOf(0))
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { data ->
            repeat(HEIGHT) {
                data.writeByte(0)
                STOCK_ROW.forEach(data::writeShort)
            }
        }
        chunk(output, "IDAT", compressed.toByteArray())
        chunk(output, "IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    private fun chunk(output: DataOutputStream, kind: String, data: ByteArray) {
        val tag = kind.toByteArray(Charsets.US_ASCII)
        output.writeInt(data.size)
        output.write(tag)
        output.write(data)
        output.writeInt(CRC32().apply { update(tag); update(data) }.value.toInt())
    }

    private fun assertRows(bytes: ByteArray, expected: IntArray) {
        val imageData = ByteArrayOutputStream()
        var srgb = false
        var imageHeader = false
        DataInputStream(bytes.inputStream()).use { input ->
            assertEquals(PNG_MAGIC, input.readLong())
            while (true) {
                val count = input.readInt()
                check(count in 0..bytes.size)
                val tag = ByteArray(4).also { input.readFully(it) }
                val body = ByteArray(count).also { input.readFully(it) }
                assertEquals(CRC32().apply { update(tag); update(body) }.value.toInt(), input.readInt())
                when (tag.toString(Charsets.US_ASCII)) {
                    "IHDR" -> {
                        imageHeader = true
                        DataInputStream(body.inputStream()).use { header ->
                            assertEquals(WIDTH, header.readInt())
                            assertEquals(HEIGHT, header.readInt())
                            assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), header.readBytes())
                        }
                    }
                    "sRGB" -> {
                        srgb = true
                        assertArrayEquals(byteArrayOf(0), body)
                    }
                    "IDAT" -> imageData.write(body)
                    "IEND" -> {
                        assertEquals(0, count)
                        break
                    }
                }
            }
            assertEquals(-1, input.read())
        }
        assertEquals(true, imageHeader)
        assertEquals(true, srgb)
        DataInputStream(InflaterInputStream(imageData.toByteArray().inputStream())).use { samples ->
            repeat(HEIGHT) {
                assertEquals(0, samples.readUnsignedByte())
                assertArrayEquals(expected, IntArray(WIDTH * 4) { samples.readUnsignedShort() })
            }
            assertEquals(-1, samples.read())
        }
    }

    private companion object {
        const val WIDTH = 6
        const val HEIGHT = 4
        val PNG_MAGIC = 0x89504E470D0A1A0AuL.toLong()
        val STOCK_ROW = intArrayOf(
            8192, 8192, 8192, 32768, 32769, 32769, 32769, 65535,
            55555, 55555, 55555, 50000, 65000, 65000, 65000, 65535,
            64000, 59000, 45000, 0, 64000, 48000, 22000, 12345
        )
    }
}
