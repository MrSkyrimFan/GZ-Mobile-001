package com.greenezone.gzphotoeditor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularStickerCanvasGeometryTest {
    private val layer = StickerOverlay(
        UUID(0, 1), RegularStickerRef("fluent-3d-v1", "1f951"), "a".repeat(64),
        width = .28f, height = .16f, rotation = 90f
    )

    @Test fun rotatedFrameUsesPhysicalPixelsForHandlesAndBodyHit() {
        val canvas = Size(500f, 280f)
        val geometry = StickerCanvasGeometry(imageSpace(500f, 280f, 320, 160), canvas, layer, 24f)
        val center = geometry.center
        assertEquals(Offset(250f, 140f), center)
        assertEquals(230f, geometry.corners[2].x, .0001f)
        assertEquals(210f, geometry.corners[2].y, .0001f)
        assertNull(geometry.hit(center + Offset(-55f, 0f)))
        assertEquals(StickerCanvasRole.MOVE, geometry.hit(center + Offset(0f, 45f)))
        val from = center + Offset(0f, 45f)
        val moved = requireNotNull(geometry.transform(StickerCanvasRole.MOVE, from, from + Offset(50f, -25f)))
        assertEquals(.6f, moved.x, .0001f)
        assertEquals(.4f, moved.y, .0001f)
        assertEquals(layer.copy(x = moved.x, y = moved.y), moved)
    }

    @Test fun scalePreservesProportionsAndRotationCrossesTheSignedBoundary() {
        val geometry = StickerCanvasGeometry(imageSpace(500f, 280f, 320, 160), Size(500f, 280f), layer, 24f)
        val resize = requireNotNull(geometry.resize).position
        val center = geometry.center
        assertEquals(StickerCanvasRole.RESIZE, geometry.hit(resize))
        val radial = resize - center
        val grown = requireNotNull(geometry.transform(StickerCanvasRole.RESIZE, resize, center + radial * 1.6f))
        assertEquals(.448f, grown.width, .0001f)
        assertEquals(.256f, grown.height, .0001f)
        val smallest = requireNotNull(geometry.transform(StickerCanvasRole.RESIZE, resize, center))
        val largest = requireNotNull(geometry.transform(StickerCanvasRole.RESIZE, resize, center + radial * 30f))
        assertEquals(StickerOverlay.MIN_SIZE, smallest.height, .00001f)
        assertEquals(1f, largest.width, .00001f)
        assertEquals(layer.width / layer.height, largest.width / largest.height, .0001f)

        val almost = layer.copy(rotation = 170f)
        val nearBoundary = StickerCanvasGeometry(imageSpace(500f, 280f, 320, 160), Size(500f, 280f), almost, 24f)
        val rotate = requireNotNull(nearBoundary.rotate).position
        assertEquals(StickerCanvasRole.ROTATE, nearBoundary.hit(rotate))
        val ray = rotate - center
        val turn = (40.0 * PI / 180.0).toFloat()
        val destination = center + Offset(ray.x * cos(turn) - ray.y * sin(turn), ray.x * sin(turn) + ray.y * cos(turn))
        val rotated = requireNotNull(nearBoundary.transform(StickerCanvasRole.ROTATE, rotate, destination))
        assertEquals(-150f, rotated.rotation, .0001f)
        assertEquals(almost.copy(rotation = rotated.rotation), rotated)
    }

    @Test fun compactViewportKeepsHandleHitAreasReachableAndSeparate() {
        val canvas = Size(320f, 220f)
        val sticky = layer.copy(x = .06f, y = .08f, width = .14f, height = .1f, rotation = -31f)
        val geometry = StickerCanvasGeometry(imageSpace(320f, 220f, 320, 160), canvas, sticky, 24f)
        val resize = geometry.resize
        val rotate = geometry.rotate
        assertNotNull(resize)
        assertNotNull(rotate)
        for (handle in listOf(requireNotNull(resize), requireNotNull(rotate))) {
            assertTrue(handle.position.x in 24f..296f && handle.position.y in 24f..196f)
        }
        assertTrue((resize.position - rotate.position).getDistance() > 48f)
        assertEquals(StickerCanvasRole.RESIZE, geometry.hit(resize.position + Offset(23f, 0f)))
        assertEquals(StickerCanvasRole.ROTATE, geometry.hit(rotate.position + Offset(0f, 23f)))
    }
}
