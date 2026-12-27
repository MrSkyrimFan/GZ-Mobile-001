package com.greenezone.gzphotoeditor

import android.provider.DocumentsContract
import java.security.MessageDigest

internal object S01SyntheticDocument {
    const val APP_PACKAGE = S01SyntheticDocumentsProvider.APP_PACKAGE
    const val TEST_PACKAGE = S01SyntheticDocumentsProvider.TEST_PACKAGE
    const val AUTHORITY = S01SyntheticDocumentsProvider.AUTHORITY
    const val ROOT_ID = S01SyntheticDocumentsProvider.ROOT_ID
    const val ROOT_TITLE = S01SyntheticDocumentsProvider.ROOT_TITLE
    const val ID = S01SyntheticDocumentsProvider.ID
    const val NAME = S01SyntheticDocumentsProvider.NAME
    const val MIME = S01SyntheticDocumentsProvider.MIME
    const val REVOKE = S01SyntheticDocumentsProvider.REVOKE
    const val READ_AUDIT = S01SyntheticDocumentsProvider.READ_AUDIT
    const val BYTES = S01SyntheticDocumentsProvider.BYTES
    const val SHA256 = S01SyntheticDocumentsProvider.SHA256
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
