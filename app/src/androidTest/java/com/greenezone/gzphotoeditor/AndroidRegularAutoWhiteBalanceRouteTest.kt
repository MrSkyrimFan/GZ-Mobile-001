package com.greenezone.gzphotoeditor

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularAutoWhiteBalanceRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun trustedNativeWhiteBalancePersistsAndRefusesAColorDominantOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = fixturePng(true)
        val colored = fixturePng(false)
        val project = "Native auto white balance"
        val sentinel = byteArrayOf(8, 35, 53)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("linear-neutral-cast", original)
            val colorSource = fixture.png("linear-colored-original", colored)
            val destination = fixture.png("auto-white-balance-output", sentinel)
            lateinit var exact: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                val baseline = editor.awaitRegular { it.uri == source && it.precision != null }
                assertTrue(baseline.document.precisionWhiteBalance.isNeutral)
                showAutoWhiteBalance()
                pressAutoWhiteBalance()
                editor.waitText("Auto white balance applied")
                val corrected = editor.awaitRegular {
                    it.ownerId == baseline.ownerId && !it.document.precisionWhiteBalance.isNeutral
                }
                val chosen = corrected.document.precisionWhiteBalance
                assertEquals(-.55f, chosen.warmth, .005f)
                assertEquals(.35f, chosen.tint, .005f)
                assertEquals(baseline.document.copy(precisionWhiteBalance = chosen), corrected.document)
                assertEquals(baseline.history.undo.size + 1, corrected.history.undo.size)
                assertEquals(baseline.document, corrected.history.undo.last())
                pressAutoWhiteBalance()
                editor.waitText("Auto white balance is already applied.")
                assertEquals(corrected, editor.awaitRegular { it.ownerId == baseline.ownerId })
                editor.undo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == baseline.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == corrected.document }
                editor.saveProject(project)
                exact = editor.awaitRegular { it.savedRef?.name == project && it.clean == corrected.document }
            }
            fixture.withEditor(compose) { editor ->
                editor.openProject(project)
                val reopened = editor.awaitRegular {
                    it.ownerId != exact.ownerId && it.savedRef == exact.savedRef && it.document == exact.document
                }
                assertEquals(exact.precision, reopened.precision)
                assertEquals(exact.reset, reopened.reset)
                assertEquals(exact.history, reopened.history)
                editor.sendExport(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 40 × 24 · 16-bit PNG", substring = true)
                val sample = exactExportSample(fixture.read(destination), x = 15, y = 10)
                assertEquals(65535, sample[3])
                val expected = intArrayOf(37628, 37627, 37627)
                for (channel in 0..2) {
                    assertTrue("Native RGB16 ${sample.contentToString()} expected ${expected.contentToString()}",
                        abs(sample[channel] - expected[channel]) <= 3)
                }
                assertTrue(abs(sample[1] - sample[0]) <= 3)
                assertTrue(abs(sample[1] - sample[2]) <= 3)

                editor.openPrecisionPng(colorSource)
                val different = editor.awaitRegular { it.ownerId != reopened.ownerId && it.uri == colorSource }
                showAutoWhiteBalance()
                pressAutoWhiteBalance()
                editor.waitText("No reliable neutral areas found for auto white balance.")
                assertEquals(different, editor.awaitRegular { it.ownerId == different.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(colored, fixture.read(colorSource))
        }
    }

    @Test fun autoToneCommitsAOneStepRecipeAndExportsIndependentNativeSamples() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = grayscaleTonePng(flat = false)
        val flat = grayscaleTonePng(flat = true)
        val project = "Native auto tone"
        val sentinel = byteArrayOf(29, 8, 43)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("auto-tone-source", original)
            val flatSource = fixture.png("auto-tone-flat", flat)
            val destination = fixture.png("auto-tone-output", sentinel)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                val baseline = editor.awaitRegular { it.uri == source && it.precision != null }
                editor.setExposure(-.25f, "-0.25")
                val manual = editor.awaitRegular { it.ownerId == baseline.ownerId && it.document.grade.exposure == -.25f }
                pressAutoTone()
                editor.waitText("Auto tone applied")
                val adjusted = editor.awaitRegular {
                    it.ownerId == baseline.ownerId && !it.document.precisionTone.isNeutral
                }
                val chosen = adjusted.document.precisionTone
                assertEquals(.45f, adjusted.document.grade.exposure, .000001f)
                assertEquals(-.51009876f, chosen.highlightsEv, .0001f)
                assertEquals(.12f, chosen.shadowsEv, 0f)
                assertEquals(manual.document.copy(grade = manual.document.grade.copy(exposure = .45f),
                    precisionTone = chosen), adjusted.document)
                assertEquals(manual.history.undo + manual.document, adjusted.history.undo)
                assertEquals(manual.precision, adjusted.precision)
                assertEquals(manual.reset, adjusted.reset)

                pressAutoTone()
                editor.waitText("Auto tone is already applied.")
                assertEquals(adjusted, editor.awaitRegular { it.ownerId == baseline.ownerId })
                editor.undo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == manual.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == adjusted.document }
                editor.saveProject(project)
                saved = editor.awaitRegular { it.savedRef?.name == project && it.clean == adjusted.document }
            }
            fixture.withEditor(compose) { editor ->
                editor.openProject(project)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.savedRef == saved.savedRef && it.document == saved.document
                }
                assertEquals(saved.precision, reopened.precision)
                assertEquals(saved.reset, reopened.reset)
                assertEquals(saved.history, reopened.history)
                editor.sendExport(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 40 × 24 · 16-bit PNG", substring = true)
                val result = fixture.read(destination)
                assertEquals(0, exactExportSample(result, x = 0, y = 10)[3])
                for ((x, expected) in listOf(1 to 0, 5 to 8360, 15 to 29282, 36 to 63775)) {
                    val sample = exactExportSample(result, x = x, y = 10)
                    assertEquals(65535, sample[3])
                    assertTrue("Native RGB16 at x=$x: " + sample.contentToString() + ", expected gray $expected",
                        sample.take(3).all { abs(it - expected) <= 3 })
                }
                editor.openPrecisionPng(flatSource)
                val flatOwner = editor.awaitRegular { it.ownerId != reopened.ownerId && it.uri == flatSource }
                pressAutoTone()
                editor.waitText("This photo has too little tone variation for auto tone.")
                assertEquals(flatOwner, editor.awaitRegular { it.ownerId == flatOwner.ownerId })
            }
            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(flat, fixture.read(flatSource))
        }
    }

    @Test fun autoToneMetersTheCurrentOpticalEditsBeforeItsToneBands() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = grayscaleTonePng(flat = false)
        val sentinel = byteArrayOf(9, 41)
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("auto-tone-optics-source", original)
            val destination = fixture.png("auto-tone-optics-output", sentinel)
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                val baseline = editor.awaitRegular { it.uri == source && it.precision != null }
                compose.onNodeWithText("Edge light", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithContentDescription("Adjust Edge light", substring = false)
                    .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { set ->
                        assertTrue(set(-1f))
                    }
                val optics = editor.awaitRegular { it.ownerId == baseline.ownerId && it.document.precisionLens.edgeLight == -1f }
                compose.onNodeWithText("Exposure", substring = false).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                pressAutoTone()
                editor.waitText("Auto tone applied")
                val adjusted = editor.awaitRegular {
                    it.ownerId == baseline.ownerId && !it.document.precisionTone.isNeutral
                }
                // The independently sorted developed bright tail is 1.4927574 at p97.
                val chosen = adjusted.document.precisionTone
                assertEquals(-.1172471f, adjusted.document.grade.exposure, .0001f)
                assertEquals(-.55f, chosen.highlightsEv, .00001f)
                assertEquals(.12f, chosen.shadowsEv, 0f)
                assertEquals(optics.document.copy(grade = optics.document.grade.copy(exposure = adjusted.document.grade.exposure),
                    precisionTone = chosen), adjusted.document)
                assertEquals(optics.history.undo + optics.document, adjusted.history.undo)
                editor.sendExport(destination) { assertArrayEquals(sentinel, fixture.read(destination)) }
                editor.waitText("Saved 40 × 24 · 16-bit PNG", substring = true)
                val sample = exactExportSample(fixture.read(destination), x = 36, y = 10)
                assertEquals(65535, sample[3])
                assertTrue("Independent processed native gray 57628, got " + sample.contentToString(),
                    sample.take(3).all { abs(it - 57628) <= 3 })
            }
            assertArrayEquals(original, fixture.read(source))
        }
    }

    private fun pressAutoTone() {
        compose.onNodeWithTag("regular-develop-auto-tone").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun showAutoWhiteBalance() {
        compose.onNodeWithText("Warmth", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun pressAutoWhiteBalance() {
        compose.onNodeWithTag("regular-develop-auto-white-balance").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun fixturePng(hasReliableNeutrals: Boolean): ByteArray = fixtureRgb16 { x, y ->
        val green = .12 + y * .017
        if (hasReliableNeutrals && x < WIDTH - 6)
            doubleArrayOf(1.0359919302706249 * green, green, .8688203470907645 * green)
        else doubleArrayOf(.58, .07, .08)
    }

    private fun grayscaleTonePng(flat: Boolean): ByteArray = fixtureRgb16 { x, _ ->
        val gray = when {
            flat -> .12
            x <= 1 -> 0.0
            x < 12 -> .01
            x < 32 -> .12
            else -> .98
        }
        doubleArrayOf(gray, gray, gray)
    }

    private fun fixtureRgb16(sample: (x: Int, y: Int) -> DoubleArray): ByteArray {
        fun encode(value: Double): Int {
            val encoded = if (value <= .0031308) value * 12.92 else 1.055 * value.pow(1.0 / 2.4) - .055
            return (65535 * encoded).roundToInt()
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use { pixels ->
            for (y in 0 until HEIGHT) {
                pixels.writeByte(0)
                for (x in 0 until WIDTH) {
                    for (value in sample(x, y)) pixels.writeShort(encode(value))
                    pixels.writeShort(if (x == 0) 0 else 65535)
                }
            }
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(WIDTH)
            it.writeInt(HEIGHT)
            it.write(byteArrayOf(16, 6, 0, 0, 0))
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { out ->
            out.writeLong(0x89504e470d0a1a0aUL.toLong())
            for ((type, bytes) in listOf(
                "IHDR" to header.toByteArray(), "sRGB" to byteArrayOf(0),
                "IDAT" to compressed.toByteArray(), "IEND" to ByteArray(0)
            )) {
                val name = type.toByteArray(Charsets.US_ASCII)
                out.writeInt(bytes.size)
                out.write(name)
                out.write(bytes)
                out.writeInt(CRC32().apply { update(name); update(bytes) }.value.toInt())
            }
        }
        return png.toByteArray()
    }

    private fun exactExportSample(png: ByteArray, x: Int, y: Int): IntArray {
        val comp = ByteArrayOutputStream()
        DataInputStream(png.inputStream()).use { input ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
            while (true) {
                val size = input.readInt()
                assertTrue(size in 0..65536)
                val kind = ByteArray(4).also(input::readFully)
                val value = ByteArray(size).also(input::readFully)
                assertEquals(CRC32().apply { update(kind); update(value) }.value.toInt(), input.readInt())
                when (kind.toString(Charsets.US_ASCII)) {
                    "IHDR" -> DataInputStream(value.inputStream()).use {
                        assertEquals(WIDTH, it.readInt())
                        assertEquals(HEIGHT, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also(it::readFully))
                    }
                    "IDAT" -> comp.write(value)
                    "IEND" -> {
                        assertEquals(-1, input.read())
                        break
                    }
                }
            }
        }
        return DataInputStream(InflaterInputStream(comp.toByteArray().inputStream())).use { samples ->
            val row = ByteArray(WIDTH * 8)
            repeat(y + 1) {
                assertEquals(0, samples.readUnsignedByte())
                samples.readFully(row)
            }
            val at = x * 8
            IntArray(4) {
                val index = at + it * 2
                (row[index].toInt() and 255) * 256 + (row[index + 1].toInt() and 255)
            }
        }
    }

    private companion object {
        const val WIDTH = 40
        const val HEIGHT = 24
    }
}
