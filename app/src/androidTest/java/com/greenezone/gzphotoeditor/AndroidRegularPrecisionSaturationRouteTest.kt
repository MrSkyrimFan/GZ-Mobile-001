package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments.Scope
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularWhiteBalanceEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularDevelopLookTags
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionSaturationRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun verifiedSaturationCancelsAnUnfinishedDragAndExportsAReopenedHighBitOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val projectName = "Native saturation fixture"
        val untouched = byteArrayOf(73, 25, 88)
        val saturated = RegularPrecisionSaturationEdits(1f)
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("precision-saturation-source", original)
            val output = fixture.png("precision-saturation-output", untouched)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                chooseSaturation()
                val slider = compose.onNodeWithContentDescription("Adjust Saturation", substring = false)
                    .assertIsDisplayed().assertIsEnabled()
                val initial = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                assertEquals(-1f, initial.range.start, 0f)
                assertEquals(1f, initial.range.endInclusive, 0f)
                slider.performTouchInput {
                    down(0, center)
                    moveTo(0, Offset(width * .30f, center.y), delayMillis = 60)
                    moveTo(0, Offset(width * .16f, center.y), delayMillis = 60)
                }
                try {
                    val draft = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    assertTrue("The held drag must reduce visible saturation before cancellation. Observed " + draft, draft < 0f)
                    compose.onNodeWithContentDescription("Collapse tools").assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { collapse -> assertTrue(collapse()) }
                    slider.assertDoesNotExist()
                } finally {
                    compose.onRoot().performTouchInput { up(0) }
                }
                compose.onNodeWithContentDescription("Expand tools").assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                chooseSaturation()
                assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })

                slider.performTouchInput { swipe(center, Offset(width - 1f, center.y), durationMillis = 360) }
                assertEquals(1f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                val changed = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionSaturation == saturated }
                assertEquals(before.document.copy(precisionSaturation = saturated), changed.document)
                assertEquals(before.history.undo + before.document, changed.history.undo)
                assertThrows(IllegalArgumentException::class.java) { changed.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == before.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == changed.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(changed.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == changed.document && it.clean == changed.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(projectName)
                val opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(opened.document, request.edits)
                    assertEquals(identity, request.precision)
                    assertEquals(opened.ownerId, pending.nativeOwnerId)
                    assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                    val wrapper = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val invalid = JSONObject(wrapper.payload).put("saturation", "1065353217")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = wrapper.copy(payload = invalid.toString()).encode()
                    )))
                    assertArrayEquals(untouched, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent D65 Y, linear chroma expansion, and IEC 16-bit transfer oracle.
                // Opaque white, straight alpha, and hidden RGB keep their original samples.
                assertRows(fixture.read(output), intArrayOf(
                    64318, 26193, 0, 20001, 0, 39321, 65078, 65535,
                    30999, 31001, 31003, 45000, 0, 2971, 9545, 65535,
                    64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun savedNativePng16LookAppliesAcrossColdMountWithoutChangingEitherOriginal() =
        verifyNativeLookAcrossColdMount(tiffDonor = false)

    @Test fun savedNativeTiff16LookAppliesToPng16WithoutChangingEitherOriginal() =
        verifyNativeLookAcrossColdMount(tiffDonor = true)

    private fun verifyNativeLookAcrossColdMount(tiffDonor: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceBytes = if (tiffDonor) {
            val space = PrecisionTiff16.ColorSpace.SRGB
            ByteArrayOutputStream().also { output ->
                PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, space, PrecisionWorkingProfiles.bytes(space),
                    hasAlpha = true) { _, row ->
                    for (x in 0 until WIDTH) {
                        val start = x * 4
                        row[start] = .25f + x * .01f
                        row[start + 1] = .5f
                        row[start + 2] = .125f
                        row[start + 3] = .75f
                    }
                }
            }.toByteArray()
        } else photoRgba16(STOCK_ROW.copyOf().apply { this[16] = 63_999 })
        val targetBytes = photoRgba16()
        val incompatibleBytes = photoRgba16(displayP3 = true)
        val look = "Precision color study"
        val saturation = RegularPrecisionSaturationEdits(1f)
        val detail = RegularDetailEdits(sharpen = if (tiffDonor) .5f else 0f)
        val journalOutput = byteArrayOf(48, 74, 91)

        fun tap(label: String) {
            val action = compose.onNodeWithText(label, substring = false)
            if (!action.isDisplayed()) action.performScrollTo()
            action.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun openLooks() = tap("Looks")
        fun toggleScope(scope: Scope) {
            compose.onNodeWithTag(RegularDevelopLookTags.scope(scope)).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun chooseLook() {
            val tag = RegularDevelopLookTags.look(look)
            compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = if (tiffDonor) fixture.tiff("develop-look-source", sourceBytes)
            else fixture.png("develop-look-source", sourceBytes)
            val target = fixture.png("develop-look-target", targetBytes)
            val incompatible = fixture.png("develop-look-p3", incompatibleBytes)
            val output = fixture.png("develop-look-output", journalOutput)
            val colorOnlyOutput = fixture.png("develop-look-color-output", journalOutput)
            val donorProject = "Develop look donor"
            lateinit var savedDonor: NativeRegularState

            fixture.withEditor(compose) { editor ->
                if (tiffDonor) editor.openTiff(source) else editor.openPrecisionPng(source)
                val expectedFormat = if (tiffDonor) RegularPrecisionFormat.TIFF16 else RegularPrecisionFormat.PNG16
                val original = editor.awaitRegular { it.uri == source && it.precisionFormat == expectedFormat }
                // Durable owner acknowledgement can precede the actionable Develop dock.
                val saturationAction = hasText("Saturation", substring = false) and
                    hasAnyAncestor(hasTestTag("regular-develop-tools")) and hasClickAction() and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(saturationAction).fetchSemanticsNodes().size == 1 }
                compose.onNode(saturationAction).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithContentDescription("Adjust Saturation")
                    .performSemanticsAction(SemanticsActions.SetProgress) { change -> assertTrue(change(1f)) }
                editor.awaitRegular { it.ownerId == original.ownerId && it.document.precisionSaturation == saturation }
                tap("Warmth")
                val warmth = RegularWhiteBalanceEdits(warmth = .25f)
                compose.onNodeWithContentDescription("Adjust Warmth")
                    .performSemanticsAction(SemanticsActions.SetProgress) { change -> assertTrue(change(.25f)) }
                editor.awaitRegular { it.ownerId == original.ownerId && it.document.precisionWhiteBalance == warmth }
                if (tiffDonor) {
                    tap("Sharpen")
                    compose.onNodeWithContentDescription("Adjust Sharpen")
                        .performSemanticsAction(SemanticsActions.SetProgress) { change -> assertTrue(change(.5f)) }
                }
                val donor = editor.awaitRegular { it.ownerId == original.ownerId &&
                    it.document.precisionWhiteBalance == warmth &&
                    it.document.precisionDetail == detail }
                openLooks()
                editor.waitText("Save my look")
                tap("Save my look")
                compose.onNodeWithTag(RegularDevelopLookTags.NAME).performTextReplacement(look)
                compose.onNodeWithTag(RegularDevelopLookTags.SAVE).assertIsEnabled()
                    .performTouchInput { click(center) }
                editor.waitText("Develop look saved.")
                val lookBytes = fixture.storage.filesDir.resolve("regular-develop-looks.v1").readBytes()
                assertEquals(if (tiffDonor) 2 else 1, lookBytes[5].toInt())
                tap("Close")
                assertEquals(donor, editor.awaitRegular { it.ownerId == donor.ownerId && it.document == donor.document })
                editor.saveProject(donorProject, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, donorProject))
                assertEquals(donor.document, named.content.document)
                savedDonor = editor.awaitRegular { it.ownerId == donor.ownerId && it.savedRef == named.project &&
                    it.uri == source && it.precision == donor.precision &&
                    it.document == donor.document && it.clean == donor.document }
            }

            fixture.withEditor(compose) { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                val restored = editor.awaitRegular { it.ownerId == savedDonor.ownerId && it.savedRef == savedDonor.savedRef &&
                    it.uri == source && it.precision == savedDonor.precision && it.document == savedDonor.document &&
                    it.clean == savedDonor.clean }
                assertEquals(savedDonor.sourceId, restored.sourceId)
                editor.openMountedPrecisionPng(target)
                val baseline = editor.awaitRegular { it.uri == target && it.precision != null }
                openLooks()
                chooseLook()
                val apply = compose.onNodeWithTag(RegularDevelopLookTags.APPLY)
                if (tiffDonor) toggleScope(Scope.DETAIL)
                else compose.onNodeWithTag(RegularDevelopLookTags.scope(Scope.DETAIL)).assertDoesNotExist()
                apply.assertIsEnabled().performTouchInput { click(center) }
                val applied = editor.awaitRegular { it.ownerId == baseline.ownerId &&
                    it.document.precisionSaturation == saturation }
                assertEquals(baseline.document.copy(precisionSaturation = saturation), applied.document)
                assertEquals(baseline.history.undo + baseline.document, applied.history.undo)
                assertEquals(baseline.precision, applied.precision)
                assertEquals(baseline.sourceId, applied.sourceId)
                assertEquals(baseline.savedRef, applied.savedRef)

                editor.sendExport(output) { assertArrayEquals(journalOutput, fixture.read(output)) }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent D65 luminance, linear saturation and sRGB transfer for the target samples.
                assertRows(fixture.read(output), intArrayOf(
                    64318, 26193, 0, 20001, 0, 39321, 65078, 65535,
                    30999, 31001, 31003, 45000, 0, 2971, 9545, 65535,
                    64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
                ))
                editor.undo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == baseline.document }

                if (tiffDonor) {
                    openLooks()
                    chooseLook()
                    toggleScope(Scope.LIGHT)
                    toggleScope(Scope.CURVES)
                    toggleScope(Scope.COLOR)
                    apply.assertIsEnabled().performTouchInput { click(center) }
                    val sharpened = editor.awaitRegular {
                        it.ownerId == baseline.ownerId && it.document.precisionDetail == detail
                    }
                    assertEquals(baseline.document.copy(precisionDetail = detail), sharpened.document)
                    assertEquals(baseline.history.undo + baseline.document, sharpened.history.undo)
                    assertEquals(baseline.sourceId, sharpened.sourceId)
                    editor.undo()
                    editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == baseline.document }
                }

                editor.setExposure(-1f, "-1.00")
                val exposed = editor.awaitRegular { it.ownerId == baseline.ownerId && it.document.grade.exposure == -1f }
                openLooks()
                chooseLook()
                if (tiffDonor) toggleScope(Scope.DETAIL)
                toggleScope(Scope.LIGHT)
                toggleScope(Scope.CURVES)
                toggleScope(Scope.COLOR)
                apply.assertIsNotEnabled()
                assertEquals(exposed, editor.awaitRegular { it.ownerId == exposed.ownerId })
                toggleScope(Scope.COLOR)
                apply.assertIsEnabled().performTouchInput { click(center) }

                val colorOnly = editor.awaitRegular { it.ownerId == exposed.ownerId &&
                    it.document.precisionSaturation == saturation }
                assertEquals(exposed.document.copy(precisionSaturation = saturation), colorOnly.document)
                assertEquals(exposed.history.undo + exposed.document, colorOnly.history.undo)
                assertEquals(exposed.precision, colorOnly.precision)
                assertEquals(exposed.sourceId, colorOnly.sourceId)

                editor.sendExport(colorOnlyOutput) { assertArrayEquals(journalOutput, fixture.read(colorOnlyOutput)) }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent D65 saturation with half the prior linear light. Alpha is unchanged.
                assertRows(fixture.read(colorOnlyOutput), intArrayOf(
                    47280, 18718, 0, 20001, 0, 28554, 47849, 65535,
                    22319, 22320, 22322, 45000, 0, 1494, 6246, 65535,
                    47042, 43296, 32808, 0, 48192, 48192, 48192, 22222
                ))
                editor.undo()
                editor.awaitRegular { it.ownerId == exposed.ownerId && it.document == exposed.document }
                editor.undo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == baseline.document }

                editor.openPrecisionPng(incompatible, scrollToCommand = true)
                val different = editor.awaitRegular { it.uri == incompatible && it.precision != null }
                openLooks()
                chooseLook()
                editor.waitText("$look · Different profile")
                compose.onNodeWithTag(RegularDevelopLookTags.APPLY).assertIsNotEnabled()
                tap("Close")
                assertEquals(different, editor.awaitRegular { it.ownerId == different.ownerId })
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(targetBytes, fixture.read(target))
                assertArrayEquals(incompatibleBytes, fixture.read(incompatible))
            }
        }
    }

    private fun chooseSaturation() {
        compose.onNodeWithText("Saturation", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun photoRgba16(row: IntArray = STOCK_ROW, displayP3: Boolean = false): ByteArray {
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
        if (displayP3) {
            val profile = ByteArrayOutputStream()
            DeflaterOutputStream(profile).use {
                it.write(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3))
            }
            chunk(output, "iCCP", "Display P3".encodeToByteArray() + byteArrayOf(0, 0) + profile.toByteArray())
        } else {
            chunk(output, "sRGB", byteArrayOf(0))
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { data ->
            repeat(HEIGHT) {
                data.writeByte(0)
                row.forEach(data::writeShort)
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
            53145, 32460, 18029, 20001, 16666, 37777, 53222, 65535,
            31000, 31001, 31002, 45000, 1000, 3000, 7000, 65535,
            64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
        )
    }
}
