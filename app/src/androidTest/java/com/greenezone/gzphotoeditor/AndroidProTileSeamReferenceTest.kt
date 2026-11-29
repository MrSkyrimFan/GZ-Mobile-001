package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProTileSeamReferenceTest {
    // The live masked pass-through loops split at x=512/1024 and y=32/64/96/128/160.
    private val size = ProPixelSize(1031, 161)
    private val backdropId = id(1)
    private val clippedBaseId = id(2)
    private val clipId = id(3)
    private val groupId = id(4)
    private val backdrop = Color.argb(128, 48, 159, 223)
    private val base = Color.argb(128, 224, 64, 112)
    private val clipped = Color.argb(128, 32, 224, 160)
    private val center = ProMaskPoint(512.5f / size.width, 64.5f / size.height)
    private val radius = .17f
    private val density = 192
    private val groupOpacity = 153
    private val clipOpacity = 204

    @Test
    fun maskedPassThroughAndClippedMultiplyCrossLiveTileBoundariesAgainstAnIndependentReference() {
        val document = scene()
        val reopened = requireNotNull(ProStore.decode(ProStore.encode(document)))
        assertEquals(document, reopened)
        val previewInputs = mutableListOf<Bitmap>()
        val outputInputs = mutableListOf<Bitmap>()
        val previewStart = SystemClock.elapsedRealtimeNanos()
        val preview = render(reopened, preview = true, loaded = previewInputs)
        val previewMs = (SystemClock.elapsedRealtimeNanos() - previewStart) / 1_000_000
        try {
            val exportStart = SystemClock.elapsedRealtimeNanos()
            val export = render(reopened, preview = false, loaded = outputInputs)
            val exportMs = (SystemClock.elapsedRealtimeNanos() - exportStart) / 1_000_000
            try {
                val live = pixels(export)
                assertArrayEquals("Same decoded source lattice", live, pixels(preview))
                assertEquals(3, previewInputs.size)
                assertEquals(3, outputInputs.size)
                assertTrue((previewInputs + outputInputs).all { it.isRecycled })
                var maxColor = 0.0
                var maxAlpha = 0.0
                var altered = 0
                for (index in live.indices) {
                    val x = index % size.width
                    val y = index / size.width
                    val out = observed(live[index])
                    val expected = expected(x, y)
                    val original = sample(backdropId, x, y)
                    if (live[index] != original) altered++
                    val alphaError = abs(out.alpha - expected.alpha) * 255
                    val colorError = out.channels.indices.maxOf { channel ->
                        abs(out.channels[channel] - expected.channels[channel]) * 255
                    }
                    maxColor = maxOf(maxColor, colorError)
                    maxAlpha = maxOf(maxAlpha, alphaError)
                    assertTrue("associated color at $x,$y = $colorError", colorError <= 3.5)
                    assertTrue("alpha at $x,$y = $alphaError", alphaError <= 2.5)
                    if (sample(clippedBaseId, x, y) == 0) assertEquals(original, live[index])
                }
                assertTrue(altered > size.width * size.height / 2)
                val encoded = ByteArrayOutputStream().use { stream ->
                    check(export.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                }
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
                try { assertArrayEquals("Decoded PNG", live, pixels(decoded)) }
                finally { decoded.recycle() }
                Log.i("GZProTileProof", "size=${size.width}x${size.height} sources=3 previewMs=$previewMs " +
                    "exportMs=$exportMs outputBytes=${export.allocationByteCount} pngBytes=${encoded.size} " +
                    "maxAssociatedColorError=$maxColor maxAlphaError=$maxAlpha changed=$altered")
            } finally { export.recycle() }
        } finally { preview.recycle() }
    }

    @Test
    fun cancellingAfterAllSourcesOpenReleasesEveryOwnedInputAndCanRenderAgain() {
        val document = scene()
        val inputs = mutableListOf<Bitmap>()
        var checksAfterLastSource = 0
        assertThrows(CancellationException::class.java) {
            render(document, preview = false, loaded = inputs) {
                if (inputs.size == 3 && ++checksAfterLastSource == 4) throw CancellationException("Cancel tile render")
            }.recycle()
        }
        assertEquals(3, inputs.size)
        assertTrue(inputs.all { it.isRecycled })
        val retry = render(document, preview = false, loaded = mutableListOf())
        try { assertTrue(Color.alpha(retry.getPixel(512, 64)) > 0) }
        finally { retry.recycle() }
    }

    private fun scene(): ProDocument {
        fun photo(id: String, blend: ProBlend = ProBlend.NORMAL, alpha: Float = 1f) =
            ProLayer("content://tile-reference/" + id, blend = blend, opacity = alpha,
                aspect = size.aspect, sourceSize = size, layerId = id)
        val mask = ProGroupMask(id(5), groupId, size, density = density,
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(center), radius, target = 0, hardness = 0f))))
        val group = ProLayerNode.Group(groupId, "Masked pass-through",
            listOf(ProLayerNode.Layer(clippedBaseId), ProLayerNode.Layer(clipId, clippingBase = clippedBaseId)),
            opacity = groupOpacity / 255f, mask = mask, compositing = ProGroupCompositing.PASS_THROUGH)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(backdropId), group))
        return ProDocument(listOf(photo(backdropId), photo(clippedBaseId, ProBlend.MULTIPLY),
            photo(clipId, alpha = clipOpacity / 255f)), background = ProBackground.TRANSPARENT,
            canvasSize = size, layerTree = tree)
    }

    private fun render(
        document: ProDocument, preview: Boolean, loaded: MutableList<Bitmap>, cancel: (() -> Unit)? = null
    ): Bitmap = ProRaster.renderWithLoader(document, size.width, size.height, preview, cancel) { layer, _, _ ->
        val key = requireNotNull(layer.layerId)
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
            val known = IntArray(size.pixelCount.toInt()) { sample(key, it % size.width, it / size.width) }
            setPixels(known, 0, size.width, 0, 0, size.width, size.height)
        }.also(loaded::add)
    }

    private fun sample(id: String, x: Int, y: Int): Int = when (id) {
        backdropId -> if ((x + 2 * y) % 11 == 0) 0 else backdrop
        clippedBaseId -> if (x % 13 == 0 && y % 7 in 1..2) 0 else base
        clipId -> if ((x + y) % 9 == 0) 0 else clipped
        else -> error("Unexpected raster source")
    }

    private data class Associated(val channels: DoubleArray, val alpha: Double)

    private fun observed(argb: Int): Associated {
        val alpha = (argb ushr 24) / 255.0
        return Associated(DoubleArray(3) { component ->
            ((argb ushr (16 - 8 * component)) and 255) / 255.0 * alpha
        }, alpha)
    }

    /** Independent encoded-sRGB associated arithmetic for the Android path, not a linear color conversion. */
    private fun expected(x: Int, y: Int): Associated {
        val under = observed(sample(backdropId, x, y))
        val silhouette = observed(sample(clippedBaseId, x, y))
        val ink = observed(sample(clipId, x, y))
        val opacity = clipOpacity / 255.0
        val clipAlpha = ink.alpha * opacity
        val clippedChannels = DoubleArray(3) { channel ->
            silhouette.channels[channel] * (1 - clipAlpha) +
                ink.channels[channel] * opacity * silhouette.alpha
        }
        val afterAlpha = silhouette.alpha + under.alpha * (1 - silhouette.alpha)
        val after = DoubleArray(3) { channel ->
            under.channels[channel] * (1 - silhouette.alpha) +
                clippedChannels[channel] * (1 - under.alpha) +
                under.channels[channel] * clippedChannels[channel]
        }
        val distance = hypot(x + .5 - center.x.toDouble() * size.width, y + .5 - center.y.toDouble() * size.height)
        val edgeCoverage = (255 * (distance / (radius.toDouble() * size.height)).coerceAtMost(1.0)).roundToInt()
        val groupCoverage = 255 - ((255 - edgeCoverage) * density + 127) / 255
        val weight = ((groupOpacity * groupCoverage + 127) / 255) / 255.0
        return Associated(DoubleArray(3) { channel ->
            under.channels[channel] * (1 - weight) + after[channel] * weight
        }, under.alpha * (1 - weight) + afterAlpha * weight)
    }

    private fun pixels(bitmap: Bitmap): IntArray =
        IntArray(size.pixelCount.toInt()).also { bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }

    private fun id(value: Int): String = "f0310000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
