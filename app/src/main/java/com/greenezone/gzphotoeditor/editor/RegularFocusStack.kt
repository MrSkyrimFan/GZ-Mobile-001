package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs
import kotlin.math.pow

internal const val MAX_FOCUS_EXPOSURE_QUARTERS = 8

internal fun focusExposureGain(quarterStops: Int): Float = 2.0.pow(quarterStops / 4.0).toFloat()

/** Row-bounded focus stacking over an aligned, consistently developed linear image grid. */
internal object RegularFocusStack {
    const val MAX_SIDE = 8_192
    const val MAX_PIXELS = 12_000_000L
    const val MAX_SOURCES = 7
    const val MAX_MANUAL_REGIONS = 2

    private const val RGB_LIMIT = 64f
    private const val ALPHA_TOLERANCE = 1f / 256f
    private const val MIN_VISIBLE_ALPHA = 1f / 16f
    private const val MIN_FOCUS = 0.02f
    private const val FOCUS_MARGIN = 0.12f
    private const val CONTENT_ABSOLUTE = 0.06f
    private const val CONTENT_RELATIVE = 0.15f

    enum class Space(internal val redY: Float, internal val greenY: Float, internal val blueY: Float) {
        LINEAR_SRGB(.2126f, .7152f, .0722f),
        LINEAR_DISPLAY_P3(.22897456f, .69173852f, .07928691f)
    }

    data class Grid(val width: Int, val height: Int, val space: Space) {
        init {
            require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && width.toLong() * height <= MAX_PIXELS) {
                "The aligned focus stack exceeds its image bounds."
            }
        }
    }

    /** Maps oriented source pixel centers to aligned output pixel centers, in pixels. */
    data class Alignment(
        val xx: Double, val xy: Double, val tx: Double,
        val yx: Double, val yy: Double, val ty: Double
    ) {
        init {
            require(listOf(xx, xy, yx, yy).all { it.isFinite() && abs(it) <= 1_024.0 } &&
                listOf(tx, ty).all { it.isFinite() && abs(it) <= 1_000_000.0 } &&
                abs(xx * yy - xy * yx) > 1e-12) { "The focus source alignment is invalid." }
        }

        companion object {
            val IDENTITY = Alignment(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        }
    }

    /** Identity of the exact original bytes. Adapters verify this before supplying aligned reads. */
    data class SourceIdentity(val sha256: String, val byteLength: Long, val width: Int, val height: Int) {
        init {
            require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' } &&
                byteLength > 0L && width > 0 && height > 0) { "The focus source identity is invalid." }
        }
    }

    data class Source(
        val identity: SourceIdentity,
        val sourceToGrid: Alignment,
        val exposureQuarterStops: Int = 0
    ) {
        init {
            require(exposureQuarterStops in -MAX_FOCUS_EXPOSURE_QUARTERS..MAX_FOCUS_EXPOSURE_QUARTERS)
        }
    }

    /**
     * Fill every RGBA sample in the borrowed row from the verified source.
     * RGB is straight, signed linear working-space data. Coverage alpha is in [0,1].
     * The source adapter supplies resampling and consistent white balance.
     */
    fun interface Rows {
        fun read(y: Int, rgba: FloatArray, checkActive: () -> Unit)
    }

    data class Image(val source: Source, val grid: Grid, val rows: Rows)

    enum class Decision {
        SHARPEST,
        LOW_TEXTURE_REFERENCE,
        AMBIGUOUS_REFERENCE,
        COVERAGE_CONFLICT_REFERENCE,
        CONTENT_CONFLICT_REFERENCE,
        MANUAL
    }

    /** Half-open bounds in the common, aligned output pixel coordinates. */
    data class Region(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        init {
            require(left >= 0 && top >= 0 && right > left && bottom > top) { "Invalid focus region." }
        }

        fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
    }

    /** The ID follows a region through edits. List order determines overlap precedence. */
    data class ManualRegion(val sourceSha256: String, val region: Region, val id: Int = 1) {
        init {
            require(id in 1..MAX_MANUAL_REGIONS) { "Invalid manual focus region identity." }
        }
    }

    class Lineage internal constructor(
        val grid: Grid,
        sources: List<Source>,
        val referenceIndex: Int,
        manualRegions: List<ManualRegion>
    ) {
        val sources: List<Source> = Collections.unmodifiableList(sources.toList())
        val manualRegions: List<ManualRegion> = Collections.unmodifiableList(manualRegions.toList())
    }

    class Summary internal constructor(val lineage: Lineage, private val counts: IntArray) {
        fun count(decision: Decision): Int = counts[decision.ordinal]
    }

    /**
     * Each output pixel copies all four straight channels from one source. Decisions and indices
     * refer to that same pixel. The sink must copy borrowed rows if it needs to retain them and
     * publish its stage only after mergeRows returns successfully.
     */
    class Plan internal constructor(
        val lineage: Lineage, private val images: List<Image>, private val manualSources: IntArray
    ) {
        fun mergeRows(
            checkActive: () -> Unit = {},
            writeRow: (y: Int, rgba: FloatArray, decisions: Array<Decision>, sourceIndices: IntArray) -> Unit
        ): Summary {
            checkActive()
            val (width, height) = lineage.grid
            val frames = images.map(::Frame)
            val reference = lineage.referenceIndex
            val output = FloatArray(width * 4)
            val decisions = Array(width) { Decision.LOW_TEXTURE_REFERENCE }
            val indices = IntArray(width)
            val counts = IntArray(Decision.entries.size)
            for (y in 0 until height) {
                for (frame in frames) frame.prepare(y, checkActive)
                for (x in 0 until width) {
                    if (x % 128 == 0) checkActive()
                    val offset = x * 4
                    val manualIndex = manualSourceAt(lineage.manualRegions, manualSources, x, y)
                    val decision = if (manualIndex >= 0) {
                        require(frames[manualIndex].pixels(y)[offset + 3] == 1f) {
                            "The selected focus source has incomplete coverage in the manual region."
                        }
                        indices[x] = manualIndex
                        Decision.MANUAL
                    } else {
                        choose(frames, reference, x, y, indices)
                    }
                    frames[indices[x]].pixels(y).copyInto(output, offset, offset, offset + 4)
                    decisions[x] = decision
                    counts[decision.ordinal]++
                }
                checkActive()
                writeRow(y, output, decisions, indices)
            }
            checkActive()
            return Summary(lineage, counts)
        }
    }

    fun plan(images: List<Image>, referenceSha256: String, manualRegion: ManualRegion? = null): Plan =
        plan(images, referenceSha256, listOfNotNull(manualRegion))

    fun plan(images: List<Image>, referenceSha256: String, manualRegions: List<ManualRegion>): Plan {
        require(images.size in 2..MAX_SOURCES) { "Use two to seven focus sources." }
        val grid = images.first().grid
        require(images.all { it.grid == grid }) { "Focus sources must share a grid and linear color space." }
        val ordered = images.sortedBy { it.source.identity.sha256 }
        val hashes = ordered.map { it.source.identity.sha256 }
        val referenceIndex = hashes.indexOf(referenceSha256)
        require(hashes.distinct().size == images.size && referenceIndex >= 0) { "Focus sources or reference are invalid." }
        require(ordered[referenceIndex].source.exposureQuarterStops == 0) {
            "The focus reference defines zero exposure correction."
        }
        val lineage = Lineage(grid, ordered.map(Image::source), referenceIndex, manualRegions)
        val manualSources = validateManualSources(lineage.manualRegions, hashes, grid.width, grid.height)
        return Plan(lineage, ordered, manualSources)
    }

    fun validateManualSources(regions: List<ManualRegion>, hashes: List<String>, width: Int, height: Int): IntArray {
        require(regions.size <= MAX_MANUAL_REGIONS && regions.map(ManualRegion::id).distinct().size == regions.size) {
            "Invalid manual focus region identities."
        }
        return IntArray(regions.size) { index ->
            val manual = regions[index]
            val source = hashes.indexOf(manual.sourceSha256)
            require(source >= 0 && manual.region.right <= width && manual.region.bottom <= height) {
                "The manual focus region or its source is outside the aligned work."
            }
            source
        }
    }

    /** A later region takes precedence wherever two half-open regions overlap. */
    fun manualSourceAt(regions: List<ManualRegion>, sources: IntArray, x: Int, y: Int): Int {
        for (index in regions.lastIndex downTo 0) {
            if (regions[index].region.contains(x, y)) return sources[index]
        }
        return -1
    }

    private fun choose(frames: List<Frame>, reference: Int, x: Int, y: Int, selected: IntArray): Decision {
        selected[x] = reference
        var lowestAlpha = 1f
        var highestAlpha = 0f
        var highestScore = -1f
        var secondScore = -1f
        var sharpest = -1
        for (i in frames.indices) {
            val frame = frames[i]
            val alpha = frame.pixels(y)[x * 4 + 3]
            lowestAlpha = minOf(lowestAlpha, alpha)
            highestAlpha = maxOf(highestAlpha, alpha)
            val focus = frame.score(x, y)
            if (focus > highestScore) {
                secondScore = highestScore
                highestScore = focus
                sharpest = i
            } else if (focus > secondScore) {
                secondScore = focus
            }
        }
        if (highestAlpha - lowestAlpha > ALPHA_TOLERANCE) return Decision.COVERAGE_CONFLICT_REFERENCE
        if (highestScore < MIN_FOCUS) return Decision.LOW_TEXTURE_REFERENCE
        if (secondScore < 0f) return Decision.COVERAGE_CONFLICT_REFERENCE
        if (highestScore - secondScore <= maxOf(MIN_FOCUS, highestScore * FOCUS_MARGIN)) {
            return Decision.AMBIGUOUS_REFERENCE
        }
        if (sharpest != reference) {
            if (frames[reference].score(x, y).isNaN()) return Decision.COVERAGE_CONFLICT_REFERENCE
            val candidate = frames[sharpest].meanLuma(x, y)
            val baseline = frames[reference].meanLuma(x, y)
            if (abs(candidate - baseline) > CONTENT_ABSOLUTE + CONTENT_RELATIVE * maxOf(abs(candidate), abs(baseline))) {
                return Decision.CONTENT_CONFLICT_REFERENCE
            }
        }
        selected[x] = sharpest
        return Decision.SHARPEST
    }

    private class Scanline(width: Int) {
        val rgba = FloatArray(width * 4)
        val luma = FloatArray(width)
        val smooth = FloatArray(width)
    }

    private class Frame(private val image: Image) {
        private val width = image.grid.width
        private val height = image.grid.height
        private val exposure = focusExposureGain(image.source.exposureQuarterStops)
        private val pixels = Array(5) { Scanline(width) }
        private val horizontalScores = Array(3) { FloatArray(width) }
        private val response = FloatArray(width)
        private var loadedThrough = -1
        private var scoredThrough = -1

        fun pixels(y: Int): FloatArray = row(y).rgba

        fun prepare(y: Int, checkActive: () -> Unit) {
            while (loadedThrough < minOf(y + 2, height - 1)) {
                load(++loadedThrough, checkActive)
            }
            while (scoredThrough < minOf(y + 1, height - 1)) {
                measure(++scoredThrough, checkActive)
            }
        }

        fun meanLuma(x: Int, y: Int): Float =
            (row(y - 1).smooth[x] + 2f * row(y).smooth[x] + row(y + 1).smooth[x]) * .25f

        fun score(x: Int, y: Int): Float =
            (scores(y - 1)[x] + scores(y)[x] + scores(y + 1)[x]) / 9f

        private fun row(y: Int) = pixels[y.coerceIn(0, height - 1) % pixels.size]
        private fun scores(y: Int) = horizontalScores[y.coerceIn(0, height - 1) % horizontalScores.size]

        private fun load(y: Int, checkActive: () -> Unit) {
            checkActive()
            val line = row(y)
            val samples = line.rgba
            val space = image.grid.space
            samples.fill(Float.NaN)
            image.rows.read(y, samples, checkActive)
            for (x in 0 until width) {
                if (x % 128 == 0) checkActive()
                val i = x * 4
                require(samples[i] in -RGB_LIMIT..RGB_LIMIT && samples[i + 1] in -RGB_LIMIT..RGB_LIMIT &&
                    samples[i + 2] in -RGB_LIMIT..RGB_LIMIT && samples[i + 3] in 0f..1f) {
                    "A linear focus sample is missing or invalid."
                }
                if (exposure != 1f) {
                    samples[i] *= exposure
                    samples[i + 1] *= exposure
                    samples[i + 2] *= exposure
                }
                line.luma[x] = samples[i] * space.redY + samples[i + 1] * space.greenY +
                    samples[i + 2] * space.blueY
            }
            for (x in 0 until width) {
                if (x % 128 == 0) checkActive()
                val left = maxOf(x - 1, 0)
                val right = minOf(x + 1, width - 1)
                line.smooth[x] = (line.luma[left] + 2f * line.luma[x] + line.luma[right]) * .25f
            }
        }

        /** Nayar–Nakagawa modified Laplacian, accumulated over a centered 3×3 window. */
        private fun measure(y: Int, checkActive: () -> Unit) {
            val top = row(y - 1)
            val center = row(y)
            val bottom = row(y + 1)
            for (x in 0 until width) {
                if (x % 128 == 0) checkActive()
                val left = maxOf(x - 1, 0)
                val right = minOf(x + 1, width - 1)
                val index = x * 4 + 3
                val a = top.rgba[index]
                val b = center.rgba[index]
                val c = bottom.rgba[index]
                val d = center.rgba[left * 4 + 3]
                val e = center.rgba[right * 4 + 3]
                val low = minOf(minOf(a, c), minOf(b, minOf(d, e)))
                val high = maxOf(maxOf(a, c), maxOf(b, maxOf(d, e)))
                // Coverage edges and hidden RGB must never look like image sharpness.
                response[x] = if (low < MIN_VISIBLE_ALPHA || high - low > ALPHA_TOLERANCE) Float.NaN else {
                    val twiceCenter = 2f * center.luma[x]
                    abs(twiceCenter - center.luma[left] - center.luma[right]) +
                        abs(twiceCenter - top.luma[x] - bottom.luma[x])
                }
            }
            val output = scores(y)
            for (x in 0 until width) {
                if (x % 128 == 0) checkActive()
                output[x] = response[maxOf(x - 1, 0)] + response[x] + response[minOf(x + 1, width - 1)]
            }
        }
    }
}
