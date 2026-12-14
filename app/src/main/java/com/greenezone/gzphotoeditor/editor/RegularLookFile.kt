package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** GZLK v1 stores a display name and a source-independent Grade, with a SHA-256 footer. */
internal object RegularLookFile {
    const val MIME = "application/octet-stream"
    const val EXTENSION = ".gzlook"
    const val MAX_NAME_LENGTH = 28
    private const val MAX_NAME_BYTES = MAX_NAME_LENGTH * 4
    private const val MAX_FILE_BYTES = 512
    private const val MAGIC = 0x475a4c4b
    private const val VERSION = 1
    private const val CHECKSUM_BYTES = 32

    // The v1 field order is frozen even if the editor catalog adds or rearranges controls.
    private val controls = run {
        val names = listOf(
            "Exposure", "Contrast", "Highlights", "Shadows", "Whites", "Blacks", "Gamma",
            "Saturation", "Vibrance", "Temperature", "Tint", "Hue", "Red balance", "Green balance",
            "Blue balance", "Clarity", "Texture", "Sharpen", "Sharpen threshold", "Noise reduction",
            "Fade", "Vignette", "Grain", "Shadow red", "Shadow green", "Shadow blue", "Midtone red",
            "Midtone green", "Midtone blue", "Highlight red", "Highlight green", "Highlight blue"
        ) + listOf("Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta").flatMap { band ->
            listOf("$band hue", "$band saturation", "$band luminance")
        }
        val available = ControlCatalog.all.associateBy(Control::name)
        names.map(available::getValue)
    }
    private val curves = listOf(CurveChannel.MASTER, CurveChannel.RED, CurveChannel.GREEN, CurveChannel.BLUE)

    fun isNameOverLimit(proposal: String): Boolean = canonicalName(proposal).length > MAX_NAME_LENGTH

    private fun canonicalName(proposal: String): String = Normalizer.normalize(proposal.trim().replace(Regex("\\s+"), " "), Normalizer.Form.NFC)

    fun normalizedName(proposal: String): String? {
        val name = canonicalName(proposal)
        if (name.isEmpty() || name.length > MAX_NAME_LENGTH || !Charsets.UTF_8.newEncoder().canEncode(name)) return null
        var at = 0
        while (at < name.length) {
            val point = name.codePointAt(at)
            if (Character.isISOControl(point) || Character.getType(point) == Character.FORMAT.toInt()) return null
            at += Character.charCount(point)
        }
        return name
    }

    fun nameKey(name: String): String = (normalizedName(name) ?: Normalizer.normalize(name, Normalizer.Form.NFC))
        .uppercase(Locale.ROOT).lowercase(Locale.ROOT)

    fun adjustedFields(grade: Grade): List<String> =
        controls.filter { it.read(grade) != 0f }.map(Control::name) +
            curves.filter { CurveMath.get(grade, it) != CurvePoints() }.map { it.title + " curve" }

    fun encode(look: Look): ByteArray {
        val name = requireNotNull(normalizedName(look.name)) { "The saved look needs a portable name." }
        val label = name.toByteArray(Charsets.UTF_8)
        require(look.grade.colorMix.size == 8)
        val wire = ByteArrayOutputStream(MAX_FILE_BYTES)
        DataOutputStream(wire).use { data ->
            data.writeInt(MAGIC)
            data.writeShort(VERSION)
            data.writeShort(label.size)
            data.write(label)
            for (control in controls) {
                val value = control.read(look.grade)
                require(value in control.min..control.max)
                data.writeInt(value.toRawBits())
            }
            for (channel in curves) {
                val points = CurveMath.get(look.grade, channel).values
                require(points.size == 5 && points.all { it in 0f..1f })
                points.forEach { data.writeInt(it.toRawBits()) }
            }
            data.write(digest(wire.toByteArray()))
        }
        return wire.toByteArray()
    }

    /** Reads to physical EOF without retaining the supplied Android stream. */
    fun decode(source: InputStream, checkActive: () -> Unit = {}): Look {
        val bytes = ByteArray(MAX_FILE_BYTES + 1)
        var length = 0
        while (length < bytes.size) {
            checkActive()
            val count = source.read(bytes, length, bytes.size - length)
            if (count == -1) break
            verify(count > 0)
            length += count
        }
        verify(length in (8 + 1 + CHECKSUM_BYTES)..MAX_FILE_BYTES)
        val bodyLength = length - CHECKSUM_BYTES
        val body = bytes.copyOf(bodyLength)
        verify(MessageDigest.isEqual(digest(body), bytes.copyOfRange(bodyLength, length)))
        val data = DataInputStream(body.inputStream())
        verify(data.readInt() == MAGIC && data.readUnsignedShort() == VERSION)
        val nameLength = data.readUnsignedShort()
        val gradeBytes = 4 * (controls.size + 5 * curves.size)
        verify(nameLength in 1..MAX_NAME_BYTES && bodyLength == 8 + nameLength + gradeBytes)
        val label = ByteArray(nameLength).also(data::readFully)
        val name = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(label)).toString()
        } catch (error: CharacterCodingException) {
            throw IOException("The saved look name is unreadable.", error)
        }
        verify(normalizedName(name) == name)
        var grade = Grade()
        for (control in controls) {
            val value = Float.fromBits(data.readInt())
            verify(value in control.min..control.max)
            grade = control.write(grade, value)
        }
        for (channel in curves) {
            val points = List(5) { Float.fromBits(data.readInt()) }
            verify(points.all { it in 0f..1f })
            grade = CurveMath.put(grade, channel, CurvePoints(points))
        }
        checkActive()
        return Look(name, grade)
    }

    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun verify(condition: Boolean) {
        if (!condition) throw IOException("This saved look file is unsupported or damaged.")
    }
}
