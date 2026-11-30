package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.IOException

enum class ProCloneSampling(val label: String) {
    ORIGINAL("Original photo"), CURRENT_AND_BELOW("Current and below"), VISIBLE("Visible")
}

/** A donor stack is sampled on the original target's integral artboard pixel grid. */
internal class ProCloneStackSample private constructor(
    private val document: ProDocument,
    val target: ProCloneTarget,
    private val left: Int,
    private val top: Int,
    val sampling: ProCloneSampling,
    private val healing: Boolean
) {
    class Declined(message: String) : IOException(message)

    class Verified internal constructor(
        private val plan: ProCloneStackSample,
        val document: ProDocument,
        val targetSource: ProMaskSourceRef
    ) {
        val sampling: ProCloneSampling get() = plan.sampling

        fun ownsGraph(current: ProDocument, layer: ProLayer): Boolean {
            val now = prepare(current, layer, sampling, healing = plan.healing) ?: return false
            if (plan.healing && !ownsHealPrefix(layer.authoredHeal)) return false
            return plan.target == now.target && plan.left == now.left && plan.top == now.top &&
                plan.document.canvasSize == now.document.canvasSize && plan.document.background == now.document.background &&
                // Completed strokes on the selected target leave the armed donor revision intact.
                plan.document.layers.map { plan.withoutTargetRepairs(it) } ==
                    now.document.layers.map { now.withoutTargetRepairs(it) }
        }

        private fun ownsHealPrefix(current: ProAuthoredClone?): Boolean {
            val armed = plan.document.layers.single { it.layerId == plan.target.layerId }.authoredHeal
            if (current == null) return armed == null
            if (current.source != targetSource) return false
            val prefix = armed?.recipe?.operations.orEmpty()
            val operations = current.recipe.operations
            return operations.take(prefix.size) == prefix &&
                operations.drop(prefix.size).all { it.sampling == sampling }
        }

        fun verify(context: Context, checkActive: () -> Unit) {
            for (layer in document.layers) {
                checkActive()
                ProMaskSource.snapshot(context, Uri.parse(layer.uri), requireNotNull(layer.originalIdentity), checkActive).close()
            }
        }

        fun render(context: Context, checkActive: () -> Unit): Bitmap {
            val size = requireNotNull(document.canvasSize)
            return ProRaster.renderBoundSources(context, document, size.width, size.height,
                preview = false, cancel = checkActive)
        }

        fun read(bitmap: Bitmap, region: ProCloneRegion, output: IntArray) {
            require(region.fits(plan.target.size))
            bitmap.getPixels(output, 0, region.width, plan.left + region.left, plan.top + region.top,
                region.width, region.height)
            if (output.any { it ushr 24 != 255 }) {
                throw Declined("Choose a fully opaque donor area in the sampled stack.")
            }
        }
    }

    private fun withoutTargetRepairs(layer: ProLayer): ProLayer = when {
        layer.layerId != target.layerId -> layer
        healing -> layer.copy(authoredHeal = null)
        else -> layer.copy(authoredClone = null)
    }

    fun verify(context: Context, checkActive: () -> Unit): Verified {
        val layers = document.layers.map { layer ->
            checkActive()
            val opened = ProMaskSource.open(context, Uri.parse(layer.uri), 1, 1, layer.boundPhotoSource(), checkActive)
            try {
                require(opened.source.size == layer.sourceSize)
                layer.copy(originalIdentity = opened.source)
            } finally {
                opened.bitmap.recycle()
            }
        }
        val targetSource = requireNotNull(layers.single { it.layerId == target.layerId }.originalIdentity)
        return Verified(document = document.copy(layers = layers), plan = this, targetSource = targetSource)
    }

    companion object {
        private const val MAX_PARTICIPANT_PIXELS = 12_000_000L

        fun prepare(
            document: ProDocument, layer: ProLayer, sampling: ProCloneSampling, healing: Boolean = false
        ): ProCloneStackSample? {
            val size = document.canvasSize ?: return null
            val target = ProAuthoredClone.basisFor(layer) ?: return null
            if (sampling == ProCloneSampling.ORIGINAL || document.layerTree != null || document.linkedFinishes.isNotEmpty() ||
                size.pixelCount > ProAuthoredClone.MAX_SOURCE_PIXELS || size.edge > ProMath.MAX_EXPORT_EDGE ||
                !layer.visible || layer.opacity != 1f || layer.blend != ProBlend.NORMAL ||
                layer.mask != null || layer.paintedMask != null || layer.compoundMask != null ||
                layer.effect != ProPixelEffect.NONE || layer.effectStack != null || layer.localTone != null) return null
            // Heal replays before the layer's grade and other repairs, using the original target tone.
            if (healing && (layer.edits != EditDocument() || layer.retouches.isNotEmpty() ||
                    layer.authoredClone != null)) return null
            val index = document.layers.indexOfFirst { it === layer }
            if (index < 0) return null
            val participants = (if (sampling == ProCloneSampling.CURRENT_AND_BELOW) document.layers.take(index + 1)
                else document.layers).filter { it.visible && it.opacity > 0f }
            if (participants.sumOf { it.sourceSize?.pixelCount ?: 0L } > MAX_PARTICIPANT_PIXELS) return null
            val bounds = participants.map { participant ->
                val source = ProAuthoredClone.basisFor(participant)?.size ?: return null
                if (participant.advancedPrecision != null || participant.rotationDegrees != 0f ||
                    participant.blend != ProBlend.NORMAL || participant.edits.creative != CreativeDocument() ||
                    participant.paintedMask?.attachment != null || participant.paintedMask?.subject != null) return null
                val rect = ProMath.bounds(participant, size.width, size.height, source.width, source.height)
                val left = rect.left.toInt()
                val top = rect.top.toInt()
                if (left < 0 || top < 0 || rect.left != left.toFloat() || rect.top != top.toFloat() ||
                    rect.right != (left + source.width).toFloat() || rect.bottom != (top + source.height).toFloat() ||
                    left + source.width > size.width || top + source.height > size.height) return null
                val (edge, pixels) = ProRaster.imageDecodeBudget(participant, size.width, size.height, preview = false)
                if (source.edge > edge || source.pixelCount > pixels) return null
                left to top
            }
            val (left, top) = bounds[participants.indexOfFirst { it === layer }]
            val scoped = ProDocument(participants, background = document.background, canvasSize = size)
            return ProCloneStackSample(scoped, target, left, top, sampling, healing)
        }
    }
}
