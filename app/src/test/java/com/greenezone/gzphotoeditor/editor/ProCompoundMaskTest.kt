package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.REPLACE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProCompoundMaskTest {
    private val selection = ProCompoundSelection(listOf(ProSelectionOperation(REPLACE,
        ProSelectionShape.Rectangle(.45, .42, .60, .57))))
    private val photo = ProLayer(
        uri = "content://fixture/image",
        x = .5f,
        y = .5f,
        scale = .5f,
        aspect = 2f,
        rotationDegrees = 90f,
        sourceSize = ProPixelSize(400, 200),
        sourcePlacement = ProSourcePlacement("original-import", .5f, .5f, 1f),
        layerId = PHOTO_ID
    )

    @Test fun uncroppedAsymmetricPhotoMovesWithItsExactLocalPoseAcrossOutputs() {
        val linked = requireNotNull(ProCompoundMask.attach(selection, photo, 320, 160))
        assertEquals(selection, linked.selection)
        assertEquals(ProCompoundMaskAttachment.VERSION, linked.attachment.version)
        assertEquals(PHOTO_ID, linked.attachment.layerId)
        assertEquals("original-import", linked.attachment.placementId)
        assertEquals(ProPixelSize(400, 200), linked.attachment.orientedSourceSize)

        // Original rotated image has x = 200 - 80v and y = 160u. Thus u=b and v=2.5-4a.
        assertMap(doubleArrayOf(0.0, 2.5, 0.0, -4.0, 1.0, 0.0),
            linked.attachment.authoredToLocal.projection())

        val moved = photo.copy(x = .625f, y = .375f, scale = 1.25f, rotationDegrees = -90f,
            edits = EditDocument(grade = Grade(exposure = 1f)))
        // New artboard fits a 500×250 image about (250,112.5). After -90°, x=125+250v, y=362.5-500u.
        val final = requireNotNull(linked.projectionFor(moved, 400, 300))
        assertMap(doubleArrayOf(750.0, 362.5, -1000.0, 0.0, 0.0, -500.0), final)
        assertMap(doubleArrayOf(375.0, 181.25, -500.0, 0.0, 0.0, -250.0),
            requireNotNull(linked.projectionFor(moved, 200, 150)))
        assertEquals(250.0, final.projectX(.5, .5), 1e-10)
        assertEquals(112.5, final.projectY(.5, .5), 1e-10)
    }

    @Test fun unchangedPoseAtArbitraryRotationKeepsTheAuthoredArtboardAndNormalizedScale() {
        val tilted = photo.copy(x = .375f, y = .625f, scale = .75f, rotationDegrees = 37f)
        val first = requireNotNull(ProCompoundMask.attach(selection, tilted, 640, 320))
        val finer = requireNotNull(ProCompoundMask.attach(selection, tilted, 1280, 640))
        // Authored input has already removed display pan and zoom. A proportional preview size
        // therefore produces the same local basis even while the layer is rotated.
        assertMap(coefficients(first.attachment.authoredToLocal.projection()), finer.attachment.authoredToLocal.projection())
        val preview = requireNotNull(first.projectionFor(tilted, 320, 160))
        assertMap(doubleArrayOf(0.0, 0.0, 320.0, 0.0, 0.0, 160.0), preview)

        val tile = ProSelectionTile(31, 21, 137, 66)
        val expected = ByteArray(tile.size).also { selection.sampler(ProSelectionProjection.canvas(320, 160)).fill(tile, it) }
        val actual = ByteArray(tile.size).also { selection.sampler(preview).fill(tile, it) }
        assertArrayEquals(expected, actual)
    }

    @Test fun shapeUsesRenderedDimensionsPerAxisAndTheLayerPoseInsteadOfOverlayPose() {
        val overlay = ShapeOverlay(ShapeKind.RECTANGLE, x = .1f, y = .9f,
            width = .75f, height = .25f, rotation = 67f, filled = true)
        val shape = ProLayer("", x = .75f, y = .25f, scale = .5f, kind = ProLayerKind.SHAPE,
            layerId = SHAPE_ID, edits = EditDocument(creative = CreativeDocument(shapes = listOf(overlay))))
        val mask = requireNotNull(ProCompoundMask.attach(selection, shape, 240, 160))
        assertNull(mask.attachment.placementId)
        assertNull(mask.attachment.orientedSourceSize)
        assertMap(doubleArrayOf(-1.5, -1.5, 8.0 / 3.0, 0.0, 0.0, 8.0), mask.attachment.authoredToLocal.projection())

        // Scale 2 widens this 75%-wide shape to the renderer's 100% clamp. Its height is 50%.
        // The later 180×300 artboard then gives L(u,v) = (165-150v, 60+180u) after +90°.
        val edited = shape.copy(x = .5f, y = .5f, scale = 2f, rotationDegrees = 90f,
            edits = shape.edits.copy(creative = CreativeDocument(shapes = listOf(overlay.copy(rotation = -93f)))))
        assertMap(doubleArrayOf(390.0, -210.0, 0.0, 480.0, -1200.0, 0.0),
            requireNotNull(mask.projectionFor(edited, 180, 300)))
    }

    @Test fun attachedProjectedPixelsMatchIndependentGoldenAcrossTileSeams() {
        val mask = requireNotNull(ProCompoundMask.attach(selection, photo, 320, 160))
        val moved = photo.copy(x = .625f, y = .375f, scale = 1.25f, rotationDegrees = -90f)
        val sampler = mask.selection.sampler(requireNotNull(mask.projectionFor(moved, 400, 300)))
        val area = ProSelectionTile(27, 17, 144, 73)
        // Hand-derived selection rectangle after attachment and pose change: x [150,300), y [77.5,152.5).
        val golden = ByteArray(area.size) { index ->
            val x = area.columnOffset + index % area.width
            val y = area.rowOffset + index / area.width
            when {
                x < 150 || y < 77 -> 0.toByte()
                y == 77 -> 128.toByte()
                else -> (-1).toByte()
            }
        }
        val whole = ByteArray(area.size)
        sampler.fill(area, whole)
        assertArrayEquals(golden, whole)

        val stitched = ByteArray(area.size)
        for ((top, rows) in listOf(0 to 5, 5 to 12)) {
            for ((left, columns) in listOf(0 to 6, 6 to 7, 13 to 14)) {
                val tile = ProSelectionTile(columns, rows, area.columnOffset + left, area.rowOffset + top)
                val region = ByteArray(tile.size)
                sampler.fill(tile, region)
                for (row in 0 until rows) {
                    region.copyInto(stitched, (top + row) * area.width + left, row * columns, (row + 1) * columns)
                }
            }
        }
        assertArrayEquals(golden, stitched)
    }

    @Test fun rejectsUnknownSourcesUnsupportedGeometryAndInvalidFrameWithoutReassigningMask() {
        val linked = requireNotNull(ProCompoundMask.attach(selection, photo, 320, 160))
        val unsupported = listOf(
            photo.copy(edits = EditDocument(crop = CropRatio.SQUARE)),
            photo.copy(edits = EditDocument(quarterTurns = 1)),
            photo.copy(edits = EditDocument(mirrored = true)),
            photo.copy(edits = EditDocument(flipVertical = true)),
            photo.copy(edits = EditDocument(straightenDegrees = .5f)),
            photo.copy(aspect = 1f),
            photo.copy(rotationDegrees = Float.NaN),
            photo.copy(scale = 0f),
            photo.copy(x = Float.POSITIVE_INFINITY),
            photo.copy(sourcePlacement = null),
            photo.copy(sourceSize = null),
            photo.copy(layerId = null),
            photo.copy(layerId = NIL_ID),
            photo.copy(kind = ProLayerKind.ADJUSTMENT, uri = ""),
            ProLayer("", kind = ProLayerKind.SHAPE, layerId = SHAPE_ID)
        )
        for (layer in unsupported) {
            assertNull(ProCompoundMask.attach(selection, layer, 320, 160))
            assertNull(linked.projectionFor(layer, 320, 160))
        }
        assertNull(ProCompoundMask.attach(selection, photo, 0, 160))
        assertNull(linked.projectionFor(photo, 320, 0))
        assertNull(linked.projectionFor(photo.copy(layerId = SHAPE_ID), 320, 160))
        assertNull(linked.projectionFor(photo.copy(sourceSize = ProPixelSize(800, 400)), 320, 160))
        val replaced = photo.copy(sourcePlacement = requireNotNull(photo.sourcePlacement).copy(id = "other-import"))
        assertNull(linked.projectionFor(replaced, 320, 160))
    }

    @Test fun versionedAttachmentAndAllExactCoefficientsHaveStableEquality() {
        val captured = requireNotNull(ProCompoundMask.attach(selection, photo, 320, 160))
        val basis = captured.attachment.authoredToLocal
        val reread = ProCompoundMask(ProCompoundSelection(selection.operations), ProCompoundMaskAttachment(
            PHOTO_ID, ProLayerKind.IMAGE, "original-import", ProPixelSize(400, 200),
            ProCompoundMaskAffine(-0.0, basis.originY, -0.0, basis.xAxisY, basis.yAxisX, -0.0),
            version = 1
        ))
        assertEquals(captured, reread)
        assertEquals(captured.hashCode(), reread.hashCode())
        assertEquals(0L, reread.attachment.authoredToLocal.originX.toBits())
        assertNotEquals(captured, reread.copy(attachment = reread.attachment.copy(placementId = "elsewhere")))
        assertThrows(IllegalArgumentException::class.java) { reread.attachment.copy(version = 2) }
        assertThrows(IllegalArgumentException::class.java) { reread.attachment.copy(layerId = "name-only") }
        assertThrows(IllegalArgumentException::class.java) { reread.attachment.copy(layerKind = ProLayerKind.SHAPE) }
        assertThrows(IllegalArgumentException::class.java) { reread.attachment.copy(placementId = null) }
        assertThrows(IllegalArgumentException::class.java) { reread.attachment.copy(orientedSourceSize = null) }
        assertThrows(IllegalArgumentException::class.java) { ProCompoundMaskAffine(0.0, 0.0, 2.0, 1.0, 4.0, 2.0) }
        assertThrows(IllegalArgumentException::class.java) {
            ProCompoundMaskAffine(Double.NaN, 0.0, 2.0, 0.0, 0.0, 2.0)
        }
    }

    private fun assertMap(expected: DoubleArray, actual: ProSelectionProjection) {
        assertArrayEquals(expected, coefficients(actual), 1e-9)
    }

    private fun coefficients(p: ProSelectionProjection) =
        doubleArrayOf(p.originX, p.originY, p.xAxisX, p.xAxisY, p.yAxisX, p.yAxisY)

    private companion object {
        const val PHOTO_ID = "10000000-0000-0000-0000-000000000001"
        const val SHAPE_ID = "10000000-0000-0000-0000-000000000002"
        const val NIL_ID = "00000000-0000-0000-0000-000000000000"
    }
}
