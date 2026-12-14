package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import java.util.Collections
import java.util.UUID
import kotlin.math.roundToInt

enum class ProEffectScope {
    LAYER_CONTENT, GROUP_OUTPUT, ADJUSTMENT_LAYER
}

/** Stable identity of the content this stack filters. A layer index is never authority. */
data class ProEffectOwner(val scope: ProEffectScope, val id: String) {
    init {
        require(validEffectId(id))
    }
}

/**
 * Settings for one independently editable point effect. Amount uses the original pixel
 * style's controls. Strength is separate from those controls and from layer opacity.
 */
data class ProEffectInstance(
    val id: String,
    val kind: ProPixelEffect,
    val amount: Float = .5f,
    val strength: Int = 255,
    val enabled: Boolean = true,
    val maskId: String? = null,
    val paintedMask: ProPaintedEffectMask? = null,
    val insetBevel: ProInsetBevel? = null,
    val brightnessRange: ProEffectBrightnessRange? = null,
    val displacement: ProDisplacement? = null,
    val groupInsetBevel: Boolean = false,
    val groupBevelLight: ProGroupBevelLight = ProGroupBevelLight.UPPER_LEFT,
    val groupShadow: Boolean = false,
    val groupOuterStroke: ProGroupStrokeColor? = null,
    val groupShadowSoftness: Int = 0,
    val groupShadowColor: ProGroupStrokeColor = ProGroupStrokeColor.BLACK,
    /** Coverage of this effect, independent from the Group composition mask. */
    val groupMask: ProGroupMask? = null
) {
    init {
        require(validEffectId(id) && ((kind == ProPixelEffect.NONE) == isSpatial))
        require(insetBevel == null || displacement == null)
        require(!groupInsetBevel || (!groupShadow && groupOuterStroke == null))
        require(!groupShadow || groupOuterStroke == null)
        require(groupShadowSoftness in ProGroupShadow.softnesses && (groupShadow || groupShadowSoftness == 0))
        require(groupShadow || groupShadowColor == ProGroupStrokeColor.BLACK)
        require(!expandsGroupAlpha || (spatialSource == null && (maskId == null || groupMask != null)))
        require(!groupInsetBevel || (spatialSource == null && (maskId == null || groupMask != null)))
        require(groupInsetBevel || groupBevelLight == ProGroupBevelLight.UPPER_LEFT)
        require(amount in 0f..1f && strength in 0..255)
        require(!groupShadow || amount.toBits() == ProGroupShadow.amount(ProGroupShadow.distance(amount)).toBits())
        require(groupOuterStroke == null || amount.toBits() == ProGroupStroke.amount(ProGroupStroke.width(amount)).toBits())
        require(brightnessRange == null || acceptsBrightnessRange)
        require(maskId == null || (maskId != id && validEffectId(maskId)))
        require(paintedMask == null || (paintedMask.id == maskId && paintedMask.effectId == id))
        require(groupMask == null || (paintedMask == null && acceptsGroupMask &&
            groupMask.id == maskId && (groupMask.effectId == null || groupMask.effectId == id) &&
            groupMask.isEditableEffectMask()))
        paintedMask?.refinedRange?.let { range ->
            require(acceptsRefinedMaskRange && (!isSpatial || range.fixedAttachment == null))
        }
        require(spatialSource == null || paintedMask == null ||
            (paintedMask.source == spatialSource &&
                paintedMask.placementId == (insetBevel?.placementId ?: displacement?.placementId)))
    }

    internal val spatialSource: ProMaskSourceRef? get() = insetBevel?.source ?: displacement?.source
    internal val expandsGroupAlpha: Boolean get() = groupShadow || groupOuterStroke != null
    internal val isSpatial: Boolean get() = spatialSource != null || groupInsetBevel || expandsGroupAlpha
    internal val acceptsGroupMask: Boolean
        get() = groupInsetBevel || expandsGroupAlpha || (!isSpatial && kind.supportsIsolatedGroupOutput())
    internal val acceptsBrightnessRange: Boolean get() = !isSpatial || insetBevel != null || displacement != null || groupInsetBevel || expandsGroupAlpha
    internal val acceptsRefinedMaskRange: Boolean get() = !isSpatial || insetBevel != null || displacement != null

    val label: String get() = when {
        displacement != null -> displacement.axis.label
        insetBevel != null || groupInsetBevel -> "Inset bevel"
        groupShadow -> "Offset shadow"
        groupOuterStroke != null -> "Outer stroke"
        else -> kind.label
    }
}

/** The offset and box blur radius are measured in native artboard pixels. */
internal object ProGroupShadow {
    val distances = 1..24
    val softnesses = 0..16
    const val DEFAULT_DISTANCE = 8
    fun amount(distance: Int): Float = (distance - distances.first).toFloat() / (distances.last - distances.first)
    fun distance(amount: Float): Int = distances.first + (amount * (distances.last - distances.first)).roundToInt()

    fun scalePixels(pixels: Int, length: Int, nativeLength: Int): Int =
        ((pixels.toLong() * length + nativeLength / 2) / nativeLength).toInt()

    fun bufferedRows(height: Int, radius: Int): Int = minOf(height.toLong(), 2L * radius + 1).toInt()

    fun softScratchBytes(width: Int, height: Int, nativeSize: ProPixelSize, softness: Int): Long {
        val radiusY = scalePixels(softness, height, nativeSize.height)
        if (radiusY == 0 && scalePixels(softness, width, nativeSize.width) == 0) return 0L
        return 4L * width * (bufferedRows(height, radiusY) + 2) + 256L
    }
}

/** Applicative order is first to last. Operations preserve existing instance IDs. */
class ProEffectStack(val owner: ProEffectOwner, effects: List<ProEffectInstance> = emptyList()) {
    init {
        require(effects.size <= MAX_EFFECTS)
        require(effects.all(::supportsOwner))
        require(effects.count { it.displacement != null } <= 1)
        require(effects.count { it.groupShadow } <= 1)
        require(effects.count { it.groupOuterStroke != null } <= 1)
        val ids = effects.flatMap { listOfNotNull(it.id, it.maskId) }
        require(ids.size == ids.toSet().size)
    }

    val effects: List<ProEffectInstance> = Collections.unmodifiableList(ArrayList(effects))

    fun append(effect: ProEffectInstance): ProEffectStack? {
        if (effects.size == MAX_EFFECTS || !available(effect) || !supportsOwner(effect) ||
            (effect.displacement != null && effects.any { it.displacement != null }) ||
            (effect.groupShadow && effects.any { it.groupShadow }) ||
            (effect.groupOuterStroke != null && effects.any { it.groupOuterStroke != null })) return null
        return ProEffectStack(owner, effects + effect)
    }

    /** Revises the identified instance while keeping its effect kind and position. */
    fun replace(effect: ProEffectInstance): ProEffectStack? {
        val index = effects.indexOfFirst { it.id == effect.id }
        if (index < 0 || effects[index].kind != effect.kind || effects[index].insetBevel != effect.insetBevel ||
            effects[index].displacement != effect.displacement || effects[index].groupInsetBevel != effect.groupInsetBevel ||
            effects[index].groupShadow != effect.groupShadow ||
            (effects[index].groupOuterStroke == null) != (effect.groupOuterStroke == null) ||
            !supportsOwner(effect) || !available(effect, effect.id)) return null
        if (effects[index] == effect) return this
        val next = effects.toMutableList()
        next[index] = effect
        return ProEffectStack(owner, next)
    }

    fun remove(id: String): ProEffectStack? {
        if (effects.none { it.id == id }) return null
        return ProEffectStack(owner, effects.filterNot { it.id == id })
    }

    /** Move before an identified peer. A null peer moves the instance to the end. */
    fun moveBefore(id: String, peerId: String?): ProEffectStack? {
        val current = effects.singleOrNull { it.id == id } ?: return null
        if (id == peerId) return this
        val next = effects.filterNot { it.id == id }.toMutableList()
        val index = if (peerId == null) next.size else next.indexOfFirst { it.id == peerId }
        if (index < 0) return null
        next.add(index, current)
        if (next == effects) return this
        return ProEffectStack(owner, next)
    }

    fun samplerFor(expectedOwner: ProEffectOwner): ProEffectStackSampler? =
        if (expectedOwner == owner && effects.none { it.expandsGroupAlpha }) ProEffectStackSampler(this) else null

    private fun supportsOwner(effect: ProEffectInstance): Boolean = when {
        effect.groupMask != null -> owner.scope == ProEffectScope.GROUP_OUTPUT && effect.groupMask.groupId == owner.id
        effect.groupInsetBevel || effect.expandsGroupAlpha -> owner.scope == ProEffectScope.GROUP_OUTPUT
        effect.spatialSource != null -> owner.scope == ProEffectScope.LAYER_CONTENT
        else -> true
    }

    private fun available(effect: ProEffectInstance, replacingId: String? = null): Boolean =
        effects.none { prior ->
            prior.id != replacingId && (effect.id == prior.id || effect.id == prior.maskId ||
                (effect.maskId != null && (effect.maskId == prior.id || effect.maskId == prior.maskId)))
        }

    override fun equals(other: Any?): Boolean = other is ProEffectStack && owner == other.owner && effects == other.effects
    override fun hashCode(): Int = 31 * owner.hashCode() + effects.hashCode()

    companion object {
        const val MAX_EFFECTS = 16
    }
}

/** Absolute coordinates of a bounded tile in the owning compositor's output frame. */
data class ProEffectTile(val left: Int, val top: Int, val width: Int, val height: Int) {
    init {
        require(left >= 0 && top >= 0 && width > 0 && height > 0)
        require(left <= Int.MAX_VALUE - width && top <= Int.MAX_VALUE - height)
        require(width.toLong() * height <= MAX_PIXELS)
    }

    val pixelCount: Int get() = width * height

    companion object {
        const val MAX_PIXELS = 16_384
    }
}

/** Resolves this exact instance's mask in global tile coordinates into straight 0–255 coverage. */
fun interface ProEffectMaskReader {
    fun read(
        owner: ProEffectOwner,
        effectId: String,
        maskId: String,
        tile: ProEffectTile,
        coverage: IntArray
    ): Boolean
}

/**
 * Opaque scratch lets the unchanged legacy raster apply its exact RGB operators without
 * repeated premultiplied quantization on translucent pixels. The result keeps input alpha.
 * Point effects need no halo. The optional image path supplies verified alpha for spatial styles.
 */
class ProEffectStackSampler internal constructor(private val stack: ProEffectStack) {
    private val active = stack.effects.filter { it.enabled && it.strength != 0 }
    private var working = IntArray(0)
    private var colors = IntArray(0)
    private var coverage = IntArray(0)

    /**
     * Writes only the tile prefix of output. The two arrays may alias. A missing or
     * malformed mask returns false, and cancellation propagates. Both leave output intact.
     * Every active effect reads the preceding result in straight encoded sRGB.
     */
    fun fill(
        tile: ProEffectTile,
        original: IntArray,
        output: IntArray,
        masks: ProEffectMaskReader? = null,
        checkActive: () -> Unit = {}
    ): Boolean = fillImage(tile, original, output, masks, null, checkActive)

    internal fun fillImage(
        tile: ProEffectTile, original: IntArray, output: IntArray,
        masks: ProEffectMaskReader?, inset: ProInsetBevelHalo?, checkActive: () -> Unit,
        displacementScale: Float? = null
    ): Boolean {
        val size = tile.pixelCount
        require(original.size >= size && output.size >= size)
        checkActive()
        if (active.isEmpty()) {
            original.copyInto(output, endIndex = size)
            return true
        }
        if (working.size < size) {
            working = IntArray(size)
            colors = IntArray(size)
        }
        original.copyInto(working, endIndex = size)
        var input: Bitmap? = null
        try {
            for (effect in active) {
                checkActive()
                val maskId = effect.maskId
                if (maskId != null) {
                    if (coverage.size != size) coverage = IntArray(size)
                    coverage.fill(-1)
                    if (masks?.read(stack.owner, effect.id, maskId, tile, coverage) != true) return false
                    checkActive()
                    if (coverage.any { it !in 0..255 }) return false
                    if (coverage.all { it == 0 }) continue
                }

                if (effect.displacement != null) {
                    val scale = displacementScale ?: return false
                    fillProDisplacedRgb(tile, original, working, colors,
                        ProDisplacement.sourceDistance(effect.amount) * scale, effect.displacement.axis, checkActive)
                } else if (effect.insetBevel != null || effect.groupInsetBevel) {
                    val halo = inset ?: return false
                    val radius = halo.radius(effect.amount)
                    for (row in 0 until tile.height) {
                        checkActive()
                        for (column in 0 until tile.width) {
                            val pixel = row * tile.width + column
                            colors[pixel] = halo.shade(
                                working[pixel], tile.left + column, tile.top + row, radius, effect.groupBevelLight
                            )
                        }
                    }
                } else {
                    val opaque = input ?: Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888)
                        .also { input = it }
                    for (i in 0 until size) colors[i] = working[i] or ALPHA_BITS
                    opaque.setPixels(colors, 0, tile.width, 0, 0, tile.width, tile.height)
                    val filtered = ProEffectRaster.render(opaque, effect.kind, effect.amount, checkActive)
                    try {
                        filtered.getPixels(colors, 0, tile.width, 0, 0, tile.width, tile.height)
                    } finally {
                        if (filtered !== opaque) filtered.recycle()
                    }
                }
                for (i in 0 until size) {
                    if ((i and 1023) == 0) checkActive()
                    val pixel = working[i]
                    if ((pixel and ALPHA_BITS) == 0) continue
                    val maskWeight = effect.strength * (if (maskId == null) 255 else coverage[i])
                    val range = effect.brightnessRange
                    val weight = if (range == null) maskWeight else (maskWeight * range.coverage(pixel) + 127) / 255
                    if (weight != 0) working[i] = mixEffectRgb(pixel, colors[i], weight)
                }
            }
        } finally {
            input?.recycle()
        }
        checkActive()
        working.copyInto(output, endIndex = size)
        return true
    }
}

private const val ALPHA_BITS = -0x1000000
private const val FULL_WEIGHT = 255 * 255

private fun mixEffectRgb(original: Int, filtered: Int, weight: Int): Int {
    if (weight == FULL_WEIGHT) return (original and ALPHA_BITS) or (filtered and 0xffffff)
    fun channel(shift: Int): Int {
        val from = (original ushr shift) and 255
        val to = (filtered ushr shift) and 255
        return (from * (FULL_WEIGHT - weight) + to * weight + FULL_WEIGHT / 2) / FULL_WEIGHT
    }
    return (original and ALPHA_BITS) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

private fun validEffectId(value: String): Boolean {
    if (value.length != 36) return false
    val uuid = runCatching { UUID.fromString(value) }.getOrNull() ?: return false
    return uuid.toString() == value && (uuid.mostSignificantBits != 0L || uuid.leastSignificantBits != 0L)
}
