package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/** Native planar panorama with exact ordered shot placement and straight linear coverage. */
internal class RegularPanoramaSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    val recipe: Recipe,
    val uncoveredPixels: Int,
    val overlapPixels: Int,
    private val rgba: FloatArray
) : RegularDevelopSource {
    override val format: RegularPrecisionFormat = RegularPrecisionFormat.PANORAMA_FLOAT

    enum class Direction(val code: Int) { HORIZONTAL(0), VERTICAL(1) }

    data class Position(val x: Int, val y: Int)
    data class Input(
        val uri: String, val identity: RegularPrecisionSource.Identity, val position: Position,
        val format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
        val sourceColorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
        val turnDegrees: Int = 0
    ) {
        fun matches(source: RegularDevelopSource): Boolean =
            identity == source.identity && format == source.format && sourceColorSpace == source.inputWorkingProfile()?.space

        internal fun contribution(): RegularPanoramaMerge.Contribution {
            val (x, y) = position
            val transform = if (turnDegrees == 0) {
                RegularPanoramaMerge.Transform(1.0, 0.0, x.toDouble(), 0.0, 1.0, y.toDouble())
            } else {
                val radians = StrictMath.toRadians(turnDegrees.toDouble())
                val cos = StrictMath.cos(radians)
                val sin = StrictMath.sin(radians)
                val halfWidth = identity.width / 2.0
                val halfHeight = identity.height / 2.0
                // Rotation retains the oriented source's center in world edge coordinates.
                RegularPanoramaMerge.Transform(cos, -sin, x + halfWidth - cos * halfWidth + sin * halfHeight,
                    sin, cos, y + halfHeight - sin * halfWidth - cos * halfHeight)
            }
            return RegularPanoramaMerge.Contribution(identity.panoramaIdentity(), transform)
        }
    }

    class Recipe(
        val direction: Direction, val overlapGuide: Int, val bounds: RegularPanoramaMerge.Bounds,
        val feather: Int, inputs: List<Input>, val seamPercent: Int? = null, val seamPair: Int? = null,
        additionalSeams: Map<Int, Int> = emptyMap()
    ) {
        val inputs: List<Input> = Collections.unmodifiableList(inputs.toList())
        private val additionalSeams = Collections.unmodifiableMap(additionalSeams.toSortedMap())
        internal val turnDegrees: Int get() = inputs.getOrNull(1)?.turnDegrees ?: 0

        internal fun canTurnShot(): Boolean = inputs.size == 2 && seamPositions().isEmpty()

        internal fun seamPositions(): Map<Int, Int> {
            val position = seamPercent
            require(seamPair == null || (inputs.size > 2 && position != null && seamPair in 0 until inputs.lastIndex))
            if (position == null) {
                require(additionalSeams.isEmpty())
                return emptyMap()
            }
            require(inputs.none { it.turnDegrees != 0 }) { "A manual seam requires two translated shots." }
            require(position in 0..100 && (inputs.size == 2 || seamPair != null)) {
                "Set a seam within the overlap of two shots."
            }
            val first = seamPair ?: 0
            require(first !in additionalSeams &&
                additionalSeams.all { (pair, percent) -> pair in 0 until inputs.lastIndex && percent in 0..100 })
            return (additionalSeams + (first to position)).toSortedMap()
        }

        internal fun seams(): List<RegularPanoramaMerge.PairSeam> =
            seamPositions().map { (first, position) ->
                RegularPanoramaMerge.PairSeam(direction == Direction.HORIZONTAL,
                    inputs[first + 1].identity.sha256, position, inputs[first].identity.sha256.takeIf { inputs.size > 2 })
            }

        internal constructor(
            direction: Direction, overlapGuide: Int, bounds: RegularPanoramaMerge.Bounds,
            feather: Int, inputs: List<Input>, seamPositions: Map<Int, Int>
        ) : this(direction, overlapGuide, bounds, feather, inputs,
            seamPositions.minByOrNull { it.key }?.value,
            seamPositions.keys.minOrNull()?.takeIf { inputs.size > 2 || it != 0 },
            seamPositions - (seamPositions.keys.minOrNull() ?: 0))
    }

    fun copyRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        val samples = identity.width * 4
        require(y in 0 until identity.height && destination.size >= samples)
        checkActive()
        rgba.copyInto(destination, 0, y * samples, (y + 1) * samples)
    }

    /** Move source locations while keeping exact alignment, overlap and transparent coverage. */
    fun writeWithOriginalLocations(destination: OutputStream, locations: List<String>, checkActive: () -> Unit = {}) {
        checkActive()
        require(locations.size == recipe.inputs.size && locations.distinct().size == locations.size)
        val rebound = Recipe(recipe.direction, recipe.overlapGuide, recipe.bounds, recipe.feather,
            recipe.inputs.zip(locations) { input, location -> input.copy(uri = location) },
            recipe.seamPositions())
        validate(rebound)
        val out = DataOutputStream(destination)
        writeHeader(out, rebound, checkActive)
        val bits = ByteBuffer.allocate(identity.width * PIXEL_BYTES)
        for (y in 0 until identity.height) {
            checkActive()
            bits.clear()
            val start = y * identity.width * 4
            for (at in start until start + identity.width * 4) bits.putInt(rgba[at].toRawBits())
            out.write(bits.array())
        }
        out.writeInt(uncoveredPixels)
        out.writeInt(overlapPixels)
        checkActive()
        out.flush()
    }

    override fun linearRows(colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit): RegularLinearRows =
        RegularLinearRows(true) { y, row ->
            copyRow(y, row, checkActive)
            convertLinearWorkingRgbRow(row, 4, PrecisionTiff16.ColorSpace.SRGB, colorSpace, checkActive)
        }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy {
        require(maxEdge >= 1 && exposureEv.isFinite() && exposureEv in -2f..2f)
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(identity.width, identity.height))
        val width = (identity.width * scale).roundToInt().coerceAtLeast(1)
        val height = (identity.height * scale).roundToInt().coerceAtLeast(1)
        val exposure = 2.0.pow(exposureEv.toDouble())
        fun display(value: Float): Int {
            val linear = (value * exposure).coerceIn(0.0, 1.0)
            val srgb = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (srgb * 255).roundToInt()
        }
        val argb = IntArray(width * height)
        for (y in 0 until height) {
            cancelCheck()
            val sy = ((y + .5) * identity.height / height).toInt()
            for (x in 0 until width) {
                val sx = ((x + .5) * identity.width / width).toInt()
                val at = (sy * identity.width + sx) * 4
                if (rgba[at + 3] > 0f) {
                    argb[y * width + x] = -0x1000000 or (display(rgba[at]) shl 16) or
                        (display(rgba[at + 1]) shl 8) or display(rgba[at + 2])
                }
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, argb)
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info =
        PrecisionPng16.writeLinearSrgb(identity.width, identity.height, destination,
            hasAlpha = true, exposureEv = exposureEv, cancelCheck = cancelCheck) { y, row -> copyRow(y, row, cancelCheck) }

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float, cancelCheck: () -> Unit
    ): PrecisionTiff16.Info = PrecisionTiff16.writeLinearRgb(identity.width, identity.height, destination, colorSpace,
        PrecisionWorkingProfiles.bytes(colorSpace), hasAlpha = true, exposureEv = exposureEv,
        cancelCheck = cancelCheck) { y, row ->
        copyRow(y, row, cancelCheck)
        convertLinearWorkingRgbRow(row, 4, PrecisionTiff16.ColorSpace.SRGB, colorSpace, cancelCheck)
    }

    companion object {
        const val MAX_INPUT_EDGE = 1_400
        const val MAX_INPUT_PIXELS = 700_000L
        const val MAX_TOTAL_INPUT_PIXELS = 2_000_000L
        const val MAX_INPUTS = 5
        const val MAX_INPUT_BYTES = 40L * 1024 * 1024
        const val MAX_EDGE = PrecisionPng16.MAX_EDGE
        const val MAX_PIXELS = 1_200_000L
        const val MAX_TURN_DEGREES = 5
        private const val MAGIC = 0x475A504E // GZPN
        private const val VERSION = 1
        private const val MANUAL_SEAM_VERSION = 2
        private const val SELECTED_SEAM_PAIR_VERSION = 3
        private const val TYPED_INPUT_VERSION = 4
        private const val PROFILED_INPUT_VERSION = 5
        private const val MULTI_SEAM_VERSION = 6
        private const val TURNED_PAIR_VERSION = 7
        private const val UNSET_SEAM = 255
        private const val INPUT_PNG16 = 0
        private const val INPUT_TIFF16 = 1
        private const val INPUT_SRGB = 0
        private const val INPUT_DISPLAY_P3 = 1
        private const val PIXEL_BYTES = 4 * Float.SIZE_BYTES
        private val sRgbSamples = 0f..1f
        // Every positive-weight blend stays inside the outward-rounded transformed RGB cube.
        private val wideSamples = -.225f..1.225f

        fun measure(inputs: List<Input>): RegularPanoramaMerge.Bounds {
            val bounds = if (inputs.any { it.turnDegrees != 0 }) {
                val footprints = inputs.map { RegularPanoramaMerge.measureGeometry(it.contribution()).footprint }
                RegularPanoramaMerge.measureBounds(footprints)
            } else {
                val left = inputs.minOf { it.position.x }
                val top = inputs.minOf { it.position.y }
                val right = inputs.maxOf { it.position.x + it.identity.width }
                val bottom = inputs.maxOf { it.position.y + it.identity.height }
                RegularPanoramaMerge.Bounds(left, top, right - left, bottom - top)
            }
            require(bounds.width in 1..MAX_EDGE && bounds.height in 1..MAX_EDGE &&
                bounds.width.toLong() * bounds.height <= MAX_PIXELS) {
                "The stitched panorama exceeds the current 1,400-pixel edge or 1.2-megapixel limit."
            }
            return bounds
        }

        fun write(
            destination: OutputStream, recipe: Recipe, plan: RegularPanoramaMerge.Plan, checkActive: () -> Unit = {}
        ) {
            validate(recipe)
            checkActive()
            val lineage = plan.lineage
            require(lineage.bounds == recipe.bounds && lineage.space == RegularPanoramaMerge.Space.LINEAR_SRGB &&
                lineage.featherPixels == recipe.feather.toDouble() && lineage.seams == recipe.seams())
            val intended = recipe.inputs.sortedBy { it.identity.sha256 }
            require(lineage.contributions.size == intended.size)
            lineage.contributions.zip(intended).forEach { (measured, input) ->
                require(measured.input == input.contribution())
            }
            val out = DataOutputStream(destination)
            writeHeader(out, recipe, checkActive)
            val bounds = recipe.bounds
            val bytes = ByteArray(bounds.width * PIXEL_BYTES)
            val bits = ByteBuffer.wrap(bytes)
            val p3Coverage = Coverage(recipe.inputs.filter(::isDisplayP3))
            val p3Plane = IntArray(bounds.width + 1)
            val result = plan.compositeRows(checkActive) { y, row, _, count ->
                bits.clear()
                p3Coverage.fillRow(bounds, y, p3Plane, checkActive)
                var p3Contributors = 0
                for (x in 0 until bounds.width) {
                    p3Contributors += p3Plane[x]
                    val range = if (p3Contributors > 0) wideSamples else sRgbSamples
                    val expectedAlpha = if (count[x] == 0) 0f else 1f
                    val at = x * 4
                    for (channel in 0..2) {
                        val value = row[at + channel]
                        require(value in range && (expectedAlpha == 1f || value == 0f)) { "Invalid native panorama color." }
                        bits.putInt(value.toRawBits())
                    }
                    require(row[at + 3] == expectedAlpha) { "Invalid native panorama coverage." }
                    bits.putInt(expectedAlpha.toRawBits())
                }
                out.write(bytes)
            }
            validateTurnCoverage(recipe, result.uncoveredPixels, result.overlapPixels)
            out.writeInt(result.uncoveredPixels)
            out.writeInt(result.overlapPixels)
            checkActive()
            out.flush()
        }

        private fun writeHeader(out: DataOutputStream, recipe: Recipe, checkActive: () -> Unit) {
            val seamPositions = recipe.seamPositions()
            val version = when {
                recipe.turnDegrees != 0 -> TURNED_PAIR_VERSION
                seamPositions.size > 1 -> MULTI_SEAM_VERSION
                recipe.inputs.any(::isDisplayP3) -> PROFILED_INPUT_VERSION
                recipe.inputs.any { it.format == RegularPrecisionFormat.TIFF16 } -> TYPED_INPUT_VERSION
                recipe.seamPair != null -> SELECTED_SEAM_PAIR_VERSION
                recipe.seamPercent != null -> MANUAL_SEAM_VERSION
                else -> VERSION
            }
            val typedInputs = version >= TYPED_INPUT_VERSION
            out.writeInt(MAGIC)
            out.writeShort(version)
            out.writeByte(recipe.direction.code)
            out.writeByte(recipe.overlapGuide)
            out.writeByte(recipe.feather)
            out.writeByte(recipe.inputs.size)
            if (version == TURNED_PAIR_VERSION) {
                out.writeByte(recipe.turnDegrees)
            } else if (version == MULTI_SEAM_VERSION) {
                out.writeByte(seamPositions.size)
                for ((pair, percent) in seamPositions) {
                    out.writeByte(pair)
                    out.writeByte(percent)
                }
            } else if (typedInputs) {
                out.writeByte(recipe.seamPercent ?: UNSET_SEAM)
                out.writeByte(recipe.seamPair ?: UNSET_SEAM)
            } else {
                recipe.seamPercent?.let(out::writeByte)
                recipe.seamPair?.let(out::writeByte)
            }
            val bounds = recipe.bounds
            out.writeInt(bounds.left)
            out.writeInt(bounds.top)
            out.writeInt(bounds.width)
            out.writeInt(bounds.height)
            for (input in recipe.inputs) {
                checkActive()
                out.writeUTF(input.uri)
                out.writeUTF(input.identity.sha256)
                out.writeLong(input.identity.byteLength)
                out.writeInt(input.identity.width)
                out.writeInt(input.identity.height)
                out.writeInt(input.position.x)
                out.writeInt(input.position.y)
                if (typedInputs) {
                    out.writeByte(if (input.format == RegularPrecisionFormat.TIFF16) INPUT_TIFF16 else INPUT_PNG16)
                }
                if (version >= PROFILED_INPUT_VERSION) {
                    out.writeByte(if (isDisplayP3(input)) INPUT_DISPLAY_P3 else INPUT_SRGB)
                }
            }
        }

        fun open(
            source: InputStream, expected: RegularPrecisionSource.Identity? = null, checkActive: () -> Unit = {}
        ): RegularPanoramaSource {
            checkActive()
            val measured = BoundedInput(source, expected?.byteLength ?: PrecisionPng16.MAX_SOURCE_BYTES.toLong(),
                "The native panorama")
            val digest = MessageDigest.getInstance("SHA-256")
            val input = DataInputStream(DigestInputStream(measured, digest))
            require(input.readInt() == MAGIC) { "Unsupported native panorama." }
            val version = input.readUnsignedShort()
            require(version in VERSION..TURNED_PAIR_VERSION) { "Unsupported native panorama." }
            val typedInputs = version >= TYPED_INPUT_VERSION
            val directionCode = input.readUnsignedByte()
            val direction = Direction.entries.singleOrNull { it.code == directionCode }
                ?: throw IOException("Unknown native panorama direction.")
            val overlapGuide = input.readUnsignedByte()
            val feather = input.readUnsignedByte()
            val sourceCount = input.readUnsignedByte()
            require(sourceCount in 2..MAX_INPUTS)
            val turn = if (version == TURNED_PAIR_VERSION) {
                input.readByte().toInt().also {
                    require(sourceCount == 2 && it != 0 && it in -MAX_TURN_DEGREES..MAX_TURN_DEGREES) {
                        "Invalid panorama shot turn."
                    }
                }
            } else 0
            val seamPositions = if (version == MULTI_SEAM_VERSION) {
                val count = input.readUnsignedByte()
                require(count in 2 until sourceCount) { "Invalid panorama seam count." }
                buildMap<Int, Int> {
                    var previous = -1
                    repeat(count) {
                        val pair = input.readUnsignedByte()
                        val percent = input.readUnsignedByte()
                        require(pair in previous + 1 until sourceCount - 1 && percent in 0..100) {
                            "Invalid panorama seam."
                        }
                        put(pair, percent)
                        previous = pair
                    }
                }
            } else null
            val seam = if (version in MANUAL_SEAM_VERSION until MULTI_SEAM_VERSION) {
                input.readUnsignedByte().takeUnless { typedInputs && it == UNSET_SEAM }
            } else null
            val pair = if (version in SELECTED_SEAM_PAIR_VERSION until MULTI_SEAM_VERSION) {
                input.readUnsignedByte().takeUnless { typedInputs && it == UNSET_SEAM }
            } else null
            val bounds = RegularPanoramaMerge.Bounds(input.readInt(), input.readInt(), input.readInt(), input.readInt())
            val inputs = List(sourceCount) { index ->
                checkActive()
                val uri = input.readUTF()
                val identity = RegularPrecisionSource.Identity(
                    input.readUTF(), input.readLong(), input.readInt(), input.readInt()
                )
                val position = Position(input.readInt(), input.readInt())
                val format = if (!typedInputs) RegularPrecisionFormat.PNG16 else when (input.readUnsignedByte()) {
                    INPUT_PNG16 -> RegularPrecisionFormat.PNG16
                    INPUT_TIFF16 -> RegularPrecisionFormat.TIFF16
                    else -> throw IOException("Unknown panorama shot format.")
                }
                val colorSpace = if (version < PROFILED_INPUT_VERSION) PrecisionTiff16.ColorSpace.SRGB
                else when (input.readUnsignedByte()) {
                    INPUT_SRGB -> PrecisionTiff16.ColorSpace.SRGB
                    INPUT_DISPLAY_P3 -> PrecisionTiff16.ColorSpace.DISPLAY_P3
                    else -> throw IOException("Unknown panorama shot profile.")
                }
                Input(uri, identity, position, format, colorSpace, if (index == 1) turn else 0)
            }
            val p3Inputs = inputs.filter(::isDisplayP3)
            require(version != PROFILED_INPUT_VERSION || p3Inputs.isNotEmpty()) {
                "A profiled panorama must retain a Display P3 original."
            }
            val recipe = if (seamPositions == null) {
                Recipe(direction, overlapGuide, bounds, feather, inputs, seam, pair)
            } else Recipe(direction, overlapGuide, bounds, feather, inputs, seamPositions)
            validate(recipe)
            if (expected != null && (expected.width != bounds.width || expected.height != bounds.height)) {
                throw IOException("The native panorama has changed.")
            }
            val samplesPerRow = bounds.width * 4
            val rgba = FloatArray(samplesPerRow * bounds.height)
            val bytes = ByteArray(bounds.width * PIXEL_BYTES)
            val bits = ByteBuffer.wrap(bytes)
            val coverage = Coverage(inputs)
            val p3Coverage = Coverage(p3Inputs)
            val plane = IntArray(bounds.width + 1)
            val p3Plane = IntArray(bounds.width + 1)
            var uncovered = 0
            var overlap = 0
            for (y in 0 until bounds.height) {
                checkActive()
                input.readFully(bytes)
                bits.clear()
                coverage.fillRow(bounds, y, plane, checkActive)
                p3Coverage.fillRow(bounds, y, p3Plane, checkActive)
                var contributions = 0
                var p3Contributors = 0
                for (x in 0 until bounds.width) {
                    contributions += plane[x]
                    p3Contributors += p3Plane[x]
                    val range = if (p3Contributors > 0) wideSamples else sRgbSamples
                    if (contributions == 0) uncovered++ else if (contributions > 1) overlap++
                    val at = y * samplesPerRow + x * 4
                    for (channel in 0..2) {
                        val value = Float.fromBits(bits.int)
                        require(value in range && (contributions > 0 || value == 0f)) { "Invalid native panorama color." }
                        rgba[at + channel] = value
                    }
                    val alpha = Float.fromBits(bits.int)
                    require(alpha == if (contributions == 0) 0f else 1f) { "Invalid native panorama coverage." }
                    rgba[at + 3] = alpha
                }
            }
            validateTurnCoverage(recipe, uncovered, overlap)
            require(input.readInt() == uncovered && input.readInt() == overlap && input.read() == -1) {
                "The panorama coverage receipt is invalid or includes extra data."
            }
            val sha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val actual = RegularPrecisionSource.Identity(sha, measured.length, bounds.width, bounds.height)
            if (expected != null && actual != expected) throw IOException("The native panorama has changed.")
            checkActive()
            return RegularPanoramaSource(actual, recipe, uncovered, overlap, rgba)
        }

        private fun isDisplayP3(input: Input): Boolean =
            input.sourceColorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3

        private class Coverage(inputs: List<Input>) {
            private val translated = inputs.filter { it.turnDegrees == 0 }
            private val turned = inputs.singleOrNull { it.turnDegrees != 0 }?.let {
                RegularPanoramaMerge.measureGeometry(it.contribution())
            }
            private val local = DoubleArray(2)

            fun fillRow(bounds: RegularPanoramaMerge.Bounds, y: Int, plane: IntArray, checkActive: () -> Unit) {
                plane.fill(0)
                val worldY = y + bounds.top
                for (input in translated) {
                    val (left, top) = input.position
                    if (worldY >= top && worldY < top + input.identity.height) {
                        val start = left - bounds.left
                        plane[start]++
                        plane[start + input.identity.width]--
                    }
                }
                val geometry = turned ?: return
                for (x in 0 until bounds.width) {
                    if (x % 128 == 0) checkActive()
                    if (geometry.locate(bounds.left + x + .5, worldY + .5, local)) {
                        plane[x]++
                        plane[x + 1]--
                    }
                }
            }
        }

        private fun validateTurnCoverage(recipe: Recipe, uncovered: Int, overlap: Int) {
            if (recipe.turnDegrees == 0) return
            val reference = recipe.inputs.first().identity
            val referencePixels = reference.width * reference.height
            val covered = recipe.bounds.width * recipe.bounds.height - uncovered
            require(overlap in 1 until referencePixels && covered > referencePixels) {
                "Keep overlap and an area covered only by each shot."
            }
        }

        private fun validate(recipe: Recipe) {
            val inputs = recipe.inputs
            require(inputs.size in 2..MAX_INPUTS && recipe.feather in 0..48 &&
                recipe.overlapGuide in RegularPanoramaDevelop.MIN_OVERLAP..RegularPanoramaDevelop.MAX_OVERLAP)
            val seams = recipe.seamPositions()
            require(inputs.first().turnDegrees == 0 && inputs.all { it.turnDegrees in -MAX_TURN_DEGREES..MAX_TURN_DEGREES })
            require(inputs.none { it.turnDegrees != 0 } || (inputs.size == 2 && seams.isEmpty())) {
                "Turn shot is available for an automatic two-shot panorama."
            }
            val first = inputs.first().identity
            require(first.width in RegularPanoramaDevelop.MIN_EDGE..MAX_INPUT_EDGE &&
                first.height in RegularPanoramaDevelop.MIN_EDGE..MAX_INPUT_EDGE &&
                first.width.toLong() * first.height <= MAX_INPUT_PIXELS &&
                first.width.toLong() * first.height * inputs.size <= MAX_TOTAL_INPUT_PIXELS)
            require(inputs.sumOf { it.identity.byteLength } <= MAX_INPUT_BYTES &&
                inputs.map { it.identity.sha256 }.distinct().size == inputs.size)
            require(inputs.first().position == Position(0, 0))
            for (entry in inputs) {
                val uri = URI(entry.uri)
                require(entry.uri.toByteArray(Charsets.UTF_8).size in 1..4_096 &&
                    uri.scheme == "content" && !uri.isOpaque && !uri.rawAuthority.isNullOrEmpty() &&
                    uri.rawFragment == null)
                require(entry.identity.assignedSourceProfile == null &&
                    (entry.format == RegularPrecisionFormat.PNG16 || entry.format == RegularPrecisionFormat.TIFF16))
                require(entry.identity.width == first.width && entry.identity.height == first.height &&
                    entry.position.x in -MAX_EDGE..MAX_EDGE && entry.position.y in -MAX_EDGE..MAX_EDGE)
            }
            inputs.zipWithNext().forEach { (a, b) ->
                val shift = Position(b.position.x - a.position.x, b.position.y - a.position.y)
                require(RegularPanoramaDevelop.isGuidedStep(shift, first.width, first.height,
                    recipe.direction, recipe.overlapGuide)) { "Invalid panorama shot placement." }
            }
            require(recipe.bounds == measure(inputs))
        }
    }

    internal class BoundedInput(
        input: InputStream, private val limit: Long, private val label: String
    ) : FilterInputStream(input) {
        var length = 0L
            private set

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) count(1)
            return value
        }

        override fun read(bytes: ByteArray, offset: Int, requested: Int): Int {
            if (requested == 0) return 0
            val value = super.read(bytes, offset, minOf(requested.toLong(), limit - length + 1).toInt())
            if (value == 0) throw IOException("$label source did not supply bytes.")
            if (value > 0) count(value)
            return value
        }

        private fun count(read: Int) {
            if (length > limit - read) throw IOException("$label exceeds its exact byte limit.")
            length += read
        }
    }
}
