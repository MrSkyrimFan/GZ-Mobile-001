package com.greenezone.gzphotoeditor.ui

import androidx.compose.ui.geometry.Offset
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProObjectGeometryTest {
    private fun shape(
        x: Float = .5f, y: Float = .5f, scale: Float = 1f, angle: Float = 0f,
        width: Float = .38f, height: Float = .25f
    ) = ProLayer(
        uri = "", kind = ProLayerKind.SHAPE, x = x, y = y, scale = scale, rotationDegrees = angle,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay(width = width, height = height))))
    )

    @Test fun rotatedBodyHitUsesFrozenViewportAndDoesNotAcceptItsAxisAlignedEnvelope() {
        val frame = ProCanvasFrame(420f, 260f, 600, 360, ProViewport(1.6f, .48f, .56f))
        val layer = shape(x = .53f, y = .55f, angle = 45f, width = .4f, height = .09f)
        val objectFrame = requireNotNull(ProObjectGeometry.project(layer, frame, 24f))
        val center = objectFrame.center
        val body = center + Offset(42f, 42f)
        assertEquals(ProObjectRole.MOVE, objectFrame.hit(body))
        assertNull(objectFrame.hit(center + Offset(-36f, 36f)))

        val moved = requireNotNull(objectFrame.transform(ProObjectRole.MOVE, body,
            body + Offset(frame.w * .10f, -frame.h * .08f)))
        assertEquals(.63f, moved.x, .0001f)
        assertEquals(.47f, moved.y, .0001f)
        assertEquals(1f, moved.scale, .0001f)
        assertEquals(45f, moved.rotationDegrees, .0001f)
        assertEquals(layer.x, frame.point(center).x, .0001f)
        assertEquals(layer.y, frame.point(center).y, .0001f)
    }

    @Test fun tinyRotatedObjectNearAnEdgeKeepsDistinctInViewportTargetsAndAMovableBody() {
        val frame = ProCanvasFrame(400f, 400f, 400, 400, ProViewport())
        val objectFrame = requireNotNull(
            ProObjectGeometry.project(shape(x = .10f, y = .12f, scale = .1f, angle = 30f), frame, 24f)
        )
        val resize = requireNotNull(objectFrame.resize).position
        val rotate = requireNotNull(objectFrame.rotate).position
        for (target in listOf(resize, rotate)) {
            assertTrue(target.x in 24f..376f)
            assertTrue(target.y in 24f..376f)
            assertTrue((target - objectFrame.center).getDistance() > 24f)
        }
        assertTrue((resize - rotate).getDistance() > 48f)
        assertEquals(ProObjectRole.RESIZE, objectFrame.hit(resize + Offset(23.9f, 0f)))
        assertEquals(ProObjectRole.ROTATE, objectFrame.hit(rotate + Offset(0f, 23.9f)))
        assertEquals(ProObjectRole.MOVE, objectFrame.hit(objectFrame.center))
    }

    @Test fun cornerResizeAndRotationKeepTheSamePivotAndSupportedRanges() {
        val frame = ProCanvasFrame(500f, 420f, 500, 420, ProViewport(1.25f, .53f, .49f))
        val layer = shape(angle = 170f)
        val objectFrame = requireNotNull(ProObjectGeometry.project(layer, frame, 24f))
        val pivot = objectFrame.center
        val corner = requireNotNull(objectFrame.resize).position
        val rotation = requireNotNull(objectFrame.rotate).position
        val radial = rotation - pivot

        val resized = requireNotNull(objectFrame.transform(ProObjectRole.RESIZE, corner,
            pivot + (corner - pivot) * 1.35f))
        assertEquals(1.35f, resized.scale, .0001f)
        assertEquals(layer.x, resized.x, .0001f)
        assertEquals(layer.y, resized.y, .0001f)
        assertEquals(170f, resized.rotationDegrees, .0001f)
        val capped = requireNotNull(objectFrame.transform(ProObjectRole.RESIZE, corner,
            pivot + (corner - pivot) * 3f))
        assertEquals(2f, capped.scale, .0001f)

        val rotated = requireNotNull(objectFrame.transform(ProObjectRole.ROTATE, rotation,
            pivot + Offset(-radial.y, radial.x)))
        assertEquals(-100f, rotated.rotationDegrees, .001f)
        assertEquals(1f, rotated.scale, .0001f)
        assertEquals(layer.x, rotated.x, .0001f)
        assertEquals(layer.y, rotated.y, .0001f)
        assertNull(objectFrame.transform(ProObjectRole.ROTATE, rotation, pivot))
    }

    @Test fun croppedImageBoundsUseTheEditedAspectAndHiddenTargetsCannotCaptureGestures() {
        val frame = ProCanvasFrame(500f, 320f, 500, 320, ProViewport())
        val crop = ProLayer(
            uri = "content://test/cropped", edits = EditDocument(crop = CropRatio.PORTRAIT),
            aspect = .8f, sourceSize = ProPixelSize(800, 400)
        )
        val projected = requireNotNull(ProObjectGeometry.project(crop, frame, 24f))
        val width = (projected.corners[1] - projected.corners[0]).getDistance()
        val height = (projected.corners[2] - projected.corners[1]).getDistance()
        assertEquals(.8f, width / height, .002f)
        assertEquals(320f, height, .002f)
        assertNull(ProObjectGeometry.project(crop.copy(visible = false), frame, 24f))
        assertNull(ProObjectGeometry.project(crop.copy(opacity = 0f), frame, 24f))
    }
}
