package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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

private class FolderDraft(val folder: RegularCatalog.Folder?, val parentId: UUID? = null)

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
    when {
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
            onDismissRequest = onClose,
            title = { Text(if (moveTarget == null) "Catalog folders" else "Move folder") },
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
                    } else {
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
                if (moveTarget == null) {
                    TextButton(enabled = enabled, onClick = { onShowPhotos(folder?.id) }) {
                        Text(if (folder == null) "Show all photos" else "Show folder photos")
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = enabled, onClick = {
                    if (moveTarget == null) onClose()
                    else {
                        location = moveTarget.id
                        moving = null
                    }
                }) { Text(if (moveTarget == null) "Close" else "Cancel move") }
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
