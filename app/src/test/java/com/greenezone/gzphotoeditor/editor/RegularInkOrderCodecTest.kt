package com.greenezone.gzphotoeditor.editor

import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularInkOrderCodecTest {
    private val frameId = UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd")
    private val shapeId = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc")
    private val inkAId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
    private val inkBId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")

    @Test fun orderedInkKeepsExactPlainAndV27CanonicalBytes() {
        val plain = legacyFixture()
        val plainWire = EditDocumentCodec.encode(plain)
        val sha = MessageDigest.getInstance("SHA-256").digest(plainWire.toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        // Retained #428 v9 fixture hash, also asserted by RegularFrameCodecTest.
        assertEquals("408cfae4cd1f469b39f9f40c8195a8aab0ef6b87a420cfbc6bb98cbc6ad32e80", sha)
        assertEquals(plain, EditDocumentCodec.decode(plainWire))
        assertNull(plain.creative.frameShapeOrder)
        assertNull(plain.creative.shapes.single().id)

        val legacyOrder = listOf(
            FrameShapeLayer(FrameShapeKind.SHAPE, shapeId),
            FrameShapeLayer(FrameShapeKind.FRAME, frameId)
        )
        val identified = plain.creative.copy(
            shapes = plain.creative.shapes.map { it.copy(id = shapeId) },
            frame = requireNotNull(plain.creative.frame).copy(id = frameId),
            frameShapeOrder = legacyOrder
        )
        // Source-derived canonical v27 control: the frozen #438 field grammar is
        // applied to the independently hash-pinned v9 bytes, not a captured file.
        val v27Wire = fields(plainWire, mapOf(
            "version" to "27",
            "creative.frameShapeOrder.layout" to "9",
            "creative.frameShapeOrder" to "S:$shapeId,F:$frameId"
        ))
        assertEquals(v27Wire, EditDocumentCodec.encode(plain.copy(creative = identified)))
        assertEquals(plain.copy(creative = identified), EditDocumentCodec.decode(v27Wire))
        assertNull(EditDocumentCodec.decode(fields(v27Wire, mapOf("version" to "28"))))

        for (clear in listOf(false, true)) {
            val ink = stroke().copy(erase = clear)
            val inkFields = mapOf(
                "creative.ink.count" to "1",
                "creative.ink.0.color" to "-16776961",
                "creative.ink.0.erase" to clear.toString(),
                "creative.ink.0.opacity" to "1.0",
                "creative.ink.0.points" to "0.1,0.5;0.9,0.5",
                "creative.ink.0.width" to "0.04"
            )
            for ((before, wire) in listOf(plain.creative to plainWire, identified to v27Wire)) {
                val document = plain.copy(creative = before.copy(strokes = listOf(ink)))
                val expected = fields(wire, inkFields)
                assertEquals(expected, EditDocumentCodec.encode(document))
                val reopened = requireNotNull(EditDocumentCodec.decode(expected))
                assertEquals(document, reopened)
                assertEquals(expected, EditDocumentCodec.encode(reopened))
                assertNull(reopened.creative.strokes.single().id)
                if (clear) assertNull(reopened.creative.placeShapeAboveInk(0, 0))
            }
        }
    }

    @Test fun typedInkOrderRoundTripsAndRemovingInkRestoresV27Bytes() {
        val legacy = legacyFixture()
        val before = legacy.creative.copy(strokes = listOf(stroke(), stroke(y = .7f)))
        val promoted = requireNotNull(before.placeShapeAboveInk(0, 0)).value
        val a = requireNotNull(promoted.strokes[0].id)
        val b = requireNotNull(promoted.strokes[1].id)
        val shape = requireNotNull(promoted.shapes.single().id)
        val frame = requireNotNull(promoted.frame?.id)
        val expectedOrder = listOf(
            FrameShapeLayer(FrameShapeKind.INK, a),
            FrameShapeLayer(FrameShapeKind.SHAPE, shape),
            FrameShapeLayer(FrameShapeKind.INK, b),
            FrameShapeLayer(FrameShapeKind.FRAME, frame)
        )
        assertEquals(expectedOrder, promoted.frameShapeOrder)
        assertEquals(4, expectedOrder.map { it.id }.distinct().size)
        assertEquals(before.strokes.map { it.points }, promoted.strokes.map { it.points })

        val ordered = legacy.copy(creative = promoted)
        for (document in listOf(ordered, ordered.copy(horizontalUpright = .2f, edgeLightening = .3f))) {
            val wire = EditDocumentCodec.encode(document)
            assertTrue(wire.lines().contains("version=28"))
            assertTrue(wire.lines().contains("creative.frameShapeOrder=I:$a,S:$shape,I:$b,F:$frame"))
            assertTrue(wire.lines().contains("creative.frameShapeOrder.layout=" +
                if (document.edgeLightening == 0f) "9" else "26"))
            val reopened = requireNotNull(EditDocumentCodec.decode(wire))
            assertEquals(document, reopened)
            assertEquals(wire, EditDocumentCodec.encode(reopened))
        }

        val withoutInk = promoted.withStrokes(emptyList())
        assertEquals(listOf(expectedOrder[1], expectedOrder[3]), withoutInk.frameShapeOrder)
        assertEquals(shape, withoutInk.shapes.single().id)
        assertEquals(frame, withoutInk.frame?.id)
        val oldWire = fields(EditDocumentCodec.encode(legacy), mapOf(
            "version" to "27",
            "creative.frameShapeOrder.layout" to "9",
            "creative.frameShapeOrder" to "S:$shape,F:$frame"
        ))
        assertEquals(oldWire, EditDocumentCodec.encode(legacy.copy(creative = withoutInk)))
        assertEquals(legacy.copy(creative = withoutInk), EditDocumentCodec.decode(oldWire))
        val empty = withoutInk.withShapes(emptyList()).withFrame(null)
        assertNull(empty.frameShapeOrder)
        assertEquals(EditDocumentCodec.encode(legacy.copy(creative = CreativeDocument())),
            EditDocumentCodec.encode(legacy.copy(creative = empty)))
    }

    @Test fun orderedInkRejectsIncompleteNoncanonicalAndLegacyStampedRecords() {
        val document = orderedFixture()
        val wire = EditDocumentCodec.encode(document)
        assertEquals(document, EditDocumentCodec.decode(wire))
        val order = "I:$inkAId,S:$shapeId,I:$inkBId,F:$frameId"
        val malformed = listOf(
            "missing order" to fields(wire, emptyMap(), setOf("creative.frameShapeOrder")),
            "empty order" to fields(wire, mapOf("creative.frameShapeOrder" to "")),
            "missing ink reference" to fields(wire, mapOf("creative.frameShapeOrder" to "S:$shapeId,I:$inkBId,F:$frameId")),
            "missing shape reference" to fields(wire, mapOf("creative.frameShapeOrder" to "I:$inkAId,I:$inkBId,F:$frameId")),
            "missing frame reference" to fields(wire, mapOf("creative.frameShapeOrder" to "I:$inkAId,S:$shapeId,I:$inkBId")),
            "duplicate ink identity" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace(inkBId.toString(), inkAId.toString()))),
            "cross-kind duplicate" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace(shapeId.toString(), inkAId.toString()))),
            "foreign kind" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace("I:$inkAId", "T:$inkAId"))),
            "wrong typed coverage" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace("S:$shapeId", "I:$shapeId"))),
            "noncanonical UUID" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace(inkAId.toString(), inkAId.toString().uppercase()))),
            "malformed UUID" to fields(wire, mapOf("creative.frameShapeOrder" to order.replace(inkAId.toString(), "bad"))),
            "legacy stamp" to fields(wire, mapOf("version" to "1")),
            "v27 stamp" to fields(wire, mapOf("version" to "27")),
            "nested v27 layout" to fields(wire, mapOf("creative.frameShapeOrder.layout" to "27")),
            "recursive v28 layout" to fields(wire, mapOf("creative.frameShapeOrder.layout" to "28")),
            "missing layout" to fields(wire, emptyMap(), setOf("creative.frameShapeOrder.layout")),
            "CLEAR stroke" to fields(wire, mapOf("creative.ink.0.erase" to "true")),
            "noncanonical flag" to fields(wire, mapOf("creative.ink.0.erase" to "FALSE")),
            "missing points" to fields(wire, emptyMap(), setOf("creative.ink.0.points")),
            "empty points" to fields(wire, mapOf("creative.ink.0.points" to "")),
            "skipped bad point" to fields(wire, mapOf("creative.ink.0.points" to "0.1,0.5;bad,0.5;0.9,0.5")),
            "clamped opacity" to fields(wire, mapOf("creative.ink.0.opacity" to "2.0")),
            "clamped thickness" to fields(wire, mapOf("creative.ink.0.width" to "0.0")),
            "noncanonical coordinate" to fields(wire, mapOf("creative.ink.0.points" to "0.10,0.5;0.9,0.5")),
            "noncanonical count" to fields(wire, mapOf("creative.ink.count" to "02")),
            "too many strokes" to fields(wire, mapOf("creative.ink.count" to "161")),
            "too many shapes" to fields(wire, mapOf("creative.shape.count" to "65")),
            "too many raw points" to fields(wire, mapOf("creative.ink.0.points" to List(501) { "0.1,0.5" }.joinToString(";"))),
            "duplicate order" to (wire + "\ncreative.frameShapeOrder=$order"),
            "duplicate points" to (wire + "\ncreative.ink.0.points=0.1,0.5;0.9,0.5"),
            "unexpected per-stroke field" to fields(wire, mapOf("creative.ink.0.id" to inkAId.toString())),
            "trailing newline" to (wire + "\n")
        )
        for ((label, candidate) in malformed) assertNull(label, EditDocumentCodec.decode(candidate))
        assertEquals(document, EditDocumentCodec.decode(wire))
    }

    @Test fun orderedInkRetainsEverySupportedEntryAndRefusesAnIncompleteEncoding() {
        val points = List(500) { index -> BrushPoint((index % 5) / 4f, ((index + 2) % 5) / 4f) }
        val ink = List(CreativeRaster.MAX_INK) { index ->
            stroke(id = UUID(0, 1_000L + index)).copy(points = points)
        }
        val shapes = List(CreativeRaster.MAX_SHAPES) { index ->
            legacyFixture().creative.shapes.single().copy(id = UUID(0, 2_000L + index))
        }
        val frame = requireNotNull(legacyFixture().creative.frame).copy(id = frameId)
        val order = shapes.map { FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(it.id)) } +
            ink.map { FrameShapeLayer(FrameShapeKind.INK, requireNotNull(it.id)) } +
            FrameShapeLayer(FrameShapeKind.FRAME, frameId)
        val document = EditDocument(creative = CreativeDocument(
            strokes = ink, shapes = shapes, frame = frame, frameShapeOrder = order
        ))
        val wire = EditDocumentCodec.encodeBounded(document)
        val reopened = requireNotNull(EditDocumentCodec.decode(wire))
        assertEquals(document, reopened)
        assertEquals(225, reopened.creative.frameShapeOrder?.size)
        assertEquals(500, reopened.creative.strokes.last().points.size)
        assertEquals(wire, EditDocumentCodec.encodeBounded(document, wire.length))
        assertThrows(EditDocumentCodec.RecipeTooLarge::class.java) {
            EditDocumentCodec.encodeBounded(document, wire.length - 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            val extraId = UUID(0, 3_000L)
            document.creative.copy(strokes = ink + stroke(id = extraId),
                frameShapeOrder = order.dropLast(1) +
                    FrameShapeLayer(FrameShapeKind.INK, extraId) + order.last())
        }
        assertThrows(IllegalArgumentException::class.java) {
            orderedFixture().creative.copy(strokes = listOf(
                stroke(id = inkAId).copy(points = List(501) { BrushPoint(.1f, .5f) }),
                stroke(y = .7f, id = inkBId)
            ))
        }
        assertEquals(document, EditDocumentCodec.decode(wire))
    }

    @Test fun selectedMovesDeleteAndAppendKeepIndependentOrderAndOneUndo() {
        val original = orderedFixture().creative
        val otherShapeId = UUID.fromString("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee")
        val otherShape = original.shapes.single().copy(id = otherShapeId)
        val a = FrameShapeLayer(FrameShapeKind.INK, inkAId)
        val b = FrameShapeLayer(FrameShapeKind.INK, inkBId)
        val shape = FrameShapeLayer(FrameShapeKind.SHAPE, shapeId)
        val other = FrameShapeLayer(FrameShapeKind.SHAPE, otherShapeId)
        val frame = FrameShapeLayer(FrameShapeKind.FRAME, frameId)
        val before = original.copy(shapes = original.shapes + otherShape,
            frameShapeOrder = listOf(a, shape, b, other, frame))

        // An implicit permutation is not a request to move unrelated typed entries.
        assertEquals(before, before.withStrokes(before.strokes.reversed()))
        assertEquals(before, before.withShapes(before.shapes.reversed()))
        assertEquals(before, before.withStrokes(before.strokes))
        val inkForward = before.withStrokes(before.strokes.reversed(), movedIndex = 0)
        assertEquals(listOf(shape, b, a, other, frame), inkForward.frameShapeOrder)
        val inkBackward = before.withStrokes(before.strokes.reversed(), movedIndex = 1)
        assertEquals(listOf(b, a, shape, other, frame), inkBackward.frameShapeOrder)
        val shapeForward = before.withShapes(before.shapes.reversed(), movedIndex = 0)
        assertEquals(listOf(a, b, other, shape, frame), shapeForward.frameShapeOrder)
        val shapeBackward = before.withShapes(before.shapes.reversed(), movedIndex = 1)
        assertEquals(listOf(a, other, shape, b, frame), shapeBackward.frameShapeOrder)
        assertEquals(before.frameShapeOrder?.filterNot { it.id == inkAId },
            inkForward.frameShapeOrder?.filterNot { it.id == inkAId })
        assertEquals(before.frameShapeOrder?.filterNot { it.id == shapeId },
            shapeForward.frameShapeOrder?.filterNot { it.id == shapeId })

        val movedGeometry = before.withStrokes(listOf(
            before.strokes[0].copy(points = listOf(BrushPoint(.2f, .4f), BrushPoint(.8f, .4f))),
            before.strokes[1]
        ))
        assertEquals(before.frameShapeOrder, movedGeometry.frameShapeOrder)
        assertEquals(before.strokes.map { it.id }, movedGeometry.strokes.map { it.id })
        val deletedInk = before.withStrokes(listOf(before.strokes[0]))
        assertEquals(listOf(a, shape, other, frame), deletedInk.frameShapeOrder)
        val deletedShape = before.withShapes(listOf(before.shapes[0]))
        assertEquals(listOf(a, shape, b, frame), deletedShape.frameShapeOrder)
        val appended = before.appendInk(stroke(y = .8f))
        val appendedId = requireNotNull(appended.strokes.last().id)
        assertFalse(requireNotNull(before.frameShapeOrder).any { it.id == appendedId })
        assertEquals(listOf(a, shape, b, other, FrameShapeLayer(FrameShapeKind.INK, appendedId), frame),
            appended.frameShapeOrder)
        assertEquals(before.strokes, appended.strokes.dropLast(1))

        for (creative in listOf(inkForward, inkBackward, shapeForward, shapeBackward,
            movedGeometry, deletedInk, deletedShape, appended)) {
            val document = EditDocument(creative = creative)
            assertEquals(document, EditDocumentCodec.decode(EditDocumentCodec.encode(document)))
        }
        val current = EditDocument(creative = before)
        val changed = current.copy(creative = inkForward)
        val history = EditHistory()
        assertEquals(history, history.checkpoint(current,
            current.copy(creative = before.withStrokes(before.strokes.reversed()))))
        val committed = history.checkpoint(current, changed)
        assertEquals(listOf(current), committed.undo)
        val undone = requireNotNull(committed.undo(changed))
        assertEquals(current, undone.first)
        assertTrue(undone.second.undo.isEmpty())
        assertEquals(changed, requireNotNull(undone.second.redo(undone.first)).first)
    }

    private fun legacyFixture() = EditDocument(
        crop = CropRatio.FREE,
        cropFrame = CropFrame(.1f, .25f, .6f, .75f),
        creative = CreativeDocument(
            shapes = listOf(ShapeOverlay(x = .15f, width = .28f, height = .5f,
                color = 0xff00ff00.toInt(), filled = true)),
            frame = RegularFrame(color = 0xffff0000.toInt(), width = .1f, inset = .05f)
        )
    )

    private fun stroke(y: Float = .5f, id: UUID? = null) = InkStroke(
        points = listOf(BrushPoint(.1f, y), BrushPoint(.9f, y)),
        color = 0xff0000ff.toInt(), thickness = .04f, id = id
    )

    private fun orderedFixture(): EditDocument {
        val base = legacyFixture()
        return base.copy(creative = base.creative.copy(
            shapes = base.creative.shapes.map { it.copy(id = shapeId) },
            frame = requireNotNull(base.creative.frame).copy(id = frameId),
            strokes = listOf(stroke(id = inkAId), stroke(y = .7f, id = inkBId)),
            frameShapeOrder = listOf(
                FrameShapeLayer(FrameShapeKind.INK, inkAId),
                FrameShapeLayer(FrameShapeKind.SHAPE, shapeId),
                FrameShapeLayer(FrameShapeKind.INK, inkBId),
                FrameShapeLayer(FrameShapeKind.FRAME, frameId)
            )
        ))
    }

    private fun fields(wire: String, replacements: Map<String, String>, removed: Set<String> = emptySet()): String {
        val fields = wire.lines().associate { it.substringBefore('=') to it.substringAfter('=') }.toSortedMap()
        removed.forEach { fields.remove(it) }
        fields.putAll(replacements)
        return fields.entries.joinToString("\n") { (key, value) -> "$key=$value" }
    }
}
