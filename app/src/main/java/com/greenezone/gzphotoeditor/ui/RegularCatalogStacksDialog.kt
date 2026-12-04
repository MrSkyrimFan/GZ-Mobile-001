package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import java.util.UUID

internal data class RegularCatalogStackTarget(val id: UUID, val version: Long)

internal data class RegularCatalogStackEdit(
    val target: RegularCatalogStackTarget?,
    val name: String,
    val members: List<RegularCatalogItemTarget>
)

internal object RegularCatalogStackTags {
    const val OPEN = "regular-catalog-stacks"
    const val NEW = "regular-catalog-stack-new"
    const val NAME = "regular-catalog-stack-name"
    const val SAVE = "regular-catalog-stack-save"
    const val EDIT = "regular-catalog-stack-edit"
    const val REMOVE = "regular-catalog-stack-remove"
    const val CONFIRM_REMOVE = "regular-catalog-stack-confirm-remove"
    const val CANDIDATES = "regular-catalog-stack-candidates"
    fun stack(id: UUID) = "regular-catalog-stack-$id"
    fun member(id: UUID) = "regular-catalog-stack-member-$id"
    fun candidate(id: UUID) = "regular-catalog-stack-candidate-$id"
    fun top(id: UUID) = "regular-catalog-stack-top-$id"
}

private class StackDraft(
    val prior: RegularCatalog.Stack?,
    val photos: List<RegularCatalog.Item>,
    val catalog: RegularCatalog
)
private class StackRemoval(val stack: RegularCatalog.Stack)

private fun RegularCatalog.stackPhotoProvenance(photo: RegularCatalog.Item): String =
    photo.catalogProvenance((photo.origin as? RegularCatalog.ItemOrigin.VirtualCopy)
        ?.sourceItemId?.let(this::item)?.metadata?.name)

@Composable
internal fun RegularCatalogStacksDialog(
    catalog: RegularCatalog,
    busy: Boolean,
    status: String?,
    onClose: () -> Unit,
    onSave: (RegularCatalogStackEdit) -> Unit,
    onUnstack: (RegularCatalogStackTarget) -> Unit,
    onOpen: (RegularCatalogItemTarget) -> Unit
) {
    var expandedId by remember { mutableStateOf<UUID?>(null) }
    var draft by remember { mutableStateOf<StackDraft?>(null) }
    var removing by remember { mutableStateOf<StackRemoval?>(null) }
    var mounted by remember { mutableStateOf(true) }
    val liveBusy by rememberUpdatedState(busy)
    DisposableEffect(Unit) { onDispose { mounted = false } }
    fun canAct() = mounted && !liveBusy
    val shownExpandedId = expandedId
    val expanded = shownExpandedId?.let(catalog::stack)
    val stacks = remember(catalog) { catalog.stacks() }
    val available = remember(catalog, expanded?.id) {
        val occupied = stacks.filter { it.id != expanded?.id }.flatMap { it.memberIds }.toHashSet()
        catalog.query().filter { it.id !in occupied }
    }
    draft?.let { current ->
        fun consumeDraft(): Boolean {
            if (!canAct() || draft !== current) return false
            draft = null
            return true
        }
        key(current) {
            RegularCatalogStackEditor(current, busy, onClose = { consumeDraft() }) { change ->
                if (consumeDraft()) onSave(change)
            }
        }
        return
    }
    removing?.let { current ->
        val stack = current.stack
        fun consumeRemoval(): Boolean {
            if (!canAct() || removing !== current) return false
            removing = null
            return true
        }
        key(current) {
            AlertDialog(
                onDismissRequest = { consumeRemoval() },
                title = { Text("Unstack photos?") },
                text = { Text("“${stack.name}” will be removed. Its photos and edits stay in the catalog.") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        if (consumeRemoval()) onUnstack(RegularCatalogStackTarget(stack.id, stack.version))
                    }, modifier = Modifier.testTag(RegularCatalogStackTags.CONFIRM_REMOVE)) { Text("Unstack") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { consumeRemoval() }) { Text("Cancel") } }
            )
        }
        return
    }
    fun ownsStackList() = canAct() && draft == null && removing == null && expandedId == shownExpandedId
    val back = {
        if (ownsStackList()) {
            if (expanded == null) {
                mounted = false
                onClose()
            } else expandedId = null
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) back() },
        title = { Text(expanded?.name ?: "Photo stacks") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (expanded == null && stacks.isEmpty()) {
                    Text("Group related photos into an ordered stack.")
                }
                if (expanded == null && available.size < 2 && stacks.isNotEmpty()) {
                    Text("Free at least two photos to make another stack.")
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    if (expanded == null) {
                        items(stacks, key = RegularCatalog.Stack::id) { stack ->
                            val top = requireNotNull(catalog.item(stack.memberIds.first()))
                            StackPhotoAction(
                                stack.name,
                                "${stack.memberIds.size} photos · Top photo: ${top.metadata.name} · ${catalog.stackPhotoProvenance(top)}",
                                RegularCatalogStackTags.stack(stack.id), !busy
                            ) { if (ownsStackList()) expandedId = stack.id }
                        }
                    } else {
                        items(expanded.memberIds, key = { it }) { id ->
                            val photo = requireNotNull(catalog.item(id))
                            val action = if (id == expanded.memberIds.first()) "Top photo · Open photo" else "Open photo"
                            StackPhotoAction(photo.metadata.name, "${catalog.stackPhotoProvenance(photo)} · $action",
                                RegularCatalogStackTags.member(id), !busy) {
                                if (ownsStackList()) {
                                    mounted = false
                                    onOpen(photo.target())
                                }
                            }
                        }
                        item("unstack") {
                            TextButton(
                                enabled = !busy,
                                onClick = { if (ownsStackList()) removing = StackRemoval(expanded) },
                                modifier = Modifier.testTag(RegularCatalogStackTags.REMOVE)
                            ) { Text("Unstack…") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (expanded != null || available.size >= 2),
                onClick = { if (ownsStackList()) draft = StackDraft(expanded, available, catalog) },
                modifier = Modifier.testTag(if (expanded == null) RegularCatalogStackTags.NEW else RegularCatalogStackTags.EDIT)
            ) { Text(if (expanded == null) "New stack" else "Edit stack") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = back) {
            Text(if (expanded == null) "Close" else "Back")
        } }
    )
}

@Composable
private fun RegularCatalogStackEditor(
    draft: StackDraft,
    busy: Boolean,
    onClose: () -> Unit,
    onSave: (RegularCatalogStackEdit) -> Unit
) {
    var name by remember(draft) { mutableStateOf(draft.prior?.name.orEmpty()) }
    var members by remember(draft) { mutableStateOf(draft.prior?.memberIds.orEmpty()) }
    val byId = remember(draft) { draft.photos.associateBy(RegularCatalog.Item::id) }
    val ordered = remember(draft, members) {
        val selected = members.toHashSet()
        members.map(byId::getValue) + draft.photos.filter { it.id !in selected }
    }
    fun canSave() = !busy && name.isNotBlank() && members.size >= 2
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (draft.prior == null) "New photo stack" else "Edit photo stack") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = name, onValueChange = {
                    if (it.length <= RegularCatalog.MAX_NAME_CHARS && it.none(Char::isISOControl)) name = it
                }, enabled = !busy, singleLine = true, label = { Text("Stack name") },
                    modifier = Modifier.fillMaxWidth().testTag(RegularCatalogStackTags.NAME))
                Text("Choose 2–${RegularCatalog.MAX_STACK_MEMBERS} photos. The first photo represents the stack.",
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 290.dp).testTag(RegularCatalogStackTags.CANDIDATES)) {
                    items(ordered, key = RegularCatalog.Item::id) { item ->
                        val position = members.indexOf(item.id)
                        val action = when (position) {
                            -1 -> "Add to stack"
                            0 -> "Top photo · Remove from stack"
                            else -> "Photo ${position + 1} · Remove from stack"
                        }
                        Column {
                            StackPhotoAction(item.metadata.name, "${draft.catalog.stackPhotoProvenance(item)} · $action",
                                RegularCatalogStackTags.candidate(item.id),
                                !busy && (position >= 0 || members.size < RegularCatalog.MAX_STACK_MEMBERS)
                            ) {
                                members = if (position >= 0) members - item.id else members + item.id
                            }
                            if (position > 0) {
                                TextButton(enabled = !busy,
                                    onClick = { members = listOf(item.id) + (members - item.id) },
                                    modifier = Modifier.testTag(RegularCatalogStackTags.top(item.id))) {
                                    Text("Move to top")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave(),
                onClick = {
                    if (canSave()) onSave(RegularCatalogStackEdit(
                        draft.prior?.let { RegularCatalogStackTarget(it.id, it.version) }, name,
                        members.map { byId.getValue(it).target() }
                    ))
                },
                modifier = Modifier.testTag(RegularCatalogStackTags.SAVE)
            ) { Text("Save stack") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun StackPhotoAction(
    name: String, detail: String, tag: String, enabled: Boolean, onClick: () -> Unit
) {
    TextButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) {
        Row(Modifier.fillMaxWidth()) {
            Column {
                Text(name)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
