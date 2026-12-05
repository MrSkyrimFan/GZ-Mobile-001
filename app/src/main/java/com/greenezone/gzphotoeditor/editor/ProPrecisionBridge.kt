package com.greenezone.gzphotoeditor.editor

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
        profileEdits: RegularProfileEdits = RegularProfileEdits()
    ): ProPrecisionPngRef = ProPrecisionPngRef(
        ProMaskSourceRef(identity.sha256, identity.byteLength, ProPixelSize(identity.width, identity.height)),
        profileEdits.working(inputProfile), inputProfile, identity.assignedSourceProfile, profileEdits
    )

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
        require(reference.hasManagedProfile)
        return encodeIdentity(reference).put("inputProfile", reference.inputProfile.token).apply {
            reference.openingAssignment?.let { put("openingAssignment", it.token) }
            if (!reference.profileEdits.isNeutral) put("profileEdits", reference.profileEdits.wire())
        }
    }

    fun decodeIdentity(json: JSONObject, profile: RegularWorkingProfile): ProPrecisionPngRef {
        require(json.keys().asSequence().toSet() == identityFields)
        return photoRef(decodeSourceIdentity(json), profile)
    }

    fun decodeManagedIdentity(json: JSONObject): ProPrecisionPngRef {
        val fields = json.keys().asSequence().toSet()
        require(fields.containsAll(identityFields + "inputProfile") &&
            fields.all { it in identityFields || it == "inputProfile" || it == "openingAssignment" || it == "profileEdits" })
        fun profile(key: String) = requireNotNull(RegularWorkingProfile.fromToken(json.get(key) as String))
        val assignment = if (json.has("openingAssignment")) profile("openingAssignment") else null
        val edits = if (json.has("profileEdits")) {
            requireNotNull(RegularProfileEdits.read(json.get("profileEdits") as String))
        } else RegularProfileEdits()
        return photoRef(decodeSourceIdentity(json, assignment), profile("inputProfile"), edits).also {
            require(it.hasManagedProfile)
        }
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

    fun supportsLinkedFinish(recipe: EditDocument): Boolean {
        val neutral = EditDocument()
        return supportsExposure(recipe.copy(
            precisionWhiteBalance = neutral.precisionWhiteBalance,
            precisionTone = neutral.precisionTone,
            precisionCurve = neutral.precisionCurve,
            precisionComponentCurves = neutral.precisionComponentCurves,
            precisionSaturation = neutral.precisionSaturation,
            precisionColorMixer = neutral.precisionColorMixer
        ))
    }

    fun needsPrecisionFinishPreview(recipe: EditDocument): Boolean =
        supportsLinkedFinish(recipe) && !supportsExposure(recipe)

    fun open(
        resolver: ContentResolver, uri: Uri, identity: RegularPrecisionSource.Identity,
        expectedProfile: RegularWorkingProfile? = null, checkActive: () -> Unit
    ): RegularPrecisionSource {
        return requireNotNull(resolver.openInputStream(uri)).use {
            RegularPrecisionSource.openManaged(it, identity, checkActive)
        }.also { source ->
            require(source.frame.info.hasAlpha &&
                (expectedProfile == null || source.frame.info.colorSpace == expectedProfile.space))
        }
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
            PrecisionPng16.writeLinearRgb(size.width, size.height, output, hasAlpha = true, colorSpace = profile.space,
                exposureEv = 0f, cancelCheck = checkActive, sourceFormat = RegularPrecisionFormat.PNG16, fillRow = rows.read)
            size
        }
    }

    fun preview(
        context: Context, document: ProDocument, profile: RegularWorkingProfile,
        finishes: List<EditDocument>, maxEdge: Int, checkActive: () -> Unit
    ): Bitmap {
        return renderRows(context, document, profile, finishes, checkActive) { size, rows ->
            val display = rows.retarget(profile.space, PrecisionTiff16.ColorSpace.SRGB, checkActive)
                .toPrecisionSdrProxy(size.width, size.height, maxEdge, 0f, checkActive)
            Bitmap.createBitmap(display.straightArgb, display.width, display.height, Bitmap.Config.ARGB_8888)
        }
    }

    private fun <T> renderRows(
        context: Context, document: ProDocument, profile: RegularWorkingProfile,
        finishes: List<EditDocument>, checkActive: () -> Unit,
        render: (ProPixelSize, RegularLinearRows) -> T
    ): T {
        val unsupported = "Restore the full-frame 16-bit photo to use its linked color finish."
        val layer = requireNotNull(document.layers.singleOrNull()) { unsupported }
        val reference = requireNotNull(layer.precisionPng16) { unsupported }
        val identity = typedIdentity(reference)
        require(profile == reference.profile)
        val size = reference.source.size
        val mask = layer.mask
        require(mask == null || ProToolMath.valid(mask))
        val neutralLayer = ProImageGeometry.recordImport(
            ProLayer(layer.uri, name = layer.name, layerId = layer.layerId, opacity = layer.opacity,
                edits = layer.edits, precisionPng16 = reference),
            size, placementId = requireNotNull(layer.nativePlacementId)
        )
        require(layer.copy(mask = null) == neutralLayer && document.canvasSize == size &&
            document.background == ProBackground.TRANSPARENT && document.layerTree == null) { unsupported }
        require(supportsExposure(layer.edits) && finishes.all(::supportsLinkedFinish))
        val usesColorFinishes = finishes.any { !supportsExposure(it) }
        val baseGain = 2.0.pow(layer.edits.grade.exposure.toDouble())
        val finishGains = if (usesColorFinishes) emptyList() else finishes.map { 2.0.pow(it.grade.exposure.toDouble()) }
        val quantizeBase = baseGain != 1.0 || usesColorFinishes ||
            (reference.hasManagedProfile && finishGains.isNotEmpty())
        val source = open(context.contentResolver, Uri.parse(layer.uri), identity, reference.inputProfile, checkActive)
        val rows = source.profiledRows(reference.profileEdits, checkActive)
        // Match the hard mask clipped by the Pro preview while retaining straight RGB16 samples.
        val visibleRegion = mask?.takeIf { it.feather == 0f }?.let {
            val artboard = Region(0, 0, size.width, size.height)
            val selected = Region().apply {
                setPath(ProToolMath.projectedPath(it, layer, size.width, size.height), artboard)
            }
            if (it.inverted) artboard.apply { op(selected, Region.Op.DIFFERENCE) } else selected
        }
        val feather = mask?.takeIf { it.feather > 0f }?.let {
            ProRaster.FeatherCoverage(layer, size.width, size.height)
        }
        return feather.use { coverage ->
            val maskRow = coverage?.let { IntArray(size.width) }
            val base = RegularLinearRows(hasAlpha = true) { y, row ->
                rows.read(y, row)
                if (maskRow != null) requireNotNull(coverage).readRow(y, maskRow)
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
                        maskRow != null -> layer.opacity * (maskRow[x] ushr 24) / 255f
                        visibleRegion?.contains(x, y) == false -> 0f
                        else -> layer.opacity
                    }
                    val alpha = row[start + 3] * opacity
                    row[start + 3] = if (usesColorFinishes) (alpha.toDouble() * 65_535).roundToInt() / 65_535f else alpha
                }
            }
            val completed = if (!usesColorFinishes) base else finishes.fold(base) { input, recipe ->
                val developed = input.withPrecisionWhiteBalance(size.width, size.height, recipe, profile.space, checkActive)
                    .withPrecisionColorEdits(size.width, size.height, recipe, profile.space, checkActive)
                val gain = 2.0.pow(recipe.grade.exposure.toDouble())
                RegularLinearRows(hasAlpha = true) { y, row ->
                    developed.read(y, row)
                    for (x in 0 until size.width) {
                        if (x % 64 == 0) checkActive()
                        for (channel in 0..2) {
                            val index = x * 4 + channel
                            row[index] = PrecisionPng16.quantizedSdr16Linear(row[index].toDouble() * gain).toFloat()
                        }
                    }
                }
            }
            render(size, completed)
        }
    }
}
