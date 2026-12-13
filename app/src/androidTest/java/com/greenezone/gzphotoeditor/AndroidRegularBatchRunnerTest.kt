package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.PrivacyMath
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExportCodec
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularJpegXmp
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.ui.NativeBatchFileIdentity
import com.greenezone.gzphotoeditor.ui.RegularBatchDocuments
import com.greenezone.gzphotoeditor.ui.RegularBatchRunner
import com.greenezone.gzphotoeditor.ui.RegularCatalogItemTarget
import com.greenezone.gzphotoeditor.ui.openDistinctNativeBatchReadback
import com.greenezone.gzphotoeditor.ui.openEmptyNativePng16BatchDestination
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularBatchRunnerTest {
    @Test fun freezesAndPublishesOneHundredIndependentActualMediaOutputs() = runBlocking {
        Fixture().use { fixture ->
            val sources = fixture.catalog(100)
            val docs = MediaDocuments(fixture)
            val runner = RegularBatchRunner(fixture.storage, docs)
            val start = runner.start(fixture.catalogStore, sources.targets, tree, ImageExportFormat.PNG)
            assertEquals(100, start.job.items.size)
            assertEquals(0, docs.created.size)
            val existing = (fixture.catalogStore.load() as RegularCatalogStore.Result.Ok).value
            val first = sources.targets.first()
            val newer = existing.catalog.edit(first.itemId, first.itemVersion, UUID.randomUUID(),
                EditDocument(quarterTurns = 1)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(existing.identity, newer.catalog) is RegularCatalogStore.Result.Ok)

            val completed = runner.run(start.job.jobId) {}
            assertTrue(completed.warning, RegularBatchRunner.complete(completed.job))
            assertEquals(100, docs.created.size)
            assertEquals(100, docs.created.values.toSet().size)
            assertEquals(100, docs.writeCalls)
            assertEquals(100, docs.readCalls)
            assertEquals(EditDocument(), completed.job.items.first().document())
            for ((index, item) in completed.job.items.withIndex()) {
                val output = item.outputs.single()
                val published = requireNotNull(output.publication)
                val actual = fixture.read(Uri.parse(published.destination.uri))
                assertEquals(output.stage?.bytes, published.independentlyRead)
                assertEquals(digest(actual), published.independentlyRead.sha256)
                assertEquals(actual.size.toLong(), published.independentlyRead.length)
                assertArrayEquals(expectedPixels(20 + index), decode(actual))
                assertArrayEquals(sources.sourceBytes[index], fixture.read(sources.uris[index]))
            }
            val reopened = RegularBatchRunner(fixture.storage, docs)
            val persisted = requireNotNull(reopened.active())
            assertEquals(completed.job.snapshot, persisted.job.snapshot)
            assertEquals(completed.job.snapshot, reopened.run(start.job.jobId) {}.job.snapshot)
            assertEquals(100, docs.createCalls)
            assertEquals(100, docs.writeCalls)
        }
    }

    @Test fun taggedTiffCatalogBatchReopensAndPublishesPairedNativeOutputsOnce() = verifyTaggedTiffBatch()

    @Test fun pairedNativeCatalogRightsStayFrozenAcrossReopenAndSizedOutput() =
        verifyTaggedTiffBatch(includeRights = true)

    private fun verifyTaggedTiffBatch(includeRights: Boolean = false) = runBlocking {
        Fixture().use { fixture ->
            val inputProfile = PrecisionTiff16.ColorSpace.SRGB
            val bytes = ByteArrayOutputStream().also { output ->
                PrecisionTiff16.writeLinearRgb(WIDTH, HEIGHT, output, inputProfile,
                    PrecisionWorkingProfiles.bytes(inputProfile)) { _, row ->
                    for (x in 0 until WIDTH) {
                        row[x * 3] = .5f
                        row[x * 3 + 1] = .25f
                        row[x * 3 + 2] = .125f
                    }
                }
            }.toByteArray()
            val uri = fixture.media("source-" + UUID.randomUUID() + ".tiff", bytes, "image/tiff")
            val source = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), digest(bytes),
                bytes.size.toLong(), tiff16 = RegularCatalog.Tiff16(WIDTH, HEIGHT, RegularWorkingProfile.SRGB))
            val itemId = UUID.randomUUID()
            val revisionId = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -1f))
            val imported = (RegularCatalog.empty().importOriginal(source, itemId, revisionId,
                "TIFF16 source", recipe) as RegularCatalog.Update.Accepted).catalog
            val initial = requireNotNull(imported.item(itemId))
            val rights = RegularJpegRights(creditLine = "Zoë & Studio", copyrightNotice = "© Photo\n撮影")
            val catalog = (imported.updateItem(itemId, initial.version, initial.metadata.copy(
                creditLine = rights.creditLine, copyrightNotice = rights.copyrightNotice
            )) as RegularCatalog.Update.Accepted).catalog
            val catalogItem = requireNotNull(catalog.item(itemId))
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val docs = MediaDocuments(fixture)
            var protectedWrites = 0
            var protectedReads = 0
            val protected = object : RegularBatchDocuments by docs {
                override fun writeNativePng16(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): OutputStream {
                    val destination = Uri.parse(target.uri)
                    check(destination in docs.created.values)
                    protectedWrites++
                    return openEmptyNativePng16BatchDestination(fixture.resolver, destination, originals)
                }

                override fun readNativeDelivery(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): InputStream {
                    val destination = Uri.parse(target.uri)
                    check(destination in docs.created.values)
                    protectedReads++
                    return openDistinctNativeBatchReadback(fixture.resolver, destination, originals)
                }
            }
            val runner = RegularBatchRunner(fixture.storage, protected)
            val tiffWidth = if (includeRights) WIDTH * 2 else WIDTH
            val tiffHeight = if (includeRights) HEIGHT * 2 else HEIGHT
            val tiffSettings = ExportSettings(format = ImageExportFormat.TIFF,
                customSize = if (includeRights) ExportPixelSize(tiffWidth, tiffHeight) else null)
            val start = runner.startWithSettings(fixture.catalogStore,
                listOf(RegularCatalogItemTarget(itemId, catalogItem.version, source.id, revisionId)), tree,
                listOf(ExportSettings(format = ImageExportFormat.PNG), tiffSettings),
                embedCatalogCredit = includeRights, nativePng16 = true,
                nativeTiff16Profile = PrecisionTiff16.ColorSpace.DISPLAY_P3, embedCatalogCopyright = includeRights)
            assertEquals(0, docs.createCalls)
            val frozenRights = rights.takeIf { includeRights }
            assertEquals(listOf(frozenRights, frozenRights), start.job.items.single().outputs.map { it.plan.nativeRights })
            val openedCatalog = (fixture.catalogStore.load() as RegularCatalogStore.Result.Ok).value
            val changed = (openedCatalog.catalog.updateItem(itemId, catalogItem.version,
                catalogItem.metadata.copy(creditLine = "Changed owner", copyrightNotice = null))
                as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(openedCatalog.identity, changed) is RegularCatalogStore.Result.Ok)

            val reopened = RegularBatchRunner(fixture.storage, protected)
            assertEquals(start.job.snapshot, requireNotNull(reopened.active()).job.snapshot)
            val complete = reopened.run(start.job.jobId) {}
            val retained = complete.job.items.single()
            assertTrue("Output phases: ${retained.outputs.map { it.phase }}. ${complete.warning.orEmpty()}",
                RegularBatchRunner.complete(complete.job))
            assertEquals(source, retained.source)
            assertEquals(recipe, retained.document())
            val (png, tiff) = retained.outputs
            val pngBytes = fixture.read(Uri.parse(requireNotNull(png.publication).destination.uri))
            val pngPixels = decode(pngBytes)
            for (pixel in pngPixels) {
                assertEquals(137.0, Color.red(pixel).toDouble(), 1.0)
                assertEquals(99.0, Color.green(pixel).toDouble(), 1.0)
                assertEquals(71.0, Color.blue(pixel).toDouble(), 1.0)
            }
            val delivered = fixture.read(Uri.parse(requireNotNull(tiff.publication).destination.uri))
            val frame = PrecisionTiff16Reader.Frame.read(delivered.inputStream(), cancelCheck = {})
            assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, frame.info.colorSpace)
            assertEquals(tiffWidth, frame.info.width)
            assertEquals(tiffHeight, frame.info.height)
            val tiffFile = File(fixture.storage.filesDir, "batch-native-rights.tiff").apply { writeBytes(delivered) }
            val pngPacket = PrecisionPng16.readEmbeddedXmp(pngBytes.inputStream())
            val tiffPacket = PrecisionTiff16Reader.readEmbeddedXmp(tiffFile)
            if (frozenRights != null) {
                assertEquals(frozenRights, RegularCatalogXmp.readJpegRights(requireNotNull(pngPacket).inputStream(),
                    includeCopyright = true))
                assertEquals(frozenRights, RegularCatalogXmp.readJpegRights(requireNotNull(tiffPacket).inputStream(),
                    includeCopyright = true))
            } else {
                assertNull(pngPacket)
                assertNull(tiffPacket)
            }
            assertArrayEquals(bytes, fixture.read(uri))
            assertEquals(complete.job.snapshot, reopened.run(complete.job.jobId) {}.job.snapshot)
            assertEquals(2, docs.createCalls)
            assertEquals(2, protectedWrites)
            assertEquals(2, protectedReads)
        }
    }

    @Test fun rawCatalogBatchReopensAndWritesP3PngAndSizedSrgbTiff() = runBlocking {
        Fixture().use { fixture ->
            val bayerIdentity = RegularDngTestBytes.blackDeltasIdentity
            val linearIdentity = RegularDngTestBytes.linearRawIdentity
            val bayerBytes = RegularDngTestBytes.blackDeltas()
            val linearBytes = RegularDngTestBytes.linearRaw()
            val bayerUri = fixture.media("batch-bayer.dng", bayerBytes, "image/x-adobe-dng")
            val linearUri = fixture.media("batch-linear.dng", linearBytes, "image/x-adobe-dng")
            val bayer = RegularCatalog.SourceAsset(UUID.randomUUID(), bayerUri.toString(),
                digest(bayerBytes), bayerBytes.size.toLong(),
                bayerDng = RegularCatalog.BayerDng(bayerIdentity.width, bayerIdentity.height))
            val linear = RegularCatalog.SourceAsset(UUID.randomUUID(), linearUri.toString(),
                digest(linearBytes), linearBytes.size.toLong(),
                linearDng = RegularCatalog.LinearDng(linearIdentity.width, linearIdentity.height))
            val recipe = EditDocument(grade = Grade(exposure = -1f))
            var catalog = RegularCatalog.empty()
            val targets = listOf(bayer, linear).mapIndexed { index, source ->
                val itemId = UUID.randomUUID()
                val revisionId = UUID.randomUUID()
                catalog = (catalog.importOriginal(source, itemId, revisionId, "Raw ${index + 1}", recipe)
                    as RegularCatalog.Update.Accepted).catalog
                val item = requireNotNull(catalog.item(itemId))
                RegularCatalogItemTarget(itemId, item.version, source.id, revisionId)
            }
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val docs = MediaDocuments(fixture)
            val destinations = object : RegularBatchDocuments by docs {
                override fun writeNativePng16(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): OutputStream = openEmptyNativePng16BatchDestination(fixture.resolver, Uri.parse(target.uri), originals)

                override fun readNativeDelivery(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): InputStream = openDistinctNativeBatchReadback(fixture.resolver, Uri.parse(target.uri), originals)
            }
            val runner = RegularBatchRunner(fixture.storage, destinations)
            val intent = PrecisionTiff16.ColorSpace.DISPLAY_P3
            val started = runner.startWithSettings(fixture.catalogStore, targets, tree,
                listOf(ExportSettings(format = ImageExportFormat.PNG),
                    ExportSettings(format = ImageExportFormat.TIFF, placement = ExportPlacement.FILL,
                        customSize = ExportPixelSize(9, 12))),
                displayP3Png = true, nativePng16 = true,
                nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB)
            assertEquals(0, docs.createCalls)
            val reopened = RegularBatchRunner(fixture.storage, destinations)
            assertEquals(started.job.snapshot, requireNotNull(reopened.active()).job.snapshot)
            val result = reopened.run(started.job.jobId) {}
            assertTrue(result.warning.orEmpty(), RegularBatchRunner.complete(result.job))
            assertEquals(listOf(bayer, linear), result.job.items.map { it.source })
            for ((index, item) in result.job.items.withIndex()) {
                assertEquals(recipe, item.document())
                val (png, tiff) = item.outputs
                val pngBytes = fixture.read(Uri.parse(requireNotNull(png.publication).destination.uri))
                val pngFrame = PrecisionPng16.readManaged(pngBytes.inputStream(), cancelCheck = {})
                assertEquals(intent, pngFrame.info.colorSpace)
                assertEquals(item.source.precisionIdentity()?.width, pngFrame.info.width)
                assertEquals(item.source.precisionIdentity()?.height, pngFrame.info.height)
                val channels = if (pngFrame.info.hasAlpha) 4 else 3
                val row = FloatArray(pngFrame.info.width * channels)
                pngFrame.writeLinearRow(0, row, intent) {}
                // Both sensor fixtures calibrate to D65 neutral. One EV decreases their linear values by half.
                val expectedLinear = if (index == 0) 386.0 / 894 / 2 else .125
                for (channel in 0..2) assertEquals(expectedLinear, row[channel].toDouble(), 0.00002)

                val tiffBytes = fixture.read(Uri.parse(requireNotNull(tiff.publication).destination.uri))
                val tiffFrame = PrecisionTiff16Reader.Frame.read(tiffBytes.inputStream(), cancelCheck = {})
                assertEquals(PrecisionTiff16.ColorSpace.SRGB, tiffFrame.info.colorSpace)
                assertEquals(9, tiffFrame.info.width)
                assertEquals(12, tiffFrame.info.height)
                val expectedTiff = if (index == 0) 32_898 else 25_465
                for (channel in 0..2) assertEquals(expectedTiff.toDouble(), tiffFrame.sample(4, 6, channel).toDouble(), 2.0)
            }
            assertEquals(4, docs.createCalls)
            assertEquals(result.job.snapshot, reopened.run(result.job.jobId) {}.job.snapshot)
            assertEquals(4, docs.createCalls)
            assertArrayEquals(bayerBytes, fixture.read(bayerUri))
            assertArrayEquals(linearBytes, fixture.read(linearUri))
        }
    }

    @Test fun nativePngCatalogCreditKeepsExactSamplesAndNondefaultRenderingIntent() = runBlocking {
        Fixture().use { fixture ->
            val inputBytes = ByteArrayOutputStream().also { output ->
                PrecisionPng16.writeLinearSrgb(WIDTH, HEIGHT, output, hasAlpha = true, exposureEv = 0f) { row, samples ->
                    for (x in 0 until WIDTH) {
                        val index = x * 4
                        samples[index] = .2f + x * .1f
                        samples[index + 1] = .25f + row * .25f
                        samples[index + 2] = (3.0 / 65_535.0 / 12.92).toFloat()
                        samples[index + 3] = .5f
                    }
                }
            }.toByteArray().also { bytes ->
                // After the PNG signature and IHDR, patch the one-byte sRGB rendering intent and its CRC.
                val chunk = ByteBuffer.wrap(bytes)
                assertEquals(1, chunk.getInt(33))
                assertEquals(0x73524742, chunk.getInt(37))
                bytes[41] = 2
                val crc = CRC32().apply { update(bytes, 37, 5) }
                chunk.putInt(42, crc.value.toInt())
            }
            val sourceUri = fixture.media("src-" + UUID.randomUUID() + ".png", inputBytes, "image/png")
            val source = RegularCatalog.SourceAsset(UUID.randomUUID(), sourceUri.toString(), digest(inputBytes),
                inputBytes.size.toLong(), png16Srgb = RegularCatalog.Png16Srgb(WIDTH, HEIGHT))
            val itemId = UUID.randomUUID()
            val revisionId = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -1f))
            val imported = (RegularCatalog.empty().importOriginal(source, itemId, revisionId, "Managed original", recipe)
                as RegularCatalog.Update.Accepted).catalog
            val importedItem = requireNotNull(imported.item(itemId))
            val credit = "Catalog & studio"
            val catalog = (imported.updateItem(itemId, importedItem.version, importedItem.metadata.copy(creditLine = credit))
                as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val item = requireNotNull(catalog.item(itemId))
            val docs = MediaDocuments(fixture)
            val protected = object : RegularBatchDocuments by docs {
                override fun writeNativePng16(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): OutputStream {
                    val uri = Uri.parse(target.uri)
                    check(uri in docs.created.values)
                    return openEmptyNativePng16BatchDestination(fixture.resolver, uri, originals)
                }

                override fun readNativeDelivery(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): InputStream {
                    val uri = Uri.parse(target.uri)
                    check(uri in docs.created.values)
                    return openDistinctNativeBatchReadback(fixture.resolver, uri, originals)
                }
            }
            val runner = RegularBatchRunner(fixture.storage, protected)
            suspend fun export(withCredit: Boolean): ByteArray {
                val started = runner.startWithSettings(fixture.catalogStore,
                    listOf(RegularCatalogItemTarget(itemId, item.version, source.id, revisionId)), tree,
                    listOf(ExportSettings(format = ImageExportFormat.PNG)), embedCatalogCredit = withCredit, nativePng16 = true)
                val complete = runner.run(started.job.jobId) {}
                val output = complete.job.items.single().outputs.single()
                assertTrue("Credit=$withCredit, phase=${output.phase}, failure=${output.failure}. ${complete.warning.orEmpty()}",
                    RegularBatchRunner.complete(complete.job))
                val delivered = requireNotNull(output.publication)
                return fixture.read(Uri.parse(delivered.destination.uri))
            }
            val ordinary = export(withCredit = false)
            val credited = export(withCredit = true)
            val ordinaryFrame = PrecisionPng16.read(ordinary.inputStream())
            val creditedFrame = PrecisionPng16.read(credited.inputStream())
            assertEquals(2, ordinaryFrame.info.renderingIntent)
            val sample = FloatArray(WIDTH * 4)
            ordinaryFrame.writeLinearSrgbRow(0, sample)
            assertEquals((2.0 / 65_535.0 / 12.92).toFloat(), sample[2], 0f)
            assertEquals(ordinaryFrame.info, creditedFrame.info)
            assertNull(PrecisionPng16.readEmbeddedXmp(ordinary.inputStream()))
            val packet = requireNotNull(PrecisionPng16.readEmbeddedXmp(credited.inputStream()))
            assertEquals(RegularJpegRights(creditLine = credit), RegularCatalogXmp.readJpegRights(packet.inputStream()))
            val pixelsOnly = ByteArrayOutputStream().also { creditedFrame.writePng(it, 0f) }.toByteArray()
            assertArrayEquals(ordinary, pixelsOnly)
            assertArrayEquals(inputBytes, fixture.read(sourceUri))
        }
    }

    @Test fun catalogGrayAlphaPng16BatchKeepsFrozenNativeSamplesAndPublishesOnce() = runBlocking {
        Fixture().use { fixture ->
            val input = independentlyPackedSrgbGrayAlphaPng16()
            val uri = fixture.media("gray-alpha-device-" + UUID.randomUUID() + ".png", input, "image/png")
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), digest(input),
                input.size.toLong(), png16Srgb = RegularCatalog.Png16Srgb(3, 2))
            val itemId = UUID.randomUUID()
            val revisionId = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -1f))
            val catalog = (RegularCatalog.empty().importOriginal(asset, itemId, revisionId,
                "Gray alpha original", recipe) as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)
            val item = requireNotNull(catalog.item(itemId))
            val docs = MediaDocuments(fixture)
            var nativeWrites = 0
            var nativeReadbacks = 0
            val protected = object : RegularBatchDocuments by docs {
                override fun writeNativePng16(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): OutputStream {
                    val destination = Uri.parse(target.uri)
                    check(destination in docs.created.values && originals.size == 1)
                    return openEmptyNativePng16BatchDestination(fixture.resolver, destination, originals)
                        .also { nativeWrites++ }
                }

                override fun readNativeDelivery(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ): InputStream {
                    val destination = Uri.parse(target.uri)
                    check(destination in docs.created.values && originals.size == 1)
                    return openDistinctNativeBatchReadback(fixture.resolver, destination, originals)
                        .also { nativeReadbacks++ }
                }
            }
            val runner = RegularBatchRunner(fixture.storage, protected)
            val started = runner.startWithSettings(fixture.catalogStore,
                listOf(RegularCatalogItemTarget(item.id, item.version, asset.id, item.head.id)),
                tree, listOf(ExportSettings(format = ImageExportFormat.PNG, preset = SocialPreset.ORIGINAL)),
                nativePng16 = true)
            val frozen = started.job.items.single()
            assertEquals(itemId, frozen.id)
            assertEquals(item.version, frozen.version)
            assertEquals(revisionId, frozen.revisionId)
            assertEquals(asset, frozen.source)
            assertEquals(recipe, frozen.document())
            val plan = frozen.outputs.single().plan
            assertTrue(plan.nativePng16)
            assertFalse(plan.displayP3Png)
            assertNull(plan.nativeTiff16Profile)
            assertEquals(ImageExportFormat.PNG, plan.settings.format)
            assertEquals(SocialPreset.ORIGINAL, plan.settings.preset)

            val restarted = RegularBatchRunner(fixture.storage, protected)
            assertEquals(started.job.snapshot, requireNotNull(restarted.active()).job.snapshot)
            val complete = restarted.run(started.job.jobId) {}
            val output = complete.job.items.single().outputs.single()
            assertTrue("phase=${output.phase}, failure=${output.failure}: ${complete.warning.orEmpty()}",
                RegularBatchRunner.complete(complete.job))
            assertEquals(Phase.VERIFIED, output.phase)
            assertEquals(1, output.attempts.size)
            val stage = requireNotNull(output.stage)
            val publication = requireNotNull(output.publication)
            assertEquals(RegularBatchExport.StagePixelSize(3, 2), stage.pixelSize)
            assertEquals(stage.bytes, publication.independentlyRead)
            val destination = Uri.parse(publication.destination.uri)
            assertNotEquals(uri, destination)
            val delivered = fixture.read(destination)
            assertEquals(digest(delivered), publication.independentlyRead.sha256)
            assertEquals(delivered.size.toLong(), publication.independentlyRead.length)
            assertCatalogGrayAlphaPng16MinusOneEv(delivered)
            assertArrayEquals(input, fixture.read(uri))

            assertEquals(complete.job.snapshot, restarted.run(started.job.jobId) {}.job.snapshot)
            assertEquals(1, docs.createCalls)
            assertEquals(1, nativeWrites)
            assertEquals(0, docs.writeCalls)
            assertTrue(nativeReadbacks > 0)
            assertArrayEquals(delivered, fixture.read(destination))
        }
    }

    @Test fun pairedNativeBatchFreezesFitAndFillWithLinearAlphaAndExactReadback() = runBlocking {
        Fixture().use { fixture ->
            val profile = PrecisionTiff16.ColorSpace.SRGB
            val originalBytes = ByteArrayOutputStream().also { output ->
                PrecisionTiff16.writeLinearRgb(4, 2, output, profile, PrecisionWorkingProfiles.bytes(profile),
                    hasAlpha = true) { _, row ->
                    for (x in 0 until 4) {
                        val at = x * 4
                        row[at] = if (x < 2) 1f else 0f
                        row[at + 1] = if (x < 2) 0f else 1f
                        row[at + 2] = 0f
                        row[at + 3] = if (x < 2) .5f else 0f
                    }
                }
            }.toByteArray()
            val uri = fixture.media("sizing-source.tiff", originalBytes, "image/tiff")
            val source = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), digest(originalBytes),
                originalBytes.size.toLong(), tiff16 = RegularCatalog.Tiff16(4, 2, RegularWorkingProfile.SRGB))
            val itemId = UUID.randomUUID()
            val revision = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -1f))
            val catalog = (RegularCatalog.empty().importOriginal(source, itemId, revision, "Sizing source", recipe)
                as RegularCatalog.Update.Accepted).catalog
            assertTrue(fixture.catalogStore.commit(null, catalog) is RegularCatalogStore.Result.Ok)

            val documents = MediaDocuments(fixture)
            val protected = object : RegularBatchDocuments by documents {
                override fun writeNativePng16(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ) = openEmptyNativePng16BatchDestination(fixture.resolver, Uri.parse(target.uri), originals)

                override fun readNativeDelivery(
                    target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
                ) = openDistinctNativeBatchReadback(fixture.resolver, Uri.parse(target.uri), originals)
            }
            val preset = SocialPreset.INSTAGRAM_SQUARE
            val delivery = listOf(
                ExportSettings(format = ImageExportFormat.PNG, preset = preset,
                    placement = ExportPlacement.FIT, background = ExportBackground.TRANSPARENT),
                ExportSettings(format = ImageExportFormat.TIFF, preset = preset,
                    placement = ExportPlacement.FILL, background = ExportBackground.WHITE)
            )
            val runner = RegularBatchRunner(fixture.storage, protected)
            val started = runner.startWithSettings(fixture.catalogStore,
                listOf(RegularCatalogItemTarget(itemId, 1, source.id, revision)), tree, delivery,
                nativePng16 = true, nativeTiff16Profile = profile)
            val journal = ByteArrayOutputStream().also { RegularBatchExportCodec.write(started.job, it) }.toByteArray()
            assertEquals(16, journal[5].toInt())
            assertEquals(14, journal[6].toInt())
            assertEquals(started.job.snapshot, RegularBatchExportCodec.read(journal.inputStream()).job.snapshot)
            val reopened = RegularBatchRunner(fixture.storage, protected)
            assertEquals(started.job.snapshot, requireNotNull(reopened.active()).job.snapshot)

            val completed = reopened.run(started.job.jobId) {}
            assertTrue(completed.warning.orEmpty(), RegularBatchRunner.complete(completed.job))
            val retained = completed.job.items.single()
            assertEquals(source, retained.source)
            assertEquals(recipe, retained.document())
            assertEquals(delivery, retained.outputs.map { it.plan.settings })
            val (fit, fill) = retained.outputs
            val expectedSize = RegularBatchExport.StagePixelSize(preset.width, preset.height)
            assertEquals(expectedSize, fit.stage?.pixelSize)
            assertEquals(expectedSize, fill.stage?.pixelSize)
            val pngBytes = fixture.read(Uri.parse(requireNotNull(fit.publication).destination.uri))
            val tiffBytes = fixture.read(Uri.parse(requireNotNull(fill.publication).destination.uri))
            val png = PrecisionPng16.read(pngBytes.inputStream())
            val tiff = PrecisionTiff16Reader.read(tiffBytes.inputStream())
            assertEquals(preset.width to preset.height, png.info.width to png.info.height)
            assertEquals(preset.width to preset.height, tiff.info.width to tiff.info.height)
            assertTrue(png.info.hasAlpha)
            assertFalse(tiff.info.hasAlpha)
            assertEquals(profile, tiff.info.colorSpace)
            val x = preset.width / 2
            val inputAlpha = 32768.0 / 65535.0
            val pngRow = FloatArray(preset.width * 4)
            png.writeLinearSrgbRow(0, pngRow)
            assertEquals(0f, pngRow[x * 4 + 3], 0f)
            png.writeLinearSrgbRow(preset.height / 2, pngRow)
            val fitCoverage = inputAlpha * (.5 - 2.0 / preset.width)
            assertEquals(fitCoverage, pngRow[x * 4 + 3].toDouble(), .00003)
            assertEquals(.5, pngRow[x * 4].toDouble(), .00003)
            assertEquals(0f, pngRow[x * 4 + 1], 0f)

            val tiffRow = FloatArray(preset.width * 3)
            tiff.writeLinearRgbRow(0, tiffRow)
            val fillCoverage = inputAlpha * (.5 - 1.0 / preset.width)
            assertEquals(1.0 - fillCoverage / 2, tiffRow[x * 3].toDouble(), .00003)
            assertEquals(1.0 - fillCoverage, tiffRow[x * 3 + 1].toDouble(), .00003)
            assertEquals(1.0 - fillCoverage, tiffRow[x * 3 + 2].toDouble(), .00003)
            assertEquals(digest(pngBytes), fit.publication?.independentlyRead?.sha256)
            assertEquals(digest(tiffBytes), fill.publication?.independentlyRead?.sha256)
            assertArrayEquals(originalBytes, fixture.read(uri))
            assertEquals(completed.job.snapshot, reopened.run(started.job.jobId) {}.job.snapshot)
            assertEquals(2, documents.createCalls)
        }
    }

    @Test fun oneFrozenJobPublishesRealPngAndJpegWithoutRepeatingTheCompletedSibling() = runBlocking {
        Fixture().use { fixture ->
            val input = fixture.catalog(1)
            val docs = MediaDocuments(fixture)
            var holdJpeg = true
            val delayed = object : RegularBatchDocuments by docs {
                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    if (holdJpeg && plan.settings.format == ImageExportFormat.JPEG) {
                        throw IOException("JPEG folder create temporarily unavailable.")
                    }
                    return docs.create(plan, beforeCreate)
                }
            }
            val runner = RegularBatchRunner(fixture.storage, delayed)
            val formats = listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG)
            for (invalid in listOf(emptyList(), listOf(ImageExportFormat.PNG, ImageExportFormat.PNG),
                listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF, ImageExportFormat.PDF))) {
                val failure = runCatching { runner.start(fixture.catalogStore, input.targets, tree, invalid) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
            }
            assertEquals(0, docs.scopeClaims)
            assertNull(runner.active())

            val started = runner.start(fixture.catalogStore, input.targets, tree, formats)
            val item = started.job.items.single()
            val (png, jpeg) = item.outputs
            assertEquals(formats, item.outputs.map { it.plan.settings.format })
            assertEquals(setOf(tree.toString()), item.outputs.map { it.plan.scopeUri }.toSet())
            assertEquals(setOf("image/png", "image/jpeg"), item.outputs.map { it.plan.mime }.toSet())
            assertEquals(2, item.outputs.map { it.plan.fileName }.toSet().size)
            assertTrue(png.plan.fileName.endsWith(".png"))
            assertTrue(jpeg.plan.fileName.endsWith(".jpg"))
            assertEquals(1, docs.scopeClaims)
            assertEquals(0, docs.createCalls)

            val paused = runner.run(started.job.jobId) {}
            assertEquals(Phase.VERIFIED, paused.job.output(png.plan.id)?.phase)
            assertEquals(Phase.STAGED, paused.job.output(jpeg.plan.id)?.phase)
            assertTrue(paused.unresolvedCreations.isEmpty())
            val pngUri = requireNotNull(docs.created[png.plan.id])
            val pngBytes = fixture.read(pngUri)
            assertEquals("image/png", fixture.resolver.getType(pngUri))
            assertArrayEquals(expectedPixels(20), decode(pngBytes))
            assertEquals(1, docs.createCalls)
            assertEquals(1, docs.writeCalls)

            holdJpeg = false
            val reopened = RegularBatchRunner(fixture.storage, delayed)
            assertEquals(paused.job.snapshot, requireNotNull(reopened.active()).job.snapshot)
            val finished = reopened.run(started.job.jobId) {}
            assertTrue(RegularBatchRunner.complete(finished.job))
            assertEquals(paused.job.output(png.plan.id), finished.job.output(png.plan.id))
            assertArrayEquals(pngBytes, fixture.read(pngUri))
            val jpegUri = requireNotNull(docs.created[jpeg.plan.id])
            assertNotEquals(pngUri, jpegUri)
            assertEquals("image/jpeg", fixture.resolver.getType(jpegUri))
            val jpegBytes = fixture.read(jpegUri)
            assertArrayEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte()), jpegBytes.copyOfRange(0, 2))
            assertArrayEquals(byteArrayOf(0xff.toByte(), 0xd9.toByte()), jpegBytes.takeLast(2).toByteArray())
            val pixels = decode(jpegBytes)
            val expected = expectedPixels(20)
            for (i in expected.indices) {
                assertEquals(255, Color.alpha(pixels[i]))
                assertEquals(Color.red(expected[i]).toDouble(), Color.red(pixels[i]).toDouble(), 8.0)
                assertEquals(Color.green(expected[i]).toDouble(), Color.green(pixels[i]).toDouble(), 8.0)
                assertEquals(Color.blue(expected[i]).toDouble(), Color.blue(pixels[i]).toDouble(), 8.0)
            }
            val receipt = requireNotNull(finished.job.output(jpeg.plan.id)?.publication)
            assertEquals(digest(jpegBytes), receipt.independentlyRead.sha256)
            assertEquals(jpegBytes.size.toLong(), receipt.independentlyRead.length)
            assertArrayEquals(input.sourceBytes.single(), fixture.read(input.uris.single()))
            assertEquals(finished.job.snapshot, reopened.run(started.job.jobId) {}.job.snapshot)
            assertEquals(2, docs.createCalls)
            assertEquals(2, docs.writeCalls)
        }
    }

    @Test fun frozenCatalogBatchPngKeepsAnchoredPrivacyAndStripsSourceText() = runBlocking {
        Fixture().use { fixture ->
            val authored = EditDocument(privacy = listOf(PrivacyEdit(kind = PrivacyKind.BLACK_BAR, centerX = .25f)))
            val frozenDocument = PrivacyMath.retainAuthoringGeometry(authored, authored.copy(mirrored = true))
            assertNotNull(frozenDocument.privacy.single().authoringGeometry)
            val description = "Unpublished source location 4BA7"
            val originalBytes = privacySourcePng(description)
            assertTrue(originalBytes.toString(Charsets.ISO_8859_1).contains("Description\u0000$description"))
            val originalUri = fixture.media("privacy-source.png", originalBytes)
            val source = RegularCatalog.SourceAsset(
                UUID.randomUUID(), originalUri.toString(), digest(originalBytes), originalBytes.size.toLong()
            )
            val itemId = UUID.randomUUID()
            val frozenRevisionId = UUID.randomUUID()
            val catalog = (RegularCatalog.empty().importOriginal(
                source, itemId, frozenRevisionId, "Privacy batch", frozenDocument
            ) as RegularCatalog.Update.Accepted).catalog
            val initial = (fixture.catalogStore.commit(null, catalog) as RegularCatalogStore.Result.Ok).value
            val previousItem = requireNotNull(initial.catalog.item(itemId))
            val selection = RegularCatalogItemTarget(itemId, previousItem.version, source.id, frozenRevisionId)
            val docs = MediaDocuments(fixture)
            val started = RegularBatchRunner(fixture.storage, docs)
                .start(fixture.catalogStore, listOf(selection), tree, ImageExportFormat.PNG)
            val frozenItem = started.job.items.single()
            val planned = frozenItem.outputs.single()
            assertEquals(Phase.PLANNED, planned.phase)
            assertEquals(frozenRevisionId, frozenItem.revisionId)
            assertEquals(previousItem.head.recipe, frozenItem.recipe)
            assertEquals(frozenDocument, frozenItem.document())
            assertEquals(source, frozenItem.source)
            assertEquals(RegularBatchExport.Rendering.REGULAR_SRGB_STRIP_INPUT_METADATA_V1, started.job.snapshot.rendering)
            assertEquals(0, docs.createCalls)

            val currentRevisionId = UUID.randomUUID()
            val currentDocument = frozenDocument.copy(privacy = emptyList())
            val edited = (initial.catalog.edit(itemId, previousItem.version, currentRevisionId, currentDocument)
                as RegularCatalog.Update.Accepted).catalog
            val current = (fixture.catalogStore.commit(initial.identity, edited) as RegularCatalogStore.Result.Ok).value
            val currentItem = requireNotNull(current.catalog.item(itemId))
            assertEquals(currentRevisionId, currentItem.head.id)
            assertEquals(currentDocument, currentItem.head.document())
            assertNotEquals(frozenItem.recipe, currentItem.head.recipe)

            val reopened = RegularBatchRunner(fixture.storage, docs)
            assertEquals(started.job.snapshot, requireNotNull(reopened.active()).job.snapshot)
            val completed = reopened.run(started.job.jobId) {}
            assertTrue(completed.warning, RegularBatchRunner.complete(completed.job))
            val deliveredItem = completed.job.items.single()
            val output = deliveredItem.outputs.single()
            assertEquals(frozenRevisionId, deliveredItem.revisionId)
            assertEquals(previousItem.head.recipe, deliveredItem.recipe)
            assertEquals(planned.plan, output.plan)
            assertEquals(Phase.VERIFIED, output.phase)
            val publication = requireNotNull(output.publication)
            assertEquals(output.attempts.single().id, publication.attemptId)
            val outputUri = Uri.parse(publication.destination.uri)
            assertEquals(mapOf(planned.plan.id to outputUri), docs.created)
            assertNotEquals(originalUri, outputUri)
            assertEquals("image/png", fixture.resolver.getType(outputUri))

            val bytes = fixture.read(outputUri)
            assertEquals(RegularBatchExport.Bytes(digest(bytes), bytes.size.toLong()), publication.independentlyRead)
            val metadataChunks = pngChunkLabels(bytes).intersect(setOf("tEXt", "zTXt", "iTXt", "eXIf"))
            assertTrue("Unexpected PNG metadata chunks $metadataChunks", metadataChunks.isEmpty())
            assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(description))
            val width = PrivacyCoverFixture.width
            val height = PrivacyCoverFixture.height
            val pixels = IntArray(width * height)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(width, bitmap.width)
                assertEquals(height, bitmap.height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            } finally {
                bitmap.recycle()
            }
            val expected = IntArray(width * height) { index ->
                PrivacyCoverFixture.pixel(width - 1 - index % width, index / width, covered = true)
            }
            assertArrayEquals(expected, pixels)

            assertEquals(completed.job.snapshot, reopened.run(started.job.jobId) {}.job.snapshot)
            assertEquals(1, docs.createCalls)
            assertEquals(1, docs.writeCalls)
            assertEquals(1, docs.readCalls)
            assertArrayEquals(originalBytes, fixture.read(originalUri))
        }
    }

    @Test fun catalogJpegCopyrightIsOptInAndFrozenAcrossJournalReopen() = runBlocking {
        Fixture().use { fixture ->
            val notice = "© Zoë & Photo — 撮影\n\t" + "&".repeat(1800)
            val credit = "Studio & team"
            val input = fixture.catalog(1, copyright = notice, credit = credit)
            val docs = MediaDocuments(fixture)
            val runner = RegularBatchRunner(fixture.storage, docs)
            val jpegSettings = ExportSettings(format = ImageExportFormat.JPEG)
            val started = runner.startWithSettings(fixture.catalogStore, input.targets, tree,
                listOf(ExportSettings(format = ImageExportFormat.PNG), jpegSettings),
                embedCatalogCopyright = true, displayP3Png = true)
            val (png, jpeg) = started.job.items.single().outputs
            assertNull(png.plan.jpegCopyrightNotice)
            assertTrue(png.plan.displayP3Png)
            assertEquals(notice, jpeg.plan.jpegCopyrightNotice)
            assertNull(jpeg.plan.jpegCreditLine)

            val loaded = (fixture.catalogStore.load() as RegularCatalogStore.Result.Ok).value
            val original = requireNotNull(loaded.catalog.item(input.targets.single().itemId))
            val changed = (loaded.catalog.updateItem(original.id, original.version,
                original.metadata.copy(copyrightNotice = "Replacement notice")) as RegularCatalog.Update.Accepted).catalog
            val changedItem = requireNotNull(changed.item(original.id))
            assertTrue(fixture.catalogStore.commit(loaded.identity, changed) is RegularCatalogStore.Result.Ok)

            val reopened = RegularBatchRunner(fixture.storage, docs)
            assertEquals(started.job.snapshot, requireNotNull(reopened.active()).job.snapshot)
            val completed = reopened.run(started.job.jobId) {}
            assertTrue(RegularBatchRunner.complete(completed.job))
            val jpegBytes = fixture.read(requireNotNull(docs.created[jpeg.plan.id]))
            val jpegXmp = requireNotNull(RegularJpegXmp.read(jpegBytes.inputStream()))
            assertEquals(RegularJpegRights(copyrightNotice = notice),
                RegularCatalogXmp.readJpegRights(jpegXmp.inputStream(), includeCopyright = true))
            assertEquals(notice, RegularCatalogXmp.read(jpegXmp.inputStream()).copyrightNotice)
            val pngBytes = fixture.read(requireNotNull(docs.created[png.plan.id]))
            assertFalse(pngBytes.toString(Charsets.ISO_8859_1).contains("dc:rights"))
            assertArrayEquals(input.sourceBytes.single(), fixture.read(input.uris.single()))

            val changedTarget = RegularCatalogItemTarget(changedItem.id, changedItem.version,
                changedItem.sourceAssetId, changedItem.head.id)
            val creditOnly = reopened.startWithSettings(fixture.catalogStore, listOf(changedTarget), tree,
                listOf(jpegSettings), embedCatalogCredit = true)
            val output = creditOnly.job.items.single().outputs.single()
            assertNull(output.plan.jpegCopyrightNotice)
            assertEquals(credit, output.plan.jpegCreditLine)
            assertTrue(RegularBatchRunner.complete(reopened.run(creditOnly.job.jobId) {}.job))
            val creditBytes = fixture.read(requireNotNull(docs.created[output.plan.id]))
            val creditXmp = requireNotNull(RegularJpegXmp.read(creditBytes.inputStream()))
            assertEquals(RegularJpegRights(creditLine = credit),
                RegularCatalogXmp.readJpegRights(creditXmp.inputStream(), includeCopyright = true))
            assertEquals(3, docs.writeCalls)
        }
    }

    @Test fun changedSameLengthSourceNeverOpensADestinationAndSafePreparationCanRetry() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1)
            val docs = MediaDocuments(fixture)
            val runner = RegularBatchRunner(fixture.storage, docs)
            val start = runner.start(fixture.catalogStore, inputs.targets, tree, ImageExportFormat.PNG)
            val output = start.job.items.single().outputs.single().plan.id
            val oldBytes = inputs.sourceBytes.single()
            val substitution = png(76)
            assertEquals(oldBytes.size, substitution.size)
            assertNotEquals(digest(oldBytes), digest(substitution))
            fixture.replace(inputs.uris.single(), substitution)

            val rejected = runner.run(start.job.jobId) {}
            assertEquals(RegularBatchExport.Failure.SOURCE_CHANGED, rejected.job.output(output)?.failure)
            assertEquals(Phase.FAILED, rejected.job.output(output)?.phase)
            assertEquals(0, docs.createCalls)
            assertEquals(0, docs.writeCalls)
            assertArrayEquals(substitution, fixture.read(inputs.uris.single()))

            fixture.replace(inputs.uris.single(), oldBytes)
            val resumed = RegularBatchRunner(fixture.storage, docs)
            assertEquals(Phase.PLANNED, resumed.retryPreparation(start.job.jobId, output).job.output(output)?.phase)
            val done = resumed.run(start.job.jobId) {}
            assertTrue(RegularBatchRunner.complete(done.job))
            assertArrayEquals(expectedPixels(20), decode(fixture.read(docs.created.values.single())))
            assertArrayEquals(oldBytes, fixture.read(inputs.uris.single()))
        }
    }

    @Test fun lostAndCorruptUnpublishedStagesReplayOnlyTheFrozenSourceAndKeepPriorPublications() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(3)
            val docs = MediaDocuments(fixture)
            var blocked = emptySet<UUID>()
            val delayed = object : RegularBatchDocuments by docs {
                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    // Stop before the durable create marker or any provider call.
                    if (plan.id in blocked) throw IOException("Folder temporarily unavailable before create.")
                    return docs.create(plan, beforeCreate)
                }
            }
            val runner = RegularBatchRunner(fixture.storage, delayed)
            val start = runner.start(fixture.catalogStore, inputs.targets, tree, ImageExportFormat.PNG)
            val (completedId, corruptId, missingId) = start.job.items.map { it.outputs.single().plan.id }
            blocked = setOf(corruptId, missingId)
            val parked = runner.run(start.job.jobId) {}
            assertEquals(Phase.VERIFIED, parked.job.output(completedId)?.phase)
            assertEquals(Phase.STAGED, parked.job.output(corruptId)?.phase)
            assertEquals(Phase.STAGED, parked.job.output(missingId)?.phase)
            assertTrue(parked.unresolvedCreations.isEmpty())
            assertEquals(1, docs.createCalls)
            assertEquals(1, docs.writeCalls)
            val completedUri = requireNotNull(docs.created[completedId])
            val completedBytes = fixture.read(completedUri)
            val corrupt = requireNotNull(parked.job.output(corruptId)?.stage)
            val missing = requireNotNull(parked.job.output(missingId)?.stage)
            val corruptFile = fixture.stage(start.job.jobId, corrupt)
            val priorBytes = corruptFile.readBytes()
            corruptFile.writeBytes(priorBytes.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() })
            assertEquals(priorBytes.size.toLong(), corruptFile.length())
            assertTrue(fixture.stage(start.job.jobId, missing).delete())

            val previous = (fixture.catalogStore.load() as RegularCatalogStore.Result.Ok).value
            val target = inputs.targets[1]
            val newer = previous.catalog.edit(target.itemId, target.itemVersion, UUID.randomUUID(),
                EditDocument(quarterTurns = 1)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(previous.identity, newer.catalog) is RegularCatalogStore.Result.Ok)
            val replacement = png(89)
            assertEquals(inputs.sourceBytes[2].size, replacement.size)
            fixture.replace(inputs.uris[2], replacement)
            blocked = emptySet()
            val resumed = RegularBatchRunner(fixture.storage, delayed)
            assertEquals(parked.job.snapshot, requireNotNull(resumed.active()).job.snapshot)
            val replay = resumed.run(start.job.jobId) {}
            assertEquals(parked.job.output(completedId), replay.job.output(completedId))
            assertArrayEquals(completedBytes, fixture.read(completedUri))
            val rebuilt = requireNotNull(replay.job.output(corruptId))
            assertEquals(Phase.VERIFIED, rebuilt.phase)
            assertNotEquals(corrupt.id, rebuilt.stage?.id)
            assertEquals(corrupt.bytes, rebuilt.stage?.bytes)
            assertEquals(EditDocument(), replay.job.items[1].document())
            assertArrayEquals(expectedPixels(21), decode(fixture.read(requireNotNull(docs.created[corruptId]))))
            assertEquals(Phase.FAILED, replay.job.output(missingId)?.phase)
            assertEquals(RegularBatchExport.Failure.SOURCE_CHANGED, replay.job.output(missingId)?.failure)
            assertNull(docs.created[missingId])
            assertEquals(2, docs.createCalls)
            assertEquals(2, docs.writeCalls)

            fixture.replace(inputs.uris[2], inputs.sourceBytes[2])
            resumed.retryPreparation(start.job.jobId, missingId)
            val all = resumed.run(start.job.jobId) {}
            assertTrue(RegularBatchRunner.complete(all.job))
            assertArrayEquals(expectedPixels(22), decode(fixture.read(requireNotNull(docs.created[missingId]))))
            for (i in inputs.uris.indices) assertArrayEquals(inputs.sourceBytes[i], fixture.read(inputs.uris[i]))
            assertEquals(all.job.snapshot, resumed.run(start.job.jobId) {}.job.snapshot)
            assertEquals(3, docs.createCalls)
            assertEquals(3, docs.writeCalls)
        }
    }

    @Test fun ordinaryBmpAndTiffPublishTheChosenOpaqueCanvasAndKeepTheOriginal() = runBlocking {
        Fixture().use { fixture ->
            val input = fixture.catalog(1)
            val docs = MediaDocuments(fixture)
            val runner = RegularBatchRunner(fixture.storage, docs)
            val formats = listOf(ImageExportFormat.BMP, ImageExportFormat.TIFF)
            val settings = formats.map { format ->
                ExportSettings(format = format, customSize = ExportPixelSize(6, 8),
                    placement = ExportPlacement.FIT, background = ExportBackground.WHITE)
            }
            val plan = runner.startWithSettings(fixture.catalogStore, input.targets, tree, settings).job
            val result = runner.run(plan.jobId) {}.job
            val (bmp, tiff) = result.items.single().outputs
            assertEquals(settings, listOf(bmp.plan.settings, tiff.plan.settings))
            for (output in listOf(bmp, tiff)) {
                assertEquals(Phase.VERIFIED, output.phase)
                assertEquals(RegularBatchExport.StagePixelSize(6, 8), output.stage?.pixelSize)
                assertEquals(output.stage?.bytes, output.publication?.independentlyRead)
            }
            val bmpBytes = fixture.read(requireNotNull(docs.created[bmp.plan.id]))
            val bm = ByteBuffer.wrap(bmpBytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x4d42, bm.getShort(0).toInt())
            assertEquals(24, bm.getShort(28).toInt())
            assertEquals(6, bm.getInt(18))
            assertEquals(8, bm.getInt(22))
            val pixels = bm.getInt(10)
            val pitch = 20
            assertEquals(0xff, bmpBytes[pixels].toInt() and 255)
            assertEquals(expectedPixels(20)[0] and 255, bmpBytes[pixels + 5 * pitch].toInt() and 255)

            val tiffBytes = fixture.read(requireNotNull(docs.created[tiff.plan.id]))
            val tf = ByteBuffer.wrap(tiffBytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x002a4949, tf.getInt(0))
            val directory = tf.getInt(4)
            val tags = (0 until tf.getShort(directory).toInt()).associate { index ->
                val position = directory + 2 + index * 12
                (tf.getShort(position).toInt() and 65_535) to tf.getInt(position + 8)
            }
            assertEquals(6, tags.getValue(256))
            assertEquals(8, tags.getValue(257))
            assertEquals(3, tags.getValue(277))
            assertEquals(8, tf.getShort(tags.getValue(258)).toInt())
            val strip = tags.getValue(273)
            assertArrayEquals(byteArrayOf(-1, -1, -1), tiffBytes.copyOfRange(strip, strip + 3))
            val start = strip + 2 * 6 * 3
            assertArrayEquals(byteArrayOf(20, 44, 73), tiffBytes.copyOfRange(start, start + 3))
            assertEquals(result.snapshot, RegularBatchRunner(fixture.storage, docs).run(plan.jobId) {}.job.snapshot)
            assertEquals(2, docs.createCalls)
            assertEquals(2, docs.writeCalls)
            assertArrayEquals(input.sourceBytes.single(), fixture.read(input.uris.single()))
        }
    }

    @Test fun restoredSizeReceiptIsCheckedBeforeProviderCreateAndReadbackAcknowledgement() = runBlocking {
        verifyRestoredSizeReceipt(ImageExportFormat.PNG)
    }

    @Test fun originalPdfUsesThePrintablePageAndReconcilesWithoutRewritingIt() = runBlocking {
        verifyRestoredSizeReceipt(ImageExportFormat.PDF)
    }

    private suspend fun verifyRestoredSizeReceipt(format: ImageExportFormat) {
        Fixture().use { fixture ->
            val pdf = format == ImageExportFormat.PDF
            val sources = if (pdf) fixture.catalog(1) {
                val bitmap = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.rgb(31, 73, 129))
                    ByteArrayOutputStream().use { output ->
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                        output.toByteArray()
                    }
                } finally {
                    bitmap.recycle()
                }
            } else fixture.catalog(1)
            val expected = if (pdf) RegularBatchExport.StagePixelSize(1440, 900)
                else RegularBatchExport.StagePixelSize(3, 2)
            val documents = MediaDocuments(fixture, obstructReadAfterWrite = true)
            var canCreate = false
            val held = object : RegularBatchDocuments by documents {
                override fun create(
                    plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
                ): RegularBatchExport.Destination {
                    if (!canCreate) throw IOException("The fixture held before destination creation.")
                    return documents.create(plan, beforeCreate)
                }
            }
            val starting = RegularBatchRunner(fixture.storage, held)
            val plan = starting.start(fixture.catalogStore, sources.targets, tree, format).job
            val journalPath = File(fixture.storage.filesDir,
                "${RegularBatchExportStore.DIRECTORY_NAME}/${plan.jobId}/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")
            val paused = starting.run(plan.jobId) {}.job
            val outputId = paused.items.single().outputs.single().plan.id
            val priorStage = requireNotNull(paused.output(outputId)?.stage)
            assertEquals(expected, priorStage.pixelSize)
            val legitimateStage = journalPath.readBytes()

            fun installIncorrectReceipt(job: RegularBatchExport) {
                val item = job.items.single()
                val output = item.outputs.single()
                val incorrect = priorStage.copy(pixelSize = expected.copy(width = expected.width + 1))
                val changed = item.copy(outputs = listOf(output.copy(stage = incorrect)))
                val resealed = RegularBatchExport.adopt(job.snapshot.copy(items = listOf(changed)))
                journalPath.outputStream().use { RegularBatchExportCodec.write(resealed, it) }
            }

            installIncorrectReceipt(paused)
            canCreate = true
            val resumed = RegularBatchRunner(fixture.storage, held)
            val blocked = resumed.run(plan.jobId) {}
            assertTrue(blocked.warning.orEmpty().contains("dimensions do not match"))
            assertEquals(Phase.STAGED, blocked.job.output(outputId)?.phase)
            assertEquals(0, documents.createCalls)
            assertEquals(0, documents.writeCalls)
            assertTrue(fixture.stage(plan.jobId, priorStage).exists())

            journalPath.writeBytes(legitimateStage)
            val uncertain = resumed.run(plan.jobId) {}.job
            val written = requireNotNull(uncertain.output(outputId))
            assertEquals(Phase.UNCERTAIN, written.phase)
            val destination = requireNotNull(documents.created[outputId])
            val publishedBytes = fixture.read(destination)
            val legitimateUncertain = journalPath.readBytes()
            installIncorrectReceipt(uncertain)
            val attempt = requireNotNull(written.currentAttempt)
            val rejected = runCatching {
                resumed.reconcile(plan.jobId, uncertain.revision, outputId, attempt.id)
            }.exceptionOrNull()
            assertTrue(rejected is IOException && rejected.message.orEmpty().contains("dimensions do not match"))
            assertEquals(Phase.UNCERTAIN, resumed.active()?.job?.output(outputId)?.phase)
            assertArrayEquals(publishedBytes, fixture.read(destination))

            journalPath.writeBytes(legitimateUncertain)
            val recovered = resumed.reconcile(plan.jobId, uncertain.revision, outputId, attempt.id)
            assertEquals(Phase.VERIFIED, recovered.job.output(outputId)?.phase)
            assertEquals(priorStage, recovered.job.output(outputId)?.stage)
            assertEquals(1, documents.createCalls)
            assertEquals(1, documents.writeCalls)
            if (pdf) {
                val descriptor = requireNotNull(fixture.resolver.openFileDescriptor(destination, "r"))
                PdfRenderer(descriptor).use { renderer ->
                    assertEquals(1, renderer.pageCount)
                    renderer.openPage(0).use { page ->
                        assertEquals(expected.width, page.width)
                        assertEquals(expected.height, page.height)
                    }
                }
            } else {
                assertArrayEquals(expectedPixels(20), decode(publishedBytes))
            }
            assertArrayEquals(sources.sourceBytes.single(), fixture.read(sources.uris.single()))
        }
    }

    @Test fun uncertainWriteReconcilesByActualReadbackAndUnknownCreateIsNeverRepeated() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(2)
            val docs = MediaDocuments(fixture, obstructReadAfterWrite = true, loseSecondCreateResponse = true)
            val runner = RegularBatchRunner(fixture.storage, docs)
            val start = runner.start(fixture.catalogStore, inputs.targets, tree, ImageExportFormat.PNG)
            val (first, second) = start.job.items.map { it.outputs.single().plan.id }

            val paused = runner.run(start.job.jobId) {}
            assertEquals(Phase.UNCERTAIN, paused.job.output(first)?.phase)
            assertEquals(1, paused.job.output(first)?.attempts?.size)
            assertEquals(Phase.STAGED, paused.job.output(second)?.phase)
            assertEquals(setOf(second), paused.unresolvedCreations)
            assertEquals(2, docs.createCalls)
            assertEquals(1, docs.writeCalls)
            val unconfirmedStage = requireNotNull(paused.job.output(second)?.stage)
            assertTrue(fixture.stage(start.job.jobId, unconfirmedStage).delete())

            val reopened = RegularBatchRunner(fixture.storage, docs)
            val read = requireNotNull(reopened.active())
            assertEquals(paused.job.snapshot, read.job.snapshot)
            assertEquals(paused.unresolvedCreations, read.unresolvedCreations)
            assertEquals(paused.job.snapshot, reopened.run(start.job.jobId) {}.job.snapshot)
            assertEquals(2, docs.createCalls)
            assertEquals(1, docs.writeCalls)

            val firstAttempt = requireNotNull(read.job.output(first)?.currentAttempt)
            val verified = reopened.reconcile(start.job.jobId, read.job.revision, first, firstAttempt.id)
            val receipt = requireNotNull(verified.job.output(first)?.publication)
            assertEquals(Phase.VERIFIED, verified.job.output(first)?.phase)
            assertArrayEquals(expectedPixels(20), decode(fixture.read(Uri.parse(receipt.destination.uri))))
            assertEquals(setOf(second), verified.unresolvedCreations)
            assertEquals(2, docs.createCalls)
            assertEquals(1, docs.writeCalls)
            assertArrayEquals(byteArrayOf(), fixture.read(docs.created.values.last()))
        }
    }

    @Test fun aFolderWithoutPersistentAccessDoesNotCreateAJobOrDestination() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(1)
            val docs = MediaDocuments(fixture)
            val denied = object : RegularBatchDocuments by docs {
                override fun persistScope(tree: Uri) {
                    throw IOException("This folder cannot grant durable read and write access.")
                }
            }
            val runner = RegularBatchRunner(fixture.storage, denied)
            val failure = runCatching {
                runner.start(fixture.catalogStore, inputs.targets, tree, ImageExportFormat.PNG)
            }.exceptionOrNull()
            assertEquals("This folder cannot grant durable read and write access.", failure?.message)
            assertNull(runner.active())
            assertEquals(0, docs.createCalls)
            assertArrayEquals(inputs.sourceBytes.single(), fixture.read(inputs.uris.single()))
        }
    }

    internal class MediaDocuments(
        private val fixture: Fixture,
        private var obstructReadAfterWrite: Boolean = false,
        private val loseSecondCreateResponse: Boolean = false
    ) : RegularBatchDocuments {
        val created = linkedMapOf<UUID, Uri>()
        var createCalls = 0
            private set
        @Volatile var writeCalls = 0
            private set
        var readCalls = 0
            private set
        var scopeClaims = 0
            private set

        override fun persistScope(tree: Uri) {
            requireScope(tree)
            scopeClaims++
        }

        override fun requireScope(tree: Uri) {
            check(tree.authority == "media" && tree.pathSegments.firstOrNull() == "tree")
        }

        override fun create(
            plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
        ): RegularBatchExport.Destination {
            beforeCreate()
            createCalls++
            val uri = fixture.media(plan.fileName, byteArrayOf(), plan.mime)
            check(created.put(plan.id, uri) == null)
            if (loseSecondCreateResponse && createCalls == 2) throw IOException("Provider create result was lost.")
            return RegularBatchExport.Destination(plan.scopeUri, uri.toString(), "media:" + uri.lastPathSegment)
        }

        override fun write(target: RegularBatchExport.Destination): OutputStream {
            writeCalls++
            val uri = Uri.parse(target.uri)
            check(uri in created.values)
            return requireNotNull(fixture.resolver.openOutputStream(uri, "wt"))
        }

        override fun read(target: RegularBatchExport.Destination): InputStream {
            readCalls++
            if (obstructReadAfterWrite) {
                obstructReadAfterWrite = false
                throw IOException("Provider readback temporarily unavailable.")
            }
            val uri = Uri.parse(target.uri)
            check(uri in created.values)
            return requireNotNull(fixture.resolver.openInputStream(uri))
        }
    }

    internal data class CatalogInputs(
        val targets: List<RegularCatalogItemTarget>, val uris: List<Uri>, val sourceBytes: List<ByteArray>
    )

    internal class Fixture : Closeable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "regular-batch-owner-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val preferenceNames = Collections.synchronizedSet(mutableSetOf<String>())
        private val assets = mutableListOf<Uri>()
        val resolver = target.contentResolver
        val storage = contextFor(target)

        fun contextFor(base: Context): Context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scoped = root.name + "-" + name
                preferenceNames += scoped
                return super.getSharedPreferences(scoped, mode)
            }
        }
        val catalogStore = RegularCatalogStore(storage)

        suspend fun catalog(
            count: Int, copyright: String? = null, credit: String? = null, encode: (Int) -> ByteArray = { png(it) }
        ): CatalogInputs {
            var catalog = RegularCatalog.empty()
            val bytes = ArrayList<ByteArray>()
            val uris = ArrayList<Uri>()
            val targets = ArrayList<RegularCatalogItemTarget>()
            repeat(count) { i ->
                val image = encode(20 + i)
                val uri = media("source-" + UUID.randomUUID() + ".png", image)
                val source = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), digest(image), image.size.toLong())
                val itemId = UUID.randomUUID()
                val revisionId = UUID.randomUUID()
                catalog = (catalog.importOriginal(source, itemId, revisionId, "Capture",
                    EditDocument()) as RegularCatalog.Update.Accepted).catalog
                bytes += image
                uris += uri
                if (copyright != null || credit != null) {
                    val item = requireNotNull(catalog.item(itemId))
                    catalog = (catalog.updateItem(item.id, item.version,
                        item.metadata.copy(copyrightNotice = copyright, creditLine = credit)) as RegularCatalog.Update.Accepted).catalog
                }
                targets += RegularCatalogItemTarget(itemId, requireNotNull(catalog.item(itemId)).version, source.id, revisionId)
            }
            val saved = catalogStore.commit(null, catalog)
            assertTrue(saved.toString(), saved is RegularCatalogStore.Result.Ok)
            return CatalogInputs(targets, uris, bytes)
        }

        fun media(name: String, bytes: ByteArray, mime: String = "image/png"): Uri {
            val collection = if (mime == "application/pdf") MediaStore.Downloads.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            assets += uri
            replace(uri, bytes)
            return uri
        }

        fun removeOwned(uri: Uri) {
            check(uri in assets) { "This fixture does not own $uri" }
            assertEquals(1, resolver.delete(uri, null, null))
            assets.remove(uri)
        }

        fun replace(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        fun stage(jobId: UUID, value: RegularBatchExport.Stage): File =
            File(files, "regular-batch-stages/$jobId/${value.id}.image")

        override fun close() {
            assets.forEach { resolver.delete(it, null, null) }
            synchronized(preferenceNames) { preferenceNames.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    companion object {
        private val tree = Uri.parse("content://media/tree/batch")
        private const val WIDTH = 3
        private const val HEIGHT = 2

        private fun expectedPixels(seed: Int): IntArray = IntArray(WIDTH * HEIGHT) { i ->
            val red = seed + i * 3
            val green = red + 24
            val blue = red + 53
            -0x1000000 or (red shl 16) or (green shl 8) or blue
        }

        private fun decode(bytes: ByteArray): IntArray {
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(WIDTH, bitmap.width)
                assertEquals(HEIGHT, bitmap.height)
                return IntArray(WIDTH * HEIGHT).also {
                    bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                }
            } finally {
                bitmap.recycle()
            }
        }

        private fun png(seed: Int): ByteArray {
            val compressed = ByteArrayOutputStream()
            val deflater = Deflater(Deflater.NO_COMPRESSION)
            try {
                DataOutputStream(DeflaterOutputStream(compressed, deflater)).use { output ->
                    val colors = expectedPixels(seed)
                    for (y in 0 until HEIGHT) {
                        output.writeByte(0)
                        for (x in 0 until WIDTH) {
                            val value = colors[y * WIDTH + x]
                            output.writeByte(value ushr 16)
                            output.writeByte(value ushr 8)
                            output.writeByte(value)
                        }
                    }
                }
            } finally {
                deflater.end()
            }
            val result = ByteArrayOutputStream()
            DataOutputStream(result).use { stream ->
                stream.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
                val header = ByteArrayOutputStream()
                DataOutputStream(header).use {
                    it.writeInt(WIDTH)
                    it.writeInt(HEIGHT)
                    it.write(byteArrayOf(8, 2, 0, 0, 0))
                }
                chunk(stream, "IHDR", header.toByteArray())
                chunk(stream, "IDAT", compressed.toByteArray())
                chunk(stream, "IEND", byteArrayOf())
            }
            return result.toByteArray()
        }

        private fun privacySourcePng(description: String): ByteArray {
            val source = PrivacyCoverFixture.source()
            val png = try {
                ByteArrayOutputStream().use { output ->
                    check(source.compress(Bitmap.CompressFormat.PNG, 100, output))
                    output.toByteArray()
                }
            } finally {
                source.recycle()
            }
            val headerEnd = 33 // PNG signature (8 bytes) and IHDR chunk (25 bytes).
            val result = ByteArrayOutputStream()
            DataOutputStream(result).use { output ->
                output.write(png, 0, headerEnd)
                chunk(output, "tEXt", "Description\u0000$description".toByteArray(Charsets.ISO_8859_1))
                output.write(png, headerEnd, png.size - headerEnd)
            }
            return result.toByteArray()
        }

        private fun pngChunkLabels(bytes: ByteArray): Set<String> {
            val input = ByteBuffer.wrap(bytes)
            input.position(8) // Skip the PNG signature.
            return buildSet {
                while (input.hasRemaining()) {
                    val length = input.int
                    check(length in 0..(input.remaining() - 8)) { "Invalid PNG chunk length $length" }
                    val label = ByteArray(4)
                    input.get(label)
                    add(label.toString(Charsets.US_ASCII))
                    input.position(input.position() + length + 4) // Skip payload and CRC.
                }
            }
        }

        private fun chunk(stream: DataOutputStream, label: String, bytes: ByteArray) {
            val key = label.toByteArray(Charsets.US_ASCII)
            stream.writeInt(bytes.size)
            stream.write(key)
            stream.write(bytes)
            stream.writeInt(CRC32().apply {
                update(key)
                update(bytes)
            }.value.toInt())
        }

        private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
}
