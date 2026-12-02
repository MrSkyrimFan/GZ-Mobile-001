package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProCubicPathCodecTest {
    @Test
    fun independentWireFixtureRoundTripsOrderedNodesEveryBitAndStyle() {
        val literal = golden()
        val path = ProCubicPathCodec.decode(literal, id(2))
        val rawBudget = ProCubicPathCodec.validateBudget(literal, id(2))
        assertEquals(ProCubicPathWireBudget(id(1), 2, 4), rawBudget)
        assertEquals(id(1), path.id)
        assertEquals(id(2), path.layerId)
        assertEquals(ProPixelSize(512, 384), path.referenceSize)
        assertEquals(listOf(id(3), id(4)), path.contours.map { it.id })
        assertEquals(listOf(true, false), path.contours.map { it.closed })
        assertEquals(listOf(id(10), id(11)), path.contours[0].nodes.map { it.id })
        assertEquals(listOf(id(12), id(13)), path.contours[1].nodes.map { it.id })
        val first = path.contours[0].nodes[0]
        assertEquals((-0.0).toBits(), first.anchor.x.toBits())
        assertEquals(Double.MIN_VALUE.toBits(), first.anchor.y.toBits())
        assertNull(first.incoming)
        assertEquals(ProGeometryPoint(.25, .75), first.outgoing)
        assertEquals(ProGeometryPoint(.5, .25), path.contours[0].nodes[1].incoming)
        assertEquals(0x8077aa55.toInt(), path.style.fillArgb)
        assertEquals(ProVectorFillRule.EVEN_ODD, path.style.fillRule)
        val stroke = checkNotNull(path.style.stroke)
        assertEquals(0xa020d040.toInt(), stroke.argb)
        assertEquals(0x4012000000000001L, stroke.widthPx.toBits())
        assertEquals(ProVectorCap.SQUARE, stroke.cap)
        assertEquals(ProVectorJoin.BEVEL, stroke.join)
        assertEquals(2.0, stroke.miterLimit, 0.0)
        val dash = checkNotNull(stroke.dash)
        assertEquals(listOf(8.0, 6.0), dash.intervalsPx)
        assertEquals((-0.0).toBits(), dash.phasePx.toBits())
        assertEquals(literal.toString(), ProCubicPathCodec.encode(path).toString())

        val target = ProCubicNodeTarget(path.layerId, path.id, path.contours[0].id, first.id)
        val revised = checkNotNull(path.moveHandle(target, ProCubicHandle.OUTGOING, ProGeometryPoint(.125, 1.125)))
        val reopened = ProCubicPathCodec.decode(JSONObject(ProCubicPathCodec.encode(revised).toString()), id(2))
        assertEquals(revised, reopened)
        assertEquals(path.contours[1], reopened.contours[1])
        assertEquals(path.style, reopened.style)
        assertNotEquals(path.contours[0].nodes[0].outgoing, reopened.contours[0].nodes[0].outgoing)
    }

    @Test
    fun transparentStyleAndMissingOptionalFieldsHaveOneCanonicalEncoding() {
        val raw = golden()
        raw.put("style", JSONObject().put("fillRule", "NONZERO").put("fill", 0))
        val photoSource = JSONObject().put("uri", "content://codec-fixture/untouched").put("version", 8)
        val legacyEffect = JSONObject().put("effect", "INVERT").put("amount", .5)
        val envelope = JSONObject().put("source", photoSource).put("legacy", legacyEffect)
            .put(ProCubicPathCodec.FIELD, raw)
        val before = envelope.toString()
        val current = ProCubicPathCodec.decode(envelope.getJSONObject(ProCubicPathCodec.FIELD), id(2))
        assertEquals(0, current.style.fillArgb)
        assertNull(current.style.stroke)
        assertEquals(before, envelope.toString())
        assertEquals(raw.toString(), ProCubicPathCodec.encode(current).toString())

        raw.put("style", JSONObject().put("fillRule", "NONZERO"))
        val outlineOnly = ProCubicPathCodec.decode(raw, id(2))
        assertNull(outlineOnly.style.fillArgb)
        assertEquals(raw.toString(), ProCubicPathCodec.encode(outlineOnly).toString())
    }

    @Test
    fun wrongOwnersFutureFieldsAndDuplicateRegisteredIdentitiesAreRejected() {
        assertInvalid { ProCubicPathCodec.decode(golden(), id(999)) }
        reject { it.put("version", 2) }
        reject { it.put("version", "1") }
        reject { it.put("version", 1.00001) }
        reject { it.put("layer", id(9)) }
        reject { it.put("id", id(2)) }
        reject { it.put("id", "00000000-0000-0000-0000-000000000000") }
        reject { it.put("id", "8ABC0000-0000-4000-8000-000000000001") }
        reject { it.put("unknown", true) }
        reject { it.remove("reference") }
        reject { it.getJSONObject("reference").put("width", "512") }
        reject { it.getJSONObject("reference").put("height", 384.00001) }
        reject { it.getJSONObject("reference").put("width", 16_385) }
        reject { it.getJSONObject("reference").put("height", 0) }
        reject { contour(it).put("closed", "true") }
        reject { contour(it).put("unknown", 0) }
        reject { contour(it).put("id", id(1)) }
        reject { contour(it, 1).put("id", id(3)) }
        reject { node(it, 1, 0).put("id", id(11)) }
        reject { node(it, 0, 0).put("id", id(3)) }
        reject { node(it, 0, 0).put("id", id(2)) }
    }

    @Test
    fun malformedBitsGeometryAlphaAndStrokeStylesAreRejectedWithoutDefaults() {
        reject { node(it, 0, 0).put("anchor", JSONArray().put("0000000000000000")) }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, .25) }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, "3FD0000000000000") }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, "3fd000000000000z") }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, "7ff0000000000000") }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, "7ff8000000000000") }
        reject { node(it, 0, 0).getJSONArray("anchor").put(0, "3ff0000000000001") }
        reject { node(it, 0, 0).getJSONArray("outgoing").put(0, "4000000000000001") }
        reject { node(it, 0, 0).put("incoming", JSONObject.NULL) }
        reject { node(it, 0, 0).put("other", 5) }
        reject { style(it).put("fillRule", "WINDING") }
        reject { style(it).put("fill", 0xffffffffL) }
        reject { style(it).put("fill", JSONObject.NULL) }
        reject { style(it).put("fill", 20.25) }
        reject { stroke(it).put("cap", "unknown") }
        reject { stroke(it).put("join", "ROUND ").remove("miter") }
        reject { stroke(it).put("width", "0000000000000000") }
        reject { stroke(it).put("miter", "7ff0000000000000") }
        reject { stroke(it).put("argb", "0") }
        reject { stroke(it).put("argb", 2_147_483_648L) }
        reject { stroke(it).getJSONObject("dash").put("phase", "402c000000000000") }
        reject { stroke(it).getJSONObject("dash").getJSONArray("intervals").put("4010000000000000") }
        reject { stroke(it).getJSONObject("dash").getJSONArray("intervals").put(0, "0000000000000000") }
    }

    @Test
    fun rawContoursNodesControlLengthAndDashFrequencyHaveFiniteDocumentPreflight() {
        val exact = rawPath(width = 1024, contours = listOf(rawContour(3, 100, 256)))
        assertEquals(ProCubicPathWireBudget(id(1), 1, 256), ProCubicPathCodec.validateBudget(exact, id(2)))
        assertEquals(exact.toString(), ProCubicPathCodec.encode(ProCubicPathCodec.decode(exact, id(2))).toString())
        assertInvalid { ProCubicPathCodec.validateBudget(rawPath(1024, listOf(rawContour(3, 100, 257))), id(2)) }
        assertInvalid {
            ProCubicPathCodec.validateBudget(rawPath(128, listOf(rawContour(3, 100, 129),
                rawContour(4, 300, 128))), id(2))
        }
        assertInvalid {
            val nine = List(9) { index -> rawContour(index + 3, 100 + index * 2, 2) }
            ProCubicPathCodec.validateBudget(rawPath(128, nine), id(2))
        }
        assertInvalid {
            val tooFar = rawPath(16_384, listOf(rawContour(3, 100, 18)))
            ProCubicPathCodec.validateBudget(tooFar, id(2))
        }
        val tooManyDashes = rawPath(8192, listOf(rawContour(3, 100, 2)))
        val fine = JSONObject().put("argb", 0xff001122.toInt()).put("width", "4010000000000000")
            .put("cap", "BUTT").put("join", "MITER").put("miter", "4010000000000000")
            .put("dash", JSONObject().put("phase", "0000000000000000")
                .put("intervals", JSONArray().put("3fd0000000000000").put("3fd0000000000000")))
        style(tooManyDashes).put("stroke", fine)
        assertInvalid { ProCubicPathCodec.validateBudget(tooManyDashes, id(2)) }
        fine.remove("dash")
        assertEquals(2, ProCubicPathCodec.validateBudget(tooManyDashes, id(2)).nodeCount)
    }

    @Test
    fun literalGradientWireIsExclusiveAndKeepsEveryExistingStrokeField() {
        val original = golden()
        val solid = ProCubicPathCodec.decode(original, id(2))
        fun literal() = golden().put("version", 2).put("style",
            JSONObject().put("fillRule", "EVEN_ODD")
                .put("gradient", JSONObject("""{"startArgb":16711680,"endArgb":-16776961,"angle":359}"""))
                .put("stroke", original.getJSONObject("style").getJSONObject("stroke")))
        val decoded = ProCubicPathCodec.decode(literal(), id(2), allowGradientFill = true)
        assertEquals(solid.contours, decoded.contours)
        assertEquals(solid.style.stroke, decoded.style.stroke)
        assertNull(decoded.style.fillArgb)
        assertEquals(ProBackdropGradient(0x00ff0000, 0xff0000ff.toInt(), 359), decoded.style.gradientFill)
        assertEquals(literal().toString(), ProCubicPathCodec.encode(decoded).toString())
        assertEquals(original.toString(), ProCubicPathCodec.encode(solid).toString())
        assertInvalid { ProCubicPathCodec.decode(literal(), id(2)) }
        fun reject(change: (JSONObject, JSONObject) -> Unit) {
            val raw = literal()
            val style = raw.getJSONObject("style")
            change(raw, style)
            assertInvalid { ProCubicPathCodec.validateBudget(raw, id(2), allowGradientFill = true) }
            assertInvalid { ProCubicPathCodec.decode(raw, id(2), allowGradientFill = true) }
        }
        reject { root, _ -> root.put("version", 1) }
        reject { root, _ -> root.put("version", 3) }
        reject { _, style -> style.put("fill", 0) }
        reject { _, style -> style.remove("gradient") }
        reject { _, style -> style.getJSONObject("gradient").put("angle", 12.5) }
        reject { _, style -> style.getJSONObject("gradient").put("angle", 360) }
        reject { _, style -> style.getJSONObject("gradient").put("startArgb", 4294967295L) }
        reject { _, style -> style.getJSONObject("gradient").put("extra", 0) }
    }

    @Test
    fun nativeGradientVersionKeepsBristlesAndDetachedPhotoMaskRecords() {
        val edge = ProPixelSize(64, 64)
        val plain = ProCubicPathCodec.decode(golden(), id(2))
        val styled = requireNotNull(plain.withStyle(plain.style.copy(fillArgb = null,
            gradientFill = ProBackdropGradient(0x00ff0000, 0xff0000ff.toInt(), 90))))
        val shape = ProLayer("", name = "Native gradient", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = styled)
        val draw = ProLayer("", name = "Bristles", kind = ProLayerKind.DRAWING, layerId = id(101))
            .withBrushStroke(InkStroke(listOf(BrushPoint(.5f, .5f)), color = -1, thickness = .08f),
                ProBrushDynamics(ProBrushSettings(tip = ProBrushTip.BRISTLES), listOf(255)))
        val photo = ProImageGeometry.recordImport(
            ProLayer("content://fixture/referenced-image", layerId = id(102)), edge, id(103)
        )
        val attachment = ProPaintedMaskAttachment(1f, ProMaskArtboardPose(.33f, .61f, .8f, 0f))
        val mask = ProPaintedMask(id(104), id(102), id(103), ProMaskSourceRef("a".repeat(64), 48L, edge),
            coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .1f, 0))),
            attachment = attachment)
        val image = photo.copy(paintedMask = mask)
        val project = ProDocument(listOf(shape, draw, image), background = ProBackground.TRANSPARENT, canvasSize = edge)
        val wire = ProStore.encode(project)
        val decoded = requireNotNull(ProStore.decode(wire))
        assertEquals(41, JSONObject(wire).getInt("version"))
        assertEquals(project, decoded)
        assertEquals(wire, ProStore.encode(decoded))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 40).toString()))
        val opened = requireNotNull(styled.setClosed(styled.contours.first().id, false))
        val openProject = project.copy(layers = listOf(shape.copy(cubicPath = opened), draw, image))
        val openPath = requireNotNull(ProStore.decode(ProStore.encode(openProject))?.layers?.first()?.cubicPath)
        assertEquals(opened, openPath)
        assertEquals(styled, openPath.setClosed(styled.contours.first().id, true))

        val oldMixed = ProStore.encode(project.copy(layers = listOf(shape.copy(cubicPath = plain), draw, image)))
        assertEquals(40, JSONObject(oldMixed).getInt("version"))
        assertEquals(oldMixed, ProStore.encode(requireNotNull(ProStore.decode(oldMixed))))
        assertNull(ProStore.decode(JSONObject(oldMixed).put("version", 41).toString()))
        val older = ProStore.encode(project.copy(layers = listOf(shape.copy(cubicPath = plain), image)))
        assertEquals(39, JSONObject(older).getInt("version"))
        assertEquals(older, ProStore.encode(requireNotNull(ProStore.decode(older))))
    }

    @Test
    fun differenceWireKeepsExactOperandsAndRejectsInvalidVersionsAndBudgets() {
        fun literal() = golden().put("version", 3).apply {
            contour(this, 1).put("closed", true)
            stroke(this).remove("dash")
            put("difference", JSONObject().put("keep", id(3)).put("cut", id(4)))
        }
        val raw = literal()
        val difference = ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, id(3), id(4))
        val path = ProCubicPathCodec.decode(raw, id(2), allowDifference = true)
        assertEquals(difference, path.booleanOperation)
        assertEquals(ProCubicPathWireBudget(id(1), 2, 4, hasDifference = true),
            ProCubicPathCodec.validateBudget(raw, id(2), allowDifference = true))
        assertEquals(raw.toString(), ProCubicPathCodec.encode(path).toString())
        assertEquals(path.contours, requireNotNull(path.clearBoolean()).contours)
        val copied = requireNotNull(ProLayer("", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = path)
            .withNewLayerId().cubicPath)
        assertNotEquals(path.layerId, copied.layerId)
        assertNotEquals(path.id, copied.id)
        assertNotEquals(path.contours.map { it.id }, copied.contours.map { it.id })
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, copied.contours[0].id, copied.contours[1].id), copied.booleanOperation)

        assertInvalid { ProCubicPathCodec.decode(raw, id(2), allowGradientFill = true) }
        fun reject(change: (JSONObject) -> Unit) {
            val mutated = literal().also(change)
            assertInvalid { ProCubicPathCodec.validateBudget(mutated, id(2), allowDifference = true) }
            assertInvalid { ProCubicPathCodec.decode(mutated, id(2), allowDifference = true) }
        }
        reject { it.put("version", 1) }
        reject { it.put("version", 4) }
        reject { it.remove("difference") }
        reject { it.getJSONObject("difference").put("cut", id(3)) }
        reject { it.getJSONObject("difference").put("cut", id(999)) }
        reject { it.getJSONObject("difference").put("other", id(4)) }
        reject { contour(it, 1).put("closed", false) }
        reject { stroke(it).put("dash", stroke(golden()).getJSONObject("dash")) }
        reject { style(it).put("gradient", JSONObject().put("startArgb", -1).put("endArgb", 0).put("angle", 0)) }
        val maximum = ProCubicPath.MAX_BOOLEAN_NODES
        fun operands(count: Int) = JSONArray()
            .put(rawContour(3, 100, count - 2).put("closed", true))
            .put(rawContour(4, 200, 2).put("closed", true))
        assertEquals(maximum, ProCubicPathCodec.validateBudget(
            literal().put("contours", operands(maximum)), id(2), allowDifference = true).nodeCount)
        reject { it.put("contours", operands(maximum + 1)) }
    }

    @Test
    fun nativeDifferenceVersionKeepsExactLowerVersionGroupAndCubicRecords() {
        val plain = ProCubicPathCodec.decode(golden(), id(2))
        val closed = requireNotNull(plain.setClosed(id(4), true))
        val operands = requireNotNull(closed.withStyle(closed.style.copy(stroke = null)))
        val cutout = requireNotNull(operands.withBoolean(ProCubicBooleanKind.DIFFERENCE, id(3), added = null))
        val shape = ProLayer("", name = "Vector", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = operands)
        val groupId = id(102)
        val ranged = ProEffectInstance(id(103), ProPixelEffect.INVERT,
            brightnessRange = ProEffectBrightnessRange(16, 200, channel = ProEffectRangeChannel.GREEN))
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(ranged))
        val group = ProLayerNode.Group(groupId, "Channel range", listOf(ProLayerNode.Layer(id(2))), effectStack = stack)
        val old = ProDocument(listOf(shape), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64),
            layerTree = ProLayerTree(listOf(group)))
        val existingWire = ProStore.encode(old)
        assertEquals(66, JSONObject(existingWire).getInt("version"))
        assertEquals(old, ProStore.decode(existingWire))
        assertEquals(existingWire, ProStore.encode(requireNotNull(ProStore.decode(existingWire))))
        assertNull(ProStore.decode(JSONObject(existingWire).put("version", 67).toString()))

        val project = old.copy(layers = listOf(shape.copy(cubicPath = cutout)))
        val wire = ProStore.encode(project)
        assertEquals(67, JSONObject(wire).getInt("version"))
        val decoded = requireNotNull(ProStore.decode(wire))
        assertEquals(project, decoded)
        assertEquals(wire, ProStore.encode(decoded))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 66).toString()))
    }

    @Test
    fun unionWireRequiresItsOwnVersionAndOrderedOperandsWhilePreservingDifference() {
        fun literal() = golden().put("version", 4).apply {
            contour(this, 1).put("closed", true)
            stroke(this).remove("dash")
            put("union", JSONObject().put("first", id(3)).put("second", id(4)))
        }
        val raw = literal()
        val union = ProCubicPathCodec.decode(raw, id(2), allowUnion = true)
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.UNION, id(3), id(4)), union.booleanOperation)
        assertEquals(ProCubicPathWireBudget(id(1), 2, 4, hasUnion = true),
            ProCubicPathCodec.validateBudget(raw, id(2), allowUnion = true))
        assertEquals(raw.toString(), ProCubicPathCodec.encode(union).toString())

        fun reject(change: (JSONObject) -> Unit) {
            val invalid = literal().also(change)
            assertInvalid { ProCubicPathCodec.validateBudget(invalid, id(2), allowDifference = true, allowUnion = true) }
            assertInvalid { ProCubicPathCodec.decode(invalid, id(2), allowDifference = true, allowUnion = true) }
        }
        assertInvalid { ProCubicPathCodec.decode(raw, id(2), allowGradientFill = true, allowDifference = true) }
        reject { it.put("version", 3) }
        reject { it.put("version", 5) }
        reject { it.remove("union") }
        reject { it.getJSONObject("union").put("first", id(4)).put("second", id(3)) }
        reject { it.getJSONObject("union").put("second", id(3)) }
        reject { it.getJSONObject("union").put("second", id(999)) }
        reject { it.getJSONObject("union").put("extra", 1) }
        reject { contour(it, 1).put("closed", false) }
        reject { stroke(it).put("dash", stroke(golden()).getJSONObject("dash")) }
        reject { style(it).put("gradient", JSONObject().put("startArgb", -1).put("endArgb", 0).put("angle", 0)) }
        reject { it.put("contours", JSONArray()
            .put(rawContour(3, 100, ProCubicPath.MAX_BOOLEAN_NODES - 1).put("closed", true))
            .put(rawContour(4, 200, 2).put("closed", true))) }

        val difference = requireNotNull(union.withBoolean(ProCubicBooleanKind.DIFFERENCE, id(4), added = null))
        val olderLayer = ProLayer("", name = "Cutout", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = difference)
        val older = ProDocument(listOf(olderLayer), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64))
        val oldWire = ProStore.encode(older)
        assertEquals(67, JSONObject(oldWire).getInt("version"))
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 68).toString()))

        val both = older.copy(layers = listOf(olderLayer,
            olderLayer.copy(name = "Union", cubicPath = union).withNewLayerId()))
        val wire = ProStore.encode(both)
        val json = JSONObject(wire)
        assertEquals(68, json.getInt("version"))
        assertEquals(ProCubicPathCodec.encode(difference).toString(),
            json.getJSONArray("layers").getJSONObject(0).getJSONObject(ProCubicPathCodec.FIELD).toString())
        assertEquals(both, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(json.put("version", 67).toString()))
    }

    @Test
    fun booleanGradientWireRequiresBothRecordsAndTheVersion82Envelope() {
        fun literal(kind: ProCubicBooleanKind) = golden().put("version", 6).apply {
            contour(this, 1).put("closed", true)
            val undashed = stroke(this).apply { remove("dash") }
            put("style", JSONObject().put("fillRule", "EVEN_ODD")
                .put("gradient", JSONObject().put("startArgb", -65536).put("endArgb", -16776961).put("angle", 90))
                .put("stroke", undashed))
            put("boolean", JSONObject().put("kind", kind.name).put("first", id(3)).put("second", id(4)))
        }
        val gradient = ProBackdropGradient(0xffff0000.toInt(), 0xff0000ff.toInt(), 90)
        val oldNativeVersions = listOf(67, 68, 70, 70)
        for ((index, kind) in ProCubicBooleanKind.entries.withIndex()) {
            val raw = literal(kind)
            val path = ProCubicPathCodec.decode(raw, id(2), allowBooleanGradient = true)
            assertEquals(ProCubicBoolean(kind, id(3), id(4)), path.booleanOperation)
            assertEquals(gradient, path.style.gradientFill)
            assertNull(path.style.fillArgb)
            assertEquals(ProCubicPathWireBudget(id(1), 2, 4, hasBooleanGradient = true),
                ProCubicPathCodec.validateBudget(raw, id(2), allowBooleanGradient = true))
            assertEquals(raw.toString(), ProCubicPathCodec.encode(path).toString())
            assertInvalid {
                ProCubicPathCodec.decode(raw, id(2), allowGradientFill = true, allowDifference = true,
                    allowUnion = true, allowOverlap = true)
            }
            val layer = ProLayer("", name = "Gradient Boolean", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = path)
            val document = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64))
            val wire = ProStore.encode(document)
            assertEquals(82, JSONObject(wire).getInt("version"))
            assertEquals(document, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 81).toString()))

            val solid = requireNotNull(path.withStyle(path.style.copy(gradientFill = null, fillArgb = -65536)))
            val legacy = ProStore.encode(document.copy(layers = listOf(layer.copy(cubicPath = solid))))
            assertEquals(oldNativeVersions[index], JSONObject(legacy).getInt("version"))
            assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
            assertNull(ProStore.decode(JSONObject(legacy).put("version", 82).toString()))

            val ordinary = requireNotNull(path.clearBoolean())
            val ordinaryWire = ProStore.encode(document.copy(layers = listOf(layer.copy(cubicPath = ordinary))))
            assertEquals(41, JSONObject(ordinaryWire).getInt("version"))
            assertEquals(ordinaryWire, ProStore.encode(requireNotNull(ProStore.decode(ordinaryWire))))
        }
        fun reject(change: (JSONObject) -> Unit) {
            val raw = literal(ProCubicBooleanKind.INTERSECT).also(change)
            assertInvalid { ProCubicPathCodec.validateBudget(raw, id(2), allowBooleanGradient = true) }
            assertInvalid { ProCubicPathCodec.decode(raw, id(2), allowBooleanGradient = true) }
        }
        reject { it.remove("boolean") }
        reject { style(it).remove("gradient") }
        reject { style(it).put("fill", -1) }
        reject { stroke(it).put("dash", stroke(golden()).getJSONObject("dash")) }
        reject { contour(it, 1).put("closed", false) }
        reject { it.getJSONObject("boolean").put("kind", "MASK") }
        reject { it.getJSONObject("boolean").put("second", id(3)) }
        reject { it.getJSONObject("boolean").put("first", id(4)).put("second", id(3)) }
        reject { it.getJSONObject("boolean").put("unknown", true) }
    }

    @Test
    fun dashedBooleanUsesItsOwnWireVersionsAndPreservesTheUndashedRecord() {
        val raw = golden().put("version", 7).apply {
            contour(this, 1).put("closed", true)
            put("boolean", JSONObject().put("kind", "UNION").put("first", id(3)).put("second", id(4)))
        }
        val path = ProCubicPathCodec.decode(raw, id(2), allowBooleanDash = true)
        assertEquals(ProCubicBoolean(ProCubicBooleanKind.UNION, id(3), id(4)), path.booleanOperation)
        assertEquals(ProVectorDash(listOf(8.0, 6.0), -0.0), path.style.stroke?.dash)
        assertEquals(0x8077aa55.toInt(), path.style.fillArgb)
        assertEquals(ProCubicPathWireBudget(id(1), 2, 4, hasBooleanDash = true),
            ProCubicPathCodec.validateBudget(raw, id(2), allowBooleanDash = true))
        assertEquals(raw.toString(), ProCubicPathCodec.encode(path).toString())
        assertInvalid { ProCubicPathCodec.decode(raw, id(2), allowUnion = true, allowBooleanGradient = true) }
        val noDash = JSONObject(raw.toString()).also { stroke(it).remove("dash") }
        assertInvalid { ProCubicPathCodec.decode(noDash, id(2), allowBooleanDash = true) }

        val layer = ProLayer("", name = "Dashed union", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = path)
        val document = ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64))
        val wire = ProStore.encode(document)
        assertEquals(92, JSONObject(wire).getInt("version"))
        assertEquals(document, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 91).toString()))

        val gradient = ProBackdropGradient(0xffff0000.toInt(), 0xff0000ff.toInt(), 90)
        val shaded = requireNotNull(path.withStyle(path.style.copy(fillArgb = null, gradientFill = gradient)))
        val shadedDocument = document.copy(layers = listOf(layer.copy(cubicPath = shaded)))
        val shadedWire = ProStore.encode(shadedDocument)
        assertEquals(92, JSONObject(shadedWire).getInt("version"))
        assertEquals(shadedDocument, ProStore.decode(shadedWire))

        val original = golden().put("version", 4).apply {
            contour(this, 1).put("closed", true)
            stroke(this).remove("dash")
            put("union", JSONObject().put("first", id(3)).put("second", id(4)))
        }
        val undashed = requireNotNull(path.withStyle(path.style.copy(stroke = path.style.stroke?.copy(dash = null))))
        assertEquals(original.toString(), ProCubicPathCodec.encode(undashed).toString())
        val oldWire = ProStore.encode(document.copy(layers = listOf(layer.copy(cubicPath = undashed))))
        assertEquals(68, JSONObject(oldWire).getInt("version"))
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 92).toString()))
    }

    @Test
    fun dashedDifferenceAtResultBudgetSavesAndOversizePreservesNamedWork() {
        val size = ProPixelSize(2048, 2048)
        val dash = ProVectorDash(listOf(.25, .25))
        fun outline(index: Int, points: List<Pair<Double, Double>>) =
            ProCubicContour(id(index), true, points.mapIndexed { node, (x, y) ->
                ProCubicNode(id(index * 10 + node), ProGeometryPoint(x / size.width, y / size.height))
            })
        val cutter = outline(4, listOf(
            512.0 to 512.0, 1279.0 to 512.0, 1279.0 to 1280.0, 1151.0 to 1280.0,
            1151.0 to 640.0, 640.0 to 640.0, 640.0 to 1280.0, 512.0 to 1280.0
        ))
        fun difference(right: Double): ProCubicPath {
            val kept = outline(3, listOf(128.0 to 768.0, right to 768.0, right to 1024.0, 128.0 to 1024.0))
            return ProCubicPath(id(1), id(2), size, listOf(kept, cutter),
                ProVectorStyle(fillArgb = -1, stroke = ProVectorStroke(0xff000000.toInt(), 1.0, dash = dash)),
                ProCubicBoolean(ProCubicBooleanKind.DIFFERENCE, kept.id, cutter.id))
        }
        fun document(path: ProCubicPath, layerName: String) = ProDocument(
            listOf(ProLayer("", name = layerName, kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = path)),
            background = ProBackground.TRANSPARENT, canvasSize = size
        )

        // The cut splits the kept rectangle into three islands. Each island restarts the dash pattern.
        val atLimit = difference(1791.5)
        val overLimit = difference(1792.0)
        assertEquals(8189.0, atLimit.controlLengthPx, 0.0)
        assertEquals(8190.0, overLimit.controlLengthPx, 0.0)
        assertTrue(dash.fitsPieceBudget(atLimit.controlLengthPx, 3))
        assertTrue(dash.fitsPieceBudget(overLimit.controlLengthPx, 2))
        assertFalse(dash.fitsPieceBudget(overLimit.controlLengthPx, 3))
        assertTrue(ProCubicPathRaster.canBuildOutline(atLimit))
        assertFalse(ProCubicPathRaster.canBuildOutline(overLimit))
        assertInvalid { ProCubicPathCodec.encode(overLimit) }

        val accepted = document(atLimit, "At the dash limit")
        val reset = document(atLimit, "Reset at the dash limit")
        val invalid = document(overLimit, "Too many dashes")
        assertInvalid { ProStore.encode(invalid) }
        assertInvalid { ProStore.encodeProject(accepted, invalid) }
        val unreadable = JSONObject(ProStore.encode(accepted))
        val encodedPath = unreadable.getJSONArray("layers").getJSONObject(0).getJSONObject(ProCubicPathCodec.FIELD)
        for (index in listOf(1, 2)) {
            node(encodedPath, 0, index).getJSONArray("anchor").put(0, "3fec000000000000")
        }
        assertNull(ProStore.decode(unreadable.toString()))

        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(base.cacheDir.toPath(), "boolean-dash-save-").toFile()
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = folder
        }
        try {
            val name = "Dashed difference"
            val saved = ProStore.saveNamed(context, ProjectSaveIntent.Create(name), accepted, reset) as ProjectSaveResult.Saved
            val previous = NamedProject(saved.project, ProStore.SavedProject(accepted, reset))
            assertEquals(previous, ProStore.loadNamed(context, name))
            val projectDirectory = File(folder, "gz_pro_projects")
            val target = requireNotNull(projectDirectory.listFiles()).single()
            val bytes = target.readBytes()
            val encoded = JSONObject(bytes.toString(Charsets.UTF_8))
            assertEquals(92, encoded.getInt("version"))
            assertEquals(92, encoded.getJSONObject("resetDocument").getInt("version"))
            val identities = File(folder, "named-project-identities/pro")
            fun identityFiles() = requireNotNull(identities.listFiles()).associate { it.name to it.readText() }
            val previousIdentities = identityFiles()

            val update = ProjectSaveIntent.Update(saved.project)
            val rejected = ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
            assertEquals(rejected, ProStore.saveNamed(context, update, invalid, reset))
            assertEquals(rejected, ProStore.saveNamed(context, update, accepted, invalid))
            assertFalse(ProStore.save(context, name, invalid, reset))
            assertEquals(rejected, ProStore.saveNamed(context, ProjectSaveIntent.Create("Invalid new project"), invalid))

            assertEquals(listOf(target.name), requireNotNull(projectDirectory.list()).toList())
            assertArrayEquals(bytes, target.readBytes())
            assertEquals(previousIdentities, identityFiles())
            assertEquals(previous, ProStore.loadNamed(context, name))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun overlapWireRequiresVersion70AndPreservesPreviousCubicAndGroupRecords() {
        fun literal(kind: String) = golden().put("version", 5).apply {
            contour(this, 1).put("closed", true)
            stroke(this).remove("dash")
            put("overlap", JSONObject().put("kind", kind).put("first", id(3)).put("second", id(4)))
        }
        fun reject(change: (JSONObject) -> Unit) {
            val invalid = literal("INTERSECT").also(change)
            assertInvalid {
                ProCubicPathCodec.validateBudget(invalid, id(2), allowDifference = true, allowUnion = true, allowOverlap = true)
            }
            assertInvalid {
                ProCubicPathCodec.decode(invalid, id(2), allowDifference = true, allowUnion = true, allowOverlap = true)
            }
        }
        assertInvalid { ProCubicPathCodec.decode(literal("INTERSECT"), id(2), allowUnion = true) }
        reject { it.getJSONObject("overlap").put("kind", "UNION") }
        reject { it.getJSONObject("overlap").put("kind", 1) }
        reject { it.getJSONObject("overlap").put("first", id(4)).put("second", id(3)) }
        reject { it.getJSONObject("overlap").put("second", id(3)) }
        reject { it.getJSONObject("overlap").put("second", id(999)) }
        reject { it.getJSONObject("overlap").put("extra", true) }
        reject { it.put("version", 4) }
        reject { contour(it, 1).put("closed", false) }
        reject { stroke(it).put("dash", stroke(golden()).getJSONObject("dash")) }

        val raw = literal("INTERSECT")
        val example = ProCubicPathCodec.decode(raw, id(2), allowOverlap = true)
        val uncombined = requireNotNull(example.clearBoolean())
        val difference = requireNotNull(uncombined.withBoolean(ProCubicBooleanKind.DIFFERENCE, id(4), added = null))
        val union = requireNotNull(uncombined.withBoolean(ProCubicBooleanKind.UNION, id(3), added = null))
        val shape = ProLayer("", name = "Vector", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = difference)
        val older = ProDocument(listOf(shape), background = ProBackground.TRANSPARENT, canvasSize = ProPixelSize(64, 64))
        val unionShape = shape.copy(name = "Union", cubicPath = union).withNewLayerId()
        val olderUnion = older.copy(layers = older.layers + unionShape)
        val groupId = id(100)
        val bevel = ProEffectInstance(id(101), ProPixelEffect.NONE, amount = .625f, strength = 173,
            enabled = false, groupInsetBevel = true)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), listOf(bevel))
        val group = ProLayerNode.Group(groupId, "Stable bevel", listOf(
            ProLayerNode.Layer(id(2)), ProLayerNode.Layer(requireNotNull(unionShape.layerId))), effectStack = stack)
        val olderBevel = olderUnion.copy(layerTree = ProLayerTree(listOf(group)))

        val legacyWires = listOf(older, olderUnion, olderBevel).mapIndexed { index, old ->
            val wire = ProStore.encode(old)
            assertEquals(67 + index, JSONObject(wire).getInt("version"))
            assertEquals(old, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 70).toString()))
            wire
        }
        val bevelWire = JSONObject(legacyWires.last())
        for (kind in listOf(ProCubicBooleanKind.INTERSECT, ProCubicBooleanKind.XOR)) {
            val record = literal(kind.name)
            val path = ProCubicPathCodec.decode(record, id(2), allowOverlap = true)
            assertEquals(ProCubicBoolean(kind, id(3), id(4)), path.booleanOperation)
            assertEquals(ProCubicPathWireBudget(id(1), 2, 4, hasOverlap = true),
                ProCubicPathCodec.validateBudget(record, id(2), allowOverlap = true))
            assertEquals(record.toString(), ProCubicPathCodec.encode(path).toString())
            val document = olderBevel.copy(layers = listOf(shape.copy(cubicPath = path), unionShape))
            val wire = ProStore.encode(document)
            val encoded = JSONObject(wire)
            assertEquals(70, encoded.getInt("version"))
            assertEquals(bevelWire.getJSONArray("layerTree").toString(), encoded.getJSONArray("layerTree").toString())
            assertEquals(bevelWire.getJSONArray("layers").getJSONObject(1).toString(),
                encoded.getJSONArray("layers").getJSONObject(1).toString())
            assertEquals(document, ProStore.decode(wire))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 69).toString()))
            assertNull(ProStore.decode(JSONObject(wire).put("version", 71).toString()))
        }
    }

    private fun rawPath(width: Int, contours: List<JSONObject>): JSONObject =
        JSONObject().put("version", 1).put("id", id(1)).put("layer", id(2))
            .put("reference", JSONObject().put("width", width).put("height", 128))
            .put("contours", JSONArray().also { list -> contours.forEach { list.put(it) } })
            .put("style", JSONObject().put("fillRule", "NONZERO"))

    private fun rawContour(id: Int, firstNode: Int, count: Int): JSONObject =
        JSONObject().put("id", this.id(id)).put("closed", false).put("nodes", JSONArray().also { nodes ->
            for (index in 0 until count) {
                nodes.put(JSONObject().put("id", this.id(firstNode + index))
                    .put("anchor", JSONArray()
                        .put(if (index % 2 == 0) "0000000000000000" else "3ff0000000000000")
                        .put("3fe0000000000000")))
            }
        })

    private fun contour(root: JSONObject, index: Int = 0) = root.getJSONArray("contours").getJSONObject(index)
    private fun node(root: JSONObject, contour: Int, index: Int) =
        this.contour(root, contour).getJSONArray("nodes").getJSONObject(index)
    private fun style(root: JSONObject) = root.getJSONObject("style")
    private fun stroke(root: JSONObject) = style(root).getJSONObject("stroke")

    private fun reject(change: (JSONObject) -> Unit) {
        val root = golden()
        change(root)
        assertInvalid { ProCubicPathCodec.validateBudget(root, id(2)) }
        assertInvalid { ProCubicPathCodec.decode(root, id(2)) }
    }

    private fun assertInvalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid cubic path wire")
        } catch (_: IllegalArgumentException) {
            return
        }
    }

    private fun golden() = JSONObject("""
        {
          "version":1,"id":"${id(1)}","layer":"${id(2)}",
          "reference":{"width":512,"height":384},
          "contours":[
            {"id":"${id(3)}","closed":true,"nodes":[
              {"id":"${id(10)}","anchor":["8000000000000000","0000000000000001"],"outgoing":["3fd0000000000000","3fe8000000000000"]},
              {"id":"${id(11)}","anchor":["3ff0000000000000","3fe0000000000000"],"incoming":["3fe0000000000000","3fd0000000000000"]}
            ]},
            {"id":"${id(4)}","closed":false,"nodes":[
              {"id":"${id(12)}","anchor":["3fd0000000000000","3fd0000000000000"]},
              {"id":"${id(13)}","anchor":["3fe8000000000000","3fd0000000000000"]}
            ]}
          ],
          "style":{"fillRule":"EVEN_ODD","fill":-2139641259,"stroke":{
            "argb":-1608462272,"width":"4012000000000001","cap":"SQUARE","join":"BEVEL","miter":"4000000000000000",
            "dash":{"phase":"8000000000000000","intervals":["4020000000000000","4018000000000000"]}
          }}
        }
    """.trimIndent())

    private fun id(value: Int) = "78000000-0000-4000-8000-" + value.toString().padStart(12, '0')
}
