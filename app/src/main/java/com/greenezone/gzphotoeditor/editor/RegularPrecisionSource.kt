package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Native develop samples with an explicitly separate display representation. */
internal sealed interface RegularDevelopSource {
    val identity: RegularPrecisionSource.Identity
    val format: RegularPrecisionFormat
    fun linearRows(colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit): RegularLinearRows

    fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit = {}): PrecisionPng16.DisplayProxy
    fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit = {}): PrecisionPng16.Info

    fun writeTiff(
        destination: OutputStream,
        colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float,
        cancelCheck: () -> Unit = {}
    ): PrecisionTiff16.Info

    companion object {
        fun open(
            source: InputStream,
            format: RegularPrecisionFormat,
            expected: RegularPrecisionSource.Identity?,
            cancelCheck: () -> Unit
        ): RegularDevelopSource {
            if (expected?.assignedSourceProfile != null && !expected.matchesFormat(format)) {
                throw IOException("A source profile assignment requires an untagged 16-bit PNG or TIFF.")
            }
            return when (format) {
                RegularPrecisionFormat.PNG16 -> RegularPrecisionSource.openManaged(source, expected, cancelCheck)
                RegularPrecisionFormat.DNG -> RegularDngSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.TIFF16 -> RegularTiffSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.HDR_FLOAT -> RegularHdrSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.REC2020_PQ_PNG16 -> RegularHdrPqSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.FOCUS_FLOAT -> RegularFocusSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.PANORAMA_FLOAT -> RegularPanoramaSource.open(source, expected, cancelCheck)
                RegularPrecisionFormat.NIKON_D1H_NEF, RegularPrecisionFormat.NIKON_D2H_NEF,
                RegularPrecisionFormat.CANON_350D_CR2, RegularPrecisionFormat.CANON_400D_CR2,
                RegularPrecisionFormat.CANON_450D_CR2, RegularPrecisionFormat.CANON_40D_CR2,
                RegularPrecisionFormat.CANON_30D_CR2, RegularPrecisionFormat.CANON_1000D_CR2,
                RegularPrecisionFormat.CANON_20D_CR2, RegularPrecisionFormat.SONY_A7S_III_ARW,
                RegularPrecisionFormat.CANON_500D_CR2 -> {
                    val camera = requireNotNull(RegularRawCameraCapability.forFormat(format))
                    RegularRawCameraSource.open(source, camera, expected, cancelCheck)
                }
            }
        }
    }
}

/** The decoded precision frame and the identity of the exact bytes that produced it. */
internal class RegularPrecisionSource private constructor(
    override val identity: Identity,
    val frame: PrecisionPng16.Frame
) : RegularDevelopSource {
    override val format = RegularPrecisionFormat.PNG16
    val colorSpace: PrecisionTiff16.ColorSpace get() = frame.info.colorSpace

    override fun linearRows(
        colorSpace: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
    ): RegularLinearRows = RegularLinearRows(frame.info.hasAlpha) { y, row ->
        frame.writeLinearRow(y, row, colorSpace, checkActive)
    }

    override fun displayProxy(maxEdge: Int, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.DisplayProxy =
        frame.displayProxy(maxEdge, exposureEv, cancelCheck)

    override fun writePng(destination: OutputStream, exposureEv: Float, cancelCheck: () -> Unit): PrecisionPng16.Info =
        frame.writePng(destination, exposureEv, cancelCheck)

    override fun writeTiff(
        destination: OutputStream,
        colorSpace: PrecisionTiff16.ColorSpace,
        exposureEv: Float,
        cancelCheck: () -> Unit
    ): PrecisionTiff16.Info = PrecisionTiff16.writeLinearRgb(
        frame.info.width, frame.info.height, destination, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
        hasAlpha = frame.info.hasAlpha, exposureEv = exposureEv, cancelCheck = cancelCheck
    ) { y, row ->
        frame.writeLinearRow(y, row, colorSpace, cancelCheck)
    }

    /** Exact provider bytes and the explicit source interpretation for a verified untagged PNG or TIFF. */
    data class Identity(
        val sha256: String, val byteLength: Long, val width: Int, val height: Int,
        val assignedSourceProfile: RegularWorkingProfile? = null
    ) {
        init {
            require(sha256.matches(sha256Pattern)) { "A canonical SHA-256 is required." }
            val limit = when {
                RegularRawCameraCapability.SONY_A7S_III_UNCOMPRESSED_14.matchesDimensions(width, height) ->
                    SonyTaggedArwSensor.MAX_BYTES
                RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14.matchesDimensions(width, height) ->
                    CanonCr2Layout.EOS_500D.sourceLimit
                else -> PrecisionPng16.MAX_SOURCE_BYTES
            }
            require(byteLength in 1L..limit.toLong()) {
                "Precision source length exceeds the supported limit."
            }
            val standardDimensions = PrecisionPng16.supportsStandardDimensions(width, height)
            require(standardDimensions || (assignedSourceProfile == null &&
                RegularRawCameraCapability.entries.any { it.matchesDimensions(width, height) })) {
                "Precision source dimensions exceed the supported limit."
            }
        }

        fun matchesFormat(format: RegularPrecisionFormat): Boolean {
            if (assignedSourceProfile != null && !format.supportsWorkingProfile()) return false
            return RegularRawCameraCapability.forFormat(format)?.acceptsIdentity(this)
                ?: PrecisionPng16.supportsStandardDimensions(width, height)
        }
    }

    internal sealed interface OpenResult {
        data class Opened(val source: RegularDevelopSource) : OpenResult

        data class AssignmentRequired internal constructor(val identity: Identity) : OpenResult {
            fun assign(profile: RegularWorkingProfile): Identity = identity.copy(assignedSourceProfile = profile)
        }
    }

    class SourceChanged : IOException("The 16-bit PNG source no longer matches the opened photo.")

    companion object {
        private val sha256Pattern = Regex("[a-f0-9]{64}")

        internal fun verifyOriginal(source: InputStream, expected: Identity, checkActive: () -> Unit) {
            val verified = HashedSource(source, expected.byteLength.toInt())
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkActive()
                if (verified.read(buffer) < 0) break
            }
            checkActive()
            if (verified.identity(expected.width, expected.height, expected.assignedSourceProfile) != expected) {
                throw SourceChanged()
            }
        }

        /**
         * Decodes and fingerprints a single stream through its validated EOF. If an expected
         * identity is provided, a changed source never returns a frame. The caller owns the stream.
         */
        fun open(
            source: InputStream,
            expected: Identity? = null,
            cancelCheck: () -> Unit = {}
        ): RegularPrecisionSource = openDecoded(source, expected, cancelCheck, decode = PrecisionPng16::read)

        /** Only a fresh picker may offer to assign a profile to fully verified untagged bytes. */
        fun openForPicker(source: InputStream, cancelCheck: () -> Unit = {}): OpenResult {
            val input = HashedSource(source)
            val opened = when (val image = PrecisionPng16.Frame.readForPicker(input, cancelCheck)) {
                is PrecisionPng16.PickerImage.Opened -> OpenResult.Opened(
                    RegularPrecisionSource(input.identity(image.frame.info), image.frame)
                )
                is PrecisionPng16.PickerImage.Untagged ->
                    OpenResult.AssignmentRequired(input.identity(image.width, image.height))
            }
            cancelCheck()
            return opened
        }

        internal fun openManaged(
            source: InputStream, expected: Identity?, cancelCheck: () -> Unit
        ): RegularPrecisionSource {
            val assignment = expected?.assignedSourceProfile
            if (assignment == null) {
                return openDecoded(source, expected, cancelCheck, decode = PrecisionPng16::readManaged)
            }
            return openDecoded(source, expected, cancelCheck, assignment) { input, checkActive ->
                PrecisionPng16.Frame.readAssigned(input, assignment.space, checkActive)
            }
        }

        internal fun openCatalog(
            source: InputStream, expected: Identity? = null, cancelCheck: () -> Unit = {}
        ): RegularPrecisionSource = openDecoded(source, expected, cancelCheck, decode = PrecisionPng16::readCatalog)

        private fun openDecoded(
            source: InputStream, expected: Identity?, cancelCheck: () -> Unit,
            assignment: RegularWorkingProfile? = null,
            decode: (InputStream, () -> Unit) -> PrecisionPng16.Frame
        ): RegularPrecisionSource {
            val input = HashedSource(source)
            val frame = decode(input, cancelCheck)
            val actual = input.identity(frame.info.width, frame.info.height, assignment)
            cancelCheck()
            if (expected != null && actual != expected) throw SourceChanged()
            return RegularPrecisionSource(actual, frame)
        }
    }

    internal class HashedSource(
        private val source: InputStream, private val maximumBytes: Int = PrecisionPng16.MAX_SOURCE_BYTES
    ) : InputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var length = 0
        private var atEnd = false

        override fun read(): Int {
            val value = source.read()
            if (value == -1) {
                atEnd = true
            } else {
                recordBytes(1)
                digest.update(value.toByte())
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
            // Permit a single byte beyond the limit only to distinguish a true EOF.
            val available = minOf(count, maximumBytes - length + 1)
            val actual = source.read(buffer, offset, available)
            if (actual == 0 && count > 0) {
                val single = read()
                if (single == -1) return -1
                buffer[offset] = single.toByte()
                return 1
            }
            if (actual == -1) {
                atEnd = true
            } else if (actual > 0) {
                recordBytes(actual)
                digest.update(buffer, offset, actual)
            }
            return actual
        }

        private fun recordBytes(bytes: Int) {
            if (bytes > maximumBytes - length) {
                throw IOException("Precision source exceeds the supported byte limit.")
            }
            length += bytes
        }

        fun identity(info: PrecisionPng16.Info): Identity = identity(info.width, info.height)

        fun identity(width: Int, height: Int, assignment: RegularWorkingProfile? = null): Identity {
            check(atEnd) { "Precision decoder must validate through source EOF." }
            val hex = "0123456789abcdef"
            val sha256 = buildString(64) {
                for (byte in digest.digest()) {
                    val value = byte.toInt() and 255
                    append(hex[value ushr 4])
                    append(hex[value and 15])
                }
            }
            return Identity(sha256, length.toLong(), width, height, assignment)
        }
    }
}
