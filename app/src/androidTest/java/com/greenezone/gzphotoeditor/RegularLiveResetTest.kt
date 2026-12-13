package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RegularLiveResetTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun liveNativeResetsKeepSiblingEditsAcrossNamedReopenAndPng16Delivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = sourcePng()
        val sha = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(sha, original.size.toLong(), WIDTH, HEIGHT)
        val neutral = EditDocument()
        val redCurve = RegularPrecisionChannelCurvesEdits(red = RegularPrecisionCurveEdits(quarter = .5f))
        val redLuminance = RegularPrecisionColorMixerEdits.NEUTRAL.withBand(ColorBand.RED, ColorMix(luminance = -1f))
        val surviving = neutral.copy(precisionComponentCurves = redCurve, precisionColorMixer = redLuminance)
        val project = "Native reset siblings"
        val sentinel = byteArrayOf(45, 22, 93, 11)

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("reset-original", original)
            val output = fixture.png("reset-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source, scrollToCommand = true)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                assertEquals(neutral, opened.document)
                assertTrue(opened.history.undo.isEmpty() && opened.history.redo.isEmpty())
                assertEquals(RegularPrecisionFormat.PNG16, opened.precisionFormat)
                var current = opened

                fun awaitDocument(expected: EditDocument): NativeRegularState =
                    editor.awaitRegular { it.ownerId == opened.ownerId && it.document == expected }.also {
                        assertEquals(opened.sourceId, it.sourceId)
                        assertEquals(opened.sourceRevision, it.sourceRevision)
                        assertEquals(source, it.uri)
                        assertEquals(identity, it.precision)
                        assertEquals(RegularPrecisionFormat.PNG16, it.precisionFormat)
                    }

                fun edit(expected: EditDocument, action: () -> Unit) {
                    val before = current
                    action()
                    current = awaitDocument(expected)
                    assertEquals(before.history.undo + before.document, current.history.undo)
                    assertTrue(current.history.redo.isEmpty())
                }

                fun reset(
                    expected: EditDocument, slider: String, editedValue: Float, neutralValue: Float,
                    curvePoints: String? = null
                ) {
                    val before = current
                    assertValue(slider, editedValue)
                    val button = if (curvePoints == null) {
                        compose.onNode(hasText("Reset", substring = false) and hasClickAction())
                    } else {
                        choice(curvePoints, "Reset curve").performScrollTo()
                    }
                    button.assertIsDisplayed().assertIsEnabled()
                    edit(expected) { button.performTouchInput { click(center) } }
                    val cleared = current
                    assertValue(slider, neutralValue)
                    if (curvePoints != null) button.assertIsNotEnabled()

                    editor.undo()
                    val undone = awaitDocument(before.document)
                    assertEquals(before.history.undo, undone.history.undo)
                    assertEquals(listOf(expected), undone.history.redo)
                    assertValue(slider, editedValue)

                    editor.redo()
                    current = awaitDocument(expected)
                    assertEquals(cleared.history, current.history)
                    assertValue(slider, neutralValue)
                }

                choice(TOOLS, "Exposure").assertIsSelected()
                edit(neutral.copy(grade = Grade(exposure = 2f))) { dragToEnd("Exposure", 0f, 2f) }
                select(TOOLS, "Saturation")
                edit(current.document.copy(precisionSaturation = RegularPrecisionSaturationEdits(1f))) {
                    dragToEnd("Saturation", 0f, 1f)
                }

                select(TOOLS, "Master curve")
                select(MASTER_POINTS, "25% input")
                edit(current.document.copy(precisionCurve = RegularPrecisionCurveEdits(quarter = .5f))) {
                    dragToEnd("25% output", .25f, .5f)
                }
                select(MASTER_POINTS, "50% input")
                val master = RegularPrecisionCurveEdits(quarter = .5f, midpoint = .75f)
                edit(current.document.copy(precisionCurve = master)) { dragToEnd("50% output", .5f, .75f) }

                select(TOOLS, "RGB curves")
                choice(CHANNELS, "Red channel").assertIsSelected()
                select(COMPONENT_POINTS, "25% input")
                edit(current.document.copy(precisionComponentCurves = redCurve)) {
                    dragToEnd("25% output", .25f, .5f)
                }
                select(CHANNELS, "Green channel")
                choice(COMPONENT_POINTS, "50% input").assertIsSelected()
                val greenMidpoint = RegularPrecisionCurveEdits(midpoint = .75f)
                edit(current.document.copy(precisionComponentCurves = redCurve.copy(green = greenMidpoint))) {
                    dragToEnd("50% output", .5f, .75f)
                }
                select(COMPONENT_POINTS, "25% input")
                val green = RegularPrecisionCurveEdits(quarter = .75f, midpoint = .75f)
                edit(current.document.copy(precisionComponentCurves = redCurve.copy(green = green))) {
                    dragToEnd("25% output", .25f, .75f)
                }

                select(TOOLS, "Color mixer")
                choice(MIXER_BANDS, "Red").assertIsSelected()
                select(MIXER_AXES, "Luminance")
                edit(current.document.copy(precisionColorMixer = redLuminance)) {
                    dragToEnd("Red luminance", 0f, -1f)
                }
                select(MIXER_AXES, "Hue")
                val redHueAndLuminance = redLuminance.withBand(ColorBand.RED, ColorMix(hue = 1f, luminance = -1f))
                edit(current.document.copy(precisionColorMixer = redHueAndLuminance)) {
                    dragToEnd("Red hue", 0f, 30f)
                }

                reset(current.document.copy(precisionColorMixer = redLuminance), "Red hue", 30f, 0f)
                select(TOOLS, "RGB curves")
                select(CHANNELS, "Green channel")
                select(COMPONENT_POINTS, "25% input")
                reset(
                    current.document.copy(precisionComponentCurves = redCurve),
                    "25% output", .75f, .25f, COMPONENT_POINTS
                )
                select(TOOLS, "Master curve")
                reset(
                    current.document.copy(precisionCurve = RegularPrecisionCurveEdits()),
                    "50% output", .75f, .5f, MASTER_POINTS
                )
                select(TOOLS, "Saturation")
                reset(current.document.copy(precisionSaturation = RegularPrecisionSaturationEdits()), "Saturation", 1f, 0f)
                select(TOOLS, "Exposure")
                reset(surviving, "Exposure", 2f, 0f)

                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(source, named.content.image)
                assertEquals(surviving, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.savedRef == named.project && it.clean == surviving
                }
                assertEquals(current.history, saved.history)
                assertArrayEquals(original, fixture.read(source))
            }

            fixture.withEditor(compose) { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                val cold = editor.awaitRegular {
                    it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                        it.uri == source && it.precision == identity && it.document == surviving
                }
                editor.exposureValue("+0.00")
                editor.openProject(project, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                        it.uri == source && it.precision == identity && it.document == surviving
                }
                editor.exposureValue("+0.00")
                assertEquals(RegularPrecisionFormat.PNG16, reopened.precisionFormat)
                assertEquals(surviving, reopened.clean)
                assertEquals(saved.history, reopened.history)

                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val recipe = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(surviving, recipe.edits)
                    assertEquals(identity, recipe.precision)
                    assertEquals(RegularPrecisionFormat.PNG16, recipe.precisionFormat)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                assertDeliveredPng(fixture.read(output))
                assertArrayEquals(original, fixture.read(source))
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    private fun choice(row: String, label: String) =
        compose.onNode(hasText(label, substring = false) and hasAnyAncestor(hasTestTag(row)))

    private fun select(row: String, label: String) {
        choice(row, label).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .performTouchInput { click(center) }.assertIsSelected()
    }

    private fun slider(label: String) =
        compose.onNodeWithContentDescription("Adjust " + label, substring = false).assertIsDisplayed().assertIsEnabled()

    private fun assertValue(label: String, expected: Float) {
        assertEquals(label, expected, progress(slider(label)).current, 0f)
    }

    private fun progress(control: SemanticsNodeInteraction) =
        control.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]

    private fun dragToEnd(label: String, start: Float, end: Float) {
        val control = slider(label)
        val range = progress(control)
        assertEquals(label, start, range.current, 0f)
        assertEquals(label, end, if (end < start) range.range.start else range.range.endInclusive, 0f)
        control.performTouchInput {
            swipe(center, Offset(if (end < start) 1f else width - 1f, center.y), durationMillis = 360)
        }
        assertValue(label, end)
    }

    private fun sourcePng(): ByteArray {
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { output ->
            output.writeLong(PNG_MAGIC)
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(WIDTH)
                it.writeInt(HEIGHT)
                it.write(byteArrayOf(16, 6, 0, 0, 0))
            }
            writeChunk(output, "IHDR", header.toByteArray())
            writeChunk(output, "sRGB", byteArrayOf(0))
            val compressed = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(compressed)).use { rows ->
                repeat(HEIGHT) {
                    rows.writeByte(0)
                    SOURCE_ROW.forEach(rows::writeShort)
                }
            }
            writeChunk(output, "IDAT", compressed.toByteArray())
            writeChunk(output, "IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun writeChunk(output: DataOutputStream, name: String, payload: ByteArray) {
        val tag = name.toByteArray(Charsets.US_ASCII)
        output.writeInt(payload.size)
        output.write(tag)
        output.write(payload)
        output.writeInt(CRC32().apply { update(tag); update(payload) }.value.toInt())
    }

    private fun assertDeliveredPng(bytes: ByteArray) {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { input ->
            assertEquals(PNG_MAGIC, input.readLong())
            while (true) {
                val size = input.readInt()
                check(size in 0..bytes.size)
                val tag = ByteArray(4).also(input::readFully)
                val payload = ByteArray(size).also(input::readFully)
                assertEquals(CRC32().apply { update(tag); update(payload) }.value.toInt(), input.readInt())
                val name = tag.toString(Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use {
                        assertEquals(WIDTH, it.readInt())
                        assertEquals(HEIGHT, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                    "gAMA" -> assertEquals(45_455, DataInputStream(payload.inputStream()).readInt())
                    "IDAT" -> compressed.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        break
                    }
                    else -> error("Unexpected PNG chunk " + name)
                }
            }
            assertEquals(-1, input.read())
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunks)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            repeat(HEIGHT) {
                assertEquals(0, rows.readUnsignedByte())
                assertArrayEquals(DELIVERED_ROW, IntArray(WIDTH * 4) { rows.readUnsignedShort() })
            }
            assertEquals(-1, rows.read())
        }
    }

    private companion object {
        const val WIDTH = 6
        const val HEIGHT = 4
        const val TOOLS = "regular-develop-tools"
        const val MASTER_POINTS = "regular-master-curve-points"
        const val CHANNELS = "regular-component-curve-channels"
        const val COMPONENT_POINTS = "regular-component-curve-points"
        const val MIXER_BANDS = "regular-color-mixer-bands"
        const val MIXER_AXES = "regular-color-mixer-axes"
        val PNG_MAGIC = 0x89504e470d0a1a0auL.toLong()
        val SOURCE_ROW = intArrayOf(
            35199, 20000, 20000, 32769, 20000, 20000, 20000, 65535,
            20003, 20003, 20003, 50001, 0, 40001, 0, 65535,
            64000, 11001, 13500, 0, 65535, 65535, 65535, 12345
        )
        // Independent linear Hermite and sRGB transfer: the Red quarter maps .25 to .5.
        // The resulting red hue halves linear RGB in the first three pixels. Bright green,
        // fully transparent hidden RGB, and white remain exact, as does all straight alpha.
        val DELIVERED_ROW = intArrayOf(
            35199, 14079, 14079, 32769, 21963, 14079, 14079, 65535,
            21966, 14081, 14081, 50001, 0, 40001, 0, 65535,
            64000, 11001, 13500, 0, 65535, 65535, 65535, 12345
        )
    }
}
