package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Bounded linear compositing of an already aligned panorama. */
internal object RegularPanoramaMerge {
    const val MAX_SOURCES = 8
    const val MAX_OUTPUT_SIDE = 8_192
    const val MAX_OUTPUT_PIXELS = 12_000_000L

    private const val MAX_SOURCE_SIDE = 16_384
    private const val MAX_SOURCE_PIXELS = 64_000_000L
    private const val WORLD_LIMIT = 1_000_000.0
    private const val MIN_CORNER_W = 1e-5
    private const val MIN_FEATHER = 1.0 / 1_024.0
    private const val COLOR_LIMIT = 64f

    enum class Space { LINEAR_SRGB, LINEAR_DISPLAY_P3 }

    /** Exact encoded-byte identity and dimensions of the oriented pixels supplied by the adapter. */
    data class SourceIdentity(val sha256: String, val byteLength: Long, val width: Int, val height: Int) {
        init {
            require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' } && byteLength > 0L &&
                width in 1..MAX_SOURCE_SIDE && height in 1..MAX_SOURCE_SIDE &&
                width.toLong() * height <= MAX_SOURCE_PIXELS) { "The panorama source identity is invalid." }
        }
    }

    /** Source edge coordinates to world edge coordinates. Source pixel (x,y) is centered at (x+.5,y+.5). */
    data class Transform(
        val xx: Double, val xy: Double, val tx: Double,
        val yx: Double, val yy: Double, val ty: Double,
        val px: Double = 0.0, val py: Double = 0.0
    ) {
        init {
            require(listOf(xx, xy, yx, yy).all { it.isFinite() && abs(it) <= 4_096.0 } &&
                listOf(tx, ty).all { it.isFinite() && abs(it) <= WORLD_LIMIT } &&
                listOf(px, py).all { it.isFinite() && abs(it) <= 16.0 }) {
                "The panorama transform has invalid coefficients."
            }
        }
    }

    data class Contribution(
        val source: SourceIdentity,
        val sourceToWorld: Transform,
        val strength: Double = 1.0
    ) {
        init {
            require(strength in (1.0 / 16.0)..16.0) { "The panorama source strength is out of range." }
        }
    }

    /**
     * Read one oriented, verified source pixel into the borrowed RGBA buffer.
     * RGB is straight linear in the declared space, and alpha is coverage in [0,1].
     * Reads can be nonsequential. Adapters own their decoded storage and must bind
     * the supplied pixels to the exact source identity before starting.
     */
    fun interface Pixels {
        fun read(x: Int, y: Int, rgba: FloatArray, checkActive: () -> Unit)
    }

    data class Image(val contribution: Contribution, val space: Space, val pixels: Pixels)

    data class Footprint(val left: Double, val top: Double, val right: Double, val bottom: Double)

    data class Bounds(val left: Int, val top: Int, val width: Int, val height: Int)

    data class MeasuredContribution(val input: Contribution, val footprint: Footprint)

    internal data class PairSeam(
        val horizontal: Boolean, val laterSha256: String, val percent: Int, val earlierSha256: String? = null
    )

    private class MeasuredSeam(
        val pair: PairSeam, val exclusiveOverlap: Array<Footprint>, val laterIndex: Int,
        val center: Double, val halfFeather: Double
    ) {
        fun laterWeight(x: Double, y: Double): Double? {
            if (exclusiveOverlap.none { x >= it.left && x < it.right && y >= it.top && y < it.bottom }) return null
            val coordinate = if (pair.horizontal) x else y
            if (halfFeather == 0.0) return if (coordinate < center) 0.0 else 1.0
            return ((coordinate - center + halfFeather) / (2 * halfFeather)).coerceIn(0.0, 1.0)
        }
    }

    class Lineage internal constructor(
        val bounds: Bounds,
        val space: Space,
        val featherPixels: Double,
        contributions: List<MeasuredContribution>,
        seams: List<PairSeam> = emptyList()
    ) {
        internal val seams: List<PairSeam> = Collections.unmodifiableList(seams.toList())
        val contributions: List<MeasuredContribution> = Collections.unmodifiableList(contributions.toList())
    }

    class Summary internal constructor(
        val lineage: Lineage,
        val uncoveredPixels: Int,
        val overlapPixels: Int,
        private val sourceHits: IntArray
    ) {
        fun contributingPixels(sourceIndex: Int): Int = sourceHits[sourceIndex]
    }

    /**
     * Output uses straight RGBA. Indices refer to the source with greatest effective
     * weight (canonical SHA order breaks ties), or -1 in gaps. Buffers are reused.
     * A failed or canceled render yields no receipt. Publish a destination stage
     * only after this method has successfully returned.
     */
    class Plan private constructor(
        val lineage: Lineage, private val placements: List<Placement>, private val seams: List<MeasuredSeam>
    ) {
        fun compositeRows(
            checkActive: () -> Unit = {},
            write: (y: Int, rgba: FloatArray, dominantSource: IntArray, contributorCount: IntArray) -> Unit
        ): Summary {
            checkActive()
            val bounds = lineage.bounds
            val output = FloatArray(bounds.width * 4)
            val dominant = IntArray(bounds.width)
            val count = IntArray(bounds.width)
            val sourceHits = IntArray(placements.size)
            val rgba = FloatArray(4)
            val local = DoubleArray(2)
            val sample = Sample()
            var uncovered = 0
            var overlap = 0
            for (y in 0 until bounds.height) {
                val worldY = bounds.top + y + .5
                for (x in 0 until bounds.width) {
                    if (x % 128 == 0) checkActive()
                    val worldX = bounds.left + x + .5
                    var red = 0.0
                    var green = 0.0
                    var blue = 0.0
                    var maxAlpha = 0.0
                    var weight = 0.0
                    var best = 0.0
                    var selected = -1
                    var sources = 0
                    var laterWeight: Double? = null
                    var laterIndex = -1
                    for (seam in seams) {
                        laterWeight = seam.laterWeight(worldX, worldY) ?: continue
                        laterIndex = seam.laterIndex
                        break
                    }
                    for (i in placements.indices) {
                        val sourcePriority = placements[i].sample(
                            worldX, worldY, lineage.featherPixels, local, rgba, sample, checkActive
                        )
                        if (sourcePriority <= 0.0) continue
                        maxAlpha = maxOf(maxAlpha, sample.alpha)
                        sources++
                        val priority = if (laterWeight == null) sourcePriority
                            else if (i == laterIndex) laterWeight else 1.0 - laterWeight
                        if (priority <= 0.0) continue
                        sourceHits[i]++
                        val effective = priority * sample.alpha
                        red += priority * sample.red
                        green += priority * sample.green
                        blue += priority * sample.blue
                        weight += effective
                        if (effective > best) {
                            best = effective
                            selected = i
                        }
                    }
                    val offset = x * 4
                    if (sources == 0) {
                        uncovered++
                        output.fill(0f, offset, offset + 4)
                    } else {
                        check(weight > 0.0) { "A manual panorama seam requires opaque overlap." }
                        if (sources > 1) overlap++
                        output[offset] = (red / weight).toFloat()
                        output[offset + 1] = (green / weight).toFloat()
                        output[offset + 2] = (blue / weight).toFloat()
                        // These are observations of one scene. An opaque source keeps full coverage.
                        output[offset + 3] = maxAlpha.coerceIn(0.0, 1.0).toFloat()
                    }
                    dominant[x] = selected
                    count[x] = sources
                }
                checkActive()
                write(y, output, dominant, count)
            }
            checkActive()
            require(uncovered < bounds.width * bounds.height) { "The panorama has no visible coverage." }
            return Summary(lineage, uncovered, overlap, sourceHits)
        }

        companion object {
            internal fun prepare(
                images: List<Image>, featherPixels: Double, seams: List<PairSeam> = emptyList()
            ): Plan {
                require(images.size in 2..MAX_SOURCES) { "Use two to eight panorama sources." }
                require(featherPixels in 0.0..4_096.0) { "The panorama feather distance is out of range." }
                val space = images.first().space
                require(images.all { it.space == space }) { "Panorama sources must share a linear color space." }
                val ordered = images.sortedBy { it.contribution.source.sha256 }
                require(ordered.map { it.contribution.source.sha256 }.toSet().size == ordered.size) {
                    "The panorama source identities must be distinct."
                }
                val placements = ordered.map { image -> Placement(image, measureGeometry(image.contribution)) }
                val bounds = measureBounds(placements.map { it.footprint })
                val measured = placements.map { MeasuredContribution(it.image.contribution, it.footprint) }
                require(seams.size < images.size && seams.map { it.earlierSha256 to it.laterSha256 }.distinct().size == seams.size)
                val measuredSeams = seams.map { pair -> measureSeam(placements, pair, featherPixels) }
                return Plan(Lineage(bounds, space, featherPixels, measured, seams),
                    placements, measuredSeams)
            }

            private fun measureSeam(placements: List<Placement>, pair: PairSeam, feather: Double): MeasuredSeam {
                require((placements.size == 2 || pair.earlierSha256 != null) && pair.percent in 0..100)
                val later = placements.indexOfFirst { it.image.contribution.source.sha256 == pair.laterSha256 }
                val earlier = if (pair.earlierSha256 == null) 1 - later
                    else placements.indexOfFirst { it.image.contribution.source.sha256 == pair.earlierSha256 }
                require(later in placements.indices && earlier in placements.indices && earlier != later) {
                    "A manual seam shot changed."
                }
                require(listOf(earlier, later).all {
                    val transform = placements[it].image.contribution.sourceToWorld
                    transform == Transform(1.0, 0.0, transform.tx, 0.0, 1.0, transform.ty)
                }) { "A manual seam requires two translated shots." }
                val first = placements[earlier].footprint
                val second = placements[later].footprint
                val overlap = Footprint(maxOf(first.left, second.left), maxOf(first.top, second.top),
                    minOf(first.right, second.right), minOf(first.bottom, second.bottom))
                require(overlap.right > overlap.left && overlap.bottom > overlap.top) { "The two shots do not overlap." }
                // Preserve automatic weights wherever another shot can cover the selected overlap.
                var exclusive = listOf(overlap)
                for (index in placements.indices) {
                    if (index != earlier && index != later) {
                        exclusive = exclusive.flatMap { it.excluding(placements[index].footprint) }
                    }
                }
                require(exclusive.singleOrNull() == overlap || exclusive.any {
                    ceil(it.left - .5) < ceil(it.right - .5) && ceil(it.top - .5) < ceil(it.bottom - .5)
                }) { "These two shots have no overlap pixels without another shot." }
                val low = if (pair.horizontal) overlap.left else overlap.top
                val high = if (pair.horizontal) overlap.right else overlap.bottom
                val center = low + (high - low) * pair.percent / 100.0
                return MeasuredSeam(pair, exclusive.toTypedArray(), later, center,
                    minOf(feather / 2, center - low, high - center))
            }

            private fun Footprint.excluding(covered: Footprint): List<Footprint> {
                val sharedLeft = maxOf(left, covered.left)
                val sharedTop = maxOf(top, covered.top)
                val sharedRight = minOf(right, covered.right)
                val sharedBottom = minOf(bottom, covered.bottom)
                if (sharedLeft >= sharedRight || sharedTop >= sharedBottom) return listOf(this)
                return buildList {
                    if (top < sharedTop) add(Footprint(left, top, right, sharedTop))
                    if (sharedBottom < bottom) add(Footprint(left, sharedBottom, right, bottom))
                    if (left < sharedLeft) add(Footprint(left, sharedTop, sharedLeft, sharedBottom))
                    if (sharedRight < right) add(Footprint(sharedRight, sharedTop, right, sharedBottom))
                }
            }
        }
    }

    /**
     * Measure the union of projected source edge rectangles. Raster coverage is
     * evaluated at destination pixel centers, with edge-clamped bilinear samples
     * inside each footprint. Concave union gaps remain transparent.
     */
    fun plan(images: List<Image>, featherPixels: Double = 32.0): Plan = Plan.prepare(images, featherPixels)

    internal fun planPairWithSeam(images: List<Image>, featherPixels: Double, seam: PairSeam): Plan =
        planWithSeams(images, featherPixels, listOf(seam))

    internal fun planWithSeams(images: List<Image>, featherPixels: Double, seams: List<PairSeam>): Plan =
        Plan.prepare(images, featherPixels, seams)

    private class Sample {
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        var alpha = 0.0

        fun reset() {
            red = 0.0
            green = 0.0
            blue = 0.0
            alpha = 0.0
        }
    }

    internal class SourceGeometry(
        val width: Int, val height: Int, val footprint: Footprint, private val inverse: DoubleArray
    ) {
        /** The same edge-coordinate coverage test is used for sampling and native receipt validation. */
        fun locate(worldX: Double, worldY: Double, local: DoubleArray): Boolean {
            if (worldX < footprint.left || worldX > footprint.right || worldY < footprint.top ||
                worldY > footprint.bottom) return false
            val w = inverse[6] * worldX + inverse[7] * worldY + inverse[8]
            if (abs(w) <= 1e-14) return false
            val x = (inverse[0] * worldX + inverse[1] * worldY + inverse[2]) / w
            val y = (inverse[3] * worldX + inverse[4] * worldY + inverse[5]) / w
            if (x < 0.0 || x >= width || y < 0.0 || y >= height) return false
            local[0] = x
            local[1] = y
            return true
        }
    }

    private class Placement(val image: Image, private val geometry: SourceGeometry) {
        val footprint: Footprint get() = geometry.footprint

        fun sample(
            worldX: Double, worldY: Double, feather: Double, local: DoubleArray,
            rgba: FloatArray, out: Sample, checkActive: () -> Unit
        ): Double {
            if (!geometry.locate(worldX, worldY, local)) return 0.0
            val (x, y) = local
            val width = geometry.width
            val height = geometry.height
            val u = (x - .5).coerceIn(0.0, width - 1.0)
            val v = (y - .5).coerceIn(0.0, height - 1.0)
            val x0 = u.toInt()
            val y0 = v.toInt()
            val fx = u - x0
            val fy = v - y0
            out.reset()
            collect(x0, y0, (1.0 - fx) * (1.0 - fy), rgba, out, checkActive)
            if (fx > 0.0) collect(x0 + 1, y0, fx * (1.0 - fy), rgba, out, checkActive)
            if (fy > 0.0) collect(x0, y0 + 1, (1.0 - fx) * fy, rgba, out, checkActive)
            if (fx > 0.0 && fy > 0.0) collect(x0 + 1, y0 + 1, fx * fy, rgba, out, checkActive)
            if (out.alpha <= 0.0) return 0.0
            val edge = minOf(minOf(x, width - x), minOf(y, height - y))
            val ramp = if (feather == 0.0) 1.0 else (edge / feather).coerceIn(MIN_FEATHER, 1.0)
            return image.contribution.strength * ramp
        }

        private fun collect(
            x: Int, y: Int, weight: Double, rgba: FloatArray, sum: Sample, checkActive: () -> Unit
        ) {
            rgba.fill(Float.NaN)
            image.pixels.read(x, y, rgba, checkActive)
            require(rgba[0] in -COLOR_LIMIT..COLOR_LIMIT && rgba[1] in -COLOR_LIMIT..COLOR_LIMIT &&
                rgba[2] in -COLOR_LIMIT..COLOR_LIMIT && rgba[3] in 0f..1f) {
                "A linear panorama sample is missing or invalid."
            }
            val coverage = weight * rgba[3]
            sum.red += coverage * rgba[0]
            sum.green += coverage * rgba[1]
            sum.blue += coverage * rgba[2]
            sum.alpha += coverage
        }
    }

    internal fun measureGeometry(input: Contribution): SourceGeometry {
        val h = input.sourceToWorld
        val inverse = invert(h)
        val width = input.source.width.toDouble()
        val height = input.source.height.toDouble()
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for ((x, y) in listOf(0.0 to 0.0, width to 0.0, 0.0 to height, width to height)) {
            val w = h.px * x + h.py * y + 1.0
            require(w >= MIN_CORNER_W) { "A panorama transform reaches or crosses the projective horizon." }
            val vx = (h.xx * x + h.xy * y + h.tx) / w
            val vy = (h.yx * x + h.yy * y + h.ty) / w
            require(vx in -WORLD_LIMIT..WORLD_LIMIT && vy in -WORLD_LIMIT..WORLD_LIMIT) {
                "A panorama source projects outside the supported coordinate range."
            }
            left = minOf(left, vx)
            top = minOf(top, vy)
            right = maxOf(right, vx)
            bottom = maxOf(bottom, vy)
        }
        require(left < right && top < bottom) { "A panorama source has no measurable area." }
        return SourceGeometry(input.source.width, input.source.height, Footprint(left, top, right, bottom), inverse)
    }

    internal fun measureBounds(footprints: List<Footprint>): Bounds {
        val left = floor(footprints.minOf { it.left }).toInt()
        val top = floor(footprints.minOf { it.top }).toInt()
        val right = ceil(footprints.maxOf { it.right }).toInt()
        val bottom = ceil(footprints.maxOf { it.bottom }).toInt()
        val width = right - left
        val height = bottom - top
        require(width in 1..MAX_OUTPUT_SIDE && height in 1..MAX_OUTPUT_SIDE &&
            width.toLong() * height <= MAX_OUTPUT_PIXELS) { "The measured panorama exceeds its output bounds." }
        return Bounds(left, top, width, height)
    }

    /** Adjugate coefficients are sufficient for homogeneous inverse sampling. */
    private fun invert(h: Transform): DoubleArray {
        val a = h.xx
        val b = h.xy
        val c = h.tx
        val d = h.yx
        val e = h.yy
        val f = h.ty
        val g = h.px
        val k = h.py
        val adjugate = doubleArrayOf(
            e - f * k, c * k - b, b * f - c * e,
            f * g - d, a - c * g, c * d - a * f,
            d * k - e * g, b * g - a * k, a * e - b * d
        )
        val first = a * adjugate[0]
        val second = b * adjugate[3]
        val third = c * adjugate[6]
        val scale = abs(first) + abs(second) + abs(third)
        require(scale > 0.0 && abs(first + second + third) > maxOf(scale * 1e-12, 1e-12)) {
            "A panorama transform is singular or ill-conditioned."
        }
        val normalization = adjugate.maxOf { abs(it) }
        return DoubleArray(adjugate.size) { adjugate[it] / normalization }
    }
}
