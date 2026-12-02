package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import androidx.activity.result.ActivityResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.ui.PhotoExportController
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionExportTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun coldTypedRequestExportsIndependentSixteenBitPixelsAndIgnoresRedelivery() = runBlocking {
        Fixture(context).use { fixture ->
            val sourceBytes = fixturePng()
            val source = fixture.create("source", sourceBytes)
            val destination = fixture.create("destination", SENTINEL)
            val duplicate = fixture.create("duplicate", SENTINEL)
            val identity = fixture.identity(source)
            val owner = UUID.randomUUID().toString()
            val request = fixture.controller().use { live ->
                withContext(Dispatchers.Main) {
                    live.controller.updateSettings(ExportSettings(format = ImageExportFormat.TIFF))
                    live.controller.requestPrecision(source, identity, exposure, nativeOwnerId = owner)
                    requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                }
            }
            assertEquals(owner, request.nativeOwnerId)
            assertEquals(PendingExportPhase.PICKING, request.phase)
            assertEquals("image/png", request.mime)
            assertEquals("GZEditorPro_16bit.png", request.filename)
            assertTypedRecipe(request, identity)
            assertArrayEquals(SENTINEL, fixture.read(destination))

            fixture.controller(restorePending = true).use { cold ->
                withContext(Dispatchers.Main) {
                    assertEquals(request.id, cold.controller.initialRecoveryId)
                    assertEquals(request.id, cold.controller.pending?.id)
                    assertEquals(identity, cold.controller.recoveredRequest?.precision)
                    assertEquals(exposure, cold.controller.recoveredRequest?.edits)
                    assertEquals(ExportSettings(), cold.controller.settings)
                    // Only the persisted current record may supply the recipe.
                    cold.controller.onResult(request.copy(recipe = "stale callback copy"), picked(destination))
                }
                cold.await("Saved 3 × 1 · 16-bit PNG")
                assertKnownOutput(fixture.read(destination))
                withContext(Dispatchers.Main) {
                    cold.controller.onResult(request, picked(duplicate))
                }
                assertNull(fixture.journal.read(ExportWorkspace.PHOTO))
            }
            assertArrayEquals(sourceBytes, fixture.read(source))
            assertArrayEquals(SENTINEL, fixture.read(duplicate))
        }
    }

    @Test fun assignedSourceSurvivesColdRetryAndRefusesAnAliasWithoutChangingItsOriginal() = runBlocking {
        Fixture(context).use { fixture ->
            val sourceBytes = fixturePng(tagged = false)
            val source = fixture.create("untagged", sourceBytes)
            val albumOutput = fixture.create("assigned-output", SENTINEL)
            val alias = source.buildUpon().fragment("assigned-png-export-alias").build()
            assertNotEquals(source, alias)
            val resolver = context.contentResolver
            val sourceStat = requireNotNull(resolver.openFileDescriptor(source, "r")).use { Os.fstat(it.fileDescriptor) }
            val aliasStat = requireNotNull(resolver.openFileDescriptor(alias, "r")).use { Os.fstat(it.fileDescriptor) }
            assertEquals(sourceStat.st_dev, aliasStat.st_dev)
            assertEquals(sourceStat.st_ino, aliasStat.st_ino)
            val assignment = RegularPrecisionSource.openForPicker(sourceBytes.inputStream()) as
                RegularPrecisionSource.OpenResult.AssignmentRequired
            val identity = assignment.assign(RegularWorkingProfile.SRGB)
            val nativeOwner = UUID.randomUUID().toString()
            val picking = fixture.controller().use { live ->
                withContext(Dispatchers.Main) {
                    live.controller.requestPrecision(source, identity, exposure, nativeOwnerId = nativeOwner)
                    requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                }
            }
            assertEquals(nativeOwner, picking.nativeOwnerId)
            val wrapped = requireNotNull(PendingImageRecipe.decode(picking.recipe))
            val precision = JSONObject(wrapped.payload).getJSONObject("precisionSource")
            val proof = precision.getJSONObject("sourceAssignment")
            assertEquals(1, proof.getInt("version"))
            assertEquals("sRGB", proof.getString("profile"))
            assertEquals(identity.sha256, precision.getString("sha256"))
            assertEquals(identity, PhotoExportRequest.decode(picking)?.precision)
            val altered = JSONObject(wrapped.payload)
            altered.getJSONObject("precisionSource").getJSONObject("sourceAssignment").put("version", 2)
            assertNull(PhotoExportRequest.decode(picking.copy(
                recipe = PendingImageRecipe(wrapped.settings, altered.toString()).encode()
            )))

            fixture.controller(restorePending = true).use { cold ->
                withContext(Dispatchers.Main) {
                    assertEquals(identity, cold.controller.recoveredRequest?.precision)
                    cold.controller.onResult(picking, picked(alias))
                }
                assertTrue(cold.await("Export failed:").contains("cannot overwrite the original"))
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(SENTINEL, fixture.read(albumOutput))
                val retry = withContext(Dispatchers.Main) {
                    val failed = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.RETRY, failed.phase)
                    cold.controller.retry(failed)
                    requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                }
                assertNotEquals(picking.id, retry.id)
                assertEquals(picking.recipe, retry.recipe)
                withContext(Dispatchers.Main) { cold.controller.onResult(retry, picked(albumOutput)) }
                cold.await("Saved 3 × 1 · 16-bit PNG")
                assertKnownOutput(fixture.read(albumOutput), renderingIntent = 0)
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertNull(fixture.journal.read(ExportWorkspace.PHOTO))
            }
        }
    }

    @Test fun assignedExportRefusesDestinationWhenItsSourceUriRebindsToTheWriter() = runBlocking {
        Fixture(context).use { fixture ->
            val original = fixturePng(tagged = false)
            val replacement = fixturePng(firstRed = 32_769, tagged = false)
            assertEquals(original.size, replacement.size)
            assertFalse(original.contentEquals(replacement))
            val oldFile = fixture.localFile("old.png", original)
            val newFile = fixture.localFile("replacement.png", replacement)
            val freshFile = fixture.localFile("fresh.png", SENTINEL)
            val provider = RebindingPngProvider(oldFile, newFile, freshFile)
            assertNotEquals(Os.stat(oldFile.path).st_ino, Os.stat(newFile.path).st_ino)
            val exportContext = object : ContextWrapper(context) {
                override fun getContentResolver(): ContentResolver = provider.resolver
            }
            val assignment = RegularPrecisionSource.openForPicker(original.inputStream()) as
                RegularPrecisionSource.OpenResult.AssignmentRequired
            val proof = assignment.assign(RegularWorkingProfile.SRGB)
            val nativeOwner = UUID.randomUUID().toString()

            fixture.controller(exportContext = exportContext).use { live ->
                val picking = withContext(Dispatchers.Main) {
                    live.controller.requestPrecision(provider.source, proof, exposure, nativeOwnerId = nativeOwner)
                    val pending = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                    assertEquals(PendingExportPhase.PICKING, pending.phase)
                    live.controller.onResult(pending, picked(provider.alias))
                    pending
                }
                val outcome = live.await("Export failed:", "Saved ")
                assertTrue(outcome, outcome.startsWith("Export failed:"))
                assertEquals(listOf(oldFile, newFile), provider.sourceReads.toList())
                assertEquals(listOf(provider.alias), provider.writers.toList())

                val failed = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertEquals(picking.id, failed.id)
                assertEquals(provider.alias.toString(), failed.destination)
                assertEquals(picking.recipe, failed.recipe)
                assertEquals(nativeOwner, failed.nativeOwnerId)
                assertEquals(proof, PhotoExportRequest.decode(failed)?.precision)
                assertArrayEquals(original, oldFile.readBytes())
                assertArrayEquals(replacement, newFile.readBytes())
                assertArrayEquals(replacement, requireNotNull(provider.resolver.openInputStream(provider.alias)).use {
                    it.readBytes()
                })
                assertArrayEquals(SENTINEL, freshFile.readBytes())

                val retry = withContext(Dispatchers.Main) {
                    live.controller.retry(failed)
                    val next = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                    assertNotEquals(picking.id, next.id)
                    assertEquals(picking.recipe, next.recipe)
                    live.controller.onResult(next, picked(provider.fresh))
                    next
                }
                val retryOutcome = live.await("Export failed:", "Saved ")
                assertTrue(retryOutcome, retryOutcome.contains("source no longer matches"))
                val retained = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                assertEquals(retry.id, retained.id)
                assertEquals(PendingExportPhase.RETRY, retained.phase)
                assertEquals(picking.recipe, retained.recipe)
                assertEquals(nativeOwner, retained.nativeOwnerId)
                assertEquals(listOf(oldFile, newFile, newFile), provider.sourceReads.toList())
                assertEquals(listOf(provider.alias), provider.writers.toList())
                assertArrayEquals(original, oldFile.readBytes())
                assertArrayEquals(replacement, newFile.readBytes())
                assertArrayEquals(SENTINEL, freshFile.readBytes())
            }
        }
    }

    @Test fun sameSizeSourceReplacementPreservesStageAndDestinationAndRetryKeepsFrozenIdentity() = runBlocking {
        Fixture(context).use { fixture ->
            val original = fixturePng()
            val replaced = fixturePng(firstRed = 32_769)
            assertEquals(original.size, replaced.size)
            val source = fixture.create("source", original)
            val destination = fixture.create("destination", SENTINEL)
            val lateDestination = fixture.create("late", SENTINEL)
            val priorStage = fixture.priorStage()
            val identity = fixture.identity(source)
            fixture.controller().use { owner ->
                val first = withContext(Dispatchers.Main) {
                    owner.controller.requestPrecision(source, identity, exposure)
                    requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                }
                fixture.replace(source, replaced)
                val replacementIdentity = fixture.identity(source)
                assertEquals(identity.copy(sha256 = replacementIdentity.sha256), replacementIdentity)
                assertNotEquals(identity.sha256, replacementIdentity.sha256)
                withContext(Dispatchers.Main) { owner.controller.onResult(first, picked(destination)) }
                assertTrue(owner.await("Export failed:").contains("no longer matches"))
                val failed = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                assertEquals(first.id, failed.id)
                assertEquals(first.recipe, failed.recipe)
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertArrayEquals(SENTINEL, fixture.read(destination))
                assertArrayEquals(SENTINEL, priorStage.readBytes())
                assertArrayEquals(replaced, fixture.read(source))

                fixture.replace(source, original)
                val retry = withContext(Dispatchers.Main) {
                    owner.controller.retry(failed)
                    val current = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                    owner.controller.onResult(first, picked(lateDestination))
                    owner.controller.onLaunchFailed(first, IOException("A superseded picker reply"))
                    owner.controller.discard(failed)
                    owner.controller.retry(failed)
                    assertEquals(current.id, owner.controller.pending?.id)
                    assertEquals(current, fixture.journal.read(ExportWorkspace.PHOTO))
                    current
                }
                assertNotEquals(first.id, retry.id)
                assertEquals(first.recipe, retry.recipe)
                assertEquals(PendingExportPhase.PICKING, retry.phase)
                withContext(Dispatchers.Main) { owner.controller.onResult(retry, picked(destination)) }
                owner.await("Saved 3 × 1 · 16-bit PNG")
                assertKnownOutput(fixture.read(destination))
                assertNull(fixture.journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(SENTINEL, fixture.read(lateDestination))
                assertArrayEquals(SENTINEL, priorStage.readBytes())
                assertArrayEquals(original, fixture.read(source))
            }
        }
    }

    @Test fun rejectsNonExposureRecipesAndCanceledPickerDoesNotOpenDestination() = runBlocking {
        Fixture(context).use { fixture ->
            val source = fixture.create("source", fixturePng())
            val destination = fixture.create("destination", SENTINEL)
            val identity = fixture.identity(source)
            fixture.controller().use { owner ->
                withContext(Dispatchers.Main) {
                    owner.controller.requestPrecision(source, identity, exposure.copy(mirrored = true))
                }
                assertTrue(owner.await("Could not prepare export:").contains("contains unsupported edits"))
                assertNull(fixture.journal.read(ExportWorkspace.PHOTO))
                withContext(Dispatchers.Main) {
                    owner.controller.requestPrecision(source, identity, exposure)
                    val request = requireNotNull(fixture.journal.read(ExportWorkspace.PHOTO))
                    val recipe = requireNotNull(PendingImageRecipe.decode(request.recipe))
                    fun corrupt(edit: JSONObject.() -> Unit) =
                        request.copy(recipe = recipe.copy(payload = JSONObject(recipe.payload).apply(edit).toString()).encode())
                    assertNull(PhotoExportRequest.decode(corrupt { remove("precisionSchema") }))
                    assertNull(PhotoExportRequest.decode(corrupt { put("exposureBits", Float.NaN.toRawBits()) }))
                    assertNull(PhotoExportRequest.decode(corrupt { getJSONObject("precisionSource").put("width", 1_401) }))
                    val resized = recipe.copy(settings = recipe.settings.copy(preset = SocialPreset.entries.first {
                        it != SocialPreset.ORIGINAL
                    })).encode()
                    assertNull(PhotoExportRequest.decode(request.copy(recipe = resized)))
                    assertNull(PhotoExportRequest.decode(request.copy(mime = "image/jpeg")))
                    owner.controller.onResult(request, ActivityResult(Activity.RESULT_CANCELED, null))
                    owner.controller.onResult(request, picked(destination))
                }
                owner.await("Export canceled")
            }
            assertNull(fixture.journal.read(ExportWorkspace.PHOTO))
            assertArrayEquals(SENTINEL, fixture.read(destination))
        }
    }

    @Test fun preservesAllLegacyPhotoRecipeFormatsAndTheirSerializedPayload() {
        val source = Uri.parse("content://example.photo/legacy")
        val edits = EditDocument(grade = Grade(exposure = .3f, contrast = -.2f), mirrored = true)
        assertEquals(7, ImageExportFormat.entries.size)
        for (format in ImageExportFormat.entries) {
            val settings = ExportSettings(format = format)
            val payload = JSONObject().put("source", source.toString())
                .put("edits", EditDocumentCodec.encodeBounded(edits)).toString()
            val expected = PendingImageRecipe(settings, payload).encode()
            val request = PhotoExportRequest(source, settings, edits)
            assertEquals(expected, request.encode())
            val pending = PendingExport(ExportWorkspace.PHOTO, UUID.randomUUID().toString(),
                PendingExportPhase.PICKING, format.mime, "legacy." + format.extension, expected)
            assertEquals(request, PhotoExportRequest.decode(pending))
        }
    }

    private fun assertTypedRecipe(record: PendingExport, identity: RegularPrecisionSource.Identity) {
        val request = requireNotNull(PhotoExportRequest.decode(record))
        assertEquals(identity, request.precision)
        assertEquals(exposure, request.edits)
        val recipe = requireNotNull(PendingImageRecipe.decode(record.recipe))
        assertEquals(ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT),
            recipe.settings)
        val payload = JSONObject(recipe.payload)
        assertEquals("srgb-png16-v1", payload.getString("precisionSchema"))
        assertFalse(payload.has("source"))
        assertFalse(payload.has("edits"))
        assertEquals(1f.toRawBits(), payload.getInt("exposureBits"))
        val source = payload.getJSONObject("precisionSource")
        assertEquals(identity.sha256, source.getString("sha256"))
        assertEquals(identity.byteLength, source.getLong("bytes"))
        assertEquals(identity.width, source.getInt("width"))
        assertEquals(identity.height, source.getInt("height"))
    }

    private class Fixture(private val context: Context) : Closeable {
        private val resolver = context.contentResolver
        private val root = Files.createTempDirectory(context.cacheDir.toPath(), "gz-precision-export-").toFile()
        private val uris = mutableListOf<Uri>()
        private val stages = mutableListOf<File>()
        val journal = PendingExportJournal(root)

        suspend fun controller(
            restorePending: Boolean = false,
            exportContext: Context = context
        ): Owner = withContext(Dispatchers.Main) {
            Owner(exportContext, PendingExportJournal(root), restorePending)
        }

        fun localFile(name: String, bytes: ByteArray): File = File(root, name).apply { writeBytes(bytes) }

        fun create(role: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-precision-$role-${UUID.randomUUID()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            uris += uri
            replace(uri, bytes)
            return uri
        }

        fun replace(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        fun identity(uri: Uri): RegularPrecisionSource.Identity =
            requireNotNull(resolver.openInputStream(uri)).use { RegularPrecisionSource.open(it).identity }

        fun priorStage(): File = File.createTempFile("gz-image-precision-existing-", ".tmp", context.cacheDir).also {
            stages += it
            it.writeBytes(SENTINEL)
        }

        override fun close() {
            uris.forEach { resolver.delete(it, null, null) }
            stages.forEach(File::delete)
            root.deleteRecursively()
        }
    }

    private class RebindingPngProvider(
        private val original: File,
        private val replacement: File,
        private val freshFile: File
    ) : ContentProvider() {
        val source: Uri = Uri.parse("content://gz-precision-rebind/source.png")
        val alias: Uri = Uri.parse("content://gz-precision-rebind/alias.png")
        val fresh: Uri = Uri.parse("content://gz-precision-rebind/fresh.png")
        val sourceReads = CopyOnWriteArrayList<File>()
        val writers = CopyOnWriteArrayList<Uri>()
        val resolver: ContentResolver = ContentResolver.wrap(this)
        @Volatile private var sourceFile = original

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = when (uri) {
                source -> {
                    if (mode != "r") throw FileNotFoundException("The source must be opened for reading")
                    sourceFile.also { sourceReads += it }
                }
                alias -> {
                    if (mode == "rw") {
                        // The encoder has decoded the old inode. Return a writer for the newly bound original.
                        sourceFile = replacement
                        writers += uri
                    }
                    replacement
                }
                fresh -> {
                    if (mode == "rw") writers += uri
                    freshFile
                }
                else -> throw FileNotFoundException("Unknown PNG fixture URI")
            }
            val access = when (mode) {
                "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                "rw" -> ParcelFileDescriptor.MODE_READ_WRITE
                else -> throw FileNotFoundException("Unexpected PNG fixture mode $mode")
            }
            return ParcelFileDescriptor.open(file, access)
        }

        override fun getType(uri: Uri): String = "image/png"

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException()
    }

    private class Owner(context: Context, journal: PendingExportJournal, restorePending: Boolean) : Closeable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val reports = Channel<String>(Channel.UNLIMITED)
        val controller = PhotoExportController(context, scope, journal, restorePending) { reports.trySend(it) }

        suspend fun await(vararg prefixes: String): String = withTimeout(15_000) {
            var report: String
            do { report = reports.receive() } while (prefixes.none { report.startsWith(it) })
            report
        }

        override fun close() {
            scope.cancel()
            reports.close()
        }
    }

    private fun picked(uri: Uri) = ActivityResult(Activity.RESULT_OK, Intent().setData(uri))

    private fun fixturePng(firstRed: Int = 32_768, tagged: Boolean = true): ByteArray {
        val samples = intArrayOf(
            firstRed, 0, 65_535, 0,
            32_769, 1, 2_047, 32_769,
            32_770, 2_048, 65_535, 65_535
        )
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { writer ->
            writer.writeByte(0)
            for (sample in samples) writer.writeShort(sample)
        }
        val encoded = ByteArrayOutputStream()
        val compressor = Deflater(Deflater.NO_COMPRESSION)
        try {
            DeflaterOutputStream(encoded, compressor).use { it.write(raw.toByteArray()) }
        } finally {
            compressor.end()
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { writer ->
            writer.write(SIGNATURE)
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(3)
                it.writeInt(1)
                it.write(byteArrayOf(16, 6, 0, 0, 0))
            }
            writeChunk(writer, "IHDR", header.toByteArray())
            if (tagged) writeChunk(writer, "sRGB", byteArrayOf(2))
            writeChunk(writer, "IDAT", encoded.toByteArray())
            writeChunk(writer, "IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun writeChunk(writer: DataOutputStream, name: String, body: ByteArray) {
        val type = name.toByteArray(Charsets.US_ASCII)
        writer.writeInt(body.size)
        writer.write(type)
        writer.write(body)
        writer.writeInt(CRC32().apply { update(type); update(body) }.value.toInt())
    }

    /** Independent binary reader. Android Bitmap would quantize the values being asserted. */
    private fun assertKnownOutput(bytes: ByteArray, renderingIntent: Byte = 2) {
        val image = ByteArrayOutputStream()
        val seen = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { reader ->
            assertArrayEquals(SIGNATURE, ByteArray(8).also { reader.readFully(it) })
            while (true) {
                val length = reader.readInt()
                assertTrue(length in 0..1_024)
                val type = ByteArray(4).also { reader.readFully(it) }
                val body = ByteArray(length).also { reader.readFully(it) }
                assertEquals(CRC32().apply { update(type); update(body) }.value.toInt(), reader.readInt())
                val name = String(type, Charsets.US_ASCII)
                seen += name
                when (name) {
                    "IHDR" -> DataInputStream(body.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(1, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(renderingIntent), body)
                    "gAMA" -> DataInputStream(body.inputStream()).use { assertEquals(45_455, it.readInt()) }
                    "IDAT" -> image.write(body)
                    "IEND" -> {
                        assertEquals(0, body.size)
                        assertEquals(-1, reader.read())
                        break
                    }
                    else -> error("Unexpected precision output chunk: $name")
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), seen)
        DataInputStream(InflaterInputStream(image.toByteArray().inputStream())).use { pixels ->
            assertEquals(0, pixels.readUnsignedByte())
            assertArrayEquals(intArrayOf(
                44_947, 0, 65_535, 0,
                44_948, 2, 3_893, 32_769,
                44_950, 3_894, 65_535, 65_535
            ), IntArray(12) { pixels.readUnsignedShort() })
            assertEquals(-1, pixels.read())
        }
    }

    private companion object {
        val SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val SENTINEL = byteArrayOf(71, 90, 11, 22, 33)
        val exposure = EditDocument(grade = Grade(exposure = 1f))
    }
}
