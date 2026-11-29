package com.greenezone.gzphotoeditor.editor

import java.util.Random
import java.util.concurrent.CancellationException
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProPrecisionProjectionTest {
    private val perspectiveFrame = ProPrecisionFrame(ProGeometryPoint(120.0, 70.0), 100.0, 50.0)
    private val perspective = ProPrecisionTransform(
        scaleX = 1.5, scaleY = .5, skewX = .2, skewY = -.1, pivotX = .25, pivotY = .5,
        perspectiveX = .4, perspectiveY = -.2
    )

    @Test
    fun noAdvancedAxesReproducesTheOrdinaryUniformLayerPose() {
        val canvasWidth = 640
        val canvasHeight = 480
        val layer = ProLayer("content://projection-test/image", x = .25f, y = .75f, scale = .75f,
            rotationDegrees = 30f, aspect = 2f)
        val fitted = ProMath.bounds(layer, canvasWidth, canvasHeight)
        val width = (fitted.right - fitted.left).toDouble()
        val height = (fitted.bottom - fitted.top).toDouble()
        assertEquals(480.0, width, EPSILON)
        assertEquals(240.0, height, EPSILON)
        val center = ProGeometryPoint(160.0, 360.0)
        val mapping = project(ProPrecisionFrame(center, width, height, layer.rotationDegrees.toDouble()))
        val cosine = sqrt(3.0) / 2
        assertPoint(center, mapping.localToArtboard.map(ProGeometryPoint(.5, .5)))
        assertPoint(ProGeometryPoint(160 - 240 * cosine + 60, 360 - 120 - 120 * cosine), mapping.corners[0])
        assertPoint(ProGeometryPoint(160 + 240 * cosine - 60, 360 + 120 + 120 * cosine), mapping.corners[2])
        assertPoint(ProGeometryPoint(0.0, 0.0), mapping.hit(mapping.corners[0]))
        assertPoint(ProGeometryPoint(1.0, 1.0), mapping.hit(mapping.corners[2]))
    }

    @Test
    fun nonuniformSkewAndRotationHoldTheExplicitOffCenterPivot() {
        val anchor = ProGeometryPoint(301.0, 171.0)
        val frame = ProPrecisionFrame(anchor, 200.0, 80.0, 90.0)
        val advanced = ProPrecisionTransform(scaleX = 1.25, scaleY = .5, skewX = .3, skewY = -.25,
            pivotX = .25, pivotY = .25)
        val mapping = project(frame, advanced)
        val pivot = ProGeometryPoint(.25, .25)
        val local = ProGeometryPoint(.75, .5)
        // The centered scaled point is (125, 10). Shear gives (128, -21.25).
        val output = ProGeometryPoint(322.25, 299.0)
        assertPoint(anchor, mapping.localToArtboard.map(pivot))
        assertPoint(output, mapping.localToArtboard.map(local))
        assertPoint(pivot, mapping.hit(anchor))
        assertPoint(local, mapping.hit(output))
        assertPoint(anchor, project(frame.copy(rotationDegrees = -85.0), advanced.copy(scaleX = 2.3))
            .localToArtboard.map(pivot))
    }

    @Test
    fun perspectiveMatchesIndependentRationalCornersAndBounds() {
        val mapping = project(perspectiveFrame, perspective)
        val expected = listOf(
            ProGeometryPoint(80.0, 61.25),
            ProGeometryPoint(120 + 110 / 1.4, 70 - 23.75 / 1.4),
            ProGeometryPoint(120 + 115 / 1.2, 70 + 1.25 / 1.2),
            ProGeometryPoint(76.25, 90.3125)
        )
        expected.zip(mapping.corners).forEach { (golden, value) -> assertPoint(golden, value) }
        assertEquals(76.25, mapping.bounds.left, EPSILON)
        assertEquals(70 - 23.75 / 1.4, mapping.bounds.top, EPSILON)
        assertEquals(120 + 115 / 1.2, mapping.bounds.right, EPSILON)
        assertEquals(90.3125, mapping.bounds.bottom, EPSILON)

        // (75, 9.375) becomes (76.875, 1.875) before its 1.125 homogeneous divisor.
        val known = ProGeometryPoint(120 + 76.875 / 1.125, 70 + 1.875 / 1.125)
        assertPoint(known, mapping.localToArtboard.map(ProGeometryPoint(.75, .875)))
        assertPoint(ProGeometryPoint(.75, .875), mapping.hit(known))
        for (row in 0..10) for (column in 0..10) {
            val sample = checkNotNull(mapping.localToArtboard.map(ProGeometryPoint(column / 10.0, row / 10.0)))
            assertTrue(sample.x in (mapping.bounds.left - EPSILON)..(mapping.bounds.right + EPSILON))
            assertTrue(sample.y in (mapping.bounds.top - EPSILON)..(mapping.bounds.bottom + EPSILON))
        }
    }

    @Test
    fun cropThenPoseThenZoomComposeInThatOrderAndInvertTheSameSourcePoint() {
        val crop = checkNotNull(ProProjectiveMap.affine(0.0, 2.0, -.5, -2.0, 0.0, 1.5))
        val workspace = project(perspectiveFrame, perspective)
        val viewport = checkNotNull(ProProjectiveMap.affine(1.75, 0.0, -39.0, 0.0, 1.75, 17.0))
        val source = ProGeometryPoint(.625, .5)
        val knownCrop = ProGeometryPoint(.5, .25)
        assertPoint(knownCrop, crop.map(source))

        val placed = checkNotNull(workspace.localToArtboard.after(crop))
        val screen = checkNotNull(viewport.after(placed))
        // Crop leads to (36.25, -10) relative to our pivot before the 1.15 divisor.
        val expected = ProGeometryPoint(1.75 * (120 + 36.25 / 1.15) - 39,
            1.75 * (70 - 10 / 1.15) + 17)
        assertPoint(expected, screen.map(source))
        assertPoint(source, checkNotNull(screen.inverse()).map(expected))
        val artboardPoint = checkNotNull(checkNotNull(viewport.inverse()).map(expected))
        assertPoint(knownCrop, workspace.hit(artboardPoint))
    }

    @Test
    fun inverseHitExcludesAabbOnlyPointsAndRejectsTheInverseHorizon() {
        val square = project(ProPrecisionFrame(ProGeometryPoint(100.0, 100.0), 100.0, 100.0, 45.0))
        val falseHit = ProGeometryPoint(30.0, 30.0)
        assertTrue(falseHit.x in square.bounds.left..square.bounds.right &&
            falseHit.y in square.bounds.top..square.bounds.bottom)
        assertNull(square.hit(falseHit))
        assertPoint(ProGeometryPoint(.5, .5), square.hit(ProGeometryPoint(100.0, 100.0)))

        val tilt = project(ProPrecisionFrame(ProGeometryPoint(0.0, 0.0), 100.0, 80.0),
            ProPrecisionTransform(pivotX = 0.0, pivotY = 0.0, perspectiveX = .5))
        assertNull(tilt.artboardToLocal.map(ProGeometryPoint(200.0, 0.0)))
        assertNull(tilt.hit(ProGeometryPoint(100.0, 0.0)))
        assertPoint(ProGeometryPoint(1.0, .5), tilt.hit(ProGeometryPoint(100.0 / 1.5, 40.0 / 1.5)))
        assertNull(tilt.hit(ProGeometryPoint(Double.NaN, 0.0)))
    }

    @Test
    fun roundTripsManyIndependentAsymmetricFramesWithoutExposingMutableGeometry() {
        val random = Random(28)
        repeat(64) {
            val frame = ProPrecisionFrame(
                ProGeometryPoint(2500 * random.nextDouble() - 1250, 1900 * random.nextDouble() - 950),
                20 + 1800 * random.nextDouble(), 40 + 1000 * random.nextDouble(), 360 * random.nextDouble() - 180
            )
            val params = ProPrecisionTransform(
                .25 + 3.75 * random.nextDouble(), .25 + 3.75 * random.nextDouble(),
                .65 - 1.3 * random.nextDouble(), .65 - 1.3 * random.nextDouble(),
                random.nextDouble(), random.nextDouble(),
                .28 - .56 * random.nextDouble(), .28 - .56 * random.nextDouble()
            )
            val projection = project(frame, params)
            repeat(32) {
                val input = ProGeometryPoint(random.nextDouble(), random.nextDouble())
                val point = checkNotNull(projection.localToArtboard.map(input))
                assertPoint(input, projection.hit(point))
            }
            val copied = projection.localToArtboard.matrixValues()
            copied.fill(Double.NaN)
            assertPoint(frame.pivotOnArtboard, projection.localToArtboard.map(
                ProGeometryPoint(params.pivotX, params.pivotY)))
        }
    }

    @Test
    fun rejectsNonfiniteDegenerateFoldedNearHorizonAndNumericallyUnstableTransforms() {
        val frame = perspectiveFrame
        assertNull(ProPrecisionProjection.create(frame.copy(widthPx = Double.POSITIVE_INFINITY)))
        assertNull(ProPrecisionProjection.create(frame.copy(heightPx = 0.0)))
        assertNull(ProPrecisionProjection.create(frame.copy(rotationDegrees = 180.01)))
        assertNull(ProPrecisionProjection.create(frame.copy(pivotOnArtboard = ProGeometryPoint(1e12, 0.0))))
        for (params in listOf(
            ProPrecisionTransform(scaleX = 0.0),
            ProPrecisionTransform(scaleY = Double.NaN),
            ProPrecisionTransform(pivotX = -1.0),
            ProPrecisionTransform(skewX = 1.0, skewY = 1.0),
            ProPrecisionTransform(skewX = 1.1, skewY = 1.1),
            ProPrecisionTransform(skewX = 1.0, skewY = .99),
            ProPrecisionTransform(pivotX = 0.0, perspectiveX = -1.0),
            ProPrecisionTransform(pivotX = 0.0, perspectiveX = -.8),
            ProPrecisionTransform(pivotX = 0.0, pivotY = 0.0, perspectiveX = -.6, perspectiveY = -.6)
        )) assertNull(ProPrecisionProjection.create(frame, params))

        assertNull(ProProjectiveMap.affine(1.0, 2.0, 0.0, 3.0, 6.0, 0.0))
        val huge = checkNotNull(ProProjectiveMap.affine(1e9, 0.0, 0.0, 0.0, 1e9, 0.0))
        assertNull(huge.after(huge))
        assertNull(huge.map(ProGeometryPoint(1e6, 0.0)))
        val unsafe = ProPrecisionFrame(ProGeometryPoint(1e8, 1e8), .001, .001)
        assertNull(ProPrecisionProjection.create(unsafe, perspective))
        assertNotNull(ProPrecisionProjection.create(frame, ProPrecisionTransform(pivotX = 0.0, perspectiveX = -.75)))
    }

    @Test
    fun cancellationDuringCornerChecksDoesNotPublishAPartialPose() {
        val previous = project(perspectiveFrame)
        var published = previous
        var checks = 0
        try {
            val next = ProPrecisionProjection.create(perspectiveFrame, perspective) {
                if (++checks == 4) throw CancellationException()
            }
            published = checkNotNull(next)
            fail("Expected geometry cancellation")
        } catch (_: CancellationException) {
            assertEquals(4, checks)
            assertEquals(previous, published)
        }
        assertPoint(ProGeometryPoint(120.0, 70.0), published.localToArtboard.map(ProGeometryPoint(.5, .5)))
    }

    private fun project(
        frame: ProPrecisionFrame,
        params: ProPrecisionTransform = ProPrecisionTransform()
    ): ProPrecisionProjection = checkNotNull(ProPrecisionProjection.create(frame, params))

    private fun assertPoint(expected: ProGeometryPoint, actual: ProGeometryPoint?) {
        val point = checkNotNull(actual)
        assertEquals(expected.x, point.x, EPSILON)
        assertEquals(expected.y, point.y, EPSILON)
    }

    companion object { private const val EPSILON = 1e-8 }
}
