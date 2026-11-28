package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedMaskRasterTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    private val extent = ProPixelSize(80, 80)

    @Test fun paintedCoverageSurvivesCropRotationNamedOpenAndDecodedPng() = withLayer { layer ->
        val document = composition(layer)
        val preview = ProRaster.renderBoundSources(context, document, 80, 80, preview = true)
        try { verifyIndividualContribution(preview) } finally { preview.recycle() }

        val name = "Mask " + UUID.randomUUID().toString().take(12)
        try {
            assertTrue(ProStore.save(context, name, document))
            val reopened = requireNotNull(ProStore.loadNamed(context, name)).content.document
            assertEquals(document, reopened)
            val output = ProRaster.renderOutput(context, reopened, extent, preview = false)
            try {
                val bytes = ByteArrayOutputStream().use {
                    check(output.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try { verifyIndividualContribution(decoded) } finally { decoded.recycle() }
            } finally { output.recycle() }

            val bypass = layer.copy(paintedMask = requireNotNull(layer.paintedMask).copy(enabled = false))
            val unmasked = ProRaster.renderBoundSources(context, composition(bypass), 80, 80, preview = true)
            try {
                assertAlpha(unmasked, 50, 20, 96)
                assertAlpha(unmasked, 50, 40, 96)
            } finally { unmasked.recycle() }
        } finally { ProStore.delete(context, name) }
    }

    @Test fun reducedCoverageAffectsOnlyTheIsolatedLayerBeforeNonNormalBlend() = withLayer { layer ->
        val lower = layer.copy(
            layerId = UUID.randomUUID().toString(),
            sourcePlacement = requireNotNull(layer.sourcePlacement).copy(id = UUID.randomUUID().toString()),
            paintedMask = null, opacity = .5f
        )
        val output = ProRaster.renderBoundSources(
            context, composition(lower, layer.copy(blend = ProBlend.MULTIPLY)), 80, 80, preview = true
        )
        try {
            // Lower alpha = 64. Upper alpha = 0, 48, 96. Source-over gives 64, 100, 136.
            assertAlpha(output, 50, 20, 64)
            assertAlpha(output, 50, 40, 100)
            assertAlpha(output, 50, 60, 136)
            assertAlpha(output, 5, 5, 0)
        } finally { output.recycle() }
    }

    private fun composition(vararg layers: ProLayer) =
        ProDocument(layers = layers.toList(), background = ProBackground.TRANSPARENT, canvasSize = extent)

    private fun verifyIndividualContribution(bitmap: Bitmap) {
        // Source x = 30,40,50 and y = 15 maps through crop and 90° pose to x = 50; y = 20,40,60.
        assertAlpha(bitmap, 50, 20, 0)
        assertAlpha(bitmap, 50, 40, 48)
        assertAlpha(bitmap, 50, 60, 96)
        assertAlpha(bitmap, 30, 40, 96) // Opaque source × 128/255 coverage × 191/255 layer opacity.
        assertAlpha(bitmap, 30, 60, 191)
        assertTrue(Color.red(bitmap.getPixel(50, 40)) >= 250)
    }

    private fun assertAlpha(bitmap: Bitmap, x: Int, y: Int, expected: Int) {
        val actual = Color.alpha(bitmap.getPixel(x, y))
        assertTrue("Alpha at ($x, $y): $actual, expected $expected", abs(actual - expected) <= 1)
    }

    private fun withLayer(test: (ProLayer) -> Unit) {
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "painted-alpha-" + UUID.randomUUID() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            }
        ))
        try {
            val input = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
            try {
                val pixels = IntArray(80 * 40) { i ->
                    if (i / 80 < 20) Color.argb(128, 255, 0, 0) else Color.RED
                }
                input.setPixels(pixels, 0, 80, 0, 0, 80, 40)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                    check(input.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { input.recycle() }
            val prepared = ProMaskSource.open(context, uri, 80, 3_200)
            prepared.bitmap.recycle()
            val layer = ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = "Asymmetric crop", opacity = .75f, rotationDegrees = 90f,
                    layerId = UUID.randomUUID().toString(),
                    edits = EditDocument(cropFrame = CropFrame(.25f, .25f, .75f, .75f))),
                prepared.source.size
            )
            val mask = ProPaintedMask(
                UUID.randomUUID().toString(), requireNotNull(layer.layerId), requireNotNull(layer.nativePlacementId),
                prepared.source, ProMaskCoverage(listOf(
                    ProMaskStroke(listOf(ProMaskPoint(.375f, .375f)), .10f, 0),
                    ProMaskStroke(listOf(ProMaskPoint(.5f, .375f)), .10f, 128),
                    ProMaskStroke(listOf(ProMaskPoint(.5f, .625f)), .10f, 128)
                ))
            )
            test(layer.copy(paintedMask = mask))
        } finally { resolver.delete(uri, null, null) }
    }
}
