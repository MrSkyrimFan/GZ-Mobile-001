package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal object S01SyntheticDocument {
    const val APP_PACKAGE = "com.greenezone.gzphotoeditor.phonetest.v29"
    const val TEST_PACKAGE = "$APP_PACKAGE.test"
    const val AUTHORITY = "$TEST_PACKAGE.s01.synthetic"
    const val ROOT_ID = "s01-synthetic-root"
    const val ROOT_TITLE = "GZ S01 synthetic original"
    const val ID = "s01-synthetic-tiff"
    const val NAME = "GZ-S01-owned-original.tiff"
    const val MIME = "image/tiff"
    const val REVOKE = "gz.s01.revokeSyntheticReadOnce"
    const val READ_AUDIT = "gz.s01.readSyntheticOpenAudit"
    const val BYTES = 922
    const val SHA256 = "8ca6506a23cd73d9d87d5d74ff730b2bf6bfa5288a79e2c6d31b614688d84e5e"
    val uri = DocumentsContract.buildDocumentUri(AUTHORITY, ID)

    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

internal data class S01TargetOpen(val startedAt: Long, val issuedAt: Long) {
    init {
        require(startedAt <= issuedAt)
    }

    fun completedWithin(window: LongRange): Boolean =
        startedAt in window && issuedAt in window

    fun overlaps(window: LongRange): Boolean =
        startedAt <= window.last && issuedAt >= window.first
}

/** Check-only SAF root. The document and the one grant transition belong to this guest. */
class S01SyntheticDocumentsProvider : DocumentsProvider() {
    private val revokeStarted = AtomicBoolean()
    private val appOpens = mutableListOf<S01TargetOpen>()
    private lateinit var fixture: File
    private var targetUid = -1

    override fun onCreate(): Boolean {
        val owner = requireNotNull(context)
        check(owner.packageName == S01SyntheticDocument.TEST_PACKAGE)
        targetUid = owner.packageManager.getPackageUid(S01SyntheticDocument.APP_PACKAGE, 0)
        fixture = File(owner.filesDir, S01SyntheticDocument.NAME)
        val bytes = Base64.decode(TIFF16, Base64.DEFAULT)
        check(bytes.size == S01SyntheticDocument.BYTES)
        check(S01SyntheticDocument.digest(bytes) == S01SyntheticDocument.SHA256)
        if (!fixture.exists()) {
            Files.write(fixture.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        }
        check(fixture.isFile && fixture.length() == bytes.size.toLong())
        check(fixture.readBytes().contentEquals(bytes))
        return true
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = row(
        projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_ICON),
        mapOf(Root.COLUMN_ROOT_ID to S01SyntheticDocument.ROOT_ID,
            Root.COLUMN_DOCUMENT_ID to S01SyntheticDocument.ROOT_ID,
            Root.COLUMN_TITLE to S01SyntheticDocument.ROOT_TITLE,
            Root.COLUMN_FLAGS to Root.FLAG_LOCAL_ONLY,
            Root.COLUMN_MIME_TYPES to S01SyntheticDocument.MIME,
            Root.COLUMN_ICON to android.R.drawable.ic_menu_gallery)
    )

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        document(documentId, projection)

    override fun queryChildDocuments(
        parentDocumentId: String, projection: Array<out String>?, sortOrder: String?
    ): Cursor {
        if (parentDocumentId != S01SyntheticDocument.ROOT_ID) throw FileNotFoundException()
        return document(S01SyntheticDocument.ID, projection)
    }

    override fun openDocument(
        documentId: String, mode: String, signal: CancellationSignal?
    ): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        if (documentId != S01SyntheticDocument.ID || mode != "r") throw FileNotFoundException()
        val caller = try {
            Binder.getCallingUidOrThrow()
        } catch (_: IllegalStateException) {
            // The provider's own resolver can resolve its local transport in-process.
            check(Binder.getCallingUid() == Process.myUid())
            Process.myUid()
        }
        val openedAt = SystemClock.elapsedRealtimeNanos()
        val descriptor = ParcelFileDescriptor.open(fixture, ParcelFileDescriptor.MODE_READ_ONLY)
        val issuedAt = SystemClock.elapsedRealtimeNanos()
        if (caller == targetUid) synchronized(appOpens) {
            appOpens.add(S01TargetOpen(openedAt, issuedAt))
        }
        return descriptor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != S01SyntheticDocument.REVOKE && method != S01SyntheticDocument.READ_AUDIT) {
            return super.call(method, arg, extras)
        }

        // ContentProvider.call does not enforce the document's read permission for this method.
        val owner = requireNotNull(context)
        val caller = Binder.getCallingUidOrThrow()
        val providerUid = Process.myUid()
        if (arg != S01SyntheticDocument.ID || extras != null ||
            caller != targetUid || caller == providerUid ||
            callingPackage != S01SyntheticDocument.APP_PACKAGE ||
            UserHandle.getUserHandleForUid(caller) != Process.myUserHandle() ||
            owner.checkUriPermission(S01SyntheticDocument.uri, Binder.getCallingPid(), caller,
                Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("S01 control requires the registered app and this document's read grant")
        }
        val opens = synchronized(appOpens) { appOpens.toList() }
        val receipt = Bundle().apply {
            putString("uri", S01SyntheticDocument.uri.toString())
            putInt("providerUid", providerUid)
            putInt("callerUid", caller)
            putString("providerPackage", owner.packageName)
            putLongArray("appOpenStarted", opens.map(S01TargetOpen::startedAt).toLongArray())
            putLongArray("appOpenIssued", opens.map(S01TargetOpen::issuedAt).toLongArray())
        }
        if (method == S01SyntheticDocument.READ_AUDIT) return receipt
        check(revokeStarted.compareAndSet(false, true)) { "S01 revoke is single use" }

        val identity = Binder.clearCallingIdentity()
        try {
            revokeDocumentPermission(S01SyntheticDocument.ID)
            val bytes = requireNotNull(owner.contentResolver.openInputStream(S01SyntheticDocument.uri)).use {
                it.readBytes()
            }
            val digest = S01SyntheticDocument.digest(bytes)
            check(bytes.size == S01SyntheticDocument.BYTES && digest == S01SyntheticDocument.SHA256)
            return receipt.apply {
                putString("digest", digest)
                putInt("length", bytes.size)
            }
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun document(id: String, projection: Array<out String>?): Cursor {
        val details = when (id) {
            S01SyntheticDocument.ROOT_ID -> mapOf(
                Document.COLUMN_DOCUMENT_ID to id, Document.COLUMN_DISPLAY_NAME to S01SyntheticDocument.ROOT_TITLE,
                Document.COLUMN_MIME_TYPE to Document.MIME_TYPE_DIR, Document.COLUMN_FLAGS to 0)
            S01SyntheticDocument.ID -> mapOf(
                Document.COLUMN_DOCUMENT_ID to id, Document.COLUMN_DISPLAY_NAME to S01SyntheticDocument.NAME,
                Document.COLUMN_MIME_TYPE to S01SyntheticDocument.MIME, Document.COLUMN_FLAGS to 0,
                Document.COLUMN_SIZE to S01SyntheticDocument.BYTES.toLong())
            else -> throw FileNotFoundException()
        }
        return row(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE), details)
    }

    private fun row(columns: Array<out String>, fields: Map<String, Any>): Cursor =
        MatrixCursor(columns).apply { addRow(columns.map(fields::get)) }

    private companion object {
        // 5 by 4 uncompressed TIFF16, embedded sRGB profile, constant RGB16 (24000, 18000, 9000).
        const val TIFF16 = """
            SUkqAAgAAAAQAAABBAABAAAABQAAAAEBBAABAAAABAAAAAIBAwADAAAAzgAAAAMBAwABAAAAAQAAAAYBAwABAAAAAgAAABEB
            BAABAAAAIgMAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAABAAAABcBBAABAAAAeAAAABoBBQABAAAA2gAAABsB
            BQABAAAA2gAAABwBAwABAAAAAQAAACgBAwABAAAAAgAAAFMBAwADAAAA1AAAAHOHBwBAAgAA4gAAAAAAAAAQABAAEAABAAEA
            AQBIAAAAAQAAAAAAAkAAAAAABDAAAG1udHJSR0IgWFlaIAfqAAsAHAAAAAAAAGFjc3AAAAAAAAAAAQAAAAAAAAAAAAAAAAAA
            AAAAAAABAAD21gABAAAAANMtAAAAAKPN34V6811VwLDvvyr7FgYAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACmRl
            c2MAAAD8AAAAQGNwcnQAAAE8AAAAaHd0cHQAAAGkAAAAFGNoYWQAAAG4AAAALHJYWVoAAAHkAAAAFGdYWVoAAAH4AAAAFGJY
            WVoAAAIMAAAAFHJUUkMAAAIgAAAAIGdUUkMAAAIgAAAAIGJUUkMAAAIgAAAAIG1sdWMAAAAAAAAAAQAAAAxlblVTAAAAJAAA
            ABwARwBaACAARQBkAGkAdABvAHIAIABQAHIAbwAgAHMAUgBHAEJtbHVjAAAAAAAAAAEAAAAMZW5VUwAAAEwAAAAcAEMAbwBw
            AHkAcgBpAGcAaAB0ACAAMgAwADIANgAgAEcAcgBlAGUAbgBlAHoAbwBuAGUAIABTAG8AZgB0AHcAYQByAGUAIABMAEwAQ1hZ
            WiAAAAAAAAD21gABAAAAANMtc2YzMgAAAAAAAQxCAAAF3v//8yUAAAeTAAD9kP//+6H///2iAAAD3AAAwG5YWVogAAAAAAAA
            b6AAADj1AAADkFhZWiAAAAAAAABilwAAt4cAABjZWFlaIAAAAAAAACSfAAAPhAAAtsRwYXJhAAAAAAADAAAAAmZmAADypwAA
            DVkAABPQAAAKW8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8B
            dUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoIw==
        """
    }
}
