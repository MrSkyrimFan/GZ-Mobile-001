package com.greenezone.gzphotoeditor.editor

import java.io.InputStream

/** Exact opaque sRGB16 sources with common exposure and bounded translation alignment. */
internal object RegularFocusDevelop {
    data class Slice(val uri: String, val source: RegularPrecisionSource)
    data class Prepared(val recipe: RegularFocusSource.Recipe, val plan: RegularFocusStack.Plan)

    fun openSlice(source: InputStream, remainingBytes: Long, checkActive: () -> Unit = {}): RegularPrecisionSource =
        try {
            RegularHdrDevelop.openBracket(source, remainingBytes, checkActive)
        } catch (invalid: IllegalArgumentException) {
            if (invalid.message == "These photos exceed the supported HDR bracket dimensions.") {
                throw IllegalArgumentException("These photos exceed the supported focus stack dimensions.", invalid)
            }
            throw invalid
        }

    fun prepare(slices: List<Slice>, referenceIndex: Int, checkActive: () -> Unit = {}): Prepared {
        require(slices.size in 2..RegularFocusSource.MAX_INPUTS && referenceIndex in slices.indices)
        val reference = slices[referenceIndex].source
        val width = reference.identity.width
        val height = reference.identity.height
        require(width in RegularHdrAlignment.MIN_EDGE..RegularFocusSource.MAX_EDGE &&
            height in RegularHdrAlignment.MIN_EDGE..RegularFocusSource.MAX_EDGE &&
            width.toLong() * height <= RegularFocusSource.MAX_PIXELS) {
            "These photos exceed the supported focus stack dimensions."
        }
        require(slices.all {
            it.source.identity.width == width && it.source.identity.height == height && !it.source.frame.info.hasAlpha
        }) { "Use same-size, opaque RGB 16-bit sRGB PNG source photos." }
        require(slices.sumOf { it.source.identity.byteLength } <= RegularFocusSource.MAX_TOTAL_INPUT_BYTES) {
            "The focus stack exceeds the total source-byte budget."
        }
        require(slices.map { it.source.identity.sha256 }.distinct().size == slices.size) {
            "Select distinct focus photos."
        }
        val referencePlane = alignPlane(reference, checkActive)
        val offsets = slices.mapIndexed { index, slice ->
            checkActive()
            if (index == referenceIndex) RegularHdrAlignment.Offset(0, 0)
            else RegularHdrAlignment.align(referencePlane, alignPlane(slice.source, checkActive), checkActive)
        }
        val crop = RegularHdrAlignment.commonCrop(width, height, offsets)
        val grid = RegularFocusStack.Grid(crop.width, crop.height, RegularFocusStack.Space.LINEAR_SRGB)
        val inputs = slices.zip(offsets).map { (slice, offset) ->
            RegularFocusSource.Input(slice.uri, slice.source.identity, offset)
        }.sortedBy { it.identity.sha256 }
        val images = slices.zip(offsets).map { (slice, offset) ->
            val xStart = crop.left + offset.dx
            val yStart = crop.top + offset.dy
            val source = RegularFocusStack.Source(slice.source.identity.focusIdentity(),
                RegularFocusStack.Alignment(1.0, 0.0, (-xStart).toDouble(), 0.0, 1.0, (-yStart).toDouble()))
            val row = FloatArray(width * 3)
            RegularFocusStack.Image(source, grid) { y, out, active ->
                slice.source.frame.writeLinearSrgbRow(y + yStart, row, active)
                for (x in 0 until crop.width) {
                    if (x % 256 == 0) active()
                    val from = (xStart + x) * 3
                    val to = x * 4
                    row.copyInto(out, to, from, from + 3)
                    out[to + 3] = 1f
                }
            }
        }
        val referenceSha = reference.identity.sha256
        return Prepared(RegularFocusSource.Recipe(crop, referenceSha, inputs),
            RegularFocusStack.plan(images, referenceSha))
    }

    /**
     * Defocus changes local detail. Align on a small symmetric low-pass luma plane so the
     * final sharpness comparison alone gets the untouched linear samples. Rotation, scale,
     * focus breathing beyond the small integer-translation fit and moving scenes can fail.
     */
    private fun alignPlane(source: RegularPrecisionSource, checkActive: () -> Unit): RegularHdrAlignment.Prepared {
        val width = source.identity.width
        val height = source.identity.height
        val luma = FloatArray(width * height)
        val rgb = FloatArray(width * 3)
        val weights = intArrayOf(1, 2, 3, 2, 1)
        fun signal(x: Int) = .2126f * rgb[x * 3] + .7152f * rgb[x * 3 + 1] + .0722f * rgb[x * 3 + 2]
        for (y in 0 until height) {
            checkActive()
            source.frame.writeLinearSrgbRow(y, rgb, checkActive)
            for (x in 0 until width) {
                var sum = 0f
                for (i in weights.indices) sum += weights[i] * signal((x + i - 2).coerceIn(0, width - 1))
                luma[y * width + x] = sum / 9f
            }
        }
        val blurred = FloatArray(luma.size)
        for (y in 0 until height) {
            checkActive()
            for (x in 0 until width) {
                var sum = 0f
                for (i in weights.indices) sum += weights[i] * luma[(y + i - 2).coerceIn(0, height - 1) * width + x]
                val signal = sum / 9f
                blurred[y * width + x] = if (signal < .004f || signal > .975f) Float.NaN else signal
            }
        }
        return RegularHdrAlignment.Prepared(width, height, blurred)
    }
}

internal fun RegularPrecisionSource.Identity.focusIdentity() =
    RegularFocusStack.SourceIdentity(sha256, byteLength, width, height)
