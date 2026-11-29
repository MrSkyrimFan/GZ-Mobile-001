package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** The last completed, source-verified tile edit, separate from named projects and export retries. */
internal object CollageTileRecoveryStore {
    private const val LEGACY_MAGIC = "GZ-COLLAGE-TILE-1"
    private const val MAGIC = "GZ-COLLAGE-TILE-2"
    private const val MAX_RECORD_BYTES = CollageStore.MAX_BYTES + 256L
    private const val PATH = "gz_collage_last_tile"
    private val empty = "$LEGACY_MAGIC\n".toByteArray(UTF_8)

    data class Draft(val ownerId: String, val selectedTileId: String, val document: CollageDocument) {
        init {
            val id = UUID.fromString(ownerId)
            require(id.toString() == ownerId && id != UUID(0, 0))
            require(document.photos.all { it.sourceIdentity != null })
            val ids = document.photos.map { it.id }
            require(ids.all { it.length in 1..64 } && ids.toSet().size == ids.size)
            require(selectedTileId in ids)
        }

        fun verifySources(context: Context, checkActive: () -> Unit) {
            val sources = document.photos.map { it.uri to checkNotNull(it.sourceIdentity) }.distinct()
            for ((uri, identity) in sources) {
                ProMaskSource.snapshot(context, Uri.parse(uri), identity, checkActive).close()
            }
        }
    }

    data class Snapshot(val draft: Draft?, val version: String?)

    private fun path(context: Context) = File(context.filesDir, PATH)

    @Synchronized
    fun read(context: Context): Snapshot = read(path(context))

    @Synchronized
    fun publish(context: Context, expected: Snapshot, draft: Draft, checkActive: () -> Unit): Snapshot {
        val file = path(context)
        if (read(file).version != expected.version) throw IOException("The last tile edit changed.")
        val bytes = encode(draft)
        checkActive()
        val version = NamedProjectIdentity.publish(file, bytes, MAX_RECORD_BYTES) { base, encoded, cap ->
            checkActive()
            NamedProjectIdentity.verify(base, encoded, cap)
            checkActive()
        }
        return Snapshot(draft, version)
    }

    /** Retire only the active owner's checkpoint or the exact checkpoint it recovered. */
    @Synchronized
    fun discardOwned(context: Context, ownerId: String, recoveredVersion: String?) {
        val file = path(context)
        val previous = read(file)
        val draft = previous.draft ?: return
        if (draft.ownerId == ownerId || previous.version == recoveredVersion)
            NamedProjectIdentity.publish(file, empty, MAX_RECORD_BYTES)
    }

    private fun encode(draft: Draft): ByteArray {
        val payload = CollageStore.encode(draft.document)
        require(CollageStore.decode(payload) == draft.document)
        val recipe = payload.toByteArray(UTF_8)
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeUTF(MAGIC)
                output.writeUTF(UUID.randomUUID().toString())
                output.writeUTF(draft.ownerId)
                output.writeUTF(draft.selectedTileId)
                output.writeInt(recipe.size)
                output.write(recipe)
            }
        }.toByteArray()
    }

    private fun read(file: File): Snapshot {
        val payload = NamedProjectIdentity.readPayload(file, MAX_RECORD_BYTES) { input, length ->
            if (length == empty.size.toLong()) {
                val marker = ByteArray(empty.size)
                DataInputStream(input).readFully(marker)
                if (marker.contentEquals(empty)) return@readPayload Snapshot(null, null)
                return@readPayload null
            }
            val stream = DataInputStream(input)
            when (stream.readUTF()) {
                MAGIC -> {
                    val id = stream.readUTF()
                    val publication = UUID.fromString(id)
                    if (publication == UUID(0L, 0L) || publication.toString() != id) return@readPayload null
                }
                LEGACY_MAGIC -> Unit
                else -> return@readPayload null
            }
            val owner = stream.readUTF()
            val tile = stream.readUTF()
            val recipeLength = stream.readInt()
            if (recipeLength !in 1..CollageStore.MAX_BYTES || recipeLength >= length)
                return@readPayload null
            val recipe = ByteArray(recipeLength)
            stream.readFully(recipe)
            if (stream.read() != -1) return@readPayload null
            val document = CollageStore.decode(recipe.toString(UTF_8)) ?: return@readPayload null
            if (!CollageStore.encode(document).toByteArray(UTF_8).contentEquals(recipe))
                return@readPayload null
            Snapshot(Draft(owner, tile, document), null)
        }
        if (payload != null) return payload.content.copy(version = payload.version)
        if (file.exists() || File(file.path + ".bak").exists())
            throw IOException("The last tile edit is damaged.")
        return Snapshot(null, null)
    }
}
