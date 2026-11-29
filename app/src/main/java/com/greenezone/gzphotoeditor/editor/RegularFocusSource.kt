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

/** Native focus result and an exact per-pixel map of its contributing focal plane. */
internal class RegularFocusSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    val recipe: Recipe,
    private val rgb: FloatArray,
    private val assignments: ByteArray,
    private val counts: IntArray
) : RegularDevelopSource {
    override val format: RegularPrecisionFormat = RegularPrecisionFormat.FOCUS_FLOAT

    data class Input(
        val uri: String,
        val identity: RegularPrecisionSource.Identity,
        val offset: RegularHdrAlignment.Offset,
        val exposureQuarterStops: Int = 0
    )

    class Recipe(
        val crop: RegularHdrAlignment.Crop,
        val referenceSha256: String,
        inputs: List<Input>,
        val manualRegion: RegularFocusStack.ManualRegion? = null
    ) {
        val inputs: List<Input> = Collections.unmodifiableList(inputs.toList())
    }

    data class Contribution(val source: Input, val decision: RegularFocusStack.Decision)

    fun contribution(x: Int, y: Int): Contribution {
        require(x in 0 until identity.width && y in 0 until identity.height)
        val value = assignments[y * identity.width + x].toInt() and 255
        return Contribution(recipe.inputs[value and 7], RegularFocusStack.Decision.entries[value ushr 3])
    }

    fun count(decision: RegularFocusStack.Decision): Int = counts[decision.ordinal]

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows = RegularLinearRows(false) { y, row ->
        copyRow(y, row, checkActive)
        convertLinearWorkingRgbRow(row, 3, PrecisionTiff16.ColorSpace.SRGB, colorSpace, checkActive)
    }

    fun copyRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        val width = identity.width * 3
        require(y in 0 until identity.height && destination.size >= width)
        checkActive()
        rgb.copyInto(destination, 0, y * width, (y + 1) * width)
    }

    /** Retain the exact winner map and float rows when the native bracket moves to new providers. */
    fun writeWithOriginalLocations(destination: OutputStream, locations: List<String>, checkActive: () -> Unit = {}) {
        checkActive()
        require(locations.size == recipe.inputs.size && locations.distinct().size == locations.size)
        val rebound = Recipe(recipe.crop, recipe.referenceSha256,
            recipe.inputs.zip(locations) { input, location -> input.copy(uri = location) }, recipe.manualRegion)
        val reference = validate(rebound)
        val manualSource = rebound.manualRegion?.let { correction ->
            rebound.inputs.indexOfFirst { it.identity.sha256 == correction.sourceSha256 }
        }
        val out = DataOutputStream(destination)
        writeHeader(out, rebound, reference, manualSource, checkActive)
        val bits = ByteBuffer.allocate(identity.width * PIXEL_BYTES)
        for (y in 0 until identity.height) {
            checkActive()
            bits.clear()
            for (x in 0 until identity.width) {
                val pixel = y * identity.width + x
                repeat(3) { channel -> bits.putInt(rgb[pixel * 3 + channel].toRawBits()) }
                bits.put(assignments[pixel])
            }
            out.write(bits.array())
        }
        checkActive()
        out.flush()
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
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            cancelCheck()
            val sy = ((y + .5) * identity.height / height).toInt()
            for (x in 0 until width) {
                val sx = ((x + .5) * identity.width / width).toInt()
                val from = (sy * identity.width + sx) * 3
                pixels[y * width + x] = -0x1000000 or (display(rgb[from]) shl 16) or
                    (display(rgb[from + 1]) shl 8) or display(rgb[from + 2])
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    fun focusColor(input: Int): Int = -0x1000000 or FOCUS_COLORS[input]

    /** False colors are focal-plane source IDs. Dimmer colors mark reference fallbacks. */
    fun focusMap(maxEdge: Int, checkActive: () -> Unit = {}): PrecisionPng16.DisplayProxy {
        require(maxEdge >= 1)
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(identity.width, identity.height))
        val width = (identity.width * scale).roundToInt().coerceAtLeast(1)
        val height = (identity.height * scale).roundToInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            checkActive()
            val sy = ((y + .5) * identity.height / height).toInt()
            for (x in 0 until width) {
                val sx = ((x + .5) * identity.width / width).toInt()
                val value = assignments[sy * identity.width + sx].toInt() and 255
                val color = FOCUS_COLORS[value and 7]
                pixels[y * width + x] = -0x1000000 or when (value ushr 3) {
                    RegularFocusStack.Decision.SHARPEST.ordinal -> color
                    RegularFocusStack.Decision.MANUAL.ordinal -> ((color and 0xFEFEFE) ushr 1) + 0x7F7F7F
                    else -> (color and 0xFCFCFC) ushr 2
                }
            }
        }
        checkActive()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info =
        PrecisionPng16.writeLinearSrgb(identity.width, identity.height, destination, exposureEv, cancelCheck) { y, row ->
            copyRow(y, row, cancelCheck)
        }

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float, cancelCheck: () -> Unit
    ): PrecisionTiff16.Info {
        return PrecisionTiff16.writeLinearRgb(identity.width, identity.height, destination, colorSpace,
            PrecisionWorkingProfiles.bytes(colorSpace), hasAlpha = false, exposureEv = exposureEv,
            cancelCheck = cancelCheck) { y, row ->
            copyRow(y, row, cancelCheck)
            convertLinearWorkingRgbRow(row, 3, PrecisionTiff16.ColorSpace.SRGB, colorSpace, cancelCheck)
        }
    }

    companion object {
        const val MAX_EDGE = 1_400
        const val MAX_PIXELS = 1_200_000L
        const val MAX_INPUTS = 5
        const val MAX_TOTAL_INPUT_BYTES = 48L * 1024 * 1024
        private const val MAX_URI_BYTES = 4_096
        private const val MAGIC = 0x475A4653 // GZFS, independent from GZHR
        private const val AUTOMATIC_VERSION = 1
        private const val MANUAL_REGION_VERSION = 2
        private const val EXPOSURE_CORRECTION_VERSION = 3
        private const val PIXEL_BYTES = 3 * Float.SIZE_BYTES + 1
        private val FOCUS_COLORS = intArrayOf(0xEE7766, 0x66CDEE, 0xE8C266, 0xA988EA, 0x65CF8C)

        fun write(
            destination: OutputStream, recipe: Recipe, plan: RegularFocusStack.Plan, checkActive: () -> Unit = {}
        ) {
            checkActive()
            val reference = validate(recipe)
            val crop = recipe.crop
            val lineage = plan.lineage
            require(lineage.grid == RegularFocusStack.Grid(crop.width, crop.height, RegularFocusStack.Space.LINEAR_SRGB))
            require(lineage.referenceIndex == reference && lineage.sources.size == recipe.inputs.size)
            lineage.sources.zip(recipe.inputs).forEach { (source, input) ->
                require(source.identity == input.identity.focusIdentity() &&
                    source.exposureQuarterStops == input.exposureQuarterStops &&
                    source.sourceToGrid == RegularFocusStack.Alignment(
                        1.0, 0.0, (-(crop.left + input.offset.dx)).toDouble(),
                        0.0, 1.0, (-(crop.top + input.offset.dy)).toDouble()
                    ))
            }
            val manual = recipe.manualRegion
            require(lineage.manualRegion == manual)
            val manualSource = manual?.let { correction ->
                recipe.inputs.indexOfFirst { it.identity.sha256 == correction.sourceSha256 }
            }
            val out = DataOutputStream(destination)
            writeHeader(out, recipe, reference, manualSource, checkActive)
            val maxSamples = recipe.inputs.map { focusExposureGain(it.exposureQuarterStops) }
            val row = ByteArray(crop.width * PIXEL_BYTES)
            val bits = ByteBuffer.wrap(row)
            plan.mergeRows(checkActive) { y, rgba, decisions, indices ->
                bits.clear()
                for (x in 0 until crop.width) {
                    val at = x * 4
                    val winner = indices[x]
                    require(rgba[at + 3] == 1f && winner in recipe.inputs.indices)
                    for (channel in 0..2) {
                        val value = rgba[at + channel]
                        require(value in 0f..maxSamples[winner]) { "Invalid native focus sample." }
                        bits.putInt(value.toRawBits())
                    }
                    require(validAssignment(x, y, winner, decisions[x].ordinal, reference, manual?.region, manualSource))
                    bits.put((decisions[x].ordinal * 8 + indices[x]).toByte())
                }
                out.write(row)
            }
            checkActive()
            out.flush()
        }

        private fun writeHeader(
            out: DataOutputStream, recipe: Recipe, reference: Int, manualSource: Int?, checkActive: () -> Unit
        ) {
            val crop = recipe.crop
            val manual = recipe.manualRegion
            val corrected = recipe.inputs.any { it.exposureQuarterStops != 0 }
            val version = when {
                corrected -> EXPOSURE_CORRECTION_VERSION
                manual != null -> MANUAL_REGION_VERSION
                else -> AUTOMATIC_VERSION
            }
            out.writeInt(MAGIC)
            out.writeShort(version)
            out.writeInt(crop.left)
            out.writeInt(crop.top)
            out.writeInt(crop.width)
            out.writeInt(crop.height)
            out.writeByte(reference)
            out.writeByte(recipe.inputs.size)
            for (input in recipe.inputs) {
                checkActive()
                out.writeUTF(input.uri)
                out.writeUTF(input.identity.sha256)
                out.writeLong(input.identity.byteLength)
                out.writeInt(input.identity.width)
                out.writeInt(input.identity.height)
                out.writeByte(input.offset.dx)
                out.writeByte(input.offset.dy)
                if (corrected) out.writeByte(input.exposureQuarterStops)
            }
            if (corrected) out.writeByte(if (manual == null) 0 else 1)
            if (manual != null) {
                val region = manual.region
                out.writeByte(checkNotNull(manualSource))
                out.writeShort(region.left)
                out.writeShort(region.top)
                out.writeShort(region.right)
                out.writeShort(region.bottom)
            }
        }

        /** Exact encoded identity covers both immutable source provenance and every focus assignment. */
        fun open(
            source: InputStream,
            expected: RegularPrecisionSource.Identity? = null,
            checkActive: () -> Unit = {}
        ): RegularFocusSource {
            checkActive()
            val measured = FocusInput(source, expected?.byteLength ?: PrecisionPng16.MAX_SOURCE_BYTES.toLong())
            val digest = MessageDigest.getInstance("SHA-256")
            val input = DataInputStream(DigestInputStream(measured, digest))
            require(input.readInt() == MAGIC) { "Unsupported native focus result." }
            val version = input.readUnsignedShort()
            require(version in AUTOMATIC_VERSION..EXPOSURE_CORRECTION_VERSION) { "Unsupported native focus result." }
            val crop = RegularHdrAlignment.Crop(input.readInt(), input.readInt(), input.readInt(), input.readInt())
            val reference = input.readUnsignedByte()
            val size = input.readUnsignedByte()
            require(size in 2..MAX_INPUTS && reference in 0 until size)
            val inputs = List(size) {
                checkActive()
                val uri = input.readUTF()
                val identity = RegularPrecisionSource.Identity(
                    input.readUTF(), input.readLong(), input.readInt(), input.readInt()
                )
                val offset = RegularHdrAlignment.Offset(input.readByte().toInt(), input.readByte().toInt())
                val correction = if (version == EXPOSURE_CORRECTION_VERSION) input.readByte().toInt() else 0
                Input(uri, identity, offset, correction)
            }
            val hasManual = when (version) {
                MANUAL_REGION_VERSION -> true
                EXPOSURE_CORRECTION_VERSION -> {
                    require(inputs.any { it.exposureQuarterStops != 0 }) { "The focus correction record has no correction." }
                    when (input.readUnsignedByte()) {
                        0 -> false
                        1 -> true
                        else -> throw IllegalArgumentException("Invalid native focus region flag.")
                    }
                }
                else -> false
            }
            val manualSource = if (hasManual) input.readUnsignedByte() else null
            val manual = manualSource?.let { sourceIndex ->
                require(sourceIndex in inputs.indices) { "Invalid manual focus source." }
                val region = RegularFocusStack.Region(
                    input.readUnsignedShort(), input.readUnsignedShort(), input.readUnsignedShort(), input.readUnsignedShort()
                )
                RegularFocusStack.ManualRegion(inputs[sourceIndex].identity.sha256, region)
            }
            val recipe = Recipe(crop, inputs[reference].identity.sha256, inputs, manual)
            require(validate(recipe) == reference)
            val maxSamples = inputs.map { focusExposureGain(it.exposureQuarterStops) }
            if (expected != null && (expected.width != crop.width || expected.height != crop.height)) {
                throw IOException("The native focus result has changed.")
            }
            val pixels = crop.width * crop.height
            val rgb = FloatArray(pixels * 3)
            val map = ByteArray(pixels)
            val counts = IntArray(RegularFocusStack.Decision.entries.size)
            val row = ByteArray(crop.width * PIXEL_BYTES)
            val bits = ByteBuffer.wrap(row)
            for (y in 0 until crop.height) {
                checkActive()
                input.readFully(row)
                bits.clear()
                for (x in 0 until crop.width) {
                    val pixel = y * crop.width + x
                    val pixelStart = pixel * 3
                    for (channel in 0..2) rgb[pixelStart + channel] = Float.fromBits(bits.int)
                    val value = bits.get()
                    val winner = value.toInt() and 7
                    val decision = (value.toInt() and 255) ushr 3
                    require(winner in inputs.indices && decision in counts.indices &&
                        validAssignment(x, y, winner, decision, reference, manual?.region, manualSource)) {
                        "Invalid native focus source assignment."
                    }
                    for (channel in 0..2) {
                        require(rgb[pixelStart + channel] in 0f..maxSamples[winner]) { "Invalid native focus sample." }
                    }
                    map[pixel] = value
                    counts[decision]++
                }
            }
            require(input.read() == -1) { "Unexpected data after the native focus result." }
            val sha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val actual = RegularPrecisionSource.Identity(sha, measured.length, crop.width, crop.height)
            if (expected != null && actual != expected) throw IOException("The native focus result has changed.")
            checkActive()
            return RegularFocusSource(actual, recipe, rgb, map, counts)
        }

        private fun validAssignment(
            x: Int, y: Int, source: Int, decision: Int, reference: Int,
            region: RegularFocusStack.Region?, manualSource: Int?
        ): Boolean {
            val manualDecision = decision == RegularFocusStack.Decision.MANUAL.ordinal
            return if (region?.contains(x, y) == true) {
                manualDecision && source == manualSource
            } else {
                !manualDecision && (decision == RegularFocusStack.Decision.SHARPEST.ordinal || source == reference)
            }
        }

        private fun validate(recipe: Recipe): Int {
            val inputs = recipe.inputs
            require(inputs.size in 2..MAX_INPUTS)
            val first = inputs.first().identity
            require(first.width in RegularHdrAlignment.MIN_EDGE..MAX_EDGE &&
                first.height in RegularHdrAlignment.MIN_EDGE..MAX_EDGE &&
                first.width.toLong() * first.height <= MAX_PIXELS)
            require(inputs.sumOf { it.identity.byteLength } <= MAX_TOTAL_INPUT_BYTES)
            val hashes = inputs.map { it.identity.sha256 }
            require(hashes == hashes.distinct().sorted())
            val reference = hashes.indexOf(recipe.referenceSha256)
            require(reference >= 0 && inputs[reference].offset == RegularHdrAlignment.Offset(0, 0) &&
                inputs[reference].exposureQuarterStops == 0) { "Invalid native focus reference." }
            for (input in inputs) {
                val uri = URI(input.uri)
                require(input.uri.toByteArray(Charsets.UTF_8).size in 1..MAX_URI_BYTES &&
                    uri.scheme == "content" && !uri.isOpaque && !uri.rawAuthority.isNullOrEmpty() &&
                    uri.rawFragment == null)
                require(input.identity.width == first.width && input.identity.height == first.height)
                require(input.exposureQuarterStops in -MAX_FOCUS_EXPOSURE_QUARTERS..MAX_FOCUS_EXPOSURE_QUARTERS) {
                    "Invalid native focus exposure correction."
                }
            }
            require(recipe.crop == RegularHdrAlignment.commonCrop(first.width, first.height, inputs.map { it.offset }))
            recipe.manualRegion?.let { manual ->
                require(manual.sourceSha256 in hashes &&
                    manual.region.right <= recipe.crop.width && manual.region.bottom <= recipe.crop.height) {
                    "Invalid native manual focus region."
                }
            }
            return reference
        }
    }

    private class FocusInput(input: InputStream, private val limit: Long) : FilterInputStream(input) {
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
            if (value == 0) throw IOException("The native focus source did not supply bytes.")
            if (value > 0) count(value)
            return value
        }

        private fun count(read: Int) {
            if (length > limit - read) throw IOException("The native focus source exceeds its exact byte limit.")
            length += read
        }
    }
}
