package com.greenezone.gzphotoeditor.editor

import java.text.Normalizer
import java.util.Collections
import java.util.Locale

/** A named, independent vector selection on the reference artboard. */
data class ProSavedSelectionChannel(
    val id: String,
    val name: String,
    val selection: ProCompoundSelection
) {
    init {
        require(isChannelId(id))
        require(normalizeSavedSelectionName(name) == name)
    }
}

/** The document's ordered saved selections. All successful edits return an immutable snapshot. */
class ProSavedSelections(channels: List<ProSavedSelectionChannel> = emptyList()) {
    init { require(channels.size <= MAX_CHANNELS) }

    val channels: List<ProSavedSelectionChannel> = Collections.unmodifiableList(ArrayList(channels))

    init {
        require(this.channels.size <= MAX_CHANNELS)
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        var operations = 0
        var points = 0
        for (channel in this.channels) {
            require(ids.add(channel.id) && names.add(savedSelectionNameKey(channel.name)))
            operations += channel.selection.operations.size
            require(operations <= MAX_TOTAL_OPERATIONS)
            for (operation in channel.selection.operations) {
                val shape = operation.shape
                if (shape is ProSelectionShape.Lasso) {
                    points += shape.points.size
                    require(points <= MAX_TOTAL_LASSO_POINTS)
                }
            }
        }
    }

    fun recall(id: String): ProCompoundSelection? = channels.firstOrNull { it.id == id }?.selection

    fun save(id: String, name: String, selection: ProCompoundSelection): ProSavedSelections? {
        if (channels.size >= MAX_CHANNELS || !isChannelId(id)) return null
        val visible = normalizeSavedSelectionName(name) ?: return null
        return validated(channels + ProSavedSelectionChannel(id, visible, selection))
    }

    fun rename(id: String, name: String): ProSavedSelections? {
        val visible = normalizeSavedSelectionName(name) ?: return null
        return edit(id) { it.copy(name = visible) }
    }

    fun replace(id: String, selection: ProCompoundSelection): ProSavedSelections? =
        edit(id) { it.copy(selection = selection) }

    fun delete(id: String): ProSavedSelections? {
        val index = channels.indexOfFirst { it.id == id }
        if (index < 0) return null
        return ProSavedSelections(channels.toMutableList().apply { removeAt(index) })
    }

    private fun edit(id: String, change: (ProSavedSelectionChannel) -> ProSavedSelectionChannel): ProSavedSelections? {
        val index = channels.indexOfFirst { it.id == id }
        if (index < 0) return null
        val before = channels[index]
        val after = change(before)
        if (after == before) return this
        return validated(channels.toMutableList().apply { set(index, after) })
    }

    override fun equals(other: Any?): Boolean = other is ProSavedSelections && channels == other.channels
    override fun hashCode(): Int = channels.hashCode()

    companion object {
        const val MAX_CHANNELS = 12
        const val MAX_NAME_CODE_POINTS = 28
        const val MAX_TOTAL_OPERATIONS = 128
        const val MAX_TOTAL_LASSO_POINTS = 8_192

        private fun validated(channels: List<ProSavedSelectionChannel>): ProSavedSelections? =
            try { ProSavedSelections(channels) } catch (_: IllegalArgumentException) { null }
    }
}

private val channelIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private fun isChannelId(id: String): Boolean =
    id != "00000000-0000-0000-0000-000000000000" && channelIdPattern.matches(id)

internal fun savedSelectionNameKey(name: String): String = Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFC)

/** Stored names are trimmed NFC text. A supplementary character counts as one code point. */
internal fun normalizeSavedSelectionName(raw: String): String? {
    if (raw.length > 2 * ProSavedSelections.MAX_NAME_CODE_POINTS || raw.any { it.isISOControl() }) return null
    val name = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
    var offset = 0
    var length = 0
    var hasVisibleText = false
    while (offset < name.length) {
        val point = name.codePointAt(offset)
        if (point in 0xd800..0xdfff || ++length > ProSavedSelections.MAX_NAME_CODE_POINTS) return null
        if (!Character.isWhitespace(point) && !Character.isSpaceChar(point) &&
            Character.getType(point) != Character.FORMAT.toInt()) hasVisibleText = true
        offset += Character.charCount(point)
    }
    return name.takeIf { hasVisibleText }
}
