package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.util.Collections
import java.util.UUID
import kotlin.math.roundToInt

internal data class ProPsdPreparedExport(val document: ProPsdDocument, val review: List<ProOraRecordNote>)

internal class ProPsdPreparedImport internal constructor(
    private val delegate: ProOraImportPlan,
    review: List<ProOraRecordNote>
) {
    val assets: List<ProOraImportAsset> get() = delegate.assets
    val selectedLayerId: String? get() = delegate.selectedLayerId
    val review: List<ProOraRecordNote> = Collections.unmodifiableList(ArrayList(review))

    /** Uses the same verified app-private layer PNG custody as OpenRaster. */
    fun materialize(context: Context, sources: Map<String, Uri>, checkActive: () -> Unit = {}): ProDocument =
        try { delegate.materialize(context, sources, checkActive) }
        catch (failure: ProOraRejected) { throw ProPsdRejected(bridgeMessage(failure)) }
}

internal object ProPsdNativeBridge {
    fun prepareExport(
        context: Context, document: ProDocument, name: String, selectedLayerId: String? = null,
        checkActive: () -> Unit = {}
    ): ProPsdPreparedExport {
        val group = document.layerTree?.roots?.filterIsInstance<ProLayerNode.Group>()?.firstOrNull()
        requirePsd(group == null, "The PSD subset cannot keep the group ${group?.name.orEmpty()}.")
        document.layers.firstOrNull { it.blend == ProBlend.EXCLUSION }?.let { layer ->
            throw ProPsdRejected("The shared Pro raster snapshot cannot export the Exclusion layer ${layer.name} yet.")
        }
        val isolatedSnapshots = try {
            ProOraInterop.prepareExport(context, document, name, selectedLayerId, checkActive)
        } catch (failure: ProOraRejected) {
            throw ProPsdRejected(bridgeMessage(failure))
        }
        val leaves = isolatedSnapshots.roots.filterIsInstance<ProOraNode.Layer>()
        requirePsd(leaves.size == isolatedSnapshots.roots.size && leaves.isNotEmpty(),
            "A layered PSD needs at least one separate raster layer.")
        val reserved = leaves.sumOf { isolatedSnapshots.images.getValue(it.source).size.pixelCount * 4 } +
            isolatedSnapshots.merged.size.pixelCount * 4
        requirePsd(reserved <= ProPsdLimits.MAX_DECODED_BYTES, "The native layer snapshots exceed the PSD pixel budget.")
        val ids = stablePsdIds(leaves.map { it.id })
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
            ProPsdLayer(ids.getValue(node.id), recordName, node.x, node.y,
                pixels, alpha, node.visible, node.blend, if (node.locked) 7 else 0, node.id)
        }
        val composite = ProPsdPng.decode(isolatedSnapshots.merged, matteComposite = true, checkActive = checkActive)
        val selected = leaves.filter { it.selected }.map { ids.getValue(it.id) }
        return ProPsdPreparedExport(ProPsdDocument(isolatedSnapshots.size, layers, composite, selected), review.toList())
    }

    fun prepareImport(
        source: ProPsdDocument, name: String, checkActive: () -> Unit = {}
    ): ProPsdPreparedImport {
        requirePsd(source.resources.none { it.id == ProPsdLimits.ICC_RESOURCE },
            "This PSD has an embedded color profile. Native color-managed PSD import is unavailable.")
        requirePsd(source.layers.size <= ProMath.MAX_LAYERS,
            "This PSD exceeds the native editor's layer count.")
        val ids = source.layers.associate { node ->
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
        val leaves = source.layers.map { node ->
            checkActive()
            val path = "data/psd-layer-${node.id}.png"
            assets[path] = ProPsdPng.encode(node.pixels, checkActive)
            ProOraNode.Layer(ids.getValue(node.id), node.name, path, node.x, node.y,
                node.opacity / 255f, node.visible, node.blend, node.protection == 7, node.id in source.selectedIds)
        }
        // The shared adoption planner uses independent layer PNGs and native artboard geometry.
        val composite = ProPsdPng.encode(source.composite, checkActive)
        val adapter = ProOraPackage(name, source.size, leaves, assets, composite, composite, notes = notes)
        val prepared = try {
            ProOraInterop.prepareImport(adapter, checkActive)
        } catch (failure: ProOraRejected) {
            throw ProPsdRejected(bridgeMessage(failure), failure.recordId?.let(reverse::get))
        }
        return ProPsdPreparedImport(prepared, prepared.notes.map { it.copy(detail = it.detail.replace("OpenRaster", "PSD")) })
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
