package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.RegularStickerChoice
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.RegularStickerUsage
import com.greenezone.gzphotoeditor.editor.choice
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RETIRED_STICKERS = "Retired"

private class StickerRepairRequest(val target: RegularCustomStickerStore.RepairTarget, val buttonScope: CoroutineScope) {
    var work: Job? = null
}

@Composable
internal fun RegularStickerBrowser(
    onDismiss: () -> Unit,
    onLibraryProblem: (String) -> Unit = {},
    onPlace: (RegularStickerChoice) -> Boolean
) {
    val context = LocalContext.current
    val custom = remember(context) { RegularCustomStickerStore(context) }
    val usage = remember(context) { RegularStickerUsage(context) }
    val place by rememberUpdatedState(onPlace)
    val report by rememberUpdatedState(onLibraryProblem)
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var activeCategory by remember { mutableStateOf<String?>(null) }
    var credits by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var repairRequest by remember(context) { mutableStateOf<StickerRepairRequest?>(null) }
    val choosingFile = pickPending || repairRequest != null
    var working by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var retiring by remember { mutableStateOf<RegularStickerChoice?>(null) }
    var savingFavorite by remember { mutableStateOf(false) }
    var organizationRevision by remember { mutableIntStateOf(0) }
    var organization by remember { mutableStateOf(RegularStickerUsage.Snapshot(emptySet(), emptyList())) }
    val result by produceState<Result<RegularStickerLibrary>?>(initialValue = null, key1 = context) {
        value = try {
            Result.success(withContext(Dispatchers.IO) {
                RegularStickerLibrary.load(context) { ensureActive() }
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val customs by produceState(RegularCustomStickerStore.Listing(emptyList(), emptyList()), context, revision) {
        value = try {
            withContext(Dispatchers.IO) { custom.listing() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "The custom sticker list could not be read."
            RegularCustomStickerStore.Listing(emptyList(), emptyList())
        }
    }
    androidx.compose.runtime.LaunchedEffect(usage) {
        val stored = withContext(Dispatchers.IO) { usage.load() }
        if (organizationRevision == 0) organization = stored
    }
    fun rememberPlacement(sticker: RegularStickerChoice) {
        try {
            organization = usage.notePlacement(sticker.ref)
            organizationRevision++
        }
        catch (_: Exception) { report("Sticker placed. Its recent entry could not be saved.") }
    }
    fun add(sticker: RegularStickerChoice) {
        if (!place(sticker)) message = "The photo changed while the sticker picker was open."
        else rememberPlacement(sticker)
    }
    fun restore(sticker: RegularStickerChoice, buttonScope: CoroutineScope) {
        if (!scope.isActive || !buttonScope.isActive || working || pickPending || repairRequest != null ||
            credits || retiring != null || activeCategory != RETIRED_STICKERS || !customMatches(sticker, query) ||
            customs.retired.none { it.ref == sticker.ref }) return
        working = true
        message = null
        scope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    custom.restore(sticker.ref) {
                        ensureActive()
                        buttonScope.ensureActive()
                    }
                }
                revision++
                if (buttonScope.isActive) {
                    message = if (restored) "Sticker restored to Custom." else "The retired sticker is unavailable."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "The retired sticker could not be verified and restored."
            } finally {
                working = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (pickPending) {
            pickPending = false
            if (uri != null) {
                working = true
                message = "Checking the sticker file…"
                scope.launch {
                    var staged: RegularCustomStickerStore.Prepared? = null
                    try {
                        withContext(Dispatchers.IO) {
                            val prepared = custom.prepare(uri) { ensureActive() }.also { staged = it }
                            custom.retain(prepared) { ensureActive() }
                        }
                        val prepared = requireNotNull(staged)
                        if (place(prepared.choice)) {
                            try { custom.show(prepared) }
                            catch (_: Exception) { report("Sticker placed. Its custom library entry could not be saved.") }
                            rememberPlacement(prepared.choice)
                            revision++
                        } else {
                            message = "The photo changed while the sticker was imported."
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        message = error.message ?: "The sticker file could not be imported."
                    } finally {
                        staged?.close()
                        working = false
                    }
                }
            }
        }
    }
    fun canRepair(target: RegularCustomStickerStore.RepairTarget, buttonScope: CoroutineScope): Boolean =
        scope.isActive && buttonScope.isActive && !pickPending && !credits && retiring == null &&
            activeCategory == RegularCustomStickerStore.CATEGORY && customMatches(target.choice, query) &&
            customs.active.any { it == target.choice }

    fun ownsRepair(request: StickerRepairRequest): Boolean =
        repairRequest === request && canRepair(request.target, request.buttonScope)

    fun chooseRepair(target: RegularCustomStickerStore.RepairTarget, buttonScope: CoroutineScope) {
        if (working || repairRequest != null || !canRepair(target, buttonScope)) return
        message = null
        repairRequest = StickerRepairRequest(target, buttonScope)
    }

    fun dismissBrowser() {
        repairRequest?.work?.cancel()
        repairRequest = null
        onDismiss()
    }

    repairRequest?.let { request ->
        key(request) {
            val repairPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) result@{ uri ->
                if (repairRequest !== request || working) return@result
                if (uri == null || !ownsRepair(request)) {
                    repairRequest = null
                    return@result
                }
                working = true
                message = "Checking the original sticker…"
                request.work = scope.launch {
                    var staged: RegularCustomStickerStore.Prepared? = null
                    try {
                        withContext(Dispatchers.IO) {
                            staged = custom.prepare(uri) {
                                ensureActive()
                                request.buttonScope.ensureActive()
                            }
                        }
                        if (!ownsRepair(request)) return@launch
                        val prepared = requireNotNull(staged)
                        val repaired = withContext(Dispatchers.IO) {
                            custom.repairExact(request.target, prepared) {
                                ensureActive()
                                request.buttonScope.ensureActive()
                            }
                        }
                        if (ownsRepair(request)) {
                            revision++
                            message = if (repaired) "Custom sticker original repaired."
                                else "This custom sticker changed. Open the browser again to check it."
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (ownsRepair(request)) message = error.message ?: "The original sticker could not be repaired."
                    } finally {
                        staged?.close()
                        if (repairRequest === request) repairRequest = null
                        working = false
                    }
                }
            }
            LaunchedEffect(request) {
                if (!ownsRepair(request)) {
                    if (repairRequest === request) repairRequest = null
                    return@LaunchedEffect
                }
                try {
                    repairPicker.launch(arrayOf("image/png", "image/webp"))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (repairRequest === request) {
                        repairRequest = null
                        message = "The sticker file picker is unavailable."
                    }
                }
            }
        }
    }

    val library = result?.getOrNull()
    Dialog(onDismissRequest = ::dismissBrowser) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 340.dp, max = 570.dp)
                .testTag("regular-sticker-browser"),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (credits) "Sticker credits" else "Stickers",
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = ::dismissBrowser, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
                }
                val selectedRetirement = retiring
                if (selectedRetirement != null) {
                    Text("Remove " + selectedRetirement.name + " from the browser? Existing projects keep their artwork.",
                        modifier = Modifier.weight(1f, fill = false))
                    TextButton(enabled = !working, onClick = {
                        working = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { custom.retire(selectedRetirement.ref) }
                                retiring = null
                                revision++
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                message = "The sticker could not be retired."
                                retiring = null
                            } finally { working = false }
                        }
                    }) { Text("Retire sticker") }
                    TextButton(onClick = { retiring = null }, enabled = !working) { Text("Back to stickers") }
                } else if (credits && library != null) {
                    val license by produceState<String?>(initialValue = null, key1 = library) {
                        value = try {
                            withContext(Dispatchers.IO) { library.attributionText() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            "The offline license could not be read."
                        }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Text("Microsoft Fluent Emoji · 3D artwork", style = MaterialTheme.typography.titleSmall)
                        Text(license ?: "Loading the bundled license…", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { credits = false }) { Text("Back to stickers") }
                } else if (library == null) {
                    Text(if (result == null) "Loading offline artwork…" else "The offline artwork could not be verified.")
                } else {
                    OutlinedTextField(
                        value = query, onValueChange = {
                            if (it.length <= 100) {
                                query = it
                                message = null
                            }
                        },
                        label = { Text("Search stickers") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("regular-sticker-query")
                    )
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("regular-sticker-categories"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DockChip("All", activeCategory == null) { activeCategory = null }
                        val categories = listOf("Favorites", "Recent", RegularCustomStickerStore.CATEGORY, RETIRED_STICKERS)
                        for (category in categories + library.categories) {
                            DockChip(category, activeCategory == category) { activeCategory = category }
                        }
                    }
                    val browsingRetired = activeCategory == RETIRED_STICKERS
                    val matches = remember(library, query, activeCategory, customs, organization) {
                        if (browsingRetired) {
                            customs.retired.filter { customMatches(it, query) }
                        } else {
                            val bundle = library.query(query, activeCategory?.takeIf { it in library.categories })
                                .map { it.choice() }
                            val all = bundle + customs.active.filter { customMatches(it, query) }
                            when (activeCategory) {
                                "Favorites" -> all.filter { it.ref in organization.favorites }
                                "Recent" -> {
                                    val indexed = all.associateBy { it.ref }
                                    organization.recent.mapNotNull(indexed::get)
                                }
                                RegularCustomStickerStore.CATEGORY -> all.filter { it.category == RegularCustomStickerStore.CATEGORY }
                                null -> all
                                else -> bundle
                            }
                        }
                    }
                    if (matches.isEmpty()) {
                        Text(if (browsingRetired) "No retired stickers match this search." else "No stickers match this search.")
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(80.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("regular-sticker-grid"),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(matches, key = { it.ref.pack + "/" + it.ref.artwork }) { item ->
                            RegularStickerCard(library, custom, item, item.ref in organization.favorites,
                                enabled = !working && !choosingFile,
                                onPick = { if (activeCategory != RETIRED_STICKERS) add(item) },
                                onFavorite = {
                                    if (!savingFavorite && activeCategory != RETIRED_STICKERS) {
                                        savingFavorite = true
                                        scope.launch {
                                            try {
                                                organization = withContext(Dispatchers.IO) { usage.toggleFavorite(item.ref) }
                                                organizationRevision++
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) { message = "The favorite could not be saved." }
                                            finally { savingFavorite = false }
                                        }
                                    }
                                },
                                onRetire = if (activeCategory == RegularCustomStickerStore.CATEGORY) {
                                    { retiring = item }
                                } else null,
                                onRestore = if (browsingRetired) {
                                    { buttonScope -> restore(item, buttonScope) }
                                } else null,
                                repairRevision = revision.takeIf {
                                    activeCategory == RegularCustomStickerStore.CATEGORY &&
                                        item.ref.pack == RegularCustomStickerStore.PACK_ID
                                },
                                onRepair = ::chooseRepair)
                        }
                    }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    TextButton(onClick = {
                        if (repairRequest == null) {
                            pickPending = true
                            picker.launch(arrayOf("image/png", "image/webp"))
                        }
                    }, enabled = !working && !choosingFile, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Import PNG or WebP…")
                    }
                    TextButton(onClick = { credits = true }, enabled = !working && repairRequest == null,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Sticker credits") }
                }
            }
        }
    }
}

private fun customMatches(choice: RegularStickerChoice, query: String): Boolean {
    fun search(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "")
    val label = search(choice.name)
    return search(query).split(' ').filter(String::isNotBlank).all { it in label }
}

private data class StickerCardArtwork(
    val thumbnail: Bitmap? = null,
    val repair: RegularCustomStickerStore.RepairTarget? = null
)

@Composable
private fun RegularStickerCard(
    library: RegularStickerLibrary, custom: RegularCustomStickerStore, item: RegularStickerChoice,
    favorite: Boolean, enabled: Boolean, onPick: () -> Unit, onFavorite: () -> Unit,
    onRetire: (() -> Unit)?, onRestore: ((CoroutineScope) -> Unit)?,
    repairRevision: Int?, onRepair: (RegularCustomStickerStore.RepairTarget, CoroutineScope) -> Unit
) {
    val artwork by produceState(StickerCardArtwork(), library, item.ref, repairRevision) {
        value = StickerCardArtwork()
        value = withContext(Dispatchers.IO) {
            try {
                val thumbnail = if (item.ref.pack == RegularCustomStickerStore.PACK_ID) {
                    custom.bitmap(item.ref, item.sha256, thumbnail = true, checkActive = { ensureActive() })
                } else library.bitmap(item.ref, thumbnail = true) { ensureActive() }
                StickerCardArtwork(thumbnail = thumbnail)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val repair = if (repairRevision == null) null else try {
                    custom.repairTarget(item) { ensureActive() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                StickerCardArtwork(repair = repair)
            }
        }
    }
    val thumbnail = artwork.thumbnail
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 78.dp)
                .clickable(enabled = enabled && thumbnail != null && onRestore == null, role = Role.Button, onClick = onPick)
                .testTag("regular-sticker-" + item.ref.artwork)
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                thumbnail?.let { Image(bitmap = it.asImageBitmap(), contentDescription = null) }
            }
            Text(item.name, style = MaterialTheme.typography.labelSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onRestore != null) {
            StickerCardFileAction("Restore", "Restore " + item.name, "regular-sticker-restore-" + item.ref.artwork,
                enabled, onRestore)
        } else {
            if (repairRevision != null) artwork.repair?.let { target ->
                StickerCardFileAction("Repair original", "Repair original for " + item.name,
                    "regular-sticker-repair-" + item.ref.artwork, enabled) { buttonScope ->
                    onRepair(target, buttonScope)
                }
            }
            TextButton(
                onClick = onFavorite, enabled = enabled && thumbnail != null,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("regular-sticker-favorite-" + item.ref.artwork)
                    .semantics { contentDescription = if (favorite) "Remove favorite " + item.name else "Favorite " + item.name }
            ) { Text(if (favorite) "★" else "☆") }
            if (onRetire != null) {
                TextButton(onClick = onRetire, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Retire")
                }
            }
        }
    }
}

@Composable
private fun StickerCardFileAction(
    label: String, description: String, tag: String, enabled: Boolean, onClick: (CoroutineScope) -> Unit
) {
    val buttonScope = rememberCoroutineScope()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    key(buttonScope) {
        TextButton(
            onClick = {
                val button = coordinates
                if (buttonScope.isActive && button != null && button.isAttached && !button.boundsInWindow().isEmpty) {
                    onClick(buttonScope)
                }
            }, enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp)
                .onGloballyPositioned { coordinates = it }
                .testTag(tag)
                .semantics { contentDescription = description }
        ) { Text(label) }
    }
}
