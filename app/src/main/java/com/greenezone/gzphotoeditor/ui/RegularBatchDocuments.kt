package com.greenezone.gzphotoeditor.ui

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal data class NativeBatchFileIdentity(val device: Long, val inode: Long)

internal fun nativeBatchFileIdentity(stat: StructStat): NativeBatchFileIdentity =
    NativeBatchFileIdentity(stat.st_dev, stat.st_ino)

/** The provider adapter must attest a newly created empty document before it allows a write. */
internal interface RegularBatchDocuments {
    fun persistScope(tree: Uri)
    fun requireScope(tree: Uri)
    fun requireAvailableName(plan: RegularBatchExport.OutputPlan) {
        throw IOException("This batch destination cannot check an alternate filename.")
    }
    fun create(plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit): RegularBatchExport.Destination

    fun write(target: RegularBatchExport.Destination): OutputStream
    fun writeNativePng16(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): OutputStream =
        throw IOException("This batch destination cannot protect a native original.")
    fun read(target: RegularBatchExport.Destination): InputStream
    fun readNativeDelivery(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): InputStream =
        throw IOException("This batch destination cannot distinguish native output from its original.")
}

/** Read-only provider checks can finish before authorizing the returned create action. */
internal interface RegularBatchCreatePreflight {
    fun prepareCreate(plan: RegularBatchExport.OutputPlan): (() -> Unit) -> RegularBatchExport.Destination
}

internal class SafRegularBatchDocuments(private val resolver: ContentResolver) :
    RegularBatchDocuments, RegularBatchCreatePreflight {
    override fun persistScope(tree: Uri) {
        requireTree(tree)
        try {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            throw IOException("This folder cannot grant durable read and write access for batch export.")
        }
        requireScope(tree)
    }

    override fun requireScope(tree: Uri) {
        val id = requireTree(tree)
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission }) {
            throw IOException("The batch folder needs durable read and write access.")
        }
        val info = documentInfo(DocumentsContract.buildDocumentUriUsingTree(tree, id))
        if (info.id != id || info.mime != Document.MIME_TYPE_DIR ||
            info.flags and Document.FLAG_DIR_SUPPORTS_CREATE == 0) {
            throw IOException("This folder cannot create batch documents.")
        }
    }

    override fun requireAvailableName(plan: RegularBatchExport.OutputPlan) {
        val tree = Uri.parse(plan.scopeUri)
        requireScope(tree)
        checkedChildren(tree, requireTree(tree), plan)
    }

    override fun create(
        plan: RegularBatchExport.OutputPlan, beforeCreate: () -> Unit
    ): RegularBatchExport.Destination = prepareCreate(plan)(beforeCreate)

    override fun prepareCreate(plan: RegularBatchExport.OutputPlan): (() -> Unit) -> RegularBatchExport.Destination {
        val tree = Uri.parse(plan.scopeUri)
        requireScope(tree)
        val parentId = requireTree(tree)
        val existing = checkedChildren(tree, parentId, plan)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        return { beforeCreate ->
            beforeCreate()
            val created = DocumentsContract.createDocument(resolver, parent, plan.mime, plan.fileName)
                ?: throw IOException("The provider did not confirm the new batch file.")
            if (created.authority != tree.authority) throw IOException("The provider returned a different authority.")
            val createdId = DocumentsContract.getDocumentId(created)
            if (createdId == parentId || createdId in existing) {
                throw IOException("The provider did not return a fresh batch file.")
            }
            val child = DocumentsContract.buildDocumentUriUsingTree(tree, createdId)
            val confirmed = documentInfo(child)
            if (confirmed.id != createdId || confirmed.name != plan.fileName || confirmed.mime != plan.mime ||
                confirmed.bytes != 0L || confirmed.flags and Document.FLAG_SUPPORTS_WRITE == 0) {
                throw IOException("The provider could not attest the new empty batch file.")
            }
            RegularBatchExport.Destination(tree.toString(), child.toString(), objectKey(tree, createdId))
        }
    }

    private fun checkedChildren(
        tree: Uri, parentId: String, plan: RegularBatchExport.OutputPlan
    ): Set<String> {
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val existing = HashSet<String>()
        val rows = resolver.query(childUri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
            null, null, null) ?: throw IOException("The batch folder could not be checked for existing files.")
        rows.use {
            while (it.moveToNext()) {
                if (existing.size >= MAX_FOLDER_ENTRIES) throw IOException("Choose a folder with fewer files.")
                val id = it.getString(0) ?: throw IOException("The provider did not report a document identity.")
                val name = it.getString(1) ?: throw IOException("The provider did not report an existing file name.")
                if (!existing.add(id)) throw IOException("The provider returned duplicate document identities.")
                if (plan.matchesFileName(name)) {
                    throw IOException("This batch filename already exists. No existing file was changed.")
                }
            }
        }
        return existing
    }

    override fun write(target: RegularBatchExport.Destination): OutputStream {
        val uri = requireExactDestination(target)
        val info = documentInfo(uri)
        if (info.bytes != 0L || info.flags and Document.FLAG_SUPPORTS_WRITE == 0) {
            throw IOException("The new batch destination is no longer empty. It was left untouched.")
        }
        return resolver.openOutputStream(uri, "wt") ?: throw IOException("The batch destination could not be opened.")
    }

    override fun writeNativePng16(target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>): OutputStream {
        val uri = requireExactDestination(target)
        val info = documentInfo(uri)
        if (info.bytes != 0L || info.flags and Document.FLAG_SUPPORTS_WRITE == 0) {
            throw IOException("The new batch destination is no longer empty. It was left untouched.")
        }
        return openEmptyNativePng16BatchDestination(resolver, uri, originals)
    }

    override fun read(target: RegularBatchExport.Destination): InputStream {
        val uri = requireExactDestination(target)
        return resolver.openInputStream(uri) ?: throw IOException("The batch destination could not be read back.")
    }

    override fun readNativeDelivery(
        target: RegularBatchExport.Destination, originals: Set<NativeBatchFileIdentity>
    ): InputStream = openDistinctNativeBatchReadback(resolver, requireExactDestination(target), originals)

    private fun requireExactDestination(target: RegularBatchExport.Destination): Uri {
        val tree = Uri.parse(target.scopeUri)
        requireScope(tree)
        val uri = Uri.parse(target.uri)
        val id = DocumentsContract.getDocumentId(uri)
        if (uri != DocumentsContract.buildDocumentUriUsingTree(tree, id) ||
            objectKey(tree, id) != target.objectKey || documentInfo(uri).id != id) {
            throw IOException("The batch destination identity changed.")
        }
        return uri
    }

    private data class DocumentInfo(val id: String, val name: String, val mime: String, val bytes: Long?, val flags: Int)

    private fun documentInfo(uri: Uri): DocumentInfo {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS)
        val row = resolver.query(uri, columns, null, null, null)
            ?: throw IOException("The provider did not identify the selected document.")
        return row.use {
            if (!it.moveToFirst()) throw IOException("The selected document is unavailable.")
            val id = it.getString(0) ?: throw IOException("The selected document has no identity.")
            val name = it.getString(1) ?: throw IOException("The provider did not report the document name.")
            val mime = it.getString(2) ?: throw IOException("The provider did not report the document format.")
            val info = DocumentInfo(id, name, mime, if (it.isNull(3)) null else it.getLong(3), it.getInt(4))
            if (it.moveToNext()) throw IOException("The selected document identity is ambiguous.")
            info
        }
    }

    private fun requireTree(tree: Uri): String {
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || tree.authority.isNullOrEmpty() ||
            !DocumentsContract.isTreeUri(tree) || tree.fragment != null) {
            throw IOException("Pick one document folder for batch export.")
        }
        return DocumentsContract.getTreeDocumentId(tree)
    }

    private fun objectKey(tree: Uri, documentId: String) = tree.authority + ":" + documentId

    private companion object {
        const val MAX_FOLDER_ENTRIES = 4_096
    }
}

/** The same nontruncating descriptor is checked for aliases and used for the copy. */
internal fun openEmptyNativePng16BatchDestination(
    resolver: ContentResolver, uri: Uri, originals: Set<NativeBatchFileIdentity>
): OutputStream {
    val writer = resolver.openFileDescriptor(uri, "rw")
        ?: throw IOException("The native batch destination could not be opened.")
    try {
        val destination = requireDistinctNativeDestination(writer, originals)
        if (destination.st_size != 0L) {
            throw IOException("The batch destination is no longer empty. It was left untouched.")
        }
        Os.lseek(writer.fileDescriptor, 0L, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.AutoCloseOutputStream(writer)
    } catch (failure: Throwable) {
        try { writer.close() } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
        throw failure
    }
}

/** Keep the checked read descriptor for the digest rather than asking the provider to reopen it. */
internal fun openDistinctNativeBatchReadback(
    resolver: ContentResolver, uri: Uri, originals: Set<NativeBatchFileIdentity>
): InputStream {
    val reader = resolver.openFileDescriptor(uri, "r")
        ?: throw IOException("The native batch destination could not be read back.")
    try {
        requireDistinctNativeDestination(reader, originals)
        return ParcelFileDescriptor.AutoCloseInputStream(reader)
    } catch (failure: Throwable) {
        try { reader.close() } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
        throw failure
    }
}

private fun requireDistinctNativeDestination(
    descriptor: ParcelFileDescriptor, originals: Set<NativeBatchFileIdentity>
): StructStat {
    val destination = Os.fstat(descriptor.fileDescriptor)
    if (!OsConstants.S_ISREG(destination.st_mode)) {
        throw IOException("Choose a regular destination document to protect the native original.")
    }
    if (nativeBatchFileIdentity(destination) in originals) {
        throw IOException("The batch destination refers to the original. It was left untouched.")
    }
    return destination
}
