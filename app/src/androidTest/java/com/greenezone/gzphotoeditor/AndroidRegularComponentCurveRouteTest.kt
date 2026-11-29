package com.greenezone.gzphotoeditor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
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
class AndroidRegularComponentCurveRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun physicalRgbChannelsKeepIndependentHistoryAndLateControlsCannotChangeAnotherOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = photoRgba16()
        val other = photoRgba16(STOCK_ROW.copyOf().apply { this[1] = 21500 })
        val identity = fingerprint(original)
        val otherIdentity = fingerprint(other)
        val projectName = "Native RGB channels"
        val otherName = "Protected RGB peer"
        val untouched = byteArrayOf(81, 4, 125, 73)
        val red = RegularPrecisionChannelCurvesEdits(red = RegularPrecisionCurveEdits(quarter = .5f))
        val green = red.copy(green = RegularPrecisionCurveEdits(midpoint = .75f))
        val complete = green.copy(blue = RegularPrecisionCurveEdits(threeQuarters = .5f))

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("native-rgb-component-source", original)
            val peerSource = fixture.png("native-rgb-component-peer", other)
            val output = fixture.png("native-rgb-component-export", untouched)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(peerSource)
                val peer = editor.awaitRegular { it.uri == peerSource && it.precision == otherIdentity }
                editor.exposureValue("+0.00")
                editor.setExposure(.25f, "+0.25")
                val editedPeer = editor.awaitRegular { it.ownerId == peer.ownerId && it.document.grade.exposure == .25f }
                editor.saveProject(otherName)
                val namedPeer = requireNotNull(ProjectStore.loadNamed(fixture.storage, otherName))
                editor.awaitRegular {
                    it.ownerId == peer.ownerId && it.savedRef == namedPeer.project && it.clean == editedPeer.document
                }

                editor.openPrecisionPng(source)
                val before = editor.awaitRegular { it.uri == source && it.precision == identity }
                editor.exposureValue("+0.00")
                openCurves()
                compose.onNodeWithText("Red channel", substring = false).assertIsDisplayed().assertIsSelected()
                touch("25% input")
                moveToEndpoint("25% output", startValue = .25f, target = .5f, right = true)
                val redOnly = editor.awaitRegular { it.ownerId == before.ownerId && it.document.precisionComponentCurves == red }
                assertEquals(before.document.copy(precisionComponentCurves = red), redOnly.document)
                assertEquals(before.history.undo + before.document, redOnly.history.undo)

                selectChannel("Green channel")
                val mid = slider("50% output")
                mid.performTouchInput {
                    down(0, center)
                    moveTo(0, Offset(width * .33f, center.y), delayMillis = 60)
                    moveTo(0, Offset(width * .18f, center.y), delayMillis = 60)
                }
                val expiredGreenReset = try {
                    val draft = mid.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    assertTrue("The held Green drag must change the live midpoint. Observed " + draft, draft < .5f)
                    val reset = retainedReset()
                    // Switch the actual selected channel while the first pointer is still held.
                    compose.onNodeWithText("Blue channel", substring = false).assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick) { select -> assertTrue(select()) }
                    compose.onNodeWithText("Blue channel", substring = false).assertIsSelected()
                    reset
                } finally {
                    compose.onRoot().performTouchInput { up(0) }
                }
                assertEquals(redOnly, editor.awaitRegular { it.ownerId == before.ownerId })

                selectChannel("Green channel")
                moveToEndpoint("50% output", startValue = .5f, target = .75f, right = true)
                val redGreen = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document.precisionComponentCurves == green
                }
                assertEquals(redOnly.document.copy(precisionComponentCurves = green), redGreen.document)
                assertEquals(redOnly.history.undo + redOnly.document, redGreen.history.undo)
                compose.runOnIdle { expiredGreenReset() }
                assertEquals(.75f, slider("50% output").fetchSemanticsNode()
                    .config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
                assertEquals(redGreen, editor.awaitRegular { it.ownerId == before.ownerId })

                selectChannel("Blue channel")
                touch("75% input")
                moveToEndpoint("75% output", startValue = .75f, target = .5f, right = false)
                val finished = editor.awaitRegular {
                    it.ownerId == before.ownerId && it.document.precisionComponentCurves == complete
                }
                assertEquals(redGreen.document.copy(precisionComponentCurves = complete), finished.document)
                assertEquals(redGreen.history.undo + redGreen.document, finished.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == redGreen.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == before.ownerId && it.document == finished.document }
                editor.saveProject(projectName)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, projectName))
                assertEquals(finished.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == before.ownerId && it.savedRef == named.project &&
                    it.document == finished.document && it.clean == finished.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == source && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                editor.openProject(projectName)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == source && it.precision == identity && it.document == saved.document }
                editor.exposureValue("+0.00")
                openCurves()
                val expiredOwnerReset = retainedReset()
                editor.sendExport(output) {
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val recipe = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(reopened.document, recipe.edits)
                    assertEquals(identity, recipe.precision)
                    assertEquals(reopened.ownerId, pending.nativeOwnerId)
                    assertArrayEquals(untouched, fixture.read(output))
                }
                editor.waitText("Saved 6 × 4 · 16-bit PNG", substring = true)
                // Independent linear Hermite and IEC transfer for the three distinct component edits.
                // Straight alpha and hidden color keep the stored source samples.
                assertRows(fixture.read(output), intArrayOf(
                    51917, 31774, 18029, 20001, 25243, 39724, 48192, 65535,
                    45930, 30108, 31002, 45000, 2009, 2987, 7000, 65535,
                    64000, 59000, 45000, 0, 65535, 65535, 65535, 22222
                ))
                assertArrayEquals(original, fixture.read(source))
                assertNull(journal.read(ExportWorkspace.PHOTO))

                editor.openProject(otherName)
                val peer = editor.awaitRegular { it.ownerId != reopened.ownerId && it.uri == peerSource &&
                    it.precision == otherIdentity && it.document.grade.exposure == .25f && it.savedRef != null }
                compose.runOnIdle { expiredOwnerReset() }
                editor.exposureValue("+0.25")
                assertEquals(peer, editor.awaitRegular { it.ownerId == peer.ownerId })
                assertArrayEquals(other, fixture.read(peerSource))
            }
        }
    }

    private fun fingerprint(bytes: ByteArray): RegularPrecisionSource.Identity {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return RegularPrecisionSource.Identity(digest, bytes.size.toLong(), WIDTH, HEIGHT)
    }

    private fun openCurves() {
        touch("RGB curves")
        compose.onNodeWithTag("regular-component-curve-graph").assertIsDisplayed()
    }

    private fun selectChannel(label: String) {
        touch(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsSelected()
    }

    private fun touch(label: String) {
        compose.onNodeWithText(label, substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun slider(label: String) = compose.onNodeWithContentDescription("Adjust " + label, substring = false)
        .assertIsDisplayed().assertIsEnabled()

    private fun moveToEndpoint(label: String, startValue: Float, target: Float, right: Boolean) {
        val control = slider(label)
        val before = control.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(startValue, before.current, 0f)
        assertEquals(target, if (right) before.range.endInclusive else before.range.start, 0f)
        control.performTouchInput {
            val end = Offset(if (right) width - 1f else 1f, center.y)
            swipe(center, end, durationMillis = 360)
        }
        assertEquals(target, control.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
    }

    private fun retainedReset(): () -> Boolean = requireNotNull(
        compose.onNodeWithText("Reset curve", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action
    )

    private fun photoRgba16(row: IntArray = STOCK_ROW): ByteArray {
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
