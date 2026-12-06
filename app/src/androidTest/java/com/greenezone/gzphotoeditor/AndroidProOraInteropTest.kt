package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupCompositing
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProOraArchive
import com.greenezone.gzphotoeditor.editor.ProOraInterop
import com.greenezone.gzphotoeditor.editor.ProOraNode
import com.greenezone.gzphotoeditor.editor.ProOraRejected
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPsdNativeBridge
import com.greenezone.gzphotoeditor.editor.ProPsdRejected
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import com.greenezone.gzphotoeditor.editor.withLayerTree
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class AndroidProOraInteropTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val size = ProPixelSize(64, 64)
    private val photoId = "00000000-0000-4000-8000-000000000011"
    private val blueId = "00000000-0000-4000-8000-000000000012"
    private val yellowId = "00000000-0000-4000-8000-000000000013"
    private val groupId = "00000000-0000-4000-8000-000000000014"

    @Test
    fun nativeLayeredExportImportsVerifiedSourcesWithoutChangingOriginalAndMatchesPixels() {
        val owned = mutableListOf<Uri>()
        try {
            val originalBytes = opaque(Color.RED)
            val source = publish(owned, originalBytes)
            val photo = ProImageGeometry.recordImport(
                ProLayer(source.toString(), name = "Photo & shade", layerId = photoId), size
            )
            val blue = shape(blueId, "Blue patch", Color.BLUE)
            val hidden = shape(yellowId, "Hidden paint", Color.YELLOW)
                .copy(visible = false, opacity = .35f, blend = ProBlend.MULTIPLY)
            val group = ProLayerNode.Group(groupId, "Shade group", listOf(ProLayerNode.Layer(blueId)), opacity = .5f)
            val original = ProDocument(
                listOf(photo, blue, hidden), background = ProBackground.BLACK, canvasSize = size,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(photoId), group, ProLayerNode.Layer(yellowId, locked = true)))
            )
            val before = ProStore.encode(original)
            val expected = rendered(original)
            assertEquals(Color.RED, expected[8 * 64 + 8])
            val patch = expected[32 * 64 + 48]
            assertEquals(255, Color.alpha(patch))
            assertTrue(Color.red(patch) in 126..128)
            assertEquals(0, Color.green(patch))
            assertTrue(Color.blue(patch) in 127..129)

            val output = ProOraInterop.prepareExport(context, original, "Layered study", selectedLayerId = blueId)
            assertTrue(output.notes.any { it.recordId == blueId && it.detail.contains("geometry") })
            assertTrue(output.opaqueFiles.containsKey("metadata/gz-loss-report.txt"))
            val archive = ByteArrayOutputStream().also { ProOraArchive.write(output, it) }.toByteArray()
            assertArrayEquals(archive, ByteArrayOutputStream().also { ProOraArchive.write(output, it) }.toByteArray())
            assertEquals("Layered study", output.name)

            val reloaded = ProOraArchive.read(ByteArrayInputStream(archive))
            assertArrayEquals(expected, pixels(reloaded.merged.copyBytes()))
            assertEquals(size, reloaded.thumbnail.size)
            assertEquals(ProBackground.BLACK, (reloaded.roots.first() as ProOraNode.Layer).canvasBackground)
            assertEquals(listOf(photoId, groupId, yellowId), reloaded.roots.drop(1).map { it.id })
            val restoredGroup = reloaded.roots[2] as ProOraNode.Group
            assertEquals(.5f, restoredGroup.opacity, 0f)
            val restoredBlue = restoredGroup.children.single() as ProOraNode.Layer
            assertEquals(blueId, restoredBlue.id)
            assertTrue(restoredBlue.selected)
            assertEquals(40, restoredBlue.x)
            assertEquals(24, restoredBlue.y)
            assertEquals(ProPixelSize(16, 16), reloaded.images.getValue(restoredBlue.source).size)
            assertEquals(Color.BLUE, pixels(reloaded.images.getValue(restoredBlue.source).copyBytes())[0])
            val restoredHidden = reloaded.roots.last() as ProOraNode.Layer
            assertFalse(restoredHidden.visible)
            assertTrue(restoredHidden.locked)
            assertEquals(ProBlend.MULTIPLY, restoredHidden.blend)
            assertEquals(.35f, restoredHidden.opacity, 0f)

            val plan = ProOraInterop.prepareImport(reloaded)
            val published = plan.assets.associate { it.path to publish(owned, it.png.copyBytes()) }
            val imported = plan.materialize(context, published)
            assertEquals(blueId, plan.selectedLayerId)
            assertEquals(ProBackground.BLACK, imported.background)
            assertEquals(original.layerTree, imported.layerTree)
            assertEquals(listOf(photoId, blueId, yellowId), imported.layers.map { it.layerId })
            assertTrue(imported.layers.all { it.kind == ProLayerKind.IMAGE && it.sourcePlacement != null })
            assertEquals(.75f, imported.layers[1].x, 0f)
            assertEquals(.5f, imported.layers[1].y, 0f)
            assertEquals(.25f, imported.layers[1].scale, 0f)
            assertArrayEquals(expected, rendered(imported))
            val reopened = requireNotNull(ProStore.decode(ProStore.encode(imported)))
            assertEquals(imported, reopened)
            assertArrayEquals(expected, rendered(reopened))

            val failure = rejection { plan.materialize(context, published + (restoredBlue.source to source)) }
            assertTrue(failure.message.orEmpty().contains(restoredBlue.source))
            assertEquals(before, ProStore.encode(original))
            val originalAfter = checkNotNull(context.contentResolver.openInputStream(source)).use { it.readBytes() }
            assertArrayEquals(originalBytes, originalAfter)
        } finally {
            owned.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test
    fun automaticOraIsolationResolvesBeforeApplyingGroupOpacity() {
        val owned = mutableListOf<Uri>()
        try {
            val red = opaque(Color.RED)
            val blue = opaque(Color.BLUE, edge = 16)
            val nearOne = "0.999999999999999999"
            val xml = """<image version="0.0.5" name="Automatic groups" w="64" h="64">
                <stack>
                    <stack name="Nearly solid" isolation="auto" opacity="$nearOne">
                        <layer name="Blue right" src="data/blue.png" x="44" y="24" composite-op="svg:multiply"/>
                    </stack>
                    <stack name="Full strength" isolation="auto" opacity="1.0" composite-op="svg:screen">
                        <layer name="Blue middle" src="data/blue.png" x="24" y="24" composite-op="svg:multiply"/>
                    </stack>
                    <stack name="Half strength" isolation="auto" opacity="0.5">
                        <layer name="Blue left" src="data/blue.png" x="4" y="24" composite-op="svg:multiply"/>
                    </stack>
                    <layer name="Backdrop" src="data/red.png"/>
                </stack>
            </image>""".trimIndent()
            val assets = listOf("data/red.png" to red, "data/blue.png" to blue)
            val miniature = opaque(Color.RED, edge = 32)
            val sourceComposite = IntArray(64 * 64) { index ->
                if (index / 64 !in 24 until 40) Color.RED else when (index % 64) {
                    in 4 until 20 -> 0xff7f0080.toInt()
                    in 24 until 40 -> Color.BLACK
                    in 44 until 60 -> Color.BLUE
                    else -> Color.RED
                }
            }
            val merged = fixturePng(Bitmap.createBitmap(sourceComposite, 64, 64, Bitmap.Config.ARGB_8888))
            val raw = independentOraArchive(xml, assets, merged, miniature)
            val original = ProOraArchive.read(ByteArrayInputStream(raw))
            assertEquals("0.0.5", original.version)
            val rawGroups = original.roots.filterIsInstance<ProOraNode.Group>().associateBy { it.name }
            assertEquals(3, rawGroups.size)
            assertTrue(rawGroups.values.none { it.isolated })
            assertEquals(ProBlend.SCREEN, rawGroups.getValue("Full strength").blend)
            assertEquals(nearOne, rawGroups.getValue("Nearly solid").fractionalOpacityRoundedToOne)
            val rawRoundTrip = ByteArrayOutputStream().also { ProOraArchive.write(original, it) }.toByteArray()
            val roundTripped = ProOraArchive.read(ByteArrayInputStream(rawRoundTrip))
            assertEquals("0.0.5", roundTripped.version)
            assertEquals(original.roots, roundTripped.roots)
            assertArrayEquals(blue, roundTripped.images.getValue("data/blue.png").copyBytes())

            val plan = ProOraInterop.prepareImport(roundTripped)
            val fullRecord = rawGroups.getValue("Full strength")
            assertEquals(original.roots, plan.original.roots)
            assertTrue(plan.notes.any {
                it.recordId == fullRecord.id && it.detail.contains("svg:screen") &&
                    it.detail.contains("original archive")
            })
            val published = plan.assets.associate { it.path to publish(owned, it.png.copyBytes()) }
            val imported = plan.materialize(context, published)
            val tree = requireNotNull(imported.layerTree)
            val groups = tree.roots.filterIsInstance<ProLayerNode.Group>().associateBy { it.name }
            val half = groups.getValue("Half strength")
            val full = groups.getValue("Full strength")
            val near = groups.getValue("Nearly solid")
            assertEquals(ProGroupCompositing.ISOLATED, half.compositing)
            assertEquals(0.5f, half.opacity, 0f)
            assertEquals(ProGroupCompositing.PASS_THROUGH, full.compositing)
            assertEquals(ProGroupCompositing.ISOLATED, near.compositing)
            assertEquals(1f, near.opacity, 0f)
            assertEquals(rawGroups.values.map { it.id }.toSet(), groups.values.map { it.id }.toSet())
            for (group in groups.values) {
                val childId = (group.children.single() as ProLayerNode.Layer).id
                assertEquals(ProBlend.MULTIPLY, imported.layers.single { it.layerId == childId }.blend)
            }

            // Blue Multiply on a transparent isolated backdrop stays blue. Composited over red at
            // half opacity it is half red/blue; on the shared red backdrop full auto produces black.
            val expected = rendered(imported)
            assertEquals(Color.RED, expected[32 * 64 + 2])
            val tint = expected[32 * 64 + 12]
            assertEquals(255, Color.alpha(tint))
            assertTrue(Color.red(tint) in 126..128)
            assertEquals(0, Color.green(tint))
            assertTrue(Color.blue(tint) in 127..129)
            assertEquals(Color.BLACK, expected[32 * 64 + 32])
            assertEquals(Color.BLUE, expected[32 * 64 + 52])
            val reopened = requireNotNull(ProStore.decode(ProStore.encode(imported)))
            assertEquals(imported, reopened)
            assertArrayEquals(expected, rendered(reopened))
            val exported = ProOraInterop.prepareExport(context, reopened, "Reopened groups")
            val wire = ByteArrayOutputStream().also { ProOraArchive.write(exported, it) }.toByteArray()
            val readback = ProOraArchive.read(ByteArrayInputStream(wire))
            assertEquals("0.0.6", readback.version)
            assertArrayEquals(expected, pixels(readback.merged.copyBytes()))
            val exportedGroups = readback.roots.filterIsInstance<ProOraNode.Group>().associateBy { it.id }
            assertTrue(exportedGroups.getValue(half.id).isolated)
            assertEquals(.5f, exportedGroups.getValue(half.id).opacity, 0f)
            assertFalse(exportedGroups.getValue(full.id).isolated)
            assertEquals(ProBlend.NORMAL, exportedGroups.getValue(full.id).blend)
            assertTrue(exportedGroups.getValue(near.id).isolated)
            val exportPlan = ProOraInterop.prepareImport(readback)
            val reimported = exportPlan.materialize(context,
                exportPlan.assets.associate { it.path to publish(owned, it.png.copyBytes()) })
            assertArrayEquals(expected, rendered(reimported))

            fun readFixture(stack: String) =
                ProOraArchive.read(ByteArrayInputStream(independentOraArchive(stack, assets, merged, miniature)))

            val modernXml = xml.replace("version=\"0.0.5\"", "version=\"0.0.6\"")
            val modernArchive = readFixture(modernXml)
            assertEquals("0.0.6", modernArchive.version)
            val modernWire = ByteArrayOutputStream().also { ProOraArchive.write(modernArchive, it) }.toByteArray()
            val modernReadback = ProOraArchive.read(ByteArrayInputStream(modernWire))
            assertEquals("0.0.6", modernReadback.version)
            assertEquals(original.roots, modernReadback.roots)
            val modernRefusal = rejection { ProOraInterop.prepareImport(modernReadback) }
            assertEquals(half.id, modernRefusal.recordId)
            assertTrue(modernRefusal.message.orEmpty().contains("inherited opacity"))

            val modernNearOnly = modernXml.replace("name=\"Half strength\" isolation=\"auto\"",
                "name=\"Half strength\" isolation=\"isolate\"")
            val nearRefusal = rejection { ProOraInterop.prepareImport(readFixture(modernNearOnly)) }
            assertEquals(near.id, nearRefusal.recordId)
            assertTrue(nearRefusal.message.orEmpty().contains("inherited opacity"))
            val modernSupported = modernNearOnly.replace("name=\"Nearly solid\" isolation=\"auto\"",
                "name=\"Nearly solid\" isolation=\"isolate\"")
            val modernPlan = ProOraInterop.prepareImport(readFixture(modernSupported))
            assertTrue(modernPlan.notes.any { it.recordId == full.id && it.detail.contains("svg:screen") })
            assertArrayEquals(expected, rendered(modernPlan.materialize(context, published)))
            val isolatedFull = modernSupported.replace("name=\"Full strength\" isolation=\"auto\"",
                "name=\"Full strength\" isolation=\"isolate\"")
            val isolatedRefusal = rejection { ProOraInterop.prepareImport(readFixture(isolatedFull)) }
            assertEquals(full.id, isolatedRefusal.recordId)
            assertTrue(isolatedRefusal.message.orEmpty().contains("composite operation"))

            val invalidOpacity = rejection { readFixture(modernXml.replace(nearOne, "1.0000000001")) }
            assertEquals(near.id, invalidOpacity.recordId)
            assertTrue(invalidOpacity.message.orEmpty().contains("group opacity is invalid"))

            val versionFour = readFixture(xml.replace("version=\"0.0.5\"", "version=\"0.0.4\""))
            assertEquals("0.0.4", ProOraInterop.prepareImport(versionFour).original.version)
            val versionThree = readFixture(xml.replace("version=\"0.0.5\"", "version=\"0.0.3\""))
            val earlyRefusal = rejection { ProOraInterop.prepareImport(versionThree) }
            assertEquals(half.id, earlyRefusal.recordId)
            assertTrue(earlyRefusal.message.orEmpty().contains("inherited opacity"))

            val unsupported = xml.replace("""name="Half strength" isolation""",
                """name="Half strength" composite-op="svg:screen" isolation""")
            val refusal = rejection { ProOraInterop.prepareImport(readFixture(unsupported)) }
            assertEquals(half.id, refusal.recordId)
            assertTrue(refusal.message.orEmpty().contains("composite operation"))
        } finally {
            owned.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test
    fun partialPassThroughAndAdjustmentRejectWithTheirExactUnsupportedRecord() {
        val blue = shape(blueId, "Blue", Color.BLUE)
        val passThrough = ProLayerNode.Group(
            groupId, "Partial pass-through", listOf(ProLayerNode.Layer(blueId)), opacity = .5f,
            compositing = ProGroupCompositing.PASS_THROUGH
        )
        val layerTree = ProLayerTree(listOf(passThrough))
        val project = ProDocument(listOf(blue), canvasSize = size, layerTree = layerTree)
        val groupFailure = rejection { ProOraInterop.prepareExport(context, project, "Group") }
        assertEquals(groupId, groupFailure.recordId)
        assertTrue(groupFailure.message.orEmpty().contains("pass-through"))

        val grade = ProLayer("", name = "Grade", kind = ProLayerKind.ADJUSTMENT, layerId = blueId)
        val gradeFailure = rejection { ProOraInterop.prepareExport(context,
            ProDocument(listOf(grade), canvasSize = size), "Adjustment") }
        assertEquals(blueId, gradeFailure.recordId)
        assertTrue(gradeFailure.message.orEmpty().contains("backdrop"))
    }

    @Test
    fun hiddenNativeGroupRoundTripsThroughOpenRasterAndFailsBeforeUnsupportedPsdPreparation() {
        val owned = mutableListOf<Uri>()
        try {
            val red = shape(photoId, "Red backdrop", Color.RED)
            val blue = shape(blueId, "Visible child", Color.BLUE)
            val group = ProLayerNode.Group(groupId, "Hidden group", listOf(ProLayerNode.Layer(blueId)), visible = false)
            val project = ProDocument(listOf(red, blue), background = ProBackground.TRANSPARENT, canvasSize = size,
                layerTree = ProLayerTree(listOf(ProLayerNode.Layer(photoId), group)))
            val expected = rendered(project)
            assertEquals(Color.RED, expected[32 * 64 + 48])
            assertEquals(0, expected[32 * 64 + 8])
            val lockedTree = ProLayerTree(listOf(ProLayerNode.Layer(photoId), group.copy(locked = true)))
            val refusal = assertThrows(ProPsdRejected::class.java) {
                ProPsdNativeBridge.prepareExport(context, project.withLayerTree(lockedTree), "Locked group PSD")
            }
            assertTrue(refusal.message.orEmpty().contains("hidden group", ignoreCase = true))
            assertTrue(refusal.message.orEmpty().contains("no group lock"))
            val transfer = ProOraInterop.prepareExport(context, project, "Hidden group ORA")
            val archive = ByteArrayOutputStream().also { ProOraArchive.write(transfer, it) }.toByteArray()
            val reloaded = ProOraArchive.read(ByteArrayInputStream(archive))
            val groupRecord = reloaded.roots.last() as ProOraNode.Group
            assertFalse(groupRecord.visible)
            assertTrue((groupRecord.children.single() as ProOraNode.Layer).visible)
            assertArrayEquals(expected, pixels(reloaded.merged.copyBytes()))
            val plan = ProOraInterop.prepareImport(reloaded)
            val imported = plan.materialize(context,
                plan.assets.associate { it.path to publish(owned, it.png.copyBytes()) })
            assertEquals(project.layerTree, imported.layerTree)
            assertArrayEquals(expected, rendered(imported))
            val restoredTree = requireNotNull(imported.layerTree?.groupVisibility(groupId, true))
            val shown = imported.withLayerTree(restoredTree)
            assertEquals(Color.BLUE, rendered(shown)[32 * 64 + 48])
            assertTrue(imported.layers[1].visible)
        } finally {
            owned.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    private fun shape(id: String, name: String, color: Int) = ProLayer(
        uri = "", name = name, kind = ProLayerKind.SHAPE, layerId = id, x = .75f, y = .5f,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(x = .75f, y = .5f, width = .25f, height = .25f, color = color, filled = true)
        )))
    )

    private fun rendered(project: ProDocument): IntArray {
        val bitmap = ProRaster.renderBoundSources(context, project, 64, 64, preview = false)
        return try { pixels(bitmap) } finally { bitmap.recycle() }
    }

    private fun pixels(bytes: ByteArray): IntArray {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        return try { pixels(bitmap) } finally { bitmap.recycle() }
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun opaque(color: Int, edge: Int = 64): ByteArray =
        fixturePng(Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })

    private fun fixturePng(bitmap: Bitmap): ByteArray = try {
        ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
    } finally { bitmap.recycle() }

    private fun publish(owned: MutableList<Uri>, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-openraster-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun rejection(block: () -> Unit): ProOraRejected = try {
        block()
        throw AssertionError("The unsupported OpenRaster operation was accepted.")
    } catch (error: ProOraRejected) {
        assertNotNull(error.message)
        error
    }
}
