package com.greenezone.gzphotoeditor.editor

import android.app.ActivityManager
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Region
import android.net.Uri
import java.io.OutputStream
import org.json.JSONObject
import kotlin.math.pow
import kotlin.math.roundToInt

/** Keep the tagged PNG and its verified profile as the editable photo source. */
internal object ProPrecisionBridge {
    private val identityFields = setOf("sha256", "bytes", "width", "height")

    fun photoRef(
        identity: RegularPrecisionSource.Identity, inputProfile: RegularWorkingProfile,
        profileEdits: RegularProfileEdits = RegularProfileEdits(),
        sourceFormat: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
    ): ProPrecisionPngRef {
        require(sourceFormat.supportsWorkingProfile())
        return ProPrecisionPngRef(
            ProMaskSourceRef(identity.sha256, identity.byteLength, ProPixelSize(identity.width, identity.height)),
            profileEdits.working(inputProfile), inputProfile, identity.assignedSourceProfile, profileEdits,
            isTiffSource = sourceFormat == RegularPrecisionFormat.TIFF16
        )
    }

    fun rebindTypedPhoto(document: ProDocument, oldLayer: ProLayer, replacement: Uri): ProDocument {
        val placement = requireNotNull(oldLayer.nativePlacementId)
        val reference = requireNotNull(oldLayer.precisionPng16)
        require(replacement.scheme == "content")
        val replacementUri = replacement.toString()
        val layers = document.layers.map { layer ->
            if (layer.nativePlacementId == placement && layer.uri == oldLayer.uri &&
                layer.precisionPng16 == reference) layer.copy(uri = replacementUri)
            else layer
        }
        return if (layers == document.layers) document else document.copy(layers = layers)
    }

    fun typedIdentity(reference: ProPrecisionPngRef): RegularPrecisionSource.Identity = reference.source.let { source ->
        RegularPrecisionSource.Identity(
            source.sha256, source.bytes, source.size.width, source.size.height, reference.openingAssignment
        )
    }

    fun encodeIdentity(reference: ProPrecisionPngRef): JSONObject = reference.source.let { source ->
        JSONObject().put("sha256", source.sha256).put("bytes", source.bytes)
            .put("width", source.size.width).put("height", source.size.height)
    }

    fun encodeManagedIdentity(reference: ProPrecisionPngRef): JSONObject {
        require(reference.sourceFormat == RegularPrecisionFormat.PNG16 && reference.hasManagedProfile)
        return encodeProfiledIdentity(reference)
    }

    fun encodeTiffIdentity(reference: ProPrecisionPngRef): JSONObject {
        require(reference.sourceFormat == RegularPrecisionFormat.TIFF16)
        return encodeProfiledIdentity(reference)
    }

    private fun encodeProfiledIdentity(reference: ProPrecisionPngRef): JSONObject =
        encodeIdentity(reference).put("inputProfile", reference.inputProfile.token).apply {
            reference.openingAssignment?.let { put("openingAssignment", it.token) }
            if (!reference.profileEdits.isNeutral) put("profileEdits", reference.profileEdits.wire())
        }

    fun decodeIdentity(json: JSONObject, profile: RegularWorkingProfile): ProPrecisionPngRef {
        require(json.keys().asSequence().toSet() == identityFields)
        return photoRef(decodeSourceIdentity(json), profile)
    }

    fun decodeManagedIdentity(json: JSONObject): ProPrecisionPngRef =
        decodeProfiledIdentity(json, RegularPrecisionFormat.PNG16).also { require(it.hasManagedProfile) }

    fun decodeTiffIdentity(json: JSONObject): ProPrecisionPngRef =
        decodeProfiledIdentity(json, RegularPrecisionFormat.TIFF16)

    private fun decodeProfiledIdentity(json: JSONObject, format: RegularPrecisionFormat): ProPrecisionPngRef {
        val fields = json.keys().asSequence().toSet()
        require(fields.containsAll(identityFields + "inputProfile") &&
            fields.all { it in identityFields || it == "inputProfile" || it == "openingAssignment" || it == "profileEdits" })
        fun profile(key: String) = requireNotNull(RegularWorkingProfile.fromToken(json.get(key) as String))
        val assignment = if (json.has("openingAssignment")) profile("openingAssignment") else null
        val edits = if (json.has("profileEdits")) {
            requireNotNull(RegularProfileEdits.read(json.get("profileEdits") as String))
        } else RegularProfileEdits()
        return photoRef(decodeSourceIdentity(json, assignment), profile("inputProfile"), edits, format)
    }

    private fun decodeSourceIdentity(
        json: JSONObject, assignment: RegularWorkingProfile? = null
    ): RegularPrecisionSource.Identity {
        fun integer(key: String): Long {
            val value = json.get(key)
            require(value is Number)
            val integer = value.toLong()
            require(integer.toDouble() == value.toDouble())
            return integer
        }
        return RegularPrecisionSource.Identity(json.get("sha256") as String, integer("bytes"),
            Math.toIntExact(integer("width")), Math.toIntExact(integer("height")), assignment)
    }

    fun supportsExposure(recipe: EditDocument): Boolean =
        recipe.grade.exposure in -2f..2f &&
            recipe.copy(grade = recipe.grade.copy(exposure = 0f)) == EditDocument()

    private fun supportsLayerDevelop(recipe: EditDocument): Boolean =
        recipe.grade.exposure in -2f..2f && bitmapEditsAfterDevelop(recipe) == EditDocument()

    fun supportsLinkedFinish(recipe: EditDocument): Boolean =
        supportsLayerDevelop(recipe.copy(precisionProfile = RegularProfileEdits()))

    // Replay assignment and conversion in order from the preceding delivered RGB16 samples.
    fun supportsLayeredFinish(recipe: EditDocument): Boolean =
        supportsLinkedFinish(recipe)

    fun outputProfile(input: RegularWorkingProfile, finishes: List<EditDocument>): RegularWorkingProfile =
        finishes.fold(input) { profile, recipe -> recipe.precisionProfile.working(profile) }

    fun needsPrecisionFinishPreview(recipe: EditDocument): Boolean =
        supportsLinkedFinish(recipe) && !supportsExposure(recipe)

    fun bitmapEditsAfterDevelop(recipe: EditDocument): EditDocument = recipe.copy(
        grade = recipe.grade.copy(exposure = 0f),
        precisionWhiteBalance = RegularWhiteBalanceEdits(),
        precisionDetail = RegularDetailEdits(),
        precisionTone = RegularPrecisionToneEdits(),
        precisionCurve = RegularPrecisionCurveEdits(),
        precisionSaturation = RegularPrecisionSaturationEdits(),
        precisionComponentCurves = RegularPrecisionChannelCurvesEdits(),
        precisionColorMixer = RegularPrecisionColorMixerEdits.NEUTRAL
    )

    fun layerColorRecipe(edits: EditDocument): EditDocument? {
        val color = EditDocument(
            precisionWhiteBalance = edits.precisionWhiteBalance,
            precisionDetail = edits.precisionDetail,
            precisionTone = edits.precisionTone,
            precisionCurve = edits.precisionCurve,
            precisionSaturation = edits.precisionSaturation,
            precisionComponentCurves = edits.precisionComponentCurves,
            precisionColorMixer = edits.precisionColorMixer
        )
        return color.takeIf { it != EditDocument() }?.copy(grade = Grade(exposure = edits.grade.exposure))
    }

    fun open(
        resolver: ContentResolver, uri: Uri, identity: RegularPrecisionSource.Identity,
        expectedProfile: RegularWorkingProfile? = null,
        format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16, checkActive: () -> Unit
    ): RegularDevelopSource {
        require(format.supportsWorkingProfile())
        return requireNotNull(resolver.openInputStream(uri)).use {
            RegularDevelopSource.open(it, format, identity, checkActive)
        }.also { source ->
            require(expectedProfile == null || source.inputWorkingProfile() == expectedProfile)
        }
    }

    fun verifyReselectedSource(
        resolver: ContentResolver, layer: ProLayer, picked: Uri, checkActive: () -> Unit
    ) {
        val reference = requireNotNull(layer.precisionPng16)
        require(layer.boundPhotoSource()?.let { it == reference.source } != false) {
            "The existing edits do not match this 16-bit original."
        }
        require(picked.toString() == layer.uri) {
            "This 16-bit layer belongs to its original photo. Add a new layer for a different photo."
        }
        open(resolver, picked, typedIdentity(reference), reference.inputProfile, reference.sourceFormat, checkActive)
    }

    fun write(
        context: Context,
        document: ProDocument,
        profile: RegularWorkingProfile,
        finishes: List<EditDocument>,
        output: OutputStream,
        checkActive: () -> Unit
    ): ProPixelSize {
        return renderRows(context, document, profile, finishes, checkActive) { size, rows ->
            PrecisionPng16.writeLinearRgb(size.width, size.height, output, hasAlpha = true,
                colorSpace = outputProfile(profile, finishes).space,
                exposureEv = 0f, cancelCheck = checkActive, sourceFormat = RegularPrecisionFormat.PNG16, fillRow = rows.read)
            size
        }
    }

    fun preview(
        context: Context, document: ProDocument, profile: RegularWorkingProfile,
        finishes: List<EditDocument>, maxEdge: Int, checkActive: () -> Unit
    ): Bitmap {
        return renderRows(context, document, profile, finishes, checkActive) { size, rows ->
            val display = rows.retarget(outputProfile(profile, finishes).space, PrecisionTiff16.ColorSpace.SRGB, checkActive)
                .toPrecisionSdrProxy(size.width, size.height, maxEdge, 0f, checkActive)
            Bitmap.createBitmap(display.straightArgb, display.width, display.height, Bitmap.Config.ARGB_8888)
        }
    }

    fun layerPreview(
        source: RegularDevelopSource, reference: ProPrecisionPngRef, recipe: EditDocument,
        maxEdge: Int, checkActive: () -> Unit
    ): PrecisionPng16.DisplayProxy {
        val size = reference.source.size
        val rows = source.profiledRows(reference.profileEdits, checkActive)
            .developPrecisionRows(size, recipe, reference.profile, checkActive, reference.sourceFormat)
        val encoded = rows.quantizeExposedRgb(size.width, recipe.grade.exposure, checkActive)
        return encoded.retarget(reference.profile.space, PrecisionTiff16.ColorSpace.SRGB, checkActive)
            .toPrecisionSdrProxy(size.width, size.height, maxEdge, 0f, checkActive)
    }

    private fun RegularLinearRows.developPrecisionRows(
        size: ProPixelSize, recipe: EditDocument, profile: RegularWorkingProfile, checkActive: () -> Unit,
        format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
    ): RegularLinearRows = withPrecisionWhiteBalance(size.width, size.height, recipe, profile.space, checkActive)
        .withPrecisionDetail(size.width, size.height, recipe.precisionDetail, profile.space, format, checkActive)
        .withPrecisionColorEdits(size.width, size.height, recipe, profile.space, checkActive)

    private fun RegularLinearRows.quantizeExposedRgb(
        width: Int, exposure: Float, checkActive: () -> Unit
    ): RegularLinearRows {
        val source = this
        val channels = if (hasAlpha) 4 else 3
        val gain = 2.0.pow(exposure.toDouble())
        return RegularLinearRows(hasAlpha) { y, row ->
            source.read(y, row)
            for (x in 0 until width) {
                if (x % 64 == 0) checkActive()
                for (channel in 0..2) {
                    val index = x * channels + channel
                    row[index] = PrecisionPng16.quantizedSdr16Linear(row[index].toDouble() * gain).toFloat()
                }
            }
        }
    }

    private fun RegularLinearRows.withOpaqueAlpha(width: Int): RegularLinearRows {
        if (hasAlpha) return this
        val source = this
        val rgb = FloatArray(width * 3)
        return RegularLinearRows(hasAlpha = true) { y, row ->
            source.read(y, rgb)
            for (x in 0 until width) {
                val src = x * 3
                val dst = x * 4
                row[dst] = rgb[src]
                row[dst + 1] = rgb[src + 1]
                row[dst + 2] = rgb[src + 2]
                row[dst + 3] = 1f
            }
        }
    }

    fun isLayeredPrecision(document: ProDocument): Boolean =
        document.layers.size in 2..ProMath.MAX_LAYERS && document.layers.all { it.precisionPng16 != null }

    fun hasLayeredGroups(document: ProDocument): Boolean =
        isLayeredPrecision(document) && document.layerTree?.roots?.any { it is ProLayerNode.Group } == true

    fun hasNestedLayeredGroups(document: ProDocument): Boolean =
        hasLayeredGroups(document) && document.layerTree?.roots?.any { root ->
            root is ProLayerNode.Group && root.children.any { it is ProLayerNode.Group }
        } == true

    fun hasLayeredGroupMasks(document: ProDocument): Boolean =
        hasLayeredGroups(document) && document.layerTree?.groupMasks?.isNotEmpty() == true

    fun hasLayeredClipping(document: ProDocument): Boolean {
        fun contains(nodes: List<ProLayerNode>): Boolean = nodes.any { node ->
            when (node) {
                is ProLayerNode.Layer -> node.clippingBase != null
                is ProLayerNode.Group -> contains(node.children)
            }
        }
        return isLayeredPrecision(document) && document.layerTree?.roots?.let(::contains) == true
    }

    fun hasLayeredGroupClipping(document: ProDocument): Boolean {
        fun contains(nodes: List<ProLayerNode>): Boolean = nodes.withIndex().any { (index, node) ->
            node is ProLayerNode.Group && (
                (nodes.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase == node.id ||
                    contains(node.children)
                )
        }
        return isLayeredPrecision(document) && document.layerTree?.roots?.let(::contains) == true
    }

    private fun supportedCompositeNodes(nodes: List<ProLayerNode>, size: ProPixelSize): Boolean {
        var clippingBase: String? = null
        for (node in nodes) {
            when (node) {
                is ProLayerNode.Layer -> {
                    if (node.clippingBase == null) clippingBase = node.id
                    else if (node.clippingBase != clippingBase) return false
                }
                is ProLayerNode.Group -> {
                    if (node.compositing != ProGroupCompositing.ISOLATED || !node.visible ||
                        node.effectStack != null || node.mask?.let { mask ->
                            mask.artboard == size && mask.pixelBase == null && mask.placement.canvasExtent == null
                        } == false || !supportedCompositeNodes(node.children, size)) return false
                    clippingBase = node.id
                }
            }
        }
        return true
    }

    /** Photos occupy the original artboard on the same pixel grid in paint order. */
    fun layeredBridgeSize(document: ProDocument, profile: RegularWorkingProfile): ProPixelSize {
        val message = "Use full-frame 16-bit photos in the same working profile for this linked finish."
        require(isLayeredPrecision(document) && document.background == ProBackground.TRANSPARENT) { message }
        val size = requireNotNull(document.canvasSize) { message }
        NativeWorkCodec.checkBridgeSize(size)
        val layerIds = document.layers.map { requireNotNull(it.layerId) { message } }
        require(layerIds.distinct().size == layerIds.size) { message }
        val tree = document.layerTree
        require(tree == null || (supportedCompositeNodes(tree.roots, size) && tree.paintOrder == layerIds)) {
            "Use isolated groups with compatible masks and Normal clipping for this 16-bit linked finish."
        }
        val placements = document.layers.map { requireNotNull(it.nativePlacementId) { message } }
        require(placements.distinct().size == placements.size) { message }
        for ((index, layer) in document.layers.withIndex()) {
            val reference = requireNotNull(layer.precisionPng16)
            require(reference.profile == profile && reference.source.size == size &&
                layer.opacity in 0f..1f && supportsExposure(layer.edits)) { message }
            val neutral = ProImageGeometry.recordImport(
                ProLayer(layer.uri, name = layer.name, layerId = layer.layerId, opacity = layer.opacity,
                    edits = layer.edits, precisionPng16 = reference),
                size, placementId = placements[index]
            )
            requireValidAperture(layer, reference)
            require(layer.copy(mask = null, compoundMask = null, paintedMask = null) == neutral) { message }
        }
        return size
    }

    private class GroupAperture(size: ProPixelSize, sampler: ProGroupMaskSampler, checkActive: () -> Unit) {
        private val rows = byteMaskRows(size, checkActive, sampler::fill)
        private val row = IntArray(size.width)

        fun read(y: Int) = rows.readRow(y, row)

        fun coverage(x: Int): Double = row[x] / 255.0
    }

    private sealed interface CompositeUnit {
        data class Photo(val index: Int) : CompositeUnit
        data class ClipRun(val baseIndex: Int, val topFirst: IntArray) : CompositeUnit
        data class Group(
            val topFirst: List<CompositeUnit>, val opacity: Double, val aperture: GroupAperture?,
            val clipsTopFirst: IntArray
        ) : CompositeUnit
    }

    private data class StackComposite(val topFirst: List<CompositeUnit>, val apertures: List<GroupAperture>)

    private fun stackComposite(
        document: ProDocument, size: ProPixelSize, checkActive: () -> Unit
    ): StackComposite? {
        if (!hasLayeredGroups(document) && !hasLayeredClipping(document)) return null
        val indexById = document.layers.indices.associateBy { document.layers[it].layerId }
        val apertures = mutableListOf<GroupAperture>()

        fun units(nodes: List<ProLayerNode>): List<CompositeUnit> {
            val bottomFirst = mutableListOf<CompositeUnit>()
            var index = 0
            fun clippingRun(baseId: String): IntArray {
                val clips = mutableListOf<Int>()
                while (true) {
                    val clip = nodes.getOrNull(index) as? ProLayerNode.Layer ?: break
                    if (clip.clippingBase != baseId) break
                    clips += indexById.getValue(clip.id)
                    index++
                }
                return clips.asReversed().toIntArray()
            }
            while (index < nodes.size) {
                when (val node = nodes[index++]) {
                    is ProLayerNode.Layer -> {
                        val baseIndex = indexById.getValue(node.id)
                        val clips = clippingRun(node.id)
                        bottomFirst += if (clips.isEmpty()) CompositeUnit.Photo(baseIndex)
                            else CompositeUnit.ClipRun(baseIndex, clips)
                    }
                    is ProLayerNode.Group -> {
                        val aperture = node.mask?.let { mask ->
                            val sampler = requireNotNull(mask.samplerFor(node.id, size, checkActive)) {
                                "The Group mask could not be rendered at this image size."
                            }
                            GroupAperture(size, sampler, checkActive).also { apertures += it }
                        }
                        bottomFirst += CompositeUnit.Group(
                            units(node.children), node.opacity.toDouble(), aperture, clippingRun(node.id)
                        )
                    }
                }
            }
            return bottomFirst.asReversed()
        }
        return StackComposite(units(requireNotNull(document.layerTree).roots), apertures)
    }

    private fun <T> renderLayeredRows(
        context: Context, document: ProDocument, profile: RegularWorkingProfile,
        finishes: List<EditDocument>, checkActive: () -> Unit,
        render: (ProPixelSize, RegularLinearRows) -> T
    ): T {
        val size = layeredBridgeSize(document, profile)
        require(finishes.all(::supportsLayeredFinish)) {
            "A layered 16-bit finish supports Exposure, White Balance, Tone, Curves, Color, Detail and working-profile conversion."
        }
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (size.pixelCount * document.layers.size > GeometryMath.safeExportPixels(manager.memoryClass)) {
            throw NativeWorkLimit()
        }

        val sources = document.layers.map { layer ->
            val reference = requireNotNull(layer.precisionPng16)
            val source = open(context.contentResolver, Uri.parse(layer.uri), typedIdentity(reference),
                reference.inputProfile, reference.sourceFormat, checkActive)
            val rows = source.profiledRows(reference.profileEdits, checkActive).withOpaqueAlpha(size.width)
            val exposure = layer.edits.grade.exposure
            if (exposure == 0f) rows else rows.quantizeExposedRgb(size.width, exposure, checkActive)
        }
        val opacities = document.layers.map { it.opacity.toDouble() }
        val apertures = document.layers.map { hardSelectionRegion(it, size) }
        val sampled = document.layers.map { layer ->
            if (layer.compoundMask != null || layer.paintedMask != null || (layer.mask?.feather ?: 0f) > 0f)
                LayerMaskAperture(layer, size, checkActive)
            else null
        }
        val sourceRows = List(sources.size) { FloatArray(size.width * 4) }
        val weights = DoubleArray(sources.size)
        val topToBottom = sourceRows.indices.reversed()
        val composited = stackComposite(document, size, checkActive)
        fun leafAlpha(index: Int, x: Int, y: Int, start: Int): Double {
            val coverage = sampled[index]?.coverage(x)
                ?: if (apertures[index]?.contains(x, y) == false) 0.0 else 1.0
            return sourceRows[index][start + 3].toDouble() * opacities[index] * coverage
        }
        fun retainBaseColor(clipsTopFirst: IntArray, x: Int, y: Int, start: Int): Double {
            var covered = 0.0
            for (index in clipsTopFirst) {
                val clip = leafAlpha(index, x, y, start) * (1.0 - covered)
                weights[index] = clip
                covered += clip
            }
            return 1.0 - covered
        }
        fun scaleClips(clipsTopFirst: IntArray, visible: Double, parentAperture: Double) {
            for (index in clipsTopFirst) weights[index] = weights[index] * visible * parentAperture
        }
        fun compositeAlpha(nodes: List<CompositeUnit>, x: Int, y: Int, start: Int, parentAperture: Double): Double {
            var alpha = 0.0
            for (node in nodes) {
                when (node) {
                    is CompositeUnit.Photo -> {
                        val visible = leafAlpha(node.index, x, y, start) * (1.0 - alpha)
                        weights[node.index] = visible * parentAperture
                        alpha += visible
                    }
                    is CompositeUnit.ClipRun -> {
                        // Source-atop clipping changes the base color without adding coverage.
                        val visible = leafAlpha(node.baseIndex, x, y, start) * (1.0 - alpha)
                        val retainedColor = retainBaseColor(node.topFirst, x, y, start)
                        scaleClips(node.topFirst, visible, parentAperture)
                        weights[node.baseIndex] = retainedColor * visible * parentAperture
                        alpha += visible
                    }
                    is CompositeUnit.Group -> {
                        val groupAperture = (1.0 - alpha) * node.opacity * (node.aperture?.coverage(x) ?: 1.0)
                        val retainedColor = retainBaseColor(node.clipsTopFirst, x, y, start)
                        val innerAlpha = compositeAlpha(
                            node.topFirst, x, y, start, parentAperture * groupAperture * retainedColor
                        )
                        val visible = innerAlpha * groupAperture
                        scaleClips(node.clipsTopFirst, visible, parentAperture)
                        alpha += visible
                    }
                }
            }
            return alpha
        }
        val usesColorFinishes = finishes.any { !supportsExposure(it) }
        val gains = if (usesColorFinishes) emptyList()
            else finishes.map { it.grade.exposure }.filter { it != 0f }.map { 2.0.pow(it.toDouble()) }

        val output = RegularLinearRows(hasAlpha = true) { y, row ->
            checkActive()
            sources.forEachIndexed { index, source ->
                source.read(y, sourceRows[index])
                sampled[index]?.read(y)
            }
            composited?.apertures?.forEach { aperture -> aperture.read(y) }
            for (x in 0 until size.width) {
                if (x % 64 == 0) checkActive()
                val start = x * 4
                var alpha = 0.0
                // Every contribution sees the aperture left by the higher stack entries.
                if (composited == null) {
                    for (index in topToBottom) {
                        val visible = leafAlpha(index, x, y, start) * (1.0 - alpha)
                        weights[index] = visible
                        alpha += visible
                    }
                } else {
                    alpha = compositeAlpha(composited.topFirst, x, y, start, parentAperture = 1.0)
                }
                for (channel in 0..2) {
                    val index = start + channel
                    var color = if (alpha > 0.0) {
                        var accumulated = 0.0
                        for (sourceIndex in topToBottom) {
                            accumulated += sourceRows[sourceIndex][index] * weights[sourceIndex]
                        }
                        (accumulated / alpha).toFloat()
                    } else 0f
                    if (gains.isNotEmpty()) {
                        // Replay Exposure from the same RGB16 boundary delivered to Regular.
                        color = PrecisionPng16.quantizedSdr16Linear(color.toDouble()).toFloat()
                        for (gain in gains) color = PrecisionPng16.quantizedSdr16Linear(color * gain).toFloat()
                    }
                    row[index] = color
                }
                val coverage = alpha.toFloat()
                row[start + 3] = if (usesColorFinishes) (coverage.toDouble() * 65_535).roundToInt() / 65_535f
                    else coverage
            }
        }
        try {
            if (!usesColorFinishes) return render(size, output)

            // Each linked finish begins on the preceding delivered PNG16 sample boundary.
            val composited = output.quantizeExposedRgb(size.width, 0f, checkActive)
            return render(size, composited.applyPrecisionFinishes(size, profile, finishes, checkActive))
        } finally {
            sampled.forEach { it?.close() }
        }
    }

    private fun RegularLinearRows.applyPrecisionFinishes(
        size: ProPixelSize, profile: RegularWorkingProfile, finishes: List<EditDocument>, checkActive: () -> Unit
    ): RegularLinearRows {
        var inputProfile = profile
        var completed = this
        for (recipe in finishes) {
            val profileEdits = recipe.precisionProfile
            val working = profileEdits.working(inputProfile)
            completed = completed.retarget(profileEdits.interpretation(inputProfile).space, working.space, checkActive)
                .developPrecisionRows(size, recipe, working, checkActive)
                .quantizeExposedRgb(size.width, recipe.grade.exposure, checkActive)
            inputProfile = working
        }
        return completed
    }

    private fun <T> renderRows(
        context: Context, document: ProDocument, profile: RegularWorkingProfile,
        finishes: List<EditDocument>, checkActive: () -> Unit,
        render: (ProPixelSize, RegularLinearRows) -> T
    ): T {
        if (isLayeredPrecision(document)) return renderLayeredRows(context, document, profile, finishes, checkActive, render)
        val unsupported = "Restore the full-frame 16-bit photo to use its linked color finish."
        val layer = requireNotNull(document.layers.singleOrNull()) { unsupported }
        val reference = requireNotNull(layer.precisionPng16) { unsupported }
        val identity = typedIdentity(reference)
        require(profile == reference.profile)
        val size = reference.source.size
        val mask = layer.mask
        requireValidAperture(layer, reference)
        val neutralLayer = ProImageGeometry.recordImport(
            ProLayer(layer.uri, name = layer.name, layerId = layer.layerId, opacity = layer.opacity,
                edits = layer.edits, precisionPng16 = reference),
            size, placementId = requireNotNull(layer.nativePlacementId)
        )
        require(layer.copy(mask = null, compoundMask = null, paintedMask = null) == neutralLayer && document.canvasSize == size &&
            document.background == ProBackground.TRANSPARENT && document.layerTree == null) { unsupported }
        require(supportsLayerDevelop(layer.edits) && finishes.all(::supportsLinkedFinish))
        val usesColorFinishes = finishes.any { !supportsExposure(it) }
        val baseGain = 2.0.pow(layer.edits.grade.exposure.toDouble())
        val finishGains = if (usesColorFinishes) emptyList() else finishes.map { 2.0.pow(it.grade.exposure.toDouble()) }
        val quantizeBase = baseGain != 1.0 || usesColorFinishes ||
            (finishGains.isNotEmpty() && (reference.hasManagedProfile || !supportsExposure(layer.edits)))
        val source = open(context.contentResolver, Uri.parse(layer.uri), identity, reference.inputProfile,
            reference.sourceFormat, checkActive)
        val rows = source.profiledRows(reference.profileEdits, checkActive)
            .developPrecisionRows(size, layer.edits, profile, checkActive, reference.sourceFormat)
            .withOpaqueAlpha(size.width)
        val visibleRegion = hardSelectionRegion(layer, size)
        val owned = editableMaskRows(layer, size, checkActive)
        val feather = mask?.takeIf { it.feather > 0f }?.let {
            ProRaster.FeatherCoverage(layer, size.width, size.height)
        }
        return feather.use { featherRows ->
            val maskRow = if (owned != null || featherRows != null) IntArray(size.width) else null
            val base = RegularLinearRows(hasAlpha = true) { y, row ->
                rows.read(y, row)
                if (maskRow != null) {
                    if (owned != null) owned.readRow(y, maskRow)
                    else requireNotNull(featherRows).readRow(y, maskRow)
                }
                for (x in 0 until size.width) {
                    val start = x * 4
                    for (channel in 0..2) {
                        var intensity = row[start + channel].toDouble()
                        // A linked Regular finish starts from the delivered sixteen-bit derivative.
                        if (quantizeBase) intensity = PrecisionPng16.quantizedSdr16Linear(intensity * baseGain)
                        for (gain in finishGains) {
                            if (gain != 1.0) intensity = PrecisionPng16.quantizedSdr16Linear(intensity * gain)
                        }
                        row[start + channel] = intensity.toFloat()
                    }
                    val opacity = when {
                        maskRow != null -> layer.opacity * maskRow[x] / 255f
                        visibleRegion?.contains(x, y) == false -> 0f
                        else -> layer.opacity
                    }
                    val alpha = row[start + 3] * opacity
                    row[start + 3] = if (usesColorFinishes) (alpha.toDouble() * 65_535).roundToInt() / 65_535f else alpha
                }
            }
            val completed = if (usesColorFinishes) base.applyPrecisionFinishes(size, profile, finishes, checkActive)
                else base
            render(size, completed)
        }
    }

    private fun requireValidAperture(layer: ProLayer, reference: ProPrecisionPngRef) {
        val mask = layer.mask
        require(mask == null || ProToolMath.valid(mask))
        require(listOfNotNull(mask, layer.compoundMask, layer.paintedMask).size <= 1)
        layer.paintedMask?.let {
            require(it.layerId == layer.layerId && it.placementId == layer.nativePlacementId &&
                it.source == reference.source) { "The editable mask no longer matches its source photo." }
        }
    }

    private class LayerMaskAperture(
        layer: ProLayer, size: ProPixelSize, checkActive: () -> Unit
    ) : java.io.Closeable {
        private val owned = editableMaskRows(layer, size, checkActive)
        private val feather = layer.mask?.takeIf { it.feather > 0f }?.let {
            lazy(LazyThreadSafetyMode.NONE) { ProRaster.FeatherCoverage(layer, size.width, size.height) }
        }
        private val row = if (owned != null || feather != null) IntArray(size.width) else null

        fun read(y: Int) {
            val coverage = row ?: return
            if (owned != null) owned.readRow(y, coverage)
            else requireNotNull(feather).value.readRow(y, coverage)
        }

        fun coverage(x: Int): Double = row?.get(x)?.div(255.0) ?: 1.0

        override fun close() {
            feather?.takeIf { it.isInitialized() }?.value?.close()
        }
    }

    private fun hardSelectionRegion(layer: ProLayer, size: ProPixelSize): Region? {
        val mask = layer.mask?.takeIf { it.feather == 0f } ?: return null
        val artboard = Region(0, 0, size.width, size.height)
        val selected = Region().apply {
            setPath(ProToolMath.projectedPath(mask, layer, size.width, size.height), artboard)
        }
        return if (mask.inverted) artboard.apply { op(selected, Region.Op.DIFFERENCE) } else selected
    }

    private const val MASK_TILE_WIDTH = 128
    private const val MASK_BAND_ROWS = 32

    private fun editableMaskRows(
        layer: ProLayer, size: ProPixelSize, checkActive: () -> Unit
    ): EditableMaskRows? {
        val compound = layer.compoundMask
        if (compound != null) {
            val projection = requireNotNull(compound.projectionFor(layer, size.width, size.height)) {
                "The linked selection no longer matches its photo."
            }
            return byteMaskRows(size, checkActive, compound.selection.coverageSampler(projection))
        }

        val painted = layer.paintedMask?.takeIf { it.enabled && it.density != 0 && it.hasRasterCoverage }
            ?: return null
        val attachment = painted.attachment
        val projection = ProPaintedMaskProjection(layer, size.width, size.height,
            attachedPose = attachment?.resolve(layer), fixedPerspective = attachment?.fixedPerspective)
        val refined = ProPaintedMaskRaster.resolveColorRange(painted, checkActive)
        val write = ProPaintedMaskRaster.coverageWriter(
            projection, painted, MASK_TILE_WIDTH * MASK_BAND_ROWS, checkActive, refined
        )
        return EditableMaskRows(size, checkActive) { left, top, width, height, values ->
            write(projection.region(left, top, width, height), values)
        }
    }

    private fun byteMaskRows(
        size: ProPixelSize, checkActive: () -> Unit,
        fill: (ProSelectionTile, ByteArray, () -> Unit) -> Unit
    ): EditableMaskRows {
        val coverage = ByteArray(MASK_TILE_WIDTH * MASK_BAND_ROWS)
        return EditableMaskRows(size, checkActive) { left, top, width, height, values ->
            fill(ProSelectionTile(width, height, left, top), coverage, checkActive)
            for (index in 0 until width * height) values[index] = coverage[index].toInt() and 255
        }
    }

    private class EditableMaskRows(
        private val size: ProPixelSize, private val checkActive: () -> Unit,
        private val fill: (left: Int, top: Int, width: Int, height: Int, values: IntArray) -> Unit
    ) {
        private val band = IntArray(size.width * minOf(size.height, MASK_BAND_ROWS))
        private val tile = IntArray(MASK_TILE_WIDTH * MASK_BAND_ROWS)
        private var top = -MASK_BAND_ROWS

        fun readRow(y: Int, destination: IntArray) {
            if (y !in top until top + MASK_BAND_ROWS) {
                top = (y / MASK_BAND_ROWS) * MASK_BAND_ROWS
                val height = minOf(MASK_BAND_ROWS, size.height - top)
                for (left in 0 until size.width step MASK_TILE_WIDTH) {
                    checkActive()
                    val width = minOf(MASK_TILE_WIDTH, size.width - left)
                    fill(left, top, width, height, tile)
                    for (row in 0 until height) {
                        tile.copyInto(band, row * size.width + left, row * width, (row + 1) * width)
                    }
                }
            }
            val offset = (y - top) * size.width
            band.copyInto(destination, 0, offset, offset + size.width)
        }
    }
}
