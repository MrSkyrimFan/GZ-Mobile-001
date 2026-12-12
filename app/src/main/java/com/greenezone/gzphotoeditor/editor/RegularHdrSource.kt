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
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Exact native scene-linear RGB with the verified bracket recipe and per-pixel decision totals. */
internal class RegularHdrSource private constructor(
    override val identity: RegularPrecisionSource.Identity,
    val recipe: Recipe,
    private val samples: FloatArray,
    private val counts: IntArray
) : RegularHdrLinearSource {
    override val format: RegularPrecisionFormat = RegularPrecisionFormat.HDR_FLOAT

    data class Input(
        val uri: String,
        val identity: RegularPrecisionSource.Identity,
        val stops: Double,
        val offset: RegularHdrAlignment.Offset,
        val format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
        val colorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB
    ) {
        internal val needsTypedProfile: Boolean
            get() = format != RegularPrecisionFormat.PNG16 || colorSpace != PrecisionTiff16.ColorSpace.SRGB

        internal fun matches(source: RegularDevelopSource): Boolean =
            source.identity == identity && source.format == format && source.focusSourceColorSpace() == colorSpace
    }

    class Recipe(
        val crop: RegularHdrAlignment.Crop,
        val referenceSha256: String,
        inputs: List<Input>,
        val motionProtection: RegularHdrMerge.MotionProtection = RegularHdrMerge.MotionProtection.BALANCED,
        val motionRegion: RegularHdrMerge.MotionRegion? = null,
        val secondaryMotionRegion: RegularHdrMerge.MotionRegion? = null,
        val motionReferenceSha256: String = referenceSha256
    ) {
        val inputs: List<Input> = Collections.unmodifiableList(inputs.toList())
    }

    fun count(decision: RegularHdrMerge.Decision): Int = counts[decision.ordinal]

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows = RegularLinearRows(false) { y, row ->
        readLinearRow(y, row, checkActive)
        convertLinearWorkingRgbRow(row, 3, PrecisionTiff16.ColorSpace.SRGB, colorSpace, checkActive)
    }

    fun readLinearRow(y: Int, destination: FloatArray, checkActive: () -> Unit = {}) {
        val width = identity.width * 3
        require(y in 0 until identity.height && destination.size >= width)
        checkActive()
        samples.copyInto(destination, 0, y * width, (y + 1) * width)
        checkActive()
    }

    /** Keep the verified pixels and original identities when copying a bracket to new provider locations. */
    fun writeWithOriginalLocations(
        destination: OutputStream, locations: List<String>, checkActive: () -> Unit = {}
    ) {
        checkActive()
        require(locations.size == recipe.inputs.size && locations.distinct().size == locations.size)
        val rebound = Recipe(recipe.crop, recipe.referenceSha256,
            recipe.inputs.zip(locations) { input, location -> input.copy(uri = location) },
            recipe.motionProtection, recipe.motionRegion, recipe.secondaryMotionRegion, recipe.motionReferenceSha256)
        val retainedCrop = validate(rebound)
        val out = DataOutputStream(destination)
        writeHeader(out, rebound, retainedCrop, checkActive)
        val scanline = ByteBuffer.allocate(identity.width * 3 * Float.SIZE_BYTES)
        for (y in 0 until identity.height) {
            checkActive()
            writeSampleRow(out, scanline, samples, y * identity.width * 3)
        }
        for (decision in RegularHdrMerge.Decision.entries) out.writeInt(count(decision))
        checkActive()
        out.flush()
    }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy {
        require(maxEdge in 1..MAX_EDGE && exposureEv.isFinite() && exposureEv in -2f..2f)
        cancelCheck()
        val nativeWidth = identity.width
        val nativeHeight = identity.height
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(nativeWidth, nativeHeight))
        val width = (nativeWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (nativeHeight * scale).roundToInt().coerceAtLeast(1)
        val exposure = 2.0.pow(exposureEv.toDouble())
        fun display(channel: Float): Int {
            val linear = (channel * exposure).coerceIn(0.0, 1.0)
            val srgb = if (linear <= .0031308) 12.92 * linear else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (srgb * 255).roundToInt().coerceIn(0, 255)
        }
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            cancelCheck()
            val sourceY = ((y + .5) * nativeHeight / height).toInt().coerceAtMost(nativeHeight - 1)
            for (x in 0 until width) {
                val sourceX = ((x + .5) * nativeWidth / width).toInt().coerceAtMost(nativeWidth - 1)
                val offset = (sourceY * nativeWidth + sourceX) * 3
                pixels[y * width + x] = -0x1000000 or (display(samples[offset]) shl 16) or
                    (display(samples[offset + 1]) shl 8) or display(samples[offset + 2])
            }
        }
        cancelCheck()
        return PrecisionPng16.DisplayProxy(width, height, pixels)
    }

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info =
        throw IOException("This scene-linear merge needs an explicit output conversion.")

    override fun writeTiff(
        destination: OutputStream, colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float, cancelCheck: () -> Unit
    ): PrecisionTiff16.Info = throw IOException("This scene-linear merge needs an explicit output conversion.")

    companion object {
        const val MAX_EDGE = 1_400
        const val MAX_PIXELS = 1_200_000L
        const val MAX_INPUTS = 5
        const val MAX_TOTAL_INPUT_BYTES = 48L * 1024 * 1024
        private const val MAX_URI_BYTES = 4_096
        private const val MAX_LINEAR = 262_144f
        private const val MAGIC = 0x475A4852 // GZHR
        private const val VERSION = 1
        private const val MOTION_PROTECTION_VERSION = 2
        private const val MOTION_DISABLED_VERSION = 3
        private const val RETAINED_CROP_VERSION = 4
        private const val LOCAL_MOTION_VERSION = 5
        private const val TWO_LOCAL_MOTION_VERSION = 6
        private const val TYPED_PROFILE_VERSION = 7
        private const val MOTION_REFERENCE_VERSION = 8
        private const val INPUT_PNG16 = 0
        private const val INPUT_TIFF16 = 1
        private const val INPUT_SRGB = 0
        private const val INPUT_DISPLAY_P3 = 1
        private const val BALANCED_POLICY = 0
        private const val STRONG_POLICY = 1
        private const val OFF_POLICY = 2

        /** The borrowed destination may be published only after a complete successful return. */
        fun write(
            destination: OutputStream,
            recipe: Recipe,
            plan: RegularHdrMerge.Plan,
            checkActive: () -> Unit = {}
        ) {
            checkActive()
            val retainedCrop = validate(recipe)
            val crop = recipe.crop
            val lineage = plan.lineage
            require(plan.motionProtection == recipe.motionProtection && plan.motionRegion == recipe.motionRegion &&
                plan.secondaryMotionRegion == recipe.secondaryMotionRegion)
            require(lineage.grid == RegularHdrMerge.Grid(crop.width, crop.height, RegularHdrMerge.Space.LINEAR_SRGB))
            require(lineage.sources[lineage.referenceIndex].identity.sha256 == recipe.motionReferenceSha256)
            require(lineage.sources.map { it.identity } == recipe.inputs.map { it.identity })
            lineage.sources.zip(recipe.inputs).forEach { (source, input) ->
                val expected = RegularHdrMerge.Alignment(
                    1.0, 0.0, (-(crop.left + input.offset.dx)).toDouble(),
                    0.0, 1.0, (-(crop.top + input.offset.dy)).toDouble()
                )
                require(source.exposureStops == input.stops && source.sourceToGrid == expected)
            }
            val out = DataOutputStream(destination)
            writeHeader(out, recipe, retainedCrop, checkActive)
            val scanline = ByteBuffer.allocate(crop.width * 3 * Float.SIZE_BYTES)
            val result = plan.mergeRows(checkActive) { _, rgb, _, _ ->
                writeSampleRow(out, scanline, rgb, 0)
            }
            for (decision in RegularHdrMerge.Decision.entries) out.writeInt(result.count(decision))
            checkActive()
            out.flush()
        }

        private fun writeHeader(
            out: DataOutputStream, recipe: Recipe, retainedCrop: Boolean, checkActive: () -> Unit
        ) {
            val crop = recipe.crop
            out.writeInt(MAGIC)
            val separateMotionReference = recipe.motionReferenceSha256 != recipe.referenceSha256
            val writesInputProfiles = separateMotionReference || recipe.inputs.any { it.needsTypedProfile }
            val region = recipe.motionRegion
            val secondary = recipe.secondaryMotionRegion
            fun writeRegion(area: RegularHdrMerge.MotionRegion) {
                out.writeInt(area.left)
                out.writeInt(area.top)
                out.writeInt(area.right)
                out.writeInt(area.bottom)
                out.writeByte(policyCode(area.policy))
            }
            if (writesInputProfiles) {
                out.writeShort(if (separateMotionReference) MOTION_REFERENCE_VERSION else TYPED_PROFILE_VERSION)
                out.writeByte(policyCode(recipe.motionProtection))
                val regions = listOfNotNull(region, secondary)
                out.writeByte(regions.size)
                regions.forEach(::writeRegion)
            } else if (region != null) {
                out.writeShort(if (secondary == null) LOCAL_MOTION_VERSION else TWO_LOCAL_MOTION_VERSION)
                out.writeByte(policyCode(recipe.motionProtection))
                writeRegion(region)
                secondary?.let(::writeRegion)
            } else if (retainedCrop) {
                out.writeShort(RETAINED_CROP_VERSION)
                out.writeByte(policyCode(recipe.motionProtection))
            } else {
                when (recipe.motionProtection) {
                    RegularHdrMerge.MotionProtection.BALANCED -> out.writeShort(VERSION)
                    RegularHdrMerge.MotionProtection.STRONG -> {
                        out.writeShort(MOTION_PROTECTION_VERSION)
                        out.writeByte(STRONG_POLICY)
                    }
                    RegularHdrMerge.MotionProtection.OFF -> out.writeShort(MOTION_DISABLED_VERSION)
                }
            }
            out.writeInt(crop.left)
            out.writeInt(crop.top)
            out.writeInt(crop.width)
            out.writeInt(crop.height)
            out.writeUTF(recipe.referenceSha256)
            if (separateMotionReference) out.writeUTF(recipe.motionReferenceSha256)
            out.writeByte(recipe.inputs.size)
            for (input in recipe.inputs) {
                checkActive()
                out.writeUTF(input.uri)
                out.writeUTF(input.identity.sha256)
                out.writeLong(input.identity.byteLength)
                out.writeInt(input.identity.width)
                out.writeInt(input.identity.height)
                out.writeDouble(input.stops)
                out.writeByte(input.offset.dx)
                out.writeByte(input.offset.dy)
                if (writesInputProfiles) {
                    out.writeByte(if (input.format == RegularPrecisionFormat.TIFF16) INPUT_TIFF16 else INPUT_PNG16)
                    out.writeByte(if (input.colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3) {
                        INPUT_DISPLAY_P3
                    } else INPUT_SRGB)
                }
            }
        }

        private fun writeSampleRow(out: DataOutputStream, row: ByteBuffer, samples: FloatArray, offset: Int) {
            row.clear()
            for (index in offset until offset + row.capacity() / Float.SIZE_BYTES) {
                val sample = samples[index]
                require(sample in -MAX_LINEAR..MAX_LINEAR)
                row.putInt(sample.toRawBits())
            }
            out.write(row.array())
        }

        private fun policyCode(policy: RegularHdrMerge.MotionProtection): Int = when (policy) {
            RegularHdrMerge.MotionProtection.BALANCED -> BALANCED_POLICY
            RegularHdrMerge.MotionProtection.STRONG -> STRONG_POLICY
            RegularHdrMerge.MotionProtection.OFF -> OFF_POLICY
        }

        private fun readPolicy(input: DataInputStream): RegularHdrMerge.MotionProtection =
            when (input.readUnsignedByte()) {
                BALANCED_POLICY -> RegularHdrMerge.MotionProtection.BALANCED
                STRONG_POLICY -> RegularHdrMerge.MotionProtection.STRONG
                OFF_POLICY -> RegularHdrMerge.MotionProtection.OFF
                else -> throw IOException("Unsupported HDR motion protection.")
            }

        /** Verify exact encoded bytes through EOF and return only a complete native RGB frame. */
        fun open(
            source: InputStream,
            expected: RegularPrecisionSource.Identity? = null,
            checkActive: () -> Unit = {}
        ): RegularHdrSource {
            checkActive()
            val counter = BoundedInput(source, expected?.byteLength ?: PrecisionPng16.MAX_SOURCE_BYTES.toLong())
            val hash = MessageDigest.getInstance("SHA-256")
            val input = DataInputStream(DigestInputStream(counter, hash))
            require(input.readInt() == MAGIC) { "Unsupported HDR merge." }
            val version = input.readUnsignedShort()
            val motionProtection = when (version) {
                VERSION -> RegularHdrMerge.MotionProtection.BALANCED
                MOTION_PROTECTION_VERSION -> {
                    require(input.readUnsignedByte() == STRONG_POLICY) { "Unsupported HDR motion protection." }
                    RegularHdrMerge.MotionProtection.STRONG
                }
                MOTION_DISABLED_VERSION -> RegularHdrMerge.MotionProtection.OFF
                RETAINED_CROP_VERSION, LOCAL_MOTION_VERSION, TWO_LOCAL_MOTION_VERSION, TYPED_PROFILE_VERSION,
                MOTION_REFERENCE_VERSION -> readPolicy(input)
                else -> throw IOException("Unsupported HDR merge version.")
            }
            fun readRegion() = RegularHdrMerge.MotionRegion(
                input.readInt(), input.readInt(), input.readInt(), input.readInt(), readPolicy(input)
            )
            val readsInputProfiles = version == TYPED_PROFILE_VERSION || version == MOTION_REFERENCE_VERSION
            val regionCount = when (version) {
                LOCAL_MOTION_VERSION -> 1
                TWO_LOCAL_MOTION_VERSION -> 2
                TYPED_PROFILE_VERSION, MOTION_REFERENCE_VERSION -> input.readUnsignedByte().also { require(it in 0..2) }
                else -> 0
            }
            val region = if (regionCount >= 1) readRegion() else null
            val secondary = if (regionCount == 2) readRegion() else null
            val crop = RegularHdrAlignment.Crop(input.readInt(), input.readInt(), input.readInt(), input.readInt())
            val reference = input.readUTF()
            val motionReference = if (version == MOTION_REFERENCE_VERSION) {
                input.readUTF().also { require(it != reference) { "Invalid HDR motion reference." } }
            } else reference
            val count = input.readUnsignedByte()
            require(count in 2..MAX_INPUTS)
            val recipe = Recipe(crop, reference, List(count) {
                checkActive()
                val uri = input.readUTF()
                val identity = RegularPrecisionSource.Identity(
                    input.readUTF(), input.readLong(), input.readInt(), input.readInt()
                )
                val stops = input.readDouble()
                val offset = RegularHdrAlignment.Offset(input.readByte().toInt(), input.readByte().toInt())
                val format = if (!readsInputProfiles) RegularPrecisionFormat.PNG16 else when (input.readUnsignedByte()) {
                    INPUT_PNG16 -> RegularPrecisionFormat.PNG16
                    INPUT_TIFF16 -> RegularPrecisionFormat.TIFF16
                    else -> throw IOException("Unknown HDR bracket format.")
                }
                val colorSpace = if (!readsInputProfiles) PrecisionTiff16.ColorSpace.SRGB else when (input.readUnsignedByte()) {
                    INPUT_SRGB -> PrecisionTiff16.ColorSpace.SRGB
                    INPUT_DISPLAY_P3 -> PrecisionTiff16.ColorSpace.DISPLAY_P3
                    else -> throw IOException("Unknown HDR bracket profile.")
                }
                Input(uri, identity, stops, offset, format, colorSpace)
            }, motionProtection, region, secondary, motionReference)
            require(version != TYPED_PROFILE_VERSION || recipe.inputs.any { it.needsTypedProfile }) {
                "A typed HDR recipe must keep a profiled or TIFF16 original."
            }
            val retainedCrop = validate(recipe)
            require(version >= LOCAL_MOTION_VERSION || (version == RETAINED_CROP_VERSION) == retainedCrop) {
                "Invalid HDR merge crop."
            }
            if (expected != null && (expected.width != crop.width || expected.height != crop.height)) {
                throw IOException("The native HDR merge has changed.")
            }
            val width = crop.width * 3
            val samples = FloatArray(width * crop.height)
            val scanline = ByteArray(width * Float.SIZE_BYTES)
            val bits = java.nio.ByteBuffer.wrap(scanline)
            for (y in 0 until crop.height) {
                checkActive()
                input.readFully(scanline)
                bits.clear()
                for (x in 0 until width) {
                    val value = Float.fromBits(bits.int)
                    require(value in -MAX_LINEAR..MAX_LINEAR) { "Invalid native HDR sample." }
                    samples[y * width + x] = value
                }
            }
            val counts = IntArray(RegularHdrMerge.Decision.entries.size) { input.readInt() }
            require(counts.all { it >= 0 } && counts.sumOf { it.toLong() } == crop.width.toLong() * crop.height &&
                input.read() == -1) { "The HDR merge has incomplete decision data or extra bytes." }
            val sha = hash.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val actual = RegularPrecisionSource.Identity(sha, counter.length, crop.width, crop.height)
            if (expected != null && expected != actual) throw IOException("The native HDR merge has changed.")
            checkActive()
            return RegularHdrSource(actual, recipe, samples, counts)
        }

        /** Returns whether the wire must explicitly identify a retained, strictly contained crop. */
        private fun validate(recipe: Recipe): Boolean {
            val inputs = recipe.inputs
            require(inputs.size in 2..MAX_INPUTS)
            val first = inputs.first().identity
            require(first.width in RegularHdrAlignment.MIN_EDGE..MAX_EDGE &&
                first.height in RegularHdrAlignment.MIN_EDGE..MAX_EDGE &&
                first.width.toLong() * first.height <= MAX_PIXELS)
            require(inputs.sumOf { it.identity.byteLength } <= MAX_TOTAL_INPUT_BYTES)
            val hashes = inputs.map { it.identity.sha256 }
            require(hashes.distinct().size == inputs.size && recipe.referenceSha256 in hashes &&
                recipe.motionReferenceSha256 in hashes)
            for (input in inputs) {
                val uri = URI(input.uri)
                require(input.uri.toByteArray(Charsets.UTF_8).size in 1..MAX_URI_BYTES &&
                    uri.scheme == "content" && !uri.isOpaque && !uri.rawAuthority.isNullOrEmpty() &&
                    uri.rawFragment == null)
                require(input.identity.width == first.width && input.identity.height == first.height &&
                    input.identity.assignedSourceProfile == null &&
                    (input.format == RegularPrecisionFormat.PNG16 || input.format == RegularPrecisionFormat.TIFF16) &&
                    input.stops.isFinite() && abs(input.stops) <= 12.0)
            }
            require(inputs == inputs.sortedWith(compareBy<Input> { it.stops }.thenBy { it.identity.sha256 }))
            require(inputs.last().stops - inputs.first().stops in 0.000001..12.0)
            require(inputs.single { it.identity.sha256 == recipe.referenceSha256 }.offset ==
                RegularHdrAlignment.Offset(0, 0))
            val offsets = inputs.map { it.offset }
            val maximalCrop = RegularHdrAlignment.commonCrop(first.width, first.height, offsets)
            val retainedCrop = recipe.crop != maximalCrop
            require(RegularHdrMerge.motionRegionsFit(recipe.motionRegion, recipe.secondaryMotionRegion,
                recipe.crop.width, recipe.crop.height)) {
                "HDR motion area exceeds the output."
            }
            require(!retainedCrop || RegularHdrAlignment.coversCrop(first.width, first.height, recipe.crop, offsets)) {
                "The HDR brackets do not cover the saved crop."
            }
            return retainedCrop
        }
    }

    private class BoundedInput(input: InputStream, private val limit: Long) : FilterInputStream(input) {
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
            if (value == 0) throw IOException("The HDR source did not supply bytes.")
            if (value > 0) count(value)
            return value
        }

        private fun count(read: Int) {
            if (length > limit - read) throw IOException("The HDR source exceeds its exact byte limit.")
            length += read
        }
    }
}
