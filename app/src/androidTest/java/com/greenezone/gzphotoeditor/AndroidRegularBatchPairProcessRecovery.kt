package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Process
import android.system.Os
import android.util.Log
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExportStore
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.ui.NativeBatchFileIdentity
import com.greenezone.gzphotoeditor.ui.RegularBatchDocuments
import com.greenezone.gzphotoeditor.ui.RegularBatchRunner
import com.greenezone.gzphotoeditor.ui.RegularCatalogItemTarget
import com.greenezone.gzphotoeditor.ui.nativeBatchFileIdentity
import com.greenezone.gzphotoeditor.ui.openDistinctNativeBatchReadback
import com.greenezone.gzphotoeditor.ui.openEmptyNativePng16BatchDestination
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue

/** Adds a durable batch case to the existing external Regular seed and reopen invocations. */
internal class AndroidRegularBatchPairProcessRecovery(private val target: Context) {
    private enum class Photo(val stem: String) {
        A("Native process pair A"), B("Native process pair B");

        fun sibling() = if (this == A) B else A
    }

    private val privateFiles = File(target.filesDir, "r12-pair-process")
    private val scratch = File(target.cacheDir, "r12-pair-process")
    private val providerFiles = File(target.filesDir, "regular-hdr-v1/r12-pair-process")
    private val receipt = File(privateFiles, "seed.json")
    private val storage: Context = object : ContextWrapper(target) {
        override fun getFilesDir(): File = privateFiles
        override fun getCacheDir(): File = scratch
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("r12-pair-process-$name", mode)
    }
    private val resolver get() = target.contentResolver
    private val authority get() = target.packageName + ".hdrmerge"
    private val firstFolder get() = Uri.parse("content://$authority/tree/pair-first")
    private val retryFolder get() = Uri.parse("content://$authority/tree/pair-retry")
    private val creations = mutableListOf<Pair<Photo, ImageExportFormat>>()
    private val writes = mutableListOf<Uri>()
    private val withheldRetryReadbacks = hashSetOf<Uri>()

    private fun original(photo: Photo) = providerUri("${photo.name}-original.png")
    private fun originalAlias(photo: Photo) = escapedFileProviderAlias(resolver, original(photo))
    private fun pngDelivery(photo: Photo) = providerUri("${photo.name}-delivery.png")
    private fun tiffDelivery(photo: Photo) = providerUri("${photo.name}-delivery.tif")

    private val documents = object : RegularBatchDocuments {
        override fun persistScope(tree: Uri) = requireScope(tree)
        override fun requireScope(tree: Uri) {
            check(tree == firstFolder || tree == retryFolder)
        }

        override fun create(
            plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
        ): RegularBatchExport.Destination {
            val tree = Uri.parse(plan.scopeUri)
            requireScope(tree)
            val photo = Photo.entries.single { it.stem == plan.stem }
            val uri = when (plan.settings.format) {
                ImageExportFormat.PNG -> {
                    check(plan.nativePng16 && !plan.displayP3Png && plan.nativeTiff16Profile == null)
                    if (tree == firstFolder) originalAlias(photo.sibling()) else pngDelivery(photo)
                }
                ImageExportFormat.TIFF -> {
                    check(tree == firstFolder && !plan.nativePng16 &&
                        plan.nativeTiff16Profile == PrecisionTiff16.ColorSpace.SRGB)
                    tiffDelivery(photo)
                }
                else -> error("Unexpected native batch format")
            }
            beforeCreate()
            creations.add(photo to plan.settings.format)
            return RegularBatchExport.Destination(plan.scopeUri, uri.toString(),
                "$authority:${tree.lastPathSegment}:${photo.name}:${plan.settings.format.name}")
        }

        override fun write(target: RegularBatchExport.Destination): OutputStream =
            error("Native deliveries must use a checked output descriptor.")

        override fun read(target: RegularBatchExport.Destination): InputStream =
            error("Native deliveries must use a checked readback descriptor.")

        override fun writeNativePng16(
            target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
        ): OutputStream {
            val uri = Uri.parse(target.uri)
            return openEmptyNativePng16BatchDestination(resolver, uri, originals).also { writes.add(uri) }
        }

        override fun readNativeDelivery(
            target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
        ): InputStream {
            val uri = Uri.parse(target.uri)
            if (Photo.entries.any { uri == pngDelivery(it) } && withheldRetryReadbacks.add(uri)) {
                throw IOException("Test provider temporarily withheld readback.")
            }
            return openDistinctNativeBatchReadback(resolver, uri, originals)
        }
    }

    suspend fun seed() {
        assertFalse(receipt.exists())
        assertFalse(providerFiles.exists())
        assertTrue(privateFiles.mkdirs())
        assertTrue(scratch.mkdirs())
        assertTrue(providerFiles.mkdirs())
        var keep = false
        try {
            val runner = RegularBatchRunner(storage, documents)
            val catalog = RegularCatalogStore(storage)
            assertEquals(null, runner.active())
            val bytes = ByteArrayOutputStream().also { output ->
                PrecisionPng16.writeLinearSrgb(3, 2, output) { row, samples ->
                    for (index in samples.indices) {
                        samples[index] = if ((row + index / 3) % 3 == index % 3) 1f else 0f
                    }
                }
            }.toByteArray()
            val originalSha = sha(bytes)
            var model = RegularCatalog.empty()
            val targets = Photo.entries.map { photo ->
                File(providerFiles, "${photo.name}-original.png").writeBytes(bytes)
                assertTrue(File(providerFiles, "${photo.name}-delivery.png").createNewFile())
                assertTrue(File(providerFiles, "${photo.name}-delivery.tif").createNewFile())
                val source = RegularCatalog.SourceAsset(UUID.randomUUID(), original(photo).toString(), originalSha,
                    bytes.size.toLong(), png16Srgb = RegularCatalog.Png16Srgb(3, 2))
                val id = UUID.randomUUID()
                val revision = UUID.randomUUID()
                model = (model.importOriginal(source, id, revision, photo.stem,
                    EditDocument()) as RegularCatalog.Update.Accepted).catalog
                RegularCatalogItemTarget(id, 1, source.id, revision)
            }
            assertNotEquals(identity(original(Photo.A)), identity(original(Photo.B)))
            assertTrue(catalog.commit(null, model) is RegularCatalogStore.Result.Ok)
            val job = runner.startWithSettings(
                catalog, targets, firstFolder,
                listOf(ExportSettings(format = ImageExportFormat.PNG), ExportSettings(format = ImageExportFormat.TIFF)),
                nativePng16 = true, nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB
            ).job
            val paused = runner.run(job.jobId) {}.job
            assertEquals(Photo.entries.flatMap { listOf(it to ImageExportFormat.PNG, it to ImageExportFormat.TIFF) },
                creations)
            assertEquals(Photo.entries.map(::tiffDelivery), writes)
            val tiffDigests = JSONObject()
            assertEquals(Photo.entries.size, paused.items.size)
            for ((index, photo) in Photo.entries.withIndex()) {
                val item = paused.items[index]
                val (png, tiff) = item.outputs
                assertEquals(targets[index].itemId, item.id)
                assertEquals(original(photo).toString(), item.source.uri)
                assertEquals(Phase.UNCERTAIN, png.phase)
                assertEquals(Phase.VERIFIED, tiff.phase)
                assertEquals(RegularBatchExport.Bytes(originalSha, bytes.size.toLong()), requireNotNull(png.stage).bytes)
                val alias = originalAlias(photo.sibling())
                assertEquals(alias.toString(), requireNotNull(png.currentAttempt).destination.uri)
                assertArrayEquals(bytes, read(alias))
                assertArrayEquals(bytes, read(original(photo)))
                assertEquals(0, read(pngDelivery(photo)).size)
                assertRejectsOriginalAlias(runner, paused, png)
                val tiffBytes = read(tiffDelivery(photo))
                val tiffSha = sha(tiffBytes)
                val publication = requireNotNull(tiff.publication)
                assertEquals(tiffDelivery(photo).toString(), publication.destination.uri)
                assertEquals(RegularBatchExport.Bytes(tiffSha, tiffBytes.size.toLong()), publication.independentlyRead)
                tiffDigests.put(photo.name, tiffSha)
            }

            val latest = (catalog.load() as RegularCatalogStore.Result.Ok).value
            val item = paused.items.first()
            val changed = latest.catalog.edit(item.id, item.version, UUID.randomUUID(),
                EditDocument(grade = Grade(exposure = -1f))) as RegularCatalog.Update.Accepted
            assertTrue(catalog.commit(latest.identity, changed.catalog) is RegularCatalogStore.Result.Ok)
            val recorded = JSONObject().put("pid", Process.myPid()).put("job", paused.jobId.toString())
                .put("journal", sha(journal(paused.jobId).readBytes())).put("original", originalSha)
                .put("tiff", tiffDigests)
            FileOutputStream(receipt).use {
                it.write(recorded.toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            Log.i(TAG, "pair checkpoint phase=seed originPid=${Process.myPid()} job=${paused.jobId} " +
                "pngUncertain=2 tiffVerified=2 crossOriginalsRefused=2")
            keep = true
        } finally {
            if (!keep) cleanup()
        }
    }

    suspend fun reopen() {
        assertTrue("Seed the pair before the external force-stop", receipt.isFile)
        val expected = JSONObject(receipt.readText(Charsets.UTF_8))
        val seedPid = expected.getInt("pid")
        val pid = Process.myPid()
        assertNotEquals("Batch recovery must use a new process", seedPid, pid)
        try {
            val runner = RegularBatchRunner(storage, documents)
            val paused = requireNotNull(runner.active()).job
            assertEquals(expected.getString("job"), paused.jobId.toString())
            assertEquals(expected.getString("journal"), sha(journal(paused.jobId).readBytes()))
            assertEquals(Photo.entries.size, paused.items.size)
            val catalog = (RegularCatalogStore(storage).load() as RegularCatalogStore.Result.Ok).value.catalog
            assertEquals(-1f, requireNotNull(catalog.item(paused.items.first().id)).head.document().grade.exposure, 0f)
            for ((index, photo) in Photo.entries.withIndex()) {
                val item = paused.items[index]
                val (png, tiff) = item.outputs
                assertEquals(Phase.UNCERTAIN, png.phase)
                assertEquals(Phase.VERIFIED, tiff.phase)
                assertEquals(EditDocument(), item.document())
                val current = requireNotNull(runner.active()).job
                assertRejectsOriginalAlias(runner, current, png)
                val written = runner.retryUncertain(paused.jobId, png.plan.id, requireNotNull(png.currentAttempt).id,
                    retryFolder).job
                val waiting = requireNotNull(written.output(png.plan.id))
                assertEquals(Phase.UNCERTAIN, waiting.phase)
                assertEquals(pngDelivery(photo).toString(), requireNotNull(waiting.currentAttempt).destination.uri)
                val originalBytes = read(original(photo))
                val pngBytes = read(pngDelivery(photo))
                assertArrayEquals(originalBytes, pngBytes)
                val finished = runner.reconcile(paused.jobId, png.plan.id).job
                val delivered = requireNotNull(finished.output(png.plan.id))
                assertEquals(Phase.VERIFIED, delivered.phase)
                assertEquals(png.plan, delivered.plan)
                assertEquals(png.stage, delivered.stage)
                assertEquals(2, delivered.attempts.size)
                assertEquals(png.currentAttempt, delivered.attempts.first())
                assertEquals(RegularBatchExport.Bytes(sha(pngBytes), pngBytes.size.toLong()),
                    requireNotNull(delivered.publication).independentlyRead)
                assertEquals(tiff, finished.output(tiff.plan.id))
            }
            val finished = requireNotNull(runner.active()).job
            assertTrue(RegularBatchRunner.complete(finished))
            for ((index, photo) in Photo.entries.withIndex()) {
                val initialTiff = paused.items[index].outputs.last()
                assertEquals(initialTiff, finished.output(initialTiff.plan.id))
                assertEquals(expected.getJSONObject("tiff").getString(photo.name), sha(read(tiffDelivery(photo))))
                assertEquals(expected.getString("original"), sha(read(original(photo))))
            }
            assertEquals(Photo.entries.map { it to ImageExportFormat.PNG }, creations)
            assertEquals(Photo.entries.map(::pngDelivery), writes)
            Log.i(TAG, "pair checkpoint phase=reopen originPid=$seedPid recoveredPid=$pid job=${paused.jobId} " +
                "pngVerified=2 tiffVerified=2 created=2 originalsUnchanged=true")
        } finally {
            cleanup()
        }
    }

    private suspend fun assertRejectsOriginalAlias(
        runner: RegularBatchRunner, paused: RegularBatchExport, output: RegularBatchExport.Output
    ) {
        val error = runCatching { runner.reconcile(paused.jobId, output.plan.id) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("The batch destination refers to the original. It was left untouched.", error?.message)
        assertEquals(paused.snapshot, requireNotNull(runner.active()).job.snapshot)
    }

    private fun providerUri(name: String): Uri = FileProvider.getUriForFile(target, authority, File(providerFiles, name))
    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
    private fun identity(uri: Uri): NativeBatchFileIdentity =
        requireNotNull(resolver.openFileDescriptor(uri, "r")).use { nativeBatchFileIdentity(Os.fstat(it.fileDescriptor)) }
    private fun sha(bytes: ByteArray): String = NamedProjectIdentity.version(bytes)

    private fun journal(id: UUID) = File(privateFiles,
        "${RegularBatchExportStore.DIRECTORY_NAME}/$id/${RegularBatchExportStore.PUBLISHED_FILE_NAME}")

    private fun cleanup() {
        target.deleteSharedPreferences("r12-pair-process-regular-batch-active")
        providerFiles.deleteRecursively()
        scratch.deleteRecursively()
        privateFiles.deleteRecursively()
    }

    private companion object {
        const val TAG = "GzR12Process"
    }
}
