package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageHistory
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** Acknowledged Collage roots are independent of named work, tile drafts, and exports. */
internal object CollageRootRecoveryStore {
    private const val MAGIC = "GZ-COLLAGE-ROOT-1"
    private const val NAMED_BASELINE_MAGIC = "GZ-COLLAGE-ROOT-2"
    private const val MAX_BYTES = 12_000_000L
    private const val MAX_HISTORY = CollageHistory.LIMIT
    private const val MAX_RECIPES = 3 + 6 * MAX_HISTORY
    private const val MAX_TILE_REVISIONS = 4096
    private val digest = Regex("[0-9a-f]{64}")

    data class Draft(val document: CollageDocument, val session: CollageWorkspaceSession) {
        internal fun recipes(): List<CollageDocument> = buildList {
            add(document)
            add(checkNotNull(session.entryDocument))
            add(session.savedDocument)
            for (history in listOf(session.history, session.entryHistory, session.savedHistory)) {
                addAll(history.undo)
                addAll(history.redo)
            }
        }.distinct()

        fun verify(context: Context, checkActive: () -> Unit) = verify(context, null, checkActive)

        fun verify(context: Context, selected: Pair<String, ProMaskSourceRef>?, checkActive: () -> Unit) {
            val sources = recipes().flatMap { recipe ->
                recipe.photos.map { photo -> photo.uri to checkNotNull(photo.sourceIdentity) }
            }.distinct()
            if (selected != null) check(selected in sources)
            val ordered = if (selected == null) sources else listOf(selected) + sources.filterNot { it == selected }
            for ((uri, identity) in ordered) {
                checkActive()
                try {
                    ProMaskSource.snapshot(context, Uri.parse(uri), identity, checkActive).close()
                } catch (failure: IOException) {
                    throw UnavailableOriginal(uri, identity, failure)
                } catch (failure: SecurityException) {
                    throw UnavailableOriginal(uri, identity, failure)
                }
            }
            session.savedProject?.let { reference ->
                checkActive()
                val named = CollageStore.loadNamed(context, reference.name)
                val originalBaseline = session.savedOriginalDocument ?: session.savedDocument
                check(named != null && named.project == reference && named.content == originalBaseline) {
                    "The saved collage changed."
                }
            }
        }
    }

    class UnavailableOriginal(val uri: String, val identity: ProMaskSourceRef, cause: Exception) :
        IOException("An original collage photo could not be verified.", cause)

    data class Snapshot(val draft: Draft?, val version: String?) {
        fun canRelink(original: UnavailableOriginal, allowNamed: Boolean = false): Boolean = draft?.let {
            val missingNamedSource = allowNamed && original.cause !is ProMaskSource.Changed &&
                original.cause !is ProMaskSource.TooLarge
            (it.session.savedProject == null || missingNamedSource) && it.session.recoveredTileVersion == null &&
                it.document.photos.any { photo -> photo.uri == original.uri && photo.sourceIdentity == original.identity }
        } == true

        fun rebinding(original: UnavailableOriginal, replacement: Uri, allowNamed: Boolean = false): Draft {
            check(canRelink(original, allowNamed))
            require(replacement.scheme == "content")
            val old = checkNotNull(draft)
            val newUri = replacement.toString()
            if (newUri == original.uri) return old
            fun relinkDocument(document: CollageDocument): CollageDocument = document.copy(photos = document.photos.map {
                if (it.uri == original.uri && it.sourceIdentity == original.identity) it.copy(uri = newUri) else it
            })
            fun relinkHistory(history: CollageHistory) =
                CollageHistory(history.undo.map(::relinkDocument), history.redo.map(::relinkDocument))
            val next = relinkDocument(old.document)
            val session = old.session
            val revision = Math.addExact(session.contentRevision, 1L)
            val moved = old.document.photos.zip(next.photos).filter { (before, after) -> before != after }
                .associate { (_, after) -> after.id to revision }
            val saved = relinkDocument(session.savedDocument)
            val namedBaseline = session.savedOriginalDocument ?: session.savedDocument
            return Draft(next, session.copy(
                entryDocument = relinkDocument(checkNotNull(session.entryDocument)),
                entryHistory = relinkHistory(session.entryHistory),
                history = relinkHistory(session.history),
                savedDocument = saved,
                savedHistory = relinkHistory(session.savedHistory),
                savedOriginalDocument = namedBaseline.takeIf { session.savedProject != null && it != saved },
                contentRevision = revision,
                tileRevisions = session.tileRevisions + moved
            ))
        }
    }
    class RecoveryCopiesOccupied : IOException()
    class RelinkHasPendingTile : IOException("A separate tile edit still depends on this original. Both recovery copies were kept.")

    enum class Slot(val fileName: String) {
        PRIMARY("gz_collage_last_root"),
        RESUMED_TILE("gz_collage_resumed_tile_root")
    }

    data class Retirement(val previous: Snapshot, val version: String, val slot: Slot)

    private fun file(context: Context, slot: Slot) = File(context.filesDir, slot.fileName)

    @Synchronized fun read(context: Context, slot: Slot = Slot.PRIMARY): Snapshot = read(file(context, slot))

    @Synchronized fun publish(context: Context, expected: Snapshot, draft: Draft, slot: Slot = Slot.PRIMARY,
        preserveOtherOwner: Boolean = false, onCandidateVerified: (() -> Unit)? = null,
        checkActive: () -> Unit): Snapshot {
        val path = file(context, slot)
        val previous = read(path)
        check(previous.version == expected.version) { "Collage recovery changed." }
        previous.draft?.let { old ->
            val sameOwner = old.session.documentId == draft.session.documentId
            check(sameOwner || slot == Slot.PRIMARY && !preserveOtherOwner) {
                "Another collage still occupies this recovery copy."
            }
            if (sameOwner) {
                check(old.session.contentRevision <= draft.session.contentRevision) { "An older collage was queued." }
                if (old.session.contentRevision == draft.session.contentRevision) {
                    check(old.document == draft.document && old.session.history == draft.session.history) {
                        "Different edits share the same collage revision."
                    }
                }
            }
        }
        if (previous.draft == draft) return previous
        val payload = encode(draft, checkActive)
        checkActive()
        return Snapshot(draft, commit(path, payload, onCandidateVerified = onCandidateVerified,
            checkActive = checkActive))
    }

    @Synchronized fun discardOwned(context: Context, ownerId: String, expectedVersion: String?,
        slot: Slot = Slot.PRIMARY): Retirement? {
        val path = file(context, slot)
        val current = read(path)
        if (current.draft?.session?.documentId != ownerId) return null
        if (current.version != expectedVersion) throw IOException("A newer collage recovery copy already exists.")
        val empty = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeUTF(MAGIC)
                it.writeBoolean(false)
                it.writeUTF(UUID.randomUUID().toString())
            }
        }
        return Retirement(current, commit(path, empty.toByteArray()) {}, slot)
    }

    @Synchronized fun undoRetirement(context: Context, retired: Retirement) {
        val path = file(context, retired.slot)
        val current = read(path)
        if (current.version != retired.version || current.draft != null) return
        val draft = checkNotNull(retired.previous.draft)
        val bytes = encode(draft) {}
        check(NamedProjectIdentity.version(bytes) == retired.previous.version)
        commit(path, bytes) {}
    }

    private fun commit(path: File, bytes: ByteArray, onCandidateVerified: (() -> Unit)? = null,
        checkActive: () -> Unit): String =
        NamedProjectIdentity.publish(path, bytes, MAX_BYTES) { base, encoded, cap ->
            checkActive()
            NamedProjectIdentity.verify(base, encoded, cap)
            onCandidateVerified?.invoke()
            checkActive()
        }

    private fun validUuid(id: String) = UUID.fromString(id).let { it != UUID(0, 0) && it.toString() == id }

    private fun validate(draft: Draft) {
        val s = draft.session
        require(validUuid(s.documentId) && s.contentRevision >= 0)
        require(s.selectedPhoto in 0..draft.document.photos.lastIndex.coerceAtLeast(0))
        require(s.tileRevisions.size <= MAX_TILE_REVISIONS)
        require(s.tileRevisions.all { (id, revision) -> id.length in 1..64 && revision in 1..s.contentRevision })
        require(s.recoveredTileVersion == null || digest.matches(s.recoveredTileVersion))
        s.savedProject?.let { ref ->
            require(ref.kind == ProjectKind.COLLAGE && validUuid(ref.id) && digest.matches(ref.version))
            require(ref.name.isNotBlank() && CollageStore.normalizedName(ref.name) == ref.name)
            require(s.savedDocument.photos.isNotEmpty())
        } ?: require(s.savedDocument == CollageDocument() && s.savedHistory == CollageHistory() &&
            s.savedOriginalDocument == null)
        s.savedOriginalDocument?.let { baseline ->
            require(baseline != s.savedDocument && baseline.photos.size == s.savedDocument.photos.size &&
                baseline.photos.all { it.sourceIdentity != null })
            val working = baseline.copy(photos = baseline.photos.zip(s.savedDocument.photos).map { (old, linked) ->
                old.copy(uri = linked.uri)
            })
            require(working == s.savedDocument)
        }
        for (history in listOf(s.history, s.entryHistory, s.savedHistory)) {
            require(history.undo.size <= MAX_HISTORY && history.redo.size <= MAX_HISTORY)
        }
        require(draft.recipes().all { recipe -> recipe.photos.all { it.sourceIdentity != null } })
    }

    internal fun encodeNestedParent(draft: Draft, checkActive: () -> Unit): ByteArray =
        encode(draft, checkActive)

    internal fun decodeNestedParent(bytes: ByteArray): Draft? {
        if (bytes.size.toLong() !in 1L..MAX_BYTES) return null
        return DataInputStream(ByteArrayInputStream(bytes)).use { decode(it, bytes.size.toLong()) }?.draft
    }

    private fun encode(draft: Draft, checkActive: () -> Unit): ByteArray {
        validate(draft)
        val s = draft.session
        val namedBaseline = s.savedOriginalDocument
        val recipes = (draft.recipes() + listOfNotNull(namedBaseline)).distinct()
        val index = recipes.withIndex().associate { (i, recipe) -> recipe to i }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF(if (namedBaseline == null) MAGIC else NAMED_BASELINE_MAGIC)
            out.writeBoolean(true)
            out.writeInt(recipes.size)
            for (recipe in recipes) {
                checkActive()
                val encoded = CollageStore.encodeRecovery(recipe)
                require(CollageStore.decodeRecovery(encoded) == recipe)
                val payload = encoded.toByteArray(UTF_8)
                require(payload.size <= CollageStore.MAX_BYTES && bytes.size().toLong() + payload.size + 4 <= MAX_BYTES)
                out.writeInt(payload.size)
                out.write(payload)
            }
            out.writeShort(index.getValue(draft.document))
            out.writeShort(index.getValue(checkNotNull(s.entryDocument)))
            out.writeShort(index.getValue(s.savedDocument))
            for (history in listOf(s.history, s.entryHistory, s.savedHistory)) {
                for (side in listOf(history.undo, history.redo)) {
                    out.writeInt(side.size)
                    side.forEach { out.writeShort(index.getValue(it)) }
                }
            }
            out.writeUTF(s.documentId)
            out.writeLong(s.contentRevision)
            out.writeInt(s.selectedPhoto)
            out.writeUTF(s.section.name)
            out.writeUTF(s.control.name)
            out.writeBoolean(s.toolsVisible)
            out.writeBoolean(s.toolsExpanded)
            out.writeUTF(s.recoveredTileVersion.orEmpty())
            val ref = s.savedProject
            out.writeBoolean(ref != null)
            if (ref != null) {
                out.writeUTF(ref.id)
                out.writeUTF(ref.name)
                out.writeUTF(ref.version)
            }
            out.writeInt(s.tileRevisions.size)
            s.tileRevisions.toSortedMap().forEach { (id, revision) ->
                out.writeUTF(id)
                out.writeLong(revision)
            }
            namedBaseline?.let { out.writeShort(index.getValue(it)) }
        }
        require(bytes.size().toLong() <= MAX_BYTES)
        val encoded = bytes.toByteArray()
        val decoded = DataInputStream(ByteArrayInputStream(encoded)).use { decode(it, encoded.size.toLong()) }
        check(decoded?.draft == draft) { "The collage recovery copy could not be read back." }
        return encoded
    }

    private fun decode(stream: DataInputStream, length: Long): Snapshot? {
        val magic = stream.readUTF()
        if (magic != MAGIC && magic != NAMED_BASELINE_MAGIC) return null
        val hasNamedBaseline = magic == NAMED_BASELINE_MAGIC
        if (!stream.readBoolean()) {
            if (hasNamedBaseline || !validUuid(stream.readUTF()) || stream.read() != -1) return null
            return Snapshot(null, null)
        }
        val count = stream.readInt()
        val maxRecipes = MAX_RECIPES + if (hasNamedBaseline) 1 else 0
        if (count !in 1..maxRecipes) return null
        var consumed = 0L
        val recipes = List(count) {
            val size = stream.readInt()
            consumed += 4L + size
            if (size !in 1..CollageStore.MAX_BYTES || consumed >= length) return null
            val bytes = ByteArray(size).also(stream::readFully)
            val recipe = CollageStore.decodeRecovery(bytes.toString(UTF_8)) ?: return null
            if (!CollageStore.encodeRecovery(recipe).toByteArray(UTF_8).contentEquals(bytes))
                return null
            recipe
        }
        if (recipes.distinct().size != count) return null
        fun recipe(): CollageDocument = recipes.getOrNull(stream.readUnsignedShort())
            ?: throw IOException("Unknown collage recovery recipe.")
        fun side(): List<CollageDocument> {
            val size = stream.readInt()
            if (size !in 0..MAX_HISTORY) throw IOException("Invalid collage recovery history.")
            return List(size) { recipe() }
        }
        val active = recipe()
        val entry = recipe()
        val saved = recipe()
        val history = CollageHistory(side(), side())
        val entryHistory = CollageHistory(side(), side())
        val savedHistory = CollageHistory(side(), side())
        val owner = stream.readUTF()
        val revision = stream.readLong()
        val selected = stream.readInt()
        val section = CollageSection.valueOf(stream.readUTF())
        val control = FrameControl.valueOf(stream.readUTF())
        val visible = stream.readBoolean()
        val expanded = stream.readBoolean()
        val tileVersion = stream.readUTF().ifBlank { null }
        val named = if (stream.readBoolean()) NamedProjectRef(ProjectKind.COLLAGE,
            stream.readUTF(), stream.readUTF(), stream.readUTF()) else null
        val tileCount = stream.readInt()
        if (tileCount !in 0..MAX_TILE_REVISIONS) return null
        val tiles = buildMap {
            repeat(tileCount) {
                val id = stream.readUTF()
                if (containsKey(id)) throw IOException("Duplicate collage recovery tile.")
                put(id, stream.readLong())
            }
        }
        val namedBaseline = if (hasNamedBaseline) recipe() else null
        if (stream.read() != -1) return null
        val draft = Draft(active, CollageWorkspaceSession(
            selectedPhoto = selected, history = history, section = section, control = control,
            toolsVisible = visible, savedDocument = saved, documentId = owner, entryDocument = entry,
            savedProject = named, savedHistory = savedHistory, entryHistory = entryHistory,
            contentRevision = revision, tileRevisions = tiles, toolsExpanded = expanded,
            recoveredTileVersion = tileVersion, savedOriginalDocument = namedBaseline
        ))
        validate(draft)
        return Snapshot(draft, null)
    }

    private fun read(path: File): Snapshot {
        val payload = NamedProjectIdentity.readPayload(path, MAX_BYTES) { input, length ->
            decode(DataInputStream(input), length)
        }
        if (payload != null) return payload.content.copy(version = payload.version)
        if (path.exists() || File(path.path + ".bak").exists())
            throw IOException("The last collage recovery copy is damaged.")
        return Snapshot(null, null)
    }
}
