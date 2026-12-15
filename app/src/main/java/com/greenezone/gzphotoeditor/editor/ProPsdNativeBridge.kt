package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ProPsdPreparedExport(val document: ProPsdDocument, val review: List<ProOraRecordNote>)

internal data class ProPsdImportedMask(val assetPath: String, val mask: ProPsdUserMask)

internal class ProPsdPreparedImport internal constructor(
    private val delegate: ProOraImportPlan,
    review: List<ProOraRecordNote>,
    private val masks: Map<String, ProPsdImportedMask> = emptyMap(),
    private val clippingBases: Map<String, String> = emptyMap(),
    private val groupMasks: Map<String, ProGroupMask> = emptyMap(),
    private val copyright: ProPsdCopyright? = null
) {
    val assets: List<ProOraImportAsset> get() = delegate.assets
    val selectedLayerId: String? get() = delegate.selectedLayerId
    val review: List<ProOraRecordNote> = Collections.unmodifiableList(ArrayList(review))

    /** Uses the same verified app-private layer PNG custody as OpenRaster. */
    fun materialize(context: Context, sources: Map<String, Uri>, checkActive: () -> Unit = {}): ProDocument {
        val original = try {
            delegate.materialize(context, sources, checkActive).copy(psdCopyright = copyright)
        } catch (failure: ProOraRejected) { throw ProPsdRejected(bridgeMessage(failure)) }
        if (masks.isEmpty() && clippingBases.isEmpty() && groupMasks.isEmpty() && copyright == null) return original
        val byPath = assets.associateBy { it.path }
        val pathsByUri = sources.entries.associate { (path, uri) -> uri.toString() to path }
        val clipParticipants = clippingBases.keys + clippingBases.values
        val layers = original.layers.map { layer ->
            checkActive()
            val layerId = layer.layerId ?: return@map layer
            val imported = masks[layerId]
            if (imported == null && layerId !in clipParticipants) return@map layer
            val path = imported?.assetPath ?: pathsByUri.getValue(layer.uri)
            val asset = byPath.getValue(path)
            requirePsd(layer.uri == sources.getValue(path).toString() &&
                layer.sourceSize == asset.source.size && layer.nativePlacementId != null,
                "The editable PSD record on ${layer.name} has no matching verified native source layer.")
            if (imported == null) layer.copy(originalIdentity = asset.source)
            else {
                val maskId = UUID.nameUUIDFromBytes(("psd-user-mask:" + layerId).toByteArray(Charsets.UTF_8)).toString()
                layer.copy(paintedMask = ProPaintedMask(maskId, layerId, requireNotNull(layer.nativePlacementId),
                    asset.source, enabled = imported.mask.enabled, importedPixelMask = imported.mask.plane,
                    density = imported.mask.density))
            }
        }
        fun withGroupMasksAndClipping(nodes: List<ProLayerNode>): List<ProLayerNode> = nodes.map { node ->
            when (node) {
                is ProLayerNode.Layer -> node.copy(clippingBase = clippingBases[node.id])
                is ProLayerNode.Group -> node.copy(mask = groupMasks[node.id],
                    children = withGroupMasksAndClipping(node.children))
            }
        }
        val tree = if (clippingBases.isEmpty() && groupMasks.isEmpty()) original.layerTree else {
            val roots = original.layerTree?.roots ?: layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }
            ProLayerTree(withGroupMasksAndClipping(roots))
        }
        val result = original.copy(layers = layers, layerTree = tree)
        requirePsd(layers.count { it.paintedMask?.importedPixelMask != null } == masks.size &&
            tree?.groupMasks.orEmpty().size == groupMasks.size && ProMath.valid(result),
            "The verified PSD records cannot form a valid native project.")
        checkActive()
        try { ProStore.encode(result) }
        catch (_: ProStore.ProjectTooLarge) { throw ProPsdRejected("The editable PSD records exceed the native save budget.") }
        return result
    }
}

internal object ProPsdNativeBridge {
    // Published ICC sRGB2014 display reference, February 2015 revision.
    private const val ICC_SRGB_2014_SIZE = 3_024
    private const val ICC_SRGB_2014_SHA256 =
        "384b832de3412066743b52a75ee906b6fb9fb8d9e09e936fc2c43223815c6e0a"

    fun prepareExport(
        context: Context, document: ProDocument, name: String, selectedLayerId: String? = null,
        checkActive: () -> Unit = {}
    ): ProPsdPreparedExport {
        val clippingBases = linkedMapOf<String, String>()
        val groupMasks = linkedMapOf<String, FolderMaskExport>()
        val canvas = ProMath.intendedCanvasSize(document)
        var maskSamples = document.layers.sumOf { it.paintedMask?.importedPixelMask?.size?.pixelCount ?: 0L }
        fun verifyNodes(nodes: List<ProLayerNode>) {
            for (node in nodes) when (node) {
                is ProLayerNode.Layer -> node.clippingBase?.let { clippingBases[node.id] = it }
                is ProLayerNode.Group -> {
                    requirePsd(node.effectStack == null,
                        "PSD cannot keep the editable effects on group ${node.name}. Save native work or export PNG.")
                    requirePsd(!node.locked, "PSD group ${node.name} requires no group lock.")
                    requirePsd(node.compositing != ProGroupCompositing.PASS_THROUGH || node.mask == null,
                        "PSD group ${node.name} needs no mask for Pass Through compositing.")
                    node.mask?.let {
                        requirePsd(it.placement.isDefault,
                            "PSD cannot keep a linked or positioned group mask on ${node.name}. Save native work or export PNG.")
                        val remaining = ProImportedPixelMask.MAX_DOCUMENT_SAMPLES - maskSamples
                        val exported = exportFolderMask(node.name, it, canvas, remaining, checkActive)
                        maskSamples += exported.mask.size.pixelCount
                        groupMasks[node.id] = exported
                    }
                    verifyNodes(node.children)
                }
            }
        }
        document.layerTree?.roots?.let(::verifyNodes)
        val editableMasks = ProPsdEditableMaskExport.prepare(context, document, checkActive)
        val clipping = prepareClippingLeaves(context, document, clippingBases, editableMasks, checkActive)
        val isolatedSnapshots = try {
            ProOraInterop.prepareExport(context, document, name, selectedLayerId,
                editableMasks.mapValues { it.value.sourceLayer } + clipping.mapValues { it.value.original },
                clippingBases, groupMasks.keys, ProLayeredFormat.PSD, checkActive)
        } catch (failure: ProOraRejected) {
            throw ProPsdRejected(bridgeMessage(failure))
        }
        val nodes = mutableListOf<ProOraNode>()
        fun append(items: List<ProOraNode>) {
            for (item in items) {
                nodes += item
                if (item is ProOraNode.Group) append(item.children)
            }
        }
        append(isolatedSnapshots.roots)
        val leaves = nodes.filterIsInstance<ProOraNode.Layer>()
        requirePsd(leaves.isNotEmpty(), "A layered PSD needs at least one separate raster layer.")
        val reserved = leaves.sumOf { node ->
            isolatedSnapshots.images.getValue(node.source).size.pixelCount * 4 +
                (editableMasks[node.id]?.mask?.plane?.size?.pixelCount ?: 0L)
        } + isolatedSnapshots.merged.size.pixelCount * 4 + groupMasks.values.sumOf { it.mask.size.pixelCount }
        requirePsd(reserved <= ProPsdLimits.MAX_DECODED_BYTES, "The native layer snapshots exceed the PSD pixel budget.")
        val ids = stablePsdIds(nodes.map { it.id })
        val review = isolatedSnapshots.notes.map { note -> note.copy(detail = note.detail.replace("OpenRaster", "PSD")) }.toMutableList()
        val layers = leaves.map { node ->
            checkActive()
            val alpha = (node.opacity * 255f).roundToInt()
            if (alpha / 255f != node.opacity) review += ProOraRecordNote(node.id, node.name,
                "PSD stores this layer opacity as one eight-bit value.")
            val recordName = node.name.ifBlank { "Layer" }
            requirePsd(ProPsdLimits.validName(recordName), "An exported PSD layer name is outside its bounds.", ids.getValue(node.id))
            val image = isolatedSnapshots.images.getValue(node.source)
            val pixels = clipping[node.id]?.pixels ?: ProPsdPng.decode(image, checkActive = checkActive)
            val editable = editableMasks[node.id]
            if (editable != null) {
                review += ProOraRecordNote(node.id, node.name, when {
                    editable.hasReducedDensity && editable.hasNativePaint ->
                        "PSD keeps the pixel mask and its density separately. Native brush strokes are baked into the mask’s samples."
                    editable.hasReducedDensity ->
                        "PSD keeps the original color pixels, the editable pixel mask and its separate density."
                    editable.hasNativePaint -> "PSD keeps a separate editable pixel mask. Native brush strokes are baked into that mask’s samples."
                    else -> "PSD keeps the original color pixels and an independent editable pixel mask."
                })
            }
            ProPsdLayer(ids.getValue(node.id), recordName, node.x, node.y,
                pixels, alpha, node.visible, node.blend, if (node.locked) 7 else 0, node.id,
                userMask = editable?.mask, clippingBase = clippingBases[node.id]?.let(ids::getValue))
        }
        val byId = layers.associateBy { it.id }
        fun encodeNodes(items: List<ProOraNode>): List<ProPsdNode> = items.map { item ->
            val id = ids.getValue(item.id)
            when (item) {
                is ProOraNode.Layer -> byId.getValue(id)
                is ProOraNode.Group -> {
                    val opacity = (item.opacity * 255f).roundToInt()
                    if (opacity / 255f != item.opacity) review += ProOraRecordNote(item.id, item.name,
                        "PSD stores this group opacity as one eight-bit value.")
                    val mask = groupMasks[item.id]
                    if (mask != null) review += ProOraRecordNote(item.id, item.name,
                        if (mask.bakedNativeEdits) {
                            "PSD keeps this group mask as a separate user mask. Native paint, inversion and density settings are baked into its samples; keep native work to retain those settings."
                        } else "PSD keeps this group mask as a separate user mask.")
                    ProPsdFolder(id, item.name, encodeNodes(item.children), item.id, opacity = opacity,
                        visible = item.visible, userMask = mask?.mask,
                        compositing = if (item.isolated) ProGroupCompositing.ISOLATED else ProGroupCompositing.PASS_THROUGH)
                }
            }
        }
        val composite = ProPsdPng.decode(isolatedSnapshots.merged, matteComposite = true, checkActive = checkActive)
        val selected = leaves.filter { it.selected }.map { ids.getValue(it.id) }
        val profile = ProPsdImageResource(ProPsdLimits.ICC_RESOURCE, byteArrayOf(),
            PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB))
        val resources = mutableListOf(profile)
        document.psdCopyright?.let { copyright ->
            resources += ProPsdImageResource(ProPsdCopyright.RESOURCE_ID, copyright.copyNameBytes(),
                byteArrayOf((if (copyright.copyrighted) 1 else 0).toByte()))
            review += ProOraRecordNote(null, "PSD resource 0x040A",
                "PSD includes the retained copyright flag and its original resource name.")
        }
        return ProPsdPreparedExport(ProPsdDocument(isolatedSnapshots.size, layers, composite, selected,
            resources = resources, roots = encodeNodes(isolatedSnapshots.roots)), review.toList())
    }

    fun prepareImport(
        source: ProPsdDocument, name: String, checkActive: () -> Unit = {}
    ): ProPsdPreparedImport {
        source.validateClipping(checkActive)
        val profile = source.resources.firstOrNull { it.id == ProPsdLimits.ICC_RESOURCE }
        if (profile != null) {
            val untagged = source.resources.firstOrNull { it.id == ProPsdLimits.ICC_UNTAGGED_RESOURCE }
            requirePsd(untagged == null || untagged.dataBytes().contentEquals(byteArrayOf(0)),
                "This PSD declares an embedded profile and an incompatible untagged setting.")
            val encoded = profile.dataBytes()
            val recognized = encoded.contentEquals(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)) ||
                (encoded.size == ICC_SRGB_2014_SIZE && NamedProjectIdentity.version(encoded) == ICC_SRGB_2014_SHA256)
            requirePsd(recognized, "This PSD uses an embedded color profile outside the supported sRGB profiles.")
        }
        requirePsd(source.layers.size <= ProMath.MAX_LAYERS,
            "This PSD exceeds the native editor's layer count.")
        val nodes = mutableListOf<ProPsdNode>()
        fun append(items: List<ProPsdNode>) {
            for (item in items) {
                nodes += item
                if (item is ProPsdFolder) append(item.children)
            }
        }
        append(source.roots)
        val ids = nodes.associate { node ->
            val canonical = node.nativeId ?: UUID.nameUUIDFromBytes(
                ("psd-layer:" + source.size.width + "x" + source.size.height + ":" + node.id).toByteArray(Charsets.UTF_8)
            ).toString()
            node.id to canonical
        }
        requirePsd(ids.values.toSet().size == ids.size, "These PSD layers use ambiguous native identities.")
        val reverse = ids.entries.associate { (number, id) -> id to number }
        source.layers.firstOrNull { it.protection in 1..6 }?.let { layer ->
            throw ProPsdRejected("Layer ${layer.name} uses partial protection that cannot be kept by the native editor.", layer.id)
        }
        val notes = source.notes.map { note -> ProOraRecordNote(note.layerId?.let(ids::get), note.recordName, note.detail) }.toMutableList()
        notes += ProOraRecordNote(null, name, if (profile == null) {
            "The native project treats unprofiled RGB samples as sRGB."
        } else {
            "The embedded sRGB profile is recognized. The native project keeps its sRGB samples."
        })
        val copyright = source.resources.firstOrNull { it.id == ProPsdCopyright.RESOURCE_ID }
            ?.takeIf { it.byteCount == 1 }?.let { resource ->
                val flag = resource.dataBytes().single().toInt()
                if (flag == 0 || flag == 1) ProPsdCopyright.fromBytes(resource.nameBytes(), flag == 1) else null
            }
        for (resource in source.resources) {
            if (resource.id == ProPsdLimits.ICC_RESOURCE) continue
            checkActive()
            val number = resource.id.toString(16).uppercase().padStart(4, '0')
            val isCopyright = resource.id == ProPsdCopyright.RESOURCE_ID
            val retainsCopyright = isCopyright && copyright != null
            val detail = when {
                retainsCopyright ->
                    "The copyright flag and its original resource name are retained with the native project and included in new PSD exports."
                isCopyright ->
                    "This copyright flag uses an unsupported encoding. The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
                else ->
                    "The original bytes remain only in the source PSD. Saving this project or exporting a new PSD does not include this resource."
            }
            notes += ProOraRecordNote(null, "PSD resource 0x$number", detail,
                requiresImportConfirmation = !retainsCopyright && resource.id != ProPsdLimits.ICC_UNTAGGED_RESOURCE)
        }
        val assets = linkedMapOf<String, ProOraPng>()
        val masks = linkedMapOf<String, ProPsdImportedMask>()
        val groupMasks = linkedMapOf<String, ProGroupMask>()
        val leaves = source.layers.map { node ->
            checkActive()
            val path = "data/psd-layer-${node.id}.png"
            assets[path] = ProPsdPng.encode(node.pixels, checkActive)
            val id = ids.getValue(node.id)
            node.userMask?.let { mask ->
                masks[id] = ProPsdImportedMask(path, mask)
                notes += ProOraRecordNote(id, node.name,
                    "The separate PSD pixel mask remains editable in the native Mask tool.")
            }
            ProOraNode.Layer(id, node.name, path, node.x, node.y,
                node.opacity / 255f, node.visible, node.blend, node.protection == 7, node.id in source.selectedIds)
        }
        val byId = leaves.associateBy { it.id }
        fun importNodes(items: List<ProPsdNode>): List<ProOraNode> = items.map { item ->
            val id = ids.getValue(item.id)
            when (item) {
                is ProPsdLayer -> byId.getValue(id)
                is ProPsdFolder -> {
                    item.userMask?.let { mask ->
                        groupMasks[id] = importFolderMask(id, source.size, mask)
                        notes += ProOraRecordNote(id, item.name, "The separate PSD folder mask remains editable in Group Mask.")
                    }
                    if (!item.expanded) notes += ProOraRecordNote(id, item.name,
                        "Folder expansion state remains in the original PSD.")
                    ProOraNode.Group(id, item.name, importNodes(item.children),
                        opacity = item.opacity / 255f, visible = item.visible,
                        isolated = item.compositing == ProGroupCompositing.ISOLATED)
                }
            }
        }
        val roots = importNodes(source.roots)
        // The shared adoption planner uses independent layer PNGs and native artboard geometry.
        val composite = ProPsdPng.encode(source.composite, checkActive)
        val adapter = ProOraPackage(name, source.size, roots, assets, composite, composite, notes = notes)
        val prepared = try {
            ProOraInterop.prepareImport(adapter, ProLayeredFormat.PSD, checkActive)
        } catch (failure: ProOraRejected) {
            throw ProPsdRejected(bridgeMessage(failure), failure.recordId?.let(reverse::get))
        }
        val clippingBases = source.layers.mapNotNull { leaf ->
            leaf.clippingBase?.let { ids.getValue(leaf.id) to ids.getValue(it) }
        }.toMap()
        return ProPsdPreparedImport(prepared,
            prepared.notes.map { it.copy(detail = it.detail.replace("OpenRaster", "PSD")) },
            masks.toMap(), clippingBases, groupMasks.toMap(), copyright = copyright)
    }

    private fun importFolderMask(groupId: String, size: ProPixelSize, mask: ProPsdFolderMask): ProGroupMask {
        val id = UUID.nameUUIDFromBytes(("psd-folder-user-mask:" + groupId).toByteArray(Charsets.UTF_8)).toString()
        mask.raster?.let {
            return ProGroupMask(id, groupId, size, enabled = mask.enabled, density = mask.density,
                pixelBase = ProGroupMaskPixelBase(mask.left, mask.top, it))
        }
        val rect = ProSelectionShape.Rectangle(mask.left.toDouble() / size.width, mask.top.toDouble() / size.height,
            mask.right.toDouble() / size.width, mask.bottom.toDouble() / size.height)
        val selection = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, rect)))
        val inverted = mask.outside == 255
        return ProGroupMask(id, groupId, size, selection, enabled = mask.enabled,
            density = if (inverted) 255 - requireNotNull(mask.sample) else 255, inverted = inverted)
    }

    private data class FolderMaskExport(val mask: ProPsdFolderMask, val bakedNativeEdits: Boolean = false)

    private fun exportFolderMask(
        name: String, mask: ProGroupMask, canvas: ProPixelSize, remainingSamples: Long, checkActive: () -> Unit
    ): FolderMaskExport {
        val pixelBase = mask.pixelBase
        if (pixelBase != null) {
            requirePsd(ProPsdLimits.supports(canvas) && mask.artboard == canvas,
                "PSD group $name needs its original artboard size for an exact editable pixel mask.")
            val base = pixelBase.plane
            if (mask.coverage.strokes.isEmpty() && !mask.inverted) {
                requirePsd(base.size.pixelCount <= remainingSamples, "PSD group $name exceeds the total editable mask size.")
                return FolderMaskExport(ProPsdFolderMask(pixelBase.left, pixelBase.top, pixelBase.left + base.size.width,
                    pixelBase.top + base.size.height, base.outside, null, mask.enabled, base, density = mask.density))
            }
            requirePsd(ProImportedPixelMask.supports(canvas),
                "PSD group $name has pixel-mask edits that need a full artboard above the editable mask limit.")
            requirePsd(canvas.pixelCount <= remainingSamples, "PSD group $name exceeds the total editable mask size.")
            val rendered = replayFolderMask(mask, canvas, base.outside, checkActive)
            return FolderMaskExport(
                ProPsdFolderMask(0, 0, canvas.width, canvas.height, base.outside, null, mask.enabled, rendered),
                bakedNativeEdits = true)
        }
        val operation = mask.selection?.takeIf { it.refinement == null }?.operations?.singleOrNull()
        val rect = operation?.shape as? ProSelectionShape.Rectangle
        if (rect == null || operation?.mode != ProSelectionCombine.REPLACE || mask.coverage.strokes.isNotEmpty() ||
            mask.artboard != canvas || mask.density == 0 || (!mask.inverted && mask.density != 255)) {
            throw ProPsdRejected("PSD group $name needs a single pixel-aligned unpainted rectangle with supported mask density.")
        }
        fun pixel(edge: Double, length: Int): Int {
            val index = (edge * length).roundToInt()
            requirePsd(edge == index.toDouble() / length,
                "PSD group $name has a mask edge that is not on the current pixel grid.")
            return index
        }
        val left = pixel(rect.left, canvas.width)
        val top = pixel(rect.top, canvas.height)
        val right = pixel(rect.right, canvas.width)
        val bottom = pixel(rect.bottom, canvas.height)
        requirePsd(left < right && top < bottom && (right - left).toLong() * (bottom - top) <=
            ProImportedPixelMask.MAX_LAYER_SAMPLES, "PSD group $name has an oversized or empty mask rectangle.")
        requirePsd((right - left).toLong() * (bottom - top) <= remainingSamples,
            "PSD group $name exceeds the total editable mask size.")
        return FolderMaskExport(ProPsdFolderMask(left, top, right, bottom, if (mask.inverted) 255 else 0,
            if (mask.inverted) 255 - mask.density else 255, mask.enabled))
    }

    private fun replayFolderMask(
        mask: ProGroupMask, canvas: ProPixelSize, outside: Int, checkActive: () -> Unit
    ): ProImportedPixelMask {
        // PSD has no record for the native brush recipe. Export its exact current coverage
        // and retain the enabled flag separately, including the disabled preview case.
        val sampler = requireNotNull(mask.copy(enabled = true).samplerFor(mask.groupId, canvas, checkActive))
        val width = canvas.width
        val rows = minOf(canvas.height, ProSelectionTile.MAX_HEIGHT, ProSelectionTile.MAX_PIXELS / width)
        val samples = ByteArray(canvas.pixelCount.toInt())
        val band = ByteArray(width * rows)
        for (top in 0 until canvas.height step rows) {
            checkActive()
            val tile = ProSelectionTile(width, minOf(rows, canvas.height - top), rowOffset = top)
            sampler.fill(tile, band, checkActive)
            band.copyInto(samples, destinationOffset = top * width, endIndex = tile.size)
        }
        checkActive()
        return ProImportedPixelMask(canvas, outside, samples)
    }

    private data class ClippingLeaf(val original: ProOraSourceLeaf, val pixels: ProPsdPixels)

    private fun prepareClippingLeaves(
        context: Context, document: ProDocument, clippingBases: Map<String, String>,
        editableMasks: Map<String, ProPsdEditableMaskLeaf>, checkActive: () -> Unit
    ): Map<String, ClippingLeaf> {
        if (clippingBases.isEmpty()) return emptyMap()
        for ((id, base) in clippingBases) {
            val clip = document.layers.getOrNull(document.indexOfLayerId(id))
                ?: throw ProPsdRejected("A PSD clipping target has no matching editable raster.")
            requirePsd(document.indexOfLayerId(base) >= 0, "Layer ${clip.name} uses a folder as its clipping base.")
        }
        val canvas = ProMath.intendedCanvasSize(document)
        requirePsd(ProPsdLimits.supports(canvas), "The clipping canvas exceeds the PSD pixel budget.")
        var reserved = canvas.pixelCount * 4
        val bases = clippingBases.values.toSet()
        return (clippingBases.keys + bases).associateWith { id ->
            checkActive()
            val layer = document.layers[document.indexOfLayerId(id)]
            val editable = editableMasks[id]?.sourceLayer
            val source = editable?.source ?: layer.originalIdentity
                ?: throw ProPsdRejected("Layer ${layer.name} needs a verified original PNG for editable PSD clipping.")
            val supported = layer.kind == ProLayerKind.IMAGE && layer.sourceSize == source.size &&
                layer.nativePlacementId != null && layer.visible && layer.blend == ProBlend.NORMAL &&
                layer.opacity in 0f..1f && layer.edits == EditDocument() && layer.rotationDegrees == 0f &&
                layer.advancedPrecision == null &&
                layer.mask == null && (layer.paintedMask == null || editable != null) && layer.compoundMask == null &&
                layer.retouches.isEmpty() && layer.authoredClone == null && layer.authoredHeal == null &&
                layer.liquify == null && layer.localTone == null && layer.effectStack == null &&
                layer.effect == ProPixelEffect.NONE
            requirePsd(supported,
                "Layer ${layer.name} needs an unedited, visible Normal raster for editable PSD clipping.")
            requirePsd(id !in bases || layer.opacity == 1f,
                "Layer ${layer.name} needs full opacity as a raster clipping base.")
            val size = source.size
            requirePsd(ProPsdLimits.supports(size), "Layer ${layer.name} exceeds the PSD clipping raster limit.")
            reserved += size.pixelCount * 4 + (editableMasks[id]?.mask?.plane?.size?.pixelCount ?: 0L)
            requirePsd(reserved <= ProPsdLimits.MAX_DECODED_BYTES, "The clipping layers exceed the PSD pixel budget.")
            val bounds = ProMath.bounds(layer, canvas.width, canvas.height)
            val x = bounds.left.roundToInt()
            val y = bounds.top.roundToInt()
            val centerX = ((x + size.width / 2.0) / canvas.width).toFloat()
            val centerY = ((y + size.height / 2.0) / canvas.height).toFloat()
            val scale = maxOf(size.width.toDouble() / canvas.width, size.height.toDouble() / canvas.height).toFloat()
            requirePsd(layer.x == centerX && layer.y == centerY && layer.scale == scale &&
                abs(bounds.left - x) <= .001f && abs(bounds.top - y) <= .001f &&
                abs(bounds.right - (x + size.width)) <= .001f && abs(bounds.bottom - (y + size.height)) <= .001f &&
                x >= 0 && y >= 0 && x + size.width <= canvas.width && y + size.height <= canvas.height,
                "Layer ${layer.name} needs whole-pixel clipping placement inside the canvas at its original size.")
            val png = editable?.png ?: try {
                ProMaskSource.snapshot(context, Uri.parse(layer.uri), source, checkActive).use {
                    ProOraPngCodec.inspect(it.readEncoded(ProOraLimits.MAX_ENTRY_BYTES, checkActive), checkActive)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw ProPsdRejected("The original PNG for clipping layer ${layer.name} could not be verified.")
            }
            requirePsd(png.size == size && png.bitDepth == 8 && !png.hasEncodedOrientation && !png.hasExternalColor,
                "The original PNG for clipping layer ${layer.name} has an unsupported source format.")
            ClippingLeaf(ProOraSourceLeaf(x, y, png, source), ProPsdPng.decode(png, checkActive = checkActive))
        }
    }

    private fun stablePsdIds(ids: List<String>): Map<String, Int> {
        val used = mutableSetOf<Int>()
        return ids.sorted().associateWith { layer ->
            var id = (layer.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)
            while (!used.add(id)) id = if (id == Int.MAX_VALUE) 1 else id + 1
            id
        }
    }
}

private fun bridgeMessage(failure: ProOraRejected): String =
    failure.message.orEmpty().replace("OpenRaster", "PSD").ifBlank { "The selected layered raster could not be adopted." }
