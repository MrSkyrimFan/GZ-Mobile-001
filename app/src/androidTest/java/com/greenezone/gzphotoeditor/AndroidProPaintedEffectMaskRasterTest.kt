package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPaintedEffectMask
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.effectOwner
import com.greenezone.gzphotoeditor.editor.withNewLayerId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProPaintedEffectMaskRasterTest {
    @Test fun theSameOriginalPixelIsMaskedAfterSquareCropAndQuarterTurn() {
        val sourceSize = ProPixelSize(8, 4)
        val canvasSize = ProPixelSize(4, 4)
        val sourceColor = Color.rgb(128, 128, 128)
        val inverted = Color.rgb(127, 127, 127)
        for ((turns, expectedX) in listOf(0 to 1, 1 to 2)) {
            val layer = ProImageGeometry.recordImport(
                ProLayer("content://fixture/effect-mask-source",
                    edits = EditDocument(quarterTurns = turns, crop = CropRatio.SQUARE)).withNewLayerId(),
                sourceSize
            )
            val effect = ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT)
            val source = ProMaskSourceRef("e".repeat(64), 64L, sourceSize)
            val mask = ProPaintedEffectMask(
                UUID.randomUUID().toString(), effect.id, requireNotNull(layer.layerId),
                requireNotNull(layer.nativePlacementId), source,
                ProMaskCoverage(listOf(
                    ProMaskStroke(listOf(ProMaskPoint(3.5f / 8f, 1.5f / 4f)), .1f, 0)
                ))
            )
            val stack = ProEffectStack(requireNotNull(layer.effectOwner()),
                listOf(effect.copy(maskId = mask.id, paintedMask = mask)))
            val authored = ProDocument(listOf(layer.copy(effectStack = stack)),
                background = ProBackground.TRANSPARENT, canvasSize = canvasSize)
            val reopened = requireNotNull(ProStore.decode(ProStore.encode(authored)))
            assertEquals(authored, reopened)
            val result = ProRaster.renderWithLoader(reopened, 4, 4, preview = false) { _, _, _ ->
                Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(sourceColor) }
            }
            try {
                for (row in 0 until 4) for (column in 0 until 4) {
                    // Center crop discards two source columns, or two rows after clockwise rotation.
                    val expected = if (column == expectedX && row == 1) sourceColor else inverted
                    assertEquals("quarterTurns=$turns, pixel ($column, $row)", expected, result.getPixel(column, row))
                }
            } finally { result.recycle() }
        }
    }
}
