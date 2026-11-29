package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class AndroidProOraExportOwnershipTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val size = ProPixelSize(32, 32)
    private val shapeId = "20000000-0000-4000-8000-000000000001"

    @Test
    fun onlyUnownedOpenRasterArchivesAreCollectedAfterReviewOrProcessLoss() {
        val phase = InstrumentationRegistry.getArguments().getString("oraOrphanPhase")
        require(phase == null || phase == "seed" || phase == "reopen")
        val root = if (phase == null) {
            Files.createTempDirectory(context.cacheDir.toPath(), "pro-ora-orphan-").toFile()
        } else File(context.filesDir, "pro-ora-orphan-fixture")
        if (phase == "seed") check(root.mkdir())
        val storage = inFolder(root)
        val transfer = ProOraExportTransfer(storage)
        val journal = PendingExportJournal(storage.filesDir)
        val receipt = File(root, "seed.json")
        var preserveSeed = false
        try {
            if (phase == "reopen") {
                require(receipt.length() in 1..2048)
                val seed = JSONObject(receipt.readText(Charsets.UTF_8))
                assertNotEquals(seed.getInt("pid"), android.os.Process.myPid())
                val retained = requireNotNull(journal.read(ExportWorkspace.PRO))
                assertEquals(seed.getString("request"), retained.id)
                assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, retained.phase)
                val active = requireNotNull(ProOraPreparedExport.decode(retained)).stage
                val orphan = ProOraExportStage(seed.getString("orphan"), seed.getLong("bytes"), seed.getString("sha"))
                assertTrue(transfer.verify(orphan).isFile)
                assertTrue(transfer.verify(active).isFile)
                transfer.reconcile(journal)
                assertTrue(transfer.verify(active).isFile)
                assertTrue(runCatching { transfer.verify(orphan) }.isFailure)
                assertEquals(retained, journal.read(ExportWorkspace.PRO))
                return
            }

            val document = figure()
            val discardedHost = ProOraExportTransfer(storage)
            val orphan = discardedHost.prepare(document, document, emptySet(), "Previous review", null) {}
            val active = transfer.prepare(document, document, emptySet(), "Committed archive", shapeId) {}
            val live = transfer.prepare(document, document, emptySet(), "Current review", null) {}
            val stageFolder = transfer.verify(active.stage).parentFile!!
            val stalePartial = File(stageFolder, "prepare-47.tmp").apply { writeBytes(byteArrayOf(7, 4)) }
            val unrelated = File(stageFolder, "user-note.ora").apply { writeBytes(byteArrayOf(9)) }

            fun keepAll() {
                transfer.reconcile(journal)
                assertTrue(transfer.verify(orphan.stage).isFile)
                assertTrue(transfer.verify(active.stage).isFile)
                assertTrue(transfer.verify(live.stage).isFile)
                assertTrue(stalePartial.isFile)
            }

            if (phase == null) {
                discardedHost.releaseReviewsOnDispose()
                val folder = File(root, "pending-exports")
                check(folder.mkdir())
                val damaged = File(folder, "PRO.json")
                damaged.writeText("unreadable journal")
                keepAll()
                assertTrue(damaged.delete())
                val unknown = journal.begin(ExportWorkspace.PRO, ProOraPreparedExport.MIME,
                    "unknown.ora", "unreadable archive recipe")
                keepAll()
                assertTrue(journal.discard(unknown))
            }

            val pending = journal.begin(ExportWorkspace.PRO, ProOraPreparedExport.MIME, "file.ora", active.encode())
            val target = Uri.parse("content://example.test/document/selected-saf-target")
            val claim = requireNotNull(journal.claim(pending, target))
            journal.copying(claim)
            val uncertain = requireNotNull(journal.failed(claim))
            assertEquals(PendingExportPhase.DESTINATION_UNCERTAIN, uncertain.phase)
            if (phase == "seed") {
                val captured = JSONObject().put("pid", android.os.Process.myPid()).put("request", uncertain.id)
                    .put("orphan", orphan.stage.id).put("bytes", orphan.stage.bytes).put("sha", orphan.stage.sha256)
                FileOutputStream(receipt).use { out ->
                    out.write(captured.toString().toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                NativeWorkFiles.syncDirectory(root)
                preserveSeed = true
                return
            }
            transfer.releaseReview(active.stage)
            ProOraExportTransfer(storage).reconcile(journal)
            assertTrue(transfer.verify(active.stage).isFile)
            assertTrue(transfer.verify(live.stage).isFile)
            assertTrue(runCatching { transfer.verify(orphan.stage) }.isFailure)
            assertFalse(stalePartial.exists())
            assertArrayEquals(byteArrayOf(9), unrelated.readBytes())
            assertEquals(uncertain, journal.read(ExportWorkspace.PRO))
        } finally {
            if (!preserveSeed) {
                transfer.releaseReviewsOnDispose()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun actualOriginalMediaAndDocumentAliasesAreRejectedBeforeCopying() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "pro-ora-alias-").toFile()
        val transfer = ProOraExportTransfer(inFolder(root))
        var originalUri: Uri? = null
        try {
            val photos = context.contentResolver
            val original = requireNotNull(photos.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-ora-alias-${System.nanoTime()}.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            originalUri = original
            val sourceBytes = png()
            requireNotNull(photos.openOutputStream(original, "wt")).use { it.write(sourceBytes) }
            assertEquals(1, photos.update(original, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
            val project = ProDocument(listOf(ProImageGeometry.recordImport(
                ProLayer(original.toString(), name = "Protected original", layerId = shapeId), size
            )), background = ProBackground.TRANSPARENT, canvasSize = size)
            val prepared = transfer.prepare(project, project, setOf(original.toString()), "Alias protection", shapeId) {}

            fun rejected(request: ProOraPreparedExport, target: Uri) {
                var startedCopy = false
                val failure = runCatching {
                    transfer.copy(request, target, onCopying = { startedCopy = true }) {}
                }.exceptionOrNull()
                assertFalse("Original target must fail before entering COPYING", startedCopy)
                assertTrue(failure is IOException)
                assertEquals("Export cannot overwrite an original image.", failure?.message)
                assertTrue(transfer.verify(prepared.stage).isFile)
            }

            rejected(prepared, original)
            val canonical = runCatching { photos.canonicalize(original) }.getOrNull()
            if (canonical != null && canonical != original) rejected(prepared, canonical)

            val platformAlias = runCatching { MediaStore.getDocumentUri(context, original) }.getOrNull()
            if (platformAlias != null && platformAlias.authority != original.authority) {
                rejected(prepared, platformAlias)
                rejected(prepared.copy(protectedSourceUris = setOf(platformAlias.toString())), original)
                Log.i(TAG, "Platform produced a real MediaStore/SAF alias, verified in both directions.")
            } else {
                Log.i(TAG, "Provider supplied no cross-authority alias with this test app's grants.")
            }

            val authority = "com.android.externalstorage.documents"
            val documentId = "primary:Pictures/pro-ora-owned-image.png"
            val tree = DocumentsContract.buildTreeDocumentUri(authority, "primary:Pictures")
            val doc = DocumentsContract.buildDocumentUri(authority, documentId)
            val treeAlias = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            assertFalse(doc == treeAlias)
            rejected(prepared.copy(protectedSourceUris = setOf(doc.toString())), treeAlias)
            assertArrayEquals(sourceBytes, requireNotNull(photos.openInputStream(original)).use { it.readBytes() })
        } finally {
            originalUri?.let { context.contentResolver.delete(it, null, null) }
            transfer.releaseReviewsOnDispose()
            root.deleteRecursively()
        }
    }

    private fun inFolder(folder: File): Context = object : ContextWrapper(context) {
        override fun getFilesDir() = folder
    }

    private fun figure(): ProDocument {
        val layer = ProLayer("", name = "Figure", kind = ProLayerKind.SHAPE, layerId = shapeId,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(color = Color.BLUE, filled = true)
            ))))
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            return ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private companion object { const val TAG = "GzOraOwnership" }
}
