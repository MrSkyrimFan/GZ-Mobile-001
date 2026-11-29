package com.greenezone.gzphotoeditor.editor

import android.content.Context

/** Photo history and the local library organize artwork independently. */
internal class RegularStickerUsage(context: Context) {
    private val preferences = context.getSharedPreferences("regular-sticker-usage-v1", Context.MODE_PRIVATE)

    data class Snapshot(val favorites: Set<RegularStickerRef>, val recent: List<RegularStickerRef>)

    fun load(): Snapshot = synchronized(lock) { read() }

    fun toggleFavorite(ref: RegularStickerRef): Snapshot = synchronized(lock) {
        val current = read()
        val favorites = current.favorites.toMutableSet().apply {
            if (!remove(ref) && size < MAX_FAVORITES) add(ref)
        }
        check(preferences.edit().putStringSet("favorites", favorites.map(::key).toSet()).commit())
        current.copy(favorites = favorites.toSet())
    }

    fun notePlacement(ref: RegularStickerRef): Snapshot = synchronized(lock) {
        val current = read()
        val recent = (listOf(ref) + current.recent.filterNot { it == ref }).take(MAX_RECENT)
        check(preferences.edit().putString("recent", recent.joinToString("\n", transform = ::key)).commit())
        current.copy(recent = recent)
    }

    private fun read(): Snapshot {
        val favorites = preferences.getStringSet("favorites", emptySet()).orEmpty()
            .asSequence().take(MAX_FAVORITES).mapNotNull(::parse).toSet()
        val recent = preferences.getString("recent", "").orEmpty().take(MAX_RECENT * 120)
            .lineSequence().take(MAX_RECENT).mapNotNull(::parse).distinct().toList()
        return Snapshot(favorites, recent)
    }

    private fun key(ref: RegularStickerRef) = ref.pack + "/" + ref.artwork

    private fun parse(value: String): RegularStickerRef? {
        val slash = value.indexOf('/')
        if (slash <= 0 || slash == value.lastIndex || value.length > 114) return null
        return try {
            RegularStickerRef(value.substring(0, slash), value.substring(slash + 1))
        } catch (_: IllegalArgumentException) { null }
    }

    private companion object {
        const val MAX_FAVORITES = 640
        const val MAX_RECENT = 32
        val lock = Any()
    }
}
