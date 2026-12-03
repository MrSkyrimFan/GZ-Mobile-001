package com.greenezone.gzphotoeditor.editor

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Source-bound analysis coverage and the editable guidance that created it. */
data class ProSubjectMatte(
    val mask: ProSubjectMask,
    val guidance: ProSubjectGuidance,
    val defringe: ProSubjectDefringe? = null,
    val opacity: ProSubjectOpacity? = null,
    val refinement: ProSubjectMatteRefinement? = null
) {
    internal val atNativeResolution: Boolean get() = mask.sampleSize == mask.basis.source.size
    internal val usesExtendedCoverage: Boolean get() = mask.sampleSize.edge > ProSubjectExtraction.MAX_EDGE ||
        mask.sampleSize.pixelCount > ProSubjectExtraction.MAX_PIXELS

    init {
        require(mask.basis == guidance.basis && guidance.hints.any { it.kind == ProSubjectHintKind.KEEP })
        require(defringe == null || atNativeResolution)
        require(opacity == null || atNativeResolution && mask.hasFractionalCoverage)
        require(refinement == null || atNativeResolution)
    }
}

/** A mask can follow an exact source copy to a new layer or placement without changing guide geometry. */
internal fun ProPaintedMask.rebound(newId: String, newLayer: String, newPlacement: String): ProPaintedMask {
    val matte = subject?.let {
        val basis = ProSubjectBasis(newLayer, newPlacement, source)
        it.copy(mask = it.mask.rebound(basis), guidance = ProSubjectGuidance(basis, it.guidance.hints, it.guidance.settings))
    }
    val selection = linkedSelection?.let {
        it.copy(attachment = it.attachment.copy(layerId = newLayer, placementId = newPlacement))
    }
    return copy(id = newId, layerId = newLayer, placementId = newPlacement, subject = matte,
        linkedSelection = selection)
}

/** Canonical grayscale and exact Float bits for original-source guide geometry. */
internal object ProSubjectMatteCodec {
    const val FIELD = "subject"
    private const val VERSION = 1
    private const val DEFRINGE_VERSION = 2
    private const val OPACITY_VERSION = 3
    private const val REFINEMENT_VERSION = 4
    private const val NATIVE_COVERAGE_VERSION = 5
    private const val ALPHA_RUNS = "alphaRuns"
    private const val DEFRINGE = "defringe"
    private const val OPACITY = "opacityCurve"
    private const val REFINEMENT = "matteRefinement"

    fun hasDefringe(json: JSONObject): Boolean = json.has(DEFRINGE)
    fun hasOpacity(json: JSONObject): Boolean = json.has(OPACITY)
    fun hasRefinement(json: JSONObject): Boolean = json.has(REFINEMENT)
    fun hasExtendedCoverage(json: JSONObject): Boolean = json.has(ALPHA_RUNS)

    fun encode(subject: ProSubjectMatte, checkActive: () -> Unit = {}): JSONObject {
        require(subject.atNativeResolution) { "A reduced preview cannot be saved as a native subject mask." }
        val basis = subject.mask.basis
        val size = subject.mask.sampleSize
        val guidance = subject.guidance
        return JSONObject()
            .put("version", when {
                subject.usesExtendedCoverage -> NATIVE_COVERAGE_VERSION
                subject.refinement != null -> REFINEMENT_VERSION
                subject.opacity != null -> OPACITY_VERSION
                subject.defringe != null -> DEFRINGE_VERSION
                else -> VERSION
            })
            .put("layer", basis.layerId).put("placement", basis.placementId)
            .put("sourceSha256", basis.source.sha256).put("sourceBytes", basis.source.bytes)
            .put("width", size.width).put("height", size.height)
            .put("edgeSensitivity", guidance.settings.edgeSensitivity).put("softSteps", guidance.settings.softSteps)
            .put("guides", JSONArray().also { guides ->
                for (guide in guidance.hints) {
                    guides.put(JSONObject().put("id", guide.id).put("kind", guide.kind.name)
                        .put("radiusBits", guide.radius.toBits()).put("points", JSONArray().also { points ->
                            for (point in guide.points) {
                                points.put(JSONArray().put(point.x.toBits()).put(point.y.toBits()))
                            }
                        }))
                }
            })
            .also { json ->
                val samples = subject.mask.copySamples()
                if (subject.usesExtendedCoverage) {
                    json.put(ALPHA_RUNS, ProSubjectNativeWire.encode(size, samples, checkActive))
                } else {
                    json.put("alpha", Base64.getEncoder().encodeToString(samples))
                }
                subject.defringe?.let {
                    json.put(DEFRINGE, JSONObject().put("radiusPx", it.radiusPx).put("strength", it.strength))
                }
                subject.opacity?.let { json.put(OPACITY, it.amount) }
                subject.refinement?.let {
                    json.put(REFINEMENT, JSONObject().put("operation", it.operation.name).put("radiusPx", it.radiusPx))
                }
            }
    }

    /** Called for every subject on the wire before any decoded bitmap coverage or guide list. */
    fun validateBudget(
        json: JSONObject, basis: ProSubjectBasis,
        allowDefringe: Boolean = false,
        allowOpacity: Boolean = false,
        allowRefinement: Boolean = false,
        allowExtendedCoverage: Boolean = false
    ): Int {
        val version = integer(json.get("version"), VERSION.toLong()..NATIVE_COVERAGE_VERSION.toLong()).toInt()
        val extended = hasExtendedCoverage(json)
        val defringe = hasDefringe(json)
        val opacity = hasOpacity(json)
        val refinement = hasRefinement(json)
        require(json.length() == 11 + listOf(defringe, opacity, refinement).count { it })
        require(!defringe || allowDefringe)
        require(!opacity || allowOpacity)
        require(!refinement || allowRefinement)
        require(!extended || (allowExtendedCoverage && !json.has("alpha")))
        require(version == when {
            extended -> NATIVE_COVERAGE_VERSION
            refinement -> REFINEMENT_VERSION
            opacity -> OPACITY_VERSION
            defringe -> DEFRINGE_VERSION
            else -> VERSION
        })
        if (defringe) readDefringe(json.getJSONObject(DEFRINGE))
        if (opacity) readOpacity(json)
        if (refinement) readRefinement(json.getJSONObject(REFINEMENT))
        require(json.get("layer") == basis.layerId && json.get("placement") == basis.placementId)
        require(json.get("sourceSha256") == basis.source.sha256 &&
            integer(json.get("sourceBytes"), 1L..ProMaskSource.MAX_BYTES) == basis.source.bytes)
        val size = readSize(json, basis, extended)
        val samples = size.pixelCount.toInt()
        integer(json.get("edgeSensitivity"), 0L..256L)
        integer(json.get("softSteps"), 0L..12L)
        val guides = json.getJSONArray("guides")
        require(guides.length() in 1..ProSubjectGuidance.MAX_HINTS)
        var points = 0
        var hasKeep = false
        val ids = mutableSetOf<String>()
        for (index in 0 until guides.length()) {
            val guide = guides.getJSONObject(index)
            require(guide.length() == 4)
            val id = guide.get("id") as String
            require(validSubjectId(id) && ids.add(id))
            if (ProSubjectHintKind.valueOf(guide.get("kind") as String) == ProSubjectHintKind.KEEP) hasKeep = true
            val radius = floatBits(guide.get("radiusBits"))
            require(radius > 0f && radius <= .2f)
            val encoded = guide.getJSONArray("points")
            points += encoded.length()
            require(encoded.length() > 0 && points <= ProSubjectGuidance.MAX_POINTS)
            for (pointIndex in 0 until encoded.length()) {
                val point = encoded.getJSONArray(pointIndex)
                require(point.length() == 2 && floatBits(point.get(0)) in 0f..1f &&
                    floatBits(point.get(1)) in 0f..1f)
            }
        }
        require(hasKeep)
        if (extended) ProSubjectNativeWire.validate(size, json.get(ALPHA_RUNS) as String)
        else validateAlpha(json.get("alpha") as String, samples)
        return samples
    }

    /** The enclosing document must complete its aggregate preflight before this call. */
    fun decodeAfterPreflight(json: JSONObject, basis: ProSubjectBasis): ProSubjectMatte {
        val extended = hasExtendedCoverage(json)
        val size = readSize(json, basis, extended)
        val guides = json.getJSONArray("guides")
        val hints = List(guides.length()) { index ->
            val guide = guides.getJSONObject(index)
            val points = guide.getJSONArray("points")
            ProSubjectHint(guide.get("id") as String, ProSubjectHintKind.valueOf(guide.get("kind") as String),
                List(points.length()) { item ->
                    val point = points.getJSONArray(item)
                    ProMaskPoint(floatBits(point.get(0)), floatBits(point.get(1)))
                }, floatBits(guide.get("radiusBits")))
        }
        val settings = ProSubjectSettings(
            integer(json.get("edgeSensitivity"), 0L..256L).toInt(),
            integer(json.get("softSteps"), 0L..12L).toInt()
        )
        val mask = if (extended) {
            val samples = ProSubjectNativeWire.decode(size, json.get(ALPHA_RUNS) as String)
            ProSubjectMask.restoreExtended(basis, size, samples)
        } else {
            val samples = Base64.getDecoder().decode(json.get("alpha") as String)
            ProSubjectMask.restore(basis, size, samples)
        }
        val defringe = if (hasDefringe(json)) readDefringe(json.getJSONObject(DEFRINGE)) else null
        val opacity = if (hasOpacity(json)) readOpacity(json) else null
        val refinement = if (hasRefinement(json)) readRefinement(json.getJSONObject(REFINEMENT)) else null
        return ProSubjectMatte(mask, ProSubjectGuidance(basis, hints, settings), defringe, opacity, refinement)
    }

    private fun readRefinement(json: JSONObject): ProSubjectMatteRefinement {
        require(json.length() == 2)
        return ProSubjectMatteRefinement(
            ProSubjectMatteOperation.valueOf(json.get("operation") as String),
            integer(json.get("radiusPx"), 1L..ProSubjectMatteRefinement.MAX_RADIUS.toLong()).toInt()
        )
    }

    private fun readOpacity(json: JSONObject): ProSubjectOpacity =
        ProSubjectOpacity(integer(json.get(OPACITY), -100L..100L).toInt())

    private fun readDefringe(json: JSONObject): ProSubjectDefringe {
        require(json.length() == 2)
        return ProSubjectDefringe(
            integer(json.get("radiusPx"), 1L..ProSubjectDefringe.MAX_RADIUS_PX.toLong()).toInt(),
            integer(json.get("strength"), 1L..ProSubjectDefringe.MAX_STRENGTH.toLong()).toInt()
        )
    }

    private fun readSize(json: JSONObject, basis: ProSubjectBasis, extended: Boolean): ProPixelSize {
        val maxEdge = if (extended) ProSubjectNativeWire.MAX_EDGE else ProSubjectExtraction.MAX_EDGE
        val range = 1L..maxEdge.toLong()
        val size = ProPixelSize(integer(json.get("width"), range).toInt(), integer(json.get("height"), range).toInt())
        require(size == basis.source.size)
        val legacySize = validSubjectSampleSize(basis, size)
        require(if (extended) !legacySize && ProSubjectNativeWire.supports(size) else legacySize)
        return size
    }

    private fun validateAlpha(encoded: String, samples: Int) {
        require(encoded.length == ((samples + 2) / 3) * 4)
        val padding = (3 - samples % 3) % 3
        val contentSize = encoded.length - padding
        for (i in 0 until contentSize) require(base64Digit(encoded[i]) >= 0)
        for (i in contentSize until encoded.length) require(encoded[i] == '=')
        val unusedBits = when (padding) {
            1 -> 3
            2 -> 15
            else -> 0
        }
        require((base64Digit(encoded[contentSize - 1]) and unusedBits) == 0)
    }

    private fun base64Digit(char: Char): Int = when (char) {
        in 'A'..'Z' -> char - 'A'
        in 'a'..'z' -> char - 'a' + 26
        in '0'..'9' -> char - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun floatBits(value: Any): Float =
        Float.fromBits(integer(value, Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()).toInt())

    private fun integer(value: Any, allowed: LongRange): Long {
        val number = value as Number
        val integral = number.toLong()
        require(integral in allowed && number.toDouble() == integral.toDouble())
        return integral
    }
}
