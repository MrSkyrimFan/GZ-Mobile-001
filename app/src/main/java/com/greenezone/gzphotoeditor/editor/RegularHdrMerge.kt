package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs
import kotlin.math.pow

/** Bounded scene-linear fusion of already aligned, opaque exposure brackets. */
internal object RegularHdrMerge {
    const val MAX_SIDE = 8_192
    const val MAX_PIXELS = 12_000_000L
    const val MAX_EXPOSURES = 7
    const val MAX_STOP_SPAN = 12.0

    private const val MAX_ABS_STOPS = 12.0
    private const val MAX_ABS_CHANNEL = 64f
    private const val SHADOW_FLOOR = 1f / 1_024f
    private const val SHADOW_FULL_WEIGHT = 1f / 16f
    private const val HIGHLIGHT_FULL_WEIGHT = 7f / 8f
    private const val CLIPPED_PEAK = 1f
    private const val MOTION_MIN_WEIGHT = 0.25
    private const val MOTION_ABSOLUTE = 0.01
    private const val MOTION_RELATIVE = 0.10

    enum class Space { LINEAR_SRGB, LINEAR_DISPLAY_P3 }

    enum class MotionProtection(val label: String, val toleranceScale: Double) {
        BALANCED("Balanced", 1.0), STRONG("Strong", .5), OFF("Off", 0.0)
    }

    /** A half-open area in the retained HDR output pixel grid. */
    data class MotionRegion(
        val left: Int, val top: Int, val right: Int, val bottom: Int, val policy: MotionProtection
    ) {
        init { require(left >= 0 && top >= 0 && right > left && bottom > top) }

        fun fits(width: Int, height: Int): Boolean = right <= width && bottom <= height
    }

    fun motionRegionsFit(first: MotionRegion?, second: MotionRegion?, width: Int, height: Int): Boolean =
        first?.fits(width, height) != false && (second == null ||
            (first != null && second.fits(width, height) &&
                (first.right <= second.left || second.right <= first.left ||
                    first.bottom <= second.top || second.bottom <= first.top)))

    data class Grid(val width: Int, val height: Int, val space: Space) {
        init {
            require(width in 1..MAX_SIDE && height in 1..MAX_SIDE &&
                width.toLong() * height <= MAX_PIXELS) { "The aligned HDR grid exceeds its bounds." }
        }
    }

    /** Maps oriented source pixel centers to aligned grid pixel centers, in pixels. */
    data class Alignment(
        val xx: Double, val xy: Double, val tx: Double,
        val yx: Double, val yy: Double, val ty: Double
    ) {
        init {
            require(listOf(xx, xy, yx, yy).all { it.isFinite() && abs(it) <= 1_024.0 } &&
                listOf(tx, ty).all { it.isFinite() && abs(it) <= 1_000_000.0 } &&
                abs(xx * yy - xy * yx) > 1e-12) { "The HDR source alignment is invalid." }
        }

        companion object {
            val IDENTITY = Alignment(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        }
    }

    /** Positive exposure stops double captured linear signal per stop. */
    data class Source(
        val identity: RegularPrecisionSource.Identity,
        val exposureStops: Double,
        val sourceToGrid: Alignment
    )

    /**
     * Supply complete aligned rows from the verified source identity at its recorded exposure.
     * rgb holds signed, linear working-space triples. shadowSignal and peak are in [0,1]
     * in the normalized capture domain before gamut conversion. Peak tracks the brightest
     * captured channel and 1 denotes clipping. Shadow signal must stay at or below peak.
     * These are borrowed buffers. The adapter owns decode, coverage, and resampling.
     */
    fun interface Rows {
        fun read(y: Int, rgb: FloatArray, shadowSignal: FloatArray, peak: FloatArray, checkActive: () -> Unit)
    }

    data class Bracket(val source: Source, val grid: Grid, val rows: Rows)

    enum class Decision {
        WEIGHTED,
        SINGLE_USABLE,
        MOTION_REFERENCE,
        MOTION_ALTERNATE,
        ALL_HIGHLIGHTS_CLIPPED,
        ALL_SHADOWS_UNDEREXPOSED,
        EXPOSURE_GAP
    }

    class Lineage internal constructor(val grid: Grid, sources: List<Source>, val referenceIndex: Int) {
        val sources: List<Source> = Collections.unmodifiableList(sources.toList())
    }

    class Summary internal constructor(val lineage: Lineage, private val counts: IntArray) {
        fun count(decision: Decision): Int = counts[decision.ordinal]
    }

    /**
     * Return only after all rows complete. A throwing reader, sink or cancellation leaves no
     * completion receipt. A destination adopter must publish only after a successful return.
     *
     * Output RGB represents the input zero-stop exposure in the declared linear space.
     * Source indices refer to lineage.sources, or -1 for a weighted result. A sink may
     * consume the row during the call or copy it. The next row reuses these buffers.
     */
    class Plan internal constructor(
        val lineage: Lineage, private val brackets: List<Bracket>, val motionProtection: MotionProtection,
        val motionRegion: MotionRegion?,
        val secondaryMotionRegion: MotionRegion?
    ) {
        fun mergeRows(
            checkActive: () -> Unit = {},
            writeRow: (y: Int, rgb: FloatArray, decisions: Array<Decision>, sourceIndices: IntArray) -> Unit
        ): Summary {
            checkActive()
            val (width, height) = lineage.grid
            val rows = Array(brackets.size) { InputRow(width) }
            val exposureScale = DoubleArray(brackets.size) { 2.0.pow(-brackets[it].source.exposureStops) }
            val stops = DoubleArray(brackets.size) { brackets[it].source.exposureStops }
            val output = FloatArray(width * 3)
            val decisions = Array(width) { Decision.WEIGHTED }
            val sourceIndices = IntArray(width)
            val counts = IntArray(Decision.entries.size)
            val pixel = Pixel(brackets.size, stops, lineage.referenceIndex)

            for (y in 0 until height) {
                for (i in brackets.indices) {
                    checkActive()
                    val row = rows[i]
                    row.rgb.fill(Float.NaN)
                    row.shadow.fill(Float.NaN)
                    row.peak.fill(Float.NaN)
                    brackets[i].rows.read(y, row.rgb, row.shadow, row.peak, checkActive)
                    checkActive()
                }
                val local = motionRegion?.takeIf { y in it.top until it.bottom }
                val second = secondaryMotionRegion?.takeIf { y in it.top until it.bottom }
                for (x in 0 until width) {
                    if (x % 256 == 0) checkActive()
                    pixel.read(rows, x, exposureScale)
                    val policy = when {
                        local != null && x in local.left until local.right -> local.policy
                        second != null && x in second.left until second.right -> second.policy
                        else -> motionProtection
                    }
                    val decision = pixel.decide(policy)
                    pixel.writeTo(output, x)
                    decisions[x] = decision
                    sourceIndices[x] = pixel.selected
                    counts[decision.ordinal]++
                }
                checkActive()
                writeRow(y, output, decisions, sourceIndices)
            }
            checkActive()
            return Summary(lineage, counts)
        }
    }

    /** Source order is canonical, including exposure ties, so arithmetic and fallback are stable. */
    fun plan(
        brackets: List<Bracket>, referenceSha256: String, motionProtection: MotionProtection = MotionProtection.BALANCED,
        motionRegion: MotionRegion? = null, secondaryMotionRegion: MotionRegion? = null
    ): Plan {
        require(brackets.size in 2..MAX_EXPOSURES) { "Use two to seven HDR exposures." }
        val grid = brackets.first().grid
        require(motionRegionsFit(motionRegion, secondaryMotionRegion, grid.width, grid.height)) {
            "Use separate HDR motion areas within the output."
        }
        require(brackets.all { it.grid == grid }) { "HDR exposures must share a grid and linear color space." }
        val hashes = brackets.map { it.source.identity.sha256 }.toSet()
        require(hashes.size == brackets.size && referenceSha256 in hashes) { "HDR sources or reference are invalid." }
        require(brackets.all {
            val stops = it.source.exposureStops
            stops.isFinite() && abs(stops) <= MAX_ABS_STOPS
        }) { "An HDR exposure is outside its supported stop range." }
        val ordered = brackets.sortedWith(compareBy<Bracket> { it.source.exposureStops }
            .thenBy { it.source.identity.sha256 })
        val span = ordered.last().source.exposureStops - ordered.first().source.exposureStops
        require(span > 0.0 && span <= MAX_STOP_SPAN) { "The HDR bracket must contain a valid exposure span." }
        val referenceIndex = ordered.indexOfFirst { it.source.identity.sha256 == referenceSha256 }
        return Plan(Lineage(grid, ordered.map(Bracket::source), referenceIndex), ordered,
            motionProtection, motionRegion, secondaryMotionRegion)
    }

    private class InputRow(width: Int) {
        val rgb = FloatArray(width * 3)
        val shadow = FloatArray(width)
        val peak = FloatArray(width)
    }

    private class Pixel(
        count: Int, private val stops: DoubleArray, private val reference: Int
    ) {
        private val rgb = DoubleArray(count * 3)
        private val weights = DoubleArray(count)
        private var allClipped = false
        private var allDark = false
        private var usable = 0
        private var lastUsable = -1
        var selected = -1
            private set

        fun read(rows: Array<InputRow>, x: Int, exposureScale: DoubleArray) {
            val offset = x * 3
            allClipped = true
            allDark = true
            usable = 0
            selected = -1
            for (i in rows.indices) {
                val shadow = rows[i].shadow[x]
                val peak = rows[i].peak[x]
                require(peak in 0f..1f && shadow in 0f..peak) { "An HDR capture signal is missing or invalid." }
                if (peak < CLIPPED_PEAK) allClipped = false
                if (shadow > SHADOW_FLOOR) allDark = false
                val weight = exposureWeight(shadow, peak)
                weights[i] = weight
                if (weight > 0.0) {
                    usable++
                    lastUsable = i
                }
                for (channel in 0..2) {
                    val value = rows[i].rgb[offset + channel]
                    require(value in -MAX_ABS_CHANNEL..MAX_ABS_CHANNEL) { "A linear HDR sample is missing or invalid." }
                    rgb[i * 3 + channel] = value * exposureScale[i]
                }
            }
        }

        fun decide(motionProtection: MotionProtection): Decision {
            if (usable == 0) return when {
                allClipped -> select(0, Decision.ALL_HIGHLIGHTS_CLIPPED)
                allDark -> select(weights.lastIndex, Decision.ALL_SHADOWS_UNDEREXPOSED)
                else -> select(reference, Decision.EXPOSURE_GAP)
            }
            if (usable == 1) return select(lastUsable, Decision.SINGLE_USABLE)
            if (motionProtection == MotionProtection.OFF) return Decision.WEIGHTED
            val anchor = if (weights[reference] >= MOTION_MIN_WEIGHT) reference else bestSample()
            if (weights[anchor] >= MOTION_MIN_WEIGHT && weights.indices.any {
                it != anchor && weights[it] >= MOTION_MIN_WEIGHT && disagrees(anchor, it, motionProtection)
            }) {
                val decision = if (anchor == reference) Decision.MOTION_REFERENCE else Decision.MOTION_ALTERNATE
                return select(anchor, decision)
            }
            return Decision.WEIGHTED
        }

        private fun select(index: Int, decision: Decision): Decision {
            selected = index
            return decision
        }

        private fun bestSample(): Int {
            var best = 0
            for (i in 1..weights.lastIndex) {
                if (weights[i] > weights[best] || (weights[i] == weights[best] &&
                        abs(stops[i] - stops[reference]) < abs(stops[best] - stops[reference]))) best = i
            }
            return best
        }

        private fun disagrees(a: Int, b: Int, motionProtection: MotionProtection): Boolean {
            for (channel in 0..2) {
                val first = rgb[a * 3 + channel]
                val second = rgb[b * 3 + channel]
                val tolerance = motionProtection.toleranceScale *
                    (MOTION_ABSOLUTE + MOTION_RELATIVE * maxOf(abs(first), abs(second)))
                if (abs(first - second) > tolerance) return true
            }
            return false
        }

        fun writeTo(output: FloatArray, x: Int) {
            val offset = x * 3
            if (selected >= 0) {
                for (channel in 0..2) output[offset + channel] = rgb[selected * 3 + channel].toFloat()
                return
            }
            var total = 0.0
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for (i in weights.indices) {
                val weight = weights[i]
                total += weight
                red += weight * rgb[i * 3]
                green += weight * rgb[i * 3 + 1]
                blue += weight * rgb[i * 3 + 2]
            }
            output[offset] = (red / total).toFloat()
            output[offset + 1] = (green / total).toFloat()
            output[offset + 2] = (blue / total).toFloat()
        }
    }

    private fun exposureWeight(shadow: Float, peak: Float): Double = minOf(
        ((shadow.toDouble() - SHADOW_FLOOR) / (SHADOW_FULL_WEIGHT - SHADOW_FLOOR)).coerceIn(0.0, 1.0),
        ((CLIPPED_PEAK.toDouble() - peak) / (CLIPPED_PEAK - HIGHLIGHT_FULL_WEIGHT)).coerceIn(0.0, 1.0)
    )
}
