package com.greenezone.gzphotoeditor.editor

import java.lang.Long.parseUnsignedLong
import java.lang.Long.toUnsignedString
import java.util.UUID
import kotlin.math.abs

/** A deterministic, achromatic texture on the immutable native pixel lattice. */
internal object ProLocalGrain {
    private const val PEAK = 24
    private const val WEIGHT_SCALE = 255 * 100 * 255
    private val mixFirst = 0xbf58476d1ce4e5b9uL.toLong()
    private val mixSecond = 0x94d049bb133111ebuL.toLong()

    fun seedFor(id: String): String {
        val uuid = UUID.fromString(id)
        return toUnsignedString(uuid.mostSignificantBits xor uuid.leastSignificantBits, 16).padStart(16, '0')
    }

    fun validSeed(seed: String): Boolean =
        seed.length == 16 && seed.all { it in '0'..'9' || it in 'a'..'f' }

    fun decodeSeed(seed: String): Long {
        require(validSeed(seed))
        return parseUnsignedLong(seed, 16)
    }

    fun pixel(argb: Int, column: Int, row: Int, seed: Long, strength: Int, coverage: Int): Int {
        if (coverage == 0 || argb ushr 24 == 0) return argb
        val red = (argb ushr 16) and 255
        val green = (argb ushr 8) and 255
        val blue = argb and 255
        val symmetricHeadroom = minOf(PEAK, minOf(red, green, blue), 255 - maxOf(red, green, blue))
        if (symmetricHeadroom == 0) return argb

        val noise = coordinateNoise(column, row, seed)
        val weighted = noise * symmetricHeadroom * strength * coverage
        val amount = (abs(weighted) + WEIGHT_SCALE / 2) / WEIGHT_SCALE
        val delta = if (weighted < 0) -amount else amount
        return (argb and -0x1000000) or ((red + delta) shl 16) or ((green + delta) shl 8) or (blue + delta)
    }

    private fun coordinateNoise(column: Int, row: Int, seed: Long): Int {
        val position = (column.toLong() shl 32) or (row.toLong() and 0xffffffffL)
        // SplitMix64's avalanche mixer, applied statelessly to the native coordinate and seed.
        var mixed = seed xor position
        mixed = (mixed xor (mixed ushr 30)) * mixFirst
        mixed = (mixed xor (mixed ushr 27)) * mixSecond
        mixed = mixed xor (mixed ushr 31)
        return (mixed ushr 56).toInt() - ((mixed ushr 48).toInt() and 255)
    }
}
