package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ProSubjectOutlineTest {
    private val side = 80
    private val size = ProPixelSize(side, side)

    @Test
    fun splitsTheExactCurvedSegmentIncludingAClosedWrapAndKeepsOwnersAndPathStyle() {
        val nodes = listOf(
            ProCubicNode(id(11), ProGeometryPoint(.2, .2), incoming = ProGeometryPoint(.1, .35),
                outgoing = ProGeometryPoint(.37, .10)),
            ProCubicNode(id(12), ProGeometryPoint(.8, .2), incoming = ProGeometryPoint(.64, .05)),
            ProCubicNode(id(13), ProGeometryPoint(.8, .8), outgoing = ProGeometryPoint(.2, .74))
        )
        val vector = ProCubicPath(id(3), id(2), size, listOf(ProCubicContour(id(4), true, nodes)),
            ProVectorStyle(fillArgb = -1, stroke = ProVectorStroke(-1, 2.0)))
        for (index in listOf(0, 2)) {
            val target = ProCubicNodeTarget(vector.layerId, vector.id, id(4), nodes[index].id)
            val updated = requireNotNull(vector.splitAfter(target, id(14)))
            val changed = updated.contours.single()
            val original = vector.contours.single().segments[index]
            assertEquals(vector.id, updated.id)
            assertEquals(vector.layerId, updated.layerId)
            assertEquals(vector.style, updated.style)
            assertEquals(nodes.map { it.id }, changed.nodes.filterNot { it.id == id(14) }.map { it.id })
            assertEquals(id(14), changed.nodes[index + 1].id)
            for (i in 0..64) {
                val t = i / 64.0
                val expected = original.pointAt(t)
                val actual = if (t <= .5) changed.segments[index].pointAt(2 * t)
                    else changed.segments[index + 1].pointAt(2 * t - 1)
                assertEquals(expected.x, actual.x, 1e-12)
                assertEquals(expected.y, actual.y, 1e-12)
            }
        }
        val open = requireNotNull(vector.setClosed(id(4), false))
        assertNull(open.splitAfter(ProCubicNodeTarget(vector.layerId, vector.id, id(4), nodes.last().id), id(14)))
        assertNull(vector.splitAfter(ProCubicNodeTarget(id(99), vector.id, id(4), nodes.first().id), id(14)))
        assertNull(vector.splitAfter(ProCubicNodeTarget(vector.layerId, vector.id, id(4), nodes.first().id), nodes[1].id))
    }

    @Test
    fun tracedGuideProducesLinkedAreaKeepsOriginalAndSupportsSameGuideNoOp() {
        val initial = project(guide())
        val applied = (ProSubjectOutline.prepare(initial, id(1), id(2), hideGuide = true) as ProSubjectOutlineResult.Ready)
        assertTrue(applied.changed)
        val photo = applied.document.layers.first()
        val mask = requireNotNull(photo.compoundMask)
        assertEquals(initial.layers.first(), photo.copy(compoundMask = null))
        assertEquals(initial.layers.last().cubicPath, applied.document.layers.last().cubicPath)
        assertTrue(initial.layers.last().visible)
        assertFalse(applied.document.layers.last().visible)
        assertEquals(id(1), mask.attachment.layerId)
        assertEquals(photo.nativePlacementId, mask.attachment.placementId)
        assertEquals(0, sample(mask, photo, 4, 4))
        assertEquals(255, sample(mask, photo, 40, 40))
        assertEquals(255, sample(mask, photo, 25, 25))
        assertEquals(0, sample(mask, photo, 68, 40))

        val noChange = ProSubjectOutline.prepare(applied.document, id(1), id(2), hideGuide = true) as ProSubjectOutlineResult.Ready
        assertFalse(noChange.changed)
        assertSame(applied.document, noChange.document)

        val movedPhoto = photo.copy(x = photo.x + .2f)
        assertEquals(0, sample(mask, movedPhoto, 25, 40))
        assertEquals(255, sample(mask, movedPhoto, 50, 40))
        assertEquals(0, sample(mask, movedPhoto, 76, 40))
    }

    @Test
    fun rejectsCrossingsOutOfCanvasCroppedOrConflictingPhotoAndIncompatibleGuideHiding() {
        val bow = listOf(ProGeometryPoint(.2, .2), ProGeometryPoint(.8, .8),
            ProGeometryPoint(.2, .8), ProGeometryPoint(.8, .2))
        declined(project(guide(bow)), "crossing", hide = true)
        declined(project(guide().copy(x = .06f)), "inside the artboard", hide = false)
        val initial = project(guide())
        val cropped = initial.copy(layers = listOf(initial.layers.first().copy(edits = EditDocument(crop = CropRatio.SQUARE)),
            initial.layers.last()))
        declined(cropped, "original crop", hide = true)
        val occupied = initial.layers.first().copy(mask = ProSelection(ProSelectionKind.RECTANGLE, width = .5f, height = .5f))
        declined(initial.copy(layers = listOf(occupied, initial.layers.last())), "selection mask", hide = true)
        val locked = initial.copy(layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2), locked = true))))
        declined(locked, "Unlock", hide = true)
        val retained = ProSubjectOutline.prepare(locked, id(1), id(2), hideGuide = false) as ProSubjectOutlineResult.Ready
        assertTrue(retained.document.layers.last().visible)
        assertTrue(runCatching {
            var checks = 0
            ProSubjectOutline.prepare(initial, id(1), id(2), true) {
                if (++checks == 3) throw CancellationException("stop")
            }
        }.exceptionOrNull() is CancellationException)
        assertTrue(initial.layers.last().visible)
        assertNull(initial.layers.first().compoundMask)
    }

    private fun sample(mask: ProCompoundMask, layer: ProLayer, x: Int, y: Int): Int {
        val projection = requireNotNull(mask.projectionFor(layer, side, side))
        val sample = ByteArray(1)
        mask.selection.sampler(projection).fill(ProSelectionTile(1, 1, x, y), sample)
        return sample.single().toInt() and 255
    }

    private fun declined(document: ProDocument, reason: String, hide: Boolean) {
        val failure = ProSubjectOutline.prepare(document, id(1), id(2), hide) as ProSubjectOutlineResult.Declined
        assertTrue(failure.message.contains(reason))
    }

    private fun project(layer: ProLayer): ProDocument {
        val photo = ProLayer("content://fixture/original", name = "Subject", layerId = id(1),
            aspect = size.aspect, sourceSize = size, sourcePlacement = ProSourcePlacement(id(5), .5f, .5f, 1f))
        return ProDocument(listOf(photo, layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun guide(points: List<ProGeometryPoint> = listOf(
        ProGeometryPoint(.2, .2), ProGeometryPoint(.8, .2), ProGeometryPoint(.8, .8), ProGeometryPoint(.2, .8)
    )) = ProLayer("", name = "Trace guide", kind = ProLayerKind.SHAPE, layerId = id(2),
        cubicPath = ProCubicPath(id(3), id(2), size, listOf(ProCubicContour(id(4), true,
            points.mapIndexed { index, point -> ProCubicNode(id(11 + index), point) })), ProVectorStyle(fillArgb = -1)))

    private fun id(n: Int) = "70000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
