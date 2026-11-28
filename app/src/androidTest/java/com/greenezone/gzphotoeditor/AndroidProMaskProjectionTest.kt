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
        assertEquals(49, pixels.columnOffset)
        assertEquals(19, pixels.rowOffset)
        assertEquals(29.75 / 80.0,
            pixels.firstX + pixels.columnOffset * pixels.columnX + pixels.rowOffset * pixels.rowX, .00001)
        assertEquals(15.25 / 40.0,
            pixels.firstY + pixels.columnOffset * pixels.columnY + pixels.rowOffset * pixels.rowY, .00001)
        assertEquals(0.0, pixels.columnX, .00001)
        assertEquals(-.5 / 40, pixels.columnY, .00001)
        assertEquals(.5 / 80, pixels.rowX, .00001)
        assertEquals(0.0, pixels.rowY, .00001)
    }

    @Test fun projectionFollowsTheActualRoundingOfThePreparedDecode() {
        val layer = ProImageGeometry.bind(
            ProLayer("content://test/proxy", edits = EditDocument(cropFrame = CropFrame(.25f, .25f, .75f, .75f))),
            ProPixelSize(401, 201)
        )
        val identity = ProPaintedMaskProjection(layer, 100, 100)
        val proxy = ProPaintedMaskProjection(layer, 100, 100, ProPixelSize(259, 130))
        // Source crop x [100,301), proxy crop [65,194); the same fitted frame spans 100px.
        assertEquals((100f + 201f * .25f) / 401f,
            requireNotNull(identity.pointAt(25f, 50f)).x, .00001f)
        val point = requireNotNull(proxy.pointAt(25f, 50f))
        assertEquals((65f + 129f * .25f) / 259f, point.x, .00001f)
        assertEquals((33f + 65f * .5f) / 130f, point.y, .00001f)
    }
}
