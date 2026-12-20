package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.CurveChannel
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularFrameControl
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** Settled nested Regular work. The parent tile is changed only by its separate Done action. */
data class CollageChildPhotoState(
    val editorOwner: String,
    val revision: Long,
    val uri: String,
    val source: ProMaskSourceRef,
    val edits: EditDocument,
    val clean: EditDocument,
    val history: EditHistory,
    val saved: NamedProjectRef?,
    val tool: String,
    val activeLook: String,
    val selectedPrivacy: Int,
    val creative: CreativeToolState,
    val chromeVisible: Boolean,
    val zoom: Float,
    val panX: Float,
    val panY: Float,
    val savedOriginalUri: String? = null,
    val mixerTarget: MixerTarget? = null,
    val developTarget: DevelopDockTarget? = null,
    val frameControl: RegularFrameControl? = null,
    val cropAdjustment: CropAdjustment? = null
)

internal object CollageChildRecoveryStore {
    private const val FILE = "gz_collage_editing_tile"
    private const val MAX_CHILD_BYTES = 8_000_000L
    private const val MAX_PARENT_BYTES = 12_000_000
    private const val MAX_BYTES = MAX_CHILD_BYTES + MAX_PARENT_BYTES + 12
    private const val MAGIC = 0x475a4331
    private const val HISTORY_LIMIT = 40
    private val sha256 = Regex("[0-9a-f]{64}")
    private val rootSidecars = listOf(
        ".bak", ".new", ".save-pending", ".save-pending.bak", ".save-pending.new",
        ".save-previous", ".save-previous.bak", ".save-previous.new"
    )

    data class Anchor(
        val parentVersion: String,
        val completedTileVersion: String?,
        val parentId: String,
        val tileId: String,
        val tileRevision: Long
    )

    data class ParentRelink(val previousVersion: String, val slot: CollageRootRecoveryStore.Slot)

    data class Draft(
        val anchor: Anchor,
        val parent: CollageRootRecoveryStore.Draft,
        val child: CollageChildPhotoState,
        val parentRelink: ParentRelink? = null
    )
    data class VerifiedParent(val restored: CollageRootRecoveryStore.Snapshot,
        val slot: CollageRootRecoveryStore.Slot, val writeFrom: String?)
    data class Snapshot(val draft: Draft?, val version: String?)
    data class Retirement(val previous: Snapshot, val version: String)
    data class ReorderedResume(val parent: VerifiedParent, val child: Snapshot)

    class UnavailableChildOriginal(cause: Exception) : IOException("The tile editor’s original photo is unavailable.", cause)

    fun relinkingOriginal(snapshot: Snapshot, uri: Uri): Draft {
        val saved = checkNotNull(snapshot.draft)
        val state = saved.child
        require(uri.scheme == "content") { "Choose an original photo for this tile draft." }
        val replacement = uri.toString()
        if (replacement == state.uri) return saved
        val namedOriginal = state.saved?.let { state.savedOriginalUri ?: state.uri }
        return saved.copy(child = state.copy(
            uri = replacement, revision = Math.addExact(state.revision, 1L),
            savedOriginalUri = namedOriginal?.takeUnless { it == replacement }
        ))
    }

    fun canRelinkShared(snapshot: Snapshot, original: CollageRootRecoveryStore.UnavailableOriginal): Boolean {
        val draft = snapshot.draft ?: return false
        val child = draft.child
        return draft.parentRelink == null && child.uri == original.uri &&
            child.source == original.identity &&
            CollageRootRecoveryStore.Snapshot(draft.parent, draft.anchor.parentVersion)
                .canRelink(original, allowNamed = true)
    }

    fun relinkingSharedOriginal(
        context: Context, snapshot: Snapshot, original: CollageRootRecoveryStore.UnavailableOriginal,
        uri: Uri, checkActive: () -> Unit
    ): Draft {
        check(canRelinkShared(snapshot, original))
        val saved = checkNotNull(snapshot.draft)
        val anchor = saved.anchor
        val reboundChild = relinkingOriginal(snapshot, uri)
        if (reboundChild == saved) return saved
        val old = CollageRootRecoveryStore.Snapshot(saved.parent, anchor.parentVersion)
        val slot = CollageRootRecoveryStore.Slot.entries.firstOrNull {
            CollageRootRecoveryStore.read(context, it) == old
        } ?: throw IOException("The saved parent collage changed.")
        val rebound = old.rebinding(original, uri, allowNamed = true)
        val newVersion = NamedProjectIdentity.version(CollageRootRecoveryStore.encodeNestedParent(rebound, checkActive))
        return reboundChild.copy(
            anchor = anchor.copy(parentVersion = newVersion, tileRevision = rebound.session.tileRevisions[anchor.tileId] ?: 0L),
            parent = rebound,
            parentRelink = ParentRelink(anchor.parentVersion, slot)
        )
    }

    // Accessed under this store's monitor. Each mounted child has its own publication authority.
    class MountedCheckpoint(restored: Snapshot?) {
        var lastCheckpoint: Snapshot? = restored
        var closing: Boolean = false
    }

    private fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized fun read(context: Context): Snapshot = read(file(context))

    private fun readSettledRoot(context: Context, slot: CollageRootRecoveryStore.Slot):
        CollageRootRecoveryStore.Snapshot = synchronized(CollageRootRecoveryStore) {
        val file = File(context.filesDir, slot.fileName)
        val path = file.toPath()
        check(Files.notExists(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS))
        // Leave transaction files alone when this recovery copy is not settled.
        check(rootSidecars.all { Files.notExists(File(file.path + it).toPath(), NOFOLLOW_LINKS) }) {
            "A collage recovery copy is not settled."
        }
        CollageRootRecoveryStore.read(context, slot)
    }

    private fun superseded(anchor: Anchor, completed: CollageTileRecoveryStore.Snapshot): Boolean {
        val later = completed.draft ?: return false
        return completed.version != anchor.completedTileVersion && later.ownerId == anchor.parentId &&
            later.selectedTileId == anchor.tileId
    }

    fun available(context: Context): Snapshot {
        val current = read(context)
        val saved = current.draft ?: return current
        saved.parentRelink?.let {
            if (CollageRootRecoveryStore.read(context, it.slot).version != saved.anchor.parentVersion) return current
        }
        if (!superseded(saved.anchor, CollageTileRecoveryStore.read(context))) return current
        // Done has already reached its durable receipt. Retire the applied
        // child before any other tile can replace that last-completed receipt.
        val retirement = runCatching { retire(context, saved.anchor, current.version) }.getOrNull()
            ?: return current
        return Snapshot(null, retirement.version)
    }

    fun hasSameSavedBinding(draft: Draft, current: CollageRootRecoveryStore.Draft): Boolean =
        sameSavedBinding(draft.parent.session, current.session)

    private fun sameSavedBinding(before: CollageWorkspaceSession, after: CollageWorkspaceSession): Boolean =
        before.savedProject == after.savedProject && before.savedDocument == after.savedDocument &&
            before.savedHistory == after.savedHistory && before.savedOriginalDocument == after.savedOriginalDocument

    private fun sameWorkingParent(
        before: CollageRootRecoveryStore.Draft, after: CollageRootRecoveryStore.Draft
    ): Boolean = before.document == after.document && before.session == after.session.copy(
        savedProject = before.session.savedProject, savedDocument = before.session.savedDocument,
        savedHistory = before.session.savedHistory, savedOriginalDocument = before.session.savedOriginalDocument,
        selectedPhoto = before.session.selectedPhoto, section = before.session.section, control = before.session.control,
        toolsVisible = before.session.toolsVisible, toolsExpanded = before.session.toolsExpanded
    )

    fun canResumeAfterSaveAs(draft: Draft, current: CollageRootRecoveryStore.Draft): Boolean {
        val before = draft.parent.session.savedProject ?: return false
        val after = current.session
        val reference = after.savedProject ?: return false
        return draft.parentRelink == null && after.documentId == draft.anchor.parentId &&
            reference.kind == ProjectKind.COLLAGE && reference.id != before.id && reference.name != before.name &&
            after.savedDocument == current.document && after.savedHistory == after.history &&
            after.savedOriginalDocument == null &&
            current.document.photos.count { it.id == draft.anchor.tileId } == 1 &&
            (after.tileRevisions[draft.anchor.tileId] ?: 0L) == draft.anchor.tileRevision &&
            sameWorkingParent(draft.parent, current)
    }

    fun mayCheckpointSavedParent(
        acknowledged: CollageRootRecoveryStore.Snapshot?, draft: CollageRootRecoveryStore.Draft
    ): Boolean {
        if (acknowledged?.version == null) return false
        val previous = acknowledged.draft ?: return false
        return previous != draft && previous.session.savedProject != null &&
            draft.session.savedProject != null && sameWorkingParent(previous, draft)
    }

    @Synchronized fun checkpointSavedParent(
        context: Context, expected: CollageRootRecoveryStore.Snapshot, draft: CollageRootRecoveryStore.Draft,
        slot: CollageRootRecoveryStore.Slot, checkActive: () -> Unit
    ): CollageRootRecoveryStore.Snapshot? {
        val parentVersion = expected.version ?: return null
        return synchronized(CollageRootRecoveryStore) {
            val current = readSettledRoot(context, slot)
            val previous = current.draft ?: return@synchronized null
            if (current.version != parentVersion || !mayCheckpointSavedParent(current, draft))
                return@synchronized null
            val otherSlot = CollageRootRecoveryStore.Slot.entries.single { it != slot }
            if (readSettledRoot(context, otherSlot).draft?.session?.documentId == draft.session.documentId)
                return@synchronized null
            val pending = read(context).draft ?: return@synchronized null
            if (!canResumeAfterSaveAs(pending, draft)) return@synchronized null

            val previousReference = checkNotNull(previous.session.savedProject)
            val reference = checkNotNull(draft.session.savedProject)
            val repeatedSaveAs = !hasSameSavedBinding(pending, previous) &&
                !sameSavedBinding(previous.session, draft.session)
            // A repeated Save As must advance from an acknowledged copy of the
            // same still-pending parent to a distinct named project.
            if (repeatedSaveAs && (!canResumeAfterSaveAs(pending, previous) ||
                    reference.id == previousReference.id || reference.name == previousReference.name))
                return@synchronized null

            synchronized(CollageTileRecoveryStore) tile@ {
                if (CollageTileRecoveryStore.read(context).version != pending.anchor.completedTileVersion)
                    return@tile null
                synchronized(CollageStore) named@ {
                    if (repeatedSaveAs) {
                        checkActive()
                        val predecessor = CollageStore.loadNamed(context, previousReference.name)
                        if (predecessor == null || predecessor.project != previousReference ||
                            predecessor.content != previous.document) return@named null
                    }
                    val named = CollageStore.loadNamed(context, reference.name)
                    if (named == null || named.project != reference || named.content != draft.document) return@named null
                    checkActive()
                    CollageRootRecoveryStore.publish(context, current, draft, slot,
                        preserveOtherOwner = true, checkActive = checkActive)
                }
            }
        }
    }

    fun rebindSavedParent(
        context: Context, snapshot: Snapshot, slot: CollageRootRecoveryStore.Slot,
        parent: CollageRootRecoveryStore.Snapshot, checkActive: () -> Unit
    ): Snapshot? {
        val saved = checkNotNull(snapshot.draft)
        val expectedChildVersion = checkNotNull(snapshot.version)
        val root = parent.draft ?: return null
        if (!canResumeAfterSaveAs(saved, root)) return null
        val parentVersion = checkNotNull(parent.version)
        val reference = checkNotNull(root.session.savedProject)
        val otherSlot = CollageRootRecoveryStore.Slot.entries.single { it != slot }
        val otherRoot = readSettledRoot(context, otherSlot)
        if (otherRoot.draft?.session?.documentId == saved.anchor.parentId) return null
        check(readSettledRoot(context, slot) == parent && read(context) == snapshot &&
            CollageTileRecoveryStore.read(context).version == saved.anchor.completedTileVersion)

        val rebound = saved.copy(anchor = saved.anchor.copy(parentVersion = parentVersion), parent = root)
        val verified = verify(context, rebound, requireSettledRoots = true, checkActive = checkActive)
        check(verified.slot == slot && verified.restored == parent && verified.writeFrom == parentVersion)

        return synchronized(this) {
            synchronized(CollageRootRecoveryStore) {
                synchronized(CollageTileRecoveryStore) {
                    synchronized(CollageStore) {
                        check(readSettledRoot(context, slot) == parent &&
                            readSettledRoot(context, otherSlot) == otherRoot && read(context) == snapshot &&
                            CollageTileRecoveryStore.read(context).version == saved.anchor.completedTileVersion)
                        val named = CollageStore.loadNamed(context, reference.name)
                        check(named != null && named.project == reference && named.content == root.document) {
                            "The saved collage changed."
                        }
                        checkActive()
                        publish(context, expectedChildVersion, rebound, checkActive)
                    }
                }
            }
        }
    }

    fun canResumeOnReorderedParent(draft: Draft, current: CollageRootRecoveryStore.Draft): Boolean {
        if (draft.parentRelink != null || current.document == draft.parent.document) return false
        val before = draft.parent.session
        val after = current.session
        val delta = after.contentRevision - before.contentRevision
        if (delta !in 1L..after.history.undo.size.toLong() ||
            before != after.copy(selectedPhoto = before.selectedPhoto, history = before.history,
                section = before.section, control = before.control, toolsVisible = before.toolsVisible,
                toolsExpanded = before.toolsExpanded, contentRevision = before.contentRevision)) return false

        // A complete retained history suffix proves that only photo order changed.
        val steps = after.history.undo.takeLast(delta.toInt()) + current.document
        if (steps.first() != draft.parent.document) return false
        val photosById = draft.parent.document.photos.associateBy { it.id }
        var history = before.history
        for ((previous, next) in steps.zipWithNext()) {
            if (previous == next || next.layout != draft.parent.document.layout ||
                next.photos.size != photosById.size || next.photos.associateBy { it.id } != photosById) return false
            history = history.checkpoint(previous, next)
        }
        return history == after.history
    }

    fun rebaseReorderedParent(
        context: Context,
        snapshot: Snapshot,
        expectedRoot: Pair<CollageRootRecoveryStore.Slot, CollageRootRecoveryStore.Snapshot>? = null,
        checkActive: () -> Unit
    ): ReorderedResume? {
        val saved = checkNotNull(snapshot.draft)
        val current = expectedRoot ?: CollageRootRecoveryStore.Slot.entries.firstNotNullOfOrNull { slot ->
            val root = CollageRootRecoveryStore.read(context, slot)
            (slot to root).takeIf { root.draft?.session?.documentId == saved.anchor.parentId }
        } ?: return null
        val (slot, parent) = current
        val root = parent.draft ?: return null
        if (!canResumeOnReorderedParent(saved, root)) return null
        check(read(context) == snapshot && CollageRootRecoveryStore.read(context, slot) == parent &&
            CollageTileRecoveryStore.read(context).version == saved.anchor.completedTileVersion)
        val rebased = saved.copy(anchor = saved.anchor.copy(parentVersion = checkNotNull(parent.version)),
            parent = root)
        val verified = verify(context, rebased, checkActive)
        check(verified.slot == slot && verified.restored == parent && verified.writeFrom == parent.version)

        // Use the existing child → root locking order and freeze both parent and
        // completed-tile receipts until the child version commits. No root write is needed.
        return synchronized(this) {
            synchronized(CollageRootRecoveryStore) {
                synchronized(CollageTileRecoveryStore) {
                    check(CollageRootRecoveryStore.read(context, slot) == parent &&
                        CollageTileRecoveryStore.read(context).version == saved.anchor.completedTileVersion)
                    checkActive()
                    ReorderedResume(verified, publish(context, snapshot.version, rebased, checkActive))
                }
            }
        }
    }

    fun verify(context: Context, draft: Draft, checkActive: () -> Unit): VerifiedParent =
        verify(context, draft, requireSettledRoots = false, checkActive = checkActive)

    private fun verify(
        context: Context, draft: Draft, requireSettledRoots: Boolean, checkActive: () -> Unit
    ): VerifiedParent {
        fun readRoot(slot: CollageRootRecoveryStore.Slot) =
            if (requireSettledRoots) readSettledRoot(context, slot) else CollageRootRecoveryStore.read(context, slot)

        val anchor = draft.anchor
        val root = draft.parent
        val primarySlot = CollageRootRecoveryStore.Slot.PRIMARY
        val resumedSlot = CollageRootRecoveryStore.Slot.RESUMED_TILE
        val primary = readRoot(primarySlot)
        val resumed = readRoot(resumedSlot)
        val primaryOwner = primary.draft?.session?.documentId
        val resumedOwner = resumed.draft?.session?.documentId
        val relink = draft.parentRelink
        val slot = relink?.slot ?: when {
            primaryOwner == anchor.parentId -> primarySlot
            resumedOwner == anchor.parentId -> resumedSlot
            primaryOwner == null -> primarySlot
            resumedOwner == null -> resumedSlot
            else -> throw CollageRootRecoveryStore.RecoveryCopiesOccupied()
        }
        val liveParent = if (slot == primarySlot) primary else resumed
        if (relink != null) {
            check(liveParent.draft?.session?.documentId == anchor.parentId &&
                (liveParent.version == relink.previousVersion || liveParent.version == anchor.parentVersion)) {
                "The parent collage changed during source recovery."
            }
            if (liveParent.version == anchor.parentVersion) check(liveParent.draft == root)
        } else liveParent.draft?.let { live ->
            check(live.session.contentRevision == root.session.contentRevision &&
                live.document == root.document) { "The parent collage has newer acknowledged work." }
            check(hasSameSavedBinding(draft, live)) { "The parent collage saved binding changed." }
        }
        val completed = CollageTileRecoveryStore.read(context)
        check(!superseded(anchor, completed) && (relink == null || completed.version == anchor.completedTileVersion)) {
            "A later completed tile edit already exists."
        }
        root.verify(context, checkActive)
        val child = draft.child
        try {
            ProMaskSource.snapshot(context, Uri.parse(child.uri), child.source, checkActive).close()
        } catch (failure: IOException) {
            throw UnavailableChildOriginal(failure)
        } catch (failure: SecurityException) {
            throw UnavailableChildOriginal(failure)
        }
        child.saved?.let { ref ->
            val saved = ProjectStore.loadNamed(context, ref.name)
            check(saved != null && saved.project == ref &&
                saved.content.image.toString() == (child.savedOriginalUri ?: child.uri) &&
                saved.content.document == child.clean) { "The saved child photo project changed." }
        }
        check(readRoot(primarySlot).version == primary.version &&
            readRoot(resumedSlot).version == resumed.version &&
            CollageTileRecoveryStore.read(context).version == completed.version)
        return VerifiedParent(CollageRootRecoveryStore.Snapshot(root, anchor.parentVersion), slot, liveParent.version)
    }

    // The pending child owns the publication until its pinned parent is recovered.
    @Synchronized fun finishParentRelink(
        context: Context, snapshot: Snapshot, verified: VerifiedParent, checkActive: () -> Unit
    ): VerifiedParent {
        val draft = checkNotNull(snapshot.draft)
        val relink = draft.parentRelink ?: return verified
        val anchor = draft.anchor
        check(read(context).version == snapshot.version && verified.slot == relink.slot &&
            verified.restored == CollageRootRecoveryStore.Snapshot(draft.parent, anchor.parentVersion) &&
            CollageTileRecoveryStore.read(context).version == anchor.completedTileVersion)
        val live = CollageRootRecoveryStore.read(context, relink.slot)
        if (live.version == anchor.parentVersion) {
            check(live.draft == draft.parent)
            return verified.copy(writeFrom = live.version)
        }
        check(live.version == relink.previousVersion && live.draft?.session?.documentId == anchor.parentId)
        val finished = CollageRootRecoveryStore.publish(context, live, draft.parent, relink.slot,
            preserveOtherOwner = true, checkActive = checkActive)
        check(finished == verified.restored)
        return verified.copy(writeFrom = finished.version)
    }

    @Synchronized fun publish(context: Context, expectedVersion: String?, draft: Draft,
        checkActive: () -> Unit): Snapshot {
        val path = file(context)
        val current = read(path)
        if (current.version != expectedVersion) throw IOException("The saved tile draft changed.")
        val older = current.draft
        if (older != null) {
            val sameOwner = older.child.editorOwner == draft.child.editorOwner &&
                older.anchor.parentId == draft.anchor.parentId && older.anchor.tileId == draft.anchor.tileId
            check(sameOwner || superseded(older.anchor, CollageTileRecoveryStore.read(context))) {
                "Another saved tile draft is still available."
            }
            if (sameOwner) {
                check(older.child.revision <= draft.child.revision)
                check(older.anchor.completedTileVersion == draft.anchor.completedTileVersion &&
                    !superseded(older.anchor, CollageTileRecoveryStore.read(context))) {
                    "The tile draft is older than a completed tile edit."
                }
            }
        }
        if (older == draft) return current
        val encoded = encode(draft, checkActive)
        checkActive()
        return Snapshot(draft, commit(path, encoded, checkActive))
    }

    @Synchronized fun publishMounted(
        context: Context, mounted: MountedCheckpoint, expectedVersion: String?, draft: Draft, checkActive: () -> Unit
    ): Snapshot? {
        if (mounted.closing) return null
        return publish(context, expectedVersion, draft, checkActive).also { mounted.lastCheckpoint = it }
    }

    @Synchronized fun pauseMountedDraft(context: Context, mounted: MountedCheckpoint, expected: Snapshot) {
        val draft = checkNotNull(expected.draft)
        check(expected.version != null && !mounted.closing && mounted.lastCheckpoint == expected &&
            read(file(context)) == expected) { "The saved tile draft changed." }
        check(!superseded(draft.anchor, CollageTileRecoveryStore.read(context))) {
            "A later completed tile edit already exists."
        }
        mounted.closing = true
    }

    @Synchronized fun resumeMountedDraft(mounted: MountedCheckpoint, expected: Snapshot) {
        if (mounted.lastCheckpoint == expected) mounted.closing = false
    }

    @Synchronized fun retire(context: Context, anchor: Anchor, expectedVersion: String?): Retirement? {
        val path = file(context)
        val current = read(path)
        if (current.draft?.anchor != anchor) return null
        if (current.version != expectedVersion) throw IOException("A newer draft of that tile exists.")
        return writeRetirement(path, current)
    }

    @Synchronized fun retireMounted(
        context: Context, mounted: MountedCheckpoint, parentId: String, tileId: String, tileRevision: Long,
        editorOwner: String, confirmedRevision: Long
    ): Retirement? {
        mounted.closing = true
        val path = file(context)
        val current = read(path)
        val draft = current.draft ?: return null
        val anchor = draft.anchor
        if (anchor.parentId != parentId || anchor.tileId != tileId || anchor.tileRevision != tileRevision ||
            draft.child.editorOwner != editorOwner) return null
        // The writer records its exact digest before releasing the monitor or acknowledging on Main.
        if (current.version != mounted.lastCheckpoint?.version) throw IOException("The saved tile draft changed.")
        if (draft.child.revision > confirmedRevision) throw IOException("A newer draft of that tile exists.")
        return writeRetirement(path, current)
    }

    @Synchronized fun undoMountedRetirement(context: Context, mounted: MountedCheckpoint, retirement: Retirement?) {
        try {
            retirement?.let { undoRetirement(context, it) }
        } finally {
            mounted.closing = false
        }
    }

    private fun writeRetirement(path: File, current: Snapshot): Retirement {
        val marker = JSONObject().put("version", 1).put("retired", UUID.randomUUID().toString())
            .toString().toByteArray(Charsets.UTF_8)
        return Retirement(current, commit(path, marker) {})
    }

    @Synchronized fun undoRetirement(context: Context, retirement: Retirement) {
        val path = file(context)
        val current = read(path)
        if (current.draft != null || current.version != retirement.version) return
        val encoded = encode(checkNotNull(retirement.previous.draft))
        check(NamedProjectIdentity.version(encoded) == retirement.previous.version)
        commit(path, encoded) {}
    }

    private fun commit(path: File, bytes: ByteArray, checkActive: () -> Unit): String =
        NamedProjectIdentity.publish(path, bytes, MAX_BYTES) { file, expected, cap ->
            checkActive()
            NamedProjectIdentity.verify(file, expected, cap)
            checkActive()
        }

    private fun validId(value: String): Boolean = UUID.fromString(value).let {
        it.toString() == value && it != UUID(0L, 0L)
    }

    private fun validate(draft: Draft) {
        val a = draft.anchor
        require(sha256.matches(a.parentVersion) && validId(a.parentId) && a.tileRevision >= 0)
        require(a.tileId.length in 1..64 && (a.completedTileVersion == null || sha256.matches(a.completedTileVersion)))
        require(draft.parent.session.documentId == a.parentId && draft.parent.document.photos.any { it.id == a.tileId } &&
            (draft.parent.session.tileRevisions[a.tileId] ?: 0L) == a.tileRevision)
        val s = draft.child
        require(validId(s.editorOwner) && s.revision >= 0 && s.uri.startsWith("content://") && s.uri.length <= 4096)
        require(s.tool.length in 1..32 && s.activeLook.length <= 96)
        require(s.frameControl == null || (s.tool == EditTab.FRAMES.name && s.edits.creative.frame != null))
        require(s.cropAdjustment == null || s.tool == EditTab.CROP.name)
        require(s.selectedPrivacy >= 0 && s.creative.textIndex >= 0 && s.creative.shapeIndex >= 0)
        require(s.creative.inkThickness.isFinite() && s.creative.inkThickness > 0f &&
            s.creative.inkOpacity in 0f..1f)
        require(s.zoom in 1f..6f && s.panX.isFinite() && s.panY.isFinite())
        require(s.history.undo.size <= HISTORY_LIMIT && s.history.redo.size <= HISTORY_LIMIT)
        draft.parentRelink?.let {
            require(sha256.matches(it.previousVersion) && it.previousVersion != a.parentVersion &&
                draft.parent.session.recoveredTileVersion == null)
        }
        s.savedOriginalUri?.let {
            require(s.saved != null && it.startsWith("content://") && it.length <= 4096 && it != s.uri)
        }
        s.saved?.let {
            require(it.kind == ProjectKind.PHOTO && validId(it.id) && sha256.matches(it.version) &&
                it.name.length in 1..28)
        }
    }

    private fun encode(draft: Draft, checkActive: () -> Unit = {}): ByteArray {
        validate(draft)
        val a = draft.anchor
        val s = draft.child
        val recipes = linkedMapOf<EditDocument, Int>()
        fun recipe(document: EditDocument) = recipes.getOrPut(document) { recipes.size }
        val version = when {
            draft.parentRelink != null && s.saved != null -> 4
            s.savedOriginalUri != null -> 3
            draft.parentRelink != null -> 2
            else -> 1
        }
        val result = JSONObject().put("version", version)
            .put("parent", a.parentVersion)
            .put("completed", a.completedTileVersion.orEmpty()).put("parentId", a.parentId)
            .put("tile", a.tileId).put("tileRevision", a.tileRevision)
            .put("owner", s.editorOwner).put("revision", s.revision).put("uri", s.uri)
            .put("sha256", s.source.sha256).put("bytes", s.source.bytes)
            .put("width", s.source.size.width).put("height", s.source.size.height)
            .put("current", recipe(s.edits)).put("clean", recipe(s.clean))
            .put("undo", JSONArray(s.history.undo.map(::recipe))).put("redo", JSONArray(s.history.redo.map(::recipe)))
            .put("tool", s.tool).put("look", s.activeLook).put("privacy", s.selectedPrivacy)
            .put("visible", s.chromeVisible).put("zoom", s.zoom.toDouble())
            .put("panX", s.panX.toDouble()).put("panY", s.panY.toDouble())
            .put("creative", JSONObject().put("text", s.creative.textIndex).put("shape", s.creative.shapeIndex)
                .put("ink", s.creative.inkColor).put("thickness", s.creative.inkThickness.toDouble())
                .put("opacity", s.creative.inkOpacity.toDouble()).put("erase", s.creative.erase)
                .put("sticker", s.creative.stickerId?.toString().orEmpty()).apply {
                    if (s.creative.moveInk) put("moveInk", true)
                    if (s.creative.transformInk) put("transformInk", true)
                })
        s.mixerTarget?.let {
            result.put("mixer", JSONObject().put("band", it.band.name).put("index", it.index))
        }
        s.developTarget?.let { target ->
            val control = JSONObject().put("tab", target.tab.name)
            when (target) {
                is DevelopDockTarget.Slider -> control.put("name", target.name)
                is DevelopDockTarget.Curve -> control.put("channel", target.channel.name).put("knot", target.knot)
            }
            result.put("developTarget", control)
        }
        s.frameControl?.let { result.put("frameControl", it.name) }
        s.cropAdjustment?.let { result.put("cropAdjustment", it.name) }
        s.saved?.let {
            val named = JSONObject().put("id", it.id).put("name", it.name).put("version", it.version)
            s.savedOriginalUri?.let { uri -> named.put("originalUri", uri) }
            result.put("named", named)
        }
        draft.parentRelink?.let {
            result.put("parentRelink", JSONObject().put("previous", it.previousVersion).put("slot", it.slot.name))
        }
        val table = JSONArray()
        var length = 0L
        for (item in recipes.keys) {
            checkActive()
            val canonical = EditDocumentCodec.encodeBounded(item)
            require(EditDocumentCodec.decode(canonical) == item)
            length += canonical.toByteArray(Charsets.UTF_8).size
            require(length <= MAX_CHILD_BYTES)
            table.put(canonical)
        }
        result.put("recipes", table)
        val child = result.toString().toByteArray(Charsets.UTF_8)
        require(child.size.toLong() <= MAX_CHILD_BYTES)
        val parent = CollageRootRecoveryStore.encodeNestedParent(draft.parent, checkActive)
        require(parent.size <= MAX_PARENT_BYTES && NamedProjectIdentity.version(parent) == a.parentVersion)
        val payload = ByteArrayOutputStream(12 + parent.size + child.size).also { out ->
            DataOutputStream(out).use { stream ->
                stream.writeInt(MAGIC)
                stream.writeInt(parent.size)
                stream.writeInt(child.size)
                stream.write(parent)
                stream.write(child)
            }
        }.toByteArray()
        require(payload.size.toLong() <= MAX_BYTES && decode(payload)?.draft == draft)
        return payload
    }

    private fun decode(payload: ByteArray): Snapshot? {
        if (payload.size <= 100 && payload.firstOrNull()?.toInt() == '{'.code) {
            val marker = JSONObject(payload.toString(Charsets.UTF_8))
            return if (marker.length() == 2 && marker.getInt("version") == 1 &&
                validId(marker.getString("retired"))) Snapshot(null, null) else null
        }
        return DataInputStream(ByteArrayInputStream(payload)).use {
            if (it.readInt() != MAGIC) return null
            val parentSize = it.readInt()
            val childSize = it.readInt()
            if (parentSize !in 1..MAX_PARENT_BYTES || childSize.toLong() !in 1L..MAX_CHILD_BYTES ||
                parentSize.toLong() + childSize + 12 != payload.size.toLong()) return null
            val parentBytes = ByteArray(parentSize).also(it::readFully)
            val parent = CollageRootRecoveryStore.decodeNestedParent(parentBytes) ?: return null
            val data = ByteArray(childSize).also(it::readFully)
            decodeChild(data, parent, NamedProjectIdentity.version(parentBytes))
        }
    }

    private fun decodeChild(payload: ByteArray, parent: CollageRootRecoveryStore.Draft, version: String): Snapshot? {
        val obj = JSONObject(payload.toString(Charsets.UTF_8))
        val schema = obj.getInt("version")
        val hasRelink = schema == 2 || schema == 4
        if (schema !in 1..4 || obj.getString("parent") != version ||
            obj.has("parentRelink") != hasRelink) return null
        val relink = if (hasRelink) {
            val record = obj.getJSONObject("parentRelink")
            if (record.length() != 2) return null
            ParentRelink(record.getString("previous"), CollageRootRecoveryStore.Slot.valueOf(record.getString("slot")))
        } else null
        val raw = obj.getJSONArray("recipes")
        if (raw.length() !in 1..2 + 2 * HISTORY_LIMIT) return null
        val recipes = List(raw.length()) {
            val source = raw.getString(it)
            val item = EditDocumentCodec.decode(source) ?: return null
            if (EditDocumentCodec.encodeBounded(item) != source) return null
            item
        }
        fun history(name: String): List<EditDocument> {
            val list = obj.getJSONArray(name)
            require(list.length() <= HISTORY_LIMIT)
            return List(list.length()) { recipes[list.getInt(it)] }
        }
        val namedRecord = obj.optJSONObject("named")
        val hasNamedOriginal = namedRecord?.has("originalUri") == true
        if (schema == 2 && namedRecord != null || schema == 3 && !hasNamedOriginal ||
            schema == 4 && namedRecord == null || schema <= 2 && hasNamedOriginal) return null
        val named = namedRecord?.let {
            NamedProjectRef(ProjectKind.PHOTO, it.getString("id"), it.getString("name"), it.getString("version"))
        }
        val namedOriginal = if (hasNamedOriginal) namedRecord?.getString("originalUri") else null
        val c = obj.getJSONObject("creative")
        val draft = Draft(
            Anchor(obj.getString("parent"), obj.getString("completed").ifBlank { null },
                obj.getString("parentId"), obj.getString("tile"), obj.getLong("tileRevision")),
            parent,
            CollageChildPhotoState(
                editorOwner = obj.getString("owner"), revision = obj.getLong("revision"), uri = obj.getString("uri"),
                source = ProMaskSourceRef(obj.getString("sha256"), obj.getLong("bytes"),
                    ProPixelSize(obj.getInt("width"), obj.getInt("height"))),
                edits = recipes[obj.getInt("current")], clean = recipes[obj.getInt("clean")],
                history = EditHistory(history("undo"), history("redo")), saved = named,
                tool = obj.getString("tool"), activeLook = obj.getString("look"), selectedPrivacy = obj.getInt("privacy"),
                creative = CreativeToolState(c.getInt("text"), c.getInt("shape"), c.getInt("ink"),
                    c.getDouble("thickness").toFloat(), c.getDouble("opacity").toFloat(), c.getBoolean("erase"),
                    c.getString("sticker").ifBlank { null }?.let(UUID::fromString),
                    moveInk = c.optBoolean("moveInk"), transformInk = c.optBoolean("transformInk")),
                chromeVisible = obj.getBoolean("visible"), zoom = obj.getDouble("zoom").toFloat(),
                panX = obj.getDouble("panX").toFloat(), panY = obj.getDouble("panY").toFloat(),
                savedOriginalUri = namedOriginal,
                mixerTarget = obj.opt("mixer")?.let { value ->
                    val target = value as? JSONObject ?: throw IllegalArgumentException("Invalid saved mixer target.")
                    MixerTarget(ColorBand.valueOf(target.getString("band")), target.getInt("index"))
                },
                developTarget = obj.opt("developTarget")?.let { value ->
                    val target = value as? JSONObject ?: throw IllegalArgumentException("Invalid saved Develop target.")
                    val tab = EditTab.valueOf(target.getString("tab"))
                    if (tab == EditTab.CURVES) {
                        DevelopDockTarget.Curve(CurveChannel.valueOf(target.getString("channel")), target.getInt("knot"))
                    } else {
                        DevelopDockTarget.Slider(tab, target.getString("name"))
                    }
                },
                frameControl = if (obj.has("frameControl")) {
                    RegularFrameControl.valueOf(obj.getString("frameControl"))
                } else null,
                cropAdjustment = if (obj.has("cropAdjustment")) {
                    CropAdjustment.valueOf(obj.getString("cropAdjustment"))
                } else null
            ),
            relink
        )
        validate(draft)
        return Snapshot(draft, null)
    }

    private fun read(path: File): Snapshot {
        val readback = NamedProjectIdentity.readPayload(path, MAX_BYTES) { stream, length ->
            val data = ByteArray(length.toInt())
            DataInputStream(stream).readFully(data)
            if (stream.read() != -1) return@readPayload null
            decode(data)
        }
        if (readback != null) return readback.content.copy(version = readback.version)
        if (path.exists() || File(path.path + ".bak").exists())
            throw IOException("The saved tile editing draft is damaged.")
        return Snapshot(null, null)
    }
}

@Composable
internal fun KeepCollageChildCheckpoint(
    parent: CollageRootRecoveryStore.Snapshot?,
    parentId: String,
    tileId: String,
    tileRevision: Long,
    child: CollageChildPhotoState?,
    restored: CollageChildRecoveryStore.Snapshot?,
    mounted: CollageChildRecoveryStore.MountedCheckpoint,
    onAcknowledged: (CollageChildRecoveryStore.Snapshot) -> Unit
) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(parent to child)
    val report by rememberUpdatedState(onAcknowledged)
    LaunchedEffect(context, parentId, tileId, tileRevision, mounted) {
        try {
            val completedTile = if (restored != null) {
                checkNotNull(restored.draft).anchor.completedTileVersion
            } else withContext(Dispatchers.IO) { CollageTileRecoveryStore.read(context).version }
            var expected = restored ?: withContext(Dispatchers.IO) { CollageChildRecoveryStore.read(context) }
            // A mounted child obtains one write authority. Never reread a competing owner
            // and then use its version as permission to overwrite a newer checkpoint.
            snapshotFlow { latest }.collect { (snapshot, capture) ->
                val parentState = snapshot?.draft ?: return@collect
                val parentVersion = snapshot.version ?: return@collect
                val current = capture ?: return@collect
                if (parentState.session.documentId != parentId) return@collect
                try {
                    expected = withContext(Dispatchers.IO) {
                        val task = currentCoroutineContext()
                        val anchor = CollageChildRecoveryStore.Anchor(parentVersion, completedTile, parentId,
                            tileId, tileRevision)
                        CollageChildRecoveryStore.publishMounted(context, mounted, expected.version,
                            CollageChildRecoveryStore.Draft(anchor, parentState, current)) { task.ensureActive() }
                    } ?: return@collect
                    report(expected)
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) {
                    // The editor continues to own its live work and any previous healthy copy.
                }
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) {
            // Unavailable private storage must not interrupt existing tile editing.
        }
    }
}
