package com.greenezone.gzphotoeditor.ui

import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.NativeProNamedOpen
import com.greenezone.gzphotoeditor.editor.NativeProState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkPrepared
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProSaveTarget
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProWorkBaseline
import com.greenezone.gzphotoeditor.editor.withNativeOwner
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal data class ProStandaloneOpenSource(
    val document: ProDocument,
    val session: ProWorkspaceSession,
    val discarded: Boolean
)

private fun openedStandaloneWork(
    named: NamedProject<ProStore.SavedProject>, source: ProStandaloneOpenSource
): NativeWorkState {
    val owner = UUID.randomUUID().toString()
    val (retained, session) = if (source.discarded) source.session.discarded(source.document)
    else source.document to source.session
    val document = named.content.document
    val reset = named.content.resetDocument
    val target = ProSaveTarget(session.nextWorkId, named.project.name, named.project).withNativeOwner(owner)
    val previous = ProHistoryEntry(retained, session.resetDocument,
        session.selectedLayer, session.saveTarget.withNativeOwner(owner))
    val opened = ProHistoryEntry(document, reset, 0, target)
    val history = session.history.withNativeOwner(owner).checkpoint(previous, opened)
    val retainedIds = (history.undo + history.redo).mapTo(HashSet()) { it.saveTarget.workId } + target.workId
    val baselines = (session.baselines + (target.workId to ProWorkBaseline(document, document)))
        .filterKeys { it in retainedIds }
    return NativeWorkState(
        owner, NativeWorkMode.PRO, regular = null, link = null,
        pro = NativeProState(
            ownerId = owner, document = document, documentEstablished = true,
            contentRevision = 0, sourceRevision = 0, selectedLayer = 0,
            saveTarget = target, nextWorkId = target.workId + 1, entry = document,
            reset = reset, baselines = baselines, history = history
        )
    )
}

internal suspend fun stageStandaloneProNamedOpen(
    store: NativeWorkStore,
    named: NamedProject<ProStore.SavedProject>,
    source: ProStandaloneOpenSource,
    outgoing: NativeWorkLoaded?,
    publish: suspend (NativeWorkPrepared, NativeWorkPrepared?, NativeProNamedOpen) -> NativeWorkFailure?
): NativeWorkFailure? {
    require(named.content.linkedWork == null)
    val work = when (val result = store.prepare(openedStandaloneWork(named, source))) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> return result.reason
    }
    val sourceOwner = source.session.nativeOwnerKey()
    val discarded = sourceOwner.takeIf { source.discarded }
    var parked: NativeWorkPrepared? = null
    try {
        // A temporary canvas can leave a different Pro work item as the durable backing root.
        val previous = outgoing?.state?.takeIf {
            it.regular != null || it.pro?.nativeOwnerKey() != sourceOwner
        }
        if (previous != null) {
            val preserved = if (discarded != null && previous.pro?.nativeOwnerKey() == discarded) {
                // Retain the other workspace without preserving the discarded Pro work.
                previous.copy(id = UUID.randomUUID().toString(), mode = NativeWorkMode.REGULAR,
                    pro = null, link = null)
            } else previous
            when (val result = store.prepare(preserved)) {
                is NativeWorkResult.Ok -> parked = result.value
                is NativeWorkResult.Failed -> return result.reason
            }
        }
        return publish(work, parked, NativeProNamedOpen(named.project, discarded))
    } finally {
        withContext(NonCancellable) {
            store.release(work)
            parked?.let { store.release(it) }
        }
    }
}
