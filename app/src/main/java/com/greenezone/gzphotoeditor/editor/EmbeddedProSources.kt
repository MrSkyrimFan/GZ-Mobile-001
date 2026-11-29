package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Private immutable sources for native Pro packages, separate from rendered derivatives. */
internal object EmbeddedProSources {
    private const val FOLDER = "pro-package-sources-v1"
    private const val URI_ROOT = "pro-package-sources"
    private const val ACCEPTED = "accepted-v1"
    private const val MAX_VAULT_BYTES = 512L * 1024 * 1024
    internal const val STORAGE_RESERVE = 72L * 1024 * 1024
    private const val STALE_STAGE_AGE_MS = 24L * 60 * 60 * 1000
    private val originalName = Regex("([0-9a-f]{64})-([1-9][0-9]{0,4})x([1-9][0-9]{0,4})\\.img")
    private val lock = Any()
    private val reservations = mutableMapOf<File, Long>()
    private val publishing = mutableSetOf<File>()

    class Staged internal constructor(
        private val context: Context,
        private val folder: File,
        private val recipe: EmbeddedProProjectFile.Recipe
    ) : Closeable {
        private var sealed = false

        internal fun original(digest: String): File =
            File(folder, originalName(recipe.originals.single { it.sha256 == digest }))

        internal fun artwork(digest: String): File {
            require(NativeWorkFiles.validSha(digest))
            return File(folder, "$digest.sticker")
        }

        internal fun seal(checkActive: () -> Unit) {
            checkActive()
            NativeWorkFiles.syncDirectory(folder)
            sealed = true
        }

        fun publish(checkActive: () -> Unit): Published {
            check(sealed)
            if (!ProMath.valid(recipe.project.document)) throw NativeWorkUnavailable()
            val root = checkNotNull(folder.parentFile)
            val destination = synchronized(lock) {
                checkActive()
                if (folder !in reservations || !directory(folder)) throw NativeWorkUnavailable()
                val output = File(root, UUID.randomUUID().toString())
                if (output.exists()) throw NativeWorkUnavailable()
                Files.move(folder.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reservations.remove(folder)
                publishing.add(output)
                output
            }
            try {
                NativeWorkFiles.syncDirectory(root)
                val uris = recipe.originals.associate { reference ->
                    checkActive()
                    val file = File(destination, originalName(reference))
                    if (!NativeWorkFiles.regular(file) || file.length() != reference.bytes ||
                        NativeWorkFiles.digest(file, ProMaskSource.MAX_BYTES) != reference.sha256) {
                        throw NativeWorkUnavailable()
                    }
                    val uri = FileProvider.getUriForFile(context, authority(context), file)
                    if (proof(context, uri) != reference) throw NativeWorkUnavailable()
                    context.contentResolver.openFileDescriptor(uri, "r")?.close()
                        ?: throw NativeWorkUnavailable()
                    reference.sha256 to uri.toString()
                }
                val installed = recipe.relocate(uris)
                checkActive()
                return Published(installed, recipe.selectedLayerId, destination)
            } catch (failure: Throwable) {
                synchronized(lock) {
                    publishing.remove(destination)
                    removeBatch(destination)
                }
                throw failure
            }
        }

        override fun close() = synchronized(lock) {
            if (reservations.remove(folder) != null) removeBatch(folder)
        }
    }

    class Published internal constructor(
        val project: ProStore.SavedProject,
        val selectedLayerId: String?,
        private val folder: File
    ) {
        /** Persist source acceptance before revoking the preceding work's recovery. */
        fun prepareAdoption(): Unit = synchronized(lock) {
            if (folder !in publishing) throw NativeWorkUnavailable()
            val marker = File(folder, ACCEPTED)
            if (!marker.createNewFile()) throw NativeWorkUnavailable()
            try {
                FileOutputStream(marker).use { it.fd.sync() }
                NativeWorkFiles.syncDirectory(folder)
            } catch (failure: Throwable) {
                marker.delete()
                throw failure
            }
        }

        /** No fallible disk write follows the final document ownership check. */
        fun adopted() {
            synchronized(lock) { publishing.remove(folder) }
        }

        fun discardUnadopted() = synchronized(lock) {
            if (publishing.remove(folder)) removeBatch(folder)
        }
    }

    internal fun reserve(
        context: Context, recipe: EmbeddedProProjectFile.Recipe, bytes: Long, checkActive: () -> Unit
    ): Staged = synchronized(lock) {
        checkActive()
        require(bytes in 0..EmbeddedProProjectFile.MAX_BYTES)
        val root = File(context.filesDir, FOLDER)
        NativeWorkFiles.mkdir(root)
        if (!directory(root)) throw NativeWorkUnavailable()
        NativeWorkFiles.syncDirectory(context.filesDir)
        val reserved = reservations.values.sum()
        var total = reserved
        for (batch in root.listFiles() ?: throw NativeWorkUnavailable()) {
            if (batch in reservations || !directory(batch)) continue
            val stageId = batch.name.removePrefix("stage-")
            if (stageId != batch.name && validId(stageId) &&
                batch.lastModified() < System.currentTimeMillis() - STALE_STAGE_AGE_MS) {
                removeBatch(batch)
            }
            if (directory(batch)) {
                total += (batch.listFiles() ?: throw NativeWorkUnavailable())
                    .filter { NativeWorkFiles.regular(it) }.sumOf(File::length)
            }
        }
        if (total > MAX_VAULT_BYTES - bytes || root.usableSpace - reserved < bytes + STORAGE_RESERVE) {
            throw IOException("There is not enough storage to keep the Pro package originals.")
        }
        val pending = File(root, "stage-" + UUID.randomUUID())
        if (!pending.mkdir()) throw NativeWorkUnavailable()
        reservations[pending] = bytes
        Staged(context, pending, recipe)
    }

    /** A typed fingerprint from a canonical private source path, for render and re-export fences. */
    fun proof(context: Context, uri: Uri): ProMaskSourceRef? {
        val segments = uri.pathSegments
        if (uri.authority != authority(context) || segments.firstOrNull() != URI_ROOT) return null
        if (uri.scheme != "content" || uri.query != null || uri.fragment != null || segments.size != 3) {
            throw NativeWorkUnavailable()
        }
        val id = segments[1]
        val filename = segments[2]
        val match = originalName.matchEntire(filename) ?: throw NativeWorkUnavailable()
        if (!validId(id) || uri.encodedPath != "/$URI_ROOT/$id/$filename") throw NativeWorkUnavailable()
        val root = File(context.filesDir, FOLDER)
        val batch = File(root, id)
        val file = File(batch, filename)
        if (!directory(root) || !directory(batch) || !NativeWorkFiles.regular(file) ||
            file.length() !in 1..ProMaskSource.MAX_BYTES) throw NativeWorkUnavailable()
        val (sha, width, height) = match.destructured
        return ProMaskSourceRef(sha, file.length(), ProPixelSize(width.toInt(), height.toInt()))
    }

    fun isAcceptedSource(context: Context, uri: Uri): Boolean = synchronized(lock) {
        if (proof(context, uri) == null) return@synchronized false
        val folder = File(File(context.filesDir, FOLDER), uri.pathSegments[1])
        folder !in publishing && accepted(folder)
    }

    fun packagedArtworkCandidates(context: Context, digest: String): List<File> = synchronized(lock) {
        require(NativeWorkFiles.validSha(digest))
        val root = File(context.filesDir, FOLDER)
        if (!directory(root)) return@synchronized emptyList()
        root.listFiles().orEmpty().asSequence()
            .filter { validId(it.name) && it !in publishing && directory(it) && accepted(it) }
            .map { File(it, "$digest.sticker") }
            .filter { NativeWorkFiles.regular(it) && it.length() in 1..RegularCustomStickerStore.MAX_ENCODED }
            .toList()
    }

    private fun accepted(folder: File): Boolean {
        val marker = File(folder, ACCEPTED)
        return NativeWorkFiles.regular(marker) && marker.length() == 0L
    }

    private fun originalName(ref: ProMaskSourceRef): String =
        "${ref.sha256}-${ref.size.width}x${ref.size.height}.img"

    private fun validId(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    private fun authority(context: Context): String = context.packageName + ".nativework"

    private fun directory(file: File): Boolean = Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun removeBatch(folder: File) {
        if (!directory(folder)) return
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && (file.name == ACCEPTED || originalName.matches(file.name) ||
                    (file.extension == "sticker" && NativeWorkFiles.validSha(file.nameWithoutExtension)))) file.delete()
        }
        folder.delete()
    }
}
