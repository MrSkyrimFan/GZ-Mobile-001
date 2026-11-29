package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun RegularStickerBrowser(
    onDismiss: () -> Unit,
    onPlace: (RegularStickerLibrary.Entry) -> Boolean
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var activeCategory by remember { mutableStateOf<String?>(null) }
    var credits by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val result by produceState<Result<RegularStickerLibrary>?>(initialValue = null, key1 = context) {
        value = try {
            Result.success(withContext(Dispatchers.IO) { RegularStickerLibrary.load(context) { ensureActive() } })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val library = result?.getOrNull()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 340.dp, max = 550.dp)
                .testTag("regular-sticker-browser"),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (credits) "Sticker credits" else "Stickers",
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
                }
                if (credits && library != null) {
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
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DockChip("All", activeCategory == null) { activeCategory = null }
                        for (category in library.categories) {
                            DockChip(category, activeCategory == category) { activeCategory = category }
                        }
                    }
                    val matches = remember(library, query, activeCategory) { library.query(query, activeCategory) }
                    if (matches.isEmpty()) Text("No stickers match this search.")
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(80.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("regular-sticker-grid"),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(matches, key = { it.ref.artwork }) { item ->
                            RegularStickerCard(library, item) {
                                if (!onPlace(item)) message = "The photo changed while the sticker picker was open."
                            }
                        }
                    }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    TextButton(onClick = { credits = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Sticker credits")
                    }
                }
            }
        }
    }
}

@Composable
private fun RegularStickerCard(library: RegularStickerLibrary, item: RegularStickerLibrary.Entry, onPick: () -> Unit) {
    val thumbnail by produceState<Bitmap?>(initialValue = null, key1 = library, key2 = item.ref) {
        value = try {
            withContext(Dispatchers.IO) { library.bitmap(item.ref, thumbnail = true) { ensureActive() } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 82.dp)
            .clickable(enabled = thumbnail != null, role = Role.Button, onClick = onPick)
            .testTag("regular-sticker-" + item.ref.artwork)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            thumbnail?.let { Image(bitmap = it.asImageBitmap(), contentDescription = null) }
        }
        Text(item.name, style = MaterialTheme.typography.labelSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
