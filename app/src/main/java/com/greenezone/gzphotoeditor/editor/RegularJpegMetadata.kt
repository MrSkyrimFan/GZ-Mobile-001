package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.json.JSONObject

/** An explicit, small EXIF allowlist for a freshly rendered JPEG. */
internal object RegularJpegMetadata {
    const val MAX_SOURCE_BYTES = 56L * 1024 * 1024
    const val DATE_PATTERN = "YYYY:MM:DD HH:MM:SS"
    private val dateShape = Regex("[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")
    private val dateFormat = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    enum class Field(val key: String, val tag: String, val label: String, val max: Int) {
        CAPTURE_DATE("captureDate", ExifInterface.TAG_DATETIME_ORIGINAL, "Capture date", 19),
        CAMERA_MAKE("cameraMake", ExifInterface.TAG_MAKE, "Camera maker", 64),
        CAMERA_MODEL("cameraModel", ExifInterface.TAG_MODEL, "Camera model", 64),
        DESCRIPTION("description", ExifInterface.TAG_IMAGE_DESCRIPTION, "Description", 240),
        ARTIST("artist", ExifInterface.TAG_ARTIST, "Artist", 96),
        COPYRIGHT("copyright", ExifInterface.TAG_COPYRIGHT, "Copyright", 160);

        fun valid(value: String): Boolean {
            if (value.isEmpty() || value.length > max || value.trim() != value || value.any { it !in ' '..'~' }) {
                return false
            }
            if (this != CAPTURE_DATE) return true
            if (!dateShape.matches(value)) return false
            return runCatching { LocalDateTime.parse(value, dateFormat).year in 1..9999 }.getOrDefault(false)
        }
    }

    data class Source(val sha256: String, val bytes: Long) {
        init {
            require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' } &&
                bytes in 1..MAX_SOURCE_BYTES) { "Invalid JPEG source identity." }
        }
    }

    class Selection(val source: Source, values: Map<Field, String>) {
        val values: Map<Field, String> = java.util.Collections.unmodifiableMap(LinkedHashMap(values))

        init {
            require(this.values.isNotEmpty() && this.values.all { (field, value) -> field.valid(value) }) {
                "Invalid JPEG metadata selection."
            }
        }

        fun encode(): JSONObject = JSONObject()
            .put("sha256", source.sha256)
            .put("bytes", source.bytes)
            .put("fields", JSONObject().apply {
                for (field in Field.entries) values[field]?.let { put(field.key, it) }
            })

        companion object {
            fun decode(json: JSONObject): Selection {
                require(json.length() == 3)
                val length = when (val value = json.get("bytes")) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> throw IllegalArgumentException("Invalid JPEG source length.")
                }
                val source = Source(json.get("sha256") as String, length)
                val fields = json.getJSONObject("fields")
                val values = Field.entries.filter { fields.has(it.key) }
                    .associateWith { fields.get(it.key) as String }
                require(fields.length() == values.size)
                return Selection(source, values)
            }
        }
    }

    data class Inspection(val source: Source, val orientation: Int, val values: Map<Field, String>) {
        val orientationText: String
            get() = when (orientation) {
                ExifInterface.ORIENTATION_NORMAL -> "Normal"
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> "Mirrored horizontally"
                ExifInterface.ORIENTATION_ROTATE_180 -> "180°"
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> "Mirrored vertically"
                ExifInterface.ORIENTATION_TRANSPOSE -> "Transposed"
                ExifInterface.ORIENTATION_ROTATE_90 -> "90° clockwise"
                ExifInterface.ORIENTATION_TRANSVERSE -> "Mirrored and rotated"
                ExifInterface.ORIENTATION_ROTATE_270 -> "270° clockwise"
                else -> "Unspecified"
            }
    }

    fun inspect(
        context: Context, source: Uri, expected: Source? = null, checkActive: () -> Unit = {}
    ): Inspection = snapshot(context, source, expected, checkActive).use { snapshot ->
        checkActive()
        val metadata = ExifInterface(snapshot.file.path)
        val orientation = metadata.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        val visible = Field.entries.mapNotNull { field ->
            val raw = metadata.getAttribute(field.tag)?.trim() ?: return@mapNotNull null
            // Only show a bounded, printable preview. The write allowlist has its own validation.
            val display = raw.take(field.max + 1).map { if (it.isISOControl()) ' ' else it }.joinToString("")
            if (display.isEmpty()) null else field to display
        }.toMap()
        checkActive()
        Inspection(snapshot.source, orientation, visible)
    }

    /** Decode the same, hash-verified bytes that were inspected before the picker opened. */
    fun decodeVerified(
        context: Context, source: Uri, expected: Source, maxEdge: Int, maxPixels: Long, checkActive: () -> Unit = {}
    ): Bitmap = snapshot(context, source, expected, checkActive).use { snapshot ->
        val bitmap = ImagePipeline.decodeSource(ImageDecoder.createSource(snapshot.file), maxEdge, maxPixels)
        try {
            checkActive()
            bitmap
        } catch (problem: Throwable) {
            bitmap.recycle()
            throw problem
        }
    }

    /** Encode and verify the rendered file locally before any destination can be truncated. */
    fun writeStaged(
        directory: File, bitmap: Bitmap, settings: ExportSettings, selection: Selection,
        openDestination: () -> OutputStream?, checkActive: () -> Unit = {}
    ) {
        require(settings.format == ImageExportFormat.JPEG)
        val file = File.createTempFile("regular-metadata-output-", ".jpg", directory)
        try {
            checkActive()
            val complete = file.outputStream().buffered().use { ImageExportWriter.write(bitmap, settings, it) }
            if (!complete) throw IOException("JPEG encoder returned no complete image.")
            checkActive()
            val exif = ExifInterface(file.path)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            for ((field, value) in selection.values) exif.setAttribute(field.tag, value)
            exif.saveAttributes()
            val verified = ExifInterface(file.path)
            if (verified.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != ExifInterface.ORIENTATION_NORMAL ||
                Field.entries.any { verified.getAttribute(it.tag) != selection.values[it] }) {
                throw IOException("The staged JPEG metadata could not be verified.")
            }
            checkActive()
            copyStagedImage(file, openDestination, checkActive)
        } finally {
            file.delete()
        }
    }

    private class Snapshot(val file: File, val source: Source) : Closeable {
        override fun close() { file.delete() }
    }

    private fun snapshot(context: Context, uri: Uri, expected: Source?, checkActive: () -> Unit): Snapshot {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
        val file = File.createTempFile("regular-metadata-source-", ".jpg", context.cacheDir)
        try {
            checkActive()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            val limit = expected?.bytes ?: MAX_SOURCE_BYTES
            var count = 0L
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The JPEG source is unavailable.")
            input.use { source ->
                file.outputStream().use { output ->
                    while (true) {
                        checkActive()
                        val size = source.read(buffer, 0, minOf(buffer.size.toLong(), limit - count + 1).toInt())
                        if (size < 0) break
                        if (size == 0) throw IOException("The JPEG source stream supplied no bytes.")
                        count += size
                        if (count > limit) throw IOException(if (expected == null) "The JPEG exceeds the size limit."
                            else "The JPEG source changed after its metadata was selected.")
                        digest.update(buffer, 0, size)
                        output.write(buffer, 0, size)
                    }
                }
            }
            if (count < 4 || file.inputStream().use { it.read() != 255 || it.read() != 216 || it.read() != 255 }) {
                throw IOException("Metadata inspection currently supports JPEG source photos.")
            }
            val sha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val actual = Source(sha, count)
            if (expected != null && actual != expected) {
                throw IOException("The JPEG source changed after its metadata was selected.")
            }
            checkActive()
            return Snapshot(file, actual)
        } catch (problem: Throwable) {
            file.delete()
            throw problem
        }
    }
}
