package com.greenezone.gzphotoeditor.editor

import android.util.Base64
import java.nio.ByteBuffer
import org.json.JSONArray
import org.json.JSONObject

internal object ProAuthoredCloneCodec {
    const val FIELD = "authoredClone"
    private const val VERSION = 1
    private const val ALIGNED_CLONE_VERSION = 2
    private const val STACK_SAMPLING_VERSION = 3
    private const val SAMPLING = "sampling"
    private const val ALIGNMENT_ANCHOR = "alignedDestination"
    private const val OPERATION_KIND = "kind"
    private val recordFields = setOf("version", "layer", "placement", "source", "strokes")
    private val sourceFields = setOf("sha256", "bytes", "width", "height")
    private val strokeFields = setOf("id", "donor", "points", "radius", "hardness", "strength",
        "revision", "sha256", "argb")

    fun encode(record: ProAuthoredClone): JSONObject = JSONObject().apply {
        put("version", when {
            record.hasStackSampling -> STACK_SAMPLING_VERSION
            record.hasAlignedClone -> ALIGNED_CLONE_VERSION
            else -> VERSION
        })
        put("layer", record.target.layerId)
        put("placement", record.target.placementId)
        put("source", JSONObject().apply {
            put("sha256", record.source.sha256)
            put("bytes", record.source.bytes)
            put("width", record.source.size.width)
            put("height", record.source.size.height)
        })
        put("strokes", JSONArray().also { array ->
            record.recipe.operations.forEach { op ->
                array.put(JSONObject().apply {
                    put("id", op.id)
                    put("donor", op.stroke.donor.encode())
                    put("points", JSONArray().also { points ->
                        op.stroke.destination.points.forEach { points.put(it.encode()) }
                    })
                    put("radius", op.stroke.destination.radius.toRawBits())
                    put("hardness", op.stroke.destination.hardness.toRawBits())
                    put("strength", op.stroke.strength)
                    put("revision", op.donor.ref.contentRevision)
                    put("sha256", op.donor.ref.sha256)
                    val raw = ByteBuffer.allocate(op.donor.ref.region.pixelCount * Int.SIZE_BYTES)
                    raw.asIntBuffer().put(op.donor.copyPixels())
                    put("argb", Base64.encodeToString(raw.array(), Base64.NO_WRAP))
                    if (op.kind != ProCloneOperationKind.DONOR) put(OPERATION_KIND, op.kind.name)
                    op.stroke.alignedDestination?.let { put(ALIGNMENT_ANCHOR, it.encode()) }
                    if (op.sampling != ProCloneSampling.ORIGINAL) put(SAMPLING, op.sampling.name)
                })
            }
        })
    }

    private data class Pending(
        val id: String, val stroke: ProCloneStroke, val ref: ProCloneDonorRef, val argb: String,
        val kind: ProCloneOperationKind, val sampling: ProCloneSampling
    )

    internal class Prepared internal constructor(
        private val decodeBlock: () -> ProAuthoredClone,
        val donorPixels: Int,
        val operationIds: Set<String>,
        val target: ProCloneTarget,
        val hasHarmonicFill: Boolean,
        val hasSeamlessBlend: Boolean,
        val hasAlignedClone: Boolean,
        val hasStackSampling: Boolean
    ) {
        fun decode(): ProAuthoredClone = decodeBlock()
    }

    /** Reserve all metadata, points and aggregate donor bytes before decoding any patch. */
    fun prepare(
        json: JSONObject, allowHarmonicFill: Boolean = false, allowSeamlessBlend: Boolean = false,
        allowAlignedClone: Boolean = false, allowStackSampling: Boolean = false
    ): Prepared {
        require(json.keys().asSequence().toSet() == recordFields)
        val version = int(json.get("version"), VERSION..STACK_SAMPLING_VERSION)
        require(version != ALIGNED_CLONE_VERSION || allowAlignedClone)
        require(version != STACK_SAMPLING_VERSION || allowStackSampling)
        val sourceObject = json.getJSONObject("source")
        require(sourceObject.keys().asSequence().toSet() == sourceFields)
        val dimensions = ProPixelSize(int(sourceObject.get("width"), 1..Int.MAX_VALUE),
            int(sourceObject.get("height"), 1..Int.MAX_VALUE))
        require(dimensions.pixelCount <= ProAuthoredClone.MAX_SOURCE_PIXELS)
        val source = ProMaskSourceRef(sourceObject.get("sha256") as String,
            long(sourceObject.get("bytes"), 1..ProMaskSource.MAX_BYTES), dimensions)
        val layerId = json.get("layer") as String
        require(ProMath.validId(layerId))
        val target = ProCloneTarget(layerId, json.get("placement") as String, 0, dimensions)
        val strokes = json.getJSONArray("strokes")
        require(strokes.length() in 1..ProCloneRecipe.MAX_STROKES)
        var pointCount = 0
        var pixels = 0
        val ids = mutableSetOf<String>()
        val pending = List(strokes.length()) { index ->
            val op = strokes.getJSONObject(index)
            val keys = op.keys().asSequence().toSet()
            val aligned = op.has(ALIGNMENT_ANCHOR)
            require(!aligned || (version >= ALIGNED_CLONE_VERSION && allowAlignedClone && !op.has(OPERATION_KIND)))
            val scoped = op.has(SAMPLING)
            val sampling = if (scoped) {
                require(version == STACK_SAMPLING_VERSION && !op.has(OPERATION_KIND))
                ProCloneSampling.entries.single { it != ProCloneSampling.ORIGINAL && it.name == op.get(SAMPLING) }
            } else ProCloneSampling.ORIGINAL
            val kind = if (op.has(OPERATION_KIND)) {
                require(keys == strokeFields + OPERATION_KIND)
                when (op.get(OPERATION_KIND)) {
                    ProCloneOperationKind.HARMONIC_FILL.name -> {
                        require(allowHarmonicFill)
                        ProCloneOperationKind.HARMONIC_FILL
                    }
                    ProCloneOperationKind.SEAMLESS_BLEND.name -> {
                        require(allowSeamlessBlend)
                        ProCloneOperationKind.SEAMLESS_BLEND
                    }
                    else -> throw IllegalArgumentException("Unknown authored repair kind")
                }
            } else {
                val expected = if (aligned) strokeFields + ALIGNMENT_ANCHOR else strokeFields
                require(keys == (if (scoped) expected + SAMPLING else expected))
                ProCloneOperationKind.DONOR
            }
            val id = op.get("id") as String
            require(ProMath.validId(id) && ids.add(id))
            val points = op.getJSONArray("points")
            require(points.length() in 1..ProMaskCoverage.MAX_POINTS_PER_STROKE)
            pointCount += points.length()
            require(pointCount <= ProCloneRecipe.MAX_POINTS)
            val stroke = ProCloneStroke(
                donor = op.getJSONArray("donor").point(),
                destination = ProMaskStroke(List(points.length()) { points.getJSONArray(it).point() },
                    float(op.get("radius")), 255, float(op.get("hardness"))),
                strength = int(op.get("strength"), 1..255),
                alignedDestination = if (aligned) op.getJSONArray(ALIGNMENT_ANCHOR).point() else null
            )
            require(!aligned || stroke.alignedDonorPathFits())
            require(stroke.destination.radius in ProAuthoredClone.MIN_RADIUS..ProAuthoredClone.MAX_RADIUS)
            val footprint = requireNotNull(stroke.donorRegionFor(target))
            require(footprint.pixelCount <= ProAuthoredClone.MAX_PATCH_PIXELS)
            require(kind != ProCloneOperationKind.HARMONIC_FILL ||
                (stroke.offsetX == 0.0 && stroke.offsetY == 0.0 && ProHarmonicFill.supported(footprint)))
            require(kind != ProCloneOperationKind.SEAMLESS_BLEND ||
                ProSeamlessBlend.targetRegion(stroke, target, footprint) != null)
            pixels += footprint.pixelCount
            require(pixels <= ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS)
            val encoded = op.get("argb") as String
            val bytes = footprint.pixelCount * Int.SIZE_BYTES
            require(encoded.length == ((bytes + 2) / 3) * 4)
            val ref = ProCloneDonorRef(target, long(op.get("revision"), 0..MAX_WIRE_REVISION),
                footprint, op.get("sha256") as String)
            Pending(id, stroke, ref, encoded, kind, sampling)
        }
        val hasAlignedClone = pending.any { it.stroke.alignedDestination != null }
        require(version != ALIGNED_CLONE_VERSION || hasAlignedClone)
        val hasStackSampling = pending.any { it.sampling != ProCloneSampling.ORIGINAL }
        require(version != STACK_SAMPLING_VERSION || hasStackSampling)
        return Prepared(
            decodeBlock = {
                ProAuthoredClone(source, ProCloneRecipe(pending.map { op ->
                    val bytes = Base64.decode(op.argb, Base64.NO_WRAP)
                    require(bytes.size == op.ref.region.pixelCount * Int.SIZE_BYTES &&
                        Base64.encodeToString(bytes, Base64.NO_WRAP) == op.argb)
                    val pixelsOut = IntArray(op.ref.region.pixelCount)
                    ByteBuffer.wrap(bytes).asIntBuffer().get(pixelsOut)
                    val patch = requireNotNull(ProCloneDonorPatch.restore(op.ref, pixelsOut))
                    ProCloneOperation(op.id, op.stroke, patch, op.kind, op.sampling)
                }))
            }, donorPixels = pixels, operationIds = ids.toSet(), target = target,
            hasHarmonicFill = pending.any { it.kind == ProCloneOperationKind.HARMONIC_FILL },
            hasSeamlessBlend = pending.any { it.kind == ProCloneOperationKind.SEAMLESS_BLEND },
            hasAlignedClone = hasAlignedClone, hasStackSampling = hasStackSampling
        )
    }

    private const val MAX_WIRE_REVISION = 9_007_199_254_740_991L

    private fun ProMaskPoint.encode() = JSONArray().put(x.toRawBits()).put(y.toRawBits())

    private fun JSONArray.point(): ProMaskPoint {
        require(length() == 2)
        return ProMaskPoint(float(get(0)), float(get(1)))
    }

    private fun float(value: Any): Float =
        Float.fromBits(int(value, Int.MIN_VALUE..Int.MAX_VALUE)).also { require(it.isFinite()) }

    private fun int(value: Any, range: IntRange): Int =
        long(value, range.first.toLong()..range.last.toLong()).toInt()

    private fun long(value: Any, range: LongRange): Long {
        val number = value as Number
        val exact = number.toLong()
        require(exact in range && number.toDouble() == exact.toDouble())
        return exact
    }
}
