package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionColorMixerRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun individualRedControlsCancelHeldDraftAndKeepExactSourceThroughNamedOpenAndExportRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val name = "Native color mixer"
        val sentinel = byteArrayOf(44, 73, 19, 10)
        val neutral = RegularPrecisionColorMixerEdits.NEUTRAL
        val hue = neutral.withBand(ColorBand.RED, ColorMix(hue = 1f))
        val saturation = hue.withBand(ColorBand.RED, ColorMix(hue = 1f, saturation = 1f))
        val all = saturation.withBand(ColorBand.RED, ColorMix(hue = 1f, saturation = 1f, luminance = -1f))
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("precision-color-mixer-source", original)
            val output = fixture.png("precision-color-mixer-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            lateinit var opened: NativeRegularState
            lateinit var waiting: PendingExport

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val before = editor.awaitRegular { it.uri == uri && it.precision == identity }
                editor.exposureValue("+0.00")
                touch("Color mixer", scroll = true)
                val redHue = slider("Red hue")
                assertEquals(0f, value(redHue), 0f)
                redHue.performTouchInput {
                    down(0, center)
                    moveTo(0, Offset(width * .66f, center.y), delayMillis = 60)
                    moveTo(0, Offset(width * .81f, center.y), delayMillis = 60)
                }
                try {
                    assertTrue("The real held gesture must move Red hue", value(redHue) > 0f)
                    choice("Orange", BANDS).assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { choose -> assertTrue(choose()) }
                    redHue.assertDoesNotExist()
                    assertEquals(0f, value(slider("Orange hue")), 0f)
                } finally {
                    compose.onRoot().performTouchInput { up(0) }
                }
                choice("Red", BANDS).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                assertEquals(0f, value(slider("Red hue")), 0f)
                assertEquals(before, editor.awaitRegular { it.ownerId == before.ownerId })
                assertArrayEquals(original, fixture.read(uri))
                assertArrayEquals(sentinel, fixture.read(output))

                drag("Red hue", 30f)
                val appliedHue = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionColorMixer == hue }
                assertEquals(before.history.undo + before.document, appliedHue.history.undo)
                assertEquals(before.document.copy(precisionColorMixer = hue), appliedHue.document)

                choice("Saturation", AXES).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                drag("Red saturation", 100f)
                val appliedSat = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document.precisionColorMixer == saturation
                }
                assertEquals(appliedHue.history.undo + appliedHue.document, appliedSat.history.undo)
                assertEquals(appliedHue.document.copy(precisionColorMixer = saturation), appliedSat.document)

                choice("Luminance", AXES).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                drag("Red luminance", -1f)
                val edited = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionColorMixer == all }
                assertEquals(appliedSat.history.undo + appliedSat.document, edited.history.undo)
                assertEquals(appliedSat.document.copy(precisionColorMixer = all), edited.document)
                assertThrows(IllegalArgumentException::class.java) { edited.copy(precision = null) }
                editor.undo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == appliedSat.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == edited.ownerId && it.document == edited.document }

                editor.saveProject(name)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(edited.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == edited.ownerId && it.savedRef == named.project &&
                    it.document == edited.document && it.clean == edited.document }
            }

            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(name)
                opened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                touch("Options")
                touch("Export image…", scroll = true)
                compose.waitUntil(15_000) { journal.read(ExportWorkspace.PHOTO)?.phase == PendingExportPhase.PICKING }
                waiting = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                val request = requireNotNull(PhotoExportRequest.decode(waiting))
                assertEquals(opened.document, request.edits)
                assertEquals(identity, request.precision)
                assertEquals(opened.ownerId, waiting.nativeOwnerId)
                assertNull(waiting.destination)
                assertThrows(IllegalArgumentException::class.java) { request.copy(precision = null) }
                val wrapper = requireNotNull(PendingImageRecipe.decode(waiting.recipe))
                val invalid = JSONObject(wrapper.payload).put("colorMixer", "0".repeat(192))
                assertNull(PhotoExportRequest.decode(waiting.copy(
                    recipe = wrapper.copy(payload = invalid.toString()).encode()
                )))
                assertArrayEquals(sentinel, fixture.read(output))
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == opened.savedRef &&
                    it.uri == uri && it.precision == identity && it.document == opened.document }
                editor.waitText("Retry export")
                assertEquals(waiting, journal.read(ExportWorkspace.PHOTO))
                touch("Retry export")
                editor.deliverPngExport(output) {
                    val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertNotEquals(waiting.id, retry.id)
                    assertEquals(waiting.recipe, retry.recipe)
                    assertEquals(recovered.ownerId, retry.nativeOwnerId)
                    assertEquals(recovered.document, PhotoExportRequest.decode(retry)?.edits)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent IEC inverse/forward transfer and XYZ Y with a (1,.5,0) hue basis.
                // Red neighboring pixels change while green, gray, blue and hidden RGB stay exact.
                assertRows(fixture.read(output), intArrayOf(
                    38877, 31892, 22102, 65535, 29514, 22217, 9110, 22222,
                    16000, 52000, 16000, 50000, 32000, 32000, 32000, 45000,
                    16000, 16000, 52000, 65535, 64000, 24000, 24000, 0
                ))
                assertArrayEquals(original, fixture.read(uri))
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(recovered, editor.awaitRegular { it.ownerId == recovered.ownerId })
            }
        }
    }

    @Test fun redMixerSaturationAndLuminanceResetIndependentlyThroughNamedPng16() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(digest, original.size.toLong(), WIDTH, HEIGHT)
        val name = "Reset Red mixer controls"
        val sentinel = byteArrayOf(37, 15, 83)
        val neutral = RegularPrecisionColorMixerEdits.NEUTRAL
        val red = ColorMix(hue = 1f, saturation = 1f, luminance = -1f)
        val blue = ColorMix(luminance = 1f)

        fun select(label: String, group: String) {
            val target = choice(label, group).performScrollTo().assertIsDisplayed().assertIsEnabled()
            target.performTouchInput { click(center) }
            target.assertIsSelected()
        }

        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("mixer-reset-original", original)
            val output = fixture.png("mixer-reset-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(uri)
                val opened = editor.awaitRegular { it.uri == uri && it.precision == identity }
                assertEquals(neutral, opened.document.precisionColorMixer)
                editor.exposureValue("+0.00")
                touch("Color mixer", scroll = true)

                fun awaitEdit(previous: NativeRegularState, mixer: RegularPrecisionColorMixerEdits): NativeRegularState {
                    val expected = previous.document.copy(precisionColorMixer = mixer)
                    val next = editor.awaitRegular {
                        it.ownerId == previous.ownerId && it.document == expected &&
                            it.contentRevision == previous.contentRevision + 1
                    }
                    assertEquals(opened.uri, next.uri)
                    assertEquals(opened.sourceId, next.sourceId)
                    assertEquals(opened.sourceRevision, next.sourceRevision)
                    assertEquals(identity, next.precision)
                    assertEquals(opened.precisionFormat, next.precisionFormat)
                    assertEquals(opened.savedRef, next.savedRef)
                    assertEquals(opened.clean, next.clean)
                    assertEquals(previous.history.undo + previous.document, next.history.undo)
                    assertTrue(next.history.redo.isEmpty())
                    return next
                }

                choice("Red", BANDS).assertIsSelected()
                choice("Hue", AXES).assertIsSelected()
                drag("Red hue", 30f)
                val hue = awaitEdit(opened, neutral.withBand(ColorBand.RED, ColorMix(hue = red.hue)))
                select("Saturation", AXES)
                drag("Red saturation", 100f)
                val saturation = awaitEdit(hue, neutral.withBand(ColorBand.RED, red.copy(luminance = 0f)))
                select("Luminance", AXES)
                drag("Red luminance", -1f)
                val redAuthored = awaitEdit(saturation, neutral.withBand(ColorBand.RED, red))
                select("Blue", BANDS)
                drag("Blue luminance", 1f)
                val mixer = neutral.withBand(ColorBand.RED, red).withBand(ColorBand.BLUE, blue)
                val authored = awaitEdit(redAuthored, mixer)

                select("Red", BANDS)
                select("Saturation", AXES)
                assertEquals(100f, value(slider("Red saturation")), 0f)
                touch("Reset", scroll = true)
                val saturationReset = awaitEdit(authored, mixer.withBand(ColorBand.RED, red.copy(saturation = 0f)))
                assertEquals(0f, value(slider("Red saturation")), 0f)

                select("Luminance", AXES)
                assertEquals(-1f, value(slider("Red luminance")), 0f)
                touch("Reset", scroll = true)
                val bothReset = awaitEdit(saturationReset, mixer.withBand(ColorBand.RED, ColorMix(hue = red.hue)))
                assertEquals(0f, value(slider("Red luminance")), 0f)

                editor.undo()
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == saturationReset.document &&
                        it.history.undo == saturationReset.history.undo && it.history.redo == listOf(bothReset.document)
                }
                editor.undo()
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == authored.document &&
                        it.history.undo == authored.history.undo &&
                        it.history.redo == listOf(bothReset.document, saturationReset.document)
                }
                editor.redo()
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == saturationReset.document &&
                        it.history.undo == saturationReset.history.undo && it.history.redo == listOf(bothReset.document)
                }
                editor.redo()
                editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.document == bothReset.document && it.history == bothReset.history
                }

                editor.saveProject(name, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, name))
                assertEquals(uri, named.content.image)
                assertEquals(bothReset.document, named.content.document)
                saved = editor.awaitRegular {
                    it.ownerId == opened.ownerId && it.uri == uri && it.precision == identity &&
                        it.savedRef == named.project && it.document == bothReset.document && it.clean == bothReset.document
                }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular {
                    it.ownerId == saved.ownerId && it.uri == uri && it.precision == identity &&
                        it.savedRef == saved.savedRef && it.document == saved.document
                }
                editor.openProject(name, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != cold.ownerId && it.uri == uri && it.precision == identity &&
                        it.savedRef == cold.savedRef && it.document == cold.document && it.clean == cold.document
                }
                assertEquals(saved.precisionFormat, reopened.precisionFormat)
                editor.openMountedPhotoOption("Export image…")
                editor.deliverPngExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(PendingExportPhase.PICKING, pending.phase)
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertEquals(reopened.document, request.edits)
                    assertEquals(identity, request.precision)
                    assertNull(pending.destination)
                    assertArrayEquals(sentinel, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
            // Inverse/forward IEC sRGB and fixed XYZ Y: Red keeps the (1,.5,0) hue basis at
            // original chroma and exposure. Blue keeps +1 EV. Green, gray and hidden RGB stay exact.
            assertRows(fixture.read(output), intArrayOf(
                49375, 44516, 38850, 65535, 36819, 31673, 25176, 22222,
                16000, 52000, 16000, 50000, 32000, 32000, 32000, 45000,
                22564, 22564, 65535, 65535, 64000, 24000, 24000, 0
            ))
            assertArrayEquals(original, fixture.read(uri))
        }
    }

    private fun slider(label: String): SemanticsNodeInteraction =
        compose.onNodeWithContentDescription("Adjust " + label, substring = false)
            .assertIsDisplayed().assertIsEnabled()

    private fun value(slider: SemanticsNodeInteraction) =
        slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun choice(label: String, group: String) =
        compose.onNode(hasText(label, substring = false) and hasAnyAncestor(hasTestTag(group)))

    private fun touch(label: String, scroll: Boolean = false) {
        val node = compose.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun drag(label: String, amount: Float) {
        val control = slider(label)
        control.performTouchInput {
            swipe(center, Offset(if (amount < 0f) 1f else width - 1f, center.y), durationMillis = 360)
        }
        assertEquals("Physical " + label + " drag", amount, value(control), 0f)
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
        const val BANDS = "regular-color-mixer-bands"
        const val AXES = "regular-color-mixer-axes"
        val STOCK_ROW = intArrayOf(
            52500, 43000, 43000, 65535, 40000, 30000, 30000, 22222,
            16000, 52000, 16000, 50000, 32000, 32000, 32000, 45000,
            16000, 16000, 52000, 65535, 64000, 24000, 24000, 0
        )
    }
}
