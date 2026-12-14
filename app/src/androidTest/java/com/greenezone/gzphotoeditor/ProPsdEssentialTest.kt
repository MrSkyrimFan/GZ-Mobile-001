package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPsdEssentialTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val canvas = ProPixelSize(32, 32)
    private val planeSize = ProPixelSize(16, 16)
    private var lastAction = "fixture setup"
    private var stateDescription: () -> String = { "no mounted work" }

    @Test
    fun validVectorMaskRefusalKeepsDirtyWorkAndRecoversThroughNamedLayeredExport() {
        val suffix = System.nanoTime().toString().takeLast(8)
        val priorName = "Vector prior " + suffix
        val savedName = "Vector recovery " + suffix
        assertTrue(priorName.length <= 28 && savedName.length <= 28)
        lastAction = "independent complete vector-mask input read"
        val goodBytes = external(vector = false)
        val vectorBytes = external(vector = true)
        val supported = inspect(goodBytes)
        val essential = inspect(vectorBytes)
        assertResources(listOf(selection(97)), supported.resources)
        assertResources(listOf(selection(97)), essential.resources)
        assertTrue(supported.layers.all { it.vectorMask == null })
        assertEquals(1, essential.layers.count { it.vectorMask != null })
        assertEquals(97, essential.layers.first().id)
        val vector = requireNotNull(essential.layers.first().vectorMask)
        assertEquals(3, vector.version)
        assertEquals(0, vector.flags)
        assertEquals(0, vector.initialFill)
        assertEquals(listOf(Point(4.0, 12.0), Point(12.0, 12.0),
            Point(12.0, 20.0), Point(4.0, 20.0)), vector.anchors)
        var covered = 0
        for (y in 8 until 24) for (x in 0 until 16) {
            val actual = vector.covers(x + .5, y + .5)
            assertEquals("Independent mask coverage at " + x + "," + y,
                x in 4 until 12 && y in 12 until 20, actual)
            if (actual) covered++
        }
        assertEquals(64, covered)
        assertFalse(vector.covers(1.5, 16.5))
        assertTrue(vector.covers(8.5, 16.5))
        assertFalse(vector.covers(14.5, 16.5))
        assertRaster(supported, 255, matte = false)
        assertRaster(essential, 255, matte = false, vector = vector)
        // Both the full record and its nontrivial appearance are decoded before any product import.
        val owned = mutableListOf<Uri>()
        val adoptedFolders = mutableSetOf<String>()
        val ownedExports = mutableSetOf<String>()
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val live = mutableStateOf(ProDocument())
        val session = mutableStateOf(ProWorkspaceSession())
        val journal = PendingExportJournal(context.filesDir)
        var composed = false
        try {
            assertNull(journal.read(ExportWorkspace.PRO))
            val red = media(owned, "prior-red.png", "image/png", solidPng(Color.RED))
            val blue = media(owned, "prior-blue.png", "image/png", solidPng(Color.BLUE))
            val originals = listOf(red, blue).associateWith(::read)
            val base = ProDocument(listOf(
                priorPhoto(1, "Prior red", red, .25f), priorPhoto(2, "Prior blue", blue, .75f)
            ), background = ProBackground.TRANSPARENT, canvasSize = canvas)
            assertTrue(ProStore.save(context, priorName, base))
            val prior = requireNotNull(ProStore.loadNamed(context, priorName))
            assertEquals(priorName, prior.project.name)
            val target = ProSaveTarget(workId = 7, name = priorName, savedRef = prior.project)
            val dirty = base.copy(layers = listOf(base.layers[0].copy(opacity = .75f), base.layers[1]))
            val later = base.copy(layers = listOf(base.layers[0].copy(opacity = .5f), base.layers[1]))
            val seededHistory = ProHistory(
                undo = listOf(ProHistoryEntry(base, resetDocument = base, selectedLayer = 1, saveTarget = target)),
                redo = listOf(ProHistoryEntry(later, resetDocument = base, selectedLayer = 1, saveTarget = target))
            )
            live.value = dirty
            session.value = ProWorkspaceSession(documentEstablished = true, selectedLayer = 1,
                history = seededHistory, resetDocument = base, entryDocument = base, saveTarget = target,
                nextWorkId = 8, contentRevision = 4, sourceRevision = 2)
            val source = media(owned, "supported.psd", ProPsdCodec.MIME, goodBytes)
            val unsupported = media(owned, "vector-mask.psd", ProPsdCodec.MIME, vectorBytes)
            val initialOutput = byteArrayOf(23, 29, 31)
            val output = media(owned, "recovered.psd", ProPsdCodec.MIME, initialOutput)
            val picker = FixturePicker(unsupported, output) {
                journal.read(ExportWorkspace.PRO)?.id?.let(ownedExports::add)
            }
            stateDescription = {
                "layers=" + live.value.layers.map { it.name } +
                    ", selected=" + session.value.selectedLayer +
                    ", undo=" + session.value.history.undo.size +
                    ", redo=" + session.value.history.redo.size +
                    ", target=" + session.value.saveTarget.name +
                    ", imports=" + picker.imports + ", destinations=" + picker.destinations
            }
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(
                                document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {},
                                session = session.value, onSession = { session.value = it }
                            )
                        }
                    }
                }
            }
            composed = true
            awaitWorkspace()
            val protected = rule.runOnIdle { session.value }
            assertEquals(seededHistory, protected.history)
            assertEquals(1, protected.selectedLayer)
            fun assertOriginals() {
                assertEquals(prior, ProStore.loadNamed(context, priorName))
                originals.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
                assertArrayEquals(goodBytes, read(source))
                assertArrayEquals(vectorBytes, read(unsupported))
            }
            // The real dirty departure flow must refuse the essential record before adopting anything.
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            val refusal = "Layer " + RED + " contains unsupported PSD record vmsk. Current work kept."
            waitText(refusal)
            rule.onNodeWithText(refusal, substring = false).assertIsDisplayed()
            awaitWorkspace()
            rule.runOnIdle {
                assertEquals(dirty, live.value)
                assertEquals(protected, session.value)
                assertEquals(1, picker.imports)
                assertEquals(0, picker.destinations)
            }
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(initialOutput, read(output))
            assertOriginals()

            rule.runOnIdle { picker.input = source }
            option("Import PSD…")
            waitText("Unsaved Pro changes")
            tapText("Discard")
            waitText("PSD import details")
            val imported = rule.runOnIdle { live.value }
            assertEquals(listOf(RED_ID, BLUE_ID), imported.layers.map { it.layerId })
            assertEquals(listOf(RED, BLUE), imported.layers.map { it.name })
            assertEquals(canvas, imported.canvasSize)
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            assertEquals(2, picker.imports)
            val sources = imported.layers.map { Uri.parse(it.uri) }
            for (uri in sources) {
                assertTrue(ProOraSourceStore.requireSource(context, uri))
                adoptedFolders += uri.pathSegments[1]
            }
            assertEquals(1, adoptedFolders.size)
            // Supported import details is post-adoption and Done-only; it is not a reversible preview.
            tapText("Done")
            awaitWorkspace()
            val frozen = sources.associateWith(::read)
            for ((index, uri) in sources.withIndex()) {
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(frozen.getValue(uri), 0, frozen.getValue(uri).size))
                try {
                    assertEquals(16, bitmap.width)
                    assertEquals(16, bitmap.height)
                    for (y in 0 until 16) for (x in 0 until 16) {
                        assertEquals(if (index == 0) Color.RED else Color.BLUE, bitmap.getPixel(x, y))
                    }
                } finally { bitmap.recycle() }
            }
            assertOriginals()
            rule.selectProLayer(RED)
            rule.openProTool("Blend")
            val beforeEdit = rule.runOnIdle { session.value }
            lastAction = "edit imported red layer opacity to 50 percent"
            rule.onNodeWithTag("pro-layer-opacity").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(.5f)) }
            val edited = imported.copy(layers = listOf(imported.layers[0].copy(opacity = .5f), imported.layers[1]))
            await("opacity edit commits once") {
                live.value == edited && session.value.history.undo.size == beforeEdit.history.undo.size + 1
            }
            rule.runOnIdle {
                assertEquals(imported, session.value.history.undo.last().document)
                assertTrue(session.value.history.redo.isEmpty())
                assertEquals(beforeEdit.contentRevision + 1, session.value.contentRevision)
                assertEquals(beforeEdit.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeEdit.saveTarget, session.value.saveTarget)
                assertEquals(0, session.value.selectedLayer)
            }
            history("Undo")
            await("Undo restores imported layer opacity") { live.value == imported && session.value.history.redo.isNotEmpty() }
            history("Redo")
            await("Redo restores edited layer opacity") { live.value == edited && session.value.history.redo.isEmpty() }
            assertEquals(imported.layers[1], rule.runOnIdle { live.value.layers[1] })

            option("Save project as…")
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.assertIsDisplayed().assertIsEnabled().performTextReplacement(savedName)
            field.assertTextContains(savedName, substring = false)
            lastAction = "save named recovered project " + savedName
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            await("saved target acknowledges exact entered name") { session.value.saveTarget.savedRef?.name == savedName }
            val saved = requireNotNull(ProStore.loadNamed(context, savedName))
            assertEquals(savedName, saved.project.name)
            assertEquals(saved.project, rule.runOnIdle { session.value.saveTarget.savedRef })
            assertEquals(edited, saved.content.document)

            val previousOwner = rule.runOnIdle { session.value.ownerId }
            lastAction = "retire live import state and create fresh keyed composition"
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            awaitWorkspace()
            option("Open project…")
            waitText(savedName)
            tapText(savedName, scroll = true)
            await("named Open restores edited document and exact target") {
                live.value == edited && session.value.saveTarget.savedRef == saved.project
            }
            awaitWorkspace()
            assertNotEquals(previousOwner, rule.runOnIdle { session.value.ownerId })
            assertEquals(0, rule.runOnIdle { session.value.selectedLayer })
            val beforeOutput = rule.runOnIdle { session.value }

            option("Export PSD…")
            waitText("Export PSD")
            tapText("Cancel")
            awaitWorkspace()
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput, session.value)
                assertEquals(0, picker.destinations)
            }
            assertNull(journal.read(ExportWorkspace.PRO))
            assertArrayEquals(initialOutput, read(output))
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()

            option("Export PSD…")
            waitText("Export PSD")
            tapText("Choose destination…")
            waitText("PSD document exported.", substring = true)
            await("PSD publication is complete") { journal.read(ExportWorkspace.PRO) == null }
            lastAction = "independent recovered PSD layer, selection and composite readback"
            val raw = inspect(read(output))
            val selected = raw.layers.single { it.nativeId == RED_ID }.id
            assertResources(listOf(
                RawResource(1039, byteArrayOf(), PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)),
                selection(selected)
            ), raw.resources)
            assertRaster(raw, 128, matte = true)
            assertTrue(raw.layers.all { it.vectorMask == null })
            assertResources(listOf(selection(97)), inspect(read(source)).resources)
            val retainedEssential = inspect(read(unsupported))
            assertRaster(retainedEssential, 255, matte = false,
                vector = requireNotNull(retainedEssential.layers.first().vectorMask))
            assertEquals(1, picker.destinations)
            rule.runOnIdle {
                assertEquals(edited, live.value)
                assertEquals(beforeOutput.history, session.value.history)
                assertEquals(beforeOutput.selectedLayer, session.value.selectedLayer)
                assertEquals(beforeOutput.contentRevision, session.value.contentRevision)
                assertEquals(beforeOutput.sourceRevision, session.value.sourceRevision)
                assertEquals(beforeOutput.saveTarget, session.value.saveTarget)
            }
            assertEquals(saved, ProStore.loadNamed(context, savedName))
            frozen.forEach { (uri, bytes) -> assertArrayEquals(bytes, read(uri)) }
            assertOriginals()
        } finally {
            live.value.layers.filter { it.layerId in setOf(RED_ID, BLUE_ID) }.forEach { layer ->
                val uri = Uri.parse(layer.uri)
                if (runCatching { ProOraSourceStore.requireSource(context, uri) }.getOrDefault(false)) {
                    adoptedFolders += uri.pathSegments[1]
                }
            }
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, savedName)
            ProStore.delete(context, priorName)
            journal.read(ExportWorkspace.PRO)?.takeIf { it.id in ownedExports }?.let {
                ProOraPreparedExport.decode(it)?.stage?.let(ProOraExportTransfer(context)::discard)
                journal.discard(it)
            }
            adoptedFolders.forEach(::removeOwnedFolder)
            owned.forEach { resolver.delete(it, null, null) }
            stateDescription = { "fixture retired" }
        }
    }

    private data class RawResource(val id: Int, val name: ByteArray, val payload: ByteArray)
    private data class RawLayer(
        val id: Int, val nativeId: String?, val name: String, val bounds: List<Int>, val opacity: Int,
        val lengths: Map<Int, Int>, val planes: Map<Int, ByteArray>, val vectorMask: VectorMask? = null
    )
    private data class RawPsd(
        val resources: List<RawResource>, val layers: List<RawLayer>, val composite: Map<Int, ByteArray>
    )

    private data class Point(val x: Double, val y: Double)

    private data class VectorMask(
        val version: Int, val flags: Int, val initialFill: Int, val anchors: List<Point>
    ) {
        /** Even-odd ray crossing; the independently decoded controls were checked to be straight. */
        fun covers(x: Double, y: Double): Boolean {
            check(version == 3 && flags == 0 && initialFill == 0)
            var inside = false
            var previous = anchors.last()
            for (next in anchors) {
                if ((next.y > y) != (previous.y > y) &&
                    x < (previous.x - next.x) * (y - next.y) / (previous.y - next.y) + next.x) {
                    inside = !inside
                }
                previous = next
            }
            return inside
        }
    }

    /**
     * Literal Adobe vmsk: version 3, active linked/uninverted flags, 26-byte path records.
     * Path fill rule 6, initial fill 8, closed length 0, unlinked knots 2; points are Y,X Q8.24.
     * https://www.adobe.com/devnet-apps/photoshop/fileformatashtml/ (Vector mask / Path resource)
     * The 190-byte payload contains exactly seven records after its eight-byte header.
     */
    private fun rectangularVectorMask(): ByteArray = data {
        writeInt(3); writeInt(0)
        writeShort(6); write(ByteArray(24))
        writeShort(8); writeShort(0); write(ByteArray(22))
        writeShort(0); writeShort(4); write(ByteArray(22))
        // Normalized to the whole 32x32 canvas, not the 16x16 layer rectangle.
        for ((xEighths, yEighths) in listOf(1 to 3, 3 to 3, 3 to 5, 1 to 5)) {
            writeShort(2)
            repeat(3) {
                writeInt(yEighths * 0x00200000)
                writeInt(xEighths * 0x00200000)
            }
        }
    }

    /** Decode every field and every control, independently of ProPsdCodec and the literal writer. */
    private fun readVectorMask(bytes: ByteArray): VectorMask {
        check(bytes.size == 190) { "Complete vmsk header and seven path records required" }
        val input = ByteBuffer.wrap(bytes)
        fun zeroes(count: Int) { repeat(count) { check(input.get() == 0.toByte()) } }
        fun point(): Point {
            val y = input.int.toDouble() / 16_777_216.0 * 32.0
            val x = input.int.toDouble() / 16_777_216.0 * 32.0
            check(x in 0.0..32.0 && y in 0.0..32.0)
            return Point(x, y)
        }
        val version = input.int
        val flags = input.int
        check(version == 3 && flags == 0) { "Vector mask must be active, linked and uninverted" }
        check(input.short.toInt() == 6); zeroes(24)
        check(input.short.toInt() == 8)
        val initialFill = input.short.toInt()
        check(initialFill == 0); zeroes(22)
        check(input.short.toInt() == 0)
        val count = input.short.toInt()
        check(count == 4); zeroes(22)
        val anchors = List(count) {
            check(input.short.toInt() == 2) { "Closed unlinked knot required" }
            val incoming = point()
            val anchor = point()
            val outgoing = point()
            check(incoming == anchor && outgoing == anchor) { "Each edge must be a straight segment" }
            anchor
        }
        check(!input.hasRemaining()) { "Unconsumed vector-mask bytes" }
        check(anchors.distinct().size == 4)
        return VectorMask(version, flags, initialFill, anchors)
    }

    private fun selection(id: Int) = RawResource(1069, byteArrayOf(), data { writeShort(1); writeInt(id) })

    private fun assertResources(expected: List<RawResource>, actual: List<RawResource>) {
        assertEquals(expected.map { it.id }, actual.map { it.id })
        for ((left, right) in expected.zip(actual)) {
            assertArrayEquals("Resource name " + left.id, left.name, right.name)
            assertArrayEquals("Resource payload " + left.id, left.payload, right.payload)
        }
    }

    /** Literal PSD framing, opaque straight RGBA layer planes and a mask-consistent merged preview. */
    private fun external(vector: Boolean): ByteArray {
        val records = data {
            writeShort(-2)
            for (index in 0..1) {
                writeInt(8); writeInt(index * 16); writeInt(24); writeInt(index * 16 + 16)
                writeShort(4)
                for (id in listOf(0, 1, 2, -1)) { writeShort(id); writeInt(258) }
                writeBytes("8BIMnorm")
                writeByte(255); writeByte(0); writeByte(8); writeByte(0)
                val extra = data {
                    writeInt(0); writeInt(0)
                    val name = (if (index == 0) RED else BLUE).toByteArray(Charsets.US_ASCII)
                    writeByte(name.size); write(name)
                    repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
                    tag("lyid", data { writeInt(97 + index) })
                    tag("GZid", (if (index == 0) RED_ID else BLUE_ID).toByteArray(Charsets.US_ASCII))
                    if (vector && index == 0) tag("vmsk", rectangularVectorMask())
                }
                writeInt(extra.size); write(extra)
            }
            for (index in 0..1) for (channel in listOf(0, 1, 2, -1)) {
                writeShort(0)
                write(ByteArray(256) { (if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0).toByte() })
            }
        }.let { if (it.size % 2 == 0) it else it + byteArrayOf(0) }
        val resourceBytes = data {
            for (resource in listOf(selection(97))) {
                writeBytes("8BIM"); writeShort(resource.id)
                writeByte(resource.name.size); write(resource.name)
                if ((resource.name.size + 1) % 2 != 0) writeByte(0)
                writeInt(resource.payload.size); write(resource.payload)
                if (resource.payload.size % 2 != 0) writeByte(0)
            }
        }
        return data {
            writeBytes("8BPS"); writeShort(1); write(ByteArray(6)); writeShort(4)
            writeInt(32); writeInt(32); writeShort(8); writeShort(3)
            writeInt(0); writeInt(resourceBytes.size); write(resourceBytes)
            writeInt(records.size + 8); writeInt(records.size); write(records); writeInt(0)
            writeShort(0)
            for (channel in listOf(0, 1, 2, -1)) repeat(1024) { index ->
                val x = index % 32
                val y = index / 32
                val red = x < 16 && y in 8..23 && (!vector || (x in 4..11 && y in 12..19))
                val blue = x >= 16 && y in 8..23
                val value = when {
                    channel == -1 && (red || blue) -> 255
                    channel == 0 && red -> 255
                    channel == 2 && blue -> 255
                    else -> 0
                }
                writeByte(value)
            }
        }
    }

    private fun DataOutputStream.tag(name: String, payload: ByteArray) {
        writeBytes("8BIM"); writeBytes(name); writeInt(payload.size); write(payload)
        if (payload.size % 2 != 0) writeByte(0)
    }

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(write) }.toByteArray()

    /** Read resource framing and actual writer channels without the product's PSD reader. */
    private fun inspect(bytes: ByteArray): RawPsd {
        val input = ByteBuffer.wrap(bytes)
        fun take(count: Int): ByteArray {
            check(count in 0..input.remaining())
            return ByteArray(count).also { input.get(it) }
        }
        fun skip(count: Int) { take(count) }
        fun code(): String = take(4).toString(Charsets.US_ASCII)
        fun u8(): Int = input.get().toInt() and 255
        check(code() == "8BPS" && input.short.toInt() == 1)
        check(take(6).all { it == 0.toByte() })
        val compositeChannels = input.short.toInt()
        check(compositeChannels in 3..4)
        check(input.int == 32 && input.int == 32)
        check(input.short.toInt() == 8 && input.short.toInt() == 3)
        skip(input.int)
        val resourceEnd = input.int.let { input.position() + it }
        val resources = mutableListOf<RawResource>()
        while (input.position() < resourceEnd) {
            check(code() == "8BIM")
            val id = input.short.toInt() and 65535
            val nameSize = u8()
            val name = take(nameSize)
            if ((nameSize + 1) % 2 != 0) check(u8() == 0)
            val payload = take(input.int)
            if (payload.size % 2 != 0) check(u8() == 0)
            resources += RawResource(id, name, payload)
        }
        check(input.position() == resourceEnd)
        val outerEnd = input.int.let { input.position() + it }
        val infoEnd = input.int.let { input.position() + it }
        check(kotlin.math.abs(input.short.toInt()) == 2)
        val headers = List(2) {
            val bounds = List(4) { input.int }
            check(input.short.toInt() == 4)
            val lengths = linkedMapOf<Int, Int>()
            repeat(4) { check(lengths.put(input.short.toInt(), input.int) == null) }
            check(code() == "8BIM" && code() == "norm")
            val opacity = u8()
            check(u8() == 0 && u8() == 8 && u8() == 0)
            val extraEnd = input.int.let { input.position() + it }
            check(input.int == 0)
            skip(input.int)
            val nameSize = u8()
            val name = take(nameSize).toString(Charsets.US_ASCII)
            skip((4 - (nameSize + 1) % 4) % 4)
            var id = 0
            var nativeId: String? = null
            var vectorMask: VectorMask? = null
            val keys = mutableSetOf<String>()
            while (input.position() < extraEnd) {
                check(code() == "8BIM")
                val key = code()
                check(keys.add(key))
                val payload = take(input.int)
                when (key) {
                    "lyid" -> { check(payload.size == 4); id = ByteBuffer.wrap(payload).int }
                    "GZid" -> nativeId = payload.toString(Charsets.US_ASCII)
                    "luni" -> {
                        val unicode = ByteBuffer.wrap(payload)
                        val count = unicode.int
                        check(count == name.length && unicode.remaining() == count * 2 + 2)
                        val chars = ByteArray(count * 2).also { unicode.get(it) }
                        check(chars.toString(Charsets.UTF_16BE) == name && unicode.short.toInt() == 0)
                        check(!unicode.hasRemaining())
                    }
                    "vmsk" -> vectorMask = readVectorMask(payload)
                    else -> error("Unexpected independent layer record " + key)
                }
                if (payload.size % 2 != 0) skip(1)
            }
            check(input.position() == extraEnd && id > 0)
            RawLayer(id, nativeId, name, bounds, opacity, lengths, emptyMap(), vectorMask)
        }
        val layers = headers.map { header ->
            val planes = linkedMapOf<Int, ByteArray>()
            for ((channel, length) in header.lengths) {
                check(length == 258 && input.short.toInt() == 0)
                planes[channel] = take(256)
            }
            header.copy(planes = planes)
        }
        check(input.position() <= infoEnd)
        check(take(infoEnd - input.position()).all { it == 0.toByte() })
        check(input.int == 0)
        check(input.position() == outerEnd && input.short.toInt() == 0)
        val composite = (if (compositeChannels == 4) listOf(0, 1, 2, -1) else listOf(0, 1, 2))
            .associateWith { take(1024) }
        check(!input.hasRemaining())
        return RawPsd(resources, layers, composite)
    }

    private fun assertRaster(raw: RawPsd, redOpacity: Int, matte: Boolean, vector: VectorMask? = null) {
        assertEquals(listOf(RED, BLUE), raw.layers.map { it.name })
        for ((index, layer) in raw.layers.withIndex()) {
            assertEquals(listOf(8, index * 16, 24, index * 16 + 16), layer.bounds)
            assertEquals(if (index == 0) RED_ID else BLUE_ID, layer.nativeId)
            assertEquals(if (index == 0) redOpacity else 255, layer.opacity)
            assertEquals(setOf(0, 1, 2, -1), layer.planes.keys)
            for (channel in listOf(0, 1, 2, -1)) {
                val expected = if (channel == -1 || channel == (if (index == 0) 0 else 2)) 255 else 0
                assertTrue("Independent layer channel " + channel,
                    layer.planes.getValue(channel).all { (it.toInt() and 255) == expected })
            }
        }
        assertEquals(setOf(0, 1, 2, -1), raw.composite.keys)
        for ((channel, plane) in raw.composite) for (index in 0 until 1024) {
            val x = index % 32
            val y = index / 32
            val red = x < 16 && y in 8..23 && (vector == null || vector.covers(x + .5, y + .5))
            val blue = x >= 16 && y in 8..23
            val expected = when {
                channel == -1 -> if (red) redOpacity else if (blue) 255 else 0
                !red && !blue -> if (matte) 255 else 0
                blue -> if (channel == 2) 255 else 0
                channel == 0 -> 255
                matte -> 255 - redOpacity
                else -> 0
            }
            assertEquals("Merged channel " + channel + " pixel " + index, expected, plane[index].toInt() and 255)
        }
    }

    private fun solidPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun priorPhoto(number: Int, name: String, uri: Uri, x: Float): ProLayer =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, x = x, scale = .375f,
            layerId = "77000000-0000-4000-8000-" + number.toString().padStart(12, '0')),
            planeSize, placementId = "77000000-0000-4000-8001-" + number.toString().padStart(12, '0'))

    private fun await(label: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(15_000) { condition() }
        } catch (failure: Throwable) {
            throw AssertionError(label + "; last action=" + lastAction + "; " + stateDescription(), failure)
        }
    }

    private fun awaitWorkspace() {
        await("mounted Pro editor and enabled Options") {
            val canvasReady = rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            val emptyReady = rule.onAllNodesWithText("Open a photo or create a canvas from Options.", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
            (canvasReady || emptyReady) &&
                rule.onAllNodes(hasText("Options", substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Options", substring = false).assertIsDisplayed().assertIsEnabled()
    }

    private fun waitText(label: String, substring: Boolean = false) =
        await("visible text: " + label) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }

    private fun option(label: String) {
        awaitWorkspace()
        tapText("Options")
        await("enabled option: " + label) {
            rule.onAllNodes(hasText(label, substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        tapText(label, scroll = true)
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        lastAction = "tap " + label
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }


    private fun history(label: String) {
        lastAction = label
        rule.onNodeWithContentDescription(label, substring = false)
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pd" + System.nanoTime().toString().takeLast(8) + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun removeOwnedFolder(id: String) {
        check(UUID.fromString(id).toString() == id)
        val vault = File(context.filesDir, "ora-sources-v1").canonicalFile
        val folder = File(vault, id).canonicalFile
        check(folder.parentFile == vault && folder.name == id)
        folder.listFiles()?.forEach { file ->
            if (NativeWorkFiles.regular(file) && file.name.endsWith(".png") &&
                NativeWorkFiles.validSha(file.name.removeSuffix(".png"))) check(file.delete())
        }
        check(!folder.exists() || folder.delete())
    }

    private inner class FixturePicker(
        var input: Uri?, private val output: Uri, private val onCreate: () -> Unit
    ) : ActivityResultRegistryOwner {
        var imports = 0
        var destinations = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                val intent = contract.createIntent(context, input)
                val chosen = when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                        assertTrue(ProPsdCodec.MIME in requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)))
                        imports++
                        this@FixturePicker.input
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals(ProPsdCodec.MIME, intent.type)
                        onCreate()
                        destinations++
                        output
                    }
                    else -> error("Unexpected provider route " + contract)
                }
                dispatchResult(requestCode, if (chosen == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    chosen?.let { Intent().setData(it) })
            }
        }
    }

    companion object {
        private const val RED = "Red vector tile"
        private const val BLUE = "Blue recovery tile"
        private const val RED_ID = "79000000-0000-4000-8000-000000000001"
        private const val BLUE_ID = "79000000-0000-4000-8000-000000000002"
    }
}
