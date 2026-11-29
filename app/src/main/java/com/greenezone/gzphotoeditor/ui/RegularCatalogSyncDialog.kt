package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import java.util.UUID

internal object CatalogSyncTags {
    const val LIST = "regular-catalog-sync-list"
    const val APPLY = "regular-catalog-sync-apply"

    fun scope(scope: RegularCatalogAdjustments.Scope) = "regular-catalog-sync-" + scope.name.lowercase()
    fun item(id: UUID) = "regular-catalog-sync-item-$id"
}

@Composable
internal fun RegularCatalogSyncDialog(
    source: RegularCatalog.Item,
    candidates: List<RegularCatalog.Item>,
    enabled: Boolean,
    onCancel: () -> Unit,
    onApply: (List<RegularCatalogAdjustments.Anchor>, Set<RegularCatalogAdjustments.Scope>) -> Unit
) {
    var scopes by remember(source) { mutableStateOf<Set<RegularCatalogAdjustments.Scope>>(emptySet()) }
    var selected by remember(source) { mutableStateOf<Set<UUID>>(emptySet()) }
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Sync adjustments") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp).testTag(CatalogSyncTags.LIST),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                item(key = "sync-source") {
                    Text("From “${source.metadata.name}” · Select adjustments and catalog photos.",
                        style = MaterialTheme.typography.bodyMedium)
                }
                items(RegularCatalogAdjustments.Scope.entries, key = { CatalogSyncTags.scope(it) }) { scope ->
                    SyncChoice(scope.label, scope in scopes, enabled, CatalogSyncTags.scope(scope)) { checked ->
                        scopes = if (checked) scopes + scope else scopes - scope
                    }
                }
                item(key = "sync-photos") {
                    Text("Photos", style = MaterialTheme.typography.titleSmall)
                }
                items(candidates, key = { CatalogSyncTags.item(it.id) }) { target ->
                    SyncChoice(target.metadata.name, target.id in selected, enabled, CatalogSyncTags.item(target.id)) { checked ->
                        selected = if (checked) selected + target.id else selected - target.id
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val targets = candidates.filter { it.id in selected }.map { RegularCatalogAdjustments.Anchor.of(it) }
                    onApply(targets, scopes)
                },
                enabled = enabled && scopes.isNotEmpty() && selected.isNotEmpty(),
                modifier = Modifier.testTag(CatalogSyncTags.APPLY)
            ) {
                val label = when (selected.size) {
                    0 -> "Sync adjustments"
                    1 -> "Sync 1 photo"
                    else -> "Sync ${selected.size} photos"
                }
                Text(label)
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") } }
    )
}

@Composable
private fun SyncChoice(
    label: String, checked: Boolean, enabled: Boolean, tag: String, onClick: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
