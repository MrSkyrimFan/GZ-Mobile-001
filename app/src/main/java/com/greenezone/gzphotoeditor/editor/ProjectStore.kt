package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.Base64

data class SavedProject(
    val name: String,
    val image: Uri,
    val document: EditDocument,
    val linkedWork: NativeManifestRef? = null,
    val ordinaryOriginalProof: ProMaskSourceRef? = null
)

internal data class SavedPhotoProjectMetadata(
    val project: NamedProjectRef,
    val byteCount: Long,
    val readable: Boolean
)

/** Up to twelve named local projects; original photos stay in the system media store. */
object ProjectStore {
    private const val ORIGINAL_PROOF_PREFIX = "gz-photo-original:"
    private const val ORIGINAL_PROOF_HEADER = ORIGINAL_PROOF_PREFIX + "1"
    private const val MAX_ORIGINAL_URI_CHARS = 4_096
    // Allow base64url for a UTF-8 URI, plus the fixed proof fields.
    private const val MAX_ORIGINAL_PROOF_HEADER_CHARS = 4 * MAX_ORIGINAL_URI_CHARS + 128
    private val names = compareBy<PhotoProjectFiles.Record> { it.project.name.lowercase() }

    private fun index(
        context: Context,
        verifyIndex: (File, ByteArray, Long) -> Unit = NamedProjectIdentity::verify,
        onDecode: (() -> Unit)? = null
    ): List<PhotoProjectFiles.Record> {
        val cutover = PhotoProjectFiles.cutoverEstablished(context)
        val existing = PhotoProjectFiles.readIndex(context)
        if (cutover) return existing ?: throw IOException("The Regular project index is unavailable")
        if (existing != null) {
            // An interruption after the full index committed leaves it complete.
            // No writes through the new store are allowed until this marker is verified.
            PhotoProjectFiles.publishCutover(context)
            return existing
        }
        PhotoProjectFiles.cleanUnreferenced(context, emptyList())
        val migrated = LegacyPhotoProjects.migrate(context, onDecode).sortedWith(names)
        PhotoProjectFiles.publishIndex(context, migrated, verifyIndex)
        PhotoProjectFiles.publishCutover(context)
        return migrated
    }

    @Synchronized
    internal fun listMetadata(
        context: Context,
        verifyIndex: (File, ByteArray, Long) -> Unit = NamedProjectIdentity::verify,
        onDecode: (() -> Unit)? = null
    ): List<SavedPhotoProjectMetadata>? = try {
        index(context, verifyIndex, onDecode).map { PhotoProjectFiles.metadata(context, it) }
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    /** Compatibility for older callers that explicitly request every editable recipe. */
    @Synchronized fun load(context: Context): List<SavedProject> = try {
        index(context).mapNotNull { row ->
            try { loadRecord(context, row)?.content } catch (_: Exception) { null }
        }
    } catch (_: OutOfMemoryError) { emptyList() } catch (_: Exception) { emptyList() }

    fun normalizedName(input: String): String = input.trim().replace(Regex("\\s+"), " ").take(28)

    private fun storedName(rows: List<PhotoProjectFiles.Record>, input: String): String =
        if (input.isNotBlank() && rows.any { it.project.name == input }) input else normalizedName(input)

    private fun encodeUri(uri: Uri): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(uri.toString().toByteArray(Charsets.UTF_8))

    private fun isVerifiedOriginalUri(uri: Uri): Boolean =
        uri.scheme == "content" && !uri.authority.isNullOrBlank() && uri.toString().length <= MAX_ORIGINAL_URI_CHARS

    private fun encodeOriginalProofHeader(uri: Uri, proof: ProMaskSourceRef): String = listOf(
        ORIGINAL_PROOF_HEADER, encodeUri(uri), proof.sha256, proof.bytes.toString(),
        proof.size.width.toString(), proof.size.height.toString()
    ).joinToString("\t")

    private fun decodeOriginalProofHeader(header: String): Pair<Uri, ProMaskSourceRef>? {
        val fields = header.split('\t', limit = 7)
        if (fields.size != 6 || fields[0] != ORIGINAL_PROOF_HEADER) return null
        val bytes = fields[3].toLongOrNull() ?: return null
        val width = fields[4].toIntOrNull() ?: return null
        val height = fields[5].toIntOrNull() ?: return null
        return try {
            val uri = Uri.parse(String(Base64.getUrlDecoder().decode(fields[1]), Charsets.UTF_8))
            val proof = ProMaskSourceRef(fields[2], bytes, ProPixelSize(width, height))
            if (!isVerifiedOriginalUri(uri) || encodeOriginalProofHeader(uri, proof) != header) null
            else uri to proof
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun decodeRecord(name: String, value: String, onDecode: (() -> Unit)?): SavedProject? {
        val split = value.indexOf('\n')
        if (split <= 0 || value.length - split - 1 > EditDocumentCodec.MAX_ENCODED_CHARS) return null
        val (uri, proof) = if (value.startsWith(ORIGINAL_PROOF_PREFIX)) {
            if (split > MAX_ORIGINAL_PROOF_HEADER_CHARS) return null
            decodeOriginalProofHeader(value.substring(0, split)) ?: return null
        } else {
            Uri.parse(String(Base64.getUrlDecoder().decode(value.substring(0, split)), Charsets.UTF_8)) to null
        }
        if (uri.scheme != "content") return null
        onDecode?.invoke()
        val document = EditDocumentCodec.decodeSelectedRecipe(value, split + 1) ?: return null
        return SavedProject(name, uri, document, ordinaryOriginalProof = proof)
    }

    private fun loadRecord(
        context: Context,
        row: PhotoProjectFiles.Record,
        onDecode: (() -> Unit)? = null
    ): NamedProject<SavedProject>? {
        if (!PhotoProjectFiles.metadata(context, row).readable) return null
        val content = PhotoProjectFiles.readRecord(context, row, onDecode) ?: return null
        return NamedProject(row.project, content)
    }

    @Synchronized fun loadNamed(context: Context, name: String): NamedProject<SavedProject>? = try {
        val rows = index(context)
        val canonical = storedName(rows, name)
        rows.firstOrNull { it.project.name == canonical }?.let { loadRecord(context, it) }
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    @Synchronized
    internal fun loadNamed(
        context: Context,
        expected: NamedProjectRef,
        onDecode: (() -> Unit)? = null
    ): NamedProject<SavedProject>? = try {
        index(context).firstOrNull { it.project == expected }
            ?.let { loadRecord(context, it, onDecode) }
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    fun save(context: Context, nameInput: String, image: Uri, document: EditDocument): Boolean =
        write(context, nameInput, image, document, null, NamedProjectIdentity::verify) is ProjectSaveResult.Saved

    fun saveNamed(context: Context, intent: ProjectSaveIntent, image: Uri,
        document: EditDocument): ProjectSaveResult =
        saveNamed(context, intent, image, document, ordinaryOriginalProof = null)

    internal fun saveNamed(
        context: Context,
        intent: ProjectSaveIntent,
        image: Uri,
        document: EditDocument,
        ordinaryOriginalProof: ProMaskSourceRef?
    ): ProjectSaveResult = write(context, intent.requestedName, image, document, intent,
        NamedProjectIdentity::verify, ordinaryOriginalProof = ordinaryOriginalProof)

    internal fun saveNamed(
        context: Context,
        intent: ProjectSaveIntent,
        image: Uri,
        document: EditDocument,
        verifyIndex: (File, ByteArray, Long) -> Unit
    ): ProjectSaveResult = write(context, intent.requestedName, image, document, intent, verifyIndex)

    internal fun saveLinkedNamed(
        context: Context, intent: ProjectSaveIntent, image: Uri,
        document: EditDocument, linkedWork: NativeManifestRef
    ): ProjectSaveResult = write(context, intent.requestedName, image, document, intent,
        NamedProjectIdentity::verify, linkedWork)

    @Synchronized
    internal fun namedManifests(context: Context): Set<NativeManifestRef>? = try {
        val rows = PhotoProjectFiles.readIndex(context)
        if (rows == null && PhotoProjectFiles.cutoverEstablished(context)) null
        else rows.orEmpty().mapNotNullTo(mutableSetOf()) { row ->
            if (!row.readable) null else row.generation?.let { generation ->
                NativeWorkCodec.peekManifest(PhotoProjectFiles.payloadFile(context, generation))
            }
        }
    } catch (_: Exception) { null }

    @Synchronized
    private fun write(
        context: Context,
        nameInput: String,
        image: Uri,
        document: EditDocument,
        intent: ProjectSaveIntent?,
        verifyIndex: (File, ByteArray, Long) -> Unit,
        linkedWork: NativeManifestRef? = null,
        ordinaryOriginalProof: ProMaskSourceRef? = null
    ): ProjectSaveResult {
        if (image.scheme != "content")
            return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
        if (ordinaryOriginalProof != null && (linkedWork != null || !isVerifiedOriginalUri(image)))
            return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
        if (intent?.expectedProject?.kind?.let { it != ProjectKind.PHOTO } == true)
            return ProjectSaveResult.Rejected(ProjectSaveFailure.TARGET_CHANGED)
        return try {
            val rows = index(context)
            val name = storedName(rows, nameInput)
            if (name.isBlank()) return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_NAME)
            val current = rows.firstOrNull { it.project.name == name }
            if (intent != null) NamedProjectIdentity.authorize(ProjectKind.PHOTO, intent, current?.project)
                ?.let { return it }
            if (current == null && rows.size >= PhotoProjectFiles.LIMIT)
                return ProjectSaveResult.Rejected(ProjectSaveFailure.FULL)

            val bytes = linkedWork?.let(NativeWorkCodec::namedBytes) ?: run {
                val header = ordinaryOriginalProof?.let { encodeOriginalProofHeader(image, it) } ?: encodeUri(image)
                (header + "\n" + EditDocumentCodec.encodeBounded(document)).toByteArray(Charsets.UTF_8)
            }
            if (bytes.size.toLong() > PhotoProjectFiles.MAX_RECORD_BYTES)
                return ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
            val version = NamedProjectIdentity.version(bytes)
            val id = current?.project?.id ?:
                NamedProjectIdentity.reserve(context, ProjectKind.PHOTO, name, payloadExists = false)
            val project = NamedProjectRef(ProjectKind.PHOTO, id, name, version)
            val result = ProjectSaveResult.Saved(project)
            val generation = PhotoProjectFiles.writeRecord(context, bytes, version)
            val row = PhotoProjectFiles.Record(project, bytes.size.toLong(), true, generation)
            val revised = if (current == null) rows + row else rows.map { if (it === current) row else it }
            val nextRows = revised.sortedWith(names)
            PhotoProjectFiles.publishIndex(context, nextRows, verifyIndex)
            // After commit, cleanup is independent of the user-visible acknowledgement.
            cleanObsoleteRecords(context, nextRows)
            result
        } catch (_: EditDocumentCodec.RecipeTooLarge) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: OutOfMemoryError) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: Exception) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
        }
    }

    fun deleteNamed(context: Context, expected: NamedProjectRef): Boolean =
        deleteNamed(context, expected, NamedProjectIdentity::verify)

    @Synchronized
    internal fun deleteNamed(
        context: Context,
        expected: NamedProjectRef,
        verifyIndex: (File, ByteArray, Long) -> Unit
    ): Boolean = try {
        val rows = index(context)
        val current = rows.firstOrNull { it.project == expected }
        if (current == null) false else {
            deleteRecord(context, rows, current, verifyIndex)
            true
        }
    } catch (_: OutOfMemoryError) { false } catch (_: Exception) { false }

    @Synchronized
    fun delete(context: Context, name: String): Boolean = try {
        val rows = index(context)
        val canonical = storedName(rows, name)
        rows.firstOrNull { it.project.name == canonical }?.let {
            deleteRecord(context, rows, it, NamedProjectIdentity::verify)
        }
        true
    } catch (_: OutOfMemoryError) { false } catch (_: Exception) { false }

    private fun deleteRecord(
        context: Context,
        rows: List<PhotoProjectFiles.Record>,
        current: PhotoProjectFiles.Record,
        verifyIndex: (File, ByteArray, Long) -> Unit
    ) {
        val nextRows = rows.filterNot { it === current }
        PhotoProjectFiles.publishIndex(context, nextRows, verifyIndex)
        cleanObsoleteRecords(context, nextRows)
    }

    private fun cleanObsoleteRecords(context: Context, retained: List<PhotoProjectFiles.Record>) {
        try { PhotoProjectFiles.cleanUnreferenced(context, retained) }
        catch (_: OutOfMemoryError) { }
        catch (_: Exception) { }
    }
}
