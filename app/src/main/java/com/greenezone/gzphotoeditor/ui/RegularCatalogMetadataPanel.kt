package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import java.util.UUID

internal data class RegularCatalogFilters(
    val minimumRating: Int = 0,
    val flag: RegularCatalog.Flag? = null,
    val tags: Set<String> = emptySet(),
    val favoritesOnly: Boolean = false,
    val colorLabel: RegularCatalog.ColorLabel? = null,
    val searchText: String = "",
    val matchAnyTag: Boolean = false,
    val searchMetadata: Boolean = false,
    val folderId: UUID? = null
) {
    val active: Boolean get() =
        minimumRating != 0 || flag != null || tags.isNotEmpty() || favoritesOnly || colorLabel != null ||
            searchText.isNotBlank()

    fun query(collectionId: UUID?) = RegularCatalog.Query(
        collectionId = collectionId, requiredTags = tags, minimumRating = minimumRating, flag = flag,
        favoritesOnly = favoritesOnly, colorLabel = colorLabel, searchText = searchText, matchAnyTag = matchAnyTag,
        searchMetadata = searchMetadata, folderId = folderId
    )
}

@Composable
internal fun RegularCatalogMetadataForm(
    initial: RegularCatalog.Metadata,
    enabled: Boolean,
    onCancel: () -> Unit,
    onSave: (RegularCatalog.Metadata) -> Unit
) {
    var rating by remember(initial) { mutableStateOf(initial.rating) }
    var flag by remember(initial) { mutableStateOf(initial.flag) }
    var favorite by remember(initial) { mutableStateOf(initial.favorite) }
    var label by remember(initial) { mutableStateOf(initial.colorLabel) }
    var tags by remember(initial) { mutableStateOf(initial.tags.sorted().joinToString("\n")) }
    var description by remember(initial) { mutableStateOf(initial.description) }
    var headline by remember(initial) { mutableStateOf(initial.headline.orEmpty()) }
    var creditLine by remember(initial) { mutableStateOf(initial.creditLine.orEmpty()) }
    var copyrightNotice by remember(initial) { mutableStateOf(initial.copyrightNotice.orEmpty()) }
    var creators by remember(initial) { mutableStateOf(initial.creators.orEmpty().joinToString("\n")) }
    val parsed = checkedCatalogTags(tags)
    val parsedDescription = RegularCatalog.normalizeDescription(description)
    val parsedHeadline = RegularCatalog.normalizeHeadline(headline)
    val parsedCredit = RegularCatalog.normalizeCreditLine(creditLine)
    val parsedCopyright = RegularCatalog.normalizeCopyrightNotice(copyrightNotice)
    val parsedCreators = if (creators.length <= RegularCatalog.MAX_CREATORS_PER_ITEM * (RegularCatalog.MAX_CREATOR_CHARS + 2)) {
        RegularCatalog.normalizeCreators(if (creators.isBlank()) emptyList() else creators.lines())
    } else null
    val valid = parsed != null && parsedDescription != null && parsedHeadline != null && parsedCredit != null &&
        parsedCopyright != null && parsedCreators != null
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Photo details") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogChoice("Rating", rating, (0..5).toList(), ::ratingLabel, enabled,
                        "regular-catalog-rating", { rating = it }, Modifier.weight(1f))
                    CatalogChoice("Flag", flag, RegularCatalog.Flag.entries, ::flagLabel, enabled,
                        "regular-catalog-flag", { flag = it }, Modifier.weight(1f))
                }
                CatalogFavoriteChoice("Favorite", favorite, enabled, "regular-catalog-favorite") { favorite = it }
                CatalogColorChoice(label, "No label", enabled, "regular-catalog-item-color") { label = it }
                CatalogTagsInput(tags, enabled, parsed == null, "regular-catalog-tags") { tags = it }
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    enabled = enabled,
                    label = { Text("Description") },
                    isError = parsedDescription == null,
                    supportingText = if (parsedDescription == null) {
                        { Text("Use up to 2,048 characters without unsupported control characters.") }
                    } else null,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("regular-catalog-description")
                )
                OutlinedTextField(
                    value = headline,
                    onValueChange = { headline = it },
                    enabled = enabled,
                    label = { Text("Headline") },
                    singleLine = true,
                    isError = parsedHeadline == null,
                    supportingText = if (parsedHeadline == null) {
                        { Text("Use one line of up to 256 UTF-8 bytes.") }
                    } else null,
                    modifier = Modifier.fillMaxWidth().testTag("regular-catalog-headline")
                )
                OutlinedTextField(
                    value = creditLine,
                    onValueChange = { creditLine = it },
                    enabled = enabled,
                    label = { Text("Credit line") },
                    singleLine = true,
                    isError = parsedCredit == null,
                    supportingText = if (parsedCredit == null) {
                        { Text("Use up to ${RegularJpegRights.MAX_CREDIT} characters on one line.") }
                    } else null,
                    modifier = Modifier.fillMaxWidth().testTag("regular-catalog-credit")
                )
                OutlinedTextField(
                    value = copyrightNotice,
                    onValueChange = { copyrightNotice = it },
                    enabled = enabled,
                    label = { Text("Copyright notice") },
                    isError = parsedCopyright == null,
                    supportingText = if (parsedCopyright == null) {
                        { Text("Use up to 2,048 characters without unsupported control characters.") }
                    } else null,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("regular-catalog-copyright")
                )
                OutlinedTextField(
                    value = creators,
                    onValueChange = { creators = it },
                    enabled = enabled,
                    label = { Text("Creators") },
                    isError = parsedCreators == null,
                    supportingText = {
                        val limit = RegularCatalog.MAX_CREATORS_PER_ITEM
                        val length = RegularCatalog.MAX_CREATOR_CHARS
                        Text(if (parsedCreators == null) "Use up to $limit distinct names, $length characters each."
                            else "One creator per line, in credit order.")
                    },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("regular-catalog-creators")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (parsed != null && parsedDescription != null && parsedHeadline != null &&
                        parsedCredit != null && parsedCopyright != null && parsedCreators != null) {
                        val savedHeadline = parsedHeadline.takeIf { it.isNotEmpty() || initial.headline != null }
                        val credit = parsedCredit.takeIf { it.isNotEmpty() || initial.creditLine != null }
                        val rights = parsedCopyright.takeIf { it.isNotEmpty() || initial.copyrightNotice != null }
                        val names = parsedCreators.takeIf { it.isNotEmpty() || initial.creators != null }
                        onSave(initial.copy(rating = rating, flag = flag, tags = parsed, favorite = favorite,
                            colorLabel = label, description = parsedDescription, creditLine = credit, copyrightNotice = rights,
                            creators = names, headline = savedHeadline))
                    }
                },
                enabled = enabled && valid,
                modifier = Modifier.testTag("regular-catalog-save-details")
            ) { Text("Save details") }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") } }
    )
}

@Composable
internal fun RegularCatalogFilterForm(
    initial: RegularCatalogFilters,
    enabled: Boolean,
    onCancel: () -> Unit,
    onApply: (RegularCatalogFilters) -> Unit
) {
    RegularCatalogRuleForm(initial, null, null, enabled, onCancel) { _, rule -> onApply(rule) }
}

@Composable
internal fun RegularCatalogSmartCollectionForm(
    initial: RegularCatalog.Collection?,
    enabled: Boolean,
    onCancel: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (String, RegularCatalog.SmartRule) -> Unit
) {
    val rule = initial?.rule ?: RegularCatalog.SmartRule()
    RegularCatalogRuleForm(
        RegularCatalogFilters(rule.minimumRating, rule.flag, rule.requiredTags, rule.favoritesOnly, rule.colorLabel,
            rule.searchText, rule.matchAnyTag, rule.searchMetadata),
        initial?.name.orEmpty(), onDelete, enabled, onCancel) { name, saved ->
        onSave(checkNotNull(name),
            RegularCatalog.SmartRule(saved.minimumRating, saved.flag, saved.tags, saved.favoritesOnly, saved.colorLabel,
                saved.searchText, saved.matchAnyTag, saved.searchMetadata))
    }
}

@Composable
private fun RegularCatalogRuleForm(
    initial: RegularCatalogFilters,
    initialName: String?,
    onDelete: (() -> Unit)?,
    enabled: Boolean,
    onCancel: () -> Unit,
    onApply: (String?, RegularCatalogFilters) -> Unit
) {
    var minimum by remember(initial) { mutableStateOf(initial.minimumRating) }
    var flag by remember(initial) { mutableStateOf(initial.flag) }
    var favoritesOnly by remember(initial) { mutableStateOf(initial.favoritesOnly) }
    var colorLabel by remember(initial) { mutableStateOf(initial.colorLabel) }
    var tags by remember(initial) { mutableStateOf(initial.tags.sorted().joinToString("\n")) }
    var name by remember(initialName) { mutableStateOf(initialName.orEmpty()) }
    var searchText by remember(initial) { mutableStateOf(initial.searchText) }
    var matchAnyTag by remember(initial) { mutableStateOf(initial.matchAnyTag) }
    var searchMetadata by remember(initial) { mutableStateOf(initial.searchMetadata) }
    val parsed = checkedCatalogTags(tags)
    val smart = initialName != null
    val minimumTag = if (smart) "regular-catalog-smart-minimum" else "regular-catalog-minimum"
    val flagTag = if (smart) "regular-catalog-smart-flag" else "regular-catalog-filter-flag"
    val favoritesTag = if (smart) "regular-catalog-smart-favorites" else "regular-catalog-filter-favorites"
    val tagsTag = if (smart) "regular-catalog-smart-tags" else "regular-catalog-filter-tags"
    val colorTag = if (smart) "regular-catalog-smart-color" else "regular-catalog-filter-color"
    val applyTag = if (smart) "regular-catalog-smart-save" else "regular-catalog-apply-filters"
    val validName = !smart || (name.isNotBlank() && name.none(Char::isISOControl))
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text(when {
            !smart -> "Filter photos"
            initialName.isNullOrEmpty() -> "New smart collection"
            else -> "Edit smart collection"
        }) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 330.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (smart) {
                    OutlinedTextField(name, { if (it.length <= RegularCatalog.MAX_NAME_CHARS) name = it },
                        modifier = Modifier.fillMaxWidth().testTag("regular-catalog-smart-name"),
                        enabled = enabled, label = { Text("Collection name") }, singleLine = true)
                }
                val searchTag = if (smart) "regular-catalog-smart-search" else "regular-catalog-search"
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { value ->
                        if (value.length <= RegularCatalog.MAX_NAME_CHARS && value.none(Char::isISOControl)) {
                            searchText = value
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag(searchTag),
                    enabled = enabled,
                    label = { Text(if (searchMetadata) "Search names, tags or metadata" else "Search names or tags") },
                    singleLine = true
                )
                CatalogFavoriteChoice("Also search photo metadata", searchMetadata, enabled && searchText.isNotBlank(),
                    if (smart) "regular-catalog-smart-search-metadata" else "regular-catalog-search-metadata") {
                    searchMetadata = it
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogChoice("Minimum", minimum, (0..5).toList(),
                        { if (it == 0) "Any rating" else ratingLabel(it) },
                        enabled, minimumTag, { minimum = it }, Modifier.weight(1f))
                    CatalogChoice("Flag", flag, listOf<RegularCatalog.Flag?>(null) + RegularCatalog.Flag.entries,
                        { it?.let(::flagLabel) ?: "Any flag" },
                        enabled, flagTag, { flag = it }, Modifier.weight(1f))
                }
                CatalogFavoriteChoice("Favorites only", favoritesOnly, enabled, favoritesTag) { favoritesOnly = it }
                CatalogColorChoice(colorLabel, "Any color label", enabled, colorTag) { colorLabel = it }
                CatalogTagsInput(tags, enabled, parsed == null, tagsTag) { tags = it }
                if (parsed != null && parsed.size > 1) {
                    CatalogChoice("Match", matchAnyTag, listOf(false, true),
                        { if (it) "Any tag" else "All tags" }, enabled, "$tagsTag-match",
                        { matchAnyTag = it }, Modifier.fillMaxWidth())
                }
                if (!smart) {
                    TextButton(onClick = { onApply(null, RegularCatalogFilters()) }, enabled = enabled,
                        modifier = Modifier.testTag("regular-catalog-reset-filters")) { Text("Clear filters") }
                } else if (onDelete != null) {
                    TextButton(onClick = onDelete, enabled = enabled,
                        modifier = Modifier.testTag("regular-catalog-smart-delete")) {
                        Text("Delete smart collection…")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    parsed?.let {
                        onApply(name.takeIf { smart },
                            RegularCatalogFilters(minimum, flag, it, favoritesOnly, colorLabel,
                                searchText.trim(), matchAnyTag && it.size > 1,
                                searchMetadata && searchText.isNotBlank()))
                    }
                },
                enabled = enabled && parsed != null && validName,
                modifier = Modifier.testTag(applyTag)
            ) { Text(if (smart) "Save collection" else "Apply filters") }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") } }
    )
}

@Composable
private fun CatalogColorChoice(
    selected: RegularCatalog.ColorLabel?, emptyLabel: String, enabled: Boolean, tag: String,
    onSelect: (RegularCatalog.ColorLabel?) -> Unit
) = CatalogChoice("Color label", selected, listOf<RegularCatalog.ColorLabel?>(null) + RegularCatalog.ColorLabel.entries,
    { it?.label ?: emptyLabel }, enabled, tag, onSelect, Modifier.fillMaxWidth())

@Composable
private fun CatalogFavoriteChoice(
    label: String, checked: Boolean, enabled: Boolean, tag: String, onChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label)
    }
}

@Composable
private fun CatalogTagsInput(value: String, enabled: Boolean, invalid: Boolean, tag: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange,
        modifier = Modifier.fillMaxWidth().testTag(tag), enabled = enabled, isError = invalid,
        label = { Text("Tags") }, minLines = 2, maxLines = 5,
        supportingText = {
            Text(if (invalid) "Use up to 32 tags, with at most 48 characters per tag." else "One tag per line.")
        })
}

@Composable
internal fun <T> CatalogChoice(
    label: String, selected: T, choices: List<T>, display: (T) -> String, enabled: Boolean, tag: String,
    onChoose: (T) -> Unit, modifier: Modifier
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }, enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text("$label: ${display(selected)}") }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            choices.forEachIndexed { index, choice ->
                DropdownMenuItem(text = { Text(display(choice)) }, onClick = {
                    open = false
                    onChoose(choice)
                }, modifier = Modifier.testTag("$tag-$index"))
            }
        }
    }
}

private fun checkedCatalogTags(value: String): Set<String>? {
    if (value.length > RegularCatalog.MAX_TAGS_PER_ITEM * (RegularCatalog.MAX_TAG_CHARS + 1)) return null
    return RegularCatalog.normalizeTags(value.lineSequence().filter(String::isNotBlank).toSet())
}

internal fun ratingLabel(rating: Int): String = when (rating) {
    0 -> "Unrated"
    1 -> "1 star"
    else -> "$rating stars"
}

internal fun flagLabel(flag: RegularCatalog.Flag): String = when (flag) {
    RegularCatalog.Flag.UNFLAGGED -> "Unflagged"
    RegularCatalog.Flag.PICKED -> "Picked"
    RegularCatalog.Flag.REJECTED -> "Rejected"
}
