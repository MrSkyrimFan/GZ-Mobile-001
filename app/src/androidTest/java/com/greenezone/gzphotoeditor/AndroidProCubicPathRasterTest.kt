package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCubicPathRasterTest {
    private val size = ProPixelSize(128, 128)
    private val identity = checkNotNull(ProProjectiveMap.affine(128.0, 0.0, 0.0, 0.0, 128.0, 0.0))

    @Test
    fun cubicHandlesBowTheActualStrokeAndOnlyClosedContoursGetFill() {
        val first = node(10, 20, 80).copy(outgoing = point(20, 8))
        val last = node(11, 100, 80).copy(incoming = point(100, 8))
        val contour = ProCubicContour(id(3), false, listOf(first, last))
        val vector = path(listOf(contour), ProVectorStyle(Color.RED,
            stroke = ProVectorStroke(Color.GREEN, 8.0)))
        val open = render(vector)
        val closed = render(checkNotNull(vector.setClosed(contour.id, true)))
        try {
            // At t=.5, y = .25*80 + .75*8 = 26 px. A straight-line approximation misses it.
            assertEquals(Color.GREEN, open.getPixel(60, 26))
            assertEquals(0, open.getPixel(60, 50))
            assertEquals(0, open.getPixel(60, 80))
            assertEquals(Color.GREEN, closed.getPixel(60, 26))
            assertEquals(Color.RED, closed.getPixel(60, 50))
            assertEquals(Color.GREEN, closed.getPixel(60, 80))
        } finally {
            open.recycle()
            closed.recycle()
        }
    }

    @Test
    fun evenOddHoleAndIndependentFillStrokeAlphaProduceKnownPixels() {
        val outline = rectangle(3, 16, 112)
        val hole = rectangle(4, 48, 80)
        val ordinary = path(listOf(outline, hole), ProVectorStyle(fillArgb = Color.RED))
        val evenOdd = checkNotNull(ordinary.withStyle(ordinary.style.copy(fillRule = ProVectorFillRule.EVEN_ODD)))
        val winding = render(ordinary)
        val punched = render(evenOdd)
        try {
            assertEquals(Color.RED, winding.getPixel(64, 64))
            assertEquals(0, punched.getPixel(64, 64))
            assertEquals(Color.RED, punched.getPixel(24, 64))
            assertEquals(0, punched.getPixel(4, 64))
        } finally {
            winding.recycle()
            punched.recycle()
        }

        val translucent = path(listOf(outline), ProVectorStyle(0x80ff0000.toInt(),
            stroke = ProVectorStroke(0x800000ff.toInt(), 8.0)))
        val alpha = render(translucent)
        try {
            assertEquals(0x80ff0000.toInt(), alpha.getPixel(64, 64))
            assertEquals(0x800000ff.toInt(), alpha.getPixel(14, 64))
            val overlap = alpha.getPixel(18, 64)
            assertTrue(abs(Color.alpha(overlap) - 192) <= 1)
            assertTrue(abs(Color.red(overlap) - 85) <= 1)
            assertTrue(abs(Color.blue(overlap) - 170) <= 1)
            assertEquals(0, Color.green(overlap))
            assertEquals(0, alpha.getPixel(4, 64))
        } finally { alpha.recycle() }
    }

    @Test
    fun contourDirectionChangesOnlyNonzeroOverlapAndPreservesUnfilledSolidStrokePixels() {
        val outer = rectangle(3, 16, 112)
        val inner = rectangle(4, 48, 80)
        val sameWinding = path(listOf(outer, inner), ProVectorStyle(fillArgb = Color.RED))
        val opposite = checkNotNull(sameWinding.reverseClosedContour(inner.id))
        val parity = checkNotNull(sameWinding.withStyle(sameWinding.style.copy(fillRule = ProVectorFillRule.EVEN_ODD)))
        val reversedParity = checkNotNull(parity.reverseClosedContour(inner.id))
        val solid = path(listOf(outer), ProVectorStyle(stroke = ProVectorStroke(0x800000ff.toInt(), 8.0)))
        val reversedSolid = checkNotNull(solid.reverseClosedContour(outer.id))
        fun image(vector: ProCubicPath): IntArray {
            val bitmap = render(vector)
            return try { pixels(bitmap) } finally { bitmap.recycle() }
        }
        val filled = image(sameWinding)
        val cut = image(opposite)
        assertEquals(Color.RED, filled[64 * 128 + 64])
        assertEquals(0, cut[64 * 128 + 64])
        assertEquals(Color.RED, cut[64 * 128 + 24])
        assertEquals(0, cut[64 * 128 + 4])
        assertArrayEquals(cut, image(parity))
        assertArrayEquals(cut, image(reversedParity))
        assertEquals(0x800000ff.toInt(), image(solid)[64 * 128 + 14])
        assertArrayEquals(image(solid), image(reversedSolid))
    }

    @Test
    fun localGradientHasKnownPremultipliedPixelsAndLeavesOpenContoursUnfilled() {
        val closed = rectangle(3, 24, 104)
        val open = ProCubicContour(id(4), false, listOf(node(42, 2, 8), node(43, 22, 8), node(44, 12, 22)))
        val gradient = ProBackdropGradient(0x00ff0000, Color.BLUE, 0)
        val vector = path(listOf(closed, open), ProVectorStyle(
            stroke = ProVectorStroke(Color.GREEN, 2.0), gradientFill = gradient
        ))
        val transparent = render(vector)
        val opaque = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val rotated = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        try {
            val rotation = requireNotNull(ProProjectiveMap.affine(0.0, -128.0, 128.0, 128.0, 0.0, 0.0))
            assertTrue(ProCubicPathRaster.draw(Canvas(opaque), vector, identity))
            assertTrue(ProCubicPathRaster.draw(Canvas(rotated), vector, rotation))
            // The closed fill spans local x=24..104. Alpha at output pixel centers
            // follows (x+.5-24)/80. The transparent red stop contributes no color.
            for ((x, expected) in listOf(30 to 21, 64 to 129, 96 to 231)) {
                val pixel = transparent.getPixel(x, 64)
                assertTrue(abs(Color.alpha(pixel) - expected) <= 2)
                assertEquals(0, Color.red(pixel))
                assertEquals(255, Color.blue(pixel))
                assertEquals(pixel, rotated.getPixel(63, x))
                val composite = opaque.getPixel(x, 64)
                assertEquals(255, Color.alpha(composite))
                assertEquals(0, Color.red(composite))
                assertTrue(abs(Color.green(composite) - (255 - expected)) <= 2)
                assertTrue(abs(Color.blue(composite) - expected) <= 2)
            }
            assertEquals(Color.GREEN, transparent.getPixel(24, 64))
            assertEquals(0, transparent.getPixel(12, 14))
            assertEquals(0, transparent.getPixel(110, 64))
        } finally {
            listOf(transparent, opaque, rotated).forEach(Bitmap::recycle)
        }
    }

    @Test
    fun capJoinAndDashAreDistinctRealStrokePixels() {
        val horizontal = ProCubicContour(id(3), false, listOf(node(10, 24, 32), node(11, 104, 32)))
        fun cap(kind: ProVectorCap) =
            render(path(listOf(horizontal), ProVectorStyle(stroke = ProVectorStroke(Color.BLUE, 10.0, cap = kind))))
        val butt = cap(ProVectorCap.BUTT)
        val round = cap(ProVectorCap.ROUND)
        val square = cap(ProVectorCap.SQUARE)
        try {
            assertEquals(0, butt.getPixel(20, 32))
            assertEquals(Color.BLUE, round.getPixel(20, 32))
            assertEquals(0, round.getPixel(19, 27))
            assertEquals(Color.BLUE, square.getPixel(19, 27))
        } finally {
            butt.recycle()
            round.recycle()
            square.recycle()
        }

        val angle = ProCubicContour(id(5), false, listOf(node(12, 32, 64), node(13, 64, 32), node(14, 96, 64)))
        fun join(kind: ProVectorJoin, miter: Double = 4.0) = render(path(listOf(angle), ProVectorStyle(
            stroke = ProVectorStroke(Color.BLUE, 16.0, join = kind, miterLimit = miter))))
        val pointed = join(ProVectorJoin.MITER)
        val cappedMiter = join(ProVectorJoin.MITER, 1.0)
        val rounded = join(ProVectorJoin.ROUND)
        val bevel = join(ProVectorJoin.BEVEL)
        try {
            assertEquals(Color.BLUE, pointed.getPixel(64, 22))
            assertEquals(0, cappedMiter.getPixel(64, 22))
            assertEquals(0, rounded.getPixel(64, 22))
            assertEquals(Color.BLUE, rounded.getPixel(64, 25))
            assertEquals(0, bevel.getPixel(64, 25))
        } finally {
            pointed.recycle()
            cappedMiter.recycle()
            rounded.recycle()
            bevel.recycle()
        }

        fun dash(phase: Double) = render(path(listOf(horizontal), ProVectorStyle(
            stroke = ProVectorStroke(Color.BLUE, 6.0, dash = ProVectorDash(listOf(8.0, 6.0), phase)))))
        val baseline = dash(0.0)
        val phased = dash(4.0)
        try {
            assertEquals(Color.BLUE, baseline.getPixel(30, 32))
            assertEquals(0, baseline.getPixel(34, 32))
            assertEquals(Color.BLUE, baseline.getPixel(42, 32))
            assertEquals(0, phased.getPixel(30, 32))
            assertEquals(Color.BLUE, phased.getPixel(36, 32))
        } finally {
            baseline.recycle()
            phased.recycle()
        }
    }

    @Test
    fun projectiveLayerMappingDrawsActualFillAndRestoresTheCallerCanvas() {
        val vector = path(listOf(rectangle(3, 32, 96)), ProVectorStyle(fillArgb = Color.GREEN))
        val projection = checkNotNull(ProPrecisionProjection.create(
            ProPrecisionFrame(ProGeometryPoint(48.0, 76.0), 84.0, 76.0, 25.0),
            ProPrecisionTransform(scaleX = 1.2, scaleY = .8, skewX = .2, pivotX = .3, pivotY = .4,
                perspectiveX = .6, perspectiveY = -.15)
        ))
        val target = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(target)
            val initialSaveCount = canvas.saveCount
            assertTrue(ProCubicPathRaster.draw(canvas, vector, projection.localToArtboard))
            assertEquals(initialSaveCount, canvas.saveCount)
            val mapped = checkNotNull(projection.localToArtboard.map(point(64, 64)))
            assertEquals(Color.GREEN, target.getPixel(mapped.x.toInt(), mapped.y.toInt()))
            assertEquals(0, target.getPixel(122, 7))
            canvas.drawRect(2f, 2f, 9f, 9f, Paint().apply { color = Color.RED })
            assertEquals(Color.RED, target.getPixel(4, 4))
        } finally { target.recycle() }
    }

    @Test
    fun horizonRejectionAndCancellationDuringPathPreparationLeaveTheCanvasUntouched() {
        val frame = ProPrecisionFrame(ProGeometryPoint(14.0, 20.0), 96.0, 96.0)
        val forward = checkNotNull(ProPrecisionProjection.create(frame,
            ProPrecisionTransform(pivotX = 0.0, perspectiveX = 1.0))).localToArtboard
        val contour = ProCubicContour(id(3), false, listOf(
            node(10, 20, 80).copy(outgoing = ProGeometryPoint(-1.0, .3)),
            node(11, 100, 80)
        ))
        val unsafe = path(listOf(contour), ProVectorStyle(stroke = ProVectorStroke(Color.BLUE, 8.0)))
        val valid = path(listOf(rectangle(4, 24, 104)), ProVectorStyle(fillArgb = Color.BLUE))
        val target = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            val canvas = Canvas(target)
            val before = pixels(target)
            assertFalse(ProCubicPathRaster.draw(canvas, unsafe, forward))
            assertArrayEquals(before, pixels(target))
            var checks = 0
            try {
                ProCubicPathRaster.draw(canvas, valid, identity) {
                    if (++checks == 4) throw CancellationException()
                }
                fail("Expected cancellation before any native drawing")
            } catch (_: CancellationException) {
                assertEquals(4, checks)
                assertArrayEquals(before, pixels(target))
            }
        } finally { target.recycle() }
    }

    @Test
    fun cubicUnionKeepsDisjointAlphaAndRemovesInternalOverlapStroke() {
        fun oval(index: Int, centerX: Double): ProCubicContour {
            val cx = centerX / 128.0
            val cy = .5
            val radius = 22.0 / 128.0
            val tangent = .5522847498307936 * radius
            fun point(x: Double, y: Double) = ProGeometryPoint(x, y)
            val edge = index * 10
            return ProCubicContour(id(index), true, listOf(
                ProCubicNode(id(edge), point(cx + radius, cy), point(cx + radius, cy - tangent), point(cx + radius, cy + tangent)),
                ProCubicNode(id(edge + 1), point(cx, cy + radius), point(cx + tangent, cy + radius), point(cx - tangent, cy + radius)),
                ProCubicNode(id(edge + 2), point(cx - radius, cy), point(cx - radius, cy + tangent), point(cx - radius, cy - tangent)),
                ProCubicNode(id(edge + 3), point(cx, cy - radius), point(cx - tangent, cy - radius), point(cx + tangent, cy - radius))
            ))
        }
        val first = oval(3, 34.0)
        fun union(second: ProCubicContour): Bitmap {
            val contours = listOf(first, second)
            val original = path(contours, ProVectorStyle(Color.RED, ProVectorFillRule.EVEN_ODD, ProVectorStroke(Color.GREEN, 4.0)))
            val formed = requireNotNull(original.withBoolean(ProCubicBooleanKind.UNION, first.id, added = null))
            assertEquals(contours, formed.contours)
            assertEquals(original.style, formed.style)
            return render(formed)
        }

        val disjoint = union(oval(4, 94.0))
        val overlap = union(oval(4, 64.0))
        try {
            assertEquals(Color.RED, disjoint.getPixel(34, 64))
            assertEquals(Color.RED, disjoint.getPixel(94, 64))
            assertEquals(0, disjoint.getPixel(64, 64))
            assertEquals(Color.GREEN, disjoint.getPixel(12, 64))
            assertEquals(Color.GREEN, disjoint.getPixel(115, 64))

            // The crossing operand edges are at x=42 and x=56 on the centerline.
            assertEquals(Color.RED, overlap.getPixel(28, 64))
            assertEquals(Color.RED, overlap.getPixel(42, 64))
            assertEquals(Color.RED, overlap.getPixel(49, 64))
            assertEquals(Color.RED, overlap.getPixel(56, 64))
            assertEquals(Color.RED, overlap.getPixel(70, 64))
            assertEquals(Color.GREEN, overlap.getPixel(12, 64))
            assertEquals(Color.GREEN, overlap.getPixel(85, 64))
            assertEquals(0, overlap.getPixel(94, 64))
        } finally {
            disjoint.recycle()
            overlap.recycle()
        }
    }

    @Test
    fun cubicIntersectAndXorHaveIndependentOverlapAndDisjointPixels() {
        val first = rectangle(3, 16, 68)
        val overlapping = rectangle(4, 48, 96)
        val disjoint = rectangle(4, 80, 96)
        val style = ProVectorStyle(Color.RED, ProVectorFillRule.NONZERO, ProVectorStroke(Color.GREEN, 4.0))

        fun check(kind: ProCubicBooleanKind, second: ProCubicContour, verify: (Bitmap) -> Unit) {
            val contours = listOf(first, second)
            val formed = requireNotNull(path(contours, style).withBoolean(kind, first.id, added = null))
            assertEquals(contours, formed.contours)
            assertEquals(style, formed.style)
            assertTrue(ProCubicPathRaster.canBuildOutline(formed))
            val bitmap = render(formed)
            try { verify(bitmap) } finally { bitmap.recycle() }
        }

        // The overlapping squares share [48, 68] on both axes.
        check(ProCubicBooleanKind.INTERSECT, overlapping) {
            assertEquals(Color.RED, it.getPixel(58, 58))
            assertEquals(Color.GREEN, it.getPixel(48, 58))
            assertEquals(0, it.getPixel(24, 24))
            assertEquals(0, it.getPixel(82, 82))
        }
        check(ProCubicBooleanKind.XOR, overlapping) {
            assertEquals(Color.RED, it.getPixel(24, 24))
            assertEquals(Color.RED, it.getPixel(82, 82))
            assertEquals(0, it.getPixel(58, 58))
            assertEquals(Color.GREEN, it.getPixel(48, 58))
        }
        check(ProCubicBooleanKind.INTERSECT, disjoint) {
            assertTrue(pixels(it).all { argb -> argb == 0 })
        }
        check(ProCubicBooleanKind.XOR, disjoint) {
            assertEquals(Color.RED, it.getPixel(24, 24))
            assertEquals(Color.RED, it.getPixel(88, 88))
            assertEquals(0, it.getPixel(74, 74))
        }
    }

    private fun path(contours: List<ProCubicContour>, style: ProVectorStyle) =
        ProCubicPath(id(1), id(2), size, contours, style)

    private fun render(vector: ProCubicPath): Bitmap =
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also {
            assertTrue(ProCubicPathRaster.draw(Canvas(it), vector, identity))
        }

    private fun rectangle(index: Int, start: Int, end: Int): ProCubicContour =
        ProCubicContour(id(index), true, listOf(
            node(index * 10, start, start), node(index * 10 + 1, end, start),
            node(index * 10 + 2, end, end), node(index * 10 + 3, start, end)
        ))

    private fun node(index: Int, x: Int, y: Int) = ProCubicNode(id(index), point(x, y))
    private fun point(x: Int, y: Int) = ProGeometryPoint(x / 128.0, y / 128.0)
    private fun id(value: Int) = "78000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
}
