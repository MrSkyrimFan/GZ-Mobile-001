package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import java.io.IOException
import java.util.UUID

/** One editable instance of exact bundled artwork, independent of its stack position. */
data class StickerOverlay(
    val id: UUID,
    val artwork: RegularStickerRef,
    val artworkSha256: String,
    val x: Float = .5f,
    val y: Float = .5f,
    val width: Float = .24f,
    val height: Float = .24f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false
) {
    init {
        require(artworkSha256.matches(shaPattern) && (artwork.pack != RegularCustomStickerStore.PACK_ID ||
            artwork.artwork == artworkSha256))
        require(listOf(x, y, opacity).all { it in 0f..1f && it.toRawBits() != Int.MIN_VALUE } &&
            listOf(width, height).all { it in MIN_SIZE..1f } &&
            rotation in -180f..180f && rotation.toRawBits() != Int.MIN_VALUE)
    }

    internal fun wire(): String = buildString {
        append(id).append(',').append(artwork.pack).append(',').append(artwork.artwork).append(',').append(artworkSha256)
        for (sample in listOf(x, y, width, height, rotation, opacity)) append(',').append(sample.toRawBits())
        append(',').append(if (flipHorizontal) '1' else '0')
        append(',').append(if (flipVertical) '1' else '0')
    }

    companion object {
        const val LIMIT = 32
        const val MIN_SIZE = .012f
        private val shaPattern = Regex("[0-9a-f]{64}")

        internal fun read(wire: String): StickerOverlay? {
            if (wire.length !in 110..300) return null
            val values = wire.split(',')
            if (values.size != 12 || values[10] !in setOf("0", "1") || values[11] !in setOf("0", "1")) return null
            return try {
                val id = UUID.fromString(values[0])
                val numbers = (4..9).map { index -> Float.fromBits(values[index].toInt()) }
                StickerOverlay(
                    id, RegularStickerRef(values[1], values[2]), values[3],
                    numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5],
                    values[10] == "1", values[11] == "1"
                ).takeIf { it.wire() == wire }
            } catch (_: IllegalArgumentException) { null }
        }
    }
}

internal fun interface RegularStickerBitmaps {
    /** Returns a borrowed immutable bitmap; the caller does not recycle it. */
    fun verifyAndRead(layer: StickerOverlay, checkActive: () -> Unit): Bitmap
}

internal fun regularStickerBitmaps(context: Context): RegularStickerBitmaps = RegularStickerBitmaps { layer, checkActive ->
    if (layer.artwork.pack == RegularCustomStickerStore.PACK_ID) {
        return@RegularStickerBitmaps RegularCustomStickerStore(context)
            .bitmap(layer.artwork, layer.artworkSha256, thumbnail = false, checkActive = checkActive)
    }
    val source = RegularStickerLibrary.load(context, checkActive)
    val item = source.entry(layer.artwork)
    if (item == null || item.sha256 != layer.artworkSha256) {
        throw IOException("The exact sticker artwork is unavailable.")
    }
    source.bitmap(layer.artwork, thumbnail = false, checkActive = checkActive)
}
