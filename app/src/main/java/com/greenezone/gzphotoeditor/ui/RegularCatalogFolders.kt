package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import java.util.UUID

private class FolderDraft(val folder: RegularCatalog.Folder?, val parentId: UUID? = null)

private data class PhotoMoveDraft(
    val lead: RegularCatalog.Item,
    val photos: List<RegularCatalog.Item>,
    val returnFolderId: UUID?,
    val checked: Set<UUID> = setOf(lead.id),
    val choosingDestination: Boolean = false
)

@Composable
internal fun RegularCatalogFolders(
    catalog: RegularCatalog,
    initialFolder: UUID?,
    selectedPhoto: RegularCatalog.Item?,
    enabled: Boolean,
    onClose: () -> Unit,
    onShowPhotos: (UUID?) -> Unit,
    onMutation: (RegularCatalogMutation) -> Unit
) {
    var location by remember { mutableStateOf(initialFolder) }
    var naming by remember { mutableStateOf<FolderDraft?>(null) }
    var name by remember { mutableStateOf("") }
    var moving by remember { mutableStateOf<FolderDraft?>(null) }
    var removing by remember { mutableStateOf<FolderDraft?>(null) }
    var photoMove by remember { mutableStateOf<PhotoMoveDraft?>(null) }
    val folder = location?.let(catalog::folder)
    val children = catalog.folders().filter { it.parentId == folder?.id }
    val parentNames = generateSequence(folder) { it.parentId?.let(catalog::folder) }
        .map { it.name }.toList().asReversed()
    val nameValid = name.isNotBlank() && name.length <= RegularCatalog.MAX_NAME_CHARS &&
        name.none(Char::isISOControl)

    fun startNaming(target: RegularCatalog.Folder?) {
        name = target?.name.orEmpty()
        naming = FolderDraft(target, folder?.id)
    }

    val nameDraft = naming
    val removeDraft = removing
    val removeTarget = removeDraft?.folder
    val moveDraft = moving
    val moveTarget = moveDraft?.folder
    val photoDraft = photoMove
    fun closeOrCancelMove() {
        if (!enabled || photoMove !== photoDraft || moving !== moveDraft ||
            naming !== nameDraft || removing !== removeDraft) return
        when {
            photoDraft != null -> {
                location = photoDraft.returnFolderId
                photoMove = null
            }
            moveTarget != null -> {
                location = moveTarget.id
                moving = null
            }
            else -> onClose()
        }
    }

    val peers = remember(catalog, selectedPhoto) {
        if (selectedPhoto == null) emptyList()
        else catalog.query(RegularCatalog.Query(folderId = selectedPhoto.folderId))
            .filter { it.folderId == selectedPhoto.folderId }
    }
    when {
        photoDraft != null && !photoDraft.choosingDestination -> AlertDialog(
            onDismissRequest = ::closeOrCancelMove,
            title = { Text("Choose photos to move") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(photoDraft.photos, key = { it.id.toString() }) { photo ->
                        val checked = photo.id in photoDraft.checked
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .testTag("catalog-move-photo-" + photo.id)
                                .toggleable(checked, enabled && photo.id != photoDraft.lead.id, Role.Checkbox) { selected ->
                                    if (photoMove === photoDraft) {
                                        photoMove = photoDraft.copy(checked = if (selected)
                                            photoDraft.checked + photo.id else photoDraft.checked - photo.id)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            val title = if (photo.origin is RegularCatalog.ItemOrigin.VirtualCopy)
                                photo.metadata.name + " · Virtual copy" else photo.metadata.name
                            Text(title)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = enabled && photoDraft.checked.size >= 2, onClick = {
                    if (photoMove === photoDraft) {
                        location = photoDraft.lead.folderId?.let(catalog::folder)?.parentId
                        photoMove = photoDraft.copy(choosingDestination = true)
                    }
                }) { Text("Choose destination") }
            },
            dismissButton = {
                TextButton(enabled = enabled, onClick = ::closeOrCancelMove) { Text("Cancel") }
            }
        )
        nameDraft != null -> AlertDialog(
            onDismissRequest = { if (enabled && naming === nameDraft) naming = null },
            title = { Text(if (nameDraft.folder == null) "New folder" else "Rename folder") },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("Folder name") }, modifier = Modifier.testTag("catalog-folder-name")
                )
            },
            confirmButton = {
                TextButton(enabled = enabled && nameValid, onClick = {
                    if (naming === nameDraft && enabled) {
                        val target = nameDraft.folder
                        val folderName = name
                        val newId = UUID.randomUUID()
                        onMutation(RegularCatalogMutation(if (target == null) "Folder created." else "Folder renamed.") {
                            if (target == null) it.createFolder(newId, folderName, nameDraft.parentId)
                            else it.updateFolder(target.id, target.version, folderName, target.parentId)
                        })
                    }
                }) { Text(if (nameDraft.folder == null) "Create folder" else "Save name") }
            },
            dismissButton = { TextButton(onClick = { if (naming === nameDraft) naming = null }, enabled = enabled) {
                Text("Cancel")
            } }
        )
        removeTarget != null -> AlertDialog(
            onDismissRequest = { if (enabled) removing = null },
            title = { Text("Remove empty folder?") },
            text = { Text(removeTarget.name) },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    if (removing === removeDraft && enabled) {
                        onMutation(RegularCatalogMutation("Folder removed.") {
                            it.deleteEmptyFolder(removeTarget.id, removeTarget.version)
                        })
                    }
                }) { Text("Remove folder") }
            },
            dismissButton = { TextButton(onClick = { removing = null }, enabled = enabled) { Text("Cancel") } }
        )
        else -> AlertDialog(
            onDismissRequest = ::closeOrCancelMove,
            title = {
                Text(when {
                    photoDraft != null -> "Move photos"
                    moveTarget != null -> "Move folder"
                    else -> "Catalog folders"
                })
            },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(parentNames.joinToString(" / ").ifEmpty { "Catalog root" })
                    if (folder != null) FolderButton(
                        if (folder.parentId == null) "Up to Catalog root" else "Up one folder", enabled
                    ) { location = folder.parentId }
                    for (child in children) {
                        FolderButton(child.name, enabled && child.id != moveTarget?.id,
                            Modifier.testTag("catalog-folder-" + child.id)) {
                            location = child.id
                        }
                    }
                    if (moveTarget != null) {
                        FolderButton("Move folder here", enabled && folder?.id != moveTarget.parentId) {
                            if (moving === moveDraft && location == folder?.id && enabled) {
                                onMutation(RegularCatalogMutation("Folder moved.") {
                                    it.updateFolder(moveTarget.id, moveTarget.version, moveTarget.name, folder?.id)
                                })
                            }
                        }
                    } else if (photoDraft == null) {
                        FolderButton("New folder…", enabled) { startNaming(null) }
                        if (folder != null) {
                            FolderButton("Rename folder…", enabled) { startNaming(folder) }
                            FolderButton("Move folder…", enabled) {
                                moving = FolderDraft(folder)
                                location = folder.parentId
                            }
                            val empty = children.isEmpty() &&
                                catalog.query(RegularCatalog.Query(folderId = folder.id)).isEmpty()
                            if (empty) FolderButton("Remove empty folder…", enabled) {
                                removing = FolderDraft(folder)
                            }
                        }
                        if (selectedPhoto != null && peers.size >= 2) {
                            FolderButton("Move photos together…", enabled) {
                                photoMove = PhotoMoveDraft(selectedPhoto, peers, location)
                            }
                        }
                        if (selectedPhoto != null && selectedPhoto.folderId != folder?.id) {
                            Text("Selected photo · " + selectedPhoto.metadata.name)
                            FolderButton(if (folder == null) "Remove photo from its folder" else "Move selected photo here", enabled) {
                                if (location == folder?.id && moving == null && naming == null &&
                                    removing == null && enabled) {
                                    val target = selectedPhoto.target()
                                    onMutation(RegularCatalogMutation("Photo location updated.", selectedTarget = target) {
                                        it.moveItemToFolder(target.itemId, target.itemVersion, folder?.id)
                                    })
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (photoDraft != null) {
                    TextButton(
                        enabled = enabled && folder?.id != photoDraft.lead.folderId,
                        onClick = {
                            if (photoMove === photoDraft && location == folder?.id && enabled) {
                                val chosen = photoDraft.photos.filter { it.id in photoDraft.checked }
                                onMutation(RegularCatalogMutation(
                                    success = "${chosen.size} photos moved.",
                                    selectAfter = photoDraft.lead.id,
                                    selectedTarget = photoDraft.lead.target(),
                                    showMovedFolder = true
                                ) { it.moveItemsToFolder(chosen, folder) })
                            }
                        }
                    ) { Text("Move ${photoDraft.checked.size} photos here") }
                } else if (moveTarget == null) {
                    TextButton(enabled = enabled, onClick = { onShowPhotos(folder?.id) }) {
                        Text(if (folder == null) "Show all photos" else "Show folder photos")
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = enabled, onClick = ::closeOrCancelMove) {
                    Text(if (moveTarget == null && photoDraft == null) "Close" else "Cancel move")
                }
            }
        )
    }
}

@Composable
private fun FolderButton(
    label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    TextButton(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) { Text(label) }
}
