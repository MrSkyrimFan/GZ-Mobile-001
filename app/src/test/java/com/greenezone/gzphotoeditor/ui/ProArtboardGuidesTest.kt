package com.greenezone.gzphotoeditor.ui

import com.greenezone.gzphotoeditor.editor.ProLayer
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ProArtboardGuidesTest {
    private val third = 1f / 3f

    @Test fun acquireAndReleaseUseScreenDistanceAtEachViewportScale() {
        val original = .6f
        for (projectedWidth in listOf(200f, 400f, 960f)) {
            fun snap(offset: Float, previous: Float? = null): Float? =
                ProArtboardGuides.snapAxis(third + offset / projectedWidth, original, projectedWidth,
                    previous?.let { ProGuideAxisSnap(it, it) }, 8f, 12f)?.layerPosition

            assertNull(snap(10f))
            assertEquals(third, snap(7f))
            assertEquals(third, snap(11f, third))
            assertNull(snap(13f, third))
            assertNull(snap(-10f))
            assertEquals(third, snap(-7f))
            assertEquals(third, snap(-11f, third))
            assertNull(snap(-13f, third))
        }
    }

    @Test fun stationaryAxisDoesNotJumpAndProjectionChoosesNearestGuide() {
        assertNull(ProArtboardGuides.snapAxis(.49f, .49f, 300f, null, 8f, 12f))
        assertNull(ProArtboardGuides.snapAxis(.494f, .49f, 300f, null, 8f, 12f))
        assertEquals(ProGuideAxisSnap(.5f, .5f), ProArtboardGuides.snapAxis(.494f, .61f, 300f, null, 8f, 12f))
        val secondThird = 2f / 3f
        assertEquals(ProGuideAxisSnap(secondThird, secondThird), ProArtboardGuides.snapAxis(.65f, .48f, 300f, null, 8f, 12f))
        assertNull(ProArtboardGuides.snapAxis(1f, .48f, 300f, ProGuideAxisSnap(secondThird, secondThird), 8f, 12f))
    }

    @Test fun projectedPhotoEdgesKeepTheGuideSeparateFromTheLayerCenter() {
        val candidates = ProArtboardGuides.withPhotoEdges(.5f, .375f, .625f)
        val left = ProGuideAxisSnap(.125f, 0f)
        val right = ProGuideAxisSnap(.875f, 1f)
        assertEquals(left, ProArtboardGuides.snapAxis(.14f, .5f, 400f, null, 8f, 12f, candidates))
        assertEquals(left, ProArtboardGuides.snapAxis(.15f, .5f, 400f, left, 8f, 12f, candidates))
        assertNull(ProArtboardGuides.snapAxis(.16f, .5f, 400f, left, 8f, 12f, candidates))
        assertEquals(right, ProArtboardGuides.snapAxis(.86f, .5f, 400f, null, 8f, 12f, candidates))
        assertNull(ProArtboardGuides.snapAxis(.125f, .125f, 400f, null, 8f, 12f, candidates))

        val leadingAtThird = ProGuideAxisSnap(.5f + (third - .375f), third)
        val trailingAtCenter = ProGuideAxisSnap(.375f, .5f)
        assertEquals(leadingAtThird, ProArtboardGuides.snapAxis(leadingAtThird.layerPosition + .01f,
            .5f, 400f, null, 8f, 12f, candidates))
        assertEquals(trailingAtCenter, ProArtboardGuides.snapAxis(.38f, .5f, 400f, null, 8f, 12f, candidates))
        val authored = ProArtboardGuides.withPhotoEdges(.5f, .375f, .625f, .375f)
        assertEquals(ProGuideAxisSnap(.375f, .375f),
            ProArtboardGuides.snapAxis(.375f, .5f, 400f, null, 8f, 12f, authored))
        val coincident = ProArtboardGuides.withPhotoEdges(.5f, third, 2f / 3f)
        assertEquals(ProGuideAxisSnap(.5f, .5f),
            ProArtboardGuides.snapAxis(.5f, .75f, 400f, null, 8f, 12f, coincident))

        fun projectedTargets(photo: ProLayer, frame: ProCanvasFrame): List<ProGuideAxisSnap> {
            val projected = requireNotNull(ProObjectGeometry.project(photo, frame, 24f))
            return ProArtboardGuides.withPhotoEdges(
                photo.x,
                (projected.corners.minOf { it.x } - frame.left) / frame.w,
                (projected.corners.maxOf { it.x } - frame.left) / frame.w
            )
        }

        val photo = ProLayer("content://fixture/photo", x = .375f, aspect = 32f / 96f)
        val frame = ProCanvasFrame(320f, 320f, 96, 96, ProViewport())
        val projectedEdges = projectedTargets(photo, frame)
        assertTrue(projectedEdges.any { it.guide == 2f / 3f && it.layerPosition == java.lang.Math.nextUp(.5f) })
        assertEquals(ProGuideAxisSnap(.5f, .5f),
            ProArtboardGuides.snapAxis(.51f, photo.x, frame.w, null, 8f, 12f, projectedEdges))

        val narrowPhoto = photo.copy(x = .625f, aspect = 5f / 80f)
        val widerFrame = ProCanvasFrame(384f, 384f, 80, 80, ProViewport())
        val equidistantTargets = projectedTargets(narrowPhoto, widerFrame)
        val proposed = .515625f
        val edgeAtCenter = equidistantTargets.first { it.guide == .5f && it.layerPosition in .53f.. .54f }
        assertEquals(.53125f, edgeAtCenter.layerPosition, .000001f)
        assertTrue(abs(proposed - edgeAtCenter.layerPosition) < abs(proposed - .5f))
        assertEquals(ProGuideAxisSnap(.5f, .5f),
            ProArtboardGuides.snapAxis(proposed, narrowPhoto.x, widerFrame.w, null, 8f, 12f, equidistantTargets))
    }
}
