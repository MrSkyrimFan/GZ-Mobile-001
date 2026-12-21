package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import com.greenezone.gzphotoeditor.editor.RegularDevelopLook
import com.greenezone.gzphotoeditor.editor.RegularDevelopLooks
import com.greenezone.gzphotoeditor.editor.RegularLookFile
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RegularDevelopLookAccess(
    val inputProfile: RegularWorkingProfile,
    val document: EditDocument,
    val isCurrent: () -> Boolean,
    val raw: Boolean = false,
    val apply: (RegularDevelopLook, Set<RegularCatalogAdjustments.Scope>) -> Boolean
)

internal object RegularDevelopLookTags {
    const val LIST = "regular-develop-look-list"
    const val NAME = "regular-develop-look-name"
    const val SAVE = "regular-develop-look-save"
    const val APPLY = "regular-develop-look-apply"
    fun look(name: String) = "regular-develop-look-$name"
    fun scope(scope: RegularCatalogAdjustments.Scope) = "regular-develop-look-scope-${scope.name.lowercase()}"
    fun include(scope: RegularCatalogAdjustments.Scope) = "regular-develop-look-include-" + scope.name.lowercase()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RegularDevelopLooksDialog(session: RegularDevelopLookAccess, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var looks by remember(session) { mutableStateOf<List<RegularDevelopLook>?>(null) }
    var selected by remember(session) { mutableStateOf<RegularDevelopLook?>(null) }
    var remove by remember(session) { mutableStateOf<RegularDevelopLook?>(null) }
    var draftName by remember(session) { mutableStateOf<String?>(null) }
    var savedExtraScopes by remember(session) { mutableStateOf(RegularDevelopLook.defaultExtraScopes(session.document, session.raw)) }
    var status by remember(session) { mutableStateOf("Loading looks…") }
    var busy by remember(session) { mutableStateOf(true) }
    var mounted by remember(session) { mutableStateOf(false) }
    var applyAuthority by remember(session) { mutableStateOf(Any()) }
    val choice = selected
    val scopeOptions = choice?.scopes ?: RegularCatalogAdjustments.lookScopes
    var selectedScopes by remember(session, choice) { mutableStateOf(scopeOptions.toSet()) }

    DisposableEffect(session) {
        mounted = true
        onDispose { mounted = false }
    }
    fun close() {
        if (!mounted) return
        mounted = false
        onClose()
    }
    fun select(look: RegularDevelopLook) {
        if (!mounted || busy || draftName != null || remove != null || selected == look) return
        applyAuthority = Any()
        selected = look
    }

    LaunchedEffect(session, context) {
        when (val result = RegularDevelopLooks.load(context)) {
            is RegularDevelopLooks.Result.Ready -> {
                looks = result.looks
                status = ""
            }
            is RegularDevelopLooks.Result.Refused -> status = result.reason
        }
        busy = false
    }
    val deletion = remove
    if (deletion != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) remove = null },
            title = { Text("Remove Develop look?") },
            text = { Text(deletion.name) },
            confirmButton = {
                TextButton(onClick = {
                    busy = true
                    scope.launch {
                        when (val result = RegularDevelopLooks.remove(context, deletion)) {
                            is RegularDevelopLooks.Result.Ready -> {
                                looks = result.looks
                                selected = null
                                status = "Develop look removed."
                            }
                            is RegularDevelopLooks.Result.Refused -> status = result.reason
                        }
                        remove = null
                        busy = false
                    }
                }, enabled = !busy) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { remove = null }, enabled = !busy) { Text("Cancel") } }
        )
        return
    }
    val name = draftName
    val normalizedName = name?.let(RegularLookFile::normalizedName)
    val matches = choice?.matches(session.inputProfile, session.document, session.raw) == true
    val currentApplyAuthority = applyAuthority
    val canApply = !busy && name == null && matches && selectedScopes.isNotEmpty()
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        // Apply this window's safe insets before measuring the scrollable look list.
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Develop looks") },
        text = {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 380.dp).testTag(RegularDevelopLookTags.LIST),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                item {
                    TextButton(onClick = {
                        if (!mounted || busy || draftName != null || remove != null) return@TextButton
                        applyAuthority = Any()
                        draftName = ""
                        savedExtraScopes = RegularDevelopLook.defaultExtraScopes(session.document, session.raw)
                        status = ""
                    }, enabled = !busy && looks != null && name == null) { Text("Save my look") }
                }
                if (name != null) {
                    item {
                        val guidance = if (name.isNotBlank() && normalizedName == null) {
                            if (RegularLookFile.isNameOverLimit(name)) {
                                "Use up to ${RegularLookFile.MAX_NAME_LENGTH} characters. Some symbols, like emoji, count as two."
                            } else {
                                "Remove unsupported characters from the look name."
                            }
                        } else null
                        OutlinedTextField(
                            value = name,
                            onValueChange = { draftName = it },
                            modifier = Modifier.fillMaxWidth().testTag(RegularDevelopLookTags.NAME),
                            label = { Text("Look name") },
                            enabled = !busy,
                            singleLine = true,
                            isError = guidance != null,
                            supportingText = if (guidance != null) {
                                { Text(guidance) }
                            } else null
                        )
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val extraGroups = buildList {
                                add(RegularCatalogAdjustments.Scope.DETAIL)
                                if (!session.raw) add(RegularCatalogAdjustments.Scope.WHITE_BALANCE)
                            }
                            for (group in extraGroups) {
                                FilterChip(
                                    selected = group in savedExtraScopes,
                                    onClick = {
                                        savedExtraScopes = if (group in savedExtraScopes) savedExtraScopes - group
                                            else savedExtraScopes + group
                                    },
                                    enabled = !busy,
                                    label = { Text("Include " + group.label.lowercase()) },
                                    modifier = Modifier.testTag(RegularDevelopLookTags.include(group))
                                )
                            }
                        }
                    }
                    item {
                        Row {
                            TextButton(onClick = {
                                if (!session.isCurrent() || busy || draftName != name || normalizedName == null) {
                                    return@TextButton
                                }
                                val included = savedExtraScopes
                                busy = true
                                scope.launch {
                                    val result = RegularDevelopLooks.save(context, normalizedName, session.inputProfile, session.document,
                                        included, raw = session.raw) {
                                        withContext(Dispatchers.Main.immediate) { session.isCurrent() }
                                    }
                                    when (result) {
                                        is RegularDevelopLooks.Result.Ready -> {
                                            looks = result.looks
                                            draftName = null
                                            status = "Develop look saved."
                                        }
                                        is RegularDevelopLooks.Result.Refused -> status = result.reason
                                    }
                                    busy = false
                                }
                            }, enabled = !busy && normalizedName != null,
                                modifier = Modifier.testTag(RegularDevelopLookTags.SAVE)) { Text("Save") }
                            TextButton(onClick = {
                                draftName = null
                                status = ""
                            }, enabled = !busy) { Text("Cancel") }
                        }
                    }
                }
                if (status.isNotEmpty()) item { Text(status, style = MaterialTheme.typography.bodyMedium) }
                items(looks.orEmpty(), key = { it.name }) { look ->
                    val compatible = look.matches(session.inputProfile, session.document, session.raw)
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = choice == look, onClick = { select(look) },
                                enabled = !busy && name == null, modifier = Modifier.testTag(RegularDevelopLookTags.look(look.name)))
                            TextButton(onClick = { select(look) }, enabled = !busy && name == null,
                                modifier = Modifier.weight(1f)) {
                                Text(when {
                                    compatible -> look.name
                                    look.raw != session.raw -> "${look.name} · Different source type"
                                    else -> "${look.name} · Different profile"
                                })
                            }
                        }
                        if (choice == look && compatible && name == null) {
                            Text("Adjustments to apply", style = MaterialTheme.typography.bodyMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                scopeOptions.forEach { scope ->
                                    FilterChip(
                                        selected = scope in selectedScopes,
                                        onClick = {
                                            if (!mounted || busy || draftName != null || remove != null ||
                                                selected != look) return@FilterChip
                                            applyAuthority = Any()
                                            selectedScopes = if (scope in selectedScopes) selectedScopes - scope
                                                else selectedScopes + scope
                                        },
                                        enabled = !busy,
                                        label = {
                                            Text(if (session.raw && scope == RegularCatalogAdjustments.Scope.LIGHT)
                                                "Exposure" else scope.label)
                                        },
                                        modifier = Modifier.testTag(RegularDevelopLookTags.scope(scope))
                                    )
                                }
                            }
                        }
                    }
                }
                if (choice != null) {
                    item {
                        TextButton(onClick = {
                            if (!mounted || busy || draftName != null || remove != null ||
                                selected != choice) return@TextButton
                            applyAuthority = Any()
                            remove = choice
                        }, enabled = !busy && name == null) {
                            Text("Remove selected look")
                        }
                    }
                }
            }
        },
        confirmButton = {
            // A retained accessibility action must keep its original selection and scope authority.
            key(currentApplyAuthority, canApply) {
                TextButton(onClick = {
                    if (!canApply || !mounted || applyAuthority !== currentApplyAuthority ||
                        busy || draftName != null || remove != null || selected != choice) return@TextButton
                    if (choice != null && session.isCurrent() && session.apply(choice, selectedScopes)) close()
                    else status = "The current photo changed. Open Develop looks again."
                }, enabled = canApply,
                    modifier = Modifier.testTag(RegularDevelopLookTags.APPLY)) { Text("Apply look") }
            }
        },
        dismissButton = { TextButton(onClick = { if (!busy) close() }, enabled = !busy) { Text("Close") } }
    )
}
