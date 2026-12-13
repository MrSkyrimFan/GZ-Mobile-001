package com.greenezone.gzphotoeditor.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchNumberedNames
import com.greenezone.gzphotoeditor.editor.RegularBatchCatalogMetadataOptions
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.JobStatus
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.nativeDeliverySize
import com.greenezone.gzphotoeditor.editor.SocialPreset
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class BatchFormatChoice(
    val label: String, val formats: List<ImageExportFormat>, val nativePng16: Boolean = false,
    val nativeTiff16Profile: PrecisionTiff16.ColorSpace? = null, val nativeP3Png16: Boolean = false
) {
    PNG("PNG", listOf(ImageExportFormat.PNG)),
    JPEG("JPEG", listOf(ImageExportFormat.JPEG)),
    BOTH("PNG + JPEG", listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG)),
    PNG16("16-bit sRGB PNG", listOf(ImageExportFormat.PNG), nativePng16 = true),
    PNG16_P3("16-bit Display P3 PNG", listOf(ImageExportFormat.PNG), nativePng16 = true, nativeP3Png16 = true),
    TIFF16("16-bit sRGB TIFF", listOf(ImageExportFormat.TIFF), nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB),
    TIFF16_P3("16-bit Display P3 TIFF", listOf(ImageExportFormat.TIFF),
        nativeTiff16Profile = PrecisionTiff16.ColorSpace.DISPLAY_P3),
    PAIRED16("16-bit sRGB PNG + TIFF", listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF), nativePng16 = true,
        nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB),
    PAIRED16_P3("16-bit Display P3 PNG + TIFF", listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF),
        nativePng16 = true, nativeTiff16Profile = PrecisionTiff16.ColorSpace.DISPLAY_P3, nativeP3Png16 = true),
    PAIRED16_P3_PNG("16-bit Display P3 PNG + sRGB TIFF", listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF),
        nativePng16 = true, nativeTiff16Profile = PrecisionTiff16.ColorSpace.SRGB, nativeP3Png16 = true),
    PAIRED16_P3_TIFF("16-bit sRGB PNG + Display P3 TIFF", listOf(ImageExportFormat.PNG, ImageExportFormat.TIFF),
        nativePng16 = true, nativeTiff16Profile = PrecisionTiff16.ColorSpace.DISPLAY_P3),
    WEBP("WebP", listOf(ImageExportFormat.WEBP)),
    WEBP_LOSSLESS("Lossless WebP", listOf(ImageExportFormat.WEBP_LOSSLESS)),
    BMP("BMP", listOf(ImageExportFormat.BMP)),
    TIFF("8-bit TIFF", listOf(ImageExportFormat.TIFF)),
    JPEG_TIFF("JPEG + 8-bit TIFF", listOf(ImageExportFormat.JPEG, ImageExportFormat.TIFF)),
    PDF("PDF", listOf(ImageExportFormat.PDF))
}

private class BatchSizeDialog(val format: BatchFormatChoice)

private sealed interface BatchFolderRequest {
    class New(
        val items: List<RegularCatalogItemTarget>, val settings: List<ExportSettings>,
        val numberedNames: RegularBatchNumberedNames?, val embedCatalogCredit: Boolean, val displayP3Png: Boolean,
        val nativePng16: Boolean, val nativeTiff16Profile: PrecisionTiff16.ColorSpace?,
        val embedCatalogCopyright: Boolean,
        val nativeCreditFormats: Set<ImageExportFormat>?,
        val nativeCopyrightFormats: Set<ImageExportFormat>?,
        val embedCatalogTitleCaption: Boolean,
        val nativeTitleCaptionFormats: Set<ImageExportFormat>?,
        val ordinaryTiffCatalogOptions: RegularBatchCatalogMetadataOptions?,
        val ordinaryPngCatalogOptions: RegularBatchCatalogMetadataOptions?
    ) : BatchFolderRequest
    sealed interface ForOutput : BatchFolderRequest {
        val displayed: RegularBatchRunner.State
        val outputId: UUID
    }

    class Fresh(
        override val displayed: RegularBatchRunner.State, override val outputId: UUID, val attemptId: UUID
    ) : ForOutput

    class Redirect(
        override val displayed: RegularBatchRunner.State, override val outputId: UUID
    ) : ForOutput
}

private class BatchOutputNameRequest(
    val displayed: RegularBatchRunner.State, val output: RegularBatchExport.Output
) {
    val extension = output.plan.settings.format.extension
    var basename by mutableStateOf(output.plan.fileName.removeSuffix("." + extension))
}

private class BatchDestinationSkipRequest(
    val displayed: RegularBatchRunner.State, val output: RegularBatchExport.Output, val reservationId: UUID
)

internal val LocalRegularBatchRunnerFactory = staticCompositionLocalOf<(Context) -> RegularBatchRunner> {
    { context -> RegularBatchRunner(context) }
}

@Composable
internal fun RegularBatchCatalogPanel(
    catalog: RegularCatalog,
    selectedCollectionId: UUID?,
    selectedItemId: UUID?,
    catalogStore: RegularCatalogStore,
    filters: RegularCatalogFilters,
    sort: RegularCatalog.SortOrder,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val createRunner = LocalRegularBatchRunnerFactory.current
    val runner = remember(context, createRunner) { createRunner(context) }
    val scope = rememberCoroutineScope()
    val visible = remember(catalog, selectedCollectionId, filters, sort) {
        catalog.query(filters.query(selectedCollectionId), sort)
    }
    var selected by remember(catalog, selectedCollectionId, selectedItemId) {
        mutableStateOf(visible.firstOrNull { it.id == selectedItemId }?.let { setOf(it.id) } ?: emptySet())
    }
    var format by remember { mutableStateOf(BatchFormatChoice.PNG) }
    var qualityChoices by remember { mutableStateOf<Map<ImageExportFormat, Int>>(emptyMap()) }
    var qualityMenu by remember { mutableStateOf<Any?>(null) }
    var embedCatalogCredit by remember { mutableStateOf(false) }
    var embedCatalogCopyright by remember { mutableStateOf(false) }
    var embedCatalogTitleCaption by remember { mutableStateOf(false) }
    var ordinaryTiffOptions by remember { mutableStateOf(RegularBatchCatalogMetadataOptions()) }
    var ordinaryPngOptions by remember { mutableStateOf(RegularBatchCatalogMetadataOptions()) }
    var nativeCredit by remember { mutableStateOf<Pair<BatchFormatChoice, Set<ImageExportFormat>>?>(null) }
    var nativeCopyright by remember { mutableStateOf<Pair<BatchFormatChoice, Set<ImageExportFormat>>?>(null) }
    var nativeTitleCaption by remember { mutableStateOf<Pair<BatchFormatChoice, Set<ImageExportFormat>>?>(null) }
    var displayP3Png by remember { mutableStateOf(false) }
    var numberedNames by remember { mutableStateOf<RegularBatchNumberedNames?>(null) }
    var showNames by remember { mutableStateOf(false) }
    var deliverySizes by remember { mutableStateOf<Map<ImageExportFormat, RegularBatchDeliverySize>>(emptyMap()) }
    var sizeDialog by remember { mutableStateOf<BatchSizeDialog?>(null) }
    val displayedSelection = selected
    val selectedItems = visible.filter { it.id in displayedSelection }
    val selectedShown = selectedItems.size
    val selectedSources = selectedItems.mapNotNull { catalog.sourceAsset(it.sourceAssetId) }
    val managedCount = selectedSources.count { it.managedProfile != null }
    val rawCount = selectedSources.count { it.isRaw }
    val rawLabel = if (selectedSources.any { it.rawCamera != null }) "RAW" else "DNG"
    val compatibleManaged = managedCount == selectedShown &&
        selectedSources.map { it.precisionFormat }.distinct().size <= 1
    val nativePrecision = format.nativePng16 || format.nativeTiff16Profile != null
    val compatible = if (nativePrecision) compatibleManaged || rawCount == selectedShown
        else managedCount == 0 && rawCount == 0
    var loading by remember { mutableStateOf(true) }
    var current by remember { mutableStateOf<RegularBatchRunner.State?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }
    var canceling by remember { mutableStateOf(false) }
    var newPlan by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val mountedView = remember(catalog, selectedCollectionId, selectedItemId, catalogStore, filters, runner) {
        mutableStateOf(false)
    }
    var folder by remember(mountedView) { mutableStateOf<BatchFolderRequest?>(null) }
    var rename by remember(mountedView) { mutableStateOf<BatchOutputNameRequest?>(null) }
    var destinationSkip by remember(mountedView) { mutableStateOf<BatchDestinationSkipRequest?>(null) }
    DisposableEffect(mountedView) {
        mountedView.value = true
        onDispose { mountedView.value = false }
    }

    fun isBusy() = loading || running || canceling || folder != null || rename != null || destinationSkip != null
    val busy = isBusy()

    fun closePanel() {
        if (!mountedView.value || isBusy()) return
        mountedView.value = false
        onClose()
    }

    fun report(state: RegularBatchRunner.State) {
        current = state
        status = state.warning
    }

    suspend fun reportProgress(state: RegularBatchRunner.State) = withContext(Dispatchers.Main.immediate) {
        report(state)
    }

    fun launchWork(block: suspend () -> RegularBatchRunner.State) {
        if (!mountedView.value || isBusy()) return
        running = true
        status = null
        work = scope.launch {
            try {
                report(block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                try {
                    current = runner.active() ?: current
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Keep the last exact snapshot when the journal is temporarily unavailable.
                }
                status = error.message ?: "The batch operation could not finish."
            } finally {
                running = false
                work = null
            }
        }
    }

    fun cancelBatch(jobId: UUID) {
        if (!mountedView.value || canceling || folder != null) return
        canceling = true
        scope.launch {
            try {
                report(runner.cancel(jobId))
                work?.cancel()
                work?.join()
                runner.active()?.let(::report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: "The batch cancel could not be recorded."
            } finally {
                canceling = false
            }
        }
    }

    folder?.let { request ->
        key(request) {
            val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) result@{ uri ->
                if (!mountedView.value || folder !== request) return@result
                folder = null
                if (uri == null) return@result
                if (request is BatchFolderRequest.ForOutput && (current !== request.displayed || newPlan)) {
                    status = "This output changed. Choose its retry folder again."
                    return@result
                }
                launchWork {
                    when (request) {
                        is BatchFolderRequest.New -> {
                            val started = runner.startWithSettings(
                                catalogStore, request.items, uri, request.settings, request.numberedNames,
                                embedCatalogCredit = request.embedCatalogCredit, displayP3Png = request.displayP3Png,
                                nativePng16 = request.nativePng16, nativeTiff16Profile = request.nativeTiff16Profile,
                                embedCatalogCopyright = request.embedCatalogCopyright,
                                nativeCreditFormats = request.nativeCreditFormats,
                                nativeCopyrightFormats = request.nativeCopyrightFormats,
                                embedCatalogTitleCaption = request.embedCatalogTitleCaption,
                                nativeTitleCaptionFormats = request.nativeTitleCaptionFormats,
                                ordinaryTiffCatalogOptions = request.ordinaryTiffCatalogOptions,
                                ordinaryPngCatalogOptions = request.ordinaryPngCatalogOptions
                            )
                            report(started)
                            embedCatalogCredit = false
                            embedCatalogCopyright = false
                            nativeCredit = null
                            nativeCopyright = null
                            nativeTitleCaption = null
                            embedCatalogTitleCaption = false
                            ordinaryTiffOptions = RegularBatchCatalogMetadataOptions()
                            ordinaryPngOptions = RegularBatchCatalogMetadataOptions()
                            displayP3Png = false
                            newPlan = false
                            runner.run(started.job.jobId, ::reportProgress)
                        }
                        is BatchFolderRequest.Fresh -> runner.retryUncertain(
                            request.displayed.job.jobId, request.outputId, request.attemptId, uri,
                            expectedRevision = request.displayed.job.revision,
                            expectedStatus = request.displayed.job.status
                        )
                        is BatchFolderRequest.Redirect -> runner.redirectStaged(
                            request.displayed.job.jobId, request.displayed.job.revision, request.outputId, uri
                        )
                    }
                }
            }
            LaunchedEffect(request) {
                if (!mountedView.value || folder !== request) return@LaunchedEffect
                val unavailable = try {
                    chooseFolder.launch(null)
                    false
                } catch (_: ActivityNotFoundException) {
                    true
                } catch (_: IllegalStateException) {
                    true
                }
                if (unavailable && folder === request) {
                    folder = null
                    status = "The folder picker is unavailable."
                }
            }
        }
    }

    LaunchedEffect(runner) {
        try {
            runner.active()?.let(::report)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status = error.message ?: "The existing batch could not be read."
        } finally {
            loading = false
        }
    }

    BackHandler(onBack = ::closePanel)
    rename?.let { request ->
        fun ownsName() = mountedView.value && rename === request && current === request.displayed &&
            !loading && !running && !canceling && !newPlan && folder == null
        fun dismissName() { if (rename === request) rename = null }
        val canonical = RegularBatchNumberedNames.fromInput(request.basename)?.prefix
        AlertDialog(
            onDismissRequest = ::dismissName,
            title = { Text("Rename this output") },
            text = {
                OutlinedTextField(request.basename, onValueChange = { name ->
                    if (ownsName() && name.length <= RegularBatchNumberedNames.MAX_PREFIX_BYTES + 16) {
                        request.basename = name
                    }
                }, label = { Text("Filename") }, suffix = { Text("." + request.extension) },
                    enabled = ownsName(), singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("regular-batch-output-basename"))
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ownsName() && canonical != null &&
                        RegularBatchNumberedNames.fromInput(request.basename)?.prefix == canonical) {
                        dismissName()
                        launchWork {
                            runner.renameStaged(request.displayed.job.jobId, request.displayed.job.revision,
                                request.output.plan.id, canonical)
                        }
                    }
                }, enabled = ownsName() && canonical != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-batch-apply-output-name")) {
                    Text("Save renamed output")
                }
            },
            dismissButton = {
                TextButton(onClick = ::dismissName, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Cancel")
                }
            }
        )
    }
    destinationSkip?.let { request ->
        fun ownsConfirmation() = mountedView.value && destinationSkip === request && current === request.displayed &&
            !loading && !running && !canceling && !newPlan && folder == null && rename == null
        fun dismissConfirmation() { if (destinationSkip === request) destinationSkip = null }
        AlertDialog(
            onDismissRequest = ::dismissConfirmation,
            title = { Text("Skip unconfirmed output?") },
            text = {
                Text("“${request.output.plan.fileName}” may already exist. " +
                    "Skipping keeps any existing files and your prepared copy.")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ownsConfirmation()) {
                        dismissConfirmation()
                        launchWork {
                            runner.skipUnconfirmedDestination(request.displayed.job.jobId,
                                request.displayed.job.revision, request.output.plan.id, request.reservationId)
                        }
                    }
                }, enabled = ownsConfirmation(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-batch-confirm-unconfirmed-skip")) {
                    Text("Skip output")
                }
            },
            dismissButton = {
                TextButton(onClick = ::dismissConfirmation, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Cancel")
                }
            }
        )
    }
    if (showNames) {
        RegularBatchNumberedNamesDialog(numberedNames, selectedShown, format.formats,
            onClose = { showNames = false }, onChoose = {
                if (!busy && showNames) {
                    numberedNames = it
                    showNames = false
                }
            })
    }

    sizeDialog?.let { opened ->
        key(opened) {
            RegularBatchDeliverySizesDialog(
                opened.format.formats, deliverySizes,
                nativePrecision = opened.format.nativePng16 || opened.format.nativeTiff16Profile != null,
                customPixelLimit = runner.customDeliveryPixelLimit,
                onClose = { if (sizeDialog === opened) sizeDialog = null }
            ) {
                if (mountedView.value && !isBusy() && sizeDialog === opened && format == opened.format) {
                    deliverySizes = it
                    sizeDialog = null
                }
            }
        }
    }

    Surface(modifier.fillMaxSize().testTag("regular-batch-panel")) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Batch export", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::closePanel, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Back to catalog")
                }
            }
            val displayed = current
            if (loading) {
                Text("Reading the batch journal…")
            } else if (displayed == null || newPlan) {
                val displayedFormat = format
                val displayedQualities = qualityChoices
                val qualityFormat = displayedFormat.formats.firstOrNull { output ->
                    output == ImageExportFormat.JPEG || output == ImageExportFormat.WEBP ||
                        (output == ImageExportFormat.WEBP_LOSSLESS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                }
                val displayedSizes = deliverySizes
                val displayedNames = numberedNames
                fun creditFormats() = nativeCredit?.takeIf { it.first == format }?.second.orEmpty()
                fun copyrightFormats() = nativeCopyright?.takeIf { it.first == format }?.second.orEmpty()
                fun titleCaptionFormats() = nativeTitleCaption?.takeIf { it.first == format }?.second.orEmpty()
                val displayedNativeTitleCaptionFormats = titleCaptionFormats()
                val displayedCreditFormats = creditFormats()
                val displayedCopyrightFormats = copyrightFormats()
                val displayedCredit = embedCatalogCredit
                val displayedCopyright = embedCatalogCopyright
                val displayedTitleCaption = embedCatalogTitleCaption
                val jpegOutput = ImageExportFormat.JPEG in displayedFormat.formats
                val ordinaryTiffOutput = !nativePrecision && ImageExportFormat.TIFF in displayedFormat.formats
                val pairedOrdinaryJpegTiff = jpegOutput && ordinaryTiffOutput
                val displayedTiffOptions = ordinaryTiffOptions
                val ordinaryPngOutput = !nativePrecision && ImageExportFormat.PNG in displayedFormat.formats
                val displayedPngOptions = ordinaryPngOptions
                val canEmbedRights = nativePrecision || jpegOutput
                val pairedNative = nativePrecision && displayedFormat.formats.size == 2
                val displayedP3 = displayP3Png

                fun canChangeRights() = mountedView.value && !isBusy() && current === displayed &&
                    (displayed == null || newPlan) && format == displayedFormat && !showNames && sizeDialog == null

                fun toggleRights(formats: Set<ImageExportFormat>, output: ImageExportFormat) =
                    displayedFormat to if (output in formats) formats - output else formats + output

                fun canChooseQuality() =
                    mountedView.value && !isBusy() && !showNames && sizeDialog == null &&
                        current === displayed && (displayed == null || newPlan) &&
                        format == displayedFormat && qualityChoices == displayedQualities

                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in BatchFormatChoice.entries) {
                        if (choice == BatchFormatChoice.PNG16 && managedCount + rawCount == 0 && !format.nativePng16) continue
                        if ((choice == BatchFormatChoice.PNG16_P3 || choice.nativeTiff16Profile != null) &&
                            managedCount + rawCount == 0 && format != choice) continue
                        FilterChip(
                            selected = format == choice,
                            onClick = {
                                if (format != choice) qualityMenu = null
                                format = choice
                            },
                            label = { Text(choice.label) },
                            enabled = !busy
                        )
                    }
                    if (canEmbedRights && !pairedNative) {
                        val single = displayedFormat.formats.singleOrNull().takeIf { nativePrecision }
                        FilterChip(
                            selected = if (single != null) single in displayedCreditFormats else displayedCredit,
                            onClick = {
                                if (canChangeRights()) {
                                    if (single != null) nativeCredit = toggleRights(creditFormats(), single)
                                    else embedCatalogCredit = !embedCatalogCredit
                                }
                            },
                            label = { Text(if (pairedOrdinaryJpegTiff) "Embed JPEG catalog credit" else "Embed catalog credit") },
                            modifier = Modifier.testTag(if (nativePrecision) "regular-batch-embed-native-credit"
                                else "regular-batch-embed-jpeg-credit"),
                            enabled = !busy
                        )
                        FilterChip(
                            selected = if (single != null) single in displayedCopyrightFormats else displayedCopyright,
                            onClick = {
                                if (canChangeRights()) {
                                    if (single != null) nativeCopyright = toggleRights(copyrightFormats(), single)
                                    else embedCatalogCopyright = !embedCatalogCopyright
                                }
                            },
                            label = { Text(if (pairedOrdinaryJpegTiff) "Embed JPEG catalog copyright" else "Embed catalog copyright") },
                            modifier = Modifier.testTag(if (nativePrecision) "regular-batch-embed-native-copyright"
                                else "regular-batch-embed-jpeg-copyright"),
                            enabled = !busy
                        )
                    }
                    if (nativePrecision && !pairedNative) {
                        val output = displayedFormat.formats.single()
                        FilterChip(
                            selected = output in displayedNativeTitleCaptionFormats,
                            onClick = {
                                if (canChangeRights()) {
                                    nativeTitleCaption = toggleRights(titleCaptionFormats(), output)
                                }
                            },
                            label = { Text("Embed Catalog title and caption") },
                            modifier = Modifier.testTag("regular-batch-embed-native-title-${output.name}"),
                            enabled = !busy
                        )
                    }
                    if (jpegOutput && !nativePrecision) {
                        FilterChip(
                            selected = displayedTitleCaption,
                            onClick = {
                                if (canChangeRights() && embedCatalogTitleCaption == displayedTitleCaption) {
                                    embedCatalogTitleCaption = !displayedTitleCaption
                                }
                            },
                            label = { Text(if (pairedOrdinaryJpegTiff) "Embed JPEG title and caption" else "Embed Catalog title and caption") },
                            modifier = Modifier.testTag("regular-batch-embed-jpeg-title"),
                            enabled = !busy
                        )
                    }
                    if (ordinaryTiffOutput || ordinaryPngOutput) {
                        val outputTag = if (ordinaryPngOutput) "png" else "tiff"
                        val labelFormat = when {
                            ordinaryPngOutput -> " PNG"
                            pairedOrdinaryJpegTiff -> " TIFF"
                            else -> ""
                        }
                        val displayedOptions = if (ordinaryPngOutput) displayedPngOptions else displayedTiffOptions
                        fun updateOptions(options: RegularBatchCatalogMetadataOptions) {
                            val currentOptions = if (ordinaryPngOutput) ordinaryPngOptions else ordinaryTiffOptions
                            if (canChangeRights() && currentOptions == displayedOptions) {
                                if (ordinaryPngOutput) ordinaryPngOptions = options else ordinaryTiffOptions = options
                            }
                        }
                        FilterChip(
                            selected = displayedOptions.includeCredit,
                            onClick = { updateOptions(displayedOptions.copy(includeCredit = !displayedOptions.includeCredit)) },
                            label = { Text("Embed$labelFormat catalog credit") },
                            modifier = Modifier.testTag("regular-batch-$outputTag-credit"),
                            enabled = !busy
                        )
                        FilterChip(
                            selected = displayedOptions.includeCopyright,
                            onClick = { updateOptions(displayedOptions.copy(includeCopyright = !displayedOptions.includeCopyright)) },
                            label = { Text("Embed$labelFormat catalog copyright") },
                            modifier = Modifier.testTag("regular-batch-$outputTag-copyright"),
                            enabled = !busy
                        )
                        FilterChip(
                            selected = displayedOptions.includeTitleCaption,
                            onClick = { updateOptions(displayedOptions.copy(includeTitleCaption = !displayedOptions.includeTitleCaption)) },
                            label = {
                                Text(if (labelFormat.isEmpty()) "Embed Catalog title and caption"
                                    else "Embed$labelFormat title and caption")
                            },
                            modifier = Modifier.testTag("regular-batch-$outputTag-title"),
                            enabled = !busy
                        )
                    }
                    if (!nativePrecision && ImageExportFormat.PNG in format.formats) {
                        FilterChip(
                            selected = displayP3Png,
                            onClick = { displayP3Png = !displayP3Png },
                            label = { Text("Display P3 PNG · 8-bit") },
                            modifier = Modifier.testTag("regular-batch-display-p3-png"),
                            enabled = !busy
                        )
                    }
                    if (qualityFormat != null) {
                        val tag = "regular-batch-" + when (qualityFormat) {
                            ImageExportFormat.JPEG -> "jpeg-quality"
                            ImageExportFormat.WEBP -> "webp-quality"
                            else -> "webp-lossless-effort"
                        }
                        val lossless = qualityFormat == ImageExportFormat.WEBP_LOSSLESS
                        val label = batchDeliveryFormatName(qualityFormat) + if (lossless) " effort" else " quality"
                        val selectedQuality = displayedQualities[qualityFormat] ?: ExportSettings().quality
                        Box {
                            TextButton(
                                onClick = {
                                    if (qualityMenu == null && canChooseQuality()) qualityMenu = Any()
                                },
                                enabled = !busy,
                                modifier = Modifier.testTag(tag)
                            ) { Text("$label · $selectedQuality") }
                            qualityMenu?.let { menu ->
                                key(menu) {
                                    DropdownMenu(
                                        expanded = true,
                                        onDismissRequest = {
                                            if (qualityMenu === menu) qualityMenu = null
                                        }
                                    ) {
                                        val options = if (lossless) listOf(25, 50, 75, 90, 100) else listOf(80, 90, 95, 100)
                                        for (quality in options) {
                                            DropdownMenuItem(
                                                text = { Text("$quality") },
                                                onClick = {
                                                    if (qualityMenu === menu) {
                                                        qualityMenu = null
                                                        if (canChooseQuality()) {
                                                            qualityChoices = displayedQualities + (qualityFormat to quality)
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.testTag("$tag-$quality")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (pairedNative) {
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (output in displayedFormat.formats) {
                            val label = batchDeliveryFormatName(output)
                            FilterChip(
                                selected = output in displayedCreditFormats,
                                onClick = {
                                    if (canChangeRights()) nativeCredit = toggleRights(creditFormats(), output)
                                },
                                label = { Text("$label catalog credit") },
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .testTag("regular-batch-embed-native-credit-${output.name}"),
                                enabled = !busy
                            )
                            FilterChip(
                                selected = output in displayedCopyrightFormats,
                                onClick = {
                                    if (canChangeRights()) nativeCopyright = toggleRights(copyrightFormats(), output)
                                },
                                label = { Text("$label catalog copyright") },
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .testTag("regular-batch-embed-native-copyright-${output.name}"),
                                enabled = !busy
                            )
                            FilterChip(
                                selected = output in displayedNativeTitleCaptionFormats,
                                onClick = {
                                    if (canChangeRights()) {
                                        nativeTitleCaption = toggleRights(titleCaptionFormats(), output)
                                    }
                                },
                                label = { Text("$label title and caption") },
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .testTag("regular-batch-embed-native-title-${output.name}"),
                                enabled = !busy
                            )
                        }
                    }
                }
                val fileCount = if (format.formats.size > 1) " · ${selectedShown * format.formats.size} files" else ""
                val outputSettings = displayedFormat.formats.map { outputFormat ->
                    val size = displayedSizes[outputFormat]?.withCompatibleBackground(outputFormat, nativePrecision)
                    val defaults = ExportSettings(
                        format = outputFormat,
                        preset = size?.preset ?: SocialPreset.ORIGINAL,
                        placement = size?.placement ?: ExportPlacement.FIT,
                        background = size?.background ?: ExportBackground.BLACK,
                        customSize = size?.customSize
                    )
                    defaults.copy(quality = displayedQualities[outputFormat] ?: defaults.quality)
                }
                val validDimensions = outputSettings.all { settings ->
                    val explicit = settings.customSize
                    explicit == null || (explicit.pixels <= runner.customDeliveryPixelLimit &&
                        (!nativePrecision || settings.nativeDeliverySize() != null))
                }
                val sizes = if (outputSettings.all { it.preset == SocialPreset.ORIGINAL && it.customSize == null }) {
                    if (outputSettings.singleOrNull()?.format == ImageExportFormat.PDF) "Original page" else "Original size"
                } else outputSettings.joinToString(" · ") { settings ->
                    val name = batchDeliveryFormatName(settings.format)
                    val explicit = settings.customSize
                    if (explicit == null && settings.preset == SocialPreset.ORIGINAL) "$name Original"
                    else {
                        val width = explicit?.width ?: settings.preset.width
                        val height = explicit?.height ?: settings.preset.height
                        val placement = if (settings.placement == ExportPlacement.FILL) " · Fill" else ""
                        "$name $width × $height$placement"
                    }
                }
                Text("$sizes · ${selectedShown} selected$fileCount", style = MaterialTheme.typography.bodyMedium)
                if (visible.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { selected = visible.mapTo(linkedSetOf()) { it.id } },
                            enabled = !busy && visible.size <= RegularBatchExport.MAX_ITEMS
                        ) { Text("Select all shown") }
                        TextButton(onClick = { selected = emptySet() }, enabled = !busy && selected.isNotEmpty()) {
                            Text("Clear")
                        }
                    }
                }
                if (visible.size > RegularBatchExport.MAX_ITEMS) {
                    Text("Select up to " + RegularBatchExport.MAX_ITEMS + " photos for one batch.")
                }
                if (visible.isEmpty()) Text("There are no photos in this catalog view.")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (!busy && qualityMenu == null) showNames = true }, enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).weight(1f).testTag("regular-batch-naming")) {
                        val label = if (numberedNames == null) "Naming · Catalog names" else "Naming · Numbered prefix"
                        Text(label)
                    }
                    TextButton(
                        onClick = {
                            if (mountedView.value && !isBusy() && !showNames && sizeDialog == null &&
                                qualityMenu == null && current === displayed && (displayed == null || newPlan) &&
                                format == displayedFormat) {
                                sizeDialog = BatchSizeDialog(displayedFormat)
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-batch-output-sizes")
                    ) {
                        Text("Output sizes…")
                    }
                }
                if (!compatible) {
                    Text(when {
                        rawCount > 0 && rawCount != selectedShown -> "Select $rawLabel photos separately for Batch export."
                        rawCount > 0 -> "Choose 16-bit PNG or TIFF for $rawLabel photos."
                        managedCount in 1 until selectedShown ->
                            "Select ordinary and 16-bit Catalog photos separately for Batch export."
                        nativePrecision -> "Select compatible 16-bit Catalog photos or only RAW originals."
                        else -> "Choose a 16-bit output profile for native Catalog photos."
                    })
                }
                if (!validDimensions) Text("Adjust the custom output dimensions for this format in Output sizes.")
                // Recreate the chooser action when its output settings or consent change.
                key(outputSettings, displayedCredit, displayedCopyright, displayedCreditFormats, displayedCopyrightFormats,
                    displayedTitleCaption, displayedNativeTitleCaptionFormats, displayedTiffOptions, displayedPngOptions) {
                    Button(
                        enabled = !busy && selectedShown > 0 && compatible && validDimensions,
                        onClick = chooseOutputFolder@{
                            if (!mountedView.value || isBusy() || showNames || sizeDialog != null ||
                                qualityMenu != null || current !== displayed || (displayed != null && !newPlan) ||
                                selected != displayedSelection || format != displayedFormat ||
                                qualityChoices != displayedQualities || deliverySizes != displayedSizes ||
                                numberedNames != displayedNames ||
                                embedCatalogCredit != displayedCredit || embedCatalogCopyright != displayedCopyright ||
                                creditFormats() != displayedCreditFormats || copyrightFormats() != displayedCopyrightFormats ||
                                embedCatalogTitleCaption != displayedTitleCaption ||
                                titleCaptionFormats() != displayedNativeTitleCaptionFormats ||
                                ordinaryTiffOptions != displayedTiffOptions || ordinaryPngOptions != displayedPngOptions ||
                                displayP3Png != displayedP3 ||
                                selectedItems.isEmpty() || !compatible || !validDimensions) return@chooseOutputFolder
                            val targets = selectedItems.map {
                                RegularCatalogItemTarget(it.id, it.version, it.sourceAssetId, it.head.id)
                            }
                            folder = BatchFolderRequest.New(
                                targets, outputSettings, displayedNames,
                                displayedCredit && !nativePrecision && canEmbedRights,
                                displayedFormat.nativeP3Png16 ||
                                    (displayedP3 && !nativePrecision && ImageExportFormat.PNG in displayedFormat.formats),
                                displayedFormat.nativePng16, displayedFormat.nativeTiff16Profile,
                                embedCatalogCopyright = displayedCopyright && !nativePrecision && canEmbedRights,
                                nativeCreditFormats = displayedCreditFormats.takeIf { nativePrecision },
                                nativeCopyrightFormats = displayedCopyrightFormats.takeIf { nativePrecision },
                                embedCatalogTitleCaption = jpegOutput && !nativePrecision && displayedTitleCaption,
                                nativeTitleCaptionFormats = displayedNativeTitleCaptionFormats.takeIf { nativePrecision },
                                ordinaryTiffCatalogOptions = displayedTiffOptions.takeIf { ordinaryTiffOutput },
                                ordinaryPngCatalogOptions = displayedPngOptions.takeIf { ordinaryPngOutput }
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("Choose output folder…") }
                }
                status?.let { BatchStatus(it) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("regular-batch-items")) {
                    items(visible, key = { it.id }) { item ->
                        val checked = item.id in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                checked, enabled = !busy && (checked || selected.size < RegularBatchExport.MAX_ITEMS),
                                role = Role.Checkbox
                            ) { include ->
                                selected = if (include) selected + item.id else selected - item.id
                            }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked, onCheckedChange = null, enabled = !busy)
                            Text(item.metadata.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            } else {
                val job = displayed.job
                val outputs = remember(job) { job.items.flatMap { it.outputs } }
                val verified = outputs.count { it.phase == Phase.VERIFIED }
                val skipped = outputs.count { it.phase == Phase.SKIPPED }
                val complete = RegularBatchRunner.complete(job)
                val canResume = job.status != JobStatus.ACTIVE || outputs.any {
                    it.phase == Phase.COPYING || ((it.phase == Phase.PLANNED || it.phase == Phase.STAGED) &&
                        it.plan.id !in displayed.unresolvedCreations)
                }
                val progress = "$verified of ${outputs.size} verified"
                BatchStatus(if (skipped == 0) progress else "$progress · $skipped skipped")
                status?.let { BatchStatus(it) }
                if (job.awaitingStorage && !running && !canceling) {
                    Column(Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            launchWork {
                                report(runner.retryStorage(job.jobId))
                                runner.run(job.jobId, ::reportProgress)
                            }
                        }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Retry storage and resume")
                        }
                        TextButton(onClick = { cancelBatch(job.jobId) }, enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel batch") }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        when {
                            running || canceling -> TextButton(onClick = { cancelBatch(job.jobId) },
                                enabled = !canceling) { Text(if (canceling) "Canceling…" else "Cancel batch") }
                            complete -> TextButton(onClick = { newPlan = true }) { Text("New batch") }
                            canResume -> TextButton(onClick = {
                                launchWork {
                                    if (job.status == JobStatus.CANCELED) report(runner.resumeCanceled(job.jobId))
                                    runner.run(job.jobId, ::reportProgress)
                                }
                            }, enabled = !busy) { Text("Resume batch") }
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("regular-batch-outputs")) {
                    items(outputs, key = { it.plan.id }) { output ->
                        val creationUnresolved = output.plan.id in displayed.unresolvedCreations
                        Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                            Text(output.plan.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val ordinaryMetadata = output.plan.ordinaryCatalogMetadata
                            (ordinaryMetadata?.rights?.creditLine ?: output.plan.nativeRights?.creditLine
                                ?: output.plan.jpegCreditLine)?.let {
                                Text("Credit · $it", style = MaterialTheme.typography.bodySmall)
                            }
                            (ordinaryMetadata?.rights?.copyrightNotice ?: output.plan.nativeRights?.copyrightNotice
                                ?: output.plan.jpegCopyrightNotice)?.let {
                                Text("Copyright · $it", style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            (ordinaryMetadata?.titleCaption ?: output.plan.titleCaption)?.let {
                                val label = if (output.plan.nativePrecision || ordinaryMetadata != null) "Title" else "JPEG title"
                                Text("$label · ${it.title}", style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            val profileLabel = when {
                                output.plan.nativeTiff16Profile == PrecisionTiff16.ColorSpace.DISPLAY_P3 -> BatchFormatChoice.TIFF16_P3.label
                                output.plan.nativeTiff16Profile == PrecisionTiff16.ColorSpace.SRGB -> BatchFormatChoice.TIFF16.label
                                output.plan.nativePng16 && output.plan.displayP3Png -> BatchFormatChoice.PNG16_P3.label
                                output.plan.nativePng16 -> BatchFormatChoice.PNG16.label
                                output.plan.displayP3Png -> "Display P3 PNG · 8-bit"
                                else -> null
                            }
                            if (profileLabel != null) Text(profileLabel, style = MaterialTheme.typography.bodySmall)
                            val settings = output.plan.settings
                            if (settings.format == ImageExportFormat.JPEG) {
                                Text("JPEG quality · ${settings.quality}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (settings.customSize != null || settings.preset != SocialPreset.ORIGINAL) {
                                settings.customSize?.let { Text("Output: ${it.width} × ${it.height}",
                                    style = MaterialTheme.typography.bodySmall) }
                                Text(settings.placement.label, style = MaterialTheme.typography.bodySmall)
                                if (settings.background != ExportBackground.BLACK) {
                                    Text("Background · ${settings.background.label}",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Text(batchOutputStatus(output, creationUnresolved),
                                style = MaterialTheme.typography.bodySmall)
                            if (!creationUnresolved && output.canSkipFailedPreparation) {
                                Text("No file was created for this output.", style = MaterialTheme.typography.bodySmall)
                            }
                            if (output.phase == Phase.VERIFIED) output.stage?.pixelSize?.let { size ->
                                Text("Saved ${size.width} × ${size.height}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("regular-batch-verified-size-${output.plan.id}"))
                            }
                            if (!busy && !job.awaitingStorage && job.status == JobStatus.ACTIVE) {
                                when (output.phase) {
                                    Phase.PLANNED, Phase.STAGED -> if (!creationUnresolved) {
                                        TextButton(onClick = {
                                            launchWork { runner.runOutput(job.jobId, output.plan.id, ::reportProgress) }
                                        }, modifier = Modifier.testTag("regular-batch-resume-output-${output.plan.id}")
                                            .semantics { contentDescription = "Resume ${output.plan.fileName}" }) {
                                            Text("Resume this output")
                                        }
                                        if (output.canRedirectStage) key(job.jobId, output.plan.id, output.stage?.id) {
                                            var mountedRedirect by remember { mutableStateOf(true) }
                                            DisposableEffect(Unit) { onDispose { mountedRedirect = false } }
                                            TextButton(onClick = redirect@{
                                                if (!mountedRedirect || !mountedView.value || isBusy() || newPlan ||
                                                    current !== displayed) return@redirect
                                                folder = BatchFolderRequest.Redirect(displayed, output.plan.id)
                                            }, modifier = Modifier.testTag("regular-batch-redirect-output-${output.plan.id}")) {
                                                Text("Choose another folder for this output")
                                            }
                                            TextButton(onClick = renameOutput@{
                                                if (!mountedRedirect || !mountedView.value || isBusy() || newPlan ||
                                                    current !== displayed) return@renameOutput
                                                rename = BatchOutputNameRequest(displayed, output)
                                            }, modifier = Modifier.heightIn(min = 48.dp)
                                                .testTag("regular-batch-rename-output-${output.plan.id}")) {
                                                Text("Rename this output")
                                            }
                                        }
                                    }
                                    Phase.FAILED -> TextButton(onClick = {
                                        launchWork {
                                            report(runner.retryPreparation(job.jobId, output.plan.id))
                                            runner.runOutput(job.jobId, output.plan.id, ::reportProgress)
                                        }
                                    }) { Text("Retry preparation") }
                                    else -> Unit
                                }
                            }
                            if (!busy && !creationUnresolved && job.status == JobStatus.ACTIVE &&
                                output.canSkipFailedPreparation) {
                                key(job.jobId, job.revision, output.plan.id) {
                                    var mountedSkip by remember { mutableStateOf(true) }
                                    DisposableEffect(Unit) { onDispose { mountedSkip = false } }
                                    TextButton(onClick = skip@{
                                        if (!mountedSkip || !mountedView.value || isBusy() || newPlan ||
                                            current !== displayed) return@skip
                                        launchWork { runner.skipFailedPreparation(job.jobId, job.revision, output.plan.id) }
                                    }, modifier = Modifier.heightIn(min = 48.dp)
                                        .testTag("regular-batch-skip-output-${output.plan.id}")) {
                                        Text("Skip this output")
                                    }
                                }
                            }
                            val reservationId = displayed.skippableReservations[output.plan.id]
                            if (!busy && reservationId != null) {
                                key(job.jobId, job.revision, output.plan.id, reservationId) {
                                    var mountedSkip by remember { mutableStateOf(true) }
                                    DisposableEffect(Unit) { onDispose { mountedSkip = false } }
                                    TextButton(onClick = skip@{
                                        if (!mountedSkip || !mountedView.value || isBusy() || newPlan ||
                                            current !== displayed) return@skip
                                        destinationSkip = BatchDestinationSkipRequest(displayed, output, reservationId)
                                    }, modifier = Modifier.heightIn(min = 48.dp)
                                        .testTag("regular-batch-skip-unconfirmed-output-${output.plan.id}")) {
                                        Text("Skip unconfirmed output…")
                                    }
                                }
                            }
                            val attempt = output.currentAttempt
                            if (!busy && output.phase == Phase.UNCERTAIN && attempt != null) {
                                key(job.jobId, job.revision, output.plan.id, attempt.id) {
                                    var mountedVerify by remember { mutableStateOf(true) }
                                    DisposableEffect(Unit) { onDispose { mountedVerify = false } }
                                    TextButton(onClick = verify@{
                                        if (!mountedVerify || !mountedView.value || isBusy() || newPlan ||
                                            current !== displayed) return@verify
                                        launchWork { runner.reconcile(job.jobId, job.revision, output.plan.id, attempt.id) }
                                    }, modifier = Modifier.heightIn(min = 48.dp)
                                        .testTag("regular-batch-verify-output-${output.plan.id}")) {
                                        Text(if (creationUnresolved) "Verify earlier copy" else "Verify existing output")
                                    }
                                }
                                if (!creationUnresolved &&
                                    (job.status == JobStatus.ACTIVE || job.status == JobStatus.CANCELED)) {
                                    key(job.jobId, output.plan.id, attempt.id) {
                                        var mountedRetry by remember { mutableStateOf(true) }
                                        DisposableEffect(Unit) { onDispose { mountedRetry = false } }
                                        TextButton(onClick = retry@{
                                            if (!mountedRetry || !mountedView.value || isBusy() || newPlan ||
                                                current !== displayed) return@retry
                                            folder = BatchFolderRequest.Fresh(displayed, output.plan.id, attempt.id)
                                        }, modifier = Modifier.testTag("regular-batch-retry-destination-${output.plan.id}")) {
                                            Text("Retry in a different folder…")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchStatus(value: String) {
    Text(value, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
}

private fun batchOutputStatus(output: RegularBatchExport.Output, unresolvedCreation: Boolean): String =
    if (output.skippedDestinationSetup != null) "Skipped · Destination setup unconfirmed"
    else if (unresolvedCreation) {
        if (output.currentAttempt == null) "A file may already exist in the selected folder."
        else "The retry may have created a file in the new folder."
    }
    else when (output.phase) {
        Phase.PLANNED -> "Waiting to prepare"
        Phase.STAGED -> "Prepared"
        Phase.COPYING -> "Writing to the selected folder"
        Phase.VERIFIED -> "Verified"
        Phase.UNCERTAIN -> "Destination uncertain"
        Phase.FAILED, Phase.SKIPPED -> {
            val reason = when (output.failure) {
                RegularBatchExport.Failure.SOURCE_UNAVAILABLE -> "Source unavailable"
                RegularBatchExport.Failure.SOURCE_CHANGED -> "Source changed since it was cataloged"
                RegularBatchExport.Failure.LOW_STORAGE -> "Not enough private staging space"
                RegularBatchExport.Failure.ENCODE_FAILED, null ->
                    if (output.plan.settings.preset == SocialPreset.ORIGINAL && output.plan.settings.customSize == null) {
                        "Could not prepare the original-size output"
                    } else "Could not prepare the selected output size"
            }
            if (output.phase == Phase.SKIPPED) "Skipped · $reason" else reason
        }
        Phase.CANCELED -> "Canceled"
    }
