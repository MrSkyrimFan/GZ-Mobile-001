package com.greenezone.gzphotoeditor.editor

import android.content.ContentResolver
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import org.json.JSONObject

/** App-private, verified output owned by one frozen Collage request across picker attempts. */
internal class CollageExportStages(filesDirectory: File, private val journal: PendingExportJournal) {
    private val directory = File(filesDirectory, "pending-collage-stages")

    data class Stage(val file: File, val width: Int, val height: Int, val bytes: Long, val sha256: String)
    private data class Proof(val bytes: Long, val sha256: String)

    fun destinationMatchesSource(resolver: ContentResolver, destination: Uri, sources: List<Uri>): Boolean {
        fun canonical(uri: Uri) = try {
            resolver.canonicalize(uri) ?: uri
        } catch (_: Exception) {
            uri
        }

        fun fileKey(uri: Uri): Pair<Long, Long>? = try {
            resolver.openFileDescriptor(uri, "r")?.use {
                val stat = Os.fstat(it.fileDescriptor)
                if (OsConstants.S_ISREG(stat.st_mode)) stat.st_dev to stat.st_ino else null
            }
        } catch (_: Exception) {
            null
        }

        val canonicalDestination = canonical(destination)
        val destinationFile = fileKey(destination)
        return sources.distinct().any { source ->
            source == destination || canonical(source) == canonicalDestination ||
                destinationFile != null && fileKey(source) == destinationFile
        }
    }

    private fun complete(request: PendingExport) = File(directory, request.stageKey)
    private fun partial(request: PendingExport) = File(directory, request.id + ".part")

    fun read(request: PendingExport, checkActive: () -> Unit): Stage? {
        val completed = complete(request)
        if (!completed.exists()) return null
        try {
            val metadata = File(completed, "verified.json")
            if (metadata.length() !in 1L..1024L) throw IOException("Invalid collage stage receipt.")
            val record = JSONObject(metadata.readText(Charsets.UTF_8))
            val image = File(completed, "image")
            val proof = proof(image, checkActive)
            if (record.length() != 6 || record.getInt("version") != 1 ||
                record.getString("recipe") != recipeHash(request) ||
                record.getLong("bytes") != proof.bytes || record.getString("sha256") != proof.sha256) {
                throw IOException("Collage stage identity changed.")
            }
            val width = record.getInt("width")
            val height = record.getInt("height")
            require(width > 0 && height > 0)
            return Stage(image, width, height, proof.bytes, proof.sha256)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException("The saved collage output could not be verified. Discard this export to render a new copy.", failure)
        }
    }

    fun write(
        request: PendingExport,
        width: Int,
        height: Int,
        checkActive: () -> Unit,
        encode: (OutputStream) -> Boolean
    ): Stage {
        require(width > 0 && height > 0)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not open collage export storage.")
        val staged = partial(request)
        if (!staged.mkdir()) throw IOException("Could not create a private collage export stage.")
        val complete = complete(request)
        try {
            val image = File(staged, "image")
            FileOutputStream(image).use { file ->
                val output = file.buffered()
                if (!encode(output)) throw IOException("Image encoder returned no complete collage.")
                output.flush()
                file.fd.sync()
            }
            val proof = proof(image, checkActive)
            val bytes = JSONObject().put("version", 1).put("recipe", recipeHash(request))
                .put("bytes", proof.bytes).put("sha256", proof.sha256)
                .put("width", width).put("height", height).toString().toByteArray(Charsets.UTF_8)
            FileOutputStream(File(staged, "verified.json")).use { file ->
                file.write(bytes)
                file.fd.sync()
            }
            journal.publishCollageStage(request) {
                checkActive()
                if (complete.exists()) throw IOException("A completed collage stage already exists.")
                Files.move(staged.toPath(), complete.toPath(), ATOMIC_MOVE)
            }
            return Stage(File(complete, "image"), width, height, proof.bytes, proof.sha256)
        } finally {
            remove(staged)
        }
    }

    fun verifyDestination(stage: Stage, open: () -> InputStream?, checkActive: () -> Unit) {
        val actual = open()?.use { proof(it, stage.bytes, checkActive) }
            ?: throw IOException("The destination could not be reopened to confirm the saved collage.")
        if (actual.bytes != stage.bytes || actual.sha256 != stage.sha256) {
            throw IOException("The destination did not return the same bytes as the saved collage.")
        }
    }

    fun delete(request: PendingExport) {
        remove(partial(request))
        remove(complete(request))
    }

    fun reconcile(active: PendingExport?) {
        val retained = active?.let { setOf(complete(it).name, partial(it).name) }.orEmpty()
        directory.listFiles()?.forEach { child ->
            if (owned.matches(child.name) && child.name !in retained) remove(child)
        }
    }

    private fun remove(folder: File) {
        File(folder, "image").delete()
        File(folder, "verified.json").delete()
        folder.delete()
    }

    private fun proof(file: File, checkActive: () -> Unit): Proof {
        val expected = file.length()
        val result = file.inputStream().use { proof(it, expected, checkActive) }
        if (expected == 0L || result.bytes != expected || file.length() != expected) {
            throw IOException("Collage stage length changed.")
        }
        return result
    }

    private fun proof(input: InputStream, maxBytes: Long, checkActive: () -> Unit): Proof {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(65_536)
        while (true) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - total + 1).toInt())
            if (count == -1) break
            total += count
            if (total > maxBytes) throw IOException("Destination exceeds the exact saved collage length.")
            digest.update(buffer, 0, count)
        }
        return Proof(total, hex(digest.digest()))
    }

    private fun recipeHash(request: PendingExport) = hex(MessageDigest.getInstance("SHA-256")
        .digest((request.mime + "\n" + request.recipe).toByteArray(Charsets.UTF_8)))

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        val owned = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}(\\.part)?")
    }
}
