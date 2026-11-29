package com.greenezone.gzphotoeditor.editor

import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Bounded OpenCV FileStorage JSON subset for one pinhole camera, calibrated on the original lattice. */
internal object OpenCvLensProfile {
    const val MAX_BYTES = 64 * 1024

    fun read(
        input: InputStream, width: Int, height: Int, checkActive: () -> Unit = {}
    ): RegularLensProfile {
        val bytes = ByteArray(MAX_BYTES + 1)
        var length = 0
        while (length < bytes.size) {
            checkActive()
            val read = input.read(bytes, length, minOf(4096, bytes.size - length))
            if (read < 0) break
            require(read > 0) { "The calibration file stopped reading." }
            length += read
        }
        checkActive()
        require(length in 1..MAX_BYTES) { "This calibration file exceeds its supported size." }
        val json = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, length)).toString()
        var imageWidth: Int? = null
        var imageHeight: Int? = null
        var cameraMatrix: Matrix? = null
        var distortionMatrix: Matrix? = null
        var explicitPinhole = false
        JsonReader(StringReader(json)).use { reader ->
            reader.fields { name ->
                when (name) {
                    "image_width" -> imageWidth = reader.integer()
                    "image_height" -> imageHeight = reader.integer()
                    "camera_matrix" -> cameraMatrix = reader.matrix()
                    "distortion_coefficients" -> distortionMatrix = reader.matrix()
                    "fisheye_model" -> {
                        val pinhole = if (reader.peek() == JsonToken.BOOLEAN) !reader.nextBoolean()
                            else reader.integer() == 0
                        require(pinhole) { "Fisheye lens profiles are unsupported." }
                        explicitPinhole = true
                    }
                    "camera_model", "model" -> {
                        require(reader.peek() == JsonToken.STRING && reader.nextString() == "pinhole") {
                            "This calibration does not declare a supported pinhole camera."
                        }
                        explicitPinhole = true
                    }
                    "distortion_model" -> {
                        require(reader.peek() == JsonToken.STRING) { "Invalid distortion model." }
                        require(reader.nextString() in setOf("pinhole", "brown-conrady", "plumb_bob")) {
                            "This calibration uses an unsupported distortion model."
                        }
                        explicitPinhole = true
                    }
                    else -> reader.skipMetadata(0)
                }
            }
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected data after the calibration." }
        }
        checkActive()
        require(imageWidth == width && imageHeight == height) {
            "The calibration dimensions must match the original photo."
        }
        val matrix = requireNotNull(cameraMatrix)
        require(matrix.rows == 3 && matrix.columns == 3)
        val k = matrix.values
        require(k[1] == 0.0 && k[3] == 0.0 && k[6] == 0.0 && k[7] == 0.0 && k[8] == 1.0) {
            "The camera matrix must use zero skew and standard pixel coordinates."
        }
        val distortion = requireNotNull(distortionMatrix)
        val d = distortion.values
        require((distortion.rows == 1 || distortion.columns == 1) &&
            (d.size == 5 || d.size == 4 && explicitPinhole)) {
            "Use five pinhole coefficients, or four with an explicit pinhole model."
        }

        val digest = MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, length) }
            .digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        return RegularLensProfile(digest, width, height, k[0], k[4], k[2], k[5],
            d[0], d[1], d[2], d[3], d.getOrElse(4) { 0.0 })
    }

    private data class Matrix(val rows: Int, val columns: Int, val values: List<Double>)

    private fun JsonReader.matrix(): Matrix {
        var rows: Int? = null
        var columns: Int? = null
        var precision: String? = null
        var values: List<Double>? = null
        fields { name ->
            when (name) {
                "type_id" -> require(peek() == JsonToken.STRING && nextString() == "opencv-matrix")
                "rows" -> rows = integer()
                "cols" -> columns = integer()
                "dt" -> {
                    require(peek() == JsonToken.STRING)
                    precision = nextString()
                }
                "data" -> {
                    beginArray()
                    val samples = ArrayList<Double>(9)
                    while (hasNext()) {
                        require(samples.size < 9 && peek() == JsonToken.NUMBER)
                        samples += nextDouble().also { require(it.isFinite()) }
                    }
                    endArray()
                    values = samples
                }
                else -> throw IllegalArgumentException("Unsupported camera matrix field.")
            }
        }
        val h = requireNotNull(rows)
        val w = requireNotNull(columns)
        val data = requireNotNull(values)
        val type = requireNotNull(precision)
        require(h in 1..5 && w in 1..5 && data.size == h * w && type in setOf("f", "d"))
        val scalarValues = data.map {
            val value = if (type == "f") it.toFloat().toDouble() else it
            require(value.isFinite())
            if (value == 0.0) 0.0 else value
        }
        return Matrix(h, w, scalarValues)
    }

    private fun JsonReader.integer(): Int {
        require(peek() == JsonToken.NUMBER)
        return requireNotNull(nextString().toIntOrNull())
    }

    private inline fun JsonReader.fields(visit: (String) -> Unit) {
        beginObject()
        val seen = HashSet<String>()
        while (hasNext()) {
            val name = nextName()
            require(name.length in 1..80 && seen.size < 64 && seen.add(name)) {
                "The calibration has a repeated or invalid field."
            }
            visit(name)
        }
        endObject()
    }

    private fun JsonReader.skipMetadata(depth: Int): Unit {
        require(depth <= 12) { "The calibration metadata is too deeply nested." }
        when (peek()) {
            JsonToken.BEGIN_ARRAY -> {
                beginArray()
                while (hasNext()) skipMetadata(depth + 1)
                endArray()
            }
            JsonToken.BEGIN_OBJECT -> fields { skipMetadata(depth + 1) }
            else -> skipValue()
        }
    }
}
