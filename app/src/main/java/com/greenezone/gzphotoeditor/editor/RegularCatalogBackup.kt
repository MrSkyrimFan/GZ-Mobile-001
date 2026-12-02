package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.util.UUID

/** Combines verified archive records without replacing existing catalog ownership. */
internal object RegularCatalogBackup {
    class Conflict : IOException("This backup conflicts with existing catalog entries. The catalog is unchanged.")

    fun merge(
        current: RegularCatalog,
        archive: RegularCatalog,
        relinks: Map<UUID, String>,
        checkActive: () -> Unit = {}
    ): RegularCatalog {
        val live = current.dehydrate()
        val saved = archive.dehydrate()
        require(relinks.keys.all { id -> saved.sources.any { it.id == id } }) { "Unknown backup photo source." }
        // A relink can move the exact archived record already in this catalog.
        val relocated = saved.sources.mapNotNull { source ->
            relinks[source.id]?.let { uri -> source to source.copy(uri = uri) }
        }.toMap()
        val imported = saved.copy(sources = saved.sources.map { relocated[it] ?: it })
        val retainedIds = liveIdentities(live)
        if (liveIdentities(imported).any { it in live.allocatedIds && it !in retainedIds }) throw Conflict()
        val next = RegularCatalog.Snapshot(
            sources = append(live.sources.map { relocated[it] ?: it }, imported.sources,
                RegularCatalog.SourceAsset::id, checkActive),
            items = append(live.items, imported.items, RegularCatalog.Item::id, checkActive),
            collections = append(live.collections, imported.collections, RegularCatalog.Collection::id, checkActive),
            allocatedIds = live.allocatedIds + imported.allocatedIds,
            stacks = append(live.stacks, imported.stacks, RegularCatalog.Stack::id, checkActive)
        )
        checkActive()
        if (next == live) return current
        return try {
            RegularCatalog.adopt(next, checkActive)
        } catch (_: IllegalArgumentException) {
            throw Conflict()
        }
    }

    private fun liveIdentities(snapshot: RegularCatalog.Snapshot): Set<UUID> = buildSet {
        snapshot.sources.forEach { add(it.id) }
        snapshot.collections.forEach { add(it.id) }
        snapshot.stacks.forEach { add(it.id) }
        snapshot.items.forEach { item ->
            add(item.id)
            add(item.head.id)
            item.undo.forEach { add(it.id) }
            item.redo.forEach { add(it.id) }
        }
    }

    private fun <T : Any> append(
        retained: List<T>, incoming: List<T>, id: (T) -> UUID, checkActive: () -> Unit
    ): List<T> {
        val records = retained.associateByTo(LinkedHashMap(), id)
        for (entry in incoming) {
            checkActive()
            val identity = id(entry)
            val existing = records[identity]
            if (existing == null) records[identity] = entry
            else if (existing != entry) throw Conflict()
        }
        return records.values.toList()
    }
}
