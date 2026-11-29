package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import java.util.UUID

internal data class RegularCatalogFilters(
    val minimumRating: Int = 0,
    val flag: RegularCatalog.Flag? = null,
    val tags: Set<String> = emptySet()
) {
    val active: Boolean get() = minimumRating != 0 || flag != null || tags.isNotEmpty()

    fun query(collectionId: UUID?) = RegularCatalog.Query(
        collectionId = collectionId, requiredTags = tags, minimumRating = minimumRating, flag = flag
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
    var tags by remember(initial) { mutableStateOf(initial.tags.sorted().joinToString("\n")) }
    val parsed = checkedCatalogTags(tags)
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
                CatalogTagsInput(tags, enabled, parsed == null, "regular-catalog-tags") { tags = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let { onSave(initial.copy(rating = rating, flag = flag, tags = it)) } },
                enabled = enabled && parsed != null,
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
    var minimum by remember(initial) { mutableStateOf(initial.minimumRating) }
    var flag by remember(initial) { mutableStateOf(initial.flag) }
    var tags by remember(initial) { mutableStateOf(initial.tags.sorted().joinToString("\n")) }
    val parsed = checkedCatalogTags(tags)
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Filter photos") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogChoice("Minimum", minimum, (0..5).toList(),
                        { if (it == 0) "Any rating" else ratingLabel(it) },
                        enabled, "regular-catalog-minimum", { minimum = it }, Modifier.weight(1f))
                    CatalogChoice("Flag", flag, listOf<RegularCatalog.Flag?>(null) + RegularCatalog.Flag.entries,
                        { it?.let(::flagLabel) ?: "Any flag" },
                        enabled, "regular-catalog-filter-flag", { flag = it }, Modifier.weight(1f))
                }
                CatalogTagsInput(tags, enabled, parsed == null, "regular-catalog-filter-tags") { tags = it }
                TextButton(onClick = { onApply(RegularCatalogFilters()) }, enabled = enabled,
                    modifier = Modifier.testTag("regular-catalog-reset-filters")) { Text("Clear filters") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let { onApply(RegularCatalogFilters(minimum, flag, it)) } },
                enabled = enabled && parsed != null,
                modifier = Modifier.testTag("regular-catalog-apply-filters")
            ) { Text("Apply filters") }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") } }
    )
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
private fun <T> CatalogChoice(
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
