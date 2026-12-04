package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import java.io.OutputStream
import org.json.JSONObject
import kotlin.math.pow

/** The first portable precision bridge keeps a tagged P3 photo as the editable source. */
internal object ProPrecisionBridge {
    private val outputProfile = PrecisionTiff16.ColorSpace.DISPLAY_P3

    fun photoRef(identity: RegularPrecisionSource.Identity): ProMaskSourceRef {
        require(identity.assignedSourceProfile == null)
        return ProMaskSourceRef(identity.sha256, identity.byteLength, ProPixelSize(identity.width, identity.height))
    }

    fun typedIdentity(reference: ProMaskSourceRef): RegularPrecisionSource.Identity =
        RegularPrecisionSource.Identity(reference.sha256, reference.bytes, reference.size.width, reference.size.height)

    fun encodeIdentity(identity: RegularPrecisionSource.Identity): JSONObject {
        require(identity.assignedSourceProfile == null)
        return JSONObject().put("sha256", identity.sha256).put("bytes", identity.byteLength)
            .put("width", identity.width).put("height", identity.height)
    }

    fun decodeIdentity(json: JSONObject): RegularPrecisionSource.Identity {
        require(json.keys().asSequence().toSet() == setOf("sha256", "bytes", "width", "height"))
        fun integer(key: String): Long {
            val value = json.get(key)
            require(value is Number)
            val integer = value.toLong()
            require(integer.toDouble() == value.toDouble())
            return integer
        }
        return RegularPrecisionSource.Identity(json.getString("sha256"), integer("bytes"),
            Math.toIntExact(integer("width")), Math.toIntExact(integer("height")))
    }

    fun supportsExposure(recipe: EditDocument): Boolean =
        recipe.grade.exposure in -2f..2f &&
            recipe.copy(grade = recipe.grade.copy(exposure = 0f)) == EditDocument()

    fun open(resolver: ContentResolver, uri: Uri, identity: RegularPrecisionSource.Identity,
        checkActive: () -> Unit
    ): RegularPrecisionSource {
        require(identity.assignedSourceProfile == null)
        return requireNotNull(resolver.openInputStream(uri)).use {
            RegularPrecisionSource.openManaged(it, identity, checkActive)
        }.also { source ->
            require(source.frame.info.colorSpace == outputProfile && source.frame.info.hasAlpha)
        }
    }

    fun write(
        context: Context,
        document: ProDocument,
        finishes: List<EditDocument>,
        output: OutputStream,
        checkActive: () -> Unit
    ): ProPixelSize {
        val layer = document.layers.single()
        val reference = requireNotNull(layer.precisionPng16)
        val identity = typedIdentity(reference)
        val size = reference.size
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
        val source = open(context.contentResolver, Uri.parse(layer.uri), identity, checkActive)
        source.withDevelopedRows(outputProfile, EditDocument(), checkActive, scratchDirectory = null) { rows, width, height ->
            PrecisionPng16.writeLinearRgb(width, height, output, hasAlpha = true, colorSpace = outputProfile,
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
