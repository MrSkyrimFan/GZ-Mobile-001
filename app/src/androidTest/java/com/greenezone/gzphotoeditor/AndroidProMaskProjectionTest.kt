package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProPaintedMaskProjection
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProMaskProjectionTest {
    @Test fun croppedSourceLandmarkAndPixelCentersSurviveRotatedLayer() {
        val source = ProPixelSize(80, 40)
        val edited = EditDocument(cropFrame = CropFrame(.25f, .25f, .75f, .75f))
        val layer = ProImageGeometry.bind(
            ProLayer("content://test/landmark", edits = edited, rotationDegrees = 90f), source
        )
        val projection = ProPaintedMaskProjection(layer, 80, 80)
        val bounds = projection.canvasBounds()
        assertEquals(listOf(20, 0, 60, 80), listOf(bounds.left, bounds.top, bounds.right, bounds.bottom))

        // Raw source (30,15) -> crop (10,5) -> unrotated canvas (20,30) -> canvas (50,20).
        val point = requireNotNull(projection.pointAt(50f, 20f))
        assertEquals(.375f, point.x, .00001f)
        assertEquals(.375f, point.y, .00001f)
        assertNull(projection.pointAt(10f, 40f))
        assertNull(projection.pointAt(Float.NaN, 20f))

        val pixels = projection.region(49, 19, 2, 2)
        assertEquals(29.75 / 80.0, pixels.firstX, .00001)
        assertEquals(15.25 / 40.0, pixels.firstY, .00001)
        assertEquals(0.0, pixels.columnX, .00001)
        assertEquals(-.5 / 40, pixels.columnY, .00001)
        assertEquals(.5 / 80, pixels.rowX, .00001)
        assertEquals(0.0, pixels.rowY, .00001)
    }
}
