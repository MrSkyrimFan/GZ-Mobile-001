package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCanvasSetup
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPrecisionBridge
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularDevelopLooks
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorGradeEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionGradeRgb
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularWhiteBalanceEdits
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProWorkBaseline
import com.greenezone.gzphotoeditor.editor.NativeManifestRef
import com.greenezone.gzphotoeditor.editor.NativeProContextTool
import com.greenezone.gzphotoeditor.editor.NativeProContextViewport
import com.greenezone.gzphotoeditor.editor.NativeProViewContext
import com.greenezone.gzphotoeditor.editor.NativeProViewTarget
import com.greenezone.gzphotoeditor.editor.NativeProState
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.SavedProject
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.ProViewportSemanticsKey
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularDevelopLookTags
import com.greenezone.gzphotoeditor.ui.nativeWorkMessage
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTiffSharpeningRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun clockwiseTiffKeepsOrientedRgbaAndNamedOriginal() = verifyOrientedTiff()

    @Test fun deflatedTiffKeepsOrientedRgbaAndNamedOriginal() = verifyOrientedTiff(::deflateTiffFixtureStrip)

    @Test fun lzwTiffKeepsOrientedRgbaAndNamedOriginal() = verifyOrientedTiff(::lzwTiffFixtureStrip)

    @Test fun planarTiffKeepsOrientedRgbaAndNamedOriginal() = verifyOrientedTiff(::separateTiffFixturePlanes)

    @Test fun tiledTiffKeepsOrientedRgbaAndNamedOriginal() = verifyOrientedTiff(::deflateTiffFixtureTile)

    @Test fun associatedTiledTiffRestoresStraightRgbaAndKeepsTheNamedOriginal() =
        verifyOrientedTiff(encode = ::deflateTiffFixtureTile, associatedAlpha = true)

    private fun verifyOrientedTiff(encode: (ByteArray) -> ByteArray = { it }, associatedAlpha: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PrecisionTiff16.ColorSpace.SRGB
        val colors = listOf(
            intArrayOf(65_535, 0, 0), intArrayOf(0, 65_535, 0), intArrayOf(0, 0, 65_535),
            intArrayOf(65_535, 65_535, 0), intArrayOf(0, 65_535, 65_535), intArrayOf(65_535, 0, 65_535)
        )
        val alpha = intArrayOf(65_535, 32_768, 0, 16_384, 49_152, 65_535)
        val bytes = ByteArrayOutputStream()
        PrecisionTiff16.writeLinearRgb(3, 2, bytes, profile, PrecisionWorkingProfiles.bytes(profile),
            hasAlpha = true) { y, row ->
            for (x in 0..2) {
                val stored = y * 3 + x
                for (channel in 0..2) row[x * 4 + channel] = colors[stored][channel] / 65_535f
                row[x * 4 + 3] = alpha[stored] / 65_535f
            }
        }
        val uncompressed = bytes.toByteArray().also { media ->
            val header = ByteBuffer.wrap(media).order(ByteOrder.LITTLE_ENDIAN)
            header.putShort(tiffFieldOffset(header, 274), 6)
        }
        if (associatedAlpha) {
            val header = ByteBuffer.wrap(uncompressed).order(ByteOrder.LITTLE_ENDIAN)
            header.putShort(tiffFieldOffset(header, 338), 1)
            val stripStart = header.getInt(tiffFieldOffset(header, 273))
            for (index in alpha.indices) {
                // Each fixture channel is zero or full intensity before multiplication.
                for (channel in 0..2) {
                    val premultiplied = if (colors[index][channel] == 0) 0 else alpha[index]
                    header.putShort(stripStart + index * 8 + channel * 2, premultiplied.toShort())
                }
            }
        }
        val original = encode(uncompressed)
        val project = "Oriented TIFF"
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.tiff("clockwise", original)
            val destination = fixture.tiff("clockwise-output", SENTINEL)
            lateinit var originalIdentity: RegularPrecisionSource.Identity
            fixture.withEditor(compose) { editor ->
                editor.openTiff(source)
                val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.TIFF16 }
                originalIdentity = requireNotNull(opened.precision)
                assertEquals(source, opened.uri)
                assertEquals(2 to 3, originalIdentity.width to originalIdentity.height)
                editor.saveProject(project)
                editor.awaitRegular { it.savedRef?.name == project }
            }
            fixture.withEditor(compose) { editor ->
                editor.openProject(project)
                val reopened = editor.awaitRegular { it.savedRef?.name == project }
                assertEquals(source, reopened.uri)
                assertEquals(originalIdentity, reopened.precision)
                editor.sendTiff("sRGB", destination) {
                    assertArrayEquals(SENTINEL, fixture.read(destination))
                    assertArrayEquals(original, fixture.read(source))
                }
                editor.waitText("Saved 2 × 3 · 16-bit TIFF · sRGB", substring = true)
                val output = fixture.read(destination)
                val header = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(1, header.getShort(tiffFieldOffset(header, 274)).toInt())
                assertEquals(2, header.getShort(tiffFieldOffset(header, 338)).toInt())
                val frame = PrecisionTiff16Reader.read(output.inputStream())
                assertEquals(2 to 3, frame.info.width to frame.info.height)
                assertTrue(frame.info.hasAlpha)
                val expected = intArrayOf(3, 0, 4, 1, 5, 2)
                for (y in 0..2) for (x in 0..1) {
                    val stored = expected[y * 2 + x]
                    for (channel in 0..2) {
                        val value = if (associatedAlpha && alpha[stored] == 0) 0 else colors[stored][channel]
                        assertEquals(value, frame.sample(x, y, channel))
                    }
                    assertEquals(alpha[stored], frame.sample(x, y, 3))
                }
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    private fun deflateTiffFixtureStrip(uncompressed: ByteArray): ByteArray =
        compressTiffFixtureStrip(uncompressed, 8) { samples ->
            val stored = ByteArrayOutputStream()
            DeflaterOutputStream(stored).use { it.write(samples) }
            stored.toByteArray()
        }

    private fun lzwTiffFixtureStrip(uncompressed: ByteArray): ByteArray =
        compressTiffFixtureStrip(uncompressed, 5) { samples ->
            // Clear, 48 literal bytes and EOI all fit in the fixture's initial nine-bit width.
            check(samples.size == 48)
            val codes = listOf(256) + samples.map { it.toInt() and 255 } + 257
            val result = ByteArray((codes.size * 9 + 7) / 8)
            for ((index, code) in codes.withIndex()) {
                for (bit in 0 until 9) {
                    val offset = index * 9 + bit
                    val byteIndex = offset / 8
                    val value = (code ushr (8 - bit) and 1) shl (7 - offset % 8)
                    result[byteIndex] = (result[byteIndex].toInt() or value).toByte()
                }
            }
            result
        }

    private fun compressTiffFixtureStrip(
        uncompressed: ByteArray, mode: Int, encode: (ByteArray) -> ByteArray
    ): ByteArray {
        val header = ByteBuffer.wrap(uncompressed).order(ByteOrder.LITTLE_ENDIAN)
        val compression = tiffFieldOffset(header, 259)
        val offsetField = tiffFieldOffset(header, 273)
        val lengthField = tiffFieldOffset(header, 279)
        val start = header.getInt(offsetField)
        val payload = encode(uncompressed.copyOfRange(start, start + header.getInt(lengthField)))
        return uncompressed.copyOf(uncompressed.size + payload.size).also { encoded ->
            payload.copyInto(encoded, uncompressed.size)
            val result = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
            result.putShort(compression, mode.toShort())
            result.putInt(offsetField, uncompressed.size)
            result.putInt(lengthField, payload.size)
        }
    }

    private fun separateTiffFixturePlanes(uncompressed: ByteArray): ByteArray {
        val source = ByteBuffer.wrap(uncompressed).order(ByteOrder.LITTLE_ENDIAN)
        val offsets = tiffFieldOffset(source, 273)
        val counts = tiffFieldOffset(source, 279)
        val firstPixel = source.getInt(offsets)
        val chunkyBytes = source.getInt(counts)
        check(chunkyBytes == 3 * 2 * 4 * 2)
        val planeBytes = chunkyBytes / 4
        val offsetTable = (uncompressed.size + 1) and 1.inv()
        val countTable = offsetTable + 4 * Int.SIZE_BYTES
        val planes = countTable + 4 * Int.SIZE_BYTES
        val result = uncompressed.copyOf(planes + chunkyBytes)
        val out = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(tiffFieldOffset(source, 284), 2)
        out.putShort(offsets - 6, 4).putInt(offsets - 4, 4).putInt(offsets, offsetTable)
        out.putShort(counts - 6, 4).putInt(counts - 4, 4).putInt(counts, countTable)
        for (channel in 0..3) {
            val target = planes + (3 - channel) * planeBytes
            out.putInt(offsetTable + channel * Int.SIZE_BYTES, target)
            out.putInt(countTable + channel * Int.SIZE_BYTES, planeBytes)
            for (pixel in 0 until planeBytes / 2) {
                out.putShort(target + pixel * 2, source.getShort(firstPixel + (pixel * 4 + channel) * 2))
            }
        }
        return result
    }

    private fun deflateTiffFixtureTile(uncompressed: ByteArray): ByteArray {
        val source = ByteBuffer.wrap(uncompressed).order(ByteOrder.LITTLE_ENDIAN)
        val stripStart = source.getInt(tiffFieldOffset(source, 273))
        val tile = ByteArray(16 * 16 * 8)
        for (row in 0..1) {
            val first = stripStart + row * 3 * 8
            uncompressed.copyInto(tile, row * 16 * 8, first, first + 3 * 8)
        }
        val stored = ByteArrayOutputStream()
        DeflaterOutputStream(stored).use { it.write(tile) }
        val payload = stored.toByteArray()
        val tileOffset = uncompressed.size
        val directoryOffset = (tileOffset + payload.size + 1) and 1.inv()

        val oldDirectory = source.getInt(4)
        val entries = sortedMapOf<Int, ByteArray>()
        for (index in 0 until source.getShort(oldDirectory).toInt()) {
            val start = oldDirectory + 2 + index * 12
            val tag = source.getShort(start).toInt() and 65_535
            if (tag != 273 && tag != 278 && tag != 279) {
                entries[tag] = uncompressed.copyOfRange(start, start + 12)
            }
        }
        fun value(tag: Int, type: Int, value: Int) {
            entries[tag] = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(tag.toShort()).putShort(type.toShort()).putInt(1).putInt(value).array()
        }
        value(259, 3, 8)
        value(322, 3, 16)
        value(323, 3, 16)
        value(324, 4, tileOffset)
        value(325, 4, payload.size)

        val result = uncompressed.copyOf(directoryOffset + 2 + entries.size * 12 + 4)
        payload.copyInto(result, tileOffset)
        val out = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(4, directoryOffset)
        out.position(directoryOffset)
        out.putShort(entries.size.toShort())
        entries.values.forEach { out.put(it) }
        out.putInt(0)
        return result
    }

    private fun tiffFieldOffset(header: ByteBuffer, tag: Int): Int {
        assertEquals(0x4949, header.getShort(0).toInt())
        assertEquals(42, header.getShort(2).toInt())
        val directory = header.getInt(4)
        val count = header.getShort(directory).toInt()
        for (index in 0 until count) {
            val entry = directory + 2 + index * 12
            if (header.getShort(entry).toInt() == tag) {
                assertEquals(1, header.getInt(entry + 4))
                return entry + 8
            }
        }
        error("The test TIFF did not include tag $tag.")
    }

    @Test fun sizedNativeExportFreezesFitAndFillAndKeepsTheSourceSafeAcrossColdRetry() =
        verifySizedNativeExport(null)

    @Test fun customNativePngAndTiffDimensionsSurviveColdRetryAtActualBitDepth() =
        verifySizedNativeExport(ExportPixelSize(32, 24))

    @Test fun customNativeSharpeningRunsAfterResizeAndSurvivesColdRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeLinearSrgb(4, 2, output, hasAlpha = true) { _, row ->
                for (x in 0 until 4) {
                    val gray = if (x < 2) .25f else .75f
                    row[x * 4] = gray
                    row[x * 4 + 1] = gray
                    row[x * 4 + 2] = gray
                    row[x * 4 + 3] = .5f
                }
            }
        }.toByteArray()
        // The resized row is .25,.25,.25,.375,.625,.75,.75,.75 before the [1 2 1] luma filter.
        val expected = doubleArrayOf(.25, .25, .234375, .359375, .640625, .765625, .75, .75)
        fun assertSharpenedRow(row: FloatArray) {
            for ((x, gray) in expected.withIndex()) {
                for (channel in 0..2) assertEquals(gray, row[x * 4 + channel].toDouble(), .00004)
                assertEquals(32_768.0 / 65_535.0, row[x * 4 + 3].toDouble(), .00002)
            }
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("sized-sharp-source", original)
            val alias = sameProviderFileAlias(context, source)
            val png = fixture.png("sized-sharp-png", SENTINEL)
            val tiff = fixture.tiff("sized-sharp-tiff", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var master: NativeRegularState
            lateinit var refused: PendingExport

            fun tap(tag: String, scroll: Boolean = false) {
                val node = compose.onNodeWithTag(tag)
                if (scroll) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun chooseSizeAndSharpen(format: String) {
                tap("regular-batch-size-$format")
                tap("regular-native-size-custom")
                compose.onNodeWithTag("regular-native-custom-width").performScrollTo().performTextReplacement("8")
                compose.onNodeWithTag("regular-native-custom-height").performScrollTo().performTextReplacement("4")
                val control = compose.onNodeWithTag("regular-native-size-sharpen").performScrollTo()
                control.assertIsNotSelected().assertIsEnabled().performTouchInput { click(center) }
                control.assertIsSelected()
            }

            fun assertRecipe(pending: PendingExport, tiffOutput: Boolean) {
                val request = requireNotNull(PhotoExportRequest.decode(pending))
                assertEquals(pending.recipe, request.encode())
                assertEquals(master.ownerId, pending.nativeOwnerId)
                assertEquals(master.document, request.edits)
                assertEquals(master.precision, request.precision)
                assertEquals(ExportPixelSize(8, 4), request.settings.customSize)
                assertTrue(request.sizedPrecision)
                assertEquals(tiffOutput, request.sharpenTiffOutput)
                assertEquals(!tiffOutput, request.sharpenPngOutput)
            }

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                editor.saveProject(PROJECT, scrollToCommand = true)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                master = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == saved.project }
                editor.openSizedPrecisionExport()
                chooseSizeAndSharpen("PNG")
                tap("regular-native-size-export")
                editor.deliverPngExport(png) { assertRecipe(read(journal), tiffOutput = false) }
                editor.waitText("Saved 8 × 4 · 16-bit PNG", substring = true)
                val written = PrecisionPng16.read(fixture.read(png).inputStream())
                assertEquals(8 to 4, written.info.width to written.info.height)
                assertTrue(written.info.hasAlpha)
                val row = FloatArray(32)
                for (y in 0 until 4) {
                    written.writeLinearSrgbRow(y, row)
                    assertSharpenedRow(row)
                }

                editor.openSizedPrecisionExport()
                tap("regular-native-size-format-TIFF")
                chooseSizeAndSharpen("TIFF")
                editor.expectTiffDestination()
                tap("regular-native-size-export")
                editor.deliverPngExport(alias) { assertRecipe(read(journal), tiffOutput = true) }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                refused = read(journal)
                assertEquals(PendingExportPhase.RETRY, refused.phase)
                assertArrayEquals(original, fixture.read(source))
            }

            fixture.withEditor(compose) { editor ->
                val draft = editor.awaitRegular { it.ownerId == master.ownerId && it.savedRef == master.savedRef }
                assertEquals(master.document, draft.document)
                editor.waitText("Resume export")
                editor.retryTiff(tiff) {
                    val retry = read(journal)
                    assertEquals(refused.recipe, retry.recipe)
                    assertRecipe(retry, tiffOutput = true)
                }
                editor.waitText("Saved 8 × 4 · 16-bit TIFF · sRGB", substring = true)
                val written = PrecisionTiff16Reader.read(fixture.read(tiff).inputStream())
                assertEquals(8 to 4, written.info.width to written.info.height)
                assertTrue(written.info.hasAlpha)
                val row = FloatArray(32)
                for (y in 0 until 4) {
                    written.writeLinearRgbRow(y, row)
                    assertSharpenedRow(row)
                }
                assertArrayEquals(original, fixture.read(source))
                assertEquals(master.document, requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT)).content.document)
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    private fun verifySizedNativeExport(custom: ExportPixelSize?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeLinearSrgb(4, 2, output, hasAlpha = true) { _, row ->
                for (x in 0 until 4) {
                    val at = x * 4
                    row[at] = if (x < 2) 1f else 0f
                    row[at + 1] = if (x < 2) 0f else 1f
                    row[at + 2] = 0f
                    row[at + 3] = if (x < 2) .5f else 0f
                }
            }
        }.toByteArray()
        val preset = if (custom == null) SocialPreset.INSTAGRAM_SQUARE else SocialPreset.ORIGINAL
        val width = custom?.width ?: preset.width
        val height = custom?.height ?: preset.height
        val dimensions = "$width × $height"
        val pngRights = RegularJpegRights(creditLine = "Zoë & team").takeIf { custom != null }
        val tiffRights = RegularJpegRights(copyrightNotice = "© Formación <2026>").takeIf { custom != null }
        fun enterRights(rights: RegularJpegRights?) {
            if (rights == null) return
            compose.onNodeWithText("Add credit and copyright", substring = false)
                .performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rights.creditLine?.let {
                compose.onNodeWithTag("regular-native-size-credit").performScrollTo().performTextReplacement(it)
            }
            rights.copyrightNotice?.let {
                compose.onNodeWithTag("regular-native-size-copyright").performScrollTo().performTextReplacement(it)
            }
        }

        fun clickTag(tag: String) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun setCustomSize(format: String, checkLimit: Boolean = false) {
            if (custom == null) return
            clickTag("regular-batch-size-$format")
            clickTag("regular-native-size-custom")
            val x = compose.onNodeWithTag("regular-native-custom-width")
            val y = compose.onNodeWithTag("regular-native-custom-height")
            if (checkLimit) {
                x.performScrollTo().performTextReplacement("1401")
                y.performScrollTo().performTextReplacement(height.toString())
                compose.onNodeWithTag("regular-native-size-export").assertIsNotEnabled()
            }
            x.performScrollTo().performTextReplacement(width.toString())
            y.performScrollTo().performTextReplacement(height.toString())
            compose.onNodeWithText("Output: $dimensions pixels").performScrollTo().assertIsDisplayed()
        }
        fun assertFrozenSize(request: PhotoExportRequest, pending: PendingExport) {
            assertTrue(request.sizedPrecision)
            assertEquals(preset, request.settings.preset)
            assertEquals(custom, request.settings.customSize)
            val image = requireNotNull(PendingImageRecipe.decode(pending.recipe))
            val payload = JSONObject(image.payload)
            assertEquals(if (custom == null) 1 else 2, payload.getInt("sizedPrecisionVersion"))
            if (custom != null) {
                val downgraded = payload.put("sizedPrecisionVersion", 1).toString()
                assertNull(PhotoExportRequest.decode(pending.copy(recipe = image.copy(payload = downgraded).encode())))
                val tooWide = image.copy(settings = image.settings.copy(customSize = ExportPixelSize(1401, height)))
                assertNull(PhotoExportRequest.decode(pending.copy(recipe = tooWide.encode())))
            }
        }
        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("sized-native-source", original)
            val alias = sameProviderFileAlias(context, source)
            val pngDestination = fixture.png("sized-native-fit", SENTINEL)
            val tiffDestination = fixture.tiff("sized-native-fill", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var master: NativeRegularState
            lateinit var refused: PendingExport

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                editor.setExposure(-1f, "-1.00")
                editor.saveProject(PROJECT)
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                master = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == saved.project }

                editor.openSizedPrecisionExport()
                setCustomSize("PNG", checkLimit = true)
                enterRights(pngRights)
                clickTag("regular-native-size-export")
                editor.deliverPngExport(pngDestination) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertFrozenSize(request, pending)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertEquals(pngRights, request.nativeRights)
                    assertEquals(master.precision, request.precision)
                    assertEquals(pending.recipe, request.encode())
                    assertArrayEquals(SENTINEL, fixture.read(pngDestination))
                }
                editor.waitText("Saved $dimensions · 16-bit PNG", substring = true)
                val pngBytes = fixture.read(pngDestination)
                val pngPacket = PrecisionPng16.readEmbeddedXmp(pngBytes.inputStream())
                assertEquals(pngRights, pngPacket?.let {
                    RegularCatalogXmp.readJpegRights(it.inputStream(), includeCopyright = true)
                })
                if (pngRights == null) assertNull(pngPacket)
                val png = PrecisionPng16.read(pngBytes.inputStream())
                assertEquals(width to height, png.info.width to png.info.height)
                assertTrue(png.info.hasAlpha)
                val x = width / 2
                val row = FloatArray(width * 4)
                png.writeLinearSrgbRow(0, row)
                assertEquals(0f, row[x * 4 + 3], 0f)
                png.writeLinearSrgbRow(height / 2, row)
                val alpha = (32_768.0 / 65_535) * (.5 - 2.0 / width)
                assertEquals(alpha, row[x * 4 + 3].toDouble(), .00003)
                assertEquals(.5, row[x * 4].toDouble(), .00003)
                assertEquals(0f, row[x * 4 + 1], 0f)
                assertNull(journal.read(ExportWorkspace.PHOTO))

                editor.openSizedPrecisionExport()
                clickTag("regular-native-size-format-TIFF")
                clickTag("regular-batch-placement-TIFF")
                clickTag("regular-batch-placement-TIFF-FILL")
                clickTag("regular-batch-background-TIFF")
                clickTag("regular-batch-background-TIFF-WHITE")
                setCustomSize("TIFF")
                enterRights(tiffRights)
                editor.expectTiffDestination()
                clickTag("regular-native-size-export")
                editor.deliverPngExport(alias) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertFrozenSize(request, pending)
                    assertEquals(ExportPlacement.FILL, request.settings.placement)
                    assertEquals(ExportBackground.WHITE, request.settings.background)
                    assertEquals(tiffRights, request.nativeRights)
                    assertEquals(PrecisionTiff16.ColorSpace.SRGB, request.tiffColorSpace)
                    assertEquals(master.document, request.edits)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    assertEquals(pending.recipe, request.encode())
                }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                refused = read(journal)
                assertEquals(PendingExportPhase.RETRY, refused.phase)
                assertArrayEquals(original, fixture.read(source))
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == master.ownerId && it.savedRef == master.savedRef }
                assertEquals(master.document, recovered.document)
                editor.waitText("Resume export")
                editor.retryTiff(tiffDestination) {
                    val retry = read(journal)
                    assertNotEquals(refused.id, retry.id)
                    assertEquals(refused.recipe, retry.recipe)
                    val frozen = requireNotNull(PhotoExportRequest.decode(retry))
                    assertEquals(master.precision, frozen.precision)
                    assertEquals(tiffRights, frozen.nativeRights)
                    assertArrayEquals(SENTINEL, fixture.read(tiffDestination))
                }
                editor.waitText("Saved $dimensions · 16-bit TIFF · sRGB", substring = true)
                val tiffBytes = fixture.read(tiffDestination)
                val proof = File(fixture.storage.cacheDir, "native-rights-proof.tif")
                val tiffPacket = try {
                    proof.writeBytes(tiffBytes)
                    PrecisionTiff16Reader.readEmbeddedXmp(proof)
                } finally {
                    proof.delete()
                }
                assertEquals(tiffRights, tiffPacket?.let {
                    RegularCatalogXmp.readJpegRights(it.inputStream(), includeCopyright = true)
                })
                if (tiffRights == null) assertNull(tiffPacket)
                val tiff = PrecisionTiff16Reader.read(tiffBytes.inputStream())
                assertEquals(width to height, tiff.info.width to tiff.info.height)
                assertFalse(tiff.info.hasAlpha)
                val x = width / 2
                val row = FloatArray(width * 3)
                tiff.writeLinearRgbRow(0, row)
                val alpha = (32_768.0 / 65_535) * (.5 - 1.0 / height)
                assertEquals(1.0 - alpha / 2, row[x * 3].toDouble(), .00003)
                assertEquals(1.0 - alpha, row[x * 3 + 1].toDouble(), .00003)
                assertArrayEquals(original, fixture.read(source))
                assertEquals(master.document, requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT)).content.document)
                assertNull(journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun outputSharpeningSurvivesColdRetryWithoutChangingTheNamedMasterOrTheOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = fixturePng(23_000)
        val replacement = fixturePng(23_001)
        assertEquals(original.size, replacement.size)
        assertFalse(original.contentEquals(replacement))

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("delivery-sharpen-source", original)
            val alias = sameProviderFileAlias(context, source)
            val neutralTarget = fixture.tiff("delivery-unsharpened", SENTINEL)
            val blockedTarget = fixture.tiff("delivery-substitution", SENTINEL)
            val sharpenedTarget = fixture.tiff("delivery-sharpened", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var master: NativeRegularState
            lateinit var failed: PendingExport

            fixture.withEditor(compose) { editor ->
                editor.openPrecisionPng(source)
                editor.exposureValue("+0.00")
                val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                editor.saveProject(PROJECT)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                assertEquals(PROJECT, named.project.name)
                master = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                assertEquals(opened.document, master.document)
                assertEquals(master.document, named.content.document)

                editor.sendTiff("sRGB", neutralTarget, configure = { toggleNode("Off").assertIsDisplayed() }) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals("managed-tiff16-v1", schema(pending))
                    assertFalse(request.sharpenTiffOutput)
                    assertEquals(master.document, request.edits)
                    assertArrayEquals(SENTINEL, fixture.read(neutralTarget))
                }
                editor.waitText("Saved 256 × 35 · 16-bit TIFF · sRGB", substring = true)
                val neutral = Tiff(fixture.read(neutralTarget))
                assertArrayEquals(intArrayOf(30_000, 30_001, 30_002),
                    IntArray(3) { neutral.channel(10 + it, 0, 0) })
                neutral.expect(128, 32, 41_000, 32_768)
                neutral.expect(129, 32, 65_000, 0)
                assertNull(journal.read(ExportWorkspace.PHOTO))

                editor.sendTiff("sRGB", alias, configure = {
                    toggleNode("Off").assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    toggleNode("On").assertIsDisplayed()
                }) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals("managed-tiff16-sharpen-v1", schema(pending))
                    assertTrue(request.sharpenTiffOutput)
                    assertEquals(PrecisionTiff16.ColorSpace.SRGB, request.tiffColorSpace)
                    assertEquals(master.precision, request.precision)
                    assertEquals(master.document, request.edits)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    assertEquals(pending.recipe, request.encode())
                    assertArrayEquals(original, fixture.read(source))
                }
                editor.waitText("Export destination cannot overwrite the original.", substring = true)
                val aliasFailure = read(journal)
                assertEquals(PendingExportPhase.RETRY, aliasFailure.phase)
                assertArrayEquals(original, fixture.read(source))

                editor.retryTiff(blockedTarget) {
                    val retry = read(journal)
                    assertNotEquals(aliasFailure.id, retry.id)
                    assertEquals(aliasFailure.recipe, retry.recipe)
                    replace(context, source, replacement)
                    assertArrayEquals(replacement, fixture.read(source))
                    assertArrayEquals(SENTINEL, fixture.read(blockedTarget))
                }
                editor.waitText("no longer matches the opened photo", substring = true)
                failed = read(journal)
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertEquals(aliasFailure.recipe, failed.recipe)
                assertArrayEquals(SENTINEL, fixture.read(blockedTarget))
                assertArrayEquals(replacement, fixture.read(source))
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                replace(context, source, original)
            }

            fixture.withEditor(compose) { editor ->
                val recovered = editor.awaitRegular { it.ownerId == master.ownerId && it.savedRef == master.savedRef }
                assertEquals(master.document, recovered.document)
                assertEquals(master.history, recovered.history)
                editor.waitText("Resume export")
                editor.retryTiff(sharpenedTarget) {
                    val pending = read(journal)
                    assertNotEquals(failed.id, pending.id)
                    assertEquals(failed.recipe, pending.recipe)
                    assertTrue(requireNotNull(PhotoExportRequest.decode(pending)).sharpenTiffOutput)
                    assertArrayEquals(SENTINEL, fixture.read(sharpenedTarget))
                }
                editor.waitText("Saved 256 × 35 · 16-bit TIFF · sRGB", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                assertEquals(master.document,
                    requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT)).content.document)
            }

            assertArrayEquals(original, fixture.read(source))
            assertArrayEquals(SENTINEL, fixture.read(blockedTarget))
            val sharpened = Tiff(fixture.read(sharpenedTarget))
            // Independent unsharp oracle on the RGBA input, straddling the 32-row strip boundary.
            sharpened.expect(128, 31, 22_001, 65_535)
            sharpened.expect(127, 32, 22_070, 65_535)
            sharpened.expect(128, 32, 46_091, 32_768)
            sharpened.expect(129, 32, 65_000, 0)
            sharpened.expect(128, 33, 22_001, 65_535)
            sharpened.expect(130, 32, 23_000, 65_535)
            sharpened.expect(128, 30, 23_000, 65_535)
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                val expected = when {
                    x == 128 && y == 32 -> 32_768
                    x == 129 && y == 32 -> 0
                    else -> 65_535
                }
                assertEquals(expected, sharpened.channel(x, y, 3))
            }
        }
    }

    @Test fun pngOutputSharpeningSurvivesNamedReopenAndColdRetryWithoutChangingTheSource() {
        val phase = InstrumentationRegistry.getArguments().getString("r08P3RetryPhase")
        if (phase == null) {
            verifyPngOutputSharpening(displayP3 = false)
            verifyPngOutputSharpening(displayP3 = true)
        } else verifySeparateProcessP3Retry(phase)
    }

    private fun verifySeparateProcessP3Retry(phase: String) {
        require(phase == "seed" || phase == "reopen")
        val seed = phase == "seed"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        val original = fixturePng(23_000, profile)
        val providerRoot = File(context.filesDir, "regular-hdr-v1/gz-p3-retry-process")
        val storageRoot = File(context.cacheDir, "gz-p3-retry-process-editor")
        val receipt = File(providerRoot, "seed.json")
        if (seed) {
            check(!providerRoot.exists() && !storageRoot.exists())
            check(providerRoot.mkdirs())
        } else check(receipt.isFile && storageRoot.isDirectory)

        fun providerFile(name: String, initial: ByteArray): Uri {
            val file = File(providerRoot, name)
            if (seed) check(file.createNewFile()) else check(file.isFile)
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
                .also { if (seed) replace(context, it, initial) }
        }

        var keep = false
        try {
            val source = providerFile("source.png", original)
            val output = providerFile("sharpened.png", SENTINEL)
            val pid = android.os.Process.myPid()
            RegularDngWorkspace(context, storageRoot).use { fixture ->
                val journal = PendingExportJournal(fixture.storage.filesDir)
                if (seed) {
                    fixture.withEditor(compose) { editor ->
                        editor.openPrecisionPng(source)
                        editor.exposureValue("+0.00")
                        val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                        editor.saveProject(PNG_PROJECT)
                        val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PNG_PROJECT))
                        val owner = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                        editor.openMountedPhotoOption("Export sharpened Display P3 16-bit PNG…")
                        editor.deliverPngExport(sameProviderFileAlias(context, source)) {
                            val pending = read(journal)
                            val request = requireNotNull(PhotoExportRequest.decode(pending))
                            assertEquals("display-p3-png16-sharpen-v1", schema(pending))
                            assertTrue(request.displayP3Png && request.sharpenPngOutput)
                            assertEquals(owner.precision, request.precision)
                        }
                        editor.waitText("Export destination cannot overwrite the original.", substring = true)
                        val pending = read(journal)
                        assertEquals(PendingExportPhase.RETRY, pending.phase)
                        assertEquals(owner.ownerId, pending.nativeOwnerId)
                        assertEquals(owner, editor.awaitRegular { it.ownerId == owner.ownerId })
                        assertArrayEquals(original, fixture.read(source))
                        assertArrayEquals(SENTINEL, fixture.read(output))
                        receipt.writeText(JSONObject().put("pid", pid).put("owner", owner.ownerId)
                            .put("sourceRevision", owner.sourceRevision).put("contentRevision", owner.contentRevision)
                            .put("pendingId", pending.id).put("recipe", pending.recipe).toString())
                    }
                    fixture.retainForProcessReopen()
                    keep = true
                } else {
                    val expected = JSONObject(receipt.readText())
                    assertNotEquals(expected.getInt("pid"), pid)
                    android.util.Log.i("GzR08P3Retry", "Verified process transition ${expected.getInt("pid")} to $pid")
                    fixture.withEditor(compose) { editor ->
                        val owner = editor.awaitRegular { it.ownerId == expected.getString("owner") }
                        assertEquals(source, owner.uri)
                        assertEquals(expected.getLong("sourceRevision"), owner.sourceRevision)
                        assertEquals(expected.getLong("contentRevision"), owner.contentRevision)
                        val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PNG_PROJECT))
                        assertEquals(owner.savedRef, named.project)
                        assertEquals(owner.document, named.content.document)
                        val failed = read(journal)
                        assertEquals(expected.getString("pendingId"), failed.id)
                        assertEquals(expected.getString("recipe"), failed.recipe)
                        editor.waitText("Resume export")
                        compose.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
                        editor.deliverPngExport(output) {
                            val pending = read(journal)
                            assertNotEquals(failed.id, pending.id)
                            assertEquals(failed.recipe, pending.recipe)
                            assertEquals(owner.ownerId, pending.nativeOwnerId)
                            assertArrayEquals(SENTINEL, fixture.read(output))
                        }
                        editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3 · sharpened", substring = true)
                        assertNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(owner, editor.awaitRegular { it.ownerId == owner.ownerId })
                    }
                    val delivered = DeliveryPng(fixture.read(output), profile)
                    delivered.expect(128, 32, 44_880, 41_365, 35_484, 32_768)
                    delivered.expect(129, 32, 65_000, 0)
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        } finally {
            if (!keep) check(providerRoot.deleteRecursively())
        }
    }

    @Test fun taggedP3Png16BringsEditableOpacityAndExposureAcrossBothWorkspaces() =
        exercisePrecisionBring(RegularWorkingProfile.DISPLAY_P3)

    @Test fun taggedSrgbPng16BringsEditableOpacityAndExposureAcrossBothWorkspaces() =
        exercisePrecisionBring(RegularWorkingProfile.SRGB)

    @Test fun assignedUntaggedPng16BringsConvertedWorkingProfileAcrossBothWorkspaces() =
        exercisePrecisionBring(RegularWorkingProfile.SRGB, ProfileChoice.OPENING_ASSIGNMENT)

    @Test fun taggedPng16BringsAnEditedSourceAssignmentAndWorkingConversion() =
        exercisePrecisionBring(RegularWorkingProfile.DISPLAY_P3, ProfileChoice.EDITED_ASSIGNMENT)

    @Test fun editableHardMaskRetainsManagedPrecisionAndAlphaAcrossBring() =
        exercisePrecisionBring(RegularWorkingProfile.DISPLAY_P3, ProfileChoice.EDITED_ASSIGNMENT, hardMask = true)

    private enum class ProfileChoice { SOURCE_DEFAULT, OPENING_ASSIGNMENT, EDITED_ASSIGNMENT }

    private fun exercisePrecisionBring(
        workingProfile: RegularWorkingProfile, choice: ProfileChoice = ProfileChoice.SOURCE_DEFAULT,
        hardMask: Boolean = false
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val displayP3 = workingProfile == RegularWorkingProfile.DISPLAY_P3
        val managed = choice != ProfileChoice.SOURCE_DEFAULT
        val alternate = if (displayP3) RegularWorkingProfile.SRGB else RegularWorkingProfile.DISPLAY_P3
        val openingAssignment = alternate.takeIf { choice == ProfileChoice.OPENING_ASSIGNMENT }
        val inputProfile = openingAssignment ?: workingProfile
        val profileEdits = RegularProfileEdits(
            assignedSource = alternate.takeIf { choice == ProfileChoice.EDITED_ASSIGNMENT },
            convertedTo = workingProfile.takeIf { managed }
        )
        val profile = if (displayP3) PrecisionWorkingProfiles.bytes(workingProfile.space) else null
        val red = if (managed) 41_002 else 41_000
        val original = fixturePng(23_000, profile, coloredPatch = true,
            includeProfile = openingAssignment == null, patchRed = red)
        // CSS Color 4 reference transforms through linear XYZ D65.
        val patch = when {
            !managed -> intArrayOf(41_000, 37_000, 30_000)
            displayP3 -> intArrayOf(40_328, 37_142, 30_802)
            else -> intArrayOf(41_835, 36_819, 29_082)
        }
        fun expectPatch(image: DeliveryPng, rgb: IntArray, alpha: Int) {
            val tolerance = if (managed) 1.0 else 0.0
            for (channel in rgb.indices) {
                assertEquals(rgb[channel].toDouble(), image.channel(128, 32, channel).toDouble(), tolerance)
            }
            assertEquals(alpha, image.channel(128, 32, 3))
        }
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val proName = "${workingProfile.label} Pro $suffix"
        val regularName = "${workingProfile.label} Regular $suffix"
        fun touch(label: String) = compose.onNodeWithText(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        fun bring(label: String, header: String, editor: RegularDngEditor) {
            compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                .assertIsEnabled().performTouchInput { click(center) }
            touch(label)
            editor.waitText("Bring current work")
            touch("Bring current work")
            editor.waitText(header)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("typed-bridge-source", original)
            val firstDelivery = fixture.png("typed-bridge-opacity", SENTINEL)
            val finalDelivery = fixture.png("typed-bridge-exposure", SENTINEL)
            fun export(editor: RegularDngEditor, output: Uri): DeliveryPng {
                if (displayP3) {
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    editor.deliverPngExport(output) { assertArrayEquals(SENTINEL, fixture.read(output)) }
                } else editor.sendExport(output) { assertArrayEquals(SENTINEL, fixture.read(output)) }
                val notice = "Saved 256 × 35 · 16-bit PNG" + if (displayP3) " · Display P3" else ""
                editor.waitText(notice, substring = true)
                return DeliveryPng(fixture.read(output), profile)
            }

            Closeable {
                assertTrue(ProjectStore.delete(fixture.storage, regularName))
                ProStore.deletionTarget(fixture.storage, proName)?.let { named ->
                    assertTrue(ProStore.deleteNamed(fixture.storage, named))
                }
            }.use {
                fixture.withProviderEditor(compose, source) { editor ->
                    editor.openPrecisionPng(source)
                    if (openingAssignment != null) {
                        editor.waitText("This 16-bit PNG has no color profile. Choose the profile that describes its original colors.")
                        compose.onNode(hasText(openingAssignment.label, substring = false) and hasAnyAncestor(isDialog()))
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    }
                    editor.exposureValue("+0.00")
                    val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                    assertEquals(openingAssignment, opened.precision?.assignedSourceProfile)
                    if (managed) {
                        val tools = compose.onNodeWithTag("regular-develop-tools")
                        compose.waitUntil(15_000) { tools.isDisplayed() }
                        tools.performScrollToNode(hasText("Color profile", substring = false))
                        touch("Color profile")
                        fun chooseProfile(label: String) {
                            compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText(label))
                            touch(label)
                        }
                        if (choice == ProfileChoice.EDITED_ASSIGNMENT) {
                            chooseProfile("Assign ${alternate.label}")
                            editor.awaitRegular { it.document.precisionProfile.assignedSource == alternate }
                        }
                        touch("Convert working")
                        chooseProfile("Convert to ${workingProfile.label}")
                    }
                    val master = editor.awaitRegular { it.ownerId == opened.ownerId &&
                        it.document.precisionProfile == profileEdits }
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    if (hardMask) {
                        compose.openProTool("Select")
                        compose.onNodeWithText("Ellipse", substring = false).performScrollTo()
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        val canvas = compose.onNodeWithTag("pro-canvas")
                        compose.waitUntil(15_000) {
                            compose.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                                .fetchSemanticsNodes().isNotEmpty()
                        }
                        val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                        canvas.performTouchInput {
                            val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT) * view.zoom
                            val canvasWidth = WIDTH * scale
                            val canvasHeight = HEIGHT * scale
                            fun point(x: Float, y: Float) =
                                center + Offset((x - view.x) * canvasWidth, (y - view.y) * canvasHeight)
                            swipe(point(.20f, .22f), point(.80f, .99f), durationMillis = 350)
                        }
                        compose.onNodeWithText("Apply layer mask", substring = false).performScrollTo()
                            .assertIsEnabled().performTouchInput { click(center) }
                        editor.awaitPro { it.document.layers.single().mask != null }
                    }
                    compose.openProTool("Blend")
                    compose.onNodeWithTag("pro-layer-opacity").performScrollTo()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    touch("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(proName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved")
                    val proNamed = requireNotNull(ProStore.loadNamed(fixture.storage, proName))
                    val proPhoto = proNamed.content.document.layers.single()
                    assertEquals(.5f, proPhoto.opacity, 0f)
                    if (hardMask) {
                        assertEquals("Ellipse", proPhoto.mask?.kind?.label)
                        assertEquals(false, proPhoto.mask?.inverted)
                        assertEquals(0f, requireNotNull(proPhoto.mask).feather, 0f)
                    }
                    val sourceIdentity = requireNotNull(master.precision)
                    val proIdentity = requireNotNull(proPhoto.precisionPng16)
                    assertEquals(workingProfile, proIdentity.profile)
                    assertEquals(inputProfile, proIdentity.inputProfile)
                    assertEquals(openingAssignment, proIdentity.openingAssignment)
                    assertEquals(profileEdits, proIdentity.profileEdits)
                    assertEquals(sourceIdentity.sha256, proIdentity.source.sha256)
                    assertEquals(sourceIdentity.byteLength, proIdentity.source.bytes)
                    assertEquals(sourceIdentity.width, proIdentity.source.size.width)
                    assertEquals(sourceIdentity.height, proIdentity.source.size.height)
                    assertEquals(source.toString(), proPhoto.uri)
                    val link = requireNotNull(proNamed.content.linkedWork)
                    val manifest = NativeWorkCodec(NativeWorkFiles(fixture.storage)).open(link)
                    val manifestVersion = if (managed) { if (displayP3) 22 else 23 }
                        else if (displayP3) 20 else 21
                    assertEquals(manifestVersion, manifest.getInt("version"))
                    val retainedSource = manifest.getJSONObject("regular").getJSONObject("precisionSource")
                    assertEquals(openingAssignment?.token, retainedSource.optString("assignedSourceProfile").ifEmpty { null })
                    val document = JSONObject(ProStore.encode(proNamed.content.document))
                    assertEquals(if (managed) 116 else if (displayP3) 112 else 113, document.getInt("version"))
                    val fields = document.getJSONArray("layers").getJSONObject(0)
                    val marker = if (managed) "verifiedManagedPng16"
                        else if (displayP3) "verifiedDisplayP3Png16" else "verifiedSrgbPng16"
                    val conflicting = if (displayP3) "verifiedSrgbPng16" else "verifiedDisplayP3Png16"
                    assertFalse(fields.has(conflicting))
                    assertEquals(sourceIdentity.sha256, fields.getJSONObject(marker).getString("sha256"))
                    if (managed) {
                        val downgraded = JSONObject(document.toString()).put("version", 113)
                        assertNull(ProStore.decode(downgraded.toString()))
                    }
                    fields.put(conflicting, fields.getJSONObject(marker))
                    assertNull(ProStore.decode(document.toString()))
                    val beforeProOpen = editor.awaitPro { it.document == proNamed.content.document }
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    touch("Open project…")
                    editor.waitText(proName)
                    compose.onNodeWithText(proName, substring = false).performScrollTo().performTouchInput { click(center) }
                    val reopenedPro = editor.awaitPro {
                        it.ownerId != beforeProOpen.ownerId && it.saveTarget.savedRef == proNamed.project
                    }
                    assertEquals(proNamed.content.document, reopenedPro.document)
                    compose.openProTool("Blend")
                    val reopenedOpacity = compose.onNodeWithTag("pro-layer-opacity").performScrollTo()
                        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
                    assertEquals(.5f, reopenedOpacity, .001f)

                    bring("Photo editing", "Photo ▾", editor)
                    val derivative = editor.awaitRegular { it.uri != source && it.precision != null }
                    assertNull(derivative.precision?.assignedSourceProfile)
                    val half = export(editor, firstDelivery)
                    assertEquals(30_000, half.channel(10, 0, 0))
                    assertEquals(30_001, half.channel(11, 0, 0))
                    assertEquals(30_002, half.channel(12, 0, 0))
                    if (hardMask) assertEquals(0, half.channel(10, 0, 3))
                    expectPatch(half, patch, 16_384)
                    editor.setExposure(.25f, "+0.25")
                    editor.saveProject(regularName, scrollToCommand = true)
                    val regular = requireNotNull(ProjectStore.loadNamed(fixture.storage, regularName))
                    assertEquals(.25f, regular.content.document.grade.exposure, 0f)

                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    bring("Photo editing", "Photo ▾", editor)
                    val retained = editor.awaitRegular { it.uri != source && it.precision != null &&
                        it.document.grade.exposure == 0f }
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    bring("Photo editing", "Photo ▾", editor)
                    assertEquals(retained, editor.awaitRegular { it.ownerId == retained.ownerId })
                    val singleFinish = export(editor, finalDelivery)
                    fun exposed(sample: Int): Int {
                        val encoded = sample / 65_535.0
                        val linear = if (encoded <= .04045) encoded / 12.92
                            else Math.pow((encoded + .055) / 1.055, 2.4)
                        val adjusted = (linear * Math.pow(2.0, .25)).coerceAtMost(1.0)
                        val signal = if (adjusted <= .0031308) adjusted * 12.92
                            else 1.055 * Math.pow(adjusted, 1.0 / 2.4) - .055
                        return Math.round(signal * 65_535).toInt()
                    }
                    expectPatch(singleFinish, patch.map(::exposed).toIntArray(), 16_384)
                    for (channel in patch.indices) {
                        assertEquals(exposed(half.channel(128, 32, channel)), singleFinish.channel(128, 32, channel))
                    }
                    assertEquals(proNamed.content, requireNotNull(ProStore.loadNamed(fixture.storage, proName)).content)
                    editor.openProject(regularName, restoredPhoto = true, discardCurrentWork = true)
                    assertEquals(regular, ProjectStore.loadNamed(fixture.storage, regularName))
                    val reopened = editor.awaitRegular { it.savedRef == regular.project }
                    assertEquals(.25f, reopened.document.grade.exposure, 0f)
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    if (hardMask) {
                        compose.openProTool("Mask")
                        compose.onNodeWithText("Invert mask", substring = false).performScrollTo()
                            .assertIsEnabled().performTouchInput { click(center) }
                        editor.awaitPro { it.document.layers.single().mask?.inverted == true }
                        bring("Photo editing", "Photo ▾", editor)
                        editor.awaitRegular { it.uri != reopened.uri && it.precision != null }
                        val inverse = export(editor, fixture.png("typed-bridge-inverse-mask", SENTINEL))
                        assertEquals(0, inverse.channel(128, 32, 3))
                        assertEquals(32_768, inverse.channel(10, 0, 3))
                        assertEquals(0, inverse.channel(129, 32, 3))
                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                    }
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    touch("Reset all edits")
                    val resetPro = editor.awaitPro { pro ->
                        pro.document.linkedFinishes.isEmpty() &&
                            pro.document.layers.singleOrNull()?.opacity == 1f &&
                            (!hardMask || pro.document.layers.single().mask == null)
                    }
                    assertEquals(proIdentity, resetPro.document.layers.single().precisionPng16)
                    bring("Photo editing", "Photo ▾", editor)
                    val reset = editor.awaitRegular { it.ownerId != reopened.ownerId && it.precision != null &&
                        it.document.grade.exposure == 0f }
                    val neutral = DeliveryPng(fixture.read(reset.uri), profile)
                    expectPatch(neutral, patch, 32_768)
                    assertEquals(30_000, neutral.channel(10, 0, 0))
                    assertEquals(30_001, neutral.channel(11, 0, 0))
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        }
    }

    @Test fun proOnlyTiffBringsAndReopens() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = RegularWorkingProfile.DISPLAY_P3
        val profileBytes = PrecisionWorkingProfiles.bytes(profile.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val proName = "Standalone TIFF $suffix"
        val regularName = "Bridged TIFF $suffix"
        val original = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, profile.space, profileBytes, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val start = x * 4
                    row[start] = .30f + x * .0001f
                    row[start + 1] = .21f
                    row[start + 2] = .14f
                    row[start + 3] = when {
                        y == 32 && x == 128 -> .5f
                        y == 32 && x == 129 -> 0f
                        else -> 1f
                    }
                }
            }
        }.toByteArray()
        val tiff = Tiff(original)
        val identity = RegularPrecisionSource.Identity(
            NativeWorkFiles.digest(original), original.size.toLong(), WIDTH, HEIGHT
        )
        val typed = ProPrecisionBridge.photoRef(identity, profile, sourceFormat = RegularPrecisionFormat.TIFF16)
        val finish = EditDocument(grade = Grade(exposure = .25f))

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun chooseWorkspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }

        fun bring(editor: RegularDngEditor, workspace: String, header: String) {
            chooseWorkspace(workspace)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.tiff("standalone-pro-tiff", original)
            val delivery = fixture.png("standalone-tiff-finish", SENTINEL)
            val layer = ProImageGeometry.recordImport(ProLayer(source.toString(), name = "Original photo",
                layerId = java.util.UUID.randomUUID().toString(), precisionPng16 = typed), size)
            val canvas = ProDocument(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size)
            val document = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            Closeable {
                if (ProjectStore.loadNamed(fixture.storage, regularName) != null) {
                    assertTrue(ProjectStore.delete(fixture.storage, regularName))
                }
                ProStore.deletionTarget(fixture.storage, proName)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
            }.use {
                assertTrue(ProStore.save(fixture.storage, proName, document, document))
                val standalone = requireNotNull(ProStore.loadNamed(fixture.storage, proName))
                assertNull(standalone.content.linkedWork)
                fixture.withProviderEditor(compose, source) { editor ->
                    chooseWorkspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(proName)
                    tap(proName)
                    val opened = editor.awaitPro { it.saveTarget.savedRef == standalone.project }
                    assertEquals(typed, opened.document.layers.single().precisionPng16)

                    bring(editor, "Photo editing", "Photo ▾")
                    val first = editor.awaitRegular { it.uri != source && it.precision != null }
                    assertEquals(RegularPrecisionFormat.PNG16, first.precisionFormat)
                    val base = DeliveryPng(fixture.read(first.uri), profileBytes)
                    for (x in 128..129) for (channel in 0..3) {
                        assertEquals(tiff.channel(x, 32, channel), base.channel(x, 32, channel))
                    }

                    val developTools = hasTestTag("regular-develop-tools")
                    val exposure = hasText("Exposure", substring = false) and hasClickAction()
                    compose.onNodeWithTag("regular-develop-tools").performScrollToNode(exposure)
                    compose.onNode(exposure and hasAnyAncestor(developTools)).assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    editor.setExposure(.25f, "+0.25")
                    editor.awaitRegular { it.ownerId == first.ownerId && it.document == finish }
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    editor.deliverPngExport(delivery) { assertArrayEquals(SENTINEL, fixture.read(delivery)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                    val expected = DeliveryPng(fixture.read(delivery), profileBytes)
                    assertTrue(expected.channel(128, 32, 0) > base.channel(128, 32, 0))
                    assertEquals(32_768, expected.channel(128, 32, 3))
                    assertEquals(0, expected.channel(129, 32, 3))

                    editor.saveProject(regularName, scrollToCommand = true)
                    val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, regularName))
                    assertNotNull(named.content.linkedWork)
                    editor.setExposure(.5f, "+0.50")
                    editor.awaitRegular { it.ownerId == first.ownerId && it.document.grade.exposure == .5f }
                    editor.openProject(regularName, restoredPhoto = true, discardCurrentWork = true)
                    val reopened = editor.awaitRegular { it.savedRef == named.project && it.document == finish }
                    assertEquals(first.uri, reopened.uri)

                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val graded = editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    assertEquals(opened.document.layers.single(), graded.document.layers.single())
                    assertEquals(finish, NativeWorkCodec(NativeWorkFiles(fixture.storage))
                        .finishRecipe(graded.document.linkedFinishes.single()))

                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != reopened.uri && it.precision != null && it.document == EditDocument()
                    }
                    expected.assertSameSamples(DeliveryPng(fixture.read(returned.uri), profileBytes))
                    assertArrayEquals(original, fixture.read(source))
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, proName))
                }
            }
        }
    }

    @Test fun standaloneTypedTiffRelinksCurrentAndResetThroughNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = RegularWorkingProfile.DISPLAY_P3
        val profileBytes = PrecisionWorkingProfiles.bytes(profile.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val projectName = "Standalone Relink " + java.util.UUID.randomUUID().toString().take(8)
        val redoName = "Renamed TIFF layer"
        fun image(changed: Boolean): ByteArray = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, profile.space, profileBytes, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val start = x * 4
                    row[start] = if (changed && x == 128 && y == 32) .68f else .30f + x * .0001f
                    row[start + 1] = .21f
                    row[start + 2] = .14f
                    row[start + 3] = when {
                        y == 32 && x == 128 -> .5f
                        y == 32 && x == 129 -> 0f
                        else -> 1f
                    }
                }
            }
        }.toByteArray()

        val original = image(changed = false)
        val wrong = image(changed = true)
        assertEquals("The negative TIFF has the same byte length", original.size, wrong.size)
        val originalSamples = Tiff(original)
        val wrongSamples = Tiff(wrong)
        assertNotEquals(originalSamples.channel(128, 32, 0), wrongSamples.channel(128, 32, 0))
        for (channel in 1..3) assertEquals(originalSamples.channel(128, 32, channel), wrongSamples.channel(128, 32, channel))
        val identity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(original), original.size.toLong(), WIDTH, HEIGHT)
        val wrongIdentity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(wrong), wrong.size.toLong(), WIDTH, HEIGHT)
        assertNotEquals(identity.sha256, wrongIdentity.sha256)
        val typed = ProPrecisionBridge.photoRef(identity, profile, sourceFormat = RegularPrecisionFormat.TIFF16)

        fun exactText(value: String): SemanticsMatcher = hasText(value, substring = false)
        fun tap(label: String, scope: SemanticsMatcher? = null) {
            val text = exactText(label)
            val target = if (scope == null) text else text and hasAnyAncestor(scope)
            val count = compose.onAllNodes(target).fetchSemanticsNodes().size
            check(count == 1) { "$label in its active surface expected=1 observed=$count" }
            val node = compose.onNode(target)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled()
            assertTrue("$label must expose the real click action",
                SemanticsActions.OnClick in node.fetchSemanticsNode().config)
            node.performTouchInput { click(center) }
        }
        fun awaitVisible(label: String, target: SemanticsMatcher = exactText(label)) {
            val cutoff = SystemClock.elapsedRealtime() + 15_000L
            var latest = "no label sample"
            try {
                compose.waitUntil(label, 15_000) {
                    val matches = compose.onAllNodes(target).fetchSemanticsNodes()
                    val settled = matches.size == 1 && matches.single().layoutInfo.isAttached &&
                        matches.single().layoutInfo.isPlaced && !matches.single().boundsInWindow.isEmpty
                    latest = if (matches.size != 1) "label count expected=1 observed=${matches.size}"
                        else if (!settled) "matching label is detached, unplaced or clipped" else "label is placed"
                    check(SystemClock.elapsedRealtime() < cutoff) { "$label expired; last=$latest" }
                    settled
                }
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError("$label timed out; last=$latest", timeout)
            }
        }
        fun openProOptions() {
            compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        fun openNamedPro() {
            openProOptions()
            tap("Open project…")
            val shelf = isDialog() and hasAnyDescendant(exactText("Saved Pro projects"))
            awaitVisible("named standalone Pro row", exactText(projectName) and hasAnyAncestor(shelf))
            tap(projectName, shelf)
        }

        val deck = hasTestTag("pro-active-deck")
        val fixture = RegularDngWorkspace(context)
        var completed = false
        try {
            val source = fixture.tiff("standalone-pro-typed-registered", original)
            val alternate = fixture.tiff("standalone-pro-typed-exact-alternate", original)
            val wrongAlternate = fixture.tiff("standalone-pro-typed-wrong-alternate", wrong)
            assertEquals(3, setOf(source, alternate, wrongAlternate).size)
            val layer = ProImageGeometry.recordImport(ProLayer(source.toString(), name = "Original photo",
                layerId = java.util.UUID.randomUUID().toString(), precisionPng16 = typed), size)
            val canvas = ProDocument(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size)
            val seeded = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            assertTrue(ProStore.save(fixture.storage, projectName, seeded, seeded))
            val old = requireNotNull(ProStore.loadNamed(fixture.storage, projectName))
            assertEquals(projectName, old.project.name)
            assertEquals(old.content.document, old.content.resetDocument)
            assertEquals(typed, old.content.document.layers.single().precisionPng16)
            assertEquals(source.toString(), old.content.document.layers.single().uri)
            assertNull(old.content.linkedWork)
            val stem = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(old.project.name.toByteArray(Charsets.UTF_8))
            val record = File(fixture.storage.filesDir, "gz_pro_projects/$stem.gzpro")
            val sidecar = File(fixture.storage.filesDir, "named-project-identities/pro/$stem.id")
            val oldRecord = record.readBytes()
            val idBytes = sidecar.readBytes()
            assertEquals(old.project.version, NativeWorkFiles.digest(oldRecord))
            assertEquals(old.project.id, idBytes.toString(Charsets.UTF_8))

            fun assertMedia() {
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(original, fixture.read(alternate))
                assertArrayEquals(wrong, fixture.read(wrongAlternate))
            }
            fun assertUnsavedRecord() {
                assertArrayEquals(oldRecord, record.readBytes())
                assertArrayEquals(idBytes, sidecar.readBytes())
                assertEquals(old, ProStore.loadNamed(fixture.storage, projectName))
            }

            // This TIFF must be a valid alternate source on its own terms, so wrong-byte refusal
            // cannot be explained by invalid TIFF structure or an incompatible working profile.
            ProPrecisionBridge.open(fixture.storage.contentResolver, wrongAlternate, wrongIdentity, profile,
                RegularPrecisionFormat.TIFF16) {}
            assertMedia()

            fixture.withEditor(compose) { editor ->
                val workspace = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
                awaitVisible("mounted workspace picker for standalone Pro",
                    hasContentDescription("Choose editing workspace", substring = false))
                workspace.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                tap("Photo editing Pro")
                awaitVisible("Photo Pro ▾")
                openNamedPro()
                val opened = awaitStandaloneTypedPro(editor, "standalone named TIFF initial Open") {
                    when {
                        it.saveTarget.savedRef != old.project -> "initial saved reference differs"
                        it.document != old.content.document -> "initial Current differs"
                        it.reset != old.content.resetDocument -> "initial Reset differs"
                        else -> null
                    }
                }
                fun assertStandalone(owner: String) = runBlocking {
                    val recovered = fixture.store.recover()
                    check(recovered is NativeWorkResult.Ok) { "Standalone Pro catalog unreadable: $recovered" }
                    assertEquals(NativeWorkMode.PRO, recovered.value.route)
                    val loaded = fixture.store.load(requireNotNull(recovered.value.active).ref)
                    check(loaded is NativeWorkResult.Ok) { "Standalone Pro root unreadable: $loaded" }
                    assertEquals(NativeWorkMode.PRO, loaded.value.state.mode)
                    assertEquals(owner, loaded.value.state.pro?.ownerId)
                    assertNull("No Regular companion may supply the alternate-source result", loaded.value.state.regular)
                    assertNull("A linked root cannot qualify the standalone action", loaded.value.state.link)
                }
                assertStandalone(opened.ownerId)

                val mountedLayer = opened.document.layers.single()
                val placement = requireNotNull(mountedLayer.nativePlacementId)
                val openedEntry = ProHistoryEntry(opened.document, opened.reset, opened.selectedLayer, opened.saveTarget)
                assertTrue("The named Open retained the preceding empty canvas",
                    opened.history.undo.lastOrNull()?.document?.layers?.isEmpty() == true)
                assertTrue("The named Open cleared Redo", opened.history.redo.isEmpty())
                val opacified = opened.document.copy(layers = listOf(mountedLayer.copy(opacity = .5f)))
                compose.openProTool("Blend")
                compose.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
                awaitStandaloneTypedPro(editor, "the mounted opacity edit before relink") {
                    when {
                        it.ownerId != opened.ownerId -> "opacity edit owner differs"
                        it.document != opacified -> "opacity Current differs"
                        it.reset != opened.reset -> "opacity altered Reset"
                        else -> null
                    }
                }

                compose.openProTool("Layers")
                tap("Rename", deck)
                val renameDialog = isDialog() and hasAnyDescendant(exactText("Rename layer"))
                compose.onNode(hasSetTextAction() and hasAnyAncestor(renameDialog)).assertIsDisplayed()
                    .performTextReplacement(redoName)
                tap("Save", renameDialog)
                val renamed = opacified.copy(layers = listOf(opacified.layers.single().copy(name = redoName)))
                awaitStandaloneTypedPro(editor, "the mounted rename before Undo") {
                    when {
                        it.ownerId != opened.ownerId -> "rename owner differs"
                        it.document != renamed -> "rename Current differs"
                        it.reset != opened.reset -> "rename altered Reset"
                        else -> null
                    }
                }

                fun historyRefusal(
                    branch: String, expected: List<ProHistoryEntry>, actual: List<ProHistoryEntry>
                ): String? {
                    if (actual.size != expected.size) return "$branch entry count expected=" +
                        expected.size + " observed=" + actual.size
                    val index = expected.indices.firstOrNull { expected[it] != actual[it] } ?: return null
                    val wanted = expected[index]
                    val observed = actual[index]
                    val field = when {
                        observed.document != wanted.document -> "Current"
                        observed.resetDocument != wanted.resetDocument -> "Reset"
                        else -> "selection or saved target"
                    }
                    return "$branch entry at index $index differs in $field"
                }

                // Undoing Rename retains the named Open predecessor and the pre-opacity entry.
                val undoBeforeRelink = opened.history.undo + openedEntry
                val redoBeforeRelink = listOf(openedEntry.copy(document = renamed))
                editor.undo()
                val before = awaitStandaloneTypedPro(editor, "both real history branches before relink") {
                    when {
                        it.ownerId != opened.ownerId -> "Undo owner differs"
                        it.saveTarget != opened.saveTarget -> "Undo saved target differs"
                        it.selectedLayer != opened.selectedLayer -> "Undo selected layer differs"
                        it.document != opacified -> "Undo did not restore opacity Current"
                        it.reset != opened.reset -> "Undo Reset differs"
                        else -> historyRefusal("Undo", undoBeforeRelink, it.history.undo)
                            ?: historyRefusal("Redo", redoBeforeRelink, it.history.redo)
                    }
                }
                assertUnsavedRecord()

                tap("Relink original…", deck)
                editor.deliverTiffRelink(wrongAlternate)
                awaitVisible("Could not verify and relink the original. Current work kept.")
                val refused = awaitStandaloneTypedPro(editor, "refused TIFF preserves the ordinary Pro owner") {
                    if (it.ownerId == before.ownerId) null else "wrong alternate changed owner"
                }
                assertEquals(before.saveTarget, refused.saveTarget)
                assertEquals(before.contentRevision, refused.contentRevision)
                assertEquals(before.sourceRevision, refused.sourceRevision)
                assertEquals(before.selectedLayer, refused.selectedLayer)
                assertEquals(before.document, refused.document)
                assertEquals(before.reset, refused.reset)
                assertEquals(before.history.undo, refused.history.undo)
                assertEquals(before.history.redo, refused.history.redo)
                assertUnsavedRecord()
                assertMedia()
                assertStandalone(before.ownerId)
                editor.assertLaunchCounts(dng = 0, ordinary = 0, destination = 0, tiff = 1)

                val originalUri = source.toString()
                val alternateUri = alternate.toString()
                fun rebindOnlyOriginal(document: ProDocument): ProDocument {
                    val layers = document.layers.map { layer ->
                        if (layer.nativePlacementId == placement && layer.uri == originalUri &&
                            layer.precisionPng16 == typed) layer.copy(uri = alternateUri)
                        else layer
                    }
                    return if (layers == document.layers) document else document.copy(layers = layers)
                }
                fun rebindHistory(entry: ProHistoryEntry): ProHistoryEntry {
                    val current = rebindOnlyOriginal(entry.document)
                    val reset = entry.resetDocument?.let(::rebindOnlyOriginal)
                    return if (current === entry.document && reset === entry.resetDocument) entry
                    else entry.copy(document = current, resetDocument = reset)
                }
                val expectedCurrent = rebindOnlyOriginal(before.document)
                val expectedReset = rebindOnlyOriginal(requireNotNull(before.reset))
                assertEquals(alternateUri, expectedCurrent.layers.single().uri)
                assertEquals(alternateUri, expectedReset.layers.single().uri)
                assertNotEquals(expectedCurrent, expectedReset)
                val expectedUndo = undoBeforeRelink.map(::rebindHistory)
                val expectedRedo = redoBeforeRelink.map(::rebindHistory)
                val hostCanvas = compose.onNodeWithTag("pro-canvas").assertIsDisplayed().fetchSemanticsNode()
                val hostRoot = requireNotNull(hostCanvas.root as? ViewRootForTest)
                val (decor, windowToken, activityOwner) = compose.runOnUiThread {
                    Triple(hostRoot.view.rootView, requireNotNull(hostRoot.view.windowToken),
                        requireNotNull(hostRoot.view.findViewTreeLifecycleOwner()))
                }
                val relinkNotice = "Original relinked. Layer edits preserved."
                val saveNotice = "Editable Pro project saved"
                val openNotice = "Pro project opened"
                val fallback = "Saved selection is unavailable. Showing Layers."
                val outcomes = setOf(relinkNotice, saveNotice, openNotice)
                val relinkRefusals = setOf(
                    "Could not verify and relink the original. Current work kept.",
                    "Original relink canceled. Current work kept.",
                    "Could not open the original photo picker. Current work kept.",
                    "The work changed. Choose the action again."
                )
                val saveRefusals = setOf(
                    "Already saved.",
                    "Captured Pro revision saved. Newer work remains unsaved.",
                    "Pro project saved. Working recovery could not be updated.",
                    "The work changed. Choose Save again for the current document."
                )
                val openRefusals = setOf("The work changed. Choose the action again.")
                val refusals = relinkRefusals + saveRefusals + openRefusals
                val pending = setOf("Opening images…", "Preparing preview…")
                val invalidSaveError =
                    "This project cannot be saved with its current content. Return to edits and correct the project before saving again. " +
                        "Your current work and previous save are kept."
                val saveErrors = setOf(
                    "Choose a valid project name.",
                    "The saved project limit is reached. Choose an existing project explicitly or delete a saved project.",
                    "This project exceeds the saved edit limit. Your current work and previous save are kept.",
                    "The saved project changed. Cancel and use Save project as, or reopen it before replacing.",
                    "Could not save. Check available storage and retry.",
                    invalidSaveError
                )
                val changedOriginalSaveError =
                    "An imported layer no longer matches its original. Restore the original layer before saving. " +
                        "Current work kept."
                val unavailableOriginalSaveError =
                    "An imported layer could not be verified. Make its original available before saving. " +
                        "Current work kept."
                val changedTargetSaveError =
                    "The saved project changed. Save the current work as a separate project, " +
                        "or cancel and reopen the saved project before replacing it."
                val saveLimitError =
                    "The saved Pro project list is full (12 projects). Return to edits, then use Save project as " +
                        "to choose an existing project explicitly, or delete a saved project to free a slot."
                val saveSizeError =
                    "This project exceeds the saved edit limit. Return to edits and reduce the project before saving again. " +
                        "Your current work and previous save are kept."
                val openErrors = setOf(
                    "Project unreadable or unavailable. Current work kept.",
                    "The work changed. Choose Open project again.",
                    "Could not reopen the project's working history. Current work kept.",
                    "An imported layer no longer matches its saved original. Restore the original layer before trying again. Current work kept.",
                    "Not enough memory to open this project. Current work kept.",
                    "Could not open this project. Current work kept."
                ) + listOf(NativeWorkFailure.STALE, NativeWorkFailure.INVALID, NativeWorkFailure.UNAVAILABLE,
                    NativeWorkFailure.LIMIT, NativeWorkFailure.STORAGE).map(::nativeWorkMessage)
                data class ProDialog(
                    val texts: Set<String>, val saveNames: List<String?>, val namedRow: Boolean,
                    val saveTitle: Boolean, val changedTargetTitle: Boolean, val notSavedTitle: Boolean,
                    val openTitle: Boolean
                )
                data class MountedPro(
                    val canvasId: Int?, val notices: Set<String>, val blocked: String?, val dialog: ProDialog? = null
                )
                fun composeRoots(view: View): List<ViewRootForTest> = when {
                    view is ViewRootForTest && view.view === view -> listOf(view)
                    view is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
                    else -> emptyList()
                }
                fun mountedPro(): MountedPro = compose.runOnUiThread {
                    val view = hostRoot.view
                    fun blocked(reason: String) = MountedPro(null, emptySet(), reason)
                    fun placed(node: SemanticsNode, root: ViewRootForTest) =
                        node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
                            !node.boundsInWindow.isEmpty
                    when {
                        !view.isAttachedToWindow || !decor.isAttachedToWindow ->
                            return@runOnUiThread blocked("the captured Pro host detached")
                        view.windowToken != windowToken || decor.windowToken != windowToken || view.rootView !== decor ||
                            view.findViewTreeLifecycleOwner() !== activityOwner ->
                            return@runOnUiThread blocked("a different Activity or input window is mounted")
                    }
                    val focused = WindowInspector.getGlobalWindowViews().filter {
                        it.isAttachedToWindow && it.isShown && (it.hasWindowFocus() || it.windowId?.isFocused == true)
                    }
                    if (focused.size != 1) {
                        return@runOnUiThread blocked("focused window count expected=1 observed=${focused.size}")
                    }
                    val activeDecor = focused.single()
                    if (!activeDecor.hasWindowFocus() || activeDecor.windowId?.isFocused != true) {
                        return@runOnUiThread blocked("the current input window has unsettled client or server focus")
                    }
                    if (activeDecor !== decor) {
                        val dialog = composeRoots(activeDecor).singleOrNull()
                            ?: return@runOnUiThread blocked("a foreign or non-Compose input window is active")
                        val child = dialog.view
                        val provider = child.parent as? DialogWindowProvider
                        if (child.findViewTreeLifecycleOwner() !== activityOwner) {
                            return@runOnUiThread blocked("a foreign Activity dialog is active")
                        }
                        if (!child.isAttachedToWindow || !child.isShown || !child.hasWindowFocus() ||
                            child.rootView !== activeDecor || child.windowToken == null ||
                            child.windowToken !== activeDecor.windowToken || child.windowToken === windowToken ||
                            child.windowId != activeDecor.windowId || provider?.window?.decorView !== activeDecor) {
                            return@runOnUiThread blocked("another window owns input without an attributable Pro dialog")
                        }
                        val visible = dialog.semanticsOwner.getAllSemanticsNodes(
                            mergingEnabled = true, skipDeactivatedNodes = true).filter { placed(it, dialog) }
                        if (visible.none(isDialog()::matches)) {
                            return@runOnUiThread blocked("another same-Activity window owns input outside a dialog")
                        }
                        fun title(value: String) = visible.count(exactText(value)::matches) == 1
                        val texts = visible.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }.toSet()
                        val namedRow = visible.count((exactText(projectName) and hasClickAction())::matches) == 1
                        val saveNames = visible.filter(hasSetTextAction()::matches)
                            .map { it.config.getOrNull(SemanticsProperties.EditableText)?.text }
                        val proof = ProDialog(texts, saveNames, namedRow,
                            title("Save Pro project"), title("Saved Pro project changed"), title("Pro project not saved"),
                            title("Saved Pro projects"))
                        return@runOnUiThread MountedPro(null, emptySet(), "a Pro dialog owns input", proof)
                    }
                    val list = hostRoot.semanticsOwner.getAllSemanticsNodes(
                        mergingEnabled = true, skipDeactivatedNodes = true)
                    val notices = list.filter { placed(it, hostRoot) }
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .map { it.text }.filter { text ->
                            text in refusals || text in pending || text == fallback ||
                                outcomes.any { text.startsWith(it) }
                        }.toSet()
                    val canvases = list.filter(hasTestTag("pro-canvas")::matches)
                    val canvas = canvases.singleOrNull()?.takeIf { placed(it, hostRoot) }
                    val title = list.filter(exactText("Photo Pro ▾")::matches).singleOrNull()?.takeIf { placed(it, hostRoot) }
                    val options = list.filter(hasTestTag("workspace-options")::matches).singleOrNull()?.takeIf { placed(it, hostRoot) }
                    val reason = when {
                        !view.hasWindowFocus() -> "the Pro host lacks input focus"
                        canvas == null -> "current Pro canvas missing, ambiguous or clipped (count=" + canvases.size + ")"
                        title == null -> "current Photo Pro title missing, ambiguous or clipped"
                        options == null || !isEnabled().matches(options) -> "mounted Pro Options is not usable"
                        !hasContentDescription("Pro editable composition", substring = false).matches(canvas) ->
                            "the current Pro composition is still a preview"
                        else -> null
                    }
                    MountedPro(canvas?.id, notices, reason)
                }
                fun dialogRefusal(success: String, dialog: ProDialog): String {
                    if (success == saveNotice && dialog.saveTitle) {
                        // The Update producer sets draftName from request.name before it can show this form.
                        if (dialog.saveNames.size != 1) {
                            return "Save Pro project name-field count expected=1 observed=" + dialog.saveNames.size
                        }
                        val name = dialog.saveNames.single()
                        if (name == null) return "Save Pro project has no observable current request name"
                        if (name != old.project.name) return "Save Pro project field names a different project"
                        val message = dialog.texts.firstOrNull { it in saveErrors }
                        when {
                            message != null -> error("Current Update refused in Save Pro project: $message")
                            "Saving project…" in dialog.texts -> return "current Update is still saving in Save Pro project"
                            else -> return "current Save Pro project dialog has no recognized Update result"
                        }
                    }
                    if (success == saveNotice && dialog.changedTargetTitle && changedTargetSaveError in dialog.texts) {
                        error("Current Update refused because the saved project changed")
                    }
                    if (success == saveNotice && dialog.notSavedTitle) {
                        when {
                            changedOriginalSaveError in dialog.texts ->
                                error("Current Update refused because an imported original changed")
                            unavailableOriginalSaveError in dialog.texts ->
                                error("Current Update refused because an imported original could not be verified")
                            saveLimitError in dialog.texts -> error("Current Update refused at the saved project limit")
                            saveSizeError in dialog.texts -> error("Current Update refused at the saved edit limit")
                            invalidSaveError in dialog.texts -> error("Current Update refused because its content could not be saved")
                        }
                    }
                    if (success == openNotice && dialog.openTitle && dialog.namedRow) {
                        val message = dialog.texts.firstOrNull { it in openErrors }
                        when {
                            message != null -> error("Current named Open refused in Saved Pro projects: $message")
                            dialog.texts.any { it in pending } -> return "current Open is still pending in Saved Pro projects"
                            else -> return "current Saved Pro projects shelf has no recognized named Open result"
                        }
                    }
                    return "an unrelated same-Activity dialog owns input for this action"
                }
                fun refusalForMounted(
                    previous: MountedPro, current: MountedPro, success: String, remount: Boolean
                ): String? {
                    current.dialog?.let { return dialogRefusal(success, it) }
                    val sameMount = current.canvasId == previous.canvasId
                    val freshNotice = if (sameMount) current.notices - previous.notices else current.notices
                    val expectedRefusals = when (success) {
                        relinkNotice -> relinkRefusals
                        saveNotice -> saveRefusals
                        else -> openRefusals
                    }
                    val rejected = freshNotice.firstOrNull { it in expectedRefusals }
                    if (rejected != null) error("Current mounted Pro action refused: $rejected")
                    if (freshNotice.any { it in refusals }) return "a different Pro action's refusal is still visible"
                    val conflicting = freshNotice.any { text ->
                        outcomes.any { text.startsWith(it) } && text != success && (!remount || text != "$success $fallback")
                    }
                    if (conflicting) error("Mounted Pro displayed a conflicting outcome or unsupported success suffix")
                    return current.blocked ?: when {
                        current.notices.any { it in pending } -> "mounted Pro still reports a pending operation"
                        remount && sameMount -> "the earlier Pro canvas is still mounted"
                        !remount && !sameMount -> "same-ID Update replaced the Pro canvas"
                        current.notices.any { it in refusals } -> "the earlier refusal remains on the prior mount"
                        else -> null
                    }
                }
                fun awaitTypedOutcome(
                    phase: String, success: String, previous: MountedPro, remount: Boolean,
                    exact: (NativeProState) -> String?
                ): NativeProState {
                    val cutoff = SystemClock.elapsedRealtime() + 15_000L
                    var first: String? = null
                    var latest: String? = null
                    var result: NativeProState? = null
                    fun observe(reason: String): Boolean {
                        if (first == null) first = reason
                        latest = reason
                        check(SystemClock.elapsedRealtime() < cutoff) {
                            "$phase expired; first=$first latest=$latest"
                        }
                        return false
                    }
                    try {
                        compose.waitUntil(phase, 15_000L) {
                            check(SystemClock.elapsedRealtime() < cutoff) { "$phase expired before the next sample; latest=$latest" }
                            val initial = mountedPro()
                            refusalForMounted(previous, initial, success, remount)?.let { return@waitUntil observe(it) }
                            val current = runBlocking { fixture.store.recover() }
                            check(current is NativeWorkResult.Ok) { "$phase could not read the native catalog" }
                            if (current.value.route != NativeWorkMode.PRO) return@waitUntil observe("durable route is not Pro")
                            val active = current.value.active?.ref ?: return@waitUntil observe("no acknowledged native root")
                            val loaded = runBlocking { fixture.store.load(active) }
                            when (loaded) {
                                is NativeWorkResult.Failed -> {
                                    check(loaded.reason == NativeWorkFailure.STALE) { "$phase native root read failed: " + loaded.reason }
                                    return@waitUntil observe("native root changed during the durable read")
                                }
                                is NativeWorkResult.Ok -> {
                                    val work = loaded.value.state
                                    val pro = work.pro
                                    if (work.mode != NativeWorkMode.PRO || work.regular != null || work.link != null || pro == null) {
                                        return@waitUntil observe("native root is not a standalone Pro owner")
                                    }
                                    exact(pro)?.let { return@waitUntil observe(it) }
                                    val final = mountedPro()
                                    refusalForMounted(previous, final, success, remount)?.let { return@waitUntil observe(it) }
                                    if (final.canvasId != initial.canvasId) return@waitUntil observe("Pro mount changed across the durable read")
                                    val confirmed = runBlocking { fixture.store.recover() }
                                    check(confirmed is NativeWorkResult.Ok) { "$phase could not confirm the active native root" }
                                    if (confirmed.value.route != NativeWorkMode.PRO || confirmed.value.active?.ref != active) {
                                        return@waitUntil observe("active root changed before the mounted result was confirmed")
                                    }
                                    val status = when {
                                        success in final.notices -> "exact success notice"
                                        "$success $fallback" in final.notices -> "success with selection fallback"
                                        else -> "success notice absent, stale or faded"
                                    }
                                    observe("exact durable owner and mounted Pro; $status")
                                    android.util.Log.i("GzTypedProOutcome", "$phase: $status")
                                    result = pro
                                    true
                                }
                            }
                        }
                        check(SystemClock.elapsedRealtime() < cutoff) { "$phase returned after its deadline; latest=$latest" }
                        return requireNotNull(result)
                    } catch (failure: Throwable) {
                        failure.addSuppressed(AssertionError("$phase first=${first ?: "no sample"} latest=${latest ?: "no sample"}"))
                        throw failure
                    }
                }
                val priorRelinkMount = mountedPro()
                check(priorRelinkMount.blocked == null && priorRelinkMount.canvasId == hostCanvas.id) {
                    "The eligible Pro mount before the real alternate picker was not established: " + priorRelinkMount.blocked
                }
                tap("Relink original…", deck)
                editor.deliverTiffRelink(alternate)
                val rebound = awaitTypedOutcome("exact TIFF alternate rebinds Current and Reset", relinkNotice,
                    priorRelinkMount, remount = true) {
                    when {
                        it.ownerId != before.ownerId -> "exact alternate changed owner"
                        it.saveTarget != before.saveTarget -> "exact alternate changed the target"
                        it.contentRevision != before.contentRevision -> "exact alternate changed the edit revision"
                        it.sourceRevision != before.sourceRevision + 1 -> "expected one new source revision"
                        it.selectedLayer != before.selectedLayer -> "exact alternate changed selected placement"
                        it.document != expectedCurrent -> "exact alternate Current or placement differs"
                        it.reset != expectedReset -> "exact alternate Reset or placement differs"
                        else -> historyRefusal("Relinked Undo", expectedUndo, it.history.undo)
                            ?: historyRefusal("Relinked Redo", expectedRedo, it.history.redo)
                    }
                }
                assertMedia()
                assertUnsavedRecord()
                editor.assertLaunchCounts(dng = 0, ordinary = 0, destination = 0, tiff = 2)

                val priorSaveMount = mountedPro()
                check(priorSaveMount.blocked == null && priorSaveMount.canvasId != priorRelinkMount.canvasId) {
                    "The relinked safe Pro mount is required before inline Update: " + priorSaveMount.blocked
                }
                openProOptions()
                tap("Save project")
                fun savedUpdateRefusal(state: NativeProState): String? {
                    val named = ProStore.loadNamed(fixture.storage, projectName)
                        ?: return "named Update has no readable record"
                    return when {
                        named.project.id != old.project.id || named.project.name != old.project.name ->
                            "Update changed the named project ID or name"
                        named.project.version == old.project.version -> "the prior named version is still present"
                        state.saveTarget.savedRef != named.project -> "mounted owner has not acknowledged the exact named version"
                        !sidecar.readBytes().contentEquals(idBytes) -> "the named ID sidecar changed"
                        named.content.linkedWork != null -> "the named Update unexpectedly has linked work"
                        named.content.document != expectedCurrent -> "named Update Current differs"
                        named.content.resetDocument != expectedReset -> "named Update Reset differs"
                        else -> {
                            val raw = record.readBytes()
                            when {
                                raw.contentEquals(oldRecord) -> "old raw named recipe is still present"
                                named.project.version != NativeWorkFiles.digest(raw) -> "raw named version differs"
                                else -> null
                            }
                        }
                    }
                }
                val published = awaitTypedOutcome("inline same-ID native Save acknowledgment", saveNotice,
                    priorSaveMount, remount = false) {
                    when {
                        it.ownerId != rebound.ownerId -> "Save changed the mounted owner"
                        it.contentRevision != rebound.contentRevision || it.sourceRevision != rebound.sourceRevision ->
                            "Save changed the edit or source revision"
                        it.document != expectedCurrent -> "saved mounted Current differs"
                        it.reset != expectedReset -> "saved mounted Reset differs"
                        else -> savedUpdateRefusal(it)
                    }
                }
                val saved = requireNotNull(ProStore.loadNamed(fixture.storage, projectName))
                assertEquals(saved.project, published.saveTarget.savedRef)
                assertNull(savedUpdateRefusal(published))
                val updatedRecord = record.readBytes()
                assertEquals(saved.project.version, NativeWorkFiles.digest(updatedRecord))

                val priorOpenMount = mountedPro()
                check(priorOpenMount.blocked == null && priorOpenMount.canvasId == priorSaveMount.canvasId) {
                    "The acknowledged Pro mount is required before deliberate Open: " + priorOpenMount.blocked
                }
                openNamedPro()
                val reopened = awaitTypedOutcome("fresh named Open of the verified alternate", openNotice,
                    priorOpenMount, remount = true) {
                    when {
                        it.ownerId == published.ownerId -> "the pre-Open owner is still mounted"
                        it.saveTarget.savedRef != saved.project -> "named reopen selected a different version"
                        it.document != expectedCurrent -> "reopened Current differs"
                        it.reset != expectedReset -> "reopened Reset differs"
                        ProStore.loadNamed(fixture.storage, projectName) != saved -> "named payload changed through Open"
                        !record.readBytes().contentEquals(updatedRecord) -> "raw named recipe changed through Open"
                        !sidecar.readBytes().contentEquals(idBytes) -> "named ID sidecar changed through Open"
                        else -> null
                    }
                }
                assertNotEquals(published.ownerId, reopened.ownerId)
                assertEquals(saved, ProStore.loadNamed(fixture.storage, projectName))
                assertArrayEquals(updatedRecord, record.readBytes())
                assertArrayEquals(idBytes, sidecar.readBytes())
                assertMedia()
                editor.assertLaunchCounts(dng = 0, ordinary = 0, destination = 0, tiff = 2)
            }
            completed = true
        } finally {
            // A failed observation does not prove that a native reader has released the inputs.
            if (completed) fixture.close()
        }
    }

    private fun awaitStandaloneTypedPro(
        editor: RegularDngEditor, phase: String, refusal: (NativeProState) -> String?
    ): NativeProState {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        var first: String? = null
        var latest: String? = null
        try {
            val work = editor.awaitPro { state ->
                refusal(state)?.let {
                    if (first == null) first = it
                    latest = it
                    check(SystemClock.elapsedRealtime() < deadline) {
                        "$phase expired; first=$first latest=$latest"
                    }
                    return@awaitPro false
                }
                check(SystemClock.elapsedRealtime() < deadline) {
                    "$phase matched after its deadline; first=$first latest=$latest"
                }
                true
            }
            check(SystemClock.elapsedRealtime() < deadline) { "$phase returned after its deadline" }
            return work
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("$phase timed out; first=${first ?: "no Pro sample"} latest=${latest ?: "no Pro sample"}", timeout)
        }
    }

    @Test fun layeredP3PrecisionBringsExposureAndReopensWithBothTypedOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = RegularWorkingProfile.DISPLAY_P3
        val profileBytes = PrecisionWorkingProfiles.bytes(profile.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val baseName = "Typed base $suffix"
        val finishName = "Typed finish $suffix"
        val legacyName = "Legacy pair $suffix"
        val lowerOpacity = .75f
        val upperOpacity = .625f
        val lowerBytes = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, profile.space, profileBytes, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val start = x * 4
                    row[start] = .10f + x * .0004f
                    row[start + 1] = .42f - y * .0005f
                    row[start + 2] = .13f
                    row[start + 3] = when {
                        y == 32 && x == 128 -> .4f
                        y == 32 && x in 129..130 -> 0f
                        else -> .8f
                    }
                }
            }
        }.toByteArray()
        val upperBytes = fixturePng(28_000, profileBytes, patchRed = 47_000)
        val lower = Tiff(lowerBytes)
        val upper = DeliveryPng(upperBytes, profileBytes)
        val exposure = .5f
        val recipe = EditDocument(grade = Grade(exposure = exposure))

        fun linear(code: Int): Double {
            val u = code.toDouble() / 65_535
            return (if (u <= .04045) u / 12.92 else Math.pow((u + .055) / 1.055, 2.4)).toFloat().toDouble()
        }

        fun encoded(linear: Double): Int {
            val u = linear.coerceIn(0.0, 1.0)
            val rgb = if (u <= .0031308) 12.92 * u else 1.055 * Math.pow(u, 1.0 / 2.4) - .055
            return (rgb * 65_535).roundToInt()
        }

        fun expectedBase(x: Int, y: Int): IntArray {
            val upperWeight = (upper.channel(x, y, 3) / 65_535f).toDouble() * upperOpacity
            val lowerWeight = (lower.channel(x, y, 3) / 65_535f).toDouble() * lowerOpacity * (1 - upperWeight)
            val coverage = lowerWeight + upperWeight
            return IntArray(4) { channel ->
                when {
                    channel == 3 -> (coverage.toFloat().toDouble() * 65_535).roundToInt()
                    coverage == 0.0 -> 0
                    else -> encoded(((linear(lower.channel(x, y, channel)) * lowerWeight +
                        linear(upper.channel(x, y, channel)) * upperWeight) / coverage).toFloat().toDouble())
                }
            }
        }

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun chooseWorkspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }

        fun bring(editor: RegularDngEditor, workspace: String, header: String) {
            chooseWorkspace(workspace)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun proOption(label: String) {
            compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
            tap(label)
        }

        fun openPro(editor: RegularDngEditor, name: String) {
            proOption("Open project…")
            editor.waitText(name)
            tap(name)
        }

        fun imageLayer(uri: Uri, name: String, bytes: ByteArray, format: RegularPrecisionFormat, opacity: Float): ProLayer {
            val identity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(bytes), bytes.size.toLong(), WIDTH, HEIGHT)
            return ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = name, opacity = opacity, layerId = java.util.UUID.randomUUID().toString(),
                    precisionPng16 = ProPrecisionBridge.photoRef(identity, profile, sourceFormat = format)),
                size
            )
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val lowSource = fixture.tiff("layer-lo", lowerBytes)
            val highSource = fixture.png("layer-hi", upperBytes)
            val delivery = fixture.png("rgba16-finish", SENTINEL)
            val originalLayer = imageLayer(lowSource, "Lower TIFF", lowerBytes, RegularPrecisionFormat.TIFF16, lowerOpacity)
            val tree = ProLayerTree(listOf(ProLayerNode.Layer(requireNotNull(originalLayer.layerId))))
            val canvas = ProDocument(layers = listOf(originalLayer), background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size, layerTree = tree)
            val seed = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val upperIdentity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(upperBytes),
                upperBytes.size.toLong(), WIDTH, HEIGHT)
            Closeable {
                for (name in listOf(legacyName, finishName, baseName)) ProStore.deletionTarget(fixture.storage, name)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
            }.use {
                assertTrue(ProStore.save(fixture.storage, baseName, seed, seed))
                val standalone = requireNotNull(ProStore.loadNamed(fixture.storage, baseName))
                assertNull(standalone.content.linkedWork)
                fixture.withProviderEditor(compose, lowSource, aliases = setOf(highSource)) { editor ->
                    chooseWorkspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, baseName)
                    val opened = editor.awaitPro { it.saveTarget.savedRef == standalone.project }
                    assertEquals(seed, opened.document)
                    compose.openProTool("Layers")
                    tap("+ Add layer")
                    tap("Add 16-bit photo")
                    editor.deliverTiffRelink(highSource)
                    val inserted = editor.awaitPro {
                        it.document.layers.size == 2 && it.document.layers.last().uri == highSource.toString()
                    }
                    assertEquals(originalLayer, inserted.document.layers.first())
                    assertEquals(ProPrecisionBridge.photoRef(upperIdentity, profile), inserted.document.layers.last().precisionPng16)
                    assertEquals(1, inserted.selectedLayer)
                    compose.openProTool("Blend")
                    compose.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(upperOpacity)) }
                    val layered = editor.awaitPro {
                        it.document.layers.size == 2 && it.document.layers.last().opacity == upperOpacity
                    }
                    val document = layered.document
                    val layers = document.layers

                    bring(editor, "Photo editing", "Photo ▾")
                    val first = editor.awaitRegular { it.uri != lowSource && it.uri != highSource && it.precision != null }
                    assertEquals(RegularPrecisionFormat.PNG16, first.precisionFormat)
                    val base = DeliveryPng(fixture.read(first.uri), profileBytes)
                    val samples = listOf(10 to 0, 128 to 32, 129 to 32, 130 to 32)
                    for ((x, y) in samples) {
                        val expected = expectedBase(x, y)
                        base.expect(x, y, expected[0], expected[1], expected[2], expected[3])
                    }
                    base.expect(129, 32, 0, 0)

                    val exposureControl = hasText("Exposure", substring = false) and hasClickAction()
                    compose.onNodeWithTag("regular-develop-tools").performScrollToNode(exposureControl)
                    compose.onNode(exposureControl and hasAnyAncestor(hasTestTag("regular-develop-tools")))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.setExposure(exposure, "+0.50")
                    editor.awaitRegular { it.ownerId == first.ownerId && it.document == recipe }
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    val journal = PendingExportJournal(fixture.storage.filesDir)
                    val frozen = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val parent = requireNotNull(PhotoExportRequest.decode(frozen)?.layeredPrecisionParent)
                    assertEquals(document, NativeWorkCodec(NativeWorkFiles(fixture.storage)).pro(parent))
                    for (original in listOf(lowSource, highSource)) {
                        val alias = sameProviderFileAlias(context, original)
                        editor.deliverPngExport(alias) {
                            assertArrayEquals(lowerBytes, fixture.read(lowSource))
                            assertArrayEquals(upperBytes, fixture.read(highSource))
                        }
                        editor.waitText("Export destination cannot overwrite an original layer.", substring = true)
                        val refused = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(PendingExportPhase.RETRY, refused.phase)
                        assertEquals(frozen.recipe, refused.recipe)
                        assertArrayEquals(lowerBytes, fixture.read(lowSource))
                        assertArrayEquals(upperBytes, fixture.read(highSource))
                        editor.waitText("Retry export")
                        tap("Retry export")
                    }
                    editor.deliverPngExport(delivery) { assertArrayEquals(SENTINEL, fixture.read(delivery)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                    val exposed = DeliveryPng(fixture.read(delivery), profileBytes)
                    val gain = Math.pow(2.0, exposure.toDouble())
                    for ((x, y) in samples) {
                        val expected = expectedBase(x, y)
                        val colors = IntArray(3) { encoded(linear(expected[it]) * gain) }
                        exposed.expect(x, y, colors[0], colors[1], colors[2], expected[3])
                    }

                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val finished = editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    assertEquals(document, finished.document.copy(linkedFinishes = emptyList()))
                    assertEquals(recipe, NativeWorkCodec(NativeWorkFiles(fixture.storage))
                        .finishRecipe(finished.document.linkedFinishes.single()))
                    proOption("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(finishName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved", substring = true)
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, finishName))
                    val manifest = requireNotNull(saved.content.linkedWork)
                    val native = NativeWorkCodec(NativeWorkFiles(fixture.storage))
                    assertEquals(27, native.open(manifest).getInt("version"))
                    val savedWork = native.decode(manifest)
                    val parentLink = requireNotNull(savedWork.link)
                    assertTrue(parentLink.isLayeredPrecision)
                    assertNull(parentLink.ownedPlacementId)
                    val derivative = requireNotNull(parentLink.derivative)
                    assertEquals(document, native.pro(derivative.parent))

                    // Older writers could retain a duplicate in Undo after it was removed from the live pair.
                    val pro = requireNotNull(savedWork.pro)
                    val source = document.layers.last()
                    val duplicate = ProImageGeometry.recordImport(
                        source.copy(layerId = java.util.UUID.randomUUID().toString()), size,
                        placement = source.sourcePlacement
                    )
                    val tree = document.layerTree?.let {
                        requireNotNull(it.duplicateAfter(requireNotNull(source.layerId), requireNotNull(duplicate.layerId)))
                    }
                    val triple = document.copy(layers = document.layers + duplicate, layerTree = tree)
                    assertTrue(ProMath.valid(triple))
                    val snapshot = ProHistoryEntry(triple, pro.reset, triple.layers.lastIndex, pro.saveTarget)
                    val historical = savedWork.copy(pro = pro.copy(history = pro.history.copy(undo = pro.history.undo + snapshot)))
                    val historicalManifest = native.encode(historical).manifest
                    assertEquals(29, native.open(historicalManifest).getInt("version"))
                    val legacyJson = native.open(historicalManifest).put("version", 27)
                    val legacyBytes = legacyJson.toString().toByteArray(Charsets.UTF_8)
                    val legacy = NativeManifestRef(NativeWorkFiles.digest(legacyBytes))
                    val archive = NativeWorkFiles(fixture.storage)
                    archive.put(archive.manifest(legacy.sha), legacyBytes, NativeWorkFiles.MAX_INDEX_BYTES)
                    val legacyWork = native.decode(legacy)
                    assertEquals(parentLink, legacyWork.link)
                    assertEquals(snapshot, legacyWork.pro?.history?.undo?.last())
                    val legacyNamed = ProStore.saveLinkedNamed(fixture.storage, ProjectSaveIntent.Create(legacyName),
                        finished.document, pro.reset, legacy) as ProjectSaveResult.Saved
                    openPro(editor, legacyName)
                    val legacyOpened = editor.awaitPro { it.saveTarget.savedRef == legacyNamed.project }
                    assertEquals(finished.document, legacyOpened.document)

                    val unrelatedLayers = layers.map { layer -> layer.copy(layerId = java.util.UUID.randomUUID().toString()) }
                    val unrelatedTree = document.layerTree?.let {
                        ProLayerTree(unrelatedLayers.map { layer -> ProLayerNode.Layer(requireNotNull(layer.layerId)) })
                    }
                    val unrelated = document.copy(layers = unrelatedLayers, layerTree = unrelatedTree)
                    val unrelatedParent = native.pro(unrelated)
                    val forgedLink = parentLink.copy(derivative = derivative.copy(parent = unrelatedParent))
                    val refused = assertThrows(IllegalArgumentException::class.java) {
                        native.encode(savedWork.copy(link = forgedLink))
                    }
                    assertEquals("The layered precision sources do not match a retained Pro layer pair.", refused.message)

                    // A retained revision with the same original layer IDs still owns its own render.
                    val otherDocument = document.copy(layers = listOf(layers.first(), layers.last().copy(opacity = .25f)))
                    val otherParent = native.pro(otherDocument)
                    val retainedAlternate = savedWork.copy(pro = requireNotNull(savedWork.pro).copy(entry = otherDocument))
                    val legitimate = native.encode(retainedAlternate)
                    val wrongDerivative = parentLink.copy(derivative = derivative.copy(parent = otherParent))
                    val wrongParent = assertThrows(IllegalArgumentException::class.java) {
                        native.encode(retainedAlternate.copy(link = wrongDerivative))
                    }
                    assertEquals("The rendered 16-bit image does not belong to this Pro revision.", wrongParent.message)
                    val forged = native.open(legitimate.manifest)
                    forged.getJSONObject("link").getJSONObject("derivative").getJSONObject("parent")
                        .put("sha", otherParent.sha).put("bytes", otherParent.bytes)
                    val forgedBytes = forged.toString().toByteArray(Charsets.UTF_8)
                    val forgedManifest = NativeManifestRef(NativeWorkFiles.digest(forgedBytes))
                    val files = NativeWorkFiles(fixture.storage)
                    val forgedFile = files.manifest(forgedManifest.sha)
                    files.put(forgedFile, forgedBytes, NativeWorkFiles.MAX_INDEX_BYTES)
                    try {
                        val reopenFailure = assertThrows(IllegalArgumentException::class.java) {
                            NativeWorkCodec(files).decode(forgedManifest)
                        }
                        assertEquals("The rendered 16-bit image does not belong to this Pro revision.", reopenFailure.message)
                    } finally {
                        forgedFile.delete()
                    }

                    openPro(editor, baseName)
                    editor.awaitPro { it.saveTarget.savedRef == standalone.project && it.document.linkedFinishes.isEmpty() }
                    openPro(editor, finishName)
                    val reopened = editor.awaitPro { it.saveTarget.savedRef == saved.project && it.document == finished.document }
                    assertEquals(layers, reopened.document.layers)
                    assertEquals(document.layerTree, reopened.document.layerTree)
                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != first.uri && it.precision != null && it.document == EditDocument()
                    }
                    exposed.assertSameSamples(DeliveryPng(fixture.read(returned.uri), profileBytes))
                    assertArrayEquals(lowerBytes, fixture.read(lowSource))
                    assertArrayEquals(upperBytes, fixture.read(highSource))
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, baseName))
                }
            }
        }
    }

    @Test fun layeredP3PrecisionCarriesPointwiseColorThroughNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = RegularWorkingProfile.DISPLAY_P3
        val profileBytes = PrecisionWorkingProfiles.bytes(profile.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val masterName = "Color master $suffix"
        val finishName = "Color finish $suffix"
        val convertedName = "Profile finish $suffix"
        val sharpenedName = "Sharp finish $suffix"
        val lowerOpacity = .75f
        val upperOpacity = .625f
        val warmth = .25f
        val saturation = .30f
        val recipe = EditDocument(
            precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = warmth),
            precisionSaturation = RegularPrecisionSaturationEdits(saturation)
        )
        val lowerBytes = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, profile.space, profileBytes, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val start = x * 4
                    row[start] = .10f + x * .0004f
                    row[start + 1] = .42f - y * .0005f
                    row[start + 2] = .13f
                    row[start + 3] = if (y != 32) .8f else when (x) {
                        128 -> .4f
                        129, 130 -> 0f
                        else -> .8f
                    }
                }
            }
        }.toByteArray()
        val upperBytes = fixturePng(28_000, profileBytes, patchRed = 47_000)
        val lower = Tiff(lowerBytes)
        val upper = DeliveryPng(upperBytes, profileBytes)
        val samples = listOf(10 to 0, 128 to 32, 129 to 32, 130 to 32)

        fun linear(code: Int): Double {
            val value = code / 65_535.0
            return (if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4))
                .toFloat().toDouble()
        }

        fun encoded(linear: Double): Int {
            val value = linear.coerceIn(0.0, 1.0)
            val rgb = if (value <= .0031308) 12.92 * value else 1.055 * Math.pow(value, 1.0 / 2.4) - .055
            return (rgb * 65_535).roundToInt()
        }

        fun expectedBase(x: Int, y: Int): IntArray {
            val top = (upper.channel(x, y, 3) / 65_535f).toDouble() * upperOpacity
            val bottom = (lower.channel(x, y, 3) / 65_535f).toDouble() * lowerOpacity * (1 - top)
            val alpha = top + bottom
            val rgb = IntArray(3) { channel ->
                if (alpha == 0.0) 0 else encoded(((linear(upper.channel(x, y, channel)) * top +
                    linear(lower.channel(x, y, channel)) * bottom) / alpha).toFloat().toDouble())
            }
            return rgb + (alpha.toFloat().toDouble() * 65_535).roundToInt()
        }

        fun expectedColor(base: IntArray): IntArray {
            if (base[3] == 0) return base
            val red = linear(base[0])
            val green = linear(base[1])
            val blue = linear(base[2])
            // Bradford adaptation from D65 to xy (.3192, .3330), expressed in linear Display P3.
            val warmed = floatArrayOf(
                (1.0158986493581 * red + .0194854837976 * green + .0027860130685 * blue).toFloat(),
                (-.0006406408760 * red + .9920540694796 * green + .0008115525910 * blue).toFloat(),
                (-.0001683040109 * red - .0003546107705 * green + .9581235779568 * blue).toFloat()
            )
            val luminance = .2289745640697488 * warmed[0] + .6917385218365064 * warmed[1] +
                .079286914093745 * warmed[2]
            val rgb = IntArray(3) { channel ->
                encoded((luminance + (warmed[channel] - luminance) * (1 + saturation.toDouble()))
                    .toFloat().toDouble())
            }
            return rgb + base[3]
        }

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun chooseWorkspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }

        fun requestBring(editor: RegularDngEditor, workspace: String) {
            chooseWorkspace(workspace)
            editor.waitText("Bring current work")
            tap("Bring current work")
        }

        fun openPro(editor: RegularDngEditor, name: String) {
            compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
            tap("Open project…")
            editor.waitText(name)
            tap(name)
        }

        fun adjust(label: String, value: Float) {
            compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText(label, substring = false))
            tap(label)
            compose.onNodeWithContentDescription("Adjust " + label)
                .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }

        fun imageLayer(uri: Uri, name: String, bytes: ByteArray, format: RegularPrecisionFormat, opacity: Float): ProLayer {
            val identity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(bytes), bytes.size.toLong(), WIDTH, HEIGHT)
            return ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = name, opacity = opacity, layerId = java.util.UUID.randomUUID().toString(),
                    precisionPng16 = ProPrecisionBridge.photoRef(identity, profile, sourceFormat = format)),
                size
            )
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val lowSource = fixture.tiff("color-lower", lowerBytes)
            val highSource = fixture.png("color-upper", upperBytes)
            val delivery = fixture.png("color-before-reopen", SENTINEL)
            val convertedDelivery = fixture.png("color-converted", SENTINEL)
            val sharpenedDelivery = fixture.png("color-sharpened", SENTINEL)
            val layers = listOf(
                imageLayer(lowSource, "Lower TIFF", lowerBytes, RegularPrecisionFormat.TIFF16, lowerOpacity),
                imageLayer(highSource, "Upper PNG", upperBytes, RegularPrecisionFormat.PNG16, upperOpacity)
            )
            val canvas = ProDocument(layers = layers, background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size,
                layerTree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }))
            val master = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            assertEquals(size, ProPrecisionBridge.layeredBridgeSize(master, profile))
            val native = NativeWorkCodec(NativeWorkFiles(fixture.storage))

            fun activeWork() = runBlocking {
                val catalog = fixture.store.recover()
                check(catalog is NativeWorkResult.Ok)
                val loaded = fixture.store.load(requireNotNull(catalog.value.active).ref)
                check(loaded is NativeWorkResult.Ok)
                loaded.value.state
            }

            Closeable {
                for (name in listOf(sharpenedName, convertedName, finishName, masterName)) {
                    ProStore.deletionTarget(fixture.storage, name)?.let {
                        assertTrue(ProStore.deleteNamed(fixture.storage, it))
                    }
                }
            }.use {
                assertTrue(ProStore.save(fixture.storage, masterName, master, master))
                val standalone = requireNotNull(ProStore.loadNamed(fixture.storage, masterName))
                assertNull(standalone.content.linkedWork)
                fixture.withProviderEditor(compose, lowSource, aliases = setOf(highSource)) { editor ->
                    chooseWorkspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, masterName)
                    assertEquals(master, editor.awaitPro { it.saveTarget.savedRef == standalone.project }.document)

                    requestBring(editor, "Photo editing")
                    editor.waitText("Photo ▾")
                    val first = editor.awaitRegular { it.precision != null && it.uri !in setOf(lowSource, highSource) }
                    assertEquals(RegularPrecisionFormat.PNG16, first.precisionFormat)
                    assertEquals(EditDocument(), first.document)
                    val firstLink = requireNotNull(activeWork().link)
                    val firstRender = requireNotNull(firstLink.derivative)
                    assertTrue(firstLink.isLayeredPrecision)
                    assertEquals(master, native.pro(firstRender.parent))
                    val base = DeliveryPng(fixture.read(first.uri), profileBytes)
                    for ((x, y) in samples) {
                        val expected = expectedBase(x, y)
                        base.expect(x, y, expected[0], expected[1], expected[2], expected[3])
                    }

                    adjust("Warmth", warmth)
                    adjust("Saturation", saturation)
                    editor.awaitRegular { it.ownerId == first.ownerId && it.document == recipe }
                    val profileTools = compose.onNodeWithTag("regular-develop-tools")
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    editor.deliverPngExport(delivery) { assertArrayEquals(SENTINEL, fixture.read(delivery)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                    val graded = DeliveryPng(fixture.read(delivery), profileBytes)
                    for ((x, y) in samples) {
                        val expected = expectedColor(expectedBase(x, y))
                        graded.expect(x, y, expected[0], expected[1], expected[2], expected[3])
                    }
                    assertNotEquals(base.channel(128, 32, 0), graded.channel(128, 32, 0))

                    requestBring(editor, "Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    val finished = editor.awaitPro { it.document.linkedFinishes.size == 1 }.document
                    assertEquals(master, finished.copy(linkedFinishes = emptyList()))
                    val finish = finished.linkedFinishes.single()
                    assertEquals(recipe, native.finishRecipe(finish))
                    assertEquals(firstRender.parent.sha, finish.proParentSha)
                    assertEquals(firstRender.sha, finish.derivativeSha)

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(finishName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved", substring = true)
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, finishName))
                    val manifest = requireNotNull(saved.content.linkedWork)
                    assertEquals(27, native.open(manifest).getInt("version"))
                    val savedWork = native.decode(manifest)
                    assertEquals(firstLink, savedWork.link)
                    assertEquals(finished, savedWork.pro?.document)
                    assertEquals(master, native.pro(requireNotNull(savedWork.link?.derivative).parent))

                    openPro(editor, masterName)
                    assertEquals(master, editor.awaitPro { it.saveTarget.savedRef == standalone.project }.document)
                    openPro(editor, finishName)
                    assertEquals(finished, editor.awaitPro { it.saveTarget.savedRef == saved.project }.document)
                    requestBring(editor, "Photo editing")
                    editor.waitText("Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != first.uri && it.precision != null && it.document == EditDocument()
                    }
                    assertEquals(RegularPrecisionFormat.PNG16, returned.precisionFormat)
                    val returnedRender = requireNotNull(activeWork().link?.derivative)
                    assertEquals(finished, native.pro(returnedRender.parent))
                    assertEquals(returned.precision?.sha256, returnedRender.sha)
                    graded.assertSameSamples(DeliveryPng(fixture.read(returned.uri), profileBytes))

                    profileTools.performScrollToNode(hasText("Color profile", substring = false))
                    tap("Color profile")
                    tap("Convert working")
                    compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText("Convert to sRGB"))
                    tap("Convert to sRGB")
                    val conversion = EditDocument(precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.SRGB))
                    editor.awaitRegular { it.ownerId == returned.ownerId && it.document == conversion }
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(convertedDelivery) { assertArrayEquals(SENTINEL, fixture.read(convertedDelivery)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG", substring = true)
                    val converted = DeliveryPng(fixture.read(convertedDelivery))
                    for ((x, y) in samples) {
                        val red = linear(graded.channel(x, y, 0))
                        val green = linear(graded.channel(x, y, 1))
                        val blue = linear(graded.channel(x, y, 2))
                        // CSS Color 4 D65 P3-to-XYZ and XYZ-to-sRGB matrices, multiplied independently.
                        // https://www.w3.org/TR/css-color-4/#color-conversion-code
                        val expected = intArrayOf(
                            encoded((1.2249401762806 * red - .2249401762806 * green).toFloat().toDouble()),
                            encoded((-.0420569547097 * red + 1.0420569547097 * green).toFloat().toDouble()),
                            encoded((-.0196375545903 * red - .0786360455506 * green + 1.0982736001410 * blue)
                                .toFloat().toDouble())
                        )
                        for (channel in 0..2) {
                            assertTrue(kotlin.math.abs(expected[channel] - converted.channel(x, y, channel)) <= 1)
                        }
                        assertEquals(graded.channel(x, y, 3), converted.channel(x, y, 3))
                    }
                    assertNotEquals(graded.channel(128, 32, 0), converted.channel(128, 32, 0))

                    requestBring(editor, "Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    val convertedPro = editor.awaitPro { it.document.linkedFinishes.size == 2 }.document
                    assertEquals(finished, convertedPro.copy(linkedFinishes = convertedPro.linkedFinishes.take(1)))
                    val conversionFinish = convertedPro.linkedFinishes.last()
                    assertEquals(conversion, native.finishRecipe(conversionFinish))
                    assertEquals(returnedRender.parent.sha, conversionFinish.proParentSha)
                    assertEquals(returnedRender.sha, conversionFinish.derivativeSha)
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(convertedName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved", substring = true)
                    val savedConverted = requireNotNull(ProStore.loadNamed(fixture.storage, convertedName))
                    val convertedManifest = requireNotNull(savedConverted.content.linkedWork)
                    assertEquals(28, native.open(convertedManifest).getInt("version"))
                    assertEquals(convertedPro, native.decode(convertedManifest).pro?.document)

                    openPro(editor, masterName)
                    assertEquals(master, editor.awaitPro { it.saveTarget.savedRef == standalone.project }.document)
                    openPro(editor, convertedName)
                    assertEquals(convertedPro, editor.awaitPro { it.saveTarget.savedRef == savedConverted.project }.document)
                    requestBring(editor, "Photo editing")
                    editor.waitText("Photo ▾")
                    val srgb = editor.awaitRegular {
                        it.uri != returned.uri && it.precision != null && it.document == EditDocument()
                    }
                    val convertedLink = requireNotNull(activeWork().link)
                    val srgbRender = requireNotNull(convertedLink.derivative)
                    assertEquals(RegularWorkingProfile.DISPLAY_P3, convertedLink.precisionProfile)
                    assertEquals(RegularWorkingProfile.SRGB, srgbRender.precisionPng16?.profile)
                    assertEquals(convertedPro, native.pro(srgbRender.parent))
                    assertEquals(srgb.precision?.sha256, srgbRender.sha)
                    converted.assertSameSamples(DeliveryPng(fixture.read(srgb.uri)))

                    adjust("Sharpen", .75f)
                    val detail = EditDocument(precisionDetail = RegularDetailEdits(sharpen = .75f))
                    editor.awaitRegular { it.ownerId == srgb.ownerId && it.document == detail }
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(sharpenedDelivery) {
                        assertArrayEquals(SENTINEL, fixture.read(sharpenedDelivery))
                    }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG", substring = true)
                    val sharpened = DeliveryPng(fixture.read(sharpenedDelivery))
                    assertTrue(samples.any { (x, y) ->
                        (0..2).any { channel -> converted.channel(x, y, channel) != sharpened.channel(x, y, channel) }
                    })
                    for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                        assertEquals(converted.channel(x, y, 3), sharpened.channel(x, y, 3))
                    }

                    requestBring(editor, "Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    val withDetail = editor.awaitPro { it.document.linkedFinishes.size == 3 }.document
                    assertEquals(convertedPro, withDetail.copy(linkedFinishes = withDetail.linkedFinishes.take(2)))
                    val detailFinish = withDetail.linkedFinishes.last()
                    assertEquals(detail, native.finishRecipe(detailFinish))
                    assertEquals(srgbRender.parent.sha, detailFinish.proParentSha)
                    assertEquals(srgbRender.sha, detailFinish.derivativeSha)

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(sharpenedName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved", substring = true)
                    val savedSharp = requireNotNull(ProStore.loadNamed(fixture.storage, sharpenedName))
                    val detailManifest = requireNotNull(savedSharp.content.linkedWork)
                    assertEquals(30, native.open(detailManifest).getInt("version"))
                    assertEquals(withDetail, native.decode(detailManifest).pro?.document)
                    val wrongBytes = native.open(detailManifest).put("version", 28).toString().toByteArray(Charsets.UTF_8)
                    val wrongVersion = NativeManifestRef(NativeWorkFiles.digest(wrongBytes))
                    val files = NativeWorkFiles(fixture.storage)
                    val wrongFile = files.manifest(wrongVersion.sha)
                    files.put(wrongFile, wrongBytes, NativeWorkFiles.MAX_INDEX_BYTES)
                    try {
                        assertThrows(IllegalArgumentException::class.java) { native.decode(wrongVersion) }
                    } finally {
                        wrongFile.delete()
                    }

                    openPro(editor, convertedName)
                    assertEquals(convertedPro, editor.awaitPro { it.saveTarget.savedRef == savedConverted.project }.document)
                    openPro(editor, sharpenedName)
                    assertEquals(withDetail, editor.awaitPro { it.saveTarget.savedRef == savedSharp.project }.document)
                    requestBring(editor, "Photo editing")
                    editor.waitText("Photo ▾")
                    val returnedSharp = editor.awaitRegular {
                        it.uri != srgb.uri && it.precision != null && it.document == EditDocument()
                    }
                    sharpened.assertSameSamples(DeliveryPng(fixture.read(returnedSharp.uri)))
                    assertArrayEquals(lowerBytes, fixture.read(lowSource))
                    assertArrayEquals(upperBytes, fixture.read(highSource))
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, masterName))
                }
            }
        }
    }

    @Test fun layeredP3AssignmentAndConversionKeepNamedEditableWorkAndNativeCustody() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val p3 = RegularWorkingProfile.DISPLAY_P3
        val profile = PrecisionWorkingProfiles.bytes(p3.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val masterName = "Assign master " + suffix
        val assignedName = "Assigned " + suffix
        val convertedName = "Converted " + suffix
        val badName = "Invalid assign " + suffix
        val assignment = EditDocument(precisionProfile = RegularProfileEdits(
            assignedSource = RegularWorkingProfile.SRGB))
        val conversion = EditDocument(precisionProfile = RegularProfileEdits(convertedTo = p3))
        val lowerBytes = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, p3.space, profile, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val at = x * 4
                    row[at] = .10f + x * .0004f
                    row[at + 1] = .42f - y * .0005f
                    row[at + 2] = .13f
                    row[at + 3] = if (y != 32) .8f else when (x) {
                        128 -> .4f
                        129, 130 -> 0f
                        else -> .8f
                    }
                }
            }
        }.toByteArray()
        val upperBytes = fixturePng(28_000, profile, patchRed = 47_000)
        // Independent D65-primary matrix solve, IEC SDR transfer and Float32 row boundaries.
        // Assignment keeps the delivered integers; conversion starts from that quantized row.
        val probes = listOf(
            intArrayOf(10, 0, 28420, 34632, 28995, 55705, 29643, 34448, 29440),
            intArrayOf(128, 32, 40770, 39878, 28473, 33997, 40613, 39908, 29747),
            intArrayOf(129, 32, 0, 0, 0, 0, 0, 0, 0),
            intArrayOf(130, 32, 23000, 23000, 23000, 40959, 23000, 23000, 23000),
            intArrayOf(0, 0, 26762, 33429, 27474, 55705, 28092, 33234, 27947),
            intArrayOf(255, 34, 25732, 30312, 23823, 55705, 26617, 30174, 24399)
        )
        fun linear(code: Int): Double {
            val value = code / 65_535.0
            return (if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4))
                .toFloat().toDouble()
        }
        fun encoded(value: Double): Int {
            val clipped = value.coerceIn(0.0, 1.0)
            val code = if (clipped <= .0031308) 12.92 * clipped
                else 1.055 * Math.pow(clipped, 1.0 / 2.4) - .055
            return (code * 65_535).roundToInt()
        }
        fun assertBase(image: DeliveryPng) {
            for (point in probes) image.expect(point[0], point[1],
                point[2], point[3], point[4], point[5])
        }
        fun assertConverted(image: DeliveryPng, base: DeliveryPng) {
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                val red = linear(base.channel(x, y, 0))
                val green = linear(base.channel(x, y, 1))
                val blue = linear(base.channel(x, y, 2))
                val expected = intArrayOf(
                    encoded((.8224619687143625 * red + .1775380312856381 * green).toFloat().toDouble()),
                    encoded((.0331941988509616 * red + .9668058011490385 * green).toFloat().toDouble()),
                    encoded((.0170826307211200 * red + .0723974406639634 * green +
                        .9105199286149165 * blue).toFloat().toDouble())
                )
                for (channel in 0..2) assertTrue("Converted P3 channel at (" + x + ", " + y + ")",
                    kotlin.math.abs(expected[channel] - image.channel(x, y, channel)) <= 1)
                assertEquals(base.channel(x, y, 3), image.channel(x, y, 3))
            }
            for (point in probes) {
                for (channel in 0..2) assertTrue(kotlin.math.abs(point[6 + channel] -
                    image.channel(point[0], point[1], channel)) <= 1)
                assertEquals(point[5], image.channel(point[0], point[1], 3))
            }
            image.expect(129, 32, 0, 0)
            assertNotEquals(base.channel(128, 32, 2), image.channel(128, 32, 2))
        }
        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun workspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }
        fun bring(editor: RegularDngEditor, label: String, header: String) {
            workspace(label)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }
        fun openPro(editor: RegularDngEditor, name: String) {
            compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
            tap("Open project…")
            editor.waitText(name)
            tap(name)
        }
        fun changeProfile(label: String, convert: Boolean) {
            val deck = compose.onNodeWithTag("regular-develop-tools")
            compose.waitUntil(15_000) { deck.isDisplayed() }
            deck.performScrollToNode(hasText("Color profile", substring = false))
            tap("Color profile")
            if (convert) tap("Convert working")
            compose.onNodeWithTag("regular-working-profile-targets")
                .performScrollToNode(hasText(label, substring = false))
            tap(label)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val lowSource = fixture.tiff("assign-lower", lowerBytes)
            val highSource = fixture.png("assign-upper", upperBytes)
            val srgbOutput = fixture.png("assigned-srgb", SENTINEL)
            val p3Output = fixture.png("converted-p3", SENTINEL)
            fun imageLayer(uri: Uri, name: String, bytes: ByteArray,
                format: RegularPrecisionFormat, opacity: Float): ProLayer {
                val identity = RegularPrecisionSource.Identity(
                    NativeWorkFiles.digest(bytes), bytes.size.toLong(), WIDTH, HEIGHT)
                return ProImageGeometry.recordImport(ProLayer(
                    uri.toString(), name = name, opacity = opacity,
                    layerId = java.util.UUID.randomUUID().toString(),
                    precisionPng16 = ProPrecisionBridge.photoRef(identity, p3, sourceFormat = format)), size)
            }
            val layers = listOf(
                imageLayer(lowSource, "Lower TIFF", lowerBytes, RegularPrecisionFormat.TIFF16, .75f),
                imageLayer(highSource, "Upper PNG", upperBytes, RegularPrecisionFormat.PNG16, .625f))
            val canvas = ProDocument(layers = layers, background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size,
                layerTree = ProLayerTree(layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }))
            val master = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            assertEquals(size, ProPrecisionBridge.layeredBridgeSize(master, p3))
            val files = NativeWorkFiles(fixture.storage)
            val variants = mutableListOf<File>()
            data class NamedLayered(
                val named: NamedProject<ProStore.SavedProject>, val state: NativeWorkState,
                val manifest: NativeManifestRef, val bytes: ByteArray
            )
            fun activeWork(): NativeWorkState = runBlocking {
                val catalog = fixture.store.recover()
                check(catalog is NativeWorkResult.Ok)
                val loaded = fixture.store.load(requireNotNull(catalog.value.active).ref)
                check(loaded is NativeWorkResult.Ok)
                loaded.value.state
            }
            fun assertOriginals() {
                assertArrayEquals(lowerBytes, fixture.read(lowSource))
                assertArrayEquals(upperBytes, fixture.read(highSource))
            }
            fun assertGraph(document: ProDocument, finishes: Int) {
                assertEquals(finishes, document.linkedFinishes.size)
                assertEquals(master, document.copy(linkedFinishes = emptyList()))
                assertEquals(layers, document.layers)
                assertEquals(master.layerTree, document.layerTree)
            }
            fun assertDerivative(state: NativeWorkState, parent: ProDocument, outputProfile: RegularWorkingProfile): ByteArray {
                val link = requireNotNull(state.link)
                val derivative = requireNotNull(link.derivative)
                val regular = requireNotNull(state.regular)
                assertTrue(link.isLayeredPrecision)
                assertNull(link.ownedPlacementId)
                assertEquals(p3, link.precisionProfile)
                assertEquals(size, link.regularInput)
                assertEquals(parent, NativeWorkCodec(files).pro(derivative.parent))
                assertEquals(size, derivative.size)
                assertTrue(derivative.hasAlpha)
                assertEquals(outputProfile, derivative.precisionPng16?.profile)
                assertEquals(RegularPrecisionFormat.PNG16, regular.precisionFormat)
                assertEquals(derivative.uri, regular.uri)
                assertEquals(derivative.sha, regular.precision?.sha256)
                assertEquals(derivative.bytes, regular.precision?.byteLength)
                assertEquals(ProPrecisionBridge.photoRef(requireNotNull(regular.precision), outputProfile),
                    derivative.precisionPng16)
                val bytes = fixture.read(regular.uri)
                assertEquals(derivative.bytes, bytes.size.toLong())
                assertEquals(derivative.sha, NativeWorkFiles.digest(bytes))
                NativeWorkCodec(files).verifyDerivative(derivative)
                return bytes
            }
            fun assertNamedUnchanged(saved: NamedLayered) {
                assertEquals(saved.named, ProStore.loadNamed(fixture.storage, saved.named.project.name))
                assertEquals(saved.named.project, ProStore.deletionTarget(fixture.storage, saved.named.project.name))
                assertArrayEquals(saved.bytes, files.manifest(saved.manifest.sha).readBytes())
            }
            fun assertNamedCustody(saved: NamedLayered, actual: NativeWorkState) {
                val before = saved.state
                assertNotEquals(before.id, actual.id)
                assertEquals(before.mode, actual.mode)
                assertEquals(before.link, actual.link)
                val regular = requireNotNull(before.regular)
                val reopenedRegular = requireNotNull(actual.regular)
                assertNotEquals(regular.ownerId, reopenedRegular.ownerId)
                assertEquals(regular.copy(ownerId = reopenedRegular.ownerId, clean = regular.document), reopenedRegular)
                val pro = requireNotNull(before.pro)
                val reopenedPro = requireNotNull(actual.pro)
                assertNotEquals(pro.ownerId, reopenedPro.ownerId)
                assertNotEquals(reopenedRegular.ownerId, reopenedPro.ownerId)
                val target = pro.saveTarget.copy(name = saved.named.project.name, savedRef = saved.named.project,
                    nativeOwnerId = reopenedPro.ownerId + "/" + pro.saveTarget.workId)
                fun rebound(entry: ProHistoryEntry): ProHistoryEntry {
                    val oldTarget = entry.saveTarget
                    val owned = oldTarget.copy(nativeOwnerId = reopenedPro.ownerId + "/" + oldTarget.workId)
                    val bound = when {
                        oldTarget.workId == target.workId -> target
                        oldTarget.savedRef?.id != null && oldTarget.savedRef.id == target.savedRef?.id ->
                            owned.copy(name = target.name, savedRef = target.savedRef)
                        else -> owned
                    }
                    return entry.copy(saveTarget = bound)
                }
                val baselines = pro.baselines + (target.workId to ProWorkBaseline(
                    pro.baselines[target.workId]?.entryDocument ?: pro.entry ?: pro.document, pro.document))
                assertEquals(pro.copy(ownerId = reopenedPro.ownerId, saveTarget = target, baselines = baselines,
                    history = ProHistory(pro.history.undo.map(::rebound), pro.history.redo.map(::rebound))), reopenedPro)
                assertNamedUnchanged(saved)
                assertOriginals()
            }
            fun saveAs(editor: RegularDngEditor, name: String): NamedLayered {
                val before = activeWork()
                compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                tap("Save project as…")
                editor.waitText("Save Pro project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsEnabled().performTouchInput { click(center) }
                editor.waitText("Editable Pro project saved", substring = true)
                val saved = requireNotNull(ProStore.loadNamed(fixture.storage, name))
                val manifest = requireNotNull(saved.content.linkedWork)
                val native = NativeWorkCodec(files)
                val root = native.open(manifest)
                assertEquals(40, root.getInt("version"))
                assertEquals(28, root.getInt("layeredBaseVersion"))
                val work = native.decode(manifest)
                assertEquals(before, work)
                val record = root.getJSONObject("pro").getJSONObject("document")
                val bytes = files.record(record.getString("sha")).readBytes()
                assertEquals(record.getLong("bytes"), bytes.size.toLong())
                assertEquals(record.getString("sha"), NativeWorkFiles.digest(bytes))
                assertEquals(117, JSONObject(String(bytes, Charsets.UTF_8)).getInt("version"))
                assertEquals(work.pro?.document, ProStore.decode(String(bytes, Charsets.UTF_8)))
                return NamedLayered(saved, work, manifest, files.manifest(manifest.sha).readBytes())
            }
            fun variant(ref: NativeManifestRef, change: (JSONObject) -> Unit): NativeManifestRef {
                val root = NativeWorkCodec(files).open(ref)
                change(root)
                val bytes = root.toString().toByteArray(Charsets.UTF_8)
                val changed = NativeManifestRef(NativeWorkFiles.digest(bytes))
                assertNotEquals(ref, changed)
                val file = files.manifest(changed.sha)
                val existed = file.exists()
                files.put(file, bytes, NativeWorkFiles.MAX_INDEX_BYTES)
                if (!existed) variants += file
                return changed
            }
            fun assertRejected(label: String, ref: NativeManifestRef) {
                val mode = NativeWorkMode.valueOf(JSONObject(String(
                    files.manifest(ref.sha).readBytes(), Charsets.UTF_8)).getString("mode"))
                val decoded = runCatching { NativeWorkCodec(files).decode(ref) }
                val failure = requireNotNull(decoded.exceptionOrNull()) { label + " decoded unexpectedly" }
                assertTrue(label + " must fail native validation, not an unrelated runtime error",
                    failure is IllegalArgumentException || failure is org.json.JSONException)
                val named = runCatching {
                    when (mode) {
                        NativeWorkMode.REGULAR -> NativeWorkCodec(files).linkedRegular("Native profile control", ref)
                        NativeWorkMode.PRO -> NativeWorkCodec(files).linkedPro(ref)
                    }
                }
                assertNull(label + " must also refuse named loading", named.getOrNull())
                named.exceptionOrNull()?.let {
                    assertTrue(label + " must fail named validation",
                        it is IllegalArgumentException || it is org.json.JSONException)
                }
            }
            fun roundTrip(state: NativeWorkState, version: Int, base: Int? = null): NativeManifestRef {
                val prepared = NativeWorkCodec(files).encode(state)
                val root = NativeWorkCodec(files).open(prepared.manifest)
                assertEquals(version, root.getInt("version"))
                if (base == null) assertFalse(root.has("layeredBaseVersion"))
                else assertEquals(base, root.getInt("layeredBaseVersion"))
                assertEquals(prepared.state, NativeWorkCodec(files).decode(prepared.manifest))
                when (prepared.state.mode) {
                    NativeWorkMode.REGULAR -> {
                        val expected = requireNotNull(prepared.state.regular)
                        val named = requireNotNull(NativeWorkCodec(files).linkedRegular(
                            "Native profile control", prepared.manifest))
                        assertEquals(SavedProject("Native profile control", expected.uri, expected.document,
                            prepared.manifest), named)
                    }
                    NativeWorkMode.PRO -> {
                        val expected = requireNotNull(prepared.state.pro)
                        val named = requireNotNull(NativeWorkCodec(files).linkedPro(prepared.manifest))
                        assertEquals(ProStore.SavedProject(expected.document, expected.reset ?: expected.document,
                            prepared.manifest), named)
                    }
                }
                return prepared.manifest
            }
            fun retainedControls(neutral: NativeWorkState, assigned: NamedLayered) {
                val base = neutral.copy(mode = NativeWorkMode.PRO)
                val clean = requireNotNull(base.pro)
                val finished = requireNotNull(assigned.state.pro).document
                val entry = ProHistoryEntry(finished, clean.reset, 0, clean.saveTarget)
                val resetEntry = ProHistoryEntry(master, finished, 0, clean.saveTarget)
                val key = clean.saveTarget.workId
                val retained = listOf(
                    "current" to clean.copy(document = finished),
                    "reset" to clean.copy(reset = finished),
                    "entry" to clean.copy(entry = finished),
                    "undo" to clean.copy(history = clean.history.copy(undo = clean.history.undo + entry)),
                    "redo" to clean.copy(history = clean.history.copy(redo = clean.history.redo + entry)),
                    "undo reset" to clean.copy(history = clean.history.copy(undo = clean.history.undo + resetEntry)),
                    "redo reset" to clean.copy(history = clean.history.copy(redo = clean.history.redo + resetEntry)),
                    "baseline entry" to clean.copy(baselines = clean.baselines + (key to ProWorkBaseline(finished, master))),
                    "baseline saved" to clean.copy(baselines = clean.baselines + (key to ProWorkBaseline(master, finished)))
                )
                for ((label, pro) in retained) {
                    val manifest = roundTrip(base.copy(pro = pro), 40, 28)
                    val downgraded = variant(manifest) {
                        it.put("version", 28)
                        it.remove("layeredBaseVersion")
                    }
                    assertRejected("Retained assignment in " + label, downgraded)
                }
                val origin = NativeWorkCodec(files).pro(finished)
                val originOnly = base.copy(link = requireNotNull(base.link).copy(proOrigin = origin))
                // Existing tier selection does not count an independent proOrigin as a profile-edit tier.
                val originManifest = roundTrip(originOnly, 40, 27)
                assertRejected("Retained assignment in Pro origin", variant(originManifest) {
                    it.put("version", 27)
                    it.remove("layeredBaseVersion")
                })
                val onePhoto = master.copy(layers = listOf(master.layers.first()), layerTree = null,
                    linkedFinishes = finished.linkedFinishes)
                assertTrue(ProMath.valid(onePhoto))
                assertFalse(ProPrecisionBridge.isLayeredPrecision(onePhoto))
                val independent = ProHistoryEntry(onePhoto, master, 0, clean.saveTarget)
                val independentState = base.copy(pro = clean.copy(
                    history = clean.history.copy(undo = clean.history.undo + independent)))
                val old = roundTrip(independentState, 28)
                assertEquals(master, requireNotNull(NativeWorkCodec(files).linkedPro(old)).document)
                // The same finish is first consumed by a single photo, then by layered history.
                roundTrip(base.copy(pro = clean.copy(document = onePhoto, selectedLayer = 0,
                    history = clean.history.copy(undo = clean.history.undo + entry))), 40, 28)
                val upper = master.layers.last()
                val duplicate = ProImageGeometry.recordImport(
                    upper.copy(layerId = java.util.UUID.randomUUID().toString()), size,
                    placement = upper.sourcePlacement)
                val tree = requireNotNull(requireNotNull(master.layerTree).duplicateAfter(
                    requireNotNull(upper.layerId), requireNotNull(duplicate.layerId)))
                val triple = master.copy(layers = master.layers + duplicate, layerTree = tree)
                assertTrue(ProMath.valid(triple))
                val assignedPro = requireNotNull(assigned.state.pro)
                val history = ProHistoryEntry(triple, assignedPro.reset, triple.layers.lastIndex, assignedPro.saveTarget)
                val wider = assigned.state.copy(pro = assignedPro.copy(
                    history = assignedPro.history.copy(undo = assignedPro.history.undo + history)))
                val widerManifest = roundTrip(wider, 40, 29)
                val legacyBase = variant(widerManifest) { it.put("layeredBaseVersion", 28) }
                assertEquals(NativeWorkCodec(files).decode(widerManifest), NativeWorkCodec(files).decode(legacyBase))
                for (version in 1..39) assertRejected("Old label " + version, variant(assigned.manifest) {
                    it.put("version", version)
                    it.remove("layeredBaseVersion")
                })
                assertRejected("Missing base tier", variant(assigned.manifest) { it.remove("layeredBaseVersion") })
                for (invalid in listOf<Any>(JSONObject.NULL, "28", 28.5, 26, 39, true)) {
                    assertRejected("Invalid base tier " + invalid, variant(assigned.manifest) {
                        it.put("layeredBaseVersion", invalid)
                    })
                }
                assertRejected("Untruthful base tier", variant(assigned.manifest) { it.put("layeredBaseVersion", 27) })
                val neutralManifest = roundTrip(base, 27)
                // An independent one-photo origin must not alter legacy finish collection.
                // The old link encoder retained only the origin; every later link ref already exists.
                val neutralBytes = files.manifest(neutralManifest.sha).readBytes()
                val neutralText = String(neutralBytes, Charsets.UTF_8)
                val neutralJson = JSONObject(neutralText)
                fun orderedDigests(json: JSONObject, field: String): List<String> =
                    json.getJSONArray(field).let { refs -> (0 until refs.length()).map { refs.getString(it) } }
                val neutralRecords = orderedDigests(neutralJson, "records")
                val neutralDerivatives = orderedDigests(neutralJson, "derivatives")
                val neutralLink = requireNotNull(base.link)
                val neutralDerivative = requireNotNull(neutralLink.derivative)
                val independentFinish = onePhoto.linkedFinishes.single()
                assertEquals(1, onePhoto.layers.size)
                assertEquals(neutralDerivative.parent.sha, independentFinish.proParentSha)
                assertTrue(requireNotNull(neutralLink.regularOrigin).sha in neutralRecords)
                assertTrue(neutralDerivative.parent.sha in neutralRecords)
                assertTrue(independentFinish.derivativeSha in neutralDerivatives)
                assertFalse(independentFinish.sha in neutralRecords)
                // Materialize the origin in a separate codec before the candidate collector exists.
                val singlePhotoOrigin = NativeWorkCodec(files).pro(onePhoto)
                assertFalse(singlePhotoOrigin.sha in neutralRecords)
                assertTrue(neutralRecords.isNotEmpty())
                val oldOriginText = neutralJson.getJSONObject("link").getJSONObject("pro").toString()
                val newOriginText = "{\"sha\":\"" + singlePhotoOrigin.sha +
                    "\",\"bytes\":" + singlePhotoOrigin.bytes + "}"
                val oldRecordsText = neutralJson.getJSONArray("records").toString()
                val newRecordsText = oldRecordsText.dropLast(1) + ",\"" + singlePhotoOrigin.sha + "\"]"
                fun replaceLegacyFragment(text: String, before: String, after: String): String {
                    val at = text.indexOf(before)
                    assertTrue("Legacy fragment must occur exactly once",
                        at >= 0 && at == text.lastIndexOf(before))
                    return text.replaceRange(at, at + before.length, after)
                }
                val expectedOrigin = replaceLegacyFragment(neutralText,
                    "\"pro\":" + oldOriginText, "\"pro\":" + newOriginText)
                val expectedBytes = replaceLegacyFragment(expectedOrigin,
                    "\"records\":" + oldRecordsText, "\"records\":" + newRecordsText)
                    .toByteArray(Charsets.UTF_8)
                val isolated = roundTrip(base.copy(link = neutralLink.copy(proOrigin = singlePhotoOrigin)), 27)
                val isolatedBytes = files.manifest(isolated.sha).readBytes()
                val isolatedJson = JSONObject(String(isolatedBytes, Charsets.UTF_8))
                assertArrayEquals(expectedBytes, isolatedBytes)
                assertEquals(NativeWorkFiles.digest(expectedBytes), isolated.sha)
                assertEquals(neutralRecords + singlePhotoOrigin.sha, orderedDigests(isolatedJson, "records"))
                assertEquals(neutralDerivatives, orderedDigests(isolatedJson, "derivatives"))
                assertFalse(independentFinish.sha in orderedDigests(isolatedJson, "records"))
                assertArrayEquals(neutralBytes, files.manifest(neutralManifest.sha).readBytes())
                assertRejected("Extra field on old label", variant(neutralManifest) { it.put("layeredBaseVersion", 27) })
                assertRejected("Version 40 without retained capability", variant(neutralManifest) {
                    it.put("version", 40)
                    it.put("layeredBaseVersion", 27)
                })
                assertNamedUnchanged(assigned)
                assertOriginals()
            }

            lateinit var standalone: NamedProject<ProStore.SavedProject>
            lateinit var neutralWork: NativeWorkState
            lateinit var assigned: NamedLayered
            lateinit var converted: NamedLayered
            lateinit var initialBytes: ByteArray
            lateinit var assignedBytes: ByteArray
            lateinit var assignedDerivativeBytes: ByteArray
            lateinit var assignedReturn: NativeWorkState
            lateinit var badManifest: NativeManifestRef
            Closeable {
                for (name in listOf(badName, convertedName, assignedName, masterName)) {
                    ProStore.deletionTarget(fixture.storage, name)?.let {
                        assertTrue(ProStore.deleteNamed(fixture.storage, it))
                    }
                }
                variants.forEach { it.delete() }
            }.use {
                assertTrue(ProStore.save(fixture.storage, masterName, master, master))
                standalone = requireNotNull(ProStore.loadNamed(fixture.storage, masterName))
                assertNull(standalone.content.linkedWork)
                fixture.withProviderEditor(compose, lowSource, aliases = setOf(highSource)) { editor ->
                    workspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, masterName)
                    editor.awaitPro { it.saveTarget.savedRef == standalone.project && it.document == master }
                    bring(editor, "Photo editing", "Photo ▾")
                    val first = editor.awaitRegular {
                        it.precision != null && it.uri !in setOf(lowSource, highSource) && it.document == EditDocument()
                    }
                    neutralWork = activeWork()
                    initialBytes = assertDerivative(neutralWork, master, p3)
                    assertBase(DeliveryPng(initialBytes, profile))
                    roundTrip(neutralWork, 27)
                    assertTrue(first.history.undo.isEmpty())
                    assertTrue(first.history.redo.isEmpty())
                    changeProfile("Assign sRGB", convert = false)
                    val regular = editor.awaitRegular {
                        it.ownerId == first.ownerId && it.document == assignment && it.history.undo.size == 1
                    }
                    assertEquals(listOf(first.document), regular.history.undo)
                    assertTrue(regular.history.redo.isEmpty())
                    assertEquals(first.contentRevision + 1, regular.contentRevision)
                    assertEquals(first, regular.copy(document = first.document,
                        contentRevision = first.contentRevision, history = first.history))
                    // A Regular edit awaiting Bring does not select the layered-retention envelope.
                    roundTrip(activeWork(), 27)
                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val pro = editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    assertGraph(pro.document, 1)
                    val finish = pro.document.linkedFinishes.single()
                    val firstDerivative = requireNotNull(neutralWork.link?.derivative)
                    assertEquals(assignment, NativeWorkCodec(files).finishRecipe(finish))
                    assertEquals(size, finish.input)
                    assertEquals(size, finish.output)
                    assertEquals(firstDerivative.parent.sha, finish.proParentSha)
                    assertEquals(firstDerivative.sha, finish.derivativeSha)
                    val originalPro = requireNotNull(neutralWork.pro)
                    val expectedHistory = ProHistory(
                        (originalPro.history.undo + ProHistoryEntry(originalPro.document, originalPro.reset,
                            originalPro.selectedLayer, originalPro.saveTarget)).takeLast(35), emptyList())
                    assertEquals(originalPro.copy(document = pro.document,
                        contentRevision = originalPro.contentRevision + 1, history = expectedHistory,
                        settledContext = originalPro.settledContext?.let {
                            NativeProViewContext.neutral(originalPro.saveTarget.workId,
                                originalPro.contentRevision + 1, originalPro.sourceRevision)
                        }), pro)
                    assertEquals(regular, activeWork().regular)
                    assertEquals(neutralWork.link, activeWork().link)
                    assigned = saveAs(editor, assignedName)
                    retainedControls(neutralWork, assigned)
                    badManifest = variant(assigned.manifest) {
                        it.put("version", 28)
                        it.remove("layeredBaseVersion")
                    }
                    assertRejected("Mounted old-label fixture", badManifest)
                    val bad = ProStore.saveLinkedNamed(fixture.storage, ProjectSaveIntent.Create(badName),
                        pro.document, pro.reset, badManifest)
                    assertTrue(bad is ProjectSaveResult.Saved)
                    assertNull(ProStore.loadNamed(fixture.storage, badName))
                    assertNamedUnchanged(assigned)
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, masterName))
                    assertOriginals()
                    assertArrayEquals(SENTINEL, fixture.read(srgbOutput))
                    assertArrayEquals(SENTINEL, fixture.read(p3Output))
                }
                fixture.withProviderEditor(compose, lowSource, aliases = setOf(highSource)) { editor ->
                    workspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, masterName)
                    val opened = editor.awaitPro { it.saveTarget.savedRef == standalone.project && it.document == master }
                    val expectedContext = NativeProViewContext(
                        workId = opened.saveTarget.workId,
                        contentRevision = opened.contentRevision,
                        sourceRevision = opened.sourceRevision,
                        target = NativeProViewTarget.Leaf(requireNotNull(master.layers.first().layerId)),
                        tool = NativeProContextTool.LAYERS,
                        viewport = NativeProContextViewport(1f, .5f, .5f, ProCanvasSetup.from(master))
                    )
                    val expectedPro = opened.copy(settledContext = expectedContext)
                    var settledHealthy: NativeWorkState? = null
                    compose.waitUntil(15_000) {
                        val current = runBlocking {
                            val catalog = fixture.store.recover()
                            check(catalog is NativeWorkResult.Ok)
                            val ref = catalog.value.active?.ref ?: return@runBlocking null
                            when (val loaded = fixture.store.load(ref)) {
                                is NativeWorkResult.Ok -> loaded.value.state
                                is NativeWorkResult.Failed -> {
                                    check(loaded.reason == NativeWorkFailure.STALE) {
                                        "Could not read the healthy named master: " + loaded.reason
                                    }
                                    null
                                }
                            }
                        }
                        settledHealthy = current?.takeIf { it.mode == NativeWorkMode.PRO && it.pro == expectedPro }
                        settledHealthy != null
                    }
                    val healthy = requireNotNull(settledHealthy)
                    openPro(editor, badName)
                    editor.waitText("Project unreadable or unavailable. Current work kept.")
                    assertEquals(healthy, activeWork())
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, masterName))
                    assertNamedUnchanged(assigned)
                    assertOriginals()
                    assertArrayEquals(SENTINEL, fixture.read(srgbOutput))
                    assertArrayEquals(SENTINEL, fixture.read(p3Output))
                    // Failed open keeps the shelf available; recover by selecting the genuine record.
                    editor.waitText(assignedName)
                    tap(assignedName)
                    val reopened = editor.awaitPro {
                        it.ownerId != assigned.state.pro?.ownerId &&
                            it.saveTarget.savedRef == assigned.named.project && it.document == assigned.state.pro?.document
                    }
                    assertNamedCustody(assigned, activeWork())
                    assertGraph(reopened.document, 1)
                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != neutralWork.regular?.uri && it.precision != null && it.document == EditDocument()
                    }
                    assertEquals(EditDocument(), returned.entry)
                    assertEquals(EditDocument(), returned.reset)
                    assertEquals(EditDocument(), returned.clean)
                    assertEquals(0L, returned.sourceRevision)
                    assertEquals(0L, returned.contentRevision)
                    assertTrue(returned.history.undo.isEmpty())
                    assertTrue(returned.history.redo.isEmpty())
                    assertNull(returned.savedRef)
                    assignedReturn = activeWork()
                    assertEquals(reopened, assignedReturn.pro)
                    assignedDerivativeBytes = assertDerivative(assignedReturn, reopened.document, RegularWorkingProfile.SRGB)
                    val base = DeliveryPng(initialBytes, profile)
                    base.assertSameSamples(DeliveryPng(assignedDerivativeBytes))
                    assertBase(DeliveryPng(assignedDerivativeBytes))
                    val regularManifest = roundTrip(assignedReturn, 40, 28)
                    for (version in 1..39) assertRejected("Regular old label " + version, variant(regularManifest) {
                        it.put("version", version)
                        it.remove("layeredBaseVersion")
                    })

                    // Isolate assignment in the authenticated parent, not in live/history documents.
                    val neutralPro = requireNotNull(assignedReturn.pro).copy(
                        document = master, entry = master, reset = master, history = ProHistory(),
                        baselines = requireNotNull(assignedReturn.pro).baselines.mapValues { ProWorkBaseline(master, master) })
                    val parentOnly = assignedReturn.copy(pro = neutralPro, link = requireNotNull(assignedReturn.link).copy(
                        proOrigin = neutralWork.link?.proOrigin))
                    val parentManifest = roundTrip(parentOnly, 40, 28)
                    assertRejected("Retained assignment only in derivative parent", variant(parentManifest) {
                        it.put("version", 28)
                        it.remove("layeredBaseVersion")
                    })
                    assertEquals(assignedReturn, activeWork())

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(srgbOutput) { assertArrayEquals(SENTINEL, fixture.read(srgbOutput)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG", substring = true)
                    assignedBytes = fixture.read(srgbOutput)
                    base.assertSameSamples(DeliveryPng(assignedBytes))
                    assertBase(DeliveryPng(assignedBytes))
                    assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                    assertEquals(assignedReturn, activeWork())
                    assertOriginals()

                    // Neutral Bring keeps the finish, history, owner and exact derivative.
                    val noOp = activeWork()
                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    editor.awaitPro { it.ownerId == reopened.ownerId && it.document == reopened.document }
                    assertEquals(noOp.copy(mode = NativeWorkMode.PRO), activeWork())
                    bring(editor, "Photo editing", "Photo ▾")
                    editor.awaitRegular { it.ownerId == returned.ownerId && it.uri == returned.uri && it.document == EditDocument() }
                    assertEquals(noOp, activeWork())

                    changeProfile("Convert to Display P3", convert = true)
                    val edited = editor.awaitRegular {
                        it.ownerId == returned.ownerId && it.document == conversion && it.history.undo.size == 1
                    }
                    assertEquals(listOf(returned.document), edited.history.undo)
                    assertTrue(edited.history.redo.isEmpty())
                    assertEquals(returned.contentRevision + 1, edited.contentRevision)
                    assertEquals(returned, edited.copy(document = returned.document,
                        contentRevision = returned.contentRevision, history = returned.history))
                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val finished = editor.awaitPro { it.document.linkedFinishes.size == 2 }
                    assertGraph(finished.document, 2)
                    assertEquals(reopened.document, finished.document.copy(
                        linkedFinishes = finished.document.linkedFinishes.take(1)))
                    val last = finished.document.linkedFinishes.last()
                    val priorDerivative = requireNotNull(assignedReturn.link?.derivative)
                    assertEquals(conversion, NativeWorkCodec(files).finishRecipe(last))
                    assertEquals(size, last.input)
                    assertEquals(size, last.output)
                    assertEquals(priorDerivative.parent.sha, last.proParentSha)
                    assertEquals(priorDerivative.sha, last.derivativeSha)
                    val expectedHistory = ProHistory(
                        (reopened.history.undo + ProHistoryEntry(reopened.document, reopened.reset,
                            reopened.selectedLayer, reopened.saveTarget)).takeLast(35), emptyList())
                    assertEquals(reopened.copy(document = finished.document,
                        contentRevision = reopened.contentRevision + 1, history = expectedHistory,
                        settledContext = reopened.settledContext?.let {
                            NativeProViewContext.neutral(reopened.saveTarget.workId,
                                reopened.contentRevision + 1, reopened.sourceRevision)
                        }), finished)
                    assertEquals(edited, activeWork().regular)
                    assertEquals(assignedReturn.link, activeWork().link)
                    converted = saveAs(editor, convertedName)
                    assertEquals(listOf(assignment, conversion), finished.document.linkedFinishes.map {
                        NativeWorkCodec(files).finishRecipe(it)
                    })
                    assertNamedUnchanged(assigned)
                    assertNamedUnchanged(converted)
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, masterName))
                    assertArrayEquals(assignedBytes, fixture.read(srgbOutput))
                    assertArrayEquals(SENTINEL, fixture.read(p3Output))
                    assertOriginals()
                }

                fixture.withProviderEditor(compose, lowSource, aliases = setOf(highSource)) { editor ->
                    workspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, convertedName)
                    val reopened = editor.awaitPro {
                        it.ownerId != converted.state.pro?.ownerId &&
                            it.saveTarget.savedRef == converted.named.project && it.document == converted.state.pro?.document
                    }
                    assertNamedCustody(converted, activeWork())
                    assertGraph(reopened.document, 2)
                    assertEquals(assigned.state.pro?.document, reopened.document.copy(
                        linkedFinishes = reopened.document.linkedFinishes.take(1)))
                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != assignedReturn.regular?.uri && it.precision != null && it.document == EditDocument()
                    }
                    val beforeExport = activeWork()
                    assertEquals(reopened, beforeExport.pro)
                    assertEquals(EditDocument(), returned.entry)
                    assertEquals(EditDocument(), returned.reset)
                    assertEquals(EditDocument(), returned.clean)
                    assertEquals(0L, returned.sourceRevision)
                    assertEquals(0L, returned.contentRevision)
                    assertTrue(returned.history.undo.isEmpty())
                    assertTrue(returned.history.redo.isEmpty())
                    assertNull(returned.savedRef)
                    val returnedBytes = assertDerivative(beforeExport, reopened.document, p3)
                    val rendered = DeliveryPng(returnedBytes, profile)
                    val base = DeliveryPng(initialBytes, profile)
                    assertConverted(rendered, base)
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    editor.deliverPngExport(p3Output) { assertArrayEquals(SENTINEL, fixture.read(p3Output)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                    val delivered = DeliveryPng(fixture.read(p3Output), profile)
                    rendered.assertSameSamples(delivered)
                    assertConverted(delivered, base)
                    assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                    assertEquals(beforeExport, activeWork())
                    assertArrayEquals(initialBytes, fixture.read(requireNotNull(neutralWork.regular).uri))
                    assertArrayEquals(assignedDerivativeBytes, fixture.read(requireNotNull(assignedReturn.regular).uri))
                    assertArrayEquals(assignedBytes, fixture.read(srgbOutput))
                    assertNamedUnchanged(assigned)
                    assertNamedUnchanged(converted)
                    assertEquals(standalone, ProStore.loadNamed(fixture.storage, masterName))
                    assertOriginals()
                }
            }
        }
    }

    @Test fun threeLayerPrecisionReopens() = verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3)

    @Test fun mixedProfilePrecisionReopens() = verifyThreeLayerPrecisionReopens(RegularWorkingProfile.SRGB)

    @Test fun layeredPrecisionKeepsEditableHardMask() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, LayerAperture.HARD)

    @Test fun layeredPrecisionKeepsEditableFeatheredMask() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, LayerAperture.FEATHERED)

    @Test fun layeredPrecisionKeepsEditableCompoundMask() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, LayerAperture.COMPOUND)

    @Test fun layeredPrecisionKeepsEditablePaintedMask() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, LayerAperture.PAINTED)

    @Test fun mixedProfilePrecisionKeepsEditablePaintedApertureThroughBring() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.SRGB, LayerAperture.PAINTED)

    @Test fun mixedPaintedPrecisionFinalRegularSaveReopensAndBringsOneChangedFinish() =
        verifyThreeLayerPrecisionReopens(
            RegularWorkingProfile.SRGB, LayerAperture.PAINTED, finalRegularSave = true
        )

    @Test fun isolatedPrecisionGroupKeepsItsOpacityAndPhotosThroughBring() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, isolatedGroup = true)

    @Test fun isolatedPrecisionGroupKeepsItsEditableMaskThroughBring() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, isolatedGroup = true, maskedGroup = true)

    @Test fun nestedPrecisionGroupsRetainMaskOpacityAndEditableChildrenThroughBring() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3,
            isolatedGroup = true, maskedGroup = true, nestedGroup = true)

    @Test fun precisionPhotoClippingKeepsBaseAlphaAndEditableSourcesThroughBring() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, clipped = true)

    @Test fun precisionGroupClippingKeepsMaskedGroupAlphaAndNamedChildren() =
        verifyThreeLayerPrecisionReopens(RegularWorkingProfile.DISPLAY_P3, isolatedGroup = true,
            maskedGroup = true, clippedGroup = true)

    private enum class LayerAperture(val sampled: Boolean) {
        NONE(false), HARD(false), FEATHERED(true), COMPOUND(true), PAINTED(true)
    }

    private fun verifyThreeLayerPrecisionReopens(
        topProfile: RegularWorkingProfile, aperture: LayerAperture = LayerAperture.NONE,
        isolatedGroup: Boolean = false, maskedGroup: Boolean = false, nestedGroup: Boolean = false,
        clipped: Boolean = false, clippedGroup: Boolean = false, finalRegularSave: Boolean = false
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = RegularWorkingProfile.DISPLAY_P3
        val profileBytes = PrecisionWorkingProfiles.bytes(profile.space)
        val size = ProPixelSize(WIDTH, HEIGHT)
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        val seedName = "Typed pair $suffix"
        val finishName = "Typed three $suffix"
        val relocatedName = "Relinked mix $suffix"
        val regularName = "Typed Regular $suffix"
        val lowerOpacity = .75f
        val middleOpacity = .625f
        val topOpacity = .5f
        val groupOpacity = if (isolatedGroup) .5f else 1f
        val nestedOpacity = if (nestedGroup) .75f else 1f
        val exposure = .5f
        val recipe = EditDocument(grade = Grade(exposure = exposure))
        val convertedPaintedTop = topProfile != profile && aperture == LayerAperture.PAINTED
        check(!finalRegularSave || convertedPaintedTop)
        val exerciseMixedRelink = topProfile != profile && aperture == LayerAperture.NONE
        val independentCoverage = if (convertedPaintedTop) {
            // Density 128 restores 127 of 255 at the hard conceal center and subtract hole.
            mapOf((80 to 20) to 127, (128 to 20) to 127, (175 to 20) to 255, (129 to 32) to 255)
        } else emptyMap()

        fun makeTiff(
            input: RegularWorkingProfile = profile, fill: (Int, Int, FloatArray, Int) -> Unit
        ): ByteArray = ByteArrayOutputStream().also { output ->
            val tag = PrecisionWorkingProfiles.bytes(input.space)
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, input.space, tag, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) fill(x, y, row, x * 4)
            }
        }.toByteArray()

        val lowerBytes = makeTiff { x, y, row, at ->
            row[at] = .10f + x * .0004f
            row[at + 1] = .42f - y * .0005f
            row[at + 2] = .13f
            row[at + 3] = when {
                y == 32 && x == 128 -> .4f
                y == 32 && x in 129..130 -> 0f
                else -> .8f
            }
        }
        val middleBytes = fixturePng(28_000, profileBytes, patchRed = 47_000)
        val topBytes = makeTiff(topProfile) { x, y, row, at ->
            row[at] = .41f - x * .0005f
            row[at + 1] = .16f + y * .0003f
            row[at + 2] = .32f + x * .0002f
            row[at + 3] = when {
                y == 32 && x == 128 -> .35f
                y == 32 && x == 129 && !clipped -> 0f
                else -> .68f
            }
        }
        val lower = Tiff(lowerBytes)
        val middle = DeliveryPng(middleBytes, profileBytes)
        val top = Tiff(topBytes)
        val samples = if (maskedGroup) mutableListOf(10 to 0, 80 to 20, 127 to 32)
            else mutableListOf(10 to 0, 128 to 32, 129 to 32, 130 to 32)
        val sampledCoverage = mutableMapOf<Pair<Int, Int>, Int>()
        val feather = .08f

        fun linear(code: Int): Double {
            val value = code / 65_535.0
            return (if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4))
                .toFloat().toDouble()
        }

        fun encoded(linear: Double): Int {
            val value = linear.coerceIn(0.0, 1.0)
            val rgb = if (value <= .0031308) 12.92 * value else 1.055 * Math.pow(value, 1.0 / 2.4) - .055
            return (rgb * 65_535).roundToInt()
        }

        fun topLinear(x: Int, y: Int): DoubleArray {
            val red = linear(top.channel(x, y, 0))
            val green = linear(top.channel(x, y, 1))
            val blue = linear(top.channel(x, y, 2))
            if (topProfile == profile) return doubleArrayOf(red, green, blue)
            // CSS Color 4 D65 sRGB-to-XYZ and XYZ-to-P3 matrices, multiplied independently.
            // https://www.w3.org/TR/css-color-4/#color-conversion-code
            return doubleArrayOf(
                .82246196871436 * red + .17753803128564 * green,
                .03319419885096 * red + .96680580114904 * green,
                .01708263072112 * red + .07239744066396 * green + .91051992861492 * blue
            ).map { it.toFloat().toDouble() }.toDoubleArray()
        }

        fun expected(x: Int, y: Int, coverageDelta: Int = 0, applyGroupPaint: Boolean = true): IntArray {
            val ellipseX = ((x + .5) / WIDTH - .5) / .30
            val ellipseY = ((y + .5) / HEIGHT - .605) / .385
            val coverage = when (aperture) {
                LayerAperture.NONE -> 1.0
                LayerAperture.HARD -> if (ellipseX * ellipseX + ellipseY * ellipseY > 1) 0.0 else 1.0
                LayerAperture.FEATHERED, LayerAperture.COMPOUND, LayerAperture.PAINTED ->
                    ((independentCoverage[x to y] ?: sampledCoverage.getValue(x to y)) + coverageDelta)
                        .coerceIn(0, 255) / 255.0
            }
            val topAlpha = (top.channel(x, y, 3) / 65_535f).toDouble() * topOpacity * coverage
            val middleAlpha = (middle.channel(x, y, 3) / 65_535f).toDouble() * middleOpacity * nestedOpacity
            val groupErased = applyGroupPaint && x == 127 && y == 32
            val groupCoverage = if (maskedGroup && (x < WIDTH / 4 || x >= WIDTH * 3 / 4 || groupErased))
                0.0 else 1.0
            val visibleGroup = groupOpacity * groupCoverage
            val lowerAlpha = (lower.channel(x, y, 3) / 65_535f).toDouble() * lowerOpacity
            val lowerInside = lowerAlpha * (1 - middleAlpha)
            val topWeight = when {
                clippedGroup -> topAlpha * (middleAlpha + lowerInside) * visibleGroup
                clipped -> topAlpha * middleAlpha
                else -> topAlpha
            }
            val middleWeight = middleAlpha * (1 - topAlpha) * visibleGroup
            val lowerWeight = lowerInside * if (clipped) 1.0 else (1 - topAlpha) * visibleGroup
            val alpha = topWeight + middleWeight + lowerWeight
            val upper = topLinear(x, y)
            val rgb = IntArray(3) { channel ->
                if (alpha == 0.0) 0 else {
                    val premultiplied = upper[channel] * topWeight +
                        linear(middle.channel(x, y, channel)) * middleWeight +
                        linear(lower.channel(x, y, channel)) * lowerWeight
                    encoded((premultiplied / alpha).toFloat().toDouble())
                }
            }
            return rgb + (alpha.toFloat().toDouble() * 65_535).roundToInt()
        }

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun chooseWorkspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }

        fun bring(editor: RegularDngEditor, workspace: String, header: String) {
            chooseWorkspace(workspace)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun proOption(label: String) {
            compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
            tap(label)
        }

        fun openPro(editor: RegularDngEditor, name: String) {
            proOption("Open project…")
            editor.waitText(name)
            tap(name)
        }

        fun typedRef(
            bytes: ByteArray, format: RegularPrecisionFormat, input: RegularWorkingProfile = profile
        ) = ProPrecisionBridge.photoRef(
            RegularPrecisionSource.Identity(NativeWorkFiles.digest(bytes), bytes.size.toLong(), WIDTH, HEIGHT),
            input, RegularProfileEdits(convertedTo = profile.takeUnless { it == input }), format
        )

        fun typedLayer(uri: Uri, name: String, bytes: ByteArray, format: RegularPrecisionFormat, opacity: Float): ProLayer =
            ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = name, opacity = opacity, layerId = java.util.UUID.randomUUID().toString(),
                    precisionPng16 = typedRef(bytes, format)),
                size
            )

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val lowerUri = fixture.tiff("typed-three-lower", lowerBytes)
            val middleUri = fixture.png("typed-three-middle", middleBytes)
            val topUri = fixture.tiff("typed-three-top", topBytes)
            val alternate = if (exerciseMixedRelink) fixture.tiff("typed-three-relocated", topBytes) else null
            val secondAlias = if (exerciseMixedRelink) fixture.tiff("typed-three-other", topBytes) else null
            val delivery = fixture.png("typed-three-delivery", SENTINEL)
            val originals = listOf(lowerUri to lowerBytes, middleUri to middleBytes, topUri to topBytes)
            val seedLayers = listOf(
                typedLayer(lowerUri, "Lower TIFF", lowerBytes, RegularPrecisionFormat.TIFF16, lowerOpacity),
                typedLayer(middleUri, "Middle PNG", middleBytes, RegularPrecisionFormat.PNG16, middleOpacity)
            )
            val seedNodes = seedLayers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }
            val groupId = java.util.UUID.randomUUID().toString()
            val groupMask = if (maskedGroup) ProGroupMask(
                java.util.UUID.randomUUID().toString(), groupId, size,
                selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(.25, 0.0, .75, 1.0)))),
                coverage = ProMaskCoverage(listOf(ProMaskStroke(
                    listOf(ProMaskPoint(127.5f / WIDTH, 32.5f / HEIGHT)), .08f, 0)))
            ) else null
            val groupChildren = if (nestedGroup) listOf(seedNodes.first(), ProLayerNode.Group(
                java.util.UUID.randomUUID().toString(), "Inner typed group", listOf(seedNodes.last()), opacity = nestedOpacity
            )) else seedNodes
            val roots = if (isolatedGroup) listOf(ProLayerNode.Group(groupId, "Typed group", groupChildren, mask = groupMask))
                else seedNodes
            val canvas = ProDocument(layers = seedLayers, background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size, layerTree = ProLayerTree(roots))
            val seed = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val native = NativeWorkCodec(NativeWorkFiles(fixture.storage))
            Closeable {
                for (name in listOf(relocatedName, finishName, seedName)) ProStore.deletionTarget(fixture.storage, name)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
                if (finalRegularSave) assertTrue(ProjectStore.delete(fixture.storage, regularName))
            }.use {
                assertTrue(ProStore.save(fixture.storage, seedName, seed, seed))
                val seedProject = requireNotNull(ProStore.loadNamed(fixture.storage, seedName))
                assertNull(seedProject.content.linkedWork)
                fixture.withProviderEditor(compose, lowerUri, aliases = setOfNotNull(middleUri, topUri, alternate, secondAlias)) { editor ->
                    chooseWorkspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    openPro(editor, seedName)
                    assertEquals(seed, editor.awaitPro { it.saveTarget.savedRef == seedProject.project }.document)
                    compose.openProTool("Layers")
                    tap("+ Add layer")
                    tap("Add 16-bit photo")
                    editor.deliverTiffRelink(topUri)
                    val inserted = editor.awaitPro {
                        it.document.layers.size == 3 && it.document.layers.last().uri == topUri.toString()
                    }
                    assertEquals(2, inserted.selectedLayer)
                    assertEquals(seedLayers, inserted.document.layers.take(2))
                    assertEquals(typedRef(topBytes, RegularPrecisionFormat.TIFF16, topProfile),
                        inserted.document.layers.last().precisionPng16)
                    if (topProfile != profile) editor.waitText("Photo added in the project’s Display P3 working profile.")
                    if (aperture != LayerAperture.NONE) {
                        fun gesture(start: Offset, end: Offset? = null) {
                            val canvas = compose.onNodeWithTag("pro-canvas")
                            compose.waitUntil(15_000) {
                                compose.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                                    .fetchSemanticsNodes().isNotEmpty()
                            }
                            val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                            canvas.performTouchInput {
                                val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT) * view.zoom
                                fun point(offset: Offset) = center + Offset(
                                    (offset.x - view.x) * WIDTH * scale, (offset.y - view.y) * HEIGHT * scale)
                                if (end == null) click(point(start))
                                else swipe(point(start), point(end), durationMillis = 350)
                            }
                        }
                        compose.openProTool("Select")
                        if (aperture == LayerAperture.COMPOUND || aperture == LayerAperture.PAINTED) {
                            tap("Combine shapes")
                            gesture(Offset(.20f, .22f), Offset(.80f, .99f))
                            tap("Subtract")
                            gesture(Offset(.42f, .40f), Offset(.58f, .80f))
                            tap("Apply linked mask")
                            val selected = editor.awaitPro { it.document.layers.last().compoundMask != null }.document
                            val linked = requireNotNull(selected.layers.last().compoundMask)
                            assertEquals(seedLayers, selected.layers.take(2))
                            if (aperture == LayerAperture.PAINTED) {
                                fun slider(tag: String, value: Float) {
                                    val control = compose.onNodeWithTag(tag)
                                    if (!control.isDisplayed()) control.performScrollTo()
                                    control.assertIsEnabled()
                                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
                                }
                                fun maskChoice(tag: String) {
                                    val node = compose.onNodeWithTag(tag)
                                    node.onParent().performScrollTo()
                                    node.assertIsEnabled().performTouchInput { click(center) }
                                }
                                compose.openProTool("Mask")
                                tap("Paint mask")
                                editor.awaitPro { it.document.layers.last().paintedMask?.linkedSelection == linked }
                                slider("pro-mask-brush-radius", .075f)
                                maskChoice("pro-mask-adjust-softness")
                                slider("pro-mask-brush-softness", 0f)
                                maskChoice("pro-mask-brush-mode-conceal")
                                gesture(Offset(80.5f / WIDTH, 20.5f / HEIGHT))
                                editor.awaitPro { it.document.layers.last().paintedMask?.coverage?.strokes?.size == 1 }
                                maskChoice("pro-mask-density-open")
                                slider("pro-mask-density", 128f)
                                val painted = editor.awaitPro { it.document.layers.last().paintedMask?.density == 128 }
                                if (convertedPaintedTop) {
                                    val layer = painted.document.layers.last()
                                    val reference = requireNotNull(layer.precisionPng16)
                                    val mask = requireNotNull(layer.paintedMask)
                                    val stroke = mask.coverage.strokes.single()
                                    assertEquals(2, painted.selectedLayer)
                                    assertEquals(seedLayers, painted.document.layers.take(2))
                                    assertEquals(topUri.toString(), layer.uri)
                                    assertEquals(inserted.document.layers.last().layerId, layer.layerId)
                                    assertEquals(inserted.document.layers.last().nativePlacementId, layer.nativePlacementId)
                                    assertEquals(inserted.document.layers.last().precisionPng16, reference)
                                    assertEquals(RegularPrecisionFormat.TIFF16, reference.sourceFormat)
                                    assertEquals(RegularWorkingProfile.SRGB, reference.inputProfile)
                                    assertEquals(profile, reference.profile)
                                    assertEquals(RegularProfileEdits(convertedTo = profile), reference.profileEdits)
                                    assertNull(reference.openingAssignment)
                                    assertEquals(layer.layerId, mask.layerId)
                                    assertEquals(layer.nativePlacementId, mask.placementId)
                                    assertEquals(reference.source, mask.source)
                                    assertEquals(linked, mask.linkedSelection)
                                    assertTrue(mask.enabled)
                                    assertEquals(0, stroke.target)
                                    assertEquals(1f, stroke.hardness, 0f)
                                    assertEquals(100, stroke.opacityPercent)
                                }
                            }
                        } else {
                            tap("Ellipse")
                            gesture(Offset(.20f, .22f), Offset(.80f, .99f))
                            tap("Apply layer mask")
                            val masked = editor.awaitPro { it.document.layers.last().mask != null }.document
                            val initial = requireNotNull(masked.layers.last().mask)
                            assertEquals("Ellipse", initial.kind.label)
                            assertEquals(0f, initial.feather, 0f)
                            assertFalse(initial.inverted)
                            assertEquals(seedLayers, masked.layers.take(2))
                            if (aperture == LayerAperture.FEATHERED) {
                                val slider = compose.onNodeWithContentDescription("Adjust Feather", substring = false)
                                if (!slider.isDisplayed()) slider.performScrollTo()
                                slider.assertIsDisplayed().assertIsEnabled()
                                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(feather)) }
                                editor.awaitPro { it.document.layers.last().mask?.feather == feather }
                            }
                        }
                    }
                    compose.openProTool("Blend")
                    compose.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(topOpacity)) }
                    val edited = editor.awaitPro {
                        it.document.layers.size == 3 && it.document.layers.last().opacity == topOpacity
                    }
                    val stack = if (isolatedGroup) {
                        compose.openProTool("Layers")
                        val group = compose.onNodeWithTag("pro-group-$groupId")
                        if (!group.isDisplayed()) group.performScrollTo()
                        group.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        compose.onNodeWithTag("pro-group-opacity").performScrollTo()
                            .assertIsDisplayed().assertIsEnabled()
                            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(groupOpacity)) }
                        val grouped = editor.awaitPro {
                            (it.document.layerTree?.node(groupId) as? ProLayerNode.Group)?.opacity == groupOpacity
                        }
                        assertEquals(edited.history.undo.size + 1, grouped.history.undo.size)
                        assertEquals(edited.history.undo, grouped.history.undo.dropLast(1))
                        assertEquals(edited.document, grouped.history.undo.last().document)
                        val originalGroup = edited.document.layerTree?.node(groupId) as ProLayerNode.Group
                        assertEquals(originalGroup.copy(opacity = groupOpacity), grouped.document.layerTree?.node(groupId))
                        assertEquals(edited.document.layers, grouped.document.layers)
                        if (clippedGroup) {
                            val topSelector = compose.onNodeWithTag("pro-layer-2")
                            if (!topSelector.isDisplayed()) topSelector.performScrollTo()
                            topSelector.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                            assertEquals(true, topSelector.fetchSemanticsNode().config[SemanticsProperties.Selected])
                            val clipAction = compose.onNodeWithTag("pro-layer-clip")
                            clipAction.onParent().performScrollTo()
                            if (!clipAction.isDisplayed()) clipAction.performScrollTo()
                            clipAction.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                            val clippedId = requireNotNull(grouped.document.layers[2].layerId)
                            val clippedState = editor.awaitPro {
                                (it.document.layerTree?.node(clippedId) as? ProLayerNode.Layer)?.clippingBase == groupId
                            }
                            assertEquals(grouped.history.undo.size + 1, clippedState.history.undo.size)
                            assertEquals(grouped.document, clippedState.history.undo.last().document)
                            assertEquals(grouped.document.layers, clippedState.document.layers)
                            assertEquals(0, expected(10, 0)[3])
                            assertTrue(top.channel(10, 0, 3) > 0)
                            clippedState.document
                        } else grouped.document
                    } else if (clipped) {
                        compose.openProTool("Layers")
                        tap("Clip to layer below")
                        val base = requireNotNull(edited.document.layers[1].layerId)
                        val clippedId = requireNotNull(edited.document.layers[2].layerId)
                        val clippedState = editor.awaitPro {
                            (it.document.layerTree?.node(clippedId) as? ProLayerNode.Layer)?.clippingBase == base
                        }
                        assertEquals(edited.history.undo.size + 1, clippedState.history.undo.size)
                        assertEquals(edited.document, clippedState.history.undo.last().document)
                        assertEquals(edited.document.layers, clippedState.document.layers)
                        assertEquals(0, middle.channel(129, 32, 3))
                        assertTrue(top.channel(129, 32, 3) > 0)
                        clippedState.document
                    } else edited.document
                    val layers = stack.layers
                    assertEquals(layers.map { it.layerId }, stack.layerTree?.paintOrder)
                    assertEquals(3, layers.map { requireNotNull(it.nativePlacementId) }.toSet().size)
                    if (maskedGroup) {
                        assertTrue("The painted witness must remove a visible group contribution",
                            expected(127, 32, applyGroupPaint = false)[3] > expected(127, 32)[3])
                    }
                    if (aperture.sampled) {
                        val maskOnly = ProDocument(layers = listOf(layers.last().copy(opacity = 1f)),
                            canvasSize = size, background = ProBackground.TRANSPARENT)
                        // Reference the ordinary Pro compositor with a solid, fully opaque photo.
                        val visual = ProRaster.renderWithLoader(maskOnly, WIDTH, HEIGHT, preview = false) { _, _, _ ->
                            Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                        }
                        try {
                            if (aperture == LayerAperture.FEATHERED) {
                                val partial = requireNotNull((1 until WIDTH - 1).firstOrNull { x ->
                                    (visual.getPixel(x, HEIGHT / 2) ushr 24) in 1..254 &&
                                        top.channel(x, HEIGHT / 2, 3) > 0
                                })
                                samples += partial to (HEIGHT / 2)
                            } else {
                                samples += listOf(80 to 20, 128 to 20)
                            }
                            samples += independentCoverage.keys.filterNot(samples::contains)
                            for ((x, y) in samples) sampledCoverage[x to y] = visual.getPixel(x, y) ushr 24
                            for ((point, coverage) in independentCoverage) {
                                assertEquals("Authored aperture coverage at $point", coverage, sampledCoverage[point])
                            }
                            if (aperture == LayerAperture.COMPOUND) {
                                assertEquals(255, sampledCoverage[80 to 20])
                                assertEquals(0, sampledCoverage[128 to 20])
                            } else {
                                assertTrue(sampledCoverage.values.any { it in 1..254 })
                            }
                        } finally {
                            visual.recycle()
                        }
                    }

                    bring(editor, "Photo editing", "Photo ▾")
                    val regular = editor.awaitRegular { state ->
                        state.precision != null && originals.none { (uri, _) -> state.uri == uri }
                    }
                    assertEquals(RegularPrecisionFormat.PNG16, regular.precisionFormat)
                    assertEquals(EditDocument(), regular.document)
                    val base = DeliveryPng(fixture.read(regular.uri), profileBytes)
                    for ((x, y) in samples) {
                        val rgba = expected(x, y)
                        if ((x to y) in independentCoverage) {
                            for (channel in 0..2) {
                                val actual = base.channel(x, y, channel)
                                assertTrue("Converted mask sample ($x,$y), channel $channel: expected ${rgba[channel]}, got $actual",
                                    kotlin.math.abs(actual - rgba[channel]) <= 1)
                            }
                            assertEquals("Straight alpha at ($x,$y)", rgba[3], base.channel(x, y, 3))
                        } else if (aperture.sampled) {
                            val lower = expected(x, y, -1)
                            val upper = expected(x, y, 1)
                            for (channel in 0..3) {
                                val first = minOf(lower[channel], upper[channel]) - 1
                                val last = maxOf(lower[channel], upper[channel]) + 1
                                assertTrue("Mask sample ($x,$y), channel $channel",
                                    base.channel(x, y, channel) in first..last)
                            }
                        } else if (topProfile == profile) {
                            base.expect(x, y, rgba[0], rgba[1], rgba[2], rgba[3])
                        } else {
                            for (channel in 0..2) {
                                assertTrue(kotlin.math.abs(base.channel(x, y, channel) - rgba[channel]) <= 1)
                            }
                            assertEquals(rgba[3], base.channel(x, y, 3))
                        }
                    }

                    val exposureControl = hasText("Exposure", substring = false) and hasClickAction()
                    compose.onNodeWithTag("regular-develop-tools").performScrollToNode(exposureControl)
                    compose.onNode(exposureControl and hasAnyAncestor(hasTestTag("regular-develop-tools")))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.setExposure(exposure, "+0.50")
                    editor.awaitRegular { it.ownerId == regular.ownerId && it.document == recipe }
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    val journal = PendingExportJournal(fixture.storage.filesDir)
                    val frozen = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val parent = requireNotNull(PhotoExportRequest.decode(frozen)?.layeredPrecisionParent)
                    assertEquals(stack, native.pro(parent))
                    editor.deliverPngExport(sameProviderFileAlias(context, topUri)) {
                        assertArrayEquals(topBytes, fixture.read(topUri))
                    }
                    editor.waitText("Export destination cannot overwrite an original layer.", substring = true)
                    val refused = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.RETRY, refused.phase)
                    assertEquals(frozen.recipe, refused.recipe)
                    assertArrayEquals(topBytes, fixture.read(topUri))
                    editor.waitText("Retry export")
                    tap("Retry export")
                    editor.deliverPngExport(delivery) { assertArrayEquals(SENTINEL, fixture.read(delivery)) }
                    editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                    val exposed = DeliveryPng(fixture.read(delivery), profileBytes)
                    val gain = Math.pow(2.0, exposure.toDouble())
                    for ((x, y) in samples) {
                        val rgba = expected(x, y)
                        val rgb = IntArray(3) { channel ->
                            val baseSample = if (topProfile == profile && !aperture.sampled)
                                rgba[channel] else base.channel(x, y, channel)
                            encoded(linear(baseSample) * gain)
                        }
                        exposed.expect(x, y, rgb[0], rgb[1], rgb[2], base.channel(x, y, 3))
                    }

                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val finishedState = editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    val finished = finishedState.document
                    assertEquals(stack, finished.copy(linkedFinishes = emptyList()))
                    val finish = finished.linkedFinishes.single()
                    assertEquals(recipe, native.finishRecipe(finish))
                    assertEquals(parent.sha, finish.proParentSha)
                    assertEquals(regular.precision?.sha256, finish.derivativeSha)
                    proOption("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(finishName)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved", substring = true)
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, finishName))
                    val manifest = requireNotNull(saved.content.linkedWork)
                    val format = when {
                        clippedGroup -> 38
                        clipped -> 37
                        nestedGroup -> 36
                        maskedGroup -> 35
                        isolatedGroup -> 34
                        else -> when (aperture) {
                            LayerAperture.NONE -> 29
                            LayerAperture.HARD -> 31
                            LayerAperture.FEATHERED -> 32
                            LayerAperture.COMPOUND, LayerAperture.PAINTED -> 33
                        }
                    }
                    assertEquals(format, native.open(manifest).getInt("version"))
                    val savedWork = native.decode(manifest)
                    assertEquals(finished, savedWork.pro?.document)
                    val link = requireNotNull(savedWork.link)
                    assertTrue(link.isLayeredPrecision)
                    val derivative = requireNotNull(link.derivative)
                    assertEquals(parent, derivative.parent)
                    assertEquals(regular.uri, derivative.uri)
                    assertEquals(finish.derivativeSha, derivative.sha)

                    val olderVersion = when {
                        clippedGroup -> 37
                        clipped -> 36
                        nestedGroup -> 35
                        maskedGroup -> 34
                        isolatedGroup -> 29
                        else -> when (aperture) {
                            LayerAperture.NONE -> 27
                            LayerAperture.HARD -> 29
                            LayerAperture.FEATHERED, LayerAperture.COMPOUND, LayerAperture.PAINTED -> 31
                        }
                    }
                    val older = native.open(manifest).put("version", olderVersion).toString().toByteArray(Charsets.UTF_8)
                    val wrong = NativeManifestRef(NativeWorkFiles.digest(older))
                    val files = NativeWorkFiles(fixture.storage)
                    val wrongFile = files.manifest(wrong.sha)
                    files.put(wrongFile, older, NativeWorkFiles.MAX_INDEX_BYTES)
                    try {
                        assertThrows(IllegalArgumentException::class.java) { native.decode(wrong) }
                    } finally {
                        wrongFile.delete()
                    }


                    openPro(editor, seedName)
                    assertEquals(seed, editor.awaitPro { it.saveTarget.savedRef == seedProject.project }.document)
                    openPro(editor, finishName)
                    val reopenedPro = editor.awaitPro { it.saveTarget.savedRef == saved.project }
                    assertEquals(finished, reopenedPro.document)
                    if (convertedPaintedTop) assertNotEquals(finishedState.ownerId, reopenedPro.ownerId)
                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != regular.uri && it.precision != null && it.document == EditDocument()
                    }
                    assertEquals(RegularPrecisionFormat.PNG16, returned.precisionFormat)
                    exposed.assertSameSamples(DeliveryPng(fixture.read(returned.uri), profileBytes))
                    for ((uri, bytes) in originals) assertArrayEquals(bytes, fixture.read(uri))
                    assertEquals(seedProject, ProStore.loadNamed(fixture.storage, seedName))

                    if (convertedPaintedTop && !finalRegularSave) {
                        bring(editor, "Photo editing Pro", "Photo Pro ▾")
                        val repeated = editor.awaitPro { it.ownerId == reopenedPro.ownerId }
                        assertEquals(finished, repeated.document)
                        assertEquals(saved.project, repeated.saveTarget.savedRef)
                        assertEquals(saved, ProStore.loadNamed(fixture.storage, finishName))
                        for ((uri, bytes) in originals) assertArrayEquals(bytes, fixture.read(uri))
                    }

                    if (finalRegularSave) {
                        assertNull("The new Regular derivative must start without a named save target", returned.savedRef)
                        val developTools = compose.onNodeWithTag("regular-develop-tools")
                        compose.waitUntil(15_000) { developTools.isDisplayed() }
                        developTools.performScrollToNode(exposureControl)
                        compose.onNode(exposureControl and hasAnyAncestor(hasTestTag("regular-develop-tools")))
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        val finalExposure = -.25f
                        val finalRecipe = EditDocument(grade = Grade(exposure = finalExposure))
                        editor.setExposure(finalExposure, "-0.25")
                        val changed = editor.awaitRegular {
                            it.ownerId == returned.ownerId && it.document == finalRecipe
                        }
                        assertEquals(returned.contentRevision + 1, changed.contentRevision)
                        assertEquals(returned.history.undo + returned.document, changed.history.undo)
                        assertTrue(changed.history.redo.isEmpty())
                        assertEquals(returned.uri, changed.uri)
                        assertEquals(returned.precision, changed.precision)

                        editor.saveProject("  Typed  Regular $suffix  ", scrollToCommand = true)
                        val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, regularName)) {
                            "Regular Save did not create the normalized project $regularName"
                        }
                        assertEquals(regularName, named.project.name)
                        assertEquals(changed.uri, named.content.image)
                        assertEquals(finalRecipe, named.content.document)
                        val regularManifest = requireNotNull(named.content.linkedWork)
                        val root = native.open(regularManifest)
                        assertEquals("REGULAR", root.getString("mode"))
                        assertEquals(33, root.getInt("version"))
                        val savedRegularWork = native.decode(regularManifest)
                        val savedRegular = requireNotNull(savedRegularWork.regular)
                        val savedPro = requireNotNull(savedRegularWork.pro)
                        val regularLink = requireNotNull(savedRegularWork.link)
                        val savedDerivative = requireNotNull(regularLink.derivative)
                        assertTrue(regularLink.isLayeredPrecision)
                        assertEquals(profile, regularLink.precisionProfile)
                        assertEquals(changed.ownerId, savedRegular.ownerId)
                        assertEquals(changed.document, savedRegular.document)
                        assertEquals(changed.history, savedRegular.history)
                        assertEquals(changed.precision, savedRegular.precision)
                        assertEquals(changed.uri, savedDerivative.uri)
                        assertEquals(changed.precision?.sha256, savedDerivative.sha)
                        assertEquals(profile, savedDerivative.precisionPng16?.profile)
                        assertEquals("Regular Save must carry the painted parent and its first finish",
                            finished, native.pro(savedDerivative.parent))
                        assertEquals(finished, savedPro.document)
                        assertEquals(reopenedPro.ownerId, savedPro.ownerId)
                        assertEquals(saved.project, savedPro.saveTarget.savedRef)

                        editor.openProject(regularName, restoredPhoto = true)
                        val reopened = editor.awaitRegular {
                            it.ownerId != changed.ownerId && it.savedRef == named.project
                        }
                        assertEquals(finalRecipe, reopened.document)
                        assertEquals(finalRecipe, reopened.clean)
                        assertEquals(changed.history, reopened.history)
                        assertEquals(changed.contentRevision, reopened.contentRevision)
                        assertEquals(changed.sourceId, reopened.sourceId)
                        assertEquals(changed.sourceRevision, reopened.sourceRevision)
                        assertEquals(changed.uri, reopened.uri)
                        assertEquals(changed.precision, reopened.precision)
                        assertEquals(RegularPrecisionFormat.PNG16, reopened.precisionFormat)

                        val finalDelivery = fixture.png("typed-final-regular-delivery", SENTINEL)
                        editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                        editor.deliverPngExport(finalDelivery) {
                            assertArrayEquals(SENTINEL, fixture.read(finalDelivery))
                            val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                            val request = requireNotNull(PhotoExportRequest.decode(pending))
                            assertEquals(PendingExportPhase.PICKING, pending.phase)
                            assertEquals(reopened.ownerId, pending.nativeOwnerId)
                            assertEquals(finalRecipe, request.edits)
                            assertEquals(reopened.precision, request.precision)
                            assertEquals(savedDerivative.parent, request.layeredPrecisionParent)
                        }
                        compose.waitUntil(15_000) {
                            journal.read(ExportWorkspace.PHOTO) == null &&
                                !fixture.read(finalDelivery).contentEquals(SENTINEL)
                        }
                        editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                        val finalPng = DeliveryPng(fixture.read(finalDelivery), profileBytes)
                        val finalGain = Math.pow(2.0, finalExposure.toDouble())
                        var changedSample = false
                        var partialAlpha = false
                        for ((x, y) in samples) {
                            val rgb = IntArray(3) { channel -> encoded(linear(exposed.channel(x, y, channel)) * finalGain) }
                            val alpha = exposed.channel(x, y, 3)
                            finalPng.expect(x, y, rgb[0], rgb[1], rgb[2], alpha)
                            changedSample = changedSample || rgb.indices.any { rgb[it] != exposed.channel(x, y, it) }
                            partialAlpha = partialAlpha || alpha in 1..65_534
                        }
                        assertTrue("The sample set must distinguish the changed finish", changedSample)
                        assertTrue("The sample set must include straight translucent alpha", partialAlpha)

                        bring(editor, "Photo editing Pro", "Photo Pro ▾")
                        val applied = editor.awaitPro { it.ownerId != reopenedPro.ownerId }
                        assertEquals("Exactly one finish should follow the saved painted parent",
                            2, applied.document.linkedFinishes.size)
                        assertEquals(finished,
                            applied.document.copy(linkedFinishes = applied.document.linkedFinishes.dropLast(1)))
                        assertEquals(savedPro.contentRevision + 1, applied.contentRevision)
                        assertEquals(savedPro.history.undo.size + 1, applied.history.undo.size)
                        assertEquals(finished, applied.history.undo.last().document)
                        assertTrue(applied.history.redo.isEmpty())
                        assertEquals(saved.project, applied.saveTarget.savedRef)
                        val appliedFinish = applied.document.linkedFinishes.last()
                        assertEquals(finalRecipe, native.finishRecipe(appliedFinish))
                        assertEquals(savedDerivative.parent.sha, appliedFinish.proParentSha)
                        assertEquals(savedDerivative.sha, appliedFinish.derivativeSha)

                        bring(editor, "Photo editing", "Photo ▾")
                        val rebased = editor.awaitRegular {
                            it.ownerId != reopened.ownerId && it.uri != reopened.uri &&
                                it.precision != null && it.document == EditDocument()
                        }
                        assertEquals(RegularPrecisionFormat.PNG16, rebased.precisionFormat)
                        finalPng.assertSameSamples(DeliveryPng(fixture.read(rebased.uri), profileBytes))
                        bring(editor, "Photo editing Pro", "Photo Pro ▾")
                        val repeated = editor.awaitPro { it.ownerId == applied.ownerId }
                        assertEquals("Unchanged Bring must not append a finish", applied.document, repeated.document)
                        assertEquals(applied.contentRevision, repeated.contentRevision)
                        assertEquals(applied.history, repeated.history)
                        assertEquals(applied.saveTarget, repeated.saveTarget)
                        assertEquals(named, ProjectStore.loadNamed(fixture.storage, regularName))
                        assertEquals(saved, ProStore.loadNamed(fixture.storage, finishName))
                        assertEquals(seedProject, ProStore.loadNamed(fixture.storage, seedName))
                        exposed.assertSameSamples(DeliveryPng(fixture.read(reopened.uri), profileBytes))
                        for ((uri, bytes) in originals) assertArrayEquals(bytes, fixture.read(uri))
                    }

                    if (alternate != null && secondAlias != null) {
                        fun selectPhoto(index: Int) {
                            compose.openProTool("Layers")
                            compose.onNodeWithTag("pro-layer-$index").performScrollTo().assertIsEnabled()
                                .performTouchInput { click(center) }
                        }
                        fun liveWork() = runBlocking {
                            val catalog = fixture.store.recover()
                            check(catalog is NativeWorkResult.Ok)
                            val loaded = fixture.store.load(requireNotNull(catalog.value.active).ref)
                            check(loaded is NativeWorkResult.Ok)
                            loaded.value.state
                        }
                        bring(editor, "Photo editing Pro", "Photo Pro ▾")
                        selectPhoto(2)
                        tap("Duplicate")
                        val four = editor.awaitPro { it.document.layers.size == 4 }.document
                        assertTrue(four.layers.takeLast(2).all { it.uri == topUri.toString() })
                        assertEquals(2, four.layers.takeLast(2).map { it.nativePlacementId }.distinct().size)
                        bring(editor, "Photo editing", "Photo ▾")
                        val fourOutput = editor.awaitRegular {
                            it.uri != returned.uri && it.precision != null && it.document == EditDocument()
                        }
                        val fourBytes = fixture.read(fourOutput.uri)
                        bring(editor, "Photo editing Pro", "Photo Pro ▾")
                        assertEquals(four, editor.awaitPro { it.document.layers.size == 4 }.document)
                        val retained = requireNotNull(liveWork().link?.derivative)

                        fixture.removeOwned(topUri)
                        assertTrue(runCatching { fixture.read(topUri) }.isFailure)
                        selectPhoto(2)
                        tap("Relink original…")
                        editor.deliverTiffRelink(lowerUri)
                        editor.waitText("Could not verify and relink the original. Current work kept.")
                        assertEquals(four, editor.awaitPro { it.document.layers[2].uri == topUri.toString() }.document)
                        tap("Relink original…")
                        editor.deliverTiffRelink(alternate)
                        val first = four.copy(layers = four.layers.mapIndexed { index, layer ->
                            if (index == 2) layer.copy(uri = alternate.toString()) else layer
                        })
                        assertEquals(first, editor.awaitPro { it.document.layers[2].uri == alternate.toString() }.document)
                        val reboundOne = requireNotNull(liveWork().link?.derivative)
                        assertEquals(retained, reboundOne.copy(parent = retained.parent))
                        assertEquals(first, native.pro(reboundOne.parent))
                        assertTrue(runCatching { fixture.read(topUri) }.isFailure)

                        selectPhoto(3)
                        tap("Relink original…")
                        editor.deliverTiffRelink(secondAlias)
                        val both = first.copy(layers = first.layers.mapIndexed { index, layer ->
                            if (index == 3) layer.copy(uri = secondAlias.toString()) else layer
                        })
                        assertEquals(both, editor.awaitPro { it.document.layers[3].uri == secondAlias.toString() }.document)
                        val reboundBoth = requireNotNull(liveWork().link?.derivative)
                        assertEquals(retained, reboundBoth.copy(parent = retained.parent))
                        assertEquals(both, native.pro(reboundBoth.parent))
                        assertArrayEquals(fourBytes, fixture.read(reboundBoth.uri))
                        assertArrayEquals(topBytes, fixture.read(alternate))
                        assertArrayEquals(topBytes, fixture.read(secondAlias))

                        proOption("Save project as…")
                        editor.waitText("Save Pro project")
                        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(relocatedName)
                        compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                            .assertIsEnabled().performTouchInput { click(center) }
                        editor.waitText("Editable Pro project saved", substring = true)
                        val relocatedProject = requireNotNull(ProStore.loadNamed(fixture.storage, relocatedName))
                        assertEquals(saved, ProStore.loadNamed(fixture.storage, finishName))
                        openPro(editor, relocatedName)
                        assertEquals(both, editor.awaitPro { it.saveTarget.savedRef == relocatedProject.project }.document)
                        bring(editor, "Photo editing", "Photo ▾")
                        val reopened = editor.awaitRegular {
                            it.precision?.sha256 == fourOutput.precision?.sha256 && it.document == EditDocument()
                        }
                        assertArrayEquals(fourBytes, fixture.read(reopened.uri))
                        assertArrayEquals(lowerBytes, fixture.read(lowerUri))
                        assertArrayEquals(middleBytes, fixture.read(middleUri))
                    }
                }
            }
        }
    }

    @Test fun openingAssignedUntaggedTiffBringsConvertedWorkingProfileAcrossBothWorkspaces() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val openingProfile = RegularWorkingProfile.DISPLAY_P3
        val workingProfile = RegularWorkingProfile.SRGB
        val p3 = PrecisionWorkingProfiles.bytes(openingProfile.space)
        val project = "Assigned TIFF ${java.util.UUID.randomUUID().toString().take(8)}"
        val conversion = RegularProfileEdits(convertedTo = workingProfile)
        val convertedDocument = EditDocument(precisionProfile = conversion)
        // These linear values encode to the literal RGB16 source codes below.
        val tagged = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, openingProfile.space, p3, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val offset = x * 4
                    row[offset] = .34931076f
                    row[offset + 1] = .27876243f
                    row[offset + 2] = .17701484f
                    row[offset + 3] = when {
                        x == 128 && y == 32 -> .5f
                        x == 129 && y == 32 -> 0f
                        else -> 1f
                    }
                }
            }
        }.toByteArray()
        val original = tagged.copyOf().also { untagged ->
            val ifd = ByteBuffer.wrap(untagged).order(ByteOrder.LITTLE_ENDIAN)
            val start = ifd.getInt(4)
            val fields = ifd.getShort(start).toInt() and 0xffff
            val last = start + 2 + (fields - 1) * 12
            // Remove the last IFD entry without moving any strip or sample offset.
            assertEquals(34_675, ifd.getShort(last).toInt() and 0xffff)
            assertEquals(0, ifd.getInt(last + 12))
            ifd.putShort(start, (fields - 1).toShort())
            ifd.putInt(last, 0)
        }
        val identity = RegularPrecisionSource.Identity(
            NativeWorkFiles.digest(original), original.size.toLong(), WIDTH, HEIGHT, openingProfile
        )
        val sourceSamples = Tiff(tagged)
        val probes = listOf((10 to 0) to 65_535, (128 to 32) to 32_768, (129 to 32) to 0)
        val assignedRgb = intArrayOf(41_002, 37_000, 30_000)
        // Independent CSS Color 4 linear Display P3 -> XYZ D65 -> sRGB reference.
        val convertedRgb = intArrayOf(41_835, 36_819, 29_082)
        assertFalse(assignedRgb.contentEquals(convertedRgb))
        for ((point, alpha) in probes) {
            val (x, y) = point
            assertArrayEquals(assignedRgb + alpha, IntArray(4) { sourceSamples.channel(x, y, it) })
        }

        fun expectConverted(png: DeliveryPng) {
            for ((point, alpha) in probes) {
                val (x, y) = point
                for (channel in convertedRgb.indices) {
                    assertEquals("Converted RGB16 ($x,$y) channel $channel", convertedRgb[channel].toDouble(),
                        png.channel(x, y, channel).toDouble(), 1.0)
                }
                assertEquals("Straight alpha at ($x,$y)", alpha, png.channel(x, y, 3))
            }
        }

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun bring(editor: RegularDngEditor, workspace: String, header: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(workspace)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.tiff("opening-assigned-tiff", original)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            fun export(editor: RegularDngEditor, state: NativeRegularState, displayP3: Boolean): DeliveryPng {
                val destination = fixture.png(if (displayP3) "assigned-tiff-p3" else "converted-tiff-srgb", SENTINEL)
                val command = if (displayP3) "Export Display P3 16-bit PNG…" else "Export image…"
                editor.openMountedPhotoOption(command)
                editor.deliverPngExport(destination) {
                    assertArrayEquals(SENTINEL, fixture.read(destination))
                    val pending = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(PendingExportPhase.PICKING, pending.phase)
                    assertEquals(state.ownerId, pending.nativeOwnerId)
                    assertEquals(identity, request.precision)
                    assertEquals(state.document, request.edits)
                    assertEquals(displayP3, request.displayP3Png)
                }
                val notice = "Saved 256 × 35 · 16-bit PNG" + if (displayP3) " · Display P3" else ""
                compose.waitUntil(15_000) {
                    journal.read(ExportWorkspace.PHOTO) == null && !fixture.read(destination).contentEquals(SENTINEL)
                }
                editor.waitText(notice, substring = true)
                return DeliveryPng(fixture.read(destination), p3.takeIf { displayP3 })
            }

            Closeable {
                ProStore.deletionTarget(fixture.storage, project)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
            }.use {
                fixture.withProviderEditor(compose, source) { editor ->
                    editor.openTiff(source)
                    editor.waitText("This 16-bit TIFF has no color profile. Choose the profile that describes its original colors.")
                    compose.onNode(hasText(openingProfile.label, substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    val opened = editor.awaitRegular { it.uri == source && it.precision == identity }
                    assertEquals(RegularPrecisionFormat.TIFF16, opened.precisionFormat)
                    assertEquals(EditDocument(), opened.document)
                    val assigned = export(editor, opened, displayP3 = true)
                    for ((point, alpha) in probes) {
                        val (x, y) = point
                        assigned.expect(x, y, assignedRgb[0], assignedRgb[1], assignedRgb[2], alpha)
                    }

                    val develop = compose.onNodeWithTag("regular-develop-tools")
                    compose.waitUntil(15_000) { develop.isDisplayed() }
                    develop.performScrollToNode(hasText("Color profile", substring = false))
                    tap("Color profile")
                    tap("Convert working")
                    compose.onNodeWithTag("regular-working-profile-targets")
                        .performScrollToNode(hasText("Convert to sRGB", substring = false))
                    tap("Convert to sRGB")
                    val converted = editor.awaitRegular {
                        it.ownerId == opened.ownerId && it.document == convertedDocument
                    }
                    assertEquals(opened.uri, converted.uri)
                    assertEquals(identity, converted.precision)
                    assertEquals(opened.contentRevision + 1, converted.contentRevision)
                    assertEquals(opened.history.undo + opened.document, converted.history.undo)
                    val expected = export(editor, converted, displayP3 = false)
                    expectConverted(expected)

                    bring(editor, "Photo editing Pro", "Photo Pro ▾")
                    val firstPro = editor.awaitPro { it.document.layers.singleOrNull()?.uri == source.toString() }
                    val layer = firstPro.document.layers.single()
                    val typed = requireNotNull(layer.precisionPng16)
                    assertEquals(RegularPrecisionFormat.TIFF16, typed.sourceFormat)
                    assertEquals(identity.sha256, typed.source.sha256)
                    assertEquals(identity.byteLength, typed.source.bytes)
                    assertEquals(ProPixelSize(WIDTH, HEIGHT), typed.source.size)
                    assertEquals(openingProfile, typed.openingAssignment)
                    assertEquals(openingProfile, typed.inputProfile)
                    assertEquals(workingProfile, typed.profile)
                    assertEquals(conversion, typed.profileEdits)
                    assertEquals(EditDocument(), layer.edits)

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    editor.waitText("Save Pro project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved")
                    val named = requireNotNull(ProStore.loadNamed(fixture.storage, project))
                    val native = NativeWorkCodec(NativeWorkFiles(fixture.storage))
                    val manifest = requireNotNull(named.content.linkedWork)
                    val root = native.open(manifest)
                    assertEquals(25, root.getInt("version"))
                    val retained = root.getJSONObject("regular").getJSONObject("precisionSource")
                    assertEquals("TIFF16", retained.getString("format"))
                    assertEquals(openingProfile.token, retained.getString("assignedSourceProfile"))
                    val saved = native.decode(manifest)
                    assertEquals(identity, saved.regular?.precision)
                    assertEquals(convertedDocument, saved.regular?.document)
                    assertEquals(firstPro.document, saved.pro?.document)
                    val wire = JSONObject(ProStore.encode(named.content.document))
                    assertEquals(117, wire.getInt("version"))
                    val sourceWire = wire.getJSONArray("layers").getJSONObject(0).getJSONObject("verifiedTiff16Source")
                    assertEquals(identity.sha256, sourceWire.getString("sha256"))
                    assertEquals(openingProfile.token, sourceWire.getString("openingAssignment"))
                    assertEquals(conversion.wire(), sourceWire.getString("profileEdits"))

                    val beforeOpen = editor.awaitPro { it.saveTarget.savedRef == named.project }
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(project)
                    tap(project)
                    val reopened = editor.awaitPro {
                        it.ownerId != beforeOpen.ownerId && it.saveTarget.savedRef == named.project
                    }
                    assertEquals(firstPro.document, reopened.document)
                    assertEquals(layer, reopened.document.layers.single())
                    bring(editor, "Photo editing", "Photo ▾")
                    val returned = editor.awaitRegular {
                        it.uri != source && it.precision != null && it.document == EditDocument()
                    }
                    assertEquals(RegularPrecisionFormat.PNG16, returned.precisionFormat)
                    assertNull(returned.precision?.assignedSourceProfile)
                    val rendered = DeliveryPng(fixture.read(returned.uri))
                    expectConverted(rendered)
                    expected.assertSameSamples(rendered)
                    assertEquals(named, ProStore.loadNamed(fixture.storage, project))
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        }
    }

    @Test fun tiff16BringKeepsTypedOriginalAndEditableProfileThroughNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val space = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val profile = PrecisionWorkingProfiles.bytes(space)
        val project = "TIFF Bring ${java.util.UUID.randomUUID().toString().take(8)}"
        val sourceProfileEdits = RegularProfileEdits(
            assignedSource = RegularWorkingProfile.SRGB, convertedTo = RegularWorkingProfile.DISPLAY_P3
        )
        val original = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, space, profile, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val start = x * 4
                    row[start] = .31f + x * .0001f
                    row[start + 1] = .23f
                    row[start + 2] = .17f
                    row[start + 3] = when {
                        y == 32 && x == 128 -> .5f
                        y == 32 && x == 129 -> 0f
                        else -> 1f
                    }
                }
            }
        }.toByteArray()

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            val workspace = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { workspace.isDisplayed() }
            workspace.assertIsEnabled().performTouchInput { click(center) }
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.tiff("typed-tiff-bring-source", original)
            val alias = fixture.tiff("typed-tiff-relink-alias", original)
            val changed = fixture.tiff("typed-tiff-relink-changed", original.copyOf().apply {
                this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
            })
            fun export(editor: RegularDngEditor, role: String): ByteArray {
                val destination = fixture.png(role, SENTINEL)
                editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                editor.deliverPngExport(destination) { assertArrayEquals(SENTINEL, fixture.read(destination)) }
                editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                return fixture.read(destination)
            }

            Closeable {
                ProStore.deletionTarget(fixture.storage, project)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
            }.use {
                fixture.withProviderEditor(compose, source, aliases = setOf(alias)) { editor ->
                    editor.openTiff(source)
                    val tiff = editor.awaitRegular { it.uri == source && it.precisionFormat == RegularPrecisionFormat.TIFF16 }
                    val deck = compose.onNodeWithTag("regular-develop-tools")
                    compose.waitUntil(15_000) { deck.isDisplayed() }
                    deck.performScrollToNode(hasText("Color profile", substring = false))
                    tap("Color profile")
                    fun selectProfile(label: String) {
                        compose.onNodeWithTag("regular-working-profile-targets").performScrollToNode(hasText(label))
                        tap(label)
                    }
                    selectProfile("Assign sRGB")
                    tap("Convert working")
                    selectProfile("Convert to Display P3")
                    val profiled = editor.awaitRegular {
                        it.ownerId == tiff.ownerId && it.document.precisionProfile == sourceProfileEdits
                    }
                    val neutral = export(editor, "typed-tiff-profile-only")
                    deck.performScrollToNode(hasText("Exposure", substring = false))
                    tap("Exposure")
                    editor.setExposure(.25f, "+0.25")
                    tap("Saturation")
                    compose.onNodeWithContentDescription("Adjust Saturation")
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.30f)) }
                    val edited = editor.awaitRegular {
                        it.ownerId == profiled.ownerId && it.document.grade.exposure == .25f &&
                            it.document.precisionSaturation == RegularPrecisionSaturationEdits(.30f)
                    }
                    val expected = export(editor, "typed-tiff-developed")
                    val expectedSamples = DeliveryPng(expected, profile)
                    assertEquals(32_768, expectedSamples.channel(128, 32, 3))
                    assertEquals(0, expectedSamples.channel(129, 32, 3))
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    val beforeRelink = editor.awaitPro { it.document.layers.singleOrNull()?.precisionPng16?.isTiffSource == true }
                    val regularBeforeRelink = editor.awaitRegular { it.ownerId == edited.ownerId && it.uri == source }
                    val originalLayer = beforeRelink.document.layers.single()
                    val typed = requireNotNull(originalLayer.precisionPng16)
                    compose.openProTool("Layers")
                    tap("Relink original…")
                    editor.deliverTiffRelink(changed)
                    editor.waitText("Could not verify and relink the original. Current work kept.")
                    assertEquals(beforeRelink, editor.awaitPro { it.ownerId == beforeRelink.ownerId })
                    assertEquals(regularBeforeRelink, editor.awaitRegular { it.ownerId == edited.ownerId })

                    tap("Relink original…")
                    editor.deliverTiffRelink(alias)
                    val beforeSave = editor.awaitPro { it.document.layers.singleOrNull()?.uri == alias.toString() }
                    val layer = beforeSave.document.layers.single()
                    val companion = editor.awaitRegular { it.uri == alias }
                    assertEquals(edited.ownerId, companion.ownerId)
                    assertEquals(edited.document, companion.document)
                    assertEquals(edited.precision, companion.precision)
                    assertEquals(regularBeforeRelink.sourceRevision + 1, companion.sourceRevision)
                    assertEquals(beforeRelink.ownerId, beforeSave.ownerId)
                    assertEquals(beforeRelink.sourceRevision + 1, beforeSave.sourceRevision)
                    assertEquals(originalLayer.copy(uri = alias.toString()), layer)
                    assertEquals(alias.toString(), beforeSave.entry?.layers?.single()?.uri)
                    assertEquals(alias.toString(), beforeSave.reset?.layers?.single()?.uri)
                    assertEquals(sourceProfileEdits, typed.profileEdits)
                    val identity = requireNotNull(edited.precision)
                    assertEquals(identity.sha256, typed.source.sha256)
                    assertEquals(identity.byteLength, typed.source.bytes)
                    assertEquals(ProPixelSize(identity.width, identity.height), typed.source.size)
                    assertEquals(identity.assignedSourceProfile, typed.openingAssignment)
                    assertEquals(edited.document.copy(precisionProfile = RegularProfileEdits()), layer.edits)

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved")
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, project))
                    val native = NativeWorkCodec(NativeWorkFiles(fixture.storage))
                    val manifest = native.open(requireNotNull(saved.content.linkedWork))
                    assertEquals(25, manifest.getInt("version"))
                    assertEquals("TIFF16", manifest.getJSONObject("regular").getJSONObject("precisionSource").getString("format"))
                    val wire = JSONObject(ProStore.encode(saved.content.document))
                    assertEquals(117, wire.getInt("version"))
                    assertTrue(wire.getJSONArray("layers").getJSONObject(0).has("verifiedTiff16Source"))
                    assertNull(ProStore.decode(JSONObject(wire.toString()).put("version", 116).toString()))

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(project)
                    tap(project)
                    val reopened = editor.awaitPro { it.ownerId != beforeSave.ownerId && it.saveTarget.savedRef == saved.project }
                    assertEquals(layer, reopened.document.layers.single())
                    ProPrecisionBridge.verifyReselectedSource(fixture.storage.contentResolver, layer, alias) {}
                    assertEquals("This 16-bit layer belongs to its original photo. Add a new layer for a different photo.",
                        runCatching {
                            ProPrecisionBridge.verifyReselectedSource(fixture.storage.contentResolver, layer, changed) {}
                        }.exceptionOrNull()?.message)
                    assertTrue(runCatching {
                        ProPrecisionBridge.verifyReselectedSource(fixture.storage.contentResolver,
                            layer.copy(uri = changed.toString()), changed) {}
                    }.isFailure)
                    bring("Photo editing", "Photo ▾", editor)
                    val delivered = editor.awaitRegular { it.uri != alias && it.precision != null }
                    assertEquals(RegularPrecisionFormat.PNG16, delivered.precisionFormat)
                    assertArrayEquals(expected, fixture.read(delivered.uri))
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    compose.openProTool("Mask")
                    val create = compose.onNodeWithTag("pro-mask-create")
                    if (!create.isDisplayed()) create.performScrollTo()
                    create.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    editor.awaitPro { it.document.layers.single().paintedMask?.source == typed.source }

                    fun maskChoice(tag: String) {
                        val choice = compose.onNodeWithTag(tag)
                        choice.onParent().performScrollTo()
                        choice.performScrollTo().assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    }
                    fun maskValue(tag: String, value: Float) {
                        compose.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
                            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
                    }
                    maskValue("pro-mask-brush-radius", .075f)
                    maskChoice("pro-mask-adjust-softness")
                    maskValue("pro-mask-brush-softness", 0f)
                    maskChoice("pro-mask-brush-mode-conceal")
                    val canvas = compose.onNodeWithTag("pro-canvas").assertIsDisplayed()
                    val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                    canvas.performTouchInput {
                        val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT) * view.zoom
                        click(center + Offset((.5f - view.x) * WIDTH * scale, (.5f - view.y) * HEIGHT * scale))
                    }
                    val painted = editor.awaitPro {
                        it.document.layers.single().paintedMask?.coverage?.strokes?.singleOrNull()?.target == 0
                    }
                    assertEquals(typed.source, painted.document.layers.single().paintedMask?.source)
                    bring("Photo editing", "Photo ▾", editor)
                    val masked = editor.awaitRegular { it.uri != delivered.uri && it.precision != null }
                    val maskedSamples = DeliveryPng(fixture.read(masked.uri), profile)
                    assertEquals(65_535, expectedSamples.channel(128, 17, 3))
                    assertEquals(0, maskedSamples.channel(128, 17, 3))
                    assertEquals(expectedSamples.channel(128, 17, 0), maskedSamples.channel(128, 17, 0))
                    assertEquals(expectedSamples.channel(12, 17, 3), maskedSamples.channel(12, 17, 3))

                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    val derivativeParent = editor.awaitPro { it.document.layers.single().uri == alias.toString() }
                    compose.openProTool("Mask")
                    val maskTarget = compose.onNodeWithTag("pro-mask-target-mask")
                    if (!maskTarget.isDisplayed()) maskTarget.performScrollTo()
                    maskTarget.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    maskChoice("pro-mask-brush-mode-conceal")
                    maskValue("pro-mask-brush-radius", .075f)
                    val currentCanvas = compose.onNodeWithTag("pro-canvas").assertIsDisplayed()
                    val currentView = currentCanvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                    currentCanvas.performTouchInput {
                        val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / HEIGHT) * currentView.zoom
                        click(center + Offset((.65f - currentView.x) * WIDTH * scale,
                            (.5f - currentView.y) * HEIGHT * scale))
                    }
                    val beforeRebind = editor.awaitPro {
                        it.document.layers.single().paintedMask?.coverage?.strokes?.size == 2
                    }
                    assertNotEquals(derivativeParent.document, beforeRebind.document)
                    val maskBytes = fixture.read(masked.uri)
                    compose.openProTool("Layers")
                    tap("Relink original…")
                    editor.deliverTiffRelink(source)
                    val rebound = editor.awaitPro { it.document.layers.single().uri == source.toString() }
                    assertEquals(beforeRebind.ownerId, rebound.ownerId)
                    assertEquals(beforeRebind.sourceRevision + 1, rebound.sourceRevision)
                    assertEquals(beforeRebind.document.layers.single().copy(uri = source.toString()),
                        rebound.document.layers.single())
                    assertEquals(source.toString(), rebound.reset?.layers?.single()?.uri)
                    val retainedRegular = editor.awaitRegular { it.ownerId == masked.ownerId }
                    assertEquals(masked, retainedRegular)
                    assertArrayEquals(maskBytes, fixture.read(retainedRegular.uri))

                    compose.onNode(hasContentDescription("Undo", substring = false) and isEnabled())
                        .assertIsDisplayed().performTouchInput { click(center) }
                    val restoredParent = editor.awaitPro {
                        it.document.layers.single().paintedMask?.coverage?.strokes?.size == 1
                    }
                    assertEquals(derivativeParent.document.layers.single().copy(uri = source.toString()),
                        restoredParent.document.layers.single())
                    bring("Photo editing", "Photo ▾", editor)
                    val returnedToOwner = editor.awaitRegular { it.ownerId == masked.ownerId }
                    assertEquals(masked, returnedToOwner)
                    val exposureSlider = compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    val exposureTool = compose.onNode(hasText("Exposure", substring = false) and hasClickAction() and
                        hasAnyAncestor(hasTestTag("regular-develop-tools")))
                    compose.waitUntil(15_000) { exposureSlider.isDisplayed() || exposureTool.isDisplayed() }
                    if (!exposureSlider.isDisplayed()) {
                        exposureTool.performScrollTo().assertIsEnabled().performTouchInput { click(center) }
                    }
                    editor.setExposure(.25f, "+0.25")
                    val gradeFinish = export(editor, "typed-tiff-after-derivative-relink")
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    bring("Photo editing", "Photo ▾", editor)
                    val graded = editor.awaitRegular { it.uri != masked.uri && it.precision != null }
                    assertArrayEquals(gradeFinish, fixture.read(graded.uri))
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Reset all edits")
                    val reset = editor.awaitPro { it.document.layers.single().edits == EditDocument() && it.document.layers.single().paintedMask == null }
                    assertEquals(typed, reset.document.layers.single().precisionPng16)
                    bring("Photo editing", "Photo ▾", editor)
                    val returned = editor.awaitRegular { it.uri != delivered.uri && it.uri != alias && it.precision != null }
                    assertArrayEquals(neutral, fixture.read(returned.uri))
                    assertArrayEquals(original, fixture.read(source))
                    assertArrayEquals(original, fixture.read(alias))
                }
            }
        }
    }

    @Test fun linkedPng16ConvertsAndAssignsProfilesAcrossNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val p3 = PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space)
        val original = fixturePng(23_000, p3, coloredPatch = true)
        val project = "Profile Bring ${java.util.UUID.randomUUID().toString().take(8)}"
        val convert = RegularProfileEdits(convertedTo = RegularWorkingProfile.SRGB)
        val assign = RegularProfileEdits(assignedSource = RegularWorkingProfile.DISPLAY_P3)

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                .assertIsEnabled().performTouchInput { click(center) }
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun changeProfile(label: String, convertWorking: Boolean) {
            val deck = compose.onNodeWithTag("regular-develop-tools")
            compose.waitUntil(15_000) { deck.isDisplayed() }
            deck.performScrollToNode(hasText("Color profile", substring = false))
            tap("Color profile")
            if (convertWorking) tap("Convert working")
            compose.onNodeWithTag("regular-working-profile-targets")
                .performScrollToNode(hasText(label, substring = false))
            tap(label)
        }

        fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("profile-finish-source", original)
            fun export(editor: RegularDngEditor, role: String, displayP3: Boolean): ByteArray {
                val output = fixture.png(role, SENTINEL)
                if (displayP3) {
                    editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                    editor.deliverPngExport(output) { assertArrayEquals(SENTINEL, fixture.read(output)) }
                } else editor.sendExport(output) { assertArrayEquals(SENTINEL, fixture.read(output)) }
                val notice = "Saved 256 × 35 · 16-bit PNG" + if (displayP3) " · Display P3" else ""
                editor.waitText(notice, substring = true)
                return fixture.read(output)
            }

            Closeable {
                ProStore.deletionTarget(fixture.storage, project)?.let {
                    assertTrue(ProStore.deleteNamed(fixture.storage, it))
                }
            }.use {
                fixture.withProviderEditor(compose, source) { editor ->
                    editor.openPrecisionPng(source)
                    editor.awaitRegular { it.uri == source && it.precision != null }
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    bring("Photo editing", "Photo ▾", editor)
                    val initial = editor.awaitRegular { it.uri != source && it.precision != null }
                    val initialSamples = DeliveryPng(fixture.read(initial.uri), p3)
                    changeProfile("Convert to sRGB", convertWorking = true)
                    editor.awaitRegular { it.ownerId == initial.ownerId && it.document.precisionProfile == convert }
                    val converted = export(editor, "linked-profile-converted", displayP3 = false)
                    val convertedSamples = DeliveryPng(converted)
                    assertNotEquals(initialSamples.channel(128, 32, 0), convertedSamples.channel(128, 32, 0))
                    assertEquals(32_768, convertedSamples.channel(128, 32, 3))
                    assertEquals(0, convertedSamples.channel(129, 32, 3))
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    bring("Photo editing", "Photo ▾", editor)
                    val srgb = editor.awaitRegular { it.uri != initial.uri && it.precision != null }
                    assertArrayEquals(converted, fixture.read(srgb.uri))

                    changeProfile("Assign Display P3", convertWorking = false)
                    editor.awaitRegular { it.ownerId == srgb.ownerId && it.document.precisionProfile == assign }
                    val assigned = export(editor, "linked-profile-assigned", displayP3 = true)
                    convertedSamples.assertSameSamples(DeliveryPng(assigned, p3))
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    val edited = editor.awaitPro { it.document.linkedFinishes.size == 2 }
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved")
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, project))
                    val codec = NativeWorkCodec(NativeWorkFiles(fixture.storage))
                    val manifest = codec.open(requireNotNull(saved.content.linkedWork))
                    assertEquals(24, manifest.getInt("version"))
                    val profileLink = manifest.getJSONObject("link")
                    assertEquals("displayP3", profileLink.getString("sourceProfile"))
                    assertTrue(profileLink.getJSONObject("derivative").has("verifiedSrgbPng16"))
                    assertEquals(listOf(convert, assign), saved.content.document.linkedFinishes.map {
                        codec.finishRecipe(it).precisionProfile
                    })
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(project)
                    tap(project)
                    val reopened = editor.awaitPro { it.ownerId != edited.ownerId && it.saveTarget.savedRef == saved.project }
                    val expected = RegularPrecisionSource.openManaged(assigned.inputStream(), null) {}
                        .displayProxy(WIDTH, 0f)
                    val bitmap = Bitmap.createBitmap(expected.straightArgb, expected.width, expected.height, Bitmap.Config.ARGB_8888)
                    val actual = ProRaster.renderOutput(fixture.storage, reopened.document,
                        ProPixelSize(WIDTH, HEIGHT), preview = true)
                    try {
                        assertArrayEquals(pixels(bitmap), pixels(actual))
                    } finally {
                        bitmap.recycle()
                        actual.recycle()
                    }
                    bring("Photo editing", "Photo ▾", editor)
                    val returned = editor.awaitRegular { it.uri != srgb.uri && it.precision != null }
                    assertArrayEquals(assigned, fixture.read(returned.uri))
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        }
    }

    @Test fun firstBringKeepsDevelopedOpaquePng16AndLinkedExposure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space)
        val original = fixturePng(23_000, profile, hasAlpha = false)
        val project = "Developed RGB ${java.util.UUID.randomUUID().toString().take(8)}"
        val baseRecipe = EditDocument(
            grade = Grade(exposure = .5f),
            precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = .25f),
            precisionSaturation = RegularPrecisionSaturationEdits(.30f),
            precisionDetail = RegularDetailEdits(sharpen = 1f, luminanceNoise = 1f, colorNoise = 1f)
        )

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun adjust(label: String, value: Float) {
            compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText(label, substring = false))
            tap(label)
            compose.onNodeWithContentDescription("Adjust $label")
                .assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            val workspace = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { workspace.isDisplayed() }
            workspace.performTouchInput { click(center) }
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("first-developed-opaque", original)
            fun export(editor: RegularDngEditor, role: String): ByteArray {
                val path = fixture.png(role, SENTINEL)
                editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                editor.deliverPngExport(path) { assertArrayEquals(SENTINEL, fixture.read(path)) }
                editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                return fixture.read(path)
            }
            Closeable {
                ProStore.deletionTarget(fixture.storage, project)?.let { target ->
                    assertTrue(ProStore.deleteNamed(fixture.storage, target))
                }
            }.use {
                fixture.withProviderEditor(compose, source) { editor ->
                    editor.openPrecisionPng(source)
                    val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                    editor.setExposure(.5f, "+0.50")
                    adjust("Warmth", .25f)
                    adjust("Saturation", .30f)
                    adjust("Sharpen", 1f)
                    adjust("Luminance noise", 1f)
                    adjust("Color noise", 1f)
                    editor.awaitRegular { it.ownerId == opened.ownerId && it.document == baseRecipe }
                    val originalEdit = export(editor, "developed-opaque-original")

                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    val entered = editor.awaitPro { it.document.layers.singleOrNull()?.edits == baseRecipe }
                    val reference = requireNotNull(entered.document.layers.single().precisionPng16)
                    assertEquals(opened.precision?.sha256, reference.source.sha256)
                    assertTrue(entered.document.linkedFinishes.isEmpty())

                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Editable Pro project saved")
                    val named = requireNotNull(ProStore.loadNamed(fixture.storage, project))
                    assertEquals(baseRecipe, named.content.document.layers.single().edits)
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(project)
                    tap(project)
                    val reopened = editor.awaitPro { it.ownerId != entered.ownerId && it.saveTarget.savedRef == named.project }
                    val expected = RegularPrecisionSource.openManaged(originalEdit.inputStream(), null) {}
                        .displayProxy(WIDTH, 0f)
                    val wanted = Bitmap.createBitmap(expected.straightArgb, expected.width, expected.height,
                        Bitmap.Config.ARGB_8888)
                    val rendered = ProRaster.renderOutput(
                        fixture.storage, reopened.document, ProPixelSize(WIDTH, HEIGHT), preview = true
                    )
                    try {
                        assertArrayEquals(pixels(wanted), pixels(rendered))
                    } finally {
                        rendered.recycle()
                        wanted.recycle()
                    }

                    bring("Photo editing", "Photo ▾", editor)
                    val derivative = editor.awaitRegular { it.uri != source && it.precision != null }
                    DeliveryPng(originalEdit, profile, hasAlpha = false)
                        .assertSameSamples(DeliveryPng(fixture.read(derivative.uri), profile))
                    editor.setExposure(.5f, "+0.50")
                    editor.awaitRegular { it.ownerId == derivative.ownerId && it.document.grade.exposure == .5f }
                    val expectedFinish = export(editor, "developed-opaque-linked")
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    editor.awaitPro { it.document.linkedFinishes.size == 1 }
                    bring("Photo editing", "Photo ▾", editor)
                    val finished = editor.awaitRegular { it.uri != derivative.uri && it.precision != null }
                    assertArrayEquals(expectedFinish, fixture.read(finished.uri))

                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Reset all edits")
                    val reset = editor.awaitPro {
                        it.document.linkedFinishes.isEmpty() && it.document.layers.single().edits == EditDocument()
                    }
                    assertEquals(reference, reset.document.layers.single().precisionPng16)
                    bring("Photo editing", "Photo ▾", editor)
                    val neutral = editor.awaitRegular { it.uri != finished.uri && it.precision != null }
                    val neutralBytes = DeliveryPng(fixture.read(neutral.uri), profile)
                    neutralBytes.expect(10, 0, 30_000, 65_535)
                    neutralBytes.expect(11, 0, 30_001, 65_535)
                    neutralBytes.expect(128, 32, 41_000, 37_000, 30_000, 65_535)
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        }
    }

    @Test fun compoundAndPaintedMasksKeepManagedPrecisionThroughBring() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photoHeight = 260
        val profile = PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space)
        val original = fixturePng(23_000, profile, height = photoHeight)
        val project = "Managed masks ${java.util.UUID.randomUUID().toString().take(8)}"

        fun clickNode(node: SemanticsNodeInteraction) {
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun tap(label: String) = clickNode(compose.onNodeWithText(label, substring = false))

        fun tapMaskChoice(tag: String) {
            val choice = compose.onNodeWithTag(tag)
            choice.onParent().performScrollTo()
            clickNode(choice)
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            clickNode(compose.onNodeWithContentDescription("Choose editing workspace", substring = false))
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun canvasGesture(start: Offset, end: Offset? = null) {
            val canvas = compose.onNodeWithTag("pro-canvas")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
            canvas.performTouchInput {
                val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / photoHeight) * view.zoom
                fun position(point: Offset) = center + Offset(
                    (point.x - view.x) * WIDTH * scale, (point.y - view.y) * photoHeight * scale
                )
                if (end == null) click(position(start))
                else swipe(position(start), position(end), durationMillis = 350)
            }
        }

        fun slider(tag: String, value: Float) {
            val node = compose.onNodeWithTag(tag)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("native-precision-masks", original)
            fun bringToRegular(editor: RegularDngEditor): DeliveryPng {
                bring("Photo editing", "Photo ▾", editor)
                val output = editor.awaitRegular { it.uri != source && it.precision != null }
                return DeliveryPng(fixture.read(output.uri), profile, photoHeight)
            }

            Closeable {
                ProStore.deletionTarget(fixture.storage, project)?.let { target ->
                    assertTrue(ProStore.deleteNamed(fixture.storage, target))
                }
            }.use {
                fixture.withProviderEditor(compose, source) { editor ->
                    editor.openPrecisionPng(source)
                    editor.awaitRegular { it.uri == source && it.precision != null }
                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    compose.openProTool("Select")
                    tap("Combine shapes")
                    canvasGesture(Offset(.20f, .15f), Offset(.80f, .85f))
                    tap("Subtract")
                    canvasGesture(Offset(.42f, .40f), Offset(.58f, .56f))
                    tap("Apply linked mask")
                    val authored = editor.awaitPro { it.document.layers.single().compoundMask != null }
                    val linked = requireNotNull(authored.document.layers.single().compoundMask)
                    val compound = bringToRegular(editor)
                    compound.expect(72, 128, 23_000, 65_535)
                    compound.expect(128, 128, 23_000, 0)
                    compound.expect(24, 128, 23_000, 0)

                    bring("Photo editing Pro", "Photo Pro ▾", editor)
                    editor.awaitPro { it.document.layers.single().compoundMask == linked }
                    compose.openProTool("Mask")
                    tap("Paint mask")
                    editor.awaitPro { it.document.layers.single().paintedMask?.linkedSelection == linked }
                    slider("pro-mask-brush-radius", .075f)
                    tapMaskChoice("pro-mask-adjust-softness")
                    slider("pro-mask-brush-softness", 0f)
                    tapMaskChoice("pro-mask-brush-mode-conceal")
                    canvasGesture(Offset(72f / WIDTH, 128f / photoHeight))
                    editor.awaitPro { it.document.layers.single().paintedMask?.coverage?.strokes?.size == 1 }
                    tapMaskChoice("pro-mask-brush-mode-reveal")
                    canvasGesture(Offset(128f / WIDTH, 128f / photoHeight))
                    editor.awaitPro { it.document.layers.single().paintedMask?.coverage?.strokes?.size == 2 }
                    tapMaskChoice("pro-mask-density-open")
                    slider("pro-mask-density", 128f)
                    val painted = editor.awaitPro {
                        it.document.layers.single().paintedMask?.let { mask ->
                            mask.density == 128 && mask.coverage.strokes.map { stroke -> stroke.target } == listOf(0, 255)
                        } == true
                    }
                    val paintedLayer = painted.document.layers.single()
                    assertEquals(linked, paintedLayer.paintedMask?.linkedSelection)
                    assertNull(paintedLayer.compoundMask)
                    assertEquals(authored.document.layers.single().precisionPng16, paintedLayer.precisionPng16)

                    clickNode(compose.onNodeWithTag("workspace-options"))
                    tap("Save project as…")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                    clickNode(compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())))
                    editor.waitText("Editable Pro project saved")
                    val saved = requireNotNull(ProStore.loadNamed(fixture.storage, project))
                    assertEquals(painted.document, saved.content.document)
                    clickNode(compose.onNodeWithTag("workspace-options"))
                    tap("Open project…")
                    editor.waitText(project)
                    tap(project)
                    editor.awaitPro { it.ownerId != painted.ownerId && it.saveTarget.savedRef == saved.project }

                    val output = bringToRegular(editor)
                    output.expect(72, 128, 23_000, 127 * 257)
                    output.expect(128, 128, 23_000, 65_535)
                    output.expect(24, 128, 23_000, 127 * 257)
                    output.expect(129, 32, 65_000, 0)
                    assertArrayEquals(original, fixture.read(source))
                }
            }
        }
    }

    @Test fun featheredMaskMatchesProCoverageInManagedPrecisionBring() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photoHeight = 260
        val feather = .08f
        val profile = PrecisionWorkingProfiles.bytes(RegularWorkingProfile.DISPLAY_P3.space)
        val original = fixturePng(23_000, profile, height = photoHeight)

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            compose.onNodeWithContentDescription("Choose editing workspace", substring = false)
                .assertIsEnabled().performTouchInput { click(center) }
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("feathered-precision-source", original)
            fixture.withProviderEditor(compose, source) { editor ->
                editor.openPrecisionPng(source)
                editor.awaitRegular { it.uri == source && it.precision != null }
                bring("Photo editing Pro", "Photo Pro ▾", editor)
                compose.openProTool("Select")
                tap("Ellipse")
                val canvas = compose.onNodeWithTag("pro-canvas")
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val view = canvas.fetchSemanticsNode().config[ProViewportSemanticsKey]
                canvas.performTouchInput {
                    val scale = minOf(width.toFloat() / WIDTH, height.toFloat() / photoHeight) * view.zoom
                    val artboardWidth = WIDTH * scale
                    val artboardHeight = photoHeight * scale
                    fun point(x: Float, y: Float) =
                        center + Offset((x - view.x) * artboardWidth, (y - view.y) * artboardHeight)
                    swipe(point(.22f, .25f), point(.78f, .75f), durationMillis = 350)
                }
                tap("Apply layer mask")
                editor.awaitPro { it.document.layers.single().mask != null }
                val featherSlider = compose.onNodeWithContentDescription("Adjust Feather", substring = false)
                if (!featherSlider.isDisplayed()) featherSlider.performScrollTo()
                featherSlider.assertIsDisplayed().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(feather)) }

                for (inverted in listOf(false, true)) {
                    val pro = editor.awaitPro {
                        it.document.layers.single().mask?.let { mask ->
                            mask.feather == feather && mask.inverted == inverted
                        } == true
                    }
                    val visual = ProRaster.renderBoundSources(
                        fixture.storage, pro.document, WIDTH, photoHeight, preview = false
                    )
                    try {
                        bring("Photo editing", "Photo ▾", editor)
                        val derived = editor.awaitRegular { it.uri != source && it.precision != null }
                        val output = DeliveryPng(fixture.read(derived.uri), profile, photoHeight)
                        val outside = if (inverted) 65_535 else 0
                        val inside = 65_535 - outside
                        assertEquals(outside, output.channel(0, 128, 3))
                        assertEquals(inside, output.channel(128, 128, 3))
                        var softSamples = 0
                        // Check both sides of the coverage band seam against the existing Pro compositor.
                        for (y in 125..131) {
                            for (px in 0 until WIDTH) {
                                val alpha = output.channel(px, y, 3)
                                if (alpha in 1..65_534) softSamples++
                                assertEquals("Coverage at ($px, $y), inverted=$inverted",
                                    ((visual.getPixel(px, y) ushr 24) * 257).toDouble(), alpha.toDouble(), 257.0)
                                assertEquals(23_000, output.channel(px, y, 0))
                            }
                        }
                        assertTrue("Expected a real feathered transition", softSamples > 0)
                        assertEquals(0, output.channel(129, 32, 3))
                        assertEquals(65_000, output.channel(129, 32, 0))
                    } finally { visual.recycle() }
                    if (!inverted) {
                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        compose.openProTool("Mask")
                        tap("Invert mask")
                    }
                }
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun linkedPrecisionColorFinishMatchesBeforeAndAfterBring() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val working = RegularWorkingProfile.DISPLAY_P3
        val profile = PrecisionWorkingProfiles.bytes(working.space)
        val original = fixturePng(26_000, profile, coloredPatch = true)
        val projectName = "Linked Pro color"
        val layeredName = "Linked detail pair"
        val look = EditDocument(
            grade = Grade(exposure = .25f),
            precisionTone = RegularPrecisionToneEdits(highlightsEv = .4f, shadowsEv = -.3f,
                colorGrade = RegularPrecisionColorGradeEdits(midtones = RegularPrecisionGradeRgb(blue = .25f))),
            precisionCurve = RegularPrecisionCurveEdits(midpoint = .56f),
            precisionComponentCurves = RegularPrecisionChannelCurvesEdits(
                green = RegularPrecisionCurveEdits(midpoint = .45f)),
            precisionSaturation = RegularPrecisionSaturationEdits(.30f),
            precisionColorMixer = RegularPrecisionColorMixerEdits()
                .withBand(ColorBand.RED, ColorMix(hue = .15f, saturation = .25f, luminance = .10f))
        )
        val pointwise = look.copy(precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = .25f))
        val sharpened = pointwise.copy(precisionDetail = RegularDetailEdits(sharpen = 1f))
        val luminance = sharpened.copy(precisionDetail = sharpened.precisionDetail.copy(luminanceNoise = 1f))
        val finish = luminance.copy(precisionDetail = luminance.precisionDetail.copy(colorNoise = 1f))

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun bring(mode: String, header: String, editor: RegularDngEditor) {
            val workspace = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { workspace.isDisplayed() }
            workspace.performTouchInput { click(center) }
            tap(mode)
            editor.waitText("Bring current work")
            tap("Bring current work")
            editor.waitText(header)
        }

        fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val source = fixture.png("linked-color-source", original)
            val unsharpened = fixture.png("linked-color-unsharpened", SENTINEL)
            val beforeDenoise = fixture.png("linked-color-before-denoise", SENTINEL)
            val delivery = fixture.png("linked-color-expected", SENTINEL)
            val lookName = "Linked color ${requireNotNull(source.lastPathSegment).takeLast(10)}"
            val savedLook = when (val result = runBlocking {
                RegularDevelopLooks.save(fixture.storage, lookName, working, look) { true }
            }) {
                is RegularDevelopLooks.Result.Ready -> result.looks.single { it.name == lookName }
                is RegularDevelopLooks.Result.Refused -> error("Could not seed the combined Develop look: ${result.reason}")
            }
            Closeable {
                runBlocking { RegularDevelopLooks.remove(fixture.storage, savedLook) }.let {
                    assertTrue("Could not clean up the combined Develop look: $it",
                        it is RegularDevelopLooks.Result.Ready)
                }
            }.use {
                Closeable {
                    for (name in listOf(layeredName, projectName)) {
                        ProStore.deletionTarget(fixture.storage, name)?.let {
                            assertTrue(ProStore.deleteNamed(fixture.storage, it))
                        }
                    }
                }.use {
                    fixture.withProviderEditor(compose, source) { editor ->
                        editor.openPrecisionPng(source)
                        editor.awaitRegular { it.uri == source && it.precision != null }
                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        compose.openProTool("Blend")
                        compose.onNodeWithTag("pro-layer-opacity").performScrollTo()
                            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.5f)) }
                        editor.awaitPro { it.document.layers.singleOrNull()?.opacity == .5f }
                        bring("Photo editing", "Photo ▾", editor)
                        val derivative = editor.awaitRegular { it.uri != source && it.precision != null }

                        tap("Looks")
                        val lookTag = RegularDevelopLookTags.look(lookName)
                        compose.waitUntil(15_000) {
                            compose.onAllNodesWithTag(lookTag).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithTag(lookTag).assertIsDisplayed().assertIsEnabled()
                            .performTouchInput { click(center) }
                        compose.onNodeWithTag(RegularDevelopLookTags.APPLY).assertIsEnabled()
                            .performTouchInput { click(center) }
                        editor.awaitRegular { it.ownerId == derivative.ownerId && it.document == look }
                        tap("Warmth")
                        compose.onNodeWithContentDescription("Adjust Warmth")
                            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
                        editor.awaitRegular { it.ownerId == derivative.ownerId && it.document == pointwise }
                        editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                        editor.deliverPngExport(unsharpened) { assertArrayEquals(SENTINEL, fixture.read(unsharpened)) }
                        editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                        val beforeSharpen = DeliveryPng(fixture.read(unsharpened), profile)

                        tap("Sharpen")
                        compose.onNodeWithContentDescription("Adjust Sharpen")
                            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                        editor.awaitRegular { it.ownerId == derivative.ownerId && it.document == sharpened }
                        editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                        editor.deliverPngExport(beforeDenoise) { assertArrayEquals(SENTINEL, fixture.read(beforeDenoise)) }
                        editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                        val sharpSamples = DeliveryPng(fixture.read(beforeDenoise), profile)
                        assertNotEquals(beforeSharpen.channel(128, 32, 0), sharpSamples.channel(128, 32, 0))

                        fun setNoise(label: String) {
                            compose.onNodeWithTag("regular-develop-tools")
                                .performScrollToNode(hasText(label, substring = false))
                            tap(label)
                            compose.onNodeWithContentDescription("Adjust $label", substring = false)
                                .assertIsDisplayed().assertIsEnabled()
                                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                        }

                        setNoise("Luminance noise")
                        editor.awaitRegular { it.ownerId == derivative.ownerId && it.document == luminance }
                        setNoise("Color noise")
                        editor.awaitRegular { it.ownerId == derivative.ownerId && it.document == finish }
                        editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                        editor.deliverPngExport(delivery) { assertArrayEquals(SENTINEL, fixture.read(delivery)) }
                        editor.waitText("Saved 256 × 35 · 16-bit PNG · Display P3", substring = true)
                        val journal = PendingExportJournal(fixture.storage.filesDir)
                        compose.waitUntil(15_000) {
                            journal.read(ExportWorkspace.PHOTO) == null && !fixture.read(delivery).contentEquals(SENTINEL)
                        }
                        val expected = fixture.read(delivery)
                        val samples = DeliveryPng(expected, profile)
                        assertNotEquals(sharpSamples.channel(0, 0, 0), samples.channel(0, 0, 0))
                        assertNotEquals(sharpSamples.channel(128, 32, 0), samples.channel(128, 32, 0))
                        for (x in 127..130) assertEquals(beforeSharpen.channel(x, 32, 3), samples.channel(x, 32, 3))
                        assertEquals(16_384, samples.channel(128, 32, 3))
                        assertEquals(0, samples.channel(129, 32, 3))

                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        val editedPro = editor.awaitPro { it.document.linkedFinishes.size == 1 }
                        compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                        tap("Save project as…")
                        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
                        compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                            .assertIsEnabled().performTouchInput { click(center) }
                        editor.waitText("Editable Pro project saved")
                        val saved = requireNotNull(ProStore.loadNamed(fixture.storage, projectName))
                        assertEquals(editedPro.document.linkedFinishes, saved.content.document.linkedFinishes)
                        assertEquals(finish, NativeWorkCodec(NativeWorkFiles(fixture.storage))
                            .finishRecipe(saved.content.document.linkedFinishes.single()))

                        compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                        tap("Open project…")
                        editor.waitText(projectName)
                        tap(projectName)
                        val reopened = editor.awaitPro {
                            it.ownerId != editedPro.ownerId && it.saveTarget.savedRef == saved.project
                        }
                        val expectedView = RegularPrecisionSource.openManaged(expected.inputStream(), null) {}
                            .displayProxy(WIDTH, 0f)
                        val expectedBitmap = Bitmap.createBitmap(expectedView.straightArgb, expectedView.width,
                            expectedView.height, Bitmap.Config.ARGB_8888)
                        val previewSize = ProPixelSize(WIDTH, HEIGHT)
                        val actual = ProRaster.renderOutput(fixture.storage, reopened.document, previewSize, preview = true)
                        try {
                            assertArrayEquals(pixels(expectedBitmap), pixels(actual))
                        } finally {
                            actual.recycle()
                            expectedBitmap.recycle()
                        }
                        val unsupported = reopened.document.copy(
                            layers = listOf(reopened.document.layers.single().copy(rotationDegrees = 5f)))
                        val failedPreview = runCatching {
                            ProRaster.renderOutput(fixture.storage, unsupported, previewSize, preview = true).recycle()
                        }.exceptionOrNull()
                        assertEquals("Restore the full-frame 16-bit photo to use its linked color finish.",
                            failedPreview?.message)

                        bring("Photo editing", "Photo ▾", editor)
                        val delivered = editor.awaitRegular { it.uri != derivative.uri &&
                            it.precision != null && it.document == EditDocument() }
                        assertArrayEquals(expected, fixture.read(delivered.uri))
                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        bring("Photo editing", "Photo ▾", editor)
                        assertEquals(delivered, editor.awaitRegular { it.ownerId == delivered.ownerId })
                        assertArrayEquals(expected, fixture.read(delivered.uri))

                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        compose.openProTool("Layers")
                        tap("Duplicate")
                        val pair = editor.awaitPro { it.document.layers.size == 2 }.document
                        assertEquals(reopened.document.linkedFinishes, pair.linkedFinishes)
                        assertEquals(2, pair.layers.map { requireNotNull(it.nativePlacementId) }.distinct().size)
                        assertTrue(pair.layers.all { it.uri == source.toString() && it.opacity == .5f })
                        bring("Photo editing", "Photo ▾", editor)
                        val pairDelivery = editor.awaitRegular {
                            it.uri != delivered.uri && it.precision != null && it.document == EditDocument()
                        }
                        val pairBytes = fixture.read(pairDelivery.uri)
                        val input = DeliveryPng(original, profile)
                        val pairPixels = DeliveryPng(pairBytes, profile)
                        val alpha = input.channel(128, 32, 3) / 65_535.0 * .5
                        assertEquals(((alpha + alpha * (1.0 - alpha)) * 65_535).roundToInt(),
                            pairPixels.channel(128, 32, 3))
                        assertEquals(0, pairPixels.channel(129, 32, 3))

                        bring("Photo editing Pro", "Photo Pro ▾", editor)
                        compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                        tap("Save project as…")
                        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(layeredName)
                        compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                            .assertIsEnabled().performTouchInput { click(center) }
                        editor.waitText("Editable Pro project saved")
                        val layeredProject = requireNotNull(ProStore.loadNamed(fixture.storage, layeredName))
                        val files = NativeWorkFiles(fixture.storage)
                        val native = NativeWorkCodec(files)
                        val manifest = requireNotNull(layeredProject.content.linkedWork)
                        assertEquals(30, native.open(manifest).getInt("version"))
                        val layered = native.decode(manifest)
                        val parent = requireNotNull(layered.link?.derivative).parent
                        assertEquals(pair, native.pro(parent))
                        assertEquals(pair, layered.pro?.document)
                        val older = native.open(manifest).put("version", 27).toString().toByteArray(Charsets.UTF_8)
                        val wrong = NativeManifestRef(NativeWorkFiles.digest(older))
                        val wrongFile = files.manifest(wrong.sha)
                        files.put(wrongFile, older, NativeWorkFiles.MAX_INDEX_BYTES)
                        try {
                            assertThrows(IllegalArgumentException::class.java) { native.decode(wrong) }
                        } finally {
                            wrongFile.delete()
                        }

                        compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                        tap("Open project…")
                        editor.waitText(layeredName)
                        tap(layeredName)
                        assertEquals(pair, editor.awaitPro { it.saveTarget.savedRef == layeredProject.project }.document)
                        bring("Photo editing", "Photo ▾", editor)
                        val returnedPair = editor.awaitRegular {
                            it.precision?.sha256 == pairDelivery.precision?.sha256 && it.document == EditDocument()
                        }
                        assertArrayEquals(pairBytes, fixture.read(returnedPair.uri))
                        assertArrayEquals(original, fixture.read(source))
                    }
                }
            }
        }
    }

    @Test fun ordinaryPngOutputSharpeningUsesFinalPixelsAndSurvivesColdRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ordinaryDetailChart()
        val project = "SDR Detail"
        fun captureClick(label: String): () -> Boolean = requireNotNull(
            compose.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action
        )

        fun touch(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("sdr-detail-original", original)
            val alias = sameProviderFileAlias(context, source)
            val plain = fixture.png("sdr-detail-plain", SENTINEL)
            val sharpened = fixture.png("sdr-detail-sharpened", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var master: NativeRegularState
            lateinit var failed: PendingExport
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openOrdinary(source, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == source && it.precision == null }
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                compose.waitUntil(15_000) { options.isDisplayed() }
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                master = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                assertEquals(opened.document, master.document)

                editor.sendOrdinaryPng(plain, configure = {
                    touch("Original dimensions  ▾")
                    touch("Custom dimensions")
                    compose.onNodeWithTag("export-custom-width").performScrollTo().performTextReplacement("8")
                    compose.onNodeWithTag("export-custom-height").performScrollTo().performTextReplacement("4")
                    touch("Black  ▾")
                    touch("Transparent")
                    compose.onNodeWithText("Output: 8 × 4 pixels", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Output sharpening · Off", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    val retiredSave = captureClick("Save PNG")
                    val retiredCancel = captureClick("Cancel")
                    val retiredSharpening = captureClick("Output sharpening · Off")
                    touch("PNG · Lossless  ▾")
                    touch("JPEG · JPG")
                    compose.runOnIdle {
                        retiredSave()
                        retiredCancel()
                    }
                    compose.onNodeWithText("Save JPG", substring = false).assertIsDisplayed()
                    compose.onNodeWithText("Output sharpening · Off", substring = false).assertDoesNotExist()
                    editor.assertLaunchCounts(dng = 0, ordinary = 1, destination = 0)
                    assertNull(journal.read(ExportWorkspace.PHOTO))

                    touch("JPEG · JPG  ▾")
                    touch("PNG · Lossless")
                    compose.runOnIdle {
                        retiredSharpening()
                        retiredSave()
                    }
                    compose.onNodeWithText("Output sharpening · Off", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Output: 8 × 4 pixels", substring = false)
                        .performScrollTo().assertIsDisplayed()
                    editor.assertLaunchCounts(dng = 0, ordinary = 1, destination = 0)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                }) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertFalse(request.sharpenSdrPng)
                    assertEquals(ExportPixelSize(8, 4), request.settings.customSize)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    assertArrayEquals(SENTINEL, fixture.read(plain))
                }
                editor.waitText("Saved 8 × 4 • Original unchanged", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertOrdinaryDetail(fixture.read(plain), 96, 160)

                editor.sendOrdinaryPng(alias, configure = {
                    touch("Output sharpening · Off")
                    compose.onNodeWithText("Output sharpening · On", substring = false).assertIsDisplayed()
                }) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertTrue(request.sharpenSdrPng)
                    assertNull(request.precision)
                    assertEquals(source, request.source)
                    assertEquals(ExportPixelSize(8, 4), request.settings.customSize)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    assertEquals(master.document, request.edits)
                    assertEquals(pending.recipe, request.encode())
                    assertArrayEquals(original, fixture.read(alias))
                    val image = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val invalid = JSONObject(image.payload).put("sdrPngOutputSharpening", "unknown")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = image.copy(payload = invalid.toString()).encode()
                    )))
                }
                editor.waitText("Export failed: Export destination cannot overwrite the original.", substring = true)
                failed = read(journal)
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertEquals(alias.toString(), failed.destination)
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(original, fixture.read(alias))
            }, afterRecreate = { editor ->
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                editor.waitText("Resume export")
                editor.retryOrdinaryPng(sharpened) {
                    val pending = read(journal)
                    assertNotEquals(failed.id, pending.id)
                    assertEquals(failed.recipe, pending.recipe)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    assertArrayEquals(SENTINEL, fixture.read(sharpened))
                }
                editor.waitText("Saved 8 × 4 • Original unchanged", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(master.savedRef, saved.project)
                assertEquals(master.document, saved.content.document)
            })

            val encoded = fixture.read(sharpened)
            assertEquals(8, encoded[24].toInt())
            assertEquals("sRGB", encoded.decodeToString(37, 41))
            // Independent sRGB transfer of the resized edge and one-eighth of its linear contrast.
            assertOrdinaryDetail(encoded, 84, 166)
            assertOrdinaryDetail(fixture.read(plain), 96, 160)
            assertArrayEquals(original, fixture.read(source))
        }
    }

    @Test fun ordinaryTiff8SharpeningUsesFinalPixelsAndSurvivesColdRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ordinaryDetailChart()
        val proof = ProMaskSourceRef(NativeWorkFiles.digest(original), original.size.toLong(), ProPixelSize(16, 8))
        val format = ImageExportFormat.TIFF
        val project = "TIFF delivery detail"
        val finish = "Saved 8 × 4 • Original unchanged"

        fun touch(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun assertTiff(bytes: ByteArray, dark: Int, light: Int) {
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun scalar(tag: Int): Int = header.getInt(tiffFieldOffset(header, tag))
            assertEquals(8, scalar(256))
            assertEquals(4, scalar(257))
            assertEquals(1, scalar(259))
            assertEquals(2, scalar(262))
            assertEquals(3, scalar(277))
            assertEquals(4, scalar(278))
            assertEquals(8 * 4 * 3, scalar(279))
            val directory = header.getInt(4)
            val count = header.getShort(directory).toInt()
            val bits = (0 until count).map { directory + 2 + 12 * it }
                .single { header.getShort(it).toInt() == 258 }
            assertEquals(3, header.getInt(bits + 4))
            val bitsOffset = header.getInt(bits + 8)
            for (channel in 0..2) assertEquals(8, header.getShort(bitsOffset + channel * 2).toInt())

            val start = scalar(273)
            assertEquals(bytes.size, start + 8 * 4 * 3)
            fun gray(x: Int, y: Int, expected: Int) {
                val pixel = start + (y * 8 + x) * 3
                for (channel in 0..2) {
                    assertEquals("TIFF channel $channel at ($x,$y)", expected, bytes[pixel + channel].toInt() and 255)
                }
            }
            gray(0, 1, 96)
            gray(3, 1, dark)
            gray(4, 1, light)
            gray(5, 1, 160)
            gray(7, 0, 207)
            gray(7, 3, 255)
        }

        RegularDngWorkspace(context).use { fixture ->
            val source = fixture.png("sdr-tiff-original", original)
            val alias = sameProviderFileAlias(context, source)
            val plain = fixture.tiff("sdr-tiff-plain", SENTINEL)
            val sharpened = fixture.tiff("sdr-tiff-sharpened", SENTINEL)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var master: NativeRegularState
            lateinit var failed: PendingExport

            fun requestTiff(editor: RegularDngEditor, destination: Uri, sharpen: Boolean, inspect: () -> Unit) {
                editor.openMountedPhotoOption("Export image…")
                val jpegButton = compose.onNodeWithText("JPEG · JPG  ▾", substring = false)
                val tiffButton = compose.onNodeWithText(format.label + "  ▾", substring = false)
                compose.waitUntil(15_000) { jpegButton.isDisplayed() || tiffButton.isDisplayed() }
                if (jpegButton.isDisplayed()) {
                    touch("JPEG · JPG  ▾")
                    touch(format.label)
                }
                if (!sharpen) {
                    touch("Original dimensions  ▾")
                    touch("Custom dimensions")
                    compose.onNodeWithTag("export-custom-width").performScrollTo().assertIsEnabled()
                        .performTextReplacement("8")
                    compose.onNodeWithTag("export-custom-height").performScrollTo().assertIsEnabled()
                        .performTextReplacement("4")
                    touch("Black  ▾")
                    touch("Transparent")
                }
                compose.onNodeWithText("Output: 8 × 4 pixels", substring = false).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Output sharpening · Off", substring = false)
                    .performScrollTo().assertIsDisplayed().assertIsEnabled()
                if (sharpen) {
                    touch("Output sharpening · Off")
                    compose.onNodeWithText("Output sharpening · On", substring = false).assertIsDisplayed()
                }
                editor.expectOrdinaryTiffDestination()
                touch("Save " + format.extension.uppercase())
                editor.deliverPngExport(destination, inspect)
            }

            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openOrdinary(source, scrollToCommand = true)
                val opened = editor.awaitRegular {
                    it.uri == source && it.precision == null && it.ordinaryOriginalProof == proof
                }
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                compose.waitUntil(15_000) { options.isDisplayed() }
                editor.saveProject(project, scrollToCommand = true)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                master = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }

                requestTiff(editor, plain, sharpen = false) {
                    val pending = read(journal)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(format, request.settings.format)
                    assertNull(request.sharpenSdrTiff)
                    assertFalse(request.sharpenSdrPng)
                    assertEquals(ExportPixelSize(8, 4), request.settings.customSize)
                    assertEquals(ExportPlacement.FIT, request.settings.placement)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertArrayEquals(SENTINEL, fixture.read(plain))
                }
                editor.waitText(finish)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertTiff(fixture.read(plain), 96, 160)

                requestTiff(editor, alias, sharpen = true) {
                    val pending = read(journal)
                    assertEquals("image/tiff", pending.mime)
                    assertEquals(master.ownerId, pending.nativeOwnerId)
                    val request = requireNotNull(PhotoExportRequest.decode(pending))
                    assertEquals(proof, request.sharpenSdrTiff)
                    assertNull(request.precision)
                    assertFalse(request.sharpenSdrPng)
                    assertEquals(source, request.source)
                    assertEquals(master.document, request.edits)
                    assertEquals(ExportPixelSize(8, 4), request.settings.customSize)
                    assertEquals(ExportBackground.TRANSPARENT, request.settings.background)
                    assertEquals(pending.recipe, request.encode())
                    val image = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                    val payload = JSONObject(image.payload)
                    payload.getJSONObject("sdrTiffOutputSharpening").put("algorithm", "unknown")
                    assertNull(PhotoExportRequest.decode(pending.copy(
                        recipe = image.copy(payload = payload.toString()).encode()
                    )))
                }
                editor.waitText("Export failed: Export destination cannot overwrite the original.", substring = true)
                failed = read(journal)
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertEquals(alias.toString(), failed.destination)
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(original, fixture.read(alias))
                assertArrayEquals(SENTINEL, fixture.read(sharpened))
            }, afterRecreate = { editor ->
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                editor.waitText("Resume export")
                editor.expectOrdinaryTiffDestination()
                touch("Retry export")
                editor.deliverPngExport(sharpened) {
                    val retry = read(journal)
                    assertNotEquals(failed.id, retry.id)
                    assertEquals(failed.recipe, retry.recipe)
                    assertEquals(master.ownerId, retry.nativeOwnerId)
                    assertArrayEquals(SENTINEL, fixture.read(sharpened))
                }
                editor.waitText(finish)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertTiff(fixture.read(sharpened), 84, 166)
                assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(master.savedRef, named.project)
                assertEquals(master.document, named.content.document)
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(original, fixture.read(alias))
            })
        }
    }

    private fun ordinaryDetailChart(): ByteArray {
        val image = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until image.height) for (x in 0 until image.width) {
                val gray = if (x < 8) 96 else 160
                val coverage = if (x < 14) 255 else if (y < 4) 128 else 0
                image.setPixel(x, y, Color.argb(coverage, gray, gray, gray))
            }
            return ByteArrayOutputStream().also {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally { image.recycle() }
    }

    private fun assertOrdinaryDetail(bytes: ByteArray, dark: Int, light: Int) {
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(8, image.width)
            assertEquals(4, image.height)
            assertEquals(Color.rgb(96, 96, 96), image.getPixel(0, 1))
            assertEquals(Color.rgb(dark, dark, dark), image.getPixel(3, 1))
            assertEquals(Color.rgb(light, light, light), image.getPixel(4, 1))
            assertEquals(Color.rgb(160, 160, 160), image.getPixel(5, 1))
            for (y in 0 until 4) for (x in 0 until 8) {
                val alpha = if (x < 7) 255 else if (y < 2) 128 else 0
                assertEquals("Alpha at $x,$y", alpha, Color.alpha(image.getPixel(x, y)))
            }
        } finally { image.recycle() }
    }

    private fun verifyPngOutputSharpening(displayP3: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val p3Profile = if (displayP3) PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3) else null
        val original = fixturePng(23_000, p3Profile)
        val legacy = if (displayP3) null else ByteArrayOutputStream().also { output ->
            PrecisionPng16.read(original.inputStream()).writePng(output, exposureEv = 0f)
        }.toByteArray()
        val profileSchema = if (displayP3) "display-p3-png16-v1" else "srgb-png16-v1"
        val sharpenSchema = if (displayP3) "display-p3-png16-sharpen-v1" else profileSchema
        val plainNotice = "Saved 256 × 35 · 16-bit PNG" + if (displayP3) " · Display P3" else ""
        val sharpenNotice = plainNotice + if (displayP3) " · sharpened" else ""
        fun exportCommand(label: String) {
            compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            compose.onNodeWithText(label, substring = false).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        val root = File(context.filesDir, "regular-hdr-v1")
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), "gz-sharpened-png-").toFile()

        Closeable { check(folder.deleteRecursively()) { "Could not remove the private PNG export fixtures." } }.use {
            fun seed(name: String, bytes: ByteArray): Uri {
                val file = File(folder, name).apply { check(createNewFile()) }
                return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file).also {
                    replace(context, it, bytes)
                }
            }
            val source = seed("source.png", original)
            val plain = seed("plain.png", SENTINEL)
            val target = seed("sharpened.png", SENTINEL)
            val alias = sameProviderFileAlias(context, source)

            RegularDngWorkspace(context).use { fixture ->
                val journal = PendingExportJournal(fixture.storage.filesDir)
                lateinit var master: NativeRegularState
                lateinit var failed: PendingExport
                lateinit var plainBytes: ByteArray
                fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    assertArrayEquals(original, fixture.read(source))
                    editor.openPrecisionPng(source)
                    editor.exposureValue("+0.00")
                    val opened = editor.awaitRegular { it.uri == source && it.precision != null }
                    editor.saveProject(PNG_PROJECT)
                    val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PNG_PROJECT))
                    val saved = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                    editor.openProject(PNG_PROJECT)
                    master = editor.awaitRegular { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef &&
                        it.uri == source && it.precision == saved.precision && it.document == saved.document }

                    val checkPlain: () -> Unit = {
                        val pending = read(journal)
                        val request = requireNotNull(PhotoExportRequest.decode(pending))
                        assertEquals(profileSchema, schema(pending))
                        assertEquals(displayP3, request.displayP3Png)
                        assertFalse(request.sharpenPngOutput)
                        assertArrayEquals(SENTINEL, fixture.read(plain))
                    }
                    if (displayP3) {
                        exportCommand("Export Display P3 16-bit PNG…")
                        editor.deliverPngExport(plain, checkPlain)
                    } else editor.sendExport(plain, checkPlain)
                    editor.waitText(plainNotice, substring = true)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    plainBytes = fixture.read(plain)
                    if (legacy != null) assertArrayEquals(legacy, plainBytes)
                    else {
                        val untouched = DeliveryPng(plainBytes, p3Profile)
                        untouched.expect(128, 32, 41_000, 37_000, 30_000, 32_768)
                        untouched.expect(129, 32, 65_000, 0)
                        untouched.expect(127, 32, 23_000, 65_535)
                    }

                    val label = if (displayP3) "Export sharpened Display P3 16-bit PNG…" else "Export sharpened 16-bit PNG…"
                    exportCommand(label)
                    editor.deliverPngExport(alias) {
                        val pending = read(journal)
                        val request = requireNotNull(PhotoExportRequest.decode(pending))
                        val image = requireNotNull(PendingImageRecipe.decode(pending.recipe))
                        val unknown = JSONObject(image.payload).put("outputSharpening", "unknown")
                        assertNull(PhotoExportRequest.decode(pending.copy(recipe = image.copy(payload = unknown.toString()).encode())))
                        assertEquals(sharpenSchema, schema(pending))
                        assertEquals("linear-luma-v1", JSONObject(image.payload).getString("outputSharpening"))
                        assertEquals(displayP3, request.displayP3Png)
                        if (displayP3) {
                            val oldWire = JSONObject(image.payload).put("precisionSchema", profileSchema)
                            assertNull(PhotoExportRequest.decode(pending.copy(
                                recipe = image.copy(payload = oldWire.toString()).encode()
                            )))
                            val missingFilter = JSONObject(image.payload).apply { remove("outputSharpening") }
                            assertNull(PhotoExportRequest.decode(pending.copy(
                                recipe = image.copy(payload = missingFilter.toString()).encode()
                            )))
                        }
                        assertTrue(request.sharpenPngOutput)
                        assertFalse(request.sharpenTiffOutput)
                        assertNull(request.tiffColorSpace)
                        assertEquals(master.ownerId, pending.nativeOwnerId)
                        assertEquals(master.precision, request.precision)
                        assertEquals(master.document, request.edits)
                        assertEquals(pending.recipe, request.encode())
                        assertArrayEquals(original, fixture.read(source))
                    }
                    editor.waitText("Export destination cannot overwrite the original.", substring = true)
                    failed = read(journal)
                    assertEquals(PendingExportPhase.RETRY, failed.phase)
                    assertArrayEquals(original, fixture.read(source))
                }, afterRecreate = { editor ->
                    assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                    editor.waitText("Resume export")
                    compose.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
                    editor.deliverPngExport(target) {
                        val pending = read(journal)
                        assertNotEquals(failed.id, pending.id)
                        assertEquals(failed.recipe, pending.recipe)
                        val request = requireNotNull(PhotoExportRequest.decode(pending))
                        assertTrue(request.sharpenPngOutput)
                        assertEquals(displayP3, request.displayP3Png)
                        assertEquals(master.ownerId, pending.nativeOwnerId)
                        assertArrayEquals(SENTINEL, fixture.read(target))
                    }
                    editor.waitText(sharpenNotice, substring = true)
                    assertNull(journal.read(ExportWorkspace.PHOTO))
                    assertEquals(master, editor.awaitRegular { it.ownerId == master.ownerId })
                    val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, PNG_PROJECT))
                    assertEquals(master.savedRef, named.project)
                    assertEquals(master.document, named.content.document)
                })

                val sharpened = DeliveryPng(fixture.read(target), p3Profile)
                // Independent [1 2 1] coverage-weighted reference using linear light and each space's D65 luminance.
                if (displayP3) {
                    sharpened.expect(128, 31, 22_258, 65_535)
                    sharpened.expect(127, 32, 22_308, 65_535)
                    sharpened.expect(128, 32, 44_880, 41_365, 35_484, 32_768)
                    sharpened.expect(128, 33, 22_258, 65_535)
                } else {
                    sharpened.expect(128, 31, 22_001, 65_535)
                    sharpened.expect(127, 32, 22_070, 65_535)
                    sharpened.expect(128, 32, 46_091, 32_768)
                    sharpened.expect(128, 33, 22_001, 65_535)
                }
                sharpened.expect(129, 32, 65_000, 0)
                sharpened.expect(130, 32, 23_000, 65_535)
                sharpened.expect(128, 30, 23_000, 65_535)
                for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                    val expected = when {
                        x == 128 && y == 32 -> 32_768
                        x == 129 && y == 32 -> 0
                        else -> 65_535
                    }
                    assertEquals(expected, sharpened.channel(x, y, 3))
                }
                assertArrayEquals(plainBytes, fixture.read(plain))
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun luminanceAndColorDenoiseRetainIndependentLinearSamplesAcrossNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val space = PrecisionTiff16.ColorSpace.SRGB
        val profile = PrecisionWorkingProfiles.bytes(space)
        val gray = floatArrayOf(.20f, .20f, .20f, 1f)
        val lumaImpulse = floatArrayOf(.23f, .23f, .23f, .5f)
        val chromaImpulse = floatArrayOf(.24f, (.20 - .04 * .212639 / .715169).toFloat(), .20f, .75f)
        val chart = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, space, profile, hasAlpha = true) { y, row ->
                for (x in 0 until WIDTH) {
                    val patch = when {
                        x == 64 && y == 31 -> lumaImpulse
                        x == 192 && y == 32 -> chromaImpulse
                        else -> gray
                    }
                    patch.copyInto(row, x * 4)
                }
            }
        }.toByteArray()
        val original = Tiff(chart)
        original.expect(64, 31, 33_874, 32_768)
        assertArrayEquals(intArrayOf(34_544, 30_862, 31_754, 49_151),
            IntArray(4) { original.channel(192, 32, it) })
        fun setDenoise(label: String) {
            compose.onNodeWithTag("regular-develop-tools").performScrollToNode(hasText(label, substring = false))
            compose.onNodeWithText(label, substring = false).assertIsEnabled().performClick()
            compose.onNodeWithContentDescription("Adjust $label", substring = false).assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
        }

        withDenoiseDocuments(context, chart) { fixture, source, destination ->
            assertNotEquals(source, destination)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            val projectName = "Native dual denoise"
            var saved: NativeRegularState? = null
            fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                editor.openTiff(source)
                editor.exposureValue("+0.00")
                val baseline = editor.awaitRegular { it.uri == source && it.precision != null }
                val lumaEdit = baseline.document.copy(precisionDetail = RegularDetailEdits(luminanceNoise = 1f))
                setDenoise("Luminance noise")
                val luminance = editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == lumaEdit }
                assertEquals(baseline.history.undo + baseline.document, luminance.history.undo)

                val denoiseEdit = baseline.document.copy(precisionDetail = RegularDetailEdits(luminanceNoise = 1f, colorNoise = 1f))
                setDenoise("Color noise")
                val denoised = editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == denoiseEdit }
                assertEquals(luminance.history.undo + luminance.document, denoised.history.undo)
                editor.undo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == lumaEdit }
                editor.redo()
                editor.awaitRegular { it.ownerId == baseline.ownerId && it.document == denoiseEdit }
                editor.saveProject(projectName)
                saved = editor.awaitRegular { it.ownerId == baseline.ownerId && it.savedRef != null && it.clean == denoiseEdit }
                assertArrayEquals(chart, fixture.read(source))
            }, afterRecreate = { editor ->
                assertArrayEquals(chart, fixture.read(source))
                val named = requireNotNull(saved)
                editor.exposureValue("+0.00")
                editor.awaitRegular { it.ownerId == named.ownerId && it.uri == source && it.document == named.document }
                editor.openProject(projectName)
                val reopened = editor.awaitRegular {
                    it.ownerId != named.ownerId && it.uri == source && it.savedRef == named.savedRef && it.document == named.document
                }
                assertEquals(named.precision, reopened.precision)
                editor.sendTiff("sRGB", destination) {
                    val request = requireNotNull(PhotoExportRequest.decode(requireNotNull(journal.read(ExportWorkspace.PHOTO))))
                    assertEquals(reopened.precision, request.precision)
                    assertEquals(reopened.document, request.edits)
                    assertEquals(space, request.tiffColorSpace)
                    assertFalse(request.sharpenTiffOutput)
                    assertArrayEquals(SENTINEL, fixture.read(destination))
                }
                editor.waitText("Saved 256 × 35 · 16-bit TIFF · sRGB", substring = true)
                val result = Tiff(fixture.read(destination))
                // Each impulse sees 8.8596 total unweighted neighbor coverage
                // (3.14² − 1). Apply the independent scalar luma/chroma weights to that
                // constant neighborhood, then encode the remaining linear samples to sRGB16.
                result.expect(64, 31, 31_964, 32_768)
                assertArrayEquals(intArrayOf(32_109, 31_647, 31_754, 49_151),
                    IntArray(4) { result.channel(192, 32, it) })
                result.expect(128, 32, 31_754, 65_535)
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertNull(journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(chart, fixture.read(source))
            })
        }
    }

    private fun withDenoiseDocuments(
        context: Context, chart: ByteArray, test: (RegularDngWorkspace, Uri, Uri) -> Unit
    ) {
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val directory = Files.createTempDirectory(providerRoot.toPath(), "gz-denoise-tiff-").toFile()
        try {
            // The provider can expose these ordinary TIFF files without entering the managed HDR route.
            fun document(name: String, bytes: ByteArray): Uri =
                FileProvider.getUriForFile(context, "${context.packageName}.hdrmerge",
                    File(directory, name).apply { writeBytes(bytes) })
            val source = document("denoise-source.tif", chart)
            val destination = document("denoise-result.tif", SENTINEL)
            RegularDngWorkspace(context).use { workspace -> test(workspace, source, destination) }
        } finally {
            check(directory.deleteRecursively())
        }
    }

    private fun toggleNode(state: String) =
        compose.onNodeWithText("Output sharpening · " + state, substring = false)

    private fun read(journal: PendingExportJournal) = requireNotNull(journal.read(ExportWorkspace.PHOTO))

    private fun schema(record: PendingExport): String =
        JSONObject(requireNotNull(PendingImageRecipe.decode(record.recipe)).payload).getString("precisionSchema")

    private fun replace(context: Context, uri: Uri, bytes: ByteArray) {
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun sameProviderFileAlias(context: Context, source: Uri): Uri {
        val alias = source.buildUpon().fragment("delivery-alias").build()
        assertNotEquals(source, alias)
        fun stat(uri: Uri) = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use {
            Os.fstat(it.fileDescriptor).also { stat -> assertTrue(OsConstants.S_ISREG(stat.st_mode)) }
        }
        val original = stat(source)
        val aliased = stat(alias)
        assertEquals(original.st_dev, aliased.st_dev)
        assertEquals(original.st_ino, aliased.st_ino)
        return alias
    }

    private class DeliveryPng(
        bytes: ByteArray, p3Profile: ByteArray? = null, height: Int = HEIGHT, hasAlpha: Boolean = true
    ) {
        private val samples = IntArray(WIDTH * height * 4)

        init {
            val compressed = ByteArrayOutputStream()
            val chunks = mutableListOf<String>()
            DataInputStream(bytes.inputStream()).use { png ->
                assertEquals(0x89504e470d0a1a0auL.toLong(), png.readLong())
                while (true) {
                    val size = png.readInt()
                    assertTrue(size in 0..bytes.size)
                    val type = ByteArray(4).also(png::readFully)
                    val payload = ByteArray(size).also(png::readFully)
                    val crc = CRC32().apply { update(type); update(payload) }
                    assertEquals(crc.value.toInt(), png.readInt())
                    val name = type.toString(Charsets.US_ASCII)
                    chunks += name
                    when (name) {
                        "IHDR" -> DataInputStream(payload.inputStream()).use {
                            assertEquals(WIDTH, it.readInt())
                            assertEquals(height, it.readInt())
                            assertArrayEquals(byteArrayOf(16, (if (hasAlpha) 6 else 2).toByte(), 0, 0, 0), it.readBytes())
                        }
                        "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                        "gAMA" -> assertEquals(45_455, DataInputStream(payload.inputStream()).readInt())
                        "iCCP" -> {
                            val prefix = "Display P3".encodeToByteArray() + byteArrayOf(0, 0)
                            assertArrayEquals(prefix, payload.copyOf(prefix.size))
                            val profile = InflaterInputStream(payload.inputStream(prefix.size, payload.size - prefix.size))
                                .use { it.readBytes() }
                            assertArrayEquals(requireNotNull(p3Profile), profile)
                            val expected = "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436"
                            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(profile)
                                .joinToString("") { "%02x".format(it.toInt() and 255) }
                            assertEquals(expected, actual)
                        }
                        "IDAT" -> compressed.write(payload)
                        "IEND" -> {
                            assertEquals(0, size)
                            assertEquals(-1, png.read())
                            break
                        }
                        else -> error("Unexpected delivered PNG chunk $name")
                    }
                }
            }
            val expectedChunks = if (p3Profile == null) listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND")
                else listOf("IHDR", "iCCP", "IDAT", "IEND")
            assertEquals(expectedChunks, chunks.distinct())
            DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
                repeat(height) { y ->
                    assertEquals(0, rows.readUnsignedByte())
                    repeat(WIDTH) { x ->
                        val index = (y * WIDTH + x) * 4
                        repeat(3) { channel -> samples[index + channel] = rows.readUnsignedShort() }
                        samples[index + 3] = if (hasAlpha) rows.readUnsignedShort() else 65_535
                    }
                }
                assertEquals(-1, rows.read())
            }
        }

        fun assertSameSamples(other: DeliveryPng) = assertArrayEquals(samples, other.samples)

        fun channel(x: Int, y: Int, channel: Int): Int = samples[(y * WIDTH + x) * 4 + channel]

        fun expect(x: Int, y: Int, gray: Int, alpha: Int) = expect(x, y, gray, gray, gray, alpha)

        fun expect(x: Int, y: Int, red: Int, green: Int, blue: Int, alpha: Int) {
            assertArrayEquals("PNG16 at ($x, $y)", intArrayOf(red, green, blue, alpha),
                IntArray(4) { channel(x, y, it) })
        }
    }

    private class Tiff(bytes: ByteArray) {
        private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        private val fields: Map<Int, Int>
        private val offsets: IntArray
        private val rowsPerStrip: Int

        init {
            assertEquals(0x4949, ushort(0))
            assertEquals(42, ushort(2))
            val directory = data.getInt(4)
            fields = (0 until ushort(directory)).associate {
                val entry = directory + 2 + 12 * it
                ushort(entry) to entry
            }
            assertEquals(WIDTH, longValues(256).single())
            assertEquals(HEIGHT, longValues(257).single())
            val depths = requireNotNull(fields[258])
            assertEquals(4, data.getInt(depths + 4))
            val depthOffset = data.getInt(depths + 8)
            assertArrayEquals(intArrayOf(16, 16, 16, 16), IntArray(4) { ushort(depthOffset + 2 * it) })
            assertEquals(1, inlineShort(259))
            assertEquals(2, inlineShort(262))
            assertEquals(4, inlineShort(277))
            assertEquals(2, inlineShort(338))
            rowsPerStrip = longValues(278).single()
            assertEquals(32, rowsPerStrip)
            offsets = longValues(273)
            assertEquals(2, offsets.size)
            assertArrayEquals(intArrayOf(WIDTH * 32 * 8, WIDTH * 3 * 8), longValues(279))
            val icc = requireNotNull(fields[34_675])
            val profileOffset = data.getInt(icc + 8)
            assertTrue(data.getInt(icc + 4) >= 132)
            assertArrayEquals("acsp".encodeToByteArray(), bytes.copyOfRange(profileOffset + 36, profileOffset + 40))
        }

        fun expect(x: Int, y: Int, gray: Int, alpha: Int) {
            assertArrayEquals("pixel ($x, $y)", intArrayOf(gray, gray, gray, alpha),
                IntArray(4) { channel(x, y, it) })
        }

        fun channel(x: Int, y: Int, channel: Int): Int =
            ushort(offsets[y / rowsPerStrip] + (y % rowsPerStrip * WIDTH + x) * 8 + channel * 2)

        private fun inlineShort(tag: Int) = ushort(requireNotNull(fields[tag]) + 8)

        private fun longValues(tag: Int): IntArray {
            val entry = requireNotNull(fields[tag])
            assertEquals(4, ushort(entry + 2))
            val count = data.getInt(entry + 4)
            val at = if (count == 1) entry + 8 else data.getInt(entry + 8)
            return IntArray(count) { data.getInt(at + it * 4) }
        }

        private fun ushort(offset: Int) = data.getShort(offset).toInt() and 65_535
    }

    private fun fixturePng(
        firstGray: Int, p3Profile: ByteArray? = null, coloredPatch: Boolean = p3Profile != null,
        includeProfile: Boolean = true, patchRed: Int = 41_000, height: Int = HEIGHT, hasAlpha: Boolean = true
    ): ByteArray {
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(WIDTH)
            it.writeInt(height)
            it.write(byteArrayOf(16, (if (hasAlpha) 6 else 2).toByte(), 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DataOutputStream(DeflaterOutputStream(compressed, deflater)).use { writer ->
                for (y in 0 until height) {
                    writer.writeByte(0)
                    for (x in 0 until WIDTH) {
                        val gray = when {
                            x == 0 && y == 0 -> firstGray
                            y == 0 && x in 10..12 -> 30_000 + x - 10
                            y == 32 && x == 128 -> patchRed
                            y == 32 && x == 129 -> 65_000
                            else -> 23_000
                        }
                        writer.writeShort(gray)
                        if (coloredPatch && y == 32 && x == 128) {
                            writer.writeShort(37_000)
                            writer.writeShort(30_000)
                        } else repeat(2) { writer.writeShort(gray) }
                        if (hasAlpha) writer.writeShort(when {
                            y == 32 && x == 128 -> 32_768
                            y == 32 && x == 129 -> 0
                            else -> 65_535
                        })
                    }
                }
            }
        } finally { deflater.end() }
        return ByteArrayOutputStream().also {
            DataOutputStream(it).use { png ->
                png.write(byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10))
                chunk(png, "IHDR", header.toByteArray())
                if (includeProfile) {
                    if (p3Profile == null) {
                        chunk(png, "sRGB", byteArrayOf(0))
                    } else {
                        val profile = ByteArrayOutputStream()
                        DeflaterOutputStream(profile).use { it.write(p3Profile) }
                        chunk(png, "iCCP", "Display P3".encodeToByteArray() + byteArrayOf(0, 0) + profile.toByteArray())
                    }
                }
                chunk(png, "IDAT", compressed.toByteArray())
                chunk(png, "IEND", byteArrayOf())
            }
        }.toByteArray()
    }

    private fun chunk(output: DataOutputStream, name: String, data: ByteArray) {
        val type = name.encodeToByteArray()
        output.writeInt(data.size)
        output.write(type)
        output.write(data)
        output.writeInt(CRC32().apply { update(type); update(data) }.value.toInt())
    }

    private companion object {
        const val WIDTH = 256
        const val HEIGHT = 35
        const val PROJECT = "TIFF delivery fixture"
        const val PNG_PROJECT = "PNG delivery fixture"
        val SENTINEL = byteArrayOf(82, 51, 46, 90)
    }
}
