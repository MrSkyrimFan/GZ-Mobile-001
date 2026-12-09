package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.floor

/** Synthetic PSDs are emitted only for an explicitly configured external-reader CI check. */
class ProPsdPassOpacityTest {
    private val size = ProPixelSize(3, 2)
    private val oracleOpacities = listOf(0, 1, 127, 128, 254, 255)
    private val backdropAlphas = listOf(0, 128, 255)
    private val poison = intArrayOf(255, 0, 255, 255)

    @Test fun fractionalPassOpacityRoundTripsExactFolderAndLayerRecords() {
        val output = System.getenv("GZ_PSD_ORACLE_DIR")?.takeIf { it.isNotBlank() }?.let {
            File(it).also { directory ->
                require(directory.isAbsolute) { "The opt-in PSD oracle directory must be absolute." }
                check(directory.mkdirs() || directory.isDirectory)
            }
        }
        val emitted = mutableListOf<String>()
        for (alpha in backdropAlphas) for (opacity in 0..255) {
            val source = fixture(alpha, opacity)
            val encoded = encode(source)
            val decoded = ProPsdCodec.read(ByteArrayInputStream(encoded))
            assertEquals(source.size, decoded.size)
            assertEquals(source.layers, decoded.layers)
            assertEquals(source.roots, decoded.roots)
            assertEquals(source.selectedIds, decoded.selectedIds)
            assertEquals(source.resources, decoded.resources)
            assertEquals(source.composite, decoded.composite)
            assertArrayEquals(encoded, encode(decoded))
            val wire = folderWire(encoded)
            assertEquals(20, wire.id)
            assertEquals(1, wire.section)
            assertEquals("norm", ascii(encoded, wire.blendOffset))
            assertEquals("pass", ascii(encoded, wire.dividerBlendOffset))
            assertEquals(opacity, wire.opacity)
            assertEquals(0, encoded[wire.flagsOffset].toInt() and 1)
            if (output != null && opacity in oracleOpacities) {
                val name = "pass-bg-" + alpha + "-opacity-" + opacity + ".psd"
                writeArtifact(output, name, encoded)
                emitted += manifestCase(name, encoded, alpha, opacity)
            }
        }
        if (output != null) {
            assertEquals(18, emitted.size)
            writeArtifact(output, "manifest.json", manifest(emitted).toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun unicodeNameCountsExcludeTerminatorsAndLegacyNamesRemainReadable() {
        val names = mapOf(0 to "</Layer group>", 10 to "Backdrop 🖌", 20 to "Pass 🖌",
            30 to "Multiply", 40 to "Normal 🖌")
        val template = fixture(128, 128)
        val layers = template.layers.map { it.copy(name = names.getValue(it.id)) }
        val previous = template.roots.last() as ProPsdFolder
        val folder = ProPsdFolder(previous.id, names.getValue(previous.id), layers.drop(1),
            nativeId = previous.nativeId, expanded = previous.expanded, opacity = previous.opacity,
            visible = previous.visible, userMask = previous.userMask, compositing = previous.compositing)
        val source = ProPsdDocument(template.size, layers, template.composite,
            selectedIds = template.selectedIds, resources = template.resources, notes = template.notes,
            roots = listOf(layers.first(), folder))
        val encoded = encode(source)
        val wires = unicodeNameWires(encoded)
        assertEquals(names.size, wires.size)
        assertEquals(names.keys, wires.map { it.id }.toSet())
        assertEquals(mapOf(0 to 3, 10 to 0, 20 to 1, 30 to 0, 40 to 0),
            wires.associate { it.id to it.section })
        val legacy = encoded.copyOf()
        for (wire in wires) {
            val expected = names.getValue(wire.id)
            val utf16 = expected.toByteArray(Charsets.UTF_16BE)
            val units = ByteBuffer.wrap(encoded).getInt(wire.countOffset)
            // Non-BMP names require two UTF-16 units for the brush character.
            assertEquals(expected.length, units)
            assertEquals(4 + utf16.size + 2, wire.payloadLength)
            val counted = encoded.copyOfRange(wire.countOffset + 4, wire.countOffset + 4 + units * 2)
            assertArrayEquals(utf16, counted)
            assertEquals(expected, String(counted, Charsets.UTF_16BE))
            assertArrayEquals(byteArrayOf(0, 0), encoded.copyOfRange(
                wire.countOffset + 4 + units * 2, wire.countOffset + wire.payloadLength))
            // Older exports counted their ending NUL. Change only that count, preserving
            // every tag/section length and all name, metadata, channel and composite bytes.
            ByteBuffer.wrap(legacy).putInt(wire.countOffset, units + 1)
        }
        for (bytes in listOf(encoded, legacy)) {
            val decoded = ProPsdCodec.read(ByteArrayInputStream(bytes))
            assertEquals(source.size, decoded.size)
            assertEquals(source.layers, decoded.layers)
            assertEquals(source.roots, decoded.roots)
            assertEquals(source.selectedIds, decoded.selectedIds)
            assertEquals(source.resources, decoded.resources)
            assertEquals(source.notes, decoded.notes)
            assertEquals(source.composite, decoded.composite)
            assertArrayEquals(encoded, encode(decoded))
        }
    }

    @Test fun maskedPassFoldersAndNonNormalOrProtectedRecordsStillRefuse() {
        for (enabled in listOf(false, true)) {
            val mask = ProPsdFolderMask(0, 0, 2, 2, 0, 255, enabled)
            for (opacity in listOf(0, 128, 255)) {
                assertThrows(IllegalArgumentException::class.java) {
                    fixture(255, opacity, userMask = mask)
                }
            }
            val encoded = encode(fixture(255, 128, ProGroupCompositing.ISOLATED, mask))
            "pass".toByteArray(Charsets.US_ASCII).copyInto(encoded, folderWire(encoded).dividerBlendOffset)
            rejects(encoded, "mask")
        }
        val original = encode(fixture(255, 128))
        val wire = folderWire(original)
        rejects(original.copyOf().also {
            it[wire.flagsOffset] = (it[wire.flagsOffset].toInt() or 1).toByte()
        }, "protection")
        rejects(original.copyOf().also {
            "mul ".toByteArray(Charsets.US_ASCII).copyInto(it, wire.blendOffset)
        }, "blend")
    }

    @Test fun independentOverlapOracleAttenuatesTheGroupOnceInPremultipliedSpace() {
        val opaque = expected(255, 128)[1]
        val partial = expected(128, 128)[1]
        val transparent = expected(0, 128)[1]
        assertArrayEquals(doubleArrayOf(127 / 255.0, 0.0, 128 / 255.0, 1.0), opaque, 1e-12)
        assertArrayEquals(doubleArrayOf(16256 / 65025.0, 0.0, 128 / 255.0, 48896 / 65025.0), partial, 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 128 / 255.0, 128 / 255.0), transparent, 1e-12)
        assertArrayEquals(intArrayOf(127, 0, 128, 255), quantize(opaque, true))
        assertArrayEquals(intArrayOf(85, 0, 170, 192), quantize(partial, true))
        assertArrayEquals(intArrayOf(0, 0, 255, 128), quantize(transparent, true))
        val t = 128 / 255.0
        // Applying t to both overlapping children would attenuate red twice and union alpha twice.
        assertTrue(abs(opaque[0] - (1 - t) * (1 - t)) > .24)
        assertTrue(abs(transparent[3] - (1 - (1 - t) * (1 - t))) > .24)
        for (alpha in backdropAlphas) {
            expected(alpha, 0).forEach {
                assertArrayEquals(doubleArrayOf(alpha / 255.0, 0.0, 0.0, alpha / 255.0), it, 1e-12)
            }
            assertArrayEquals(doubleArrayOf(0.0, 0.0, 1.0, 1.0), expected(alpha, 255)[1], 1e-12)
        }
    }

    @Test fun fractionalPassAncestorsReserveClippingScratchAtExactBoundary() {
        val canvas = ProPixelSize(2048, 1024)
        val leafSize = ProPixelSize(512, 256)
        val planeBytes = 8L * 1024 * 1024
        assertEquals(planeBytes, canvas.pixelCount * 4)
        assertEquals(4 * planeBytes, ProPsdLimits.MAX_NATIVE_GROUP_SCRATCH_BYTES)
        val pixels = solid(leafSize, 0xffffffff.toInt())
        val composite = solid(canvas, 0)
        // The actual PSD planes total 9 MiB, independently of the full-canvas native
        // scratch reservation. Both leaves also fit an exact quarter-size native pose.
        assertEquals(9L * 1024 * 1024, composite.byteCount + 2 * pixels.byteCount)

        fun document(
            opacities: List<Int>, visible: Boolean = true,
            memberMask: ProPsdUserMask? = null, isolated: Set<Int> = emptySet()
        ): ProPsdDocument {
            val base = ProPsdLayer(1, "Base", 0, 0, pixels)
            val member = ProPsdLayer(2, "Clipped member", 0, 0, pixels,
                userMask = memberMask, clippingBase = base.id)
            var nodes: List<ProPsdNode> = listOf(base, member)
            // Index zero is the innermost ancestor; four folders remain within the
            // existing model depth limit, and each keeps independent structural state.
            opacities.forEachIndexed { index, opacity ->
                nodes = listOf(ProPsdFolder(10 + index, "Ancestor " + index, nodes,
                    opacity = opacity, visible = visible, compositing =
                        if (index in isolated) ProGroupCompositing.ISOLATED
                        else ProGroupCompositing.PASS_THROUGH))
            }
            return ProPsdDocument(canvas, listOf(base, member), composite, roots = nodes)
        }
        fun accepts(value: ProPsdDocument) = value.validateClipping {}
        fun rejectsScratch(value: ProPsdDocument) {
            val failure = assertThrows(ProPsdRejected::class.java) { value.validateClipping {} }
            assertEquals(2, failure.layerId)
            assertTrue(failure.message.orEmpty().contains("native clipping scratch budget"))
        }

        // Two clipping planes plus two retained ancestors are exactly 32 MiB.
        accepts(document(listOf(128, 128)))
        rejectsScratch(document(listOf(128, 128, 128))) // Five planes: 40 MiB.
        // Full-opacity Pass Through adds no retained plane, even at the depth limit.
        accepts(document(listOf(255, 255, 255, 255)))
        accepts(document(listOf(128, 128, 255, 255)))
        // An isolated ancestor and a fractional Pass Through ancestor both count.
        accepts(document(listOf(255, 128), isolated = setOf(0)))
        rejectsScratch(document(listOf(255, 128, 128), isolated = setOf(0)))

        // Admission reserves authored structure even when it is currently invisible.
        accepts(document(listOf(0, 0)))
        rejectsScratch(document(listOf(0, 0, 0)))
        accepts(document(listOf(128, 128), visible = false))
        rejectsScratch(document(listOf(128, 128, 128), visible = false))

        val maskPlane = ProImportedPixelMask(leafSize, 0,
            ByteArray(leafSize.pixelCount.toInt()) { 255.toByte() })
        for (enabled in listOf(false, true)) {
            val memberMask = ProPsdUserMask(maskPlane, enabled)
            // A clipped member's mask keeps its third plane when disabled, too.
            accepts(document(listOf(128), memberMask = memberMask))
            rejectsScratch(document(listOf(128, 128), memberMask = memberMask))
        }
    }

    private fun fixture(
        alpha: Int, opacity: Int, mode: ProGroupCompositing = ProGroupCompositing.PASS_THROUGH,
        userMask: ProPsdFolderMask? = null
    ): ProPsdDocument {
        val backdrop = ProPsdLayer(10, "Backdrop", 0, 0, solid(size, (alpha shl 24) or 0xff0000), nativeId = id(10))
        val multiply = ProPsdLayer(30, "Multiply", 0, 0, solid(ProPixelSize(2, 2), 0xff00ff00.toInt()),
            blend = ProBlend.MULTIPLY, nativeId = id(30))
        val normal = ProPsdLayer(40, "Normal", 1, 0, solid(ProPixelSize(2, 2), 0xff0000ff.toInt()), nativeId = id(40))
        val folder = ProPsdFolder(20, "Pass opacity", listOf(multiply, normal), nativeId = id(20),
            opacity = opacity, userMask = userMask, compositing = mode)
        return ProPsdDocument(size, listOf(backdrop, multiply, normal), solid(size, 0xffff00ff.toInt()),
            selectedIds = listOf(40), roots = listOf(backdrop, folder))
    }

    private fun solid(size: ProPixelSize, argb: Int) = ProPsdPixels.fromArgbRows(size, true, {}) { _, row -> row.fill(argb) }
    private fun encode(document: ProPsdDocument) =
        ByteArrayOutputStream().also { ProPsdCodec.write(document, it) }.toByteArray()
    private fun id(value: Int) = "b1100000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun rejects(bytes: ByteArray, reason: String) {
        val error = assertThrows(ProPsdRejected::class.java) { ProPsdCodec.read(ByteArrayInputStream(bytes)) }
        assertEquals(20, error.layerId)
        assertTrue(error.message.orEmpty().contains(reason, ignoreCase = true))
    }

    private data class UnicodeNameWire(
        val id: Int, val section: Int, val countOffset: Int, val payloadLength: Int
    )

    /** Locates every luni payload by PSD record boundaries without the production name reader. */
    private fun unicodeNameWires(bytes: ByteArray): List<UnicodeNameWire> {
        val input = ByteBuffer.wrap(bytes)
        input.position(26)
        repeat(2) { val length = input.int; input.position(input.position() + length) }
        assertTrue(input.int > 0)
        assertTrue(input.int > 0)
        val count = abs(input.short.toInt())
        assertEquals(5, count)
        return List(count) {
            input.position(input.position() + 16)
            val channels = input.short.toInt() and 65535
            input.position(input.position() + channels * 6)
            assertEquals("8BIM", ascii(bytes, input.position()))
            input.position(input.position() + 12)
            val extraLength = input.int
            val end = input.position() + extraLength
            repeat(2) { val length = input.int; input.position(input.position() + length) }
            val pascal = input.get().toInt() and 255
            input.position(input.position() + ((pascal + 4) / 4) * 4 - 1)
            var id = 0
            var section = 0
            var countOffset = -1
            var payloadLength = 0
            while (input.position() < end) {
                assertEquals("8BIM", ascii(bytes, input.position()))
                val key = ascii(bytes, input.position() + 4)
                input.position(input.position() + 8)
                val length = input.int
                val start = input.position()
                assertTrue(length >= 0 && start + length + length % 2 <= end)
                when (key) {
                    "lyid" -> id = input.getInt(start)
                    "lsct" -> section = input.getInt(start)
                    "luni" -> {
                        assertEquals(-1, countOffset)
                        assertTrue(length >= 6 && length % 2 == 0)
                        countOffset = start
                        payloadLength = length
                    }
                }
                input.position(start + length + length % 2)
            }
            assertEquals(end, input.position())
            assertTrue(countOffset >= 0)
            UnicodeNameWire(id, section, countOffset, payloadLength)
        }
    }

    private data class FolderWire(
        val id: Int, val section: Int, val opacity: Int,
        val blendOffset: Int, val flagsOffset: Int, val dividerBlendOffset: Int
    )

    /** Reads the writer's standard record fields directly, independently of ProPsdCodec.read. */
    private fun folderWire(bytes: ByteArray): FolderWire {
        val input = ByteBuffer.wrap(bytes)
        input.position(26)
        repeat(2) { val length = input.int; input.position(input.position() + length) }
        assertTrue(input.int > 0)
        assertTrue(input.int > 0)
        val count = abs(input.short.toInt())
        assertEquals(5, count)
        repeat(count) {
            input.position(input.position() + 16)
            val channels = input.short.toInt() and 65535
            input.position(input.position() + channels * 6)
            assertEquals("8BIM", ascii(bytes, input.position()))
            input.position(input.position() + 4)
            val blendOffset = input.position()
            input.position(blendOffset + 4)
            val opacity = input.get().toInt() and 255
            assertEquals(0, input.get().toInt())
            val flagsOffset = input.position()
            input.get()
            assertEquals(0, input.get().toInt())
            val extraLength = input.int
            val end = input.position() + extraLength
            repeat(2) { val length = input.int; input.position(input.position() + length) }
            val pascal = input.get().toInt() and 255
            input.position(input.position() + ((pascal + 4) / 4) * 4 - 1)
            var id = 0
            var section = 0
            var divider = -1
            while (input.position() < end) {
                assertEquals("8BIM", ascii(bytes, input.position()))
                val key = ascii(bytes, input.position() + 4)
                input.position(input.position() + 8)
                val length = input.int
                val start = input.position()
                if (key == "lyid") id = input.getInt(start)
                if (key == "lsct") {
                    section = input.getInt(start)
                    assertEquals("8BIM", ascii(bytes, start + 4))
                    divider = start + 8
                }
                input.position(start + length + length % 2)
            }
            assertEquals(end, input.position())
            if (section in 1..2) return FolderWire(id, section, opacity, blendOffset, flagsOffset, divider)
        }
        error("No open or closed folder record")
    }

    private fun ascii(bytes: ByteArray, offset: Int) = String(bytes, offset, 4, Charsets.US_ASCII)

    /**
     * Encoded-sRGB source-over math, with no production compositor call:
     * full-strength Multiply green over red produces (0, 1-a, 0, 1); Normal blue wins overlap.
     * Interpolate premultiplied backdrop and that full child result once by Group byte / 255.
     */
    private fun expected(alpha: Int, opacity: Int): List<DoubleArray> {
        val a = alpha / 255.0
        val t = opacity / 255.0
        val before = doubleArrayOf(a, 0.0, 0.0, a)
        return List(6) { pixel ->
            val after = if (pixel % 3 == 0) doubleArrayOf(0.0, 1 - a, 0.0, 1.0)
                else doubleArrayOf(0.0, 0.0, 1.0, 1.0)
            DoubleArray(4) { channel -> before[channel] * (1 - t) + after[channel] * t }
        }
    }

    private fun quantize(premultiplied: DoubleArray, round: Boolean): IntArray {
        val alpha = premultiplied[3]
        return IntArray(4) { channel ->
            val value = if (channel == 3) alpha else if (alpha == 0.0) 0.0 else premultiplied[channel] / alpha
            floor(value.coerceIn(0.0, 1.0) * 255 + if (round) .5 else 0.0).toInt()
        }
    }

    private fun manifestCase(name: String, encoded: ByteArray, alpha: Int, opacity: Int): String {
        val values = expected(alpha, opacity)
        val group = obj("id" to "20", "name" to quote("Pass opacity"), "native_id" to quote(id(20)),
            "record_blend" to quote("norm"), "section_blend" to quote("pass"), "opacity" to opacity.toString(),
            "visible" to "true", "expanded" to "true", "child_ids_bottom_to_top" to "[30,40]")
        val layers = listOf(
            layer(10, "Backdrop", intArrayOf(0, 0, 3, 2), "norm", intArrayOf(255, 0, 0, alpha), 6),
            layer(30, "Multiply", intArrayOf(0, 0, 2, 2), "mul ", intArrayOf(0, 255, 0, 255), 4),
            layer(40, "Normal", intArrayOf(1, 0, 3, 2), "norm", intArrayOf(0, 0, 255, 255), 4)
        )
        val sha = MessageDigest.getInstance("SHA-256").digest(encoded)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return obj("file" to quote(name), "sha256" to quote(sha), "group_opacity" to opacity.toString(),
            "backdrop_alpha" to alpha.toString(), "group" to group, "layers" to layers.joinToString(",", "[", "]"),
            "premultiplied_rgba" to values.joinToString(",", "[", "]") { it.joinToString(",", "[", "]") },
            "round_half_up_rgba8" to matrix(values.map { quantize(it, true) }),
            "truncate_rgba8" to matrix(values.map { quantize(it, false) }))
    }

    private fun manifest(cases: List<String>) = obj(
        "schema" to "1", "corpus" to quote("gz-psd-pass-opacity"), "width" to "3", "height" to "2",
        "pixel_order" to quote("row-major RGBA"), "float_space" to quote("premultiplied encoded-sRGB RGBA in [0,1]"),
        "float_atol" to "1e-6", "float_rtol" to "0.0",
        "round_half_up" to quote("floor(clamp(x,0,1)*255+0.5)"), "truncate" to quote("floor(clamp(x,0,1)*255)"),
        "pil_max_abs_error" to "1", "zero_alpha_rgb" to quote("ignore"),
        "group_opacity_bytes" to oracleOpacities.joinToString(",", "[", "]"),
        "backdrop_alpha_bytes" to backdropAlphas.joinToString(",", "[", "]"),
        "merged_preview_rgba8" to matrix(List(6) { poison }), "root_ids_bottom_to_top" to "[10,20]",
        "selected_ids" to "[40]", "fixtures" to cases.joinToString(",", "[", "]")
    )

    private fun layer(layerId: Int, name: String, bounds: IntArray, blend: String, rgba: IntArray, count: Int) = obj(
        "id" to layerId.toString(), "name" to quote(name), "native_id" to quote(id(layerId)),
        "bounds" to bounds.joinToString(",", "[", "]"), "blend" to quote(blend), "opacity" to "255",
        "visible" to "true", "rgba8" to matrix(List(count) { rgba })
    )
    private fun matrix(rows: List<IntArray>) = rows.joinToString(",", "[", "]") { it.joinToString(",", "[", "]") }
    private fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun obj(vararg fields: Pair<String, String>) =
        fields.joinToString(",", "{", "}") { quote(it.first) + ":" + it.second }

    private fun writeArtifact(directory: File, name: String, bytes: ByteArray) {
        val path = File(directory, name).toPath()
        if (Files.exists(path)) assertArrayEquals("Refuse to replace a different oracle artifact", Files.readAllBytes(path), bytes)
        else Files.write(path, bytes, StandardOpenOption.CREATE_NEW)
    }
}
