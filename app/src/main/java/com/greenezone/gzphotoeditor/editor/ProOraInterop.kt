package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.abs

/** A caller can stage each asset once, then verify the actual committed provider bytes. */
internal data class ProOraImportAsset(
    val path: String, val png: ProOraPng, val source: ProMaskSourceRef
)

internal class ProOraImportPlan internal constructor(
    val original: ProOraPackage,
    val assets: List<ProOraImportAsset>,
    val notes: List<ProOraRecordNote>,
    val selectedLayerId: String?,
    private val layers: List<Pair<String, ProLayer>>,
    private val background: ProBackground,
    private val tree: ProLayerTree?,
    private val externalText: ProOraExternalText? = null
) {
    /** Call after verified asset staging and before atomically publishing an imported project. */
    fun materialize(
        context: Context, published: Map<String, Uri>, checkActive: () -> Unit = {}
    ): ProDocument {
        rejectUnless(published.keys == assets.map { it.path }.toSet(),
            "OpenRaster assets must all be published under their exact resource names.")
        for (asset in assets) {
            checkActive()
            val uri = published.getValue(asset.path)
            rejectUnless(uri.scheme == "content" && uri.toString().length <= 4096,
                "An OpenRaster asset does not have a valid local content reference.")
            try {
                ProMaskSource.open(context, uri, 1, 1, asset.source, checkActive).bitmap.recycle()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw ProOraRejected("The staged OpenRaster asset ${asset.path} did not verify.")
            }
        }
        val result = ProDocument(layers.map { (source, layer) ->
            layer.copy(uri = published.getValue(source).toString())
        }, background = background, canvasSize = original.size, layerTree = tree, oraExternalText = externalText)
        rejectUnless(ProMath.valid(result), "The verified OpenRaster layers cannot form a valid Pro document.")
        return result.copy(sourceCanvasSetup = ProCanvasSetup.from(result))
    }
}

/** A preverified independent leaf for a layered format that can keep its native mask separately. */
internal data class ProOraSourceLeaf(
    val x: Int, val y: Int, val png: ProOraPng, val source: ProMaskSourceRef
)

internal object ProOraInterop {
    private const val LOSS_REPORT = "metadata/gz-loss-report.txt"

    /**
     * Materialize independent raster leaves at their actual placements while keeping editable
     * native source/output intact. The resulting archive is staged for caller publication.
     */
    fun prepareExport(
        context: Context, project: ProDocument, name: String, selectedLayerId: String? = null,
        checkActive: () -> Unit = {}
    ): ProOraPackage = prepareExport(context, project, name, selectedLayerId, emptyMap(), checkActive)

    fun prepareExport(
        context: Context, project: ProDocument, name: String, selectedLayerId: String?,
        originalLeaves: Map<String, ProOraSourceLeaf>, checkActive: () -> Unit
    ): ProOraPackage = prepareExport(context, project, name, selectedLayerId, originalLeaves, emptyMap(), checkActive)

    /** PSD can keep validated clipping relationships and folder masks outside this raster snapshot package. */
    fun prepareExport(
        context: Context, project: ProDocument, name: String, selectedLayerId: String?,
        originalLeaves: Map<String, ProOraSourceLeaf>, acceptedClippingBases: Map<String, String>,
        checkActive: () -> Unit
    ): ProOraPackage = prepareExport(context, project, name, selectedLayerId, originalLeaves,
        acceptedClippingBases, emptySet(), checkActive = checkActive)

    fun prepareExport(
        context: Context, project: ProDocument, name: String, selectedLayerId: String?,
        originalLeaves: Map<String, ProOraSourceLeaf>, acceptedClippingBases: Map<String, String>,
        acceptedGroupMasks: Set<String>, format: ProLayeredFormat = ProLayeredFormat.OPEN_RASTER,
        checkActive: () -> Unit
    ): ProOraPackage {
        checkActive()
        val size = ProMath.intendedCanvasSize(project)
        rejectUnless(ProMath.valid(project) && ProOraLimits.supports(size) && ProOraLimits.text(name, ProOraLimits.MAX_NAME),
            "The current Pro document exceeds the OpenRaster subset.")
        rejectUnless(project.linkedFinishes.isEmpty(), "A linked Regular finish cannot yet be kept in layered OpenRaster.")
        rejectUnless(project.layers.none { it.hasPhotoPerspective },
            "Save a native Pro project to keep photo perspective editable, or export the composed image as PNG.")
        val notes = mutableListOf<ProOraRecordNote>()
        val externalText = project.oraExternalText?.takeIf { format == ProLayeredFormat.OPEN_RASTER }
        if (externalText != null) {
            rejectUnless(externalText.byteCount <= ProOraLimits.MAX_OPAQUE_BYTES,
                "The retained metadata/external.txt resource exceeds the OpenRaster preservation budget.")
            notes += ProOraRecordNote(null, ProOraExternalText.PATH,
                "The retained metadata/external.txt resource is included without interpreting its contents.")
        } else if (project.oraExternalText != null && format == ProLayeredFormat.PSD) {
            notes += ProOraRecordNote(null, ProOraExternalText.PATH,
                "The metadata/external.txt resource remains in the native project and is not included in PSD.")
        }
        if (project.psdCopyright != null && format == ProLayeredFormat.OPEN_RASTER) {
            notes += ProOraRecordNote(null, "PSD resource 0x040A",
                "The PSD copyright flag and its resource name remain in the native project and are not included in OpenRaster.")
        }
        val images = linkedMapOf<String, ProOraPng>()
        val layers = project.layers
        val occupiedIds = mutableSetOf<String>()
        var totalPixels = 0L
        var encodedBytes = 0L

        fun checkNative(nodes: List<ProLayerNode>) {
            for (node in nodes) {
                checkActive()
                occupiedIds += node.id
                when (node) {
                    is ProLayerNode.Layer -> if (node.clippingBase != null &&
                        acceptedClippingBases[node.id] != node.clippingBase) {
                        throw ProOraRejected("Layer clipping cannot be kept in layered OpenRaster.", node.id)
                    }
                    is ProLayerNode.Group -> {
                        if (node.effectStack != null) {
                            throw ProOraRejected("OpenRaster cannot keep the editable effects on group ${node.name}. Save native work or export PNG.", node.id)
                        }
                        if (format == ProLayeredFormat.OPEN_RASTER &&
                            node.compositing == ProGroupCompositing.PASS_THROUGH && node.opacity != 1f) {
                            throw ProOraRejected("Partial-opacity pass-through uses different composition in OpenRaster.", node.id)
                        }
                        val mask = node.mask
                        if (mask != null && node.id !in acceptedGroupMasks) {
                            if (!mask.placement.isDefault) {
                                throw ProOraRejected("OpenRaster cannot keep a linked or positioned group mask. Save native work or export PNG.", node.id)
                            }
                            if (mask.enabled && mask.density != 0 &&
                                (mask.inverted || mask.selection != null || mask.pixelBase != null ||
                                    mask.coverage.strokes.isNotEmpty())) {
                                throw ProOraRejected("This group mask affects pixels and cannot be kept in baseline OpenRaster.", node.id)
                            }
                            notes += ProOraRecordNote(node.id, node.name, "Inactive group mask remains in the native project.")
                        }
                        checkNative(node.children)
                    }
                }
            }
        }

        project.layerTree?.let { checkNative(it.roots) }
        layers.mapNotNullTo(occupiedIds) { it.layerId }
        rejectUnless(originalLeaves.keys.all { project.indexOfLayerId(it) >= 0 },
            "An independent original raster has no matching project layer.")
        for (layer in layers) {
            if (layer.kind == ProLayerKind.ADJUSTMENT) {
                throw ProOraRejected("Adjustment layers depend on their backdrop and cannot be kept as independent OpenRaster pixels.", layer.layerId)
            }
            if (layer.uri.isNotEmpty() && !layer.uri.startsWith("content://")) {
                throw ProOraRejected("An OpenRaster source photo does not have a usable content reference.", layer.layerId)
            }
            if (format == ProLayeredFormat.PSD) {
                if (layer.blend !in ProPsdLimits.blendKeys) {
                    throw ProOraRejected("PSD cannot keep the blend mode ${layer.blend.label} on ${layer.name}.", layer.layerId)
                }
            } else ProOraLimits.blend(layer.blend, layer.layerId)
        }
        fun openSource(uri: String, edge: Int, pixels: Long, expected: ProMaskSourceRef?): ProMaskSource.Opened {
            val source = Uri.parse(uri)
            return ProOraSourceStore.snapshot(context, source, expected, checkActive)
                ?.use { it.decode(edge, pixels, checkActive) }
                ?: ProMaskSource.open(context, source, edge, pixels, expected, checkActive)
        }

        val frozenSources = linkedMapOf<String, ProMaskSourceRef>()
        for (layer in layers.filter { it.kind == ProLayerKind.IMAGE }) {
            checkActive()
            val expected = layer.boundPhotoSource()
            val reference = frozenSources[layer.uri] ?: try {
                val opened = openSource(layer.uri, 1, 1, expected)
                try { opened.source } finally { opened.bitmap.recycle() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw ProOraRejected("The original photo for ${layer.name} could not be verified.", layer.layerId)
            }
            if (expected?.let { it != reference } == true || layer.sourceSize?.let { it != reference.size } == true) {
                throw ProOraRejected("The original photo for ${layer.name} does not match its native custody.", layer.layerId)
            }
            frozenSources[layer.uri] = reference
        }

        fun render(document: ProDocument, record: String? = null): Bitmap = try {
            ProRaster.renderWithLoader(document, size.width, size.height, preview = false, cancel = checkActive) {
                    layer, edge, pixels ->
                openSource(layer.uri, edge, pixels, frozenSources.getValue(layer.uri)).bitmap
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            throw ProOraRejected("There is not enough memory to render the OpenRaster pixels.", record)
        } catch (_: Exception) {
            throw ProOraRejected("An OpenRaster raster could not be rendered from the verified composition.", record)
        }

        fun synthetic(value: String): String {
            var ordinal = 0
            while (true) {
                val id = UUID.nameUUIDFromBytes(("gz-openraster:$value:${ordinal++}").toByteArray(Charsets.UTF_8)).toString()
                if (occupiedIds.add(id)) return id
            }
        }

        fun addImage(path: String, png: ProOraPng) {
            totalPixels += png.size.pixelCount
            encodedBytes += png.byteCount
            rejectUnless(totalPixels <= ProOraLimits.MAX_RASTER_PIXELS &&
                encodedBytes <= ProOraLimits.MAX_ARCHIVE_BYTES, "The independent OpenRaster layers exceed the package budget.")
            images[path] = png
        }

        fun exportLayer(index: Int, locked: Boolean): ProOraNode.Layer {
            checkActive()
            val layer = layers[index]
            val id = layer.layerId ?: synthetic("flat-layer-$index")
            val path = "data/layer-${(index + 1).toString().padStart(3, '0')}.png"
            originalLeaves[id]?.let { leaf ->
                val exactSource = leaf.source == frozenSources[layer.uri] && leaf.source == layer.boundPhotoSource()
                val exactRaster = leaf.png.size == leaf.source.size &&
                    leaf.png.byteCount.toLong() == leaf.source.bytes &&
                    NativeWorkFiles.digest(leaf.png.copyBytes()) == leaf.source.sha256
                if (!exactSource || !exactRaster) {
                    throw ProOraRejected("The original layer raster does not match its verified source.", id)
                }
                addImage(path, leaf.png)
                return ProOraNode.Layer(id, layer.name, path, leaf.x, leaf.y, layer.opacity, layer.visible,
                    layer.blend, locked, selected = layer.layerId == selectedLayerId)
            }
            val probe = ProDocument(listOf(layer.copy(visible = true, opacity = 1f, blend = ProBlend.NORMAL)),
                background = ProBackground.TRANSPARENT, canvasSize = size)
            val pixels = render(probe, id)
            val rect: android.graphics.Rect
            try {
                rect = rasterBounds(pixels, checkActive)
                val crop = Bitmap.createBitmap(pixels, rect.left, rect.top, rect.width(), rect.height())
                try { addImage(path, ProOraPngCodec.encode(crop, checkActive)) }
                finally { if (crop !== pixels) crop.recycle() }
            } finally { pixels.recycle() }
            val detail = if (layer.kind == ProLayerKind.IMAGE) {
                "Rendered artboard pixels replace the original source and editable layer pose in OpenRaster."
            } else "The editable ${layer.kind.label.lowercase()} geometry is represented as a separate raster layer."
            notes += ProOraRecordNote(id, layer.name, detail)
            if (layer.edits != EditDocument() && layer.kind == ProLayerKind.IMAGE || layer.retouches.isNotEmpty() ||
                layer.authoredClone != null || layer.authoredHeal != null || layer.liquify != null || layer.localTone != null ||
                layer.effectStack != null || layer.mask != null || layer.paintedMask != null || layer.compoundMask != null) {
                notes += ProOraRecordNote(id, layer.name, "The native edits, effects or masks are rendered into this layer's pixels.")
            }
            return ProOraNode.Layer(id, layer.name, path, rect.left, rect.top, layer.opacity, layer.visible,
                layer.blend, locked, selected = layer.layerId != null && layer.layerId == selectedLayerId)
        }

        fun exportNodes(nodes: List<ProLayerNode>): List<ProOraNode> = nodes.map { node ->
            when (node) {
                is ProLayerNode.Layer -> exportLayer(project.indexOfLayerId(node.id), node.locked)
                is ProLayerNode.Group -> ProOraNode.Group(node.id, node.name, exportNodes(node.children),
                    node.opacity, visible = node.visible, locked = node.locked,
                    isolated = node.compositing == ProGroupCompositing.ISOLATED)
            }
        }

        val exported = project.layerTree?.let { exportNodes(it.roots) } ?: layers.indices.map { exportLayer(it, false) }
        val background = if (project.background == ProBackground.TRANSPARENT) emptyList() else {
            val path = "data/canvas-background.png"
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(project.background.argb)
                addImage(path, ProOraPngCodec.encode(bitmap, checkActive))
            } finally { bitmap.recycle() }
            val id = synthetic("canvas-background")
            notes += ProOraRecordNote(id, "Canvas background", "The OpenRaster stack carries the native solid background as a bottom raster.")
            listOf(ProOraNode.Layer(id, "Canvas background", path, locked = true, canvasBackground = project.background))
        }
        if (project.savedSelections.channels.isNotEmpty()) notes += ProOraRecordNote(null, "Saved selections",
            "Saved selection recipes remain in the native project.")
        if (project.savedColorRanges.ranges.isNotEmpty()) notes += ProOraRecordNote(null, "Saved Color ranges",
            "Sampled Color range recipes remain in the native project.")
        val composite = render(project)
        val merged: ProOraPng
        val thumbnail: ProOraPng
        try {
            merged = ProOraPngCodec.encode(composite, checkActive)
            val previewSize = size.within(256, 65_536L)
            val bitmap = Bitmap.createScaledBitmap(composite, previewSize.width, previewSize.height, true)
            try { thumbnail = ProOraPngCodec.encode(bitmap, checkActive) }
            finally { if (bitmap !== composite) bitmap.recycle() }
        } finally { composite.recycle() }
        rejectUnless(encodedBytes + merged.byteCount + thumbnail.byteCount <= ProOraLimits.MAX_ARCHIVE_BYTES - 24_576L,
            "The combined OpenRaster rasters exceed their byte budget.")
        val metadata = linkedMapOf<String, ProOraOpaqueFile>()
        if (externalText != null) {
            rejectUnless(ProOraExternalText.PATH != LOSS_REPORT && ProOraExternalText.PATH !in images,
                "The retained metadata/external.txt resource conflicts with an OpenRaster output resource.")
            metadata[ProOraExternalText.PATH] = ProOraOpaqueFile(externalText.copyBytes())
        }
        if (notes.isNotEmpty()) {
            val report = notes.joinToString("\n", postfix = "\n") {
                listOfNotNull(it.recordId, it.recordName, it.detail).joinToString("\t")
            }.toByteArray(Charsets.UTF_8)
            metadata[LOSS_REPORT] = ProOraOpaqueFile(report)
        }
        if (externalText != null) {
            rejectUnless(encodedBytes + merged.byteCount + thumbnail.byteCount +
                metadata.values.sumOf { it.byteCount.toLong() } <= ProOraLimits.MAX_ARCHIVE_BYTES - 24_576L,
                "The combined OpenRaster rasters and retained metadata exceed their byte budget.")
        }
        return ProOraPackage(name, size, background + exported, images, merged, thumbnail,
            opaqueFiles = metadata, notes = notes)
    }

    /** Plan all native geometry and report any records that stay with the original archive. */
    fun prepareImport(project: ProOraPackage, checkActive: () -> Unit = {}): ProOraImportPlan =
        prepareImport(project, ProLayeredFormat.OPEN_RASTER, checkActive)

    fun prepareImport(
        project: ProOraPackage, format: ProLayeredFormat, checkActive: () -> Unit = {}
    ): ProOraImportPlan {
        checkActive()
        val openRaster = format == ProLayeredFormat.OPEN_RASTER
        val externalText = if (openRaster) project.opaqueFiles[ProOraExternalText.PATH]?.let { file ->
            rejectUnless(file.byteCount <= ProOraExternalText.MAX_BYTES,
                "The metadata/external.txt resource exceeds the native preservation budget.")
            rejectUnless(ProOraExternalText.PATH !in project.images,
                "The metadata/external.txt resource conflicts with an OpenRaster layer source.")
            ProOraExternalText.fromBytes(file.copyBytes())
        } else null
        val notes = project.notes.toMutableList()
        if (externalText != null) notes += ProOraRecordNote(null, ProOraExternalText.PATH,
            "The metadata/external.txt resource is retained with the native project.")
        if (project.xResolution != null) notes += ProOraRecordNote(null, project.name,
            "Print resolutions are kept in the OpenRaster archive.")
        if (project.opaqueFiles.keys.any { it != ProOraExternalText.PATH || externalText == null } ||
            project.metadata.isNotEmpty()) {
            notes += ProOraRecordNote(null, project.name, if (externalText == null) {
                "Opaque OpenRaster records remain with the original archive."
            } else "Other opaque OpenRaster records remain with the original archive.")
        }
        val first = project.roots.firstOrNull() as? ProOraNode.Layer
        val background = first?.canvasBackground ?: ProBackground.TRANSPARENT
        val marked = ProOraArchive.layers(project.roots).filter { it.canvasBackground != null }
        if (marked.isNotEmpty()) {
            rejectUnless(marked.size == 1 && marked.single() === first && first != null && first.x == 0 && first.y == 0 &&
                first.opacity == 1f && first.visible && first.blend == ProBlend.NORMAL,
                "The OpenRaster canvas-background record is inconsistent.")
            val png = project.images.getValue(requireNotNull(first).source)
            rejectUnless(png.size == project.size && solid(png, background.argb, checkActive),
                "The OpenRaster canvas-background pixels do not match their declaration.")
        }
        val roots = if (marked.isEmpty()) project.roots else project.roots.drop(1)
        val leaves = ProOraArchive.layers(roots)
        rejectUnless(leaves.size <= ProMath.MAX_LAYERS, "This OpenRaster file has more layers than a Pro document.")
        val widest = project.size.width
        val tallest = project.size.height
        val records = ArrayList<Pair<String, ProLayer>>(leaves.size)
        val assets = linkedMapOf<String, ProOraImportAsset>()
        var needsTree = false

        fun name(node: ProOraNode): String {
            val bounded = node.name.trim().take(42).ifBlank { if (node is ProOraNode.Group) "Group" else "Layer" }
            if (bounded != node.name) notes += ProOraRecordNote(node.id, node.name,
                "Pro uses a shorter or default layer name. The original name stays in OpenRaster.")
            return bounded
        }

        fun importNodes(nodes: List<ProOraNode>): List<ProLayerNode> = nodes.map { node ->
            checkActive()
            when (node) {
                is ProOraNode.Layer -> {
                    val png = project.images.getValue(node.source)
                    if (png.bitDepth > 8 || png.hasEncodedOrientation) {
                        throw ProOraRejected("This layer's bit depth or encoded orientation needs an expanded native import path.", node.id)
                    }
                    if (png.hasExternalColor) notes += ProOraRecordNote(node.id, node.name,
                        "Pro decodes this layer to sRGB. The original encoded color profile is retained with the raster.")
                    val width = png.size.width
                    val height = png.size.height
                    val scale = maxOf(width.toDouble() / widest, height.toDouble() / tallest)
                    val x = (node.x + width / 2.0) / widest
                    val y = (node.y + height / 2.0) / tallest
                    if (scale !in .1..2.0 || x !in 0.0..1.0 || y !in 0.0..1.0) {
                        throw ProOraRejected("This layer's exact pixel placement exceeds Pro's current native image frame.", node.id)
                    }
                    val pose = ProLayer("content://openraster/pending", name = name(node), x = x.toFloat(), y = y.toFloat(),
                        scale = scale.toFloat(), layerId = node.id, opacity = node.opacity,
                        visible = node.visible, blend = node.blend)
                    val placementId = UUID.nameUUIDFromBytes(("ora-placement:" + node.id).toByteArray(Charsets.UTF_8)).toString()
                    val layer = ProImageGeometry.recordImport(pose, png.size, placementId)
                    val bounds = ProMath.bounds(layer, widest, tallest)
                    if (abs(bounds.left - node.x) > .001f || abs(bounds.top - node.y) > .001f ||
                        abs(bounds.right - (node.x + width)) > .001f || abs(bounds.bottom - (node.y + height)) > .001f) {
                        throw ProOraRejected("This layer's pixel placement cannot be represented exactly in Pro.", node.id)
                    }
                    assets.getOrPut(node.source) {
                        val bytes = png.copyBytes()
                        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                            .joinToString("") { "%02x".format(it.toInt() and 255) }
                        ProOraImportAsset(node.source, png, ProMaskSourceRef(digest, png.byteCount.toLong(), png.size))
                    }
                    records += node.source to layer
                    if (node.locked) needsTree = true
                    if (node.metadata.isNotEmpty()) notes += ProOraRecordNote(node.id, node.name,
                        "Layer extension metadata remains in the original archive.")
                    ProLayerNode.Layer(node.id, locked = node.locked)
                }
                is ProOraNode.Group -> {
                    if (node.blend != ProBlend.NORMAL) {
                        val passThrough = openRaster && !node.isolated && !node.hasFractionalOpacity &&
                            project.version in setOf("0.0.4", "0.0.5", "0.0.6")
                        if (!passThrough) {
                            throw ProOraRejected("This group's composite operation has no exact native Pro representation.", node.id)
                        }
                        // OpenRaster uses the children's operators for non-isolated stacks.
                        val operation = ProOraLimits.blend(node.blend, node.id)
                        notes += ProOraRecordNote(node.id, node.name,
                            "This Pass Through group's inactive composite-op ($operation) remains in the original archive.")
                    }
                    val isolated = if (openRaster && !node.isolated && node.hasFractionalOpacity) {
                        // In 0.0.4 and 0.0.5, fractional opacity implies isolation.
                        // 0.0.6 applies that opacity to each child of an automatic stack instead.
                        when (project.version) {
                            "0.0.4", "0.0.5" -> true
                            else -> throw ProOraRejected(
                                "This automatic group's inherited opacity has no exact native Pro representation.", node.id)
                        }
                    } else node.isolated
                    needsTree = true
                    if (node.metadata.isNotEmpty()) notes += ProOraRecordNote(node.id, node.name,
                        "Group extension metadata remains in the original archive.")
                    ProLayerNode.Group(node.id, name(node), importNodes(node.children), node.locked, node.opacity,
                        compositing = if (isolated) ProGroupCompositing.ISOLATED else ProGroupCompositing.PASS_THROUGH,
                        visible = node.visible)
                }
            }
        }
        val treeRoots = importNodes(roots)
        if (needsTree && records.isEmpty()) throw ProOraRejected("An OpenRaster group-only stack has no native Pro layer.")
        val selected = leaves.asReversed().filter { it.selected }
        if (selected.size > 1) notes += ProOraRecordNote(null, project.name, "Pro opens the uppermost selected layer.")
        return ProOraImportPlan(project, assets.values.toList(), notes.toList(), selected.firstOrNull()?.id,
            records.toList(), background, if (needsTree) ProLayerTree(treeRoots) else null,
            externalText = externalText)
    }

    private fun solid(png: ProOraPng, expected: Int, checkActive: () -> Unit): Boolean {
        val bytes = png.copyBytes()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        try {
            val row = IntArray(bitmap.width)
            for (y in 0 until bitmap.height) {
                checkActive()
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                if (row.any { it != expected }) return false
            }
            return true
        } finally { bitmap.recycle() }
    }

    /** Pad tiny or empty contributions enough to preserve exact native image placement on reimport. */
    private fun rasterBounds(bitmap: Bitmap, checkActive: () -> Unit): android.graphics.Rect {
        val width = bitmap.width
        val height = bitmap.height
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        val pixels = IntArray(width)
        for (y in 0 until height) {
            checkActive()
            bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
            for (x in 0 until width) if (pixels[x] ushr 24 != 0) {
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x + 1)
                bottom = maxOf(bottom, y + 1)
            }
        }
        if (right <= left || bottom <= top) {
            left = width / 2
            right = left
            top = height / 2
            bottom = top
        }
        val paddedWidth = maxOf(right - left, (width + 9) / 10)
        val paddedHeight = maxOf(bottom - top, (height + 9) / 10)
        left = (left - (paddedWidth - (right - left)) / 2).coerceIn(0, width - paddedWidth)
        top = (top - (paddedHeight - (bottom - top)) / 2).coerceIn(0, height - paddedHeight)
        return android.graphics.Rect(left, top, left + paddedWidth, top + paddedHeight)
    }
}
