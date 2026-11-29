package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import org.json.JSONObject

/** App-private, verified output owned by one frozen Collage request across picker attempts. */
internal class CollageExportStages(filesDirectory: File, private val journal: PendingExportJournal) {
    private val directory = File(filesDirectory, "pending-collage-stages")

    data class Stage(val file: File, val width: Int, val height: Int)
    private data class Proof(val bytes: Long, val sha256: String)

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
            return Stage(image, width, height)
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
            return Stage(File(complete, "image"), width, height)
        } finally {
            remove(staged)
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
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(65_536)
        file.inputStream().use { input ->
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count == -1) break
                total += count
                digest.update(buffer, 0, count)
            }
        }
        if (total == 0L || total != file.length()) throw IOException("Collage stage length changed.")
        return Proof(total, hex(digest.digest()))
    }

    private fun recipeHash(request: PendingExport) = hex(MessageDigest.getInstance("SHA-256")
        .digest((request.mime + "\n" + request.recipe).toByteArray(Charsets.UTF_8)))

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        val owned = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}(\\.part)?")
    }
}
