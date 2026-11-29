package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.Closeable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Exact provider snapshots for one source set. The rendered bitmaps remain raster-owned. */
internal class CollageSourceSnapshots(
    private val context: Context
) : Closeable {
    private data class Key(val uri: String, val identity: ProMaskSourceRef)

    private val renders = Mutex()
    private val stickers = regularStickerBitmaps(context)
    private val entries = mutableMapOf<Key, ProMaskSource.Snapshot>()
    private var bytes = 0L
    private var rendering = false
    private var closed = false

    suspend fun render(
        collage: CollageDocument, width: Int, height: Int, preview: Boolean, checkActive: () -> Unit
    ): Bitmap = renders.withLock {
        synchronized(this) {
            check(!closed)
            rendering = true
        }
        try {
            CollageRaster.renderWithLoader(collage, width, height, preview, checkActive, stickers) { photo, edge, budget ->
                val uri = Uri.parse(photo.uri)
                require(uri.scheme == "content") { "Collage entries require a local Android photo URI" }
                val identity = photo.sourceIdentity
                if (identity == null) ImagePipeline.decode(context.contentResolver, uri, edge, budget)
                else loadVerified(Key(photo.uri, identity), uri, edge, budget, checkActive)
            }
        } finally {
            synchronized(this) {
                rendering = false
                if (closed) closeSnapshots()
            }
        }
    }

    private fun loadVerified(key: Key, uri: Uri, edge: Int, pixels: Long, checkActive: () -> Unit): Bitmap {
        entries[key]?.let { return it.decode(edge, pixels, checkActive).bitmap }
        val staged = ProMaskSource.snapshot(context, uri, key.identity, checkActive)
        if (key.identity.bytes > MAX_CACHE_BYTES - bytes) {
            return staged.use { it.decode(edge, pixels, checkActive).bitmap }
        }
        return try {
            val bitmap = staged.decode(edge, pixels, checkActive).bitmap
            entries[key] = staged
            bytes += key.identity.bytes
            bitmap
        } catch (problem: Throwable) {
            staged.close()
            throw problem
        }
    }

    @Synchronized override fun close() {
        closed = true
        if (!rendering) closeSnapshots()
    }

    private fun closeSnapshots() {
        entries.values.forEach { it.close() }
        entries.clear()
        bytes = 0
    }

    private companion object {
        // Bounds retained encoded bytes. Oversize combinations stream one additional bounded file.
        const val MAX_CACHE_BYTES = 64L * 1024 * 1024
    }
}
