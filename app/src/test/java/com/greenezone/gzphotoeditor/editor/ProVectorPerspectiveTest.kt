package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProVectorPerspectiveTest {
    @Test fun signedPerspectiveHasExactIndependentCornerAndInverse() {
        val layer = owner()
        val pose = ProPrecisionTransform(perspectiveX = .25, perspectiveY = -.125)
        assertTrue(ProLayerPrecision.accepts(layer, pose))
        assertFalse(ProLayerPrecision.valid(pose))
        val canonical = requireNotNull(ProLayerPrecision.canonical(pose, allowPerspective = true))
        assertTrue(ProLayerPrecision.validLayer(layer.copy(advancedPrecision = canonical)))
        val projection = requireNotNull(ProPrecisionProjection.create(
            ProPrecisionFrame(ProGeometryPoint(64.0, 64.0), 128.0, 128.0), pose))
        val local = ProGeometryPoint(.2, .8)
        val divisor = .8875
        val expectedX = 64 - 38.4 / divisor
        val expectedY = 64 + 38.4 / divisor
        val actual = requireNotNull(projection.localToArtboard.map(local))
        assertEquals(expectedX, actual.x, 1e-9)
        assertEquals(expectedY, actual.y, 1e-9)
        val inverse = requireNotNull(projection.hit(ProGeometryPoint(expectedX, expectedY)))
        assertEquals(local.x, inverse.x, 1e-9)
        assertEquals(local.y, inverse.y, 1e-9)
        assertNull(ProLayerPrecision.canonical(ProPrecisionTransform(perspectiveX = -0.0), allowPerspective = true))
    }

    @Test fun controlsAndStrokeMiterMustRemainOnTheSameSafeSideOfTheHorizon() {
        val pose = ProPrecisionTransform(pivotX = 1.0, pivotY = 1.0, perspectiveX = .25, perspectiveY = .25)
        val regular = owner()
        assertTrue(ProLayerPrecision.accepts(regular, pose))
        assertFalse(ProLayerPrecision.accepts(owner(handle = ProGeometryPoint(-1.0, -1.0)), pose))
        val wide = owner(stroke = ProVectorStroke(0xff220066.toInt(), 100.0,
            join = ProVectorJoin.MITER, miterLimit = 4.0))
        assertFalse(ProLayerPrecision.accepts(wide, pose))
        assertTrue(ProLayerPrecision.accepts(wide, ProPrecisionTransform(skewX = .1)))
        assertFalse(ProLayerPrecision.accepts(regular, pose.copy(perspectiveX = .251)))
        assertFalse(ProLayerPrecision.accepts(regular.copy(kind = ProLayerKind.IMAGE, cubicPath = null), pose))
    }

    @Test fun linkedSelectionCannotDiscardPerspectiveAndAffineCoverageStillProjects() {
        val plain = owner()
        val recipe = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(.3, .3, .7, .7))))
        val existing = requireNotNull(ProCompoundMask.attach(recipe, plain, 128, 128))
        val masked = plain.copy(compoundMask = existing)
        val perspective = ProPrecisionTransform(perspectiveX = .2, perspectiveY = -.1)
        assertFalse(ProLayerPrecision.supportsVectorPerspective(masked))
        assertFalse(ProLayerPrecision.accepts(masked, perspective))
        assertFalse(ProLayerPrecision.validLayer(masked.copy(advancedPrecision = perspective)))
        assertNull(ProCompoundMask.attach(recipe, plain.copy(advancedPrecision = perspective), 128, 128))
        assertNull(existing.projectionFor(masked.copy(advancedPrecision = perspective), 128, 128))

        val affine = masked.copy(advancedPrecision = ProPrecisionTransform(scaleX = 1.25, skewX = .1))
        assertTrue(ProLayerPrecision.validLayer(affine))
        val projection = requireNotNull(existing.projectionFor(affine, 128, 128))
        val sample = recipe.sampler(projection)
        val alpha = ByteArray(1)
        sample.fill(ProSelectionTile(1, 1, columnOffset = 64, rowOffset = 64), alpha)
        assertEquals(255, alpha[0].toInt() and 255)
        sample.fill(ProSelectionTile(1, 1, columnOffset = 8, rowOffset = 8), alpha)
        assertEquals(0, alpha[0].toInt() and 255)
        assertEquals(recipe, existing.selection)
    }

    private fun owner(handle: ProGeometryPoint? = null, stroke: ProVectorStroke? = null): ProLayer {
        fun id(n: Int) = "f41ec520-9f91-4b49-b09e-" + n.toString().padStart(12, '0')
        val nodes = listOf(
            ProCubicNode(id(4), ProGeometryPoint(.2, .2), outgoing = handle),
            ProCubicNode(id(5), ProGeometryPoint(.8, .2)),
            ProCubicNode(id(6), ProGeometryPoint(.8, .8)),
            ProCubicNode(id(7), ProGeometryPoint(.2, .8))
        )
        val path = ProCubicPath(id(2), id(1), ProPixelSize(128, 128),
            listOf(ProCubicContour(id(3), true, nodes)), ProVectorStyle(fillArgb = 0xff552277.toInt(), stroke = stroke))
        return ProLayer(uri = "", kind = ProLayerKind.SHAPE, layerId = id(1), cubicPath = path)
    }
}
