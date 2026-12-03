package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ProPsdEditableMaskLeaf(
    val sourceLayer: ProOraSourceLeaf,
    val mask: ProPsdUserMask,
    val hasNativePaint: Boolean,
    val hasReducedDensity: Boolean
)

/** Preserves the verified color plane and independently renders the native mask onto its source lattice. */
internal object ProPsdEditableMaskExport {
    fun prepare(
        context: Context, document: ProDocument, checkActive: () -> Unit
    ): Map<String, ProPsdEditableMaskLeaf> {
        val canvas = ProMath.intendedCanvasSize(document)
        val plans = document.layers.mapNotNull { layer ->
            val painted = layer.paintedMask ?: return@mapNotNull null
            val base = painted.importedPixelMask ?: return@mapNotNull null
            val id = layer.layerId ?: throw ProPsdRejected("A PSD pixel mask has no stable layer identity.")
            checkActive()
            val supported = layer.kind == ProLayerKind.IMAGE && layer.sourceSize == base.size &&
                painted.layerId == id && painted.placementId == layer.nativePlacementId && painted.attachment == null &&
                ProPsdLimits.supports(base.size) && layer.edits == EditDocument() && layer.rotationDegrees == 0f &&
                layer.advancedPrecision == null && layer.mask == null && layer.compoundMask == null &&
                layer.retouches.isEmpty() && layer.authoredClone == null && layer.authoredHeal == null &&
                layer.liquify == null && layer.localTone == null && layer.effectStack == null && layer.effect == ProPixelEffect.NONE
            requirePsd(supported,
                "The editable pixel mask on ${layer.name} needs its original image pixels and an unrotated layer.")
            val opacity = (layer.opacity * 255f).roundToInt()
            requirePsd(opacity / 255f == layer.opacity,
                "The editable pixel mask on ${layer.name} needs an opacity that PSD can store exactly.")
            val bounds = ProMath.bounds(layer, canvas.width, canvas.height)
            val x = bounds.left.roundToInt()
            val y = bounds.top.roundToInt()
            val centeredX = ((x + base.size.width / 2.0) / canvas.width).toFloat()
            val centeredY = ((y + base.size.height / 2.0) / canvas.height).toFloat()
            val scale = maxOf(base.size.width.toDouble() / canvas.width, base.size.height.toDouble() / canvas.height)
                .toFloat()
            requirePsd(layer.x == centeredX && layer.y == centeredY && layer.scale == scale &&
                abs(bounds.left - x) <= .001f && abs(bounds.top - y) <= .001f &&
                abs(bounds.right - (x + base.size.width)) <= .001f &&
                abs(bounds.bottom - (y + base.size.height)) <= .001f &&
                x >= 0 && y >= 0 && x + base.size.width <= canvas.width && y + base.size.height <= canvas.height,
                "The editable pixel mask on ${layer.name} needs whole-pixel placement inside the canvas at its original size.")
            Plan(id, layer, painted, base, x, y)
        }
        return plans.associate { plan ->
            checkActive()
            val png = try {
                ProMaskSource.snapshot(context, Uri.parse(plan.layer.uri), plan.painted.source, checkActive).use {
                    val bytes = it.readEncoded(ProOraLimits.MAX_ENTRY_BYTES, checkActive)
                    ProOraPngCodec.inspect(bytes, checkActive)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw ProPsdRejected("The original color pixels for ${plan.layer.name} could not be verified.")
            }
            requirePsd(png.size == plan.base.size && png.bitDepth == 8 && !png.hasEncodedOrientation && !png.hasExternalColor,
                "The original color pixels for ${plan.layer.name} have an unsupported source format.")
            val hasPaint = plan.painted.coverage.strokes.isNotEmpty()
            val reduced = plan.painted.density != 255
            val coverage = if (hasPaint || reduced) replay(plan.painted, plan.base, checkActive) else plan.base
            plan.id to ProPsdEditableMaskLeaf(
                ProOraSourceLeaf(plan.x, plan.y, png, plan.painted.source),
                ProPsdUserMask(coverage, plan.painted.enabled), hasPaint, reduced
            )
        }
    }

    private data class Plan(
        val id: String, val layer: ProLayer, val painted: ProPaintedMask, val base: ProImportedPixelMask,
        val x: Int, val y: Int
    )

    private fun replay(
        mask: ProPaintedMask,
        base: ProImportedPixelMask,
        checkActive: () -> Unit
    ): ProImportedPixelMask {
        val width = base.size.width
        val height = base.size.height
        val samples = base.copySamples()
        val sampler = mask.coverage.sampler(width, height, checkActive)
        val rowsPerTile = minOf(height, ProMaskRegion.MAX_PIXELS / width)
        val tile = IntArray(width * rowsPerTile)
        val dx = 1.0 / width
        val dy = 1.0 / height
        for (top in 0 until height step rowsPerTile) {
            checkActive()
            val region = ProMaskRegion(width, minOf(rowsPerTile, height - top),
                dx * .5, dy * .5, dx, 0.0, 0.0, dy, rowOffset = top)
            val start = top * width
            for (index in 0 until region.size) tile[index] = samples[start + index].toInt() and 255
            sampler.apply(region, tile, checkActive)
            for (index in 0 until region.size) samples[start + index] = mask.coverageAtDensity(tile[index]).toByte()
        }
        return ProImportedPixelMask(base.size, base.outside, samples)
    }
}
