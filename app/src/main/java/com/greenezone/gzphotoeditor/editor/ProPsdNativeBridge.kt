package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.util.Collections
import java.util.UUID
import kotlin.math.roundToInt

internal data class ProPsdPreparedExport(val document: ProPsdDocument, val review: List<ProOraRecordNote>)

internal data class ProPsdImportedMask(val assetPath: String, val mask: ProPsdUserMask)

internal class ProPsdPreparedImport internal constructor(
    private val delegate: ProOraImportPlan,
    review: List<ProOraRecordNote>,
    private val masks: Map<String, ProPsdImportedMask> = emptyMap()
) {
    val assets: List<ProOraImportAsset> get() = delegate.assets
    val selectedLayerId: String? get() = delegate.selectedLayerId
    val review: List<ProOraRecordNote> = Collections.unmodifiableList(ArrayList(review))

    /** Uses the same verified app-private layer PNG custody as OpenRaster. */
    fun materialize(context: Context, sources: Map<String, Uri>, checkActive: () -> Unit = {}): ProDocument {
        val original = try { delegate.materialize(context, sources, checkActive) }
        catch (failure: ProOraRejected) { throw ProPsdRejected(bridgeMessage(failure)) }
        if (masks.isEmpty()) return original
        val byPath = assets.associateBy { it.path }
        val layers = original.layers.map { layer ->
            checkActive()
            val layerId = layer.layerId ?: return@map layer
            val imported = masks[layerId] ?: return@map layer
            val asset = byPath.getValue(imported.assetPath)
            requirePsd(layer.uri == sources.getValue(imported.assetPath).toString() &&
                layer.sourceSize == asset.source.size && layer.nativePlacementId != null,
                "A verified PSD mask has no matching native source layer.")
            val maskId = UUID.nameUUIDFromBytes(("psd-user-mask:" + layerId).toByteArray(Charsets.UTF_8)).toString()
            layer.copy(paintedMask = ProPaintedMask(maskId, layerId, requireNotNull(layer.nativePlacementId),
                asset.source, enabled = imported.mask.enabled, importedPixelMask = imported.mask.plane))
        }
        val result = original.copy(layers = layers)
        requirePsd(layers.count { it.paintedMask?.importedPixelMask != null } == masks.size && ProMath.valid(result),
            "The verified PSD pixel masks cannot form a valid native project.")
        checkActive()
        try { ProStore.encode(result) }
        catch (_: ProStore.ProjectTooLarge) { throw ProPsdRejected("The editable PSD masks exceed the native save budget.") }
        return result
    }
}

internal object ProPsdNativeBridge {
    fun prepareExport(
        context: Context, document: ProDocument, name: String, selectedLayerId: String? = null,
        checkActive: () -> Unit = {}
    ): ProPsdPreparedExport {
        fun verifyGroups(nodes: List<ProLayerNode>) {
            for (node in nodes) if (node is ProLayerNode.Group) {
                requirePsd(node.effectStack == null,
                    "PSD cannot keep the editable Invert effect on group ${node.name}. Save native work or export PNG.")
                requirePsd(node.compositing == ProGroupCompositing.ISOLATED && !node.locked && node.mask == null,
                    "PSD group ${node.name} requires isolated Normal blending, no lock and no group mask.")
                verifyGroups(node.children)
            }
        }
        document.layerTree?.roots?.let(::verifyGroups)
        document.layers.firstOrNull { it.blend == ProBlend.EXCLUSION }?.let { layer ->
            throw ProPsdRejected("The shared Pro raster snapshot cannot export the Exclusion layer ${layer.name} yet.")
        }
        val editableMasks = ProPsdEditableMaskExport.prepare(context, document, checkActive)
        val isolatedSnapshots = try {
            ProOraInterop.prepareExport(context, document, name, selectedLayerId,
                editableMasks.mapValues { it.value.sourceLayer }, checkActive)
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
        } + isolatedSnapshots.merged.size.pixelCount * 4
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
            val pixels = ProPsdPng.decode(image, checkActive = checkActive)
            val editable = editableMasks[node.id]
            if (editable != null) {
                review += ProOraRecordNote(node.id, node.name, if (editable.hasNativePaint) {
                    "PSD keeps a separate editable pixel mask. Native brush strokes are baked into that mask’s samples."
                } else "PSD keeps the original color pixels and an independent editable pixel mask.")
            }
            ProPsdLayer(ids.getValue(node.id), recordName, node.x, node.y,
                pixels, alpha, node.visible, node.blend, if (node.locked) 7 else 0, node.id,
                userMask = editable?.mask)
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
                    ProPsdFolder(id, item.name, encodeNodes(item.children), item.id, opacity = opacity, visible = item.visible)
                }
            }
        }
        val composite = ProPsdPng.decode(isolatedSnapshots.merged, matteComposite = true, checkActive = checkActive)
        val selected = leaves.filter { it.selected }.map { ids.getValue(it.id) }
        return ProPsdPreparedExport(ProPsdDocument(isolatedSnapshots.size, layers, composite, selected,
            roots = encodeNodes(isolatedSnapshots.roots)), review.toList())
    }

    fun prepareImport(
        source: ProPsdDocument, name: String, checkActive: () -> Unit = {}
    ): ProPsdPreparedImport {
        requirePsd(source.resources.none { it.id == ProPsdLimits.ICC_RESOURCE },
            "This PSD has an embedded color profile. Native color-managed PSD import is unavailable.")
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
        notes += ProOraRecordNote(null, name, "The native project treats unprofiled RGB samples as sRGB.")
        if (source.resources.isNotEmpty()) notes += ProOraRecordNote(null, name,
            "The document resources remain with the source PSD.")
        val assets = linkedMapOf<String, ProOraPng>()
        val masks = linkedMapOf<String, ProPsdImportedMask>()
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
                    if (!item.expanded) notes += ProOraRecordNote(id, item.name,
                        "Folder expansion state remains in the original PSD.")
                    ProOraNode.Group(id, item.name, importNodes(item.children),
                        opacity = item.opacity / 255f, visible = item.visible)
                }
            }
        }
        val roots = importNodes(source.roots)
        // The shared adoption planner uses independent layer PNGs and native artboard geometry.
        val composite = ProPsdPng.encode(source.composite, checkActive)
        val adapter = ProOraPackage(name, source.size, roots, assets, composite, composite, notes = notes)
        val prepared = try {
            ProOraInterop.prepareImport(adapter, checkActive)
        } catch (failure: ProOraRejected) {
            throw ProPsdRejected(bridgeMessage(failure), failure.recordId?.let(reverse::get))
        }
        return ProPsdPreparedImport(prepared,
            prepared.notes.map { it.copy(detail = it.detail.replace("OpenRaster", "PSD")) }, masks.toMap())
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
