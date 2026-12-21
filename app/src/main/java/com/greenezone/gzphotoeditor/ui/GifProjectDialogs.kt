package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVerifiedVideo
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal data class GifSaveCapture(
    val token: WorkspaceOperationToken,
    val document: GifDocument,
    val project: NamedProjectRef?,
    val saveAs: Boolean,
    val createOnly: Boolean = false
)

@Composable
internal fun GifProjectSaveDialog(
    capture: GifSaveCapture,
    onSaved: (NamedProjectRef) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(capture) { mutableStateOf(if (capture.saveAs) "" else capture.project?.name.orEmpty()) }
    var conflict by remember(capture) { mutableStateOf<NamedProjectRef?>(null) }
    var error by remember(capture) { mutableStateOf("") }
    var saving by remember(capture) { mutableStateOf(false) }
    var retryIntent by remember(capture) { mutableStateOf<ProjectSaveIntent?>(null) }
    var fixedFailure by remember(capture) { mutableStateOf<ProjectSaveFailure?>(null) }
    var createNew by remember(capture) {
        mutableStateOf(capture.saveAs || capture.createOnly || capture.project == null)
    }
    val active = remember(capture) { AtomicBoolean(true) }
    DisposableEffect(active) { onDispose { active.set(false) } }

    fun dismiss() {
        if (!saving && active.compareAndSet(true, false)) onDismiss()
    }
    fun chooseAnotherName(clearName: Boolean = false) {
        if (!active.get() || saving) return
        createNew = true
        conflict = null
        fixedFailure = null
        retryIntent = null
        error = ""
        if (clearName) draft = ""
    }

    fun save(intent: ProjectSaveIntent) {
        if (!active.get() || saving || fixedFailure != null) return
        if (capture.createOnly && intent !is ProjectSaveIntent.Create) return
        saving = true
        error = ""
        retryIntent = intent
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (capture.createOnly) {
                        val source = requireNotNull(capture.document.video)
                        val job = coroutineContext
                        GifVerifiedVideo.verify(context, Uri.parse(source.uri), requireNotNull(source.fingerprint)) {
                            job.ensureActive()
                        }
                    }
                    GifStore.saveNamed(context, intent, capture.document)
                }
                if (!active.get()) return@launch
                when (result) {
                    is ProjectSaveResult.Saved -> {
                        onSaved(result.project)
                        active.set(false)
                    }
                    is ProjectSaveResult.Exists -> {
                        retryIntent = null
                        if (capture.createOnly) error = "Choose a different name to keep the existing project."
                        else conflict = result.project
                    }
                    is ProjectSaveResult.Rejected -> {
                        if (result.reason == ProjectSaveFailure.INVALID_NAME) retryIntent = null
                        if (result.reason in setOf(ProjectSaveFailure.TARGET_CHANGED, ProjectSaveFailure.FULL,
                                ProjectSaveFailure.TOO_LARGE, ProjectSaveFailure.INVALID_DOCUMENT)) {
                            fixedFailure = result.reason
                            retryIntent = null
                        }
                        error = when (result.reason) {
                            ProjectSaveFailure.FULL -> "The saved GIF project list is full (12 projects). Delete a saved project to free a slot."
                            ProjectSaveFailure.TARGET_CHANGED -> "This saved project changed. Cancel to keep your current work, or choose another name to save a new project."
                            ProjectSaveFailure.TOO_LARGE -> "This GIF project exceeds the supported saved-project size. Return to your GIF and reduce the saved edits before saving again."
                            ProjectSaveFailure.INVALID_DOCUMENT -> "This GIF project cannot be saved with its current sources or timing. Return to your GIF to correct it before saving again."
                            ProjectSaveFailure.INVALID_NAME -> "Enter a name for this GIF project."
                            ProjectSaveFailure.STORAGE_FAILURE -> "Could not save this GIF project. Retry or cancel; your edits remain here."
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: GifVerifiedVideo.Changed) {
                error = "The original source changed after preview. Restore it and retry, or cancel and compare again."
            }
            catch (_: Exception) { error = "Could not save this GIF project. Retry or cancel; your edits remain here." }
            finally { saving = false }
        }
    }
    val current = capture.project
    LaunchedEffect(capture.token.operationId) {
        if (current != null && !createNew) save(ProjectSaveIntent.Update(current))
    }
    val existing = conflict
    when {
        saving -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Saving GIF project") },
            text = { Text("Your current edits stay here until saving finishes.") },
            confirmButton = {}
        )
        existing != null -> {
            val dialogMounted = remember(capture, existing) { AtomicBoolean(true) }
            DisposableEffect(dialogMounted) { onDispose { dialogMounted.set(false) } }
            fun ownsConflict() = active.get() && dialogMounted.get() && !saving && conflict === existing
            fun dismissConflict() { if (ownsConflict()) dismiss() }
            AlertDialog(
                onDismissRequest = ::dismissConflict,
                title = { Text("Replace GIF project?") },
                text = { Text("Replace the saved project “" + existing.name + "” with the captured GIF edits?") },
                confirmButton = {
                    TextButton(onClick = {
                        if (ownsConflict()) {
                            conflict = null
                            save(ProjectSaveIntent.Replace(existing))
                        }
                    }) {
                        Text("Replace", color = EditorMint)
                    }
                },
                dismissButton = { Row {
                    TextButton(onClick = ::dismissConflict) { Text("Cancel", color = EditorMuted) }
                    TextButton(onClick = { if (ownsConflict()) chooseAnotherName() }) {
                        Text("Choose another name", color = EditorMint)
                    }
                } }
            )
        }
        fixedFailure != null -> {
            val refusal = checkNotNull(fixedFailure)
            val dialogMounted = remember(capture, refusal) { AtomicBoolean(true) }
            DisposableEffect(dialogMounted) { onDispose { dialogMounted.set(false) } }
            fun ownsRefusal() = active.get() && dialogMounted.get() && !saving &&
                fixedFailure == refusal && conflict == null
            fun dismissRefusal() { if (ownsRefusal()) dismiss() }
            AlertDialog(
                onDismissRequest = ::dismissRefusal,
                title = { Text("GIF project not saved") },
                text = { Text(error) },
                confirmButton = {
                    if (refusal == ProjectSaveFailure.TARGET_CHANGED) {
                        TextButton(onClick = {
                            if (ownsRefusal()) chooseAnotherName(clearName = true)
                        }) {
                            Text("Choose another name", color = EditorMint)
                        }
                    }
                },
                dismissButton = { TextButton(onClick = ::dismissRefusal) { Text("Cancel", color = EditorMuted) } }
            )
        }
        retryIntent != null && error.isNotBlank() -> {
            val failedIntent = checkNotNull(retryIntent)
            val dialogMounted = remember(capture, failedIntent) { AtomicBoolean(true) }
            DisposableEffect(dialogMounted) { onDispose { dialogMounted.set(false) } }
            fun ownsRetry() = active.get() && dialogMounted.get() && !saving &&
                fixedFailure == null && conflict == null && retryIntent === failedIntent && error.isNotBlank()
            fun dismissRetry() { if (ownsRetry()) dismiss() }
            AlertDialog(
                onDismissRequest = ::dismissRetry,
                title = { Text("GIF project not saved") },
                text = { Text(error) },
                confirmButton = {
                    TextButton(onClick = { if (ownsRetry()) save(failedIntent) }) { Text("Retry", color = EditorMint) }
                },
                dismissButton = { TextButton(onClick = ::dismissRetry) { Text("Cancel", color = EditorMuted) } }
            )
        }
        current != null && !createNew -> {
            val dialogMounted = remember(capture, current) { AtomicBoolean(true) }
            DisposableEffect(dialogMounted) { onDispose { dialogMounted.set(false) } }
            fun ownsUpdate() = active.get() && dialogMounted.get() && !saving && !createNew &&
                fixedFailure == null && conflict == null && retryIntent == null
            fun dismissUpdate() { if (ownsUpdate()) dismiss() }
            AlertDialog(
                onDismissRequest = ::dismissUpdate,
                title = { Text("Save GIF project") },
                text = { Text(error.ifBlank { "Preparing the captured GIF project." }) },
                confirmButton = {
                    TextButton(onClick = {
                        if (ownsUpdate()) save(ProjectSaveIntent.Update(current))
                    }) { Text("Retry", color = EditorMint) }
                },
                dismissButton = { TextButton(onClick = ::dismissUpdate) { Text("Cancel", color = EditorMuted) } }
            )
        }
        else -> {
            val formMounted = remember(capture) { AtomicBoolean(true) }
            DisposableEffect(formMounted) { onDispose { formMounted.set(false) } }
            fun ownsForm() = active.get() && formMounted.get() && !saving &&
                fixedFailure == null && conflict == null
            SaveNameDialog(
                when {
                    capture.createOnly -> "Name corrected GIF copy"
                    capture.saveAs || current != null -> "Save GIF project as"
                    else -> "Save GIF project"
                },
                error.ifBlank {
                    if (capture.createOnly) "The original project keeps its current framing."
                    else "Reopen your sources with these edits and timing settings."
                },
                draft, { if (ownsForm()) { draft = it; error = "" } },
                {
                    if (ownsForm()) {
                        val name = GifStore.projectName(draft)
                        if (name == null) error = "Enter a name for this GIF project."
                        else save(ProjectSaveIntent.Create(name))
                    }
                }, { if (ownsForm()) dismiss() }
            )
        }
    }
}

@Composable
internal fun GifSavedProjectsDialog(
    names: List<String>,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    onIdentifyDelete: suspend (String) -> GifStore.NamedDeleteTarget?,
    onDelete: suspend (GifStore.NamedDeleteTarget) -> Boolean,
    onDismiss: () -> Unit,
    onOpenLinked: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var deleteTarget by remember { mutableStateOf<GifStore.NamedDeleteTarget?>(null) }
    var deleteFailed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val interactive = enabled && !working
    val pending = deleteTarget
    if (pending == null) {
        @Composable
        fun ShelfEntries() {
            if (deleteFailed) Text("Could not delete this GIF project.", color = EditorMuted)
            if (names.isEmpty()) Text("No saved GIF projects yet.", color = EditorMuted)
            if (onOpenLinked != null) TextButton(enabled = interactive, onClick = onOpenLinked) {
                Text("Open linked GIF project…", color = EditorMint)
            }
        }

        @Composable
        fun OpenProject(
            name: String, modifier: Modifier, separateName: Boolean = false, nameStyle: TextStyle? = null
        ) {
            val label = if (separateName) modifier.semantics { contentDescription = "Open $name" }
                else modifier
            TextButton(
                modifier = label, enabled = interactive, onClick = { onOpen(name) },
                contentPadding = ButtonDefaults.TextButtonContentPadding
            ) {
                Text(if (separateName) "Open" else name, color = EditorMint, style = nameStyle ?: LocalTextStyle.current)
            }
        }

        @Composable
        fun DeleteProject(name: String, modifier: Modifier = Modifier) {
            TextButton(
                modifier = modifier.semantics { contentDescription = "Delete $name" },
                enabled = interactive,
                onClick = {
                    deleteFailed = false
                    working = true
                    scope.launch {
                        try {
                            deleteTarget = onIdentifyDelete(name)
                            deleteFailed = deleteTarget == null
                        } finally {
                            working = false
                        }
                    }
                }
            ) { Text("Delete saved project", color = EditorMuted) }
        }

        @Composable
        fun CloseShelf(modifier: Modifier = Modifier) {
            TextButton(modifier = modifier, enabled = interactive, onClick = onDismiss) { Text("Close") }
        }

        val configuration = LocalConfiguration.current
        val density = LocalDensity.current
        val hasLegacyNames = remember(names) { names.any { GifStore.projectName(it) != it } }
        val compact = configuration.screenWidthDp in 1..320 ||
            configuration.screenHeightDp in 1 until 420 || density.fontScale > 1f || hasLegacyNames
        if (compact) {
            Dialog(
                onDismissRequest = { if (interactive) onDismiss() },
                properties = DialogProperties(decorFitsSystemWindows = false)
            ) {
                BoxWithConstraints(Modifier.safeDrawingPadding()) {
                    val bodyPadding = 16.dp
                    val targetSize = 48.dp
                    val buttonPadding = ButtonDefaults.TextButtonContentPadding
                    val layoutDirection = LocalLayoutDirection.current
                    val textMeasurer = rememberTextMeasurer()
                    val nameStyle = MaterialTheme.typography.labelLarge
                    val textWidth = with(density) {
                        constraints.maxWidth - 2 * bodyPadding.roundToPx() -
                            buttonPadding.calculateLeftPadding(layoutDirection).roundToPx() -
                            buttonPadding.calculateRightPadding(layoutDirection).roundToPx()
                    }
                    val verticalButtonPadding = with(density) {
                        buttonPadding.calculateTopPadding().roundToPx() +
                            buttonPadding.calculateBottomPadding().roundToPx()
                    }
                    val minTargetHeight = with(density) { targetSize.roundToPx() }
                    val minButtonHeight = with(density) { ButtonDefaults.MinHeight.roundToPx() }
                    val viewportHeight = constraints.maxHeight
                    val canMeasureName = constraints.hasBoundedWidth && constraints.hasBoundedHeight && textWidth > 0
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AlertDialogDefaults.shape,
                        color = AlertDialogDefaults.containerColor,
                        tonalElevation = AlertDialogDefaults.TonalElevation
                    ) {
                        // The heading and Close scroll with the list, leaving the safe viewport for each action.
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bodyPadding),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Saved GIF projects",
                                modifier = Modifier.semantics { heading() },
                                style = MaterialTheme.typography.headlineSmall,
                                color = AlertDialogDefaults.titleContentColor
                            )
                            ShelfEntries()
                            names.forEach { name ->
                                val separateName = !canMeasureName || maxOf(
                                    minTargetHeight, minButtonHeight,
                                    textMeasurer.measure(
                                        text = AnnotatedString(name),
                                        style = nameStyle,
                                        constraints = Constraints(maxWidth = textWidth)
                                    ).size.height + verticalButtonPadding
                                ) > viewportHeight
                                Column(
                                    Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (separateName) Text(name, color = EditorWhite, style = nameStyle)
                                    OpenProject(
                                        name, Modifier.fillMaxWidth().heightIn(min = targetSize), separateName, nameStyle
                                    )
                                    DeleteProject(name, Modifier.align(Alignment.End).heightIn(min = targetSize))
                                }
                            }
                            CloseShelf(Modifier.align(Alignment.End))
                        }
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { if (interactive) onDismiss() },
                title = { Text("Saved GIF projects") },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                        ShelfEntries()
                        names.forEach { name ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OpenProject(name, Modifier.weight(1f))
                                DeleteProject(name)
                            }
                        }
                    }
                },
                confirmButton = { CloseShelf() }
            )
        }
    } else {
        AlertDialog(
            onDismissRequest = { if (interactive) deleteTarget = null },
            title = { Text("Delete GIF project?") },
            text = { Text("Delete “${pending.project.name}”? Your source media and current edits stay available.") },
            confirmButton = {
                TextButton(enabled = interactive, onClick = {
                    working = true
                    scope.launch {
                        try {
                            deleteFailed = !onDelete(pending)
                            deleteTarget = null
                        } finally {
                            working = false
                        }
                    }
                }) { Text("Delete", color = EditorMint) }
            },
            dismissButton = {
                TextButton(enabled = interactive, onClick = { deleteTarget = null }) {
                    Text("Cancel", color = EditorMuted)
                }
            }
        )
    }
}
