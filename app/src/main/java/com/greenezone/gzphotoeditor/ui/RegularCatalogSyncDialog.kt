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
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val PER_PHOTO_ADJUSTMENTS_NOTE = "Crop and Privacy stay with each photo. Edit them separately."

internal object CatalogSyncTags {
    const val LIST = "regular-catalog-sync-list"
    const val APPLY = "regular-catalog-sync-apply"

    fun scope(scope: RegularCatalogAdjustments.Scope) = "regular-catalog-sync-" + scope.name.lowercase()
    fun item(id: UUID) = "regular-catalog-sync-item-$id"
}

@Composable
internal fun RegularCatalogSyncDialog(
    source: RegularCatalog.Item,
    catalog: RegularCatalog,
    enabled: Boolean,
    onCancel: () -> Unit,
    onApply: (List<RegularCatalogAdjustments.Anchor>, Set<RegularCatalogAdjustments.Scope>) -> Unit
) {
    var scopes by remember(source) { mutableStateOf<Set<RegularCatalogAdjustments.Scope>>(emptySet()) }
    var selected by remember(source) { mutableStateOf<Set<UUID>>(emptySet()) }
    val sourceAsset = requireNotNull(catalog.sourceAsset(source.sourceAssetId))
    val availableScopes = RegularCatalogAdjustments.availableScopes(sourceAsset)
    val candidates = if (sourceAsset.managedProfile == null) {
        remember(source, catalog) { RegularCatalogAdjustments.candidates(catalog, source) }
    } else {
        val scanned by produceState<List<RegularCatalogAdjustments.Candidate>?>(null, source, catalog) {
            value = null
            value = withContext(Dispatchers.Default) {
                val worker = currentCoroutineContext()
                RegularCatalogAdjustments.candidates(catalog, source) { worker.ensureActive() }
            }
        }
        scanned
    }
    val photos = candidates.orEmpty()
    val hasCompatible = photos.any { it.compatible }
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
                if (sourceAsset.precisionFormat != null) {
                    item(key = "sync-develop-support") {
                        Text(if (sourceAsset.managedProfile != null) {
                            "Choose PNG16 or TIFF16 photos with matching source and working profiles. " +
                                "Edit Lens, Crop and Privacy on each photo."
                        } else {
                            "Choose RAW photos to copy selected Develop adjustments. Each photo keeps its capture " +
                                "calibration. Edit Lens, Crop and Privacy on each photo."
                        }, style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    item(key = "sync-per-photo-adj") {
                        Text(PER_PHOTO_ADJUSTMENTS_NOTE, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                items(availableScopes, key = { CatalogSyncTags.scope(it) }) { scope ->
                    val label = adjustmentScopeLabel(sourceAsset, scope)
                    SyncChoice(label, scope in scopes, enabled && hasCompatible, CatalogSyncTags.scope(scope)) { checked ->
                        scopes = if (checked) scopes + scope else scopes - scope
                    }
                }
                item(key = "sync-photos") {
                    Text(if (candidates == null) "Checking compatible photos…" else "Photos",
                        style = MaterialTheme.typography.titleSmall)
                }
                items(photos, key = { CatalogSyncTags.item(it.item.id) }) { (target, compatible) ->
                    val label = if (compatible) target.metadata.name else "${target.metadata.name} · Incompatible"
                    SyncChoice(label, target.id in selected, enabled && compatible, CatalogSyncTags.item(target.id)) { checked ->
                        selected = if (checked) selected + target.id else selected - target.id
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val targets = photos.filter { (target, compatible) -> compatible && target.id in selected }
                        .map { RegularCatalogAdjustments.Anchor.of(it.item) }
                    onApply(targets, scopes)
                },
                enabled = enabled && hasCompatible && scopes.isNotEmpty() && selected.isNotEmpty(),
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

internal object CatalogPasteTags {
    const val LIST = "regular-catalog-paste-list"
    const val APPLY = "regular-catalog-paste-apply"

    fun scope(scope: RegularCatalogAdjustments.Scope) = "regular-catalog-paste-" + scope.name.lowercase()
}

@Composable
internal fun RegularCatalogPasteDialog(
    copied: RegularCatalogAdjustments.CopiedAdjustments,
    targetName: String,
    compatible: Boolean,
    enabled: Boolean,
    onCancel: () -> Unit,
    onApply: (Set<RegularCatalogAdjustments.Scope>) -> Unit
) {
    var scopes by remember { mutableStateOf<Set<RegularCatalogAdjustments.Scope>>(emptySet()) }
    val available = RegularCatalogAdjustments.availableScopes(copied.asset)
    AlertDialog(
        onDismissRequest = { if (enabled) onCancel() },
        title = { Text("Paste adjustments") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp).testTag(CatalogPasteTags.LIST)) {
                item {
                    Text("From “${copied.name}” to “$targetName”.", style = MaterialTheme.typography.bodyMedium)
                }
                if (compatible) {
                    item(key = "paste-per-photo-adj") {
                        Text(PER_PHOTO_ADJUSTMENTS_NOTE, style = MaterialTheme.typography.bodyMedium)
                    }
                    items(available, key = { CatalogPasteTags.scope(it) }) { scope ->
                        SyncChoice(adjustmentScopeLabel(copied.asset, scope), scope in scopes,
                            enabled, CatalogPasteTags.scope(scope)) { checked ->
                            scopes = if (checked) scopes + scope else scopes - scope
                        }
                    }
                } else {
                    item {
                        Text("This photo has an incompatible source type or working profile.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(scopes) },
                enabled = enabled && compatible && scopes.isNotEmpty(),
                modifier = Modifier.testTag(CatalogPasteTags.APPLY)
            ) { Text("Paste") }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = enabled) { Text("Cancel") } }
    )
}

private fun adjustmentScopeLabel(
    sourceAsset: RegularCatalog.SourceAsset, scope: RegularCatalogAdjustments.Scope
): String =
    when {
        sourceAsset.isRaw && scope == RegularCatalogAdjustments.Scope.LIGHT -> "Exposure"
        sourceAsset.isRaw && scope == RegularCatalogAdjustments.Scope.WHITE_BALANCE ->
            "White balance · Relative warmth and tint"
        sourceAsset.precisionFormat == null -> scope.label
        else -> when (scope) {
            RegularCatalogAdjustments.Scope.LIGHT -> "Light · Exposure and tone"
            RegularCatalogAdjustments.Scope.COLOR -> "Color · Saturation and mixer"
            RegularCatalogAdjustments.Scope.CURVES -> "Curves · Master and RGB"
            RegularCatalogAdjustments.Scope.DETAIL -> "Detail · Sharpen and noise reduction"
            RegularCatalogAdjustments.Scope.WHITE_BALANCE -> "White balance · Warmth and tint"
            RegularCatalogAdjustments.Scope.RAW_TONE -> "Tone · Contrast and range"
        }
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
