package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PhotoHistogram
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularWorkingProfileTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun assignAndConvertUseRealHistoryProofAndManagedTiffAfterNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = sampleSrgbTiff()
        val captured = PrecisionTiff16Reader.read(bytes.inputStream())
        val assigned = EditDocument(precisionProfile =
            RegularProfileEdits(assignedSource = RegularWorkingProfile.DISPLAY_P3))
        val converted = EditDocument(precisionProfile =
            RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3))
        val sentinel = byteArrayOf(31, 62, 100, 33)

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.tiff("profile-source", bytes)
            val assignOutput = fixture.tiff("profile-assigned", sentinel)
            val convertOutput = fixture.tiff("profile-converted", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(input)
                val original = editor.awaitRegular { it.uri == input && it.precision == captured.identity }
                assertEquals(RegularPrecisionFormat.TIFF16, original.precisionFormat)
                assertEquals(EditDocument(), original.document)
                selectTool("Color profile")
                chooseProfile("Assign Display P3")
                val afterAssign = editor.awaitRegular { it.ownerId == original.ownerId && it.document == assigned }
                assertEquals(listOf(EditDocument()), afterAssign.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == EditDocument() }
                editor.redo()
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == assigned }

                selectTool("Proof")
                compose.onNodeWithText("sRGB", substring = false).assertIsEnabled().performClick()
                compose.onNodeWithText("Mark clipping", substring = false).assertIsEnabled().performClick()
                editor.waitText("Output proof · sRGB")
                editor.sendTiff("Display P3", assignOutput) {
                    assertArrayEquals(sentinel, fixture.read(assignOutput))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(assigned, request.edits)
                    assertEquals(captured.identity, request.precision)
                }
                editor.waitText("16-bit TIFF · Display P3", substring = true)
                val assignedFrame = PrecisionTiff16Reader.read(fixture.read(assignOutput).inputStream())
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, assignedFrame.info.colorSpace)
                for (x in 0..1) for (channel in 0..3) {
                    assertEquals(captured.sample(x, 0, channel), assignedFrame.sample(x, 0, channel))
                }

                selectTool("Color profile")
                chooseProfile("Use source profile")
                editor.awaitRegular { it.ownerId == original.ownerId && it.document == EditDocument() }
                compose.onNodeWithText("Convert working", substring = false).assertIsDisplayed().performClick()
                chooseProfile("Convert to Display P3")
                val afterConvert = editor.awaitRegular { it.ownerId == original.ownerId && it.document == converted }
                assertEquals(assigned, afterConvert.history.undo[afterConvert.history.undo.size - 2])
                editor.saveProject(PROJECT)
                val project = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(converted, project.content.document)
                editor.awaitRegular { it.savedRef == project.project && it.document == converted && it.clean == converted }
            }

            fixture.withEditor(compose) { editor ->
                val resumed = editor.awaitRegular { it.savedRef != null && it.uri == input && it.document == converted }
                assertEquals(captured.identity, resumed.precision)
                editor.openProject(PROJECT)
                val reopened = editor.awaitRegular { it.savedRef != null && it.uri == input && it.document == converted &&
                    it.ownerId != resumed.ownerId }
                assertEquals(captured.identity, reopened.precision)
                selectTool("Color profile")
                editor.waitText("Source · sRGB   Interpreted · sRGB   Working · Display P3")
                editor.sendTiff("Display P3", convertOutput) {
                    assertArrayEquals(sentinel, fixture.read(convertOutput))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(converted, request.edits)
                    assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, request.tiffColorSpace)
                }
                editor.waitText("16-bit TIFF · Display P3", substring = true)
                val convertedFrame = PrecisionTiff16Reader.read(fixture.read(convertOutput).inputStream())
                assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, convertedFrame.info.colorSpace)
                assertNotEquals(captured.sample(0, 0, 0), convertedFrame.sample(0, 0, 0))
                assertEquals(captured.sample(0, 0, 3), convertedFrame.sample(0, 0, 3))
            }
            assertArrayEquals(bytes, fixture.read(input))
        }
    }

    @Test fun untaggedTiffAssignmentRetainsSamplesAndTheConvertedProfileSurvivesNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val taggedBytes = sampleSrgbTiff()
        val untaggedBytes = taggedBytes.copyOf().also { bytes ->
            val directory = littleEndianTiff(bytes)
            val ifd = directory.getInt(4)
            val count = directory.getShort(ifd).toInt()
            val tag = iccEntry(directory)
            // Remove the last IFD entry and move the zero next-IFD pointer. Keep all pixel offsets.
            assertEquals(ifd + 2 + (count - 1) * 12, tag)
            directory.putShort(ifd, (count - 1).toShort())
            directory.putInt(tag, 0)
        }
        val malformedIcc = taggedBytes.copyOf().also { bytes ->
            val directory = littleEndianTiff(bytes)
            val offset = directory.getInt(iccEntry(directory) + 8)
            bytes[offset + 36] = 0 // Invalid ICC signature with the ICC field still present.
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(untaggedBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(
            digest, untaggedBytes.size.toLong(), 2, 2, RegularWorkingProfile.DISPLAY_P3
        )
        val converted = EditDocument(precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.SRGB))
        val project = "Untagged TIFF colors"
        val sentinel = byteArrayOf(17, 23, 57)
        val assignLabel = "This 16-bit TIFF has no color profile. Choose the profile that describes its original colors."
        val insideDialog = hasAnyAncestor(isDialog())

        RegularDngWorkspace(context).use { fixture ->
            val tagged = fixture.tiff("tagged-profile-source", taggedBytes)
            val invalid = fixture.tiff("malformed-icc-source", malformedIcc)
            val input = fixture.tiff("untagged-profile-source", untaggedBytes)
            val alias = input.buildUpon().fragment("assigned-tiff-alias").build()
            val assignedOutput = fixture.tiff("assigned-profile-output", sentinel)
            val convertedOutput = fixture.tiff("converted-profile-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)

            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openTiff(tagged)
                val previous = editor.awaitRegular { it.uri == tagged && it.precisionFormat == RegularPrecisionFormat.TIFF16 }
                assertNull(previous.precision?.assignedSourceProfile)

                editor.openTiff(invalid)
                editor.waitText("This TIFF is unsupported or unreadable. Your current work is unchanged.")
                compose.onNodeWithText("Assign source profile", substring = false).assertDoesNotExist()
                assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })

                editor.openTiff(input)
                editor.waitText(assignLabel)
                assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                compose.onNode(hasText("Cancel", substring = false) and insideDialog)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithText("Assign source profile", substring = false).assertDoesNotExist()
                assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })

                editor.openTiff(input)
                editor.waitText(assignLabel)
                compose.onNode(hasText("Display P3", substring = false) and insideDialog)
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                val opened = editor.awaitRegular { it.uri == input && it.precision == identity && it.ownerId != previous.ownerId }
                assertEquals(RegularPrecisionFormat.TIFF16, opened.precisionFormat)
                assertEquals(EditDocument(), opened.document)
                selectTool("Color profile")
                editor.waitText("Source · Untagged · Assigned Display P3   Interpreted · Display P3   Working · Automatic")

                assertNotEquals(input, alias)
                assertArrayEquals(untaggedBytes, fixture.read(alias))
                editor.sendTiff("Display P3", alias) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(identity, request.precision)
                    assertEquals(opened.ownerId, pending.nativeOwnerId)
                    assertEquals(pending.recipe, request.encode())
                }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                val blocked = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, blocked.phase)
                assertEquals(alias.toString(), blocked.destination)
                assertArrayEquals(untaggedBytes, fixture.read(input))
                editor.retryTiff(assignedOutput) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(blocked.recipe, pending.recipe)
                    assertEquals(opened.ownerId, pending.nativeOwnerId)
                    assertArrayEquals(sentinel, fixture.read(assignedOutput))
                }
                editor.waitText("Saved 2 × 2 · 16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertTiffSamples(fixture.read(assignedOutput), PrecisionTiff16.ColorSpace.DISPLAY_P3,
                    intArrayOf(43_593, 27_760, 19_226, 23_593), intArrayOf(65_246, 9_942, 0, 53_083))

                if (!compose.onNodeWithTag("regular-working-profile-state").isDisplayed()) selectTool("Color profile")
                compose.onNodeWithText("Convert working", substring = false).assertIsEnabled().performClick()
                chooseProfile("Convert to sRGB")
                val edited = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.precision == identity && it.document == converted
                }
                assertEquals(listOf(opened.document), edited.history.undo)
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(converted, named.content.document)
                editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == converted }
            }, afterRecreate = { editor ->
                val cold = editor.awaitRegular { it.uri == input && it.precision == identity && it.document == converted }
                val saved = requireNotNull(cold.savedRef)
                editor.openProject(saved.name, restoredPhoto = true)
                val reopened = editor.awaitRegular { it.uri == input && it.ownerId != cold.ownerId &&
                    it.precision == identity && it.savedRef == saved && it.document == converted }
                selectTool("Color profile")
                editor.waitText("Source · Untagged · Assigned Display P3   Interpreted · Display P3   Working · sRGB")
                editor.sendTiff("sRGB", convertedOutput) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(identity, request.precision)
                    assertEquals(converted, request.edits)
                    assertEquals(PrecisionTiff16.ColorSpace.SRGB, request.tiffColorSpace)
                    assertArrayEquals(sentinel, fixture.read(convertedOutput))
                }
                editor.waitText("Saved 2 × 2 · 16-bit TIFF · sRGB", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                // Independent Display P3 → XYZ D65 → sRGB, quantized after conversion.
                assertTiffSamples(fixture.read(convertedOutput), PrecisionTiff16.ColorSpace.SRGB,
                    intArrayOf(46_252, 26_825, 17_388, 23_593), intArrayOf(65_535, 0, 0, 53_083))
            })
            val recipe = RegularPortablePhotoRecipe(converted, EditDocument(),
                EditHistory(undo = listOf(EditDocument())), RegularPrecisionFormat.TIFF16,
                identity.width, identity.height, identity.assignedSourceProfile)
            val recipeBytes = recipe.encode {}
            DataInputStream(recipeBytes.inputStream()).use { encoded ->
                assertEquals("TIFF16_ASSIGNED_V1", encoded.readUTF())
                assertEquals(RegularWorkingProfile.DISPLAY_P3.token, encoded.readUTF())
            }
            assertEquals(recipe, RegularPortablePhotoRecipe.decode(recipeBytes) {})
            val fingerprint = RegularPortablePhotoFile.Fingerprint(identity.sha256, identity.byteLength)
            for (withOriginal in listOf(true, false)) {
                val archive = fixture.photoPackage(if (withOriginal) "assigned-tiff-embedded" else "assigned-tiff-linked")
                RegularPortablePhotoFile.create(fixture.storage, input, recipe, fingerprint, withOriginal) {}.use {
                    it.write(fixture.storage, archive) {}
                }
                val imported = if (withOriginal) {
                    RegularPortablePhotoFile.open(fixture.storage, archive) {}
                } else {
                    val missing = assertThrows(RegularPortablePhotoFile.LinkedOriginalRequired::class.java) {
                        RegularPortablePhotoFile.open(fixture.storage, archive) {}
                    }
                    assertEquals(fingerprint, missing.link.original)
                    assertThrows(RegularPortablePhotoFile.LinkedOriginalMismatch::class.java) {
                        RegularPortablePhotoFile.openLinked(fixture.storage, archive, tagged, missing.link) {}.close()
                    }
                    RegularPortablePhotoFile.openLinked(fixture.storage, archive, input, missing.link) {}
                }
                imported.use {
                    assertEquals(recipe, it.recipe)
                    assertEquals(identity, it.precision)
                    assertNotEquals(input, it.uri)
                    assertArrayEquals(untaggedBytes, fixture.read(it.uri))
                    assertEquals(identity, recipe.nativeState("tiff-package", it.uri, 1, it.precision).precision)
                }
            }
            assertArrayEquals(taggedBytes, fixture.read(tagged))
            assertArrayEquals(malformedIcc, fixture.read(invalid))
            assertArrayEquals(untaggedBytes, fixture.read(input))
        }
    }

    @Test fun numericalHistogramCountsVisibleRgbAndLuminanceEndpointsIndependently() {
        val pixels = intArrayOf(Color.BLACK, Color.WHITE, Color.RED, Color.GREEN, Color.BLUE,
            Color.rgb(128, 128, 128), Color.argb(128, 255, 0, 255), Color.TRANSPARENT, 0x00123456)
        val bitmap = Bitmap.createBitmap(pixels, 3, 3, Bitmap.Config.ARGB_8888)
        try {
            val histogram = PhotoHistogram.fromPreview(bitmap) {}
            fun bins(vararg values: Pair<Int, Int>) = IntArray(256).apply {
                values.forEach { (bin, count) -> this[bin] = count }
            }
            assertEquals(7, histogram.visiblePixels)
            assertEquals(1, histogram.blackPixels)
            assertEquals(1, histogram.whitePixels)
            assertArrayEquals(bins(0 to 3, 128 to 1, 255 to 3), histogram.red)
            assertArrayEquals(bins(0 to 4, 128 to 1, 255 to 2), histogram.green)
            assertArrayEquals(bins(0 to 3, 128 to 1, 255 to 3), histogram.blue)
            assertArrayEquals(bins(0 to 1, 18 to 1, 54 to 1, 73 to 1, 128 to 1, 182 to 1, 255 to 1),
                histogram.luminance)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun proofMarksOnlyTheSelectedGamutLimitsAndKeepsTheExactManagedTiff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = 96
        val height = 32
        val space = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val source = ByteArrayOutputStream().also { output ->
            val patches = listOf(
                floatArrayOf(.25f, .25f, .25f),
                floatArrayOf(.97f, .45f, .35f),
                floatArrayOf(.20f, .80f, .05f)
            )
            PrecisionTiff16.writeLinearRgb(width, height, output, space, PrecisionWorkingProfiles.bytes(space)) { _, row ->
                for (x in 0 until width) patches[x / (width / 3)].copyInto(row, x * 3)
            }
        }.toByteArray()
        val sentinel = byteArrayOf(12, 48, 93)
        // Independent W3C Display P3 → XYZ D65 → sRGB. The center patch exceeds red 1
        // (1.08697) and the right patch falls below blue 0 (-.01192). Each clips one limit.
        val display = intArrayOf(Color.rgb(137, 137, 137), Color.rgb(255, 175, 155), Color.rgb(72, 234, 0))
        val warning = Color.rgb(255, 0, 204)
        val captured = PrecisionTiff16Reader.read(source.inputStream()).identity
        val working = FloatArray(width * 3)
        val linear = RegularTiffSource.open(source.inputStream(), captured)
            .linearRows(PrecisionTiff16.ColorSpace.SRGB, checkActive = {})
        linear.read(height / 2, working)
        assertEquals(.25, working[16 * 3].toDouble(), .0001)
        assertEquals(1.08697, working[48 * 3].toDouble(), .0001)
        assertEquals(-.01192, working[80 * 3 + 2].toDouble(), .0001)
        fun assertChart(vararg marked: Int) {
            val preview = compose.onNodeWithContentDescription(
                "Photo editing canvas. Tap to hide or show tools.", substring = false
            ).assertIsDisplayed().captureToImage().toPixelMap()
            val fittedWidth = minOf(preview.width.toFloat(), preview.height * width.toFloat() / height)
            val left = (preview.width - fittedWidth) / 2f
            for (patch in display.indices) {
                val x = (left + (patch + .5f) * fittedWidth / 3f).toInt()
                val actual = preview[x, preview.height / 2].toArgb()
                if (patch in marked) assertEquals("Warning patch $patch", warning, actual)
                else {
                    val expected = display[patch]
                    assertEquals("Opaque patch $patch", 255, Color.alpha(actual))
                    assertEquals("Red patch $patch", Color.red(expected).toDouble(), Color.red(actual).toDouble(), 2.0)
                    assertEquals("Green patch $patch", Color.green(expected).toDouble(), Color.green(actual).toDouble(), 2.0)
                    assertEquals("Blue patch $patch", Color.blue(expected).toDouble(), Color.blue(actual).toDouble(), 2.0)
                }
            }
        }
        fun proofChoice(label: String) {
            compose.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performClick()
        }

        RegularDngWorkspace(context).use { fixture ->
            val input = fixture.tiff("proof-gamut-chart", source)
            val output = fixture.tiff("proof-gamut-export", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fixture.withEditor(compose) { editor ->
                editor.openTiff(input)
                val baseline = editor.awaitRegular { it.uri == input && it.precision == captured }
                selectTool("Proof")
                proofChoice("Display P3")
                proofChoice("Mark clipping")
                editor.waitText("Output proof · Display P3")
                assertChart()

                proofChoice("sRGB")
                editor.waitText("Output proof · sRGB")
                assertChart(1, 2)
                proofChoice("Warnings · Both limits")
                proofChoice("Above target white")
                editor.waitText("Output proof · sRGB")
                assertChart(1)
                proofChoice("Warnings · Above target white")
                proofChoice("Below target black")
                editor.waitText("Output proof · sRGB")
                assertChart(2)

                editor.sendTiff("Display P3", output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(captured, request.precision)
                    assertEquals(EditDocument(), request.edits)
                    assertEquals(space, request.tiffColorSpace)
                }
                editor.waitText("Saved 96 × 32 · 16-bit TIFF · Display P3", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val exported = fixture.read(output)
                assertArrayEquals(source, exported)
                val frame = PrecisionTiff16Reader.read(exported.inputStream())
                assertEquals(space, frame.info.colorSpace)
                val encoded = arrayOf(intArrayOf(35_199, 35_199, 35_199), intArrayOf(64_663, 45_967, 41_039),
                    intArrayOf(31_754, 59_396, 16_240))
                for (patch in encoded.indices) {
                    assertArrayEquals(encoded[patch], IntArray(3) { frame.sample(16 + patch * 32, 16, it) })
                }
                proofChoice("Off")
                compose.onNodeWithTag("regular-output-proof-state").assertDoesNotExist()
                assertEquals(baseline, editor.awaitRegular { it.ownerId == baseline.ownerId && it.uri == input })
            }
            assertArrayEquals(source, fixture.read(input))
        }
    }

    private fun selectTool(label: String) {
        val tools = compose.onNodeWithTag("regular-develop-tools")
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        // The durable TIFF owner can appear before the visible Develop controls finish mounting.
        compose.waitUntil(15_000) { tools.isDisplayed() }
        val match = hasText(label, substring = false)
        tools.performScrollToNode(match)
        val tool = compose.onNode(match and isEnabled())
        compose.waitUntil((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)) { tool.isDisplayed() }
        tool.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun chooseProfile(label: String) {
        compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText(label))
        compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()
    }

    private fun littleEndianTiff(bytes: ByteArray): ByteBuffer =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun iccEntry(directory: ByteBuffer): Int {
        val ifd = directory.getInt(4)
        val count = directory.getShort(ifd).toInt()
        return (0 until count).map { ifd + 2 + it * 12 }
            .single { (directory.getShort(it).toInt() and 0xffff) == 34_675 }
    }

    private fun assertTiffSamples(bytes: ByteArray, space: PrecisionTiff16.ColorSpace, vararg samples: IntArray) {
        val data = littleEndianTiff(bytes)
        val entry = iccEntry(data)
        val count = data.getInt(entry + 4)
        val offset = data.getInt(entry + 8)
        assertArrayEquals(PrecisionWorkingProfiles.bytes(space), bytes.copyOfRange(offset, offset + count))
        val frame = PrecisionTiff16Reader.read(bytes.inputStream())
        assertEquals(space, frame.info.colorSpace)
        assertTrue(frame.info.hasAlpha)
        assertEquals(2, frame.info.width)
        assertEquals(2, frame.info.height)
        for (y in 0..1) for (x in samples.indices) {
            assertArrayEquals(samples[x], IntArray(4) { frame.sample(x, y, it) })
        }
    }

    private fun sampleSrgbTiff(): ByteArray = ByteArrayOutputStream().also { output ->
        val profile = PrecisionTiff16.ColorSpace.SRGB
        PrecisionTiff16.writeLinearRgb(2, 2, output, profile, PrecisionWorkingProfiles.bytes(profile),
            hasAlpha = true) { _, row ->
            floatArrayOf(.40f, .15f, .07f, .36f, .99f, .02f, 0f, .81f).copyInto(row)
        }
    }.toByteArray()

    private companion object {
        const val PROJECT = "Profile conversion fixture"
    }
}
