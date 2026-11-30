package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeProState
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProHistory
import com.greenezone.gzphotoeditor.editor.ProHistoryEntry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPaintedMask
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSaveTarget
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProWorkBaseline
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import com.greenezone.gzphotoeditor.editor.withLayerTree
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLayerHierarchyCodecTest {
    @Test fun v10GoldenHierarchyRoundTripsExactOrderOpacityLocksAndClipping() {
        val plain = flat()
        val expected = plain.copy(layerTree = hierarchy())
        val wire = hierarchyPayload()
        val decoded = requireNotNull(ProStore.decode(wire.toString()))
        assertEquals(expected, decoded)
        assertEquals(plain.layers, decoded.layers)
        val actualTree = requireNotNull(decoded.layerTree)
        assertEquals((1..4).map(::layerId), actualTree.paintOrder)
        for (index in 1..3) assertFalse("Outer lock inherited by leaf $index", actualTree.canEdit(layerId(index)))
        assertFalse(actualTree.canEdit(groupId(2)))
        assertTrue(actualTree.canEdit(layerId(4)))

        val encoded = ProStore.encode(expected)
        assertEquals(wire.toString(), encoded)
        assertEquals(expected, ProStore.decode(encoded))
        val named = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(expected, plain).toString(Charsets.UTF_8)))
        assertEquals(expected, named.document)
        assertEquals(plain, named.resetDocument)
        val reset = requireNotNull(ProStore.decodeProject(ProStore.encodeProject(plain, expected).toString(Charsets.UTF_8)))
        assertEquals(plain, reset.document)
        assertEquals(expected, reset.resetDocument)
    }

    @Test fun flatV5ThroughV9WireBytesAndLayerSemanticsRemainExact() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val v7 = assets.open("pro02-legacy/prostore-v7.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val v6 = v7.replaceFirst("\"version\":7", "\"version\":6")
            .replaceFirst(",\"canvasSize\":{\"width\":320,\"height\":240}", "")
            .replaceFirst(",\"sourceSize\":{\"width\":320,\"height\":240},\"sourcePlacement\":{\"id\":\"golden-v7-placement\",\"x\":0.5,\"y\":0.5,\"scale\":1}", "")
        val v5 = v6.replaceFirst("\"version\":6", "\"version\":5")
            .replaceFirst(",\"sourceAspectRatio\":1.3333333730697632", "")
        val v8 = v7.replaceFirst("\"version\":7", "\"version\":8").dropLast(3) + ",\"layerId\":\"${layerId(1)}\"}]}"
        val mask = """{"id":"$MASK_ID","layer":"${layerId(1)}","placement":"golden-v7-placement","enabled":true,"source":{"width":320,"height":240,"sha256":"$SHA","bytes":312},"strokes":[{"radius":0.125,"target":96,"hardness":0.75,"points":[[0.25,0.5],[0.75,0.25]]}]}"""
        val v9 = v8.replaceFirst("\"version\":8", "\"version\":9")
            .replaceFirst("\"retouches\":[]", "\"paintedMask\":$mask,\"retouches\":[]")
        for ((index, legacy) in listOf(v5, v6, v7, v8, v9).withIndex()) {
            val version = index + 5
            val decoded = requireNotNull(ProStore.decode(legacy))
            val layer = decoded.layers.single()
            assertEquals(version, JSONObject(legacy).getInt("version"))
            assertNull("Flat v$version must have no explicit hierarchy", decoded.layerTree)
            assertEquals("content://fixture/legacy/pixel", layer.uri)
            assertEquals(if (version >= 8) layerId(1) else null, layer.layerId)
            assertEquals(if (version >= 7) ProPixelSize(320, 240) else null, layer.sourceSize)
            assertEquals(if (version == 9) MASK_ID else null, layer.paintedMask?.id)
            assertArrayEquals("Exact wire bytes for v$version",
                legacy.toByteArray(Charsets.UTF_8), ProStore.encode(decoded).toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun v10RejectsMissingDuplicateReorderedAndCrossScopeReferences() {
        rejects("no required hierarchy") { it.remove("layerTree") }
        rejects("v8 cannot silently drop explicit hierarchy") { it.put("version", 8) }
        rejects("v9 cannot silently drop explicit hierarchy") { it.put("version", 9) }
        rejects("none of the leaf records is referenced") { it.put("layerTree", JSONArray()) }
        rejects("one orphan flat layer") { it.getJSONArray("layerTree").remove(1) }
        rejects("a missing flat record") { it.getJSONArray("layers").remove(3) }
        rejects("a flat record missing its ID") { it.getJSONArray("layers").getJSONObject(0).remove("layerId") }
        rejects("an ambiguous flat record ID") {
            it.getJSONArray("layers").getJSONObject(1).put("layerId", layerId(1))
        }
        rejects("an ambiguous group ID aliases a leaf") { outer(it).put("id", layerId(1)) }
        rejects("a repeated group ancestor creates a cyclic alias") {
            outer(it).getJSONArray("children").getJSONObject(2).put("id", groupId(1))
        }
        rejects("tree paint order conflicts with stored layer array") {
            val flat = it.getJSONArray("layers")
            val first = flat.getJSONObject(0)
            flat.put(0, flat.getJSONObject(1))
            flat.put(1, first)
        }
        rejects("a layer clips to itself") { outer(it).getJSONArray("children").getJSONObject(1).put("clippingBase", layerId(2)) }
        rejects("a layer clips to a forward ID") {
            outer(it).getJSONArray("children").getJSONObject(0).put("clippingBase", layerId(2))
        }
        rejects("a layer clips outside its sibling list") {
            outer(it).getJSONArray("children").getJSONObject(2).getJSONArray("children").getJSONObject(0)
                .put("clippingBase", layerId(1))
        }
    }

    @Test fun v10RejectsMalformedNodeShapeTypesCountsAndDepth() {
        rejects("fractional version") { it.put("version", 10.25) }
        rejects("coercible string version") { it.put("version", "10") }
        rejects("unknown node kind") { outer(it).put("kind", "folder") }
        rejects("a group cannot contain extra reference fields") { outer(it).put("parent", groupId(1)) }
        rejects("a leaf cannot contain children") {
            it.getJSONArray("layerTree").getJSONObject(1).put("children", JSONArray())
        }
        rejects("group name is required") { outer(it).remove("name") }
        rejects("a group requires an actual boolean lock") { outer(it).put("locked", "true") }
        rejects("opacity is checked before Float narrowing") { outer(it).put("opacity", 1.00000001) }
        rejects("children must be an array of typed nodes") { outer(it).put("children", JSONObject()) }
        rejects("group count overrun with otherwise valid unique IDs and leaves") {
            it.put("layerTree", rawLeaves().apply {
                for (index in 1..ProLayerTree.MAX_GROUPS + 1) put(rawGroup(index, JSONArray()))
            })
        }
        rejects("one level deeper than the model can represent") {
            var nodes = rawLeaves()
            for (index in 1..ProLayerTree.MAX_GROUP_DEPTH + 1) nodes = JSONArray().put(rawGroup(index, nodes))
            it.put("layerTree", nodes)
        }

        val raw = hierarchyPayload().toString()
        val duplicate = raw.replaceFirst("\"locked\":true", "\"locked\":true,\"locked\":false")
        assertNotEquals(raw, duplicate)
        assertNull("Duplicate fields leave the native hierarchy ambiguous", ProStore.decode(duplicate))
        val unreasonableDepth = "[".repeat(80) + "0" + "]".repeat(80)
        val tooDeep = raw.removeSuffix("}") + ",\"unexpected\":$unreasonableDepth}"
        assertNull("Untrusted raw JSON is bounded before the native tree decoder", ProStore.decode(tooDeep))
    }

    @Test fun v10PaintedMaskAndGroupedNativeHistoryAndResetSurviveFreshReaders() {
        val flat = flat(painted = true)
        val grouped = flat.copy(layerTree = hierarchy())
        val onWire = ProStore.encode(grouped)
        assertEquals(10, JSONObject(onWire).getInt("version"))
        assertEquals(grouped, ProStore.decode(onWire))
        rejects("v10 still verifies painted placement", painted = true) {
            it.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask").put("placement", "another-photo")
        }
        rejects("v10 still rejects fractional painted coverage", painted = true) {
            it.getJSONArray("layers").getJSONObject(0).getJSONObject("paintedMask")
                .getJSONArray("strokes").getJSONObject(0).put("target", 96.5)
        }
        val invalidReset = JSONObject(ProStore.encodeProject(flat, grouped).toString(Charsets.UTF_8))
        invalidReset.getJSONObject("resetDocument").getJSONArray("layerTree").remove(1)
        assertNull("A malformed grouped reset cannot silently become the current flat document",
            ProStore.decodeProject(invalidReset.toString()))

        val target = ProSaveTarget(workId = 2L)
        val native = NativeProState(ownerId = "hierarchy-fixture", document = grouped, documentEstablished = true,
            contentRevision = 11L, sourceRevision = 3L, selectedLayer = 3, saveTarget = target, nextWorkId = 3L,
            entry = flat, reset = grouped, baselines = mapOf(2L to ProWorkBaseline(flat, grouped)),
            history = ProHistory(undo = listOf(ProHistoryEntry(flat, grouped, 1, target)),
                redo = listOf(ProHistoryEntry(grouped, flat, 2, target))))
        val state = NativeWorkState("hierarchy-fixture", NativeWorkMode.PRO, regular = null, pro = native, link = null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-v10-codec-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = folder
        }
        try {
            val prepared = NativeWorkCodec(NativeWorkFiles(isolated)).encode(state)
            val reopened = NativeWorkCodec(NativeWorkFiles(isolated))
            assertEquals(state, reopened.decode(prepared.manifest))
            assertEquals(ProStore.SavedProject(grouped, grouped, prepared.manifest), reopened.linkedPro(prepared.manifest))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun v54RequiresAnActualHiddenGroupAndPreservesTheVisibleLegacyWire() {
        val locked = hierarchy()
        assertNull(locked.groupVisibility(groupId(1), false))
        val tree = requireNotNull(locked.lock(groupId(1), false))
        val original = flat(painted = true).withLayerTree(tree)
        val legacy = ProStore.encode(original)
        assertEquals(10, JSONObject(legacy).getInt("version"))
        assertFalse(outer(JSONObject(legacy)).has("visible"))
        assertEquals(legacy, ProStore.encode(requireNotNull(ProStore.decode(legacy))))
        val hidden = requireNotNull(tree.groupVisibility(groupId(1), false))
        assertNull(hidden.ungroup(groupId(1)))
        assertEquals(tree.paintOrder, hidden.paintOrder)
        assertEquals(tree.node(layerId(4)), hidden.node(layerId(4)))
        assertEquals(tree.node(groupId(2)), hidden.node(groupId(2)))
        val changed = original.withLayerTree(hidden)
        val wire = ProStore.encode(changed)
        assertEquals(54, JSONObject(wire).getInt("version"))
        assertEquals(false, outer(JSONObject(wire)).get("visible"))
        assertEquals(changed, ProStore.decode(wire))
        assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
        assertEquals(legacy, ProStore.encode(changed.withLayerTree(requireNotNull(hidden.groupVisibility(groupId(1), true)))))
        assertNull(ProStore.decode(JSONObject(wire).put("version", 53).toString()))
        assertNull(ProStore.decode(JSONObject(legacy).put("version", 54).toString()))
        for (invalid in listOf(true, "false", 0, JSONObject.NULL)) {
            val malformed = JSONObject(wire)
            outer(malformed).put("visible", invalid)
            assertNull(ProStore.decode(malformed.toString()))
        }
        val badLeaf = JSONObject(wire)
        outer(badLeaf).getJSONArray("children").getJSONObject(0).put("visible", false)
        assertNull(ProStore.decode(badLeaf.toString()))
    }

    private fun rejects(label: String, painted: Boolean = false, change: (JSONObject) -> Unit) {
        val wire = hierarchyPayload(painted)
        change(wire)
        assertNull(label, ProStore.decode(wire.toString()))
    }

    private fun hierarchyPayload(painted: Boolean = false): JSONObject {
        val tree = JSONArray("""
            [
              {"kind":"group","id":"${groupId(1)}","locked":true,"name":"Main group","opacity":0.625,"children":[
                {"kind":"layer","id":"${layerId(1)}","locked":false},
                {"kind":"layer","id":"${layerId(2)}","locked":true,"clippingBase":"${layerId(1)}"},
                {"kind":"group","id":"${groupId(2)}","locked":false,"name":"Nested group","opacity":0.375,"children":[
                  {"kind":"layer","id":"${layerId(3)}","locked":false}
                ]}
              ]},
              {"kind":"layer","id":"${layerId(4)}","locked":false,"clippingBase":"${groupId(1)}"}
            ]
        """.trimIndent())
        return JSONObject(ProStore.encode(flat(painted))).put("version", 10).put("layerTree", tree)
    }

    private fun hierarchy() = ProLayerTree(listOf(
        ProLayerNode.Group(groupId(1), "Main group", listOf(
            ProLayerNode.Layer(layerId(1)),
            ProLayerNode.Layer(layerId(2), locked = true, clippingBase = layerId(1)),
            ProLayerNode.Group(groupId(2), "Nested group", listOf(ProLayerNode.Layer(layerId(3))), opacity = .375f)
        ), locked = true, opacity = .625f),
        ProLayerNode.Layer(layerId(4), clippingBase = groupId(1))
    ))

    private fun flat(painted: Boolean = false): ProDocument = ProDocument((1..4).map { index ->
        val id = layerId(index)
        val layer = ProLayer("content://fixture/group-layer/$index", name = "Photo $index", layerId = id)
        if (!painted || index != 1) layer else {
            val size = ProPixelSize(320, 240)
            val placement = ProSourcePlacement("grouped-painted-source", .5f, .5f, 1f)
            val stroke = ProMaskStroke(listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .25f)), .125f, 96, .75f)
            layer.copy(aspect = size.aspect, sourceSize = size, sourcePlacement = placement,
                paintedMask = ProPaintedMask(MASK_ID, id, placement.id, ProMaskSourceRef(SHA, 312L, size),
                    ProMaskCoverage(listOf(stroke))))
        }
    })

    private fun outer(root: JSONObject) = root.getJSONArray("layerTree").getJSONObject(0)

    private fun rawLeaves() = JSONArray().apply {
        for (index in 1..4) put(JSONObject().put("kind", "layer").put("id", layerId(index)).put("locked", false))
    }

    private fun rawGroup(index: Int, children: JSONArray) = JSONObject().put("kind", "group")
        .put("id", groupId(index)).put("locked", false).put("name", "Group $index")
        .put("opacity", 1).put("children", children)

    private fun layerId(index: Int) = "10000000-0000-0000-0000-${index.toString().padStart(12, '0')}"
    private fun groupId(index: Int) = "20000000-0000-0000-0000-${index.toString().padStart(12, '0')}"

    private companion object {
        const val MASK_ID = "30000000-0000-0000-0000-000000000001"
        val SHA = "f".repeat(64)
    }
}
