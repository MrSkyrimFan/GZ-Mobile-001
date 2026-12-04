package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import java.io.OutputStream
import org.json.JSONObject
import kotlin.math.pow

/** Keep the tagged PNG and its verified profile as the editable photo source. */
internal object ProPrecisionBridge {
    fun photoRef(identity: RegularPrecisionSource.Identity, profile: RegularWorkingProfile): ProPrecisionPngRef {
        require(identity.assignedSourceProfile == null)
        return ProPrecisionPngRef(
            ProMaskSourceRef(identity.sha256, identity.byteLength, ProPixelSize(identity.width, identity.height)),
            profile
        )
    }

    fun typedIdentity(reference: ProPrecisionPngRef): RegularPrecisionSource.Identity = reference.source.let { source ->
        RegularPrecisionSource.Identity(source.sha256, source.bytes, source.size.width, source.size.height)
    }

    fun encodeIdentity(reference: ProPrecisionPngRef): JSONObject = reference.source.let { source ->
        JSONObject().put("sha256", source.sha256).put("bytes", source.bytes)
            .put("width", source.size.width).put("height", source.size.height)
    }

    fun decodeIdentity(json: JSONObject, profile: RegularWorkingProfile): ProPrecisionPngRef {
        require(json.keys().asSequence().toSet() == setOf("sha256", "bytes", "width", "height"))
        fun integer(key: String): Long {
            val value = json.get(key)
            require(value is Number)
            val integer = value.toLong()
            require(integer.toDouble() == value.toDouble())
            return integer
        }
        return photoRef(RegularPrecisionSource.Identity(json.getString("sha256"), integer("bytes"),
            Math.toIntExact(integer("width")), Math.toIntExact(integer("height"))), profile)
    }

    fun supportsExposure(recipe: EditDocument): Boolean =
        recipe.grade.exposure in -2f..2f &&
            recipe.copy(grade = recipe.grade.copy(exposure = 0f)) == EditDocument()

    fun open(
        resolver: ContentResolver, uri: Uri, identity: RegularPrecisionSource.Identity,
        expectedProfile: RegularWorkingProfile? = null, checkActive: () -> Unit
    ): RegularPrecisionSource {
        require(identity.assignedSourceProfile == null)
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
        val layer = document.layers.single()
        val reference = requireNotNull(layer.precisionPng16)
        val identity = typedIdentity(reference)
        require(profile == reference.profile)
        val size = reference.source.size
        val neutralLayer = ProImageGeometry.recordImport(
            ProLayer(layer.uri, name = layer.name, layerId = layer.layerId, opacity = layer.opacity,
                edits = layer.edits, precisionPng16 = reference),
            size, placementId = requireNotNull(layer.nativePlacementId)
        )
        require(layer == neutralLayer && document.canvasSize == size &&
            document.background == ProBackground.TRANSPARENT && document.layerTree == null)
        val recipes = listOf(layer.edits) + finishes
        require(recipes.all(::supportsExposure))
        val gains = recipes.map { 2.0.pow(it.grade.exposure.toDouble()) }
        val source = open(context.contentResolver, Uri.parse(layer.uri), identity, profile, checkActive)
        source.withDevelopedRows(profile.space, EditDocument(), checkActive, scratchDirectory = null) { rows, width, height ->
            PrecisionPng16.writeLinearRgb(width, height, output, hasAlpha = true, colorSpace = profile.space,
                exposureEv = 0f, cancelCheck = checkActive, sourceFormat = RegularPrecisionFormat.PNG16) { y, row ->
                rows.read(y, row)
                for (x in 0 until width) {
                    val start = x * 4
                    for (channel in 0..2) {
                        var intensity = row[start + channel].toDouble()
                        for (gain in gains) {
                            if (gain != 1.0) intensity = PrecisionPng16.quantizedSdr16Linear(intensity * gain)
                        }
                        row[start + channel] = intensity.toFloat()
                    }
                    row[start + 3] *= layer.opacity
                }
            }
        }
        return size
    }
}
