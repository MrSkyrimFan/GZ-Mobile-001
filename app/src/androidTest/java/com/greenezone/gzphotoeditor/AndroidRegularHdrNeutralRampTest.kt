package com.greenezone.gzphotoeditor

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.RegularPerspectiveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.writeHdrPqPng
import com.greenezone.gzphotoeditor.editor.writeSizedHdrPqPng
import com.greenezone.gzphotoeditor.ui.RegularSizedNativeExportDialog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrNeutralRampTest {
    private val width = 512
    private val height = 65
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun nativeNeutralRampPreservesPqStepsThroughWhite() {
        deadline = SystemClock.elapsedRealtime() + 90_000L
        try {
            exercise()
            left("Complete")
        } catch (failure: Throwable) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            failure.addSuppressed(AssertionError("Ramp phase=$step leftMs=$remaining"))
            throw failure
        }
    }

    private fun exercise() {
        // In-memory originals only. The content identifiers are inert recipe labels.
        val id = UUID.randomUUID()
        fun plate(scale: Float): ByteArray {
            val output = ByteArrayOutputStream()
            PrecisionPng16.writeLinearSrgb(width, height, output) { _, row ->
                for (x in 0 until width) {
                    val signal = ((50 + x) / 200f * scale).coerceAtMost(1f)
                    repeat(3) { channel -> row[3 * x + channel] = signal }
                }
            }
            return output.toByteArray()
        }
        val originals = listOf(plate(.25f), plate(1f))
        val retained = originals.map { it.copyOf() }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val memory = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        val limit = minOf(GeometryMath.safeExportPixels(memory), ExportPixelSize.MAX_PIXELS)
        val scratch = File(context.cacheDir, "neutral-$id").toPath()
        check(Files.notExists(scratch, LinkOption.NOFOLLOW_LINKS)) { "Unexpected scratch entry" }
        // No file, journal or destination is acquired. Check original custody even on failure.
        Closeable {
            var first: Throwable? = null
            fun inspect(test: () -> Unit) {
                try {
                    test()
                } catch (failure: Throwable) {
                    val primary = first
                    if (primary == null) first = failure
                    else if (primary !== failure) primary.addSuppressed(failure)
                }
            }
            originals.forEachIndexed { i, bytes ->
                inspect { assertArrayEquals("Plate $i changed", retained[i], bytes) }
            }
            inspect {
                check(Files.notExists(scratch, LinkOption.NOFOLLOW_LINKS)) { "Unexpected scratch output" }
            }
            first?.let { throw it }
        }.use {
            val entries = originals.mapIndexed { index, bytes ->
                val source = bytes.inputStream().use { input ->
                    RegularHdrDevelop.openBracket(input, bytes.size.toLong()) { left("Read plate") }
                }
                RegularHdrDevelop.Bracket("content://neutral.invalid/$id/$index", if (index == 0) -2.0 else 0.0, source)
            }
            val zero = RegularHdrAlignment.Offset(0, 0)
            val prepared = RegularHdrDevelop.prepare(entries, 1, RegularHdrMerge.MotionProtection.BALANCED,
                listOf(zero, zero)) { left("Prepare") }
            val master = ByteArrayOutputStream()
            RegularHdrSource.write(master, prepared.recipe, prepared.plan) { left("Merge") }
            val hdr = master.toByteArray().inputStream().use { RegularHdrSource.open(it) { left("Read master") } }
            assertEquals(RegularHdrAlignment.Crop(0, 0, width, height), hdr.recipe.crop)
            assertEquals(entries[1].source.identity.sha256, hdr.recipe.referenceSha256)
            assertEquals(entries.map { it.source.identity }, hdr.recipe.inputs.map { it.identity })
            assertEquals(listOf(-2.0, 0.0), hdr.recipe.inputs.map { it.stops })
            for (input in hdr.recipe.inputs) {
                assertEquals(RegularPrecisionFormat.PNG16, input.format)
                assertEquals(PrecisionTiff16.ColorSpace.SRGB, input.colorSpace)
            }
            // The reference clips at x=150. The shorter exposure still measures every highlight.
            assertEquals(150 * height, hdr.count(RegularHdrMerge.Decision.WEIGHTED))
            assertEquals((width - 150) * height, hdr.count(RegularHdrMerge.Decision.SINGLE_USABLE))

            val document = EditDocument(grade = Grade(exposure = 1f))
            val png = ByteArrayOutputStream()
            hdr.writeHdrPqPng(png, document, scratch.toFile()) { left("Direct PQ") }
            verifyRamp(decode(png.toByteArray(), height), height)
            val actual = chooseWhite(limit)
            val developed = document.copy(precisionPerspective = RegularPerspectiveEdits(vertical = 1f))
            val sized = ByteArrayOutputStream()
            val dimensions = hdr.writeSizedHdrPqPng(sized, actual, developed, scratch.toFile(), null) {
                left("Sized PQ")
            }
            assertEquals(width, dimensions.width)
            assertEquals(67, dimensions.height)
            verifySized(decode(sized.toByteArray(), 67))
            left("Verified both outputs")
        }
    }

    private var deadline = 0L
    @Volatile private var step = "start"

    private fun left(phase: String, cutoff: Long = deadline): Long {
        step = phase
        val ms = cutoff - SystemClock.elapsedRealtime()
        check(ms > 0) { "Late $phase leftMs=$ms" }
        return ms
    }

    private fun <T> main(phase: String, cutoff: Long = deadline, action: suspend () -> T): T {
        val result = runBlocking {
            withTimeout(left("$phase dispatch", cutoff)) {
                withContext(AndroidUiDispatcher.Main) {
                    left("$phase entry", cutoff)
                    action()
                }
            }
        }
        left("$phase returned", cutoff)
        return result
    }

    private fun settle(phase: String) {
        var first = -1L
        var latest = -1L
        var repeats = 0
        try {
            main(phase) {
                left("$phase first frame")
                first = withFrameNanos { it }
                latest = first
                while (true) {
                    currentCoroutineContext().ensureActive()
                    left("$phase next frame")
                    latest = withFrameNanos { it }
                    check(latest >= first) { "Regressed frame" }
                    left("$phase frame")
                    if (latest > first) break
                    repeats++
                    delay(minOf(16L, left("$phase duplicate")))
                }
            }
            runBlocking {
                withTimeout(left("$phase idle")) { compose.awaitIdle() }
            }
            left("$phase settled")
        } catch (failure: Throwable) {
            failure.addSuppressed(AssertionError("$phase first=$first latest=$latest duplicates=$repeats"))
            throw failure
        }
    }

    private enum class Place { COLUMN, POPUP, FIXED }

    // Capture physical bounds separately from the scroll owner's logical range.
    private class Target(val row: SemanticsNode, val place: Place, val enabled: Boolean) {
        val root = checkNotNull(row.root)
        private val parents = generateSequence(row.parent) { it.parent }.toList()
        val window = parents.single {
            if (place == Place.POPUP) SemanticsProperties.IsPopup in it.config else isDialog().matches(it)
        }
        private val scrollers = parents.filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
        val owner = if (place == Place.FIXED) window else scrollers.single()
        private val axis = owner.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val offset = axis?.value?.invoke() ?: 0f
        val limit = axis?.maxValue?.invoke() ?: 0f
        val viewport = owner.boundsInRoot
        val clip = row.boundsInRoot
        val size = row.size
        val start = row.positionInRoot
        val end = start.y + size.height

        init {
            if (place == Place.FIXED) check(scrollers.isEmpty()) { "Button in scroll content" }
            else check(parents.indexOf(owner) < parents.indexOf(window)) { "Scroll outside window" }
            check(axis?.reverseScrolling != true && offset in 0f..limit && limit.isFinite()) { "Scroll range" }
            for (node in listOf(row, owner, window)) {
                check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) { "Detached row" }
            }
            val observed = SemanticsProperties.Disabled !in row.config
            check(observed == enabled) { "Enabled expected=$enabled actual=$observed" }
            check(size.width > 0 && size.height > 0 && size.height <= viewport.height) { "Row size" }
            check(viewport.width == owner.size.width.toFloat()) { "Unsettled window scale" }
            check(start.x >= viewport.left && start.x + size.width <= viewport.right) { "Horizontal clip" }
        }

        fun delta(): Float {
            if (start.y >= viewport.top && end <= viewport.bottom) return 0f
            check(place != Place.FIXED) { "Fixed action clipped" }
            val need = (start.y + size.height / 2f - viewport.center.y).coerceIn(-offset, limit - offset)
            check(need.isFinite() && need != 0f) { "No reveal available" }
            return need
        }

        fun requireMatch(first: Target, delta: Float, visible: Boolean) {
            fun same(a: SemanticsNode, b: SemanticsNode) = a.id == b.id && a.layoutInfo === b.layoutInfo
            check(root === first.root && same(window, first.window)) { "Window replaced" }
            check(same(owner, first.owner) && same(row, first.row)) { "Control replaced" }
            check(limit == first.limit && viewport == first.viewport && size == first.size) { "Layout changed" }
            val moved = offset - first.offset
            check(if (delta == 0f) moved == 0f else moved * delta > 0 && abs(moved - delta) <= .5f) {
                "Reveal requested=$delta moved=$moved"
            }
            check(start.x == first.start.x && first.start.y - start.y == moved) { "Wrong row motion" }
            if (visible) {
                check(this.delta() == 0f && clip.topLeft == start) { "Start clipped" }
                check(clip.width == size.width.toFloat() && clip.height == size.height.toFloat()) {
                    "Clip expected=$size actual=${clip.size}"
                }
            }
        }
    }

    private lateinit var dialog: SemanticsNode

    private fun reveal(
        label: String, match: SemanticsMatcher, place: Place = Place.COLUMN, enabled: Boolean = true
    ): SemanticsNodeInteraction {
        left("Find $label")
        val before = Target(compose.onNode(match).fetchSemanticsNode(), place, enabled)
        if (place != Place.POPUP) {
            check(dialog.root === before.root && dialog.layoutInfo === before.window.layoutInfo) { "Different dialog" }
        }
        val delta = before.delta()
        if (delta != 0f) {
            main("Scroll $label") {
                val fresh = before.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    .single { match.matches(it) }
                val current = Target(fresh, place, enabled)
                current.requireMatch(before, 0f, false)
                val move = checkNotNull(current.owner.config.getOrNull(SemanticsActions.ScrollByOffset))
                left("Move $label")
                val used = move(Offset(0f, delta))
                check(used.x == 0f && used.y * delta > 0f && abs(used.y - delta) <= .5f) {
                    "$label requested=$delta consumed=$used"
                }
            }
        }
        settle("Reveal $label")
        val exact = SemanticsMatcher("stable $label") { node ->
            if (!match.matches(node)) false else {
                Target(node, place, enabled).requireMatch(before, delta, true)
                left("Verify $label")
                true
            }
        }
        val node = compose.onNode(exact).assertIsDisplayed()
        if (enabled) node.assertIsEnabled() else node.assertIsNotEnabled()
        left("Visible $label")
        return node
    }

    private fun tap(label: String, match: SemanticsMatcher, place: Place = Place.COLUMN) {
        val node = reveal(label, match and hasClickAction(), place)
        node.performTouchInput {
            this@AndroidRegularHdrNeutralRampTest.left("Inject $label")
            click(center)
        }
        left("Touched $label")
        settle("After $label")
    }

    private data class Result(
        val visit: Int, val settings: ExportSettings? = null, val space: PrecisionTiff16.ColorSpace? = null,
        val rights: RegularJpegRights? = null, val sharpen: Boolean = false
    )

    private fun configure(cancel: Boolean) {
        val noPopup = SemanticsMatcher("menu") { SemanticsProperties.IsPopup in it.config }
        fun dismissed() {
            compose.onNode(noPopup).assertDoesNotExist()
            val current = compose.onNode(isDialog()).fetchSemanticsNode()
            check(dialog.root === current.root && current.layoutInfo === dialog.layoutInfo) { "Replaced dialog" }
        }
        fun labeled(tag: String, label: String) = hasTestTag(tag) and hasText(label)
        val preset = "regular-batch-size-PNG"
        val background = "regular-batch-background-PNG"
        val fit = labeled("regular-batch-placement-PNG", "PNG · Fit entire image")
        val transparent = labeled(background, "PNG background · Transparent")
        val choose = labeled("regular-native-size-export", "Choose destination…")
        fun dimensions(phase: String, expectedWidth: String, expectedHeight: String) {
            // One Main-thread snapshot of this dialog, including fields outside the current viewport.
            main("Dimensions $phase") {
                val root = checkNotNull(dialog.root) { "Lost resize dialog" }
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                val window = nodes.single { isDialog().matches(it) }
                check(window.layoutInfo === dialog.layoutInfo && window.layoutInfo.isAttached) { "Replaced resize dialog" }
                fun value(which: String): String {
                    val tag = hasTestTag("regular-native-custom-$which")
                    val node = nodes.single { tag.matches(it) }
                    check(hasSetTextAction().matches(node) && SemanticsProperties.Disabled !in node.config) {
                        "Unavailable $which at $phase"
                    }
                    return node.config[SemanticsProperties.EditableText].text
                }
                val w = value("width")
                val h = value("height")
                check(w == expectedWidth && h == expectedHeight) { "Unexpected dimension pair at $phase" }
                val complete = expectedWidth.isNotEmpty() && expectedHeight.isNotEmpty()
                val output = hasText("Output:", substring = true)
                val labels = nodes.filter { output.matches(it) }
                if (complete) {
                    check(hasText("Output: 512 × 67 pixels").matches(labels.single())) { "Wrong output at $phase" }
                } else {
                    check(labels.isEmpty()) { "Unexpected output at $phase" }
                }
                val button = nodes.single { choose.matches(it) }
                check((SemanticsProperties.Disabled !in button.config) == complete) { "Wrong export state at $phase" }
            }
        }
        fun enter(which: String, value: String) {
            val field = hasTestTag("regular-native-custom-$which") and hasSetTextAction()
            val entry = reveal(which, field)
            entry.performSemanticsAction(SemanticsActions.SetText) { set ->
                left("Enter $which")
                check(set(AnnotatedString(value))) { "Rejected $which" }
            }
            settle("Entered $which")
            val observed = compose.onNode(field).fetchSemanticsNode().config[SemanticsProperties.EditableText]
            check(observed.text == value) { "Unexpected $which" }
        }
        settle("Open resize")
        dialog = compose.onNode(isDialog()).fetchSemanticsNode()
        compose.onNode(hasText("Resize 16-bit export")).assertIsDisplayed()
        dismissed()
        reveal("Initial Fit", fit)
        reveal("Initial Transparent", transparent)
        tap("Size", labeled(preset, "PNG · Instagram · Square"))
        tap("Custom", labeled("regular-native-size-custom", "Custom dimensions"), Place.POPUP)
        dismissed()
        reveal("Custom mode", labeled(preset, "PNG · Custom dimensions"))
        reveal("Empty", choose, Place.FIXED, enabled = false)
        dimensions("empty", "", "")
        enter("width", "512")
        reveal("Missing height", choose, Place.FIXED, enabled = false)
        dimensions("width only", "512", "")
        enter("height", "67")
        reveal("Valid", choose, Place.FIXED)
        dimensions("complete", "512", "67")
        tap("Background", transparent)
        tap("White", labeled("$background-WHITE", "White"), Place.POPUP)
        dismissed()
        reveal("Fit", fit)
        reveal("White selected", labeled(background, "PNG background · White"))
        reveal("Dimensions", hasText("Output: 512 × 67 pixels"))
        dimensions("white", "512", "67")
        if (cancel) tap("Cancel", hasText("Cancel"), Place.FIXED)
        else tap("Export", choose, Place.FIXED)
        compose.onNode(noPopup).assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        left("Resize closed")
    }

    private fun chooseWhite(limit: Long): ExportSettings {
        val open = mutableStateOf(1)
        val results = CopyOnWriteArrayList<Result>()
        val mounts = CopyOnWriteArrayList<Int>()
        val disposal = CopyOnWriteArrayList<Int>()
        val expected = ExportSettings(format = ImageExportFormat.PNG, preset = SocialPreset.ORIGINAL,
            placement = ExportPlacement.FIT, background = ExportBackground.WHITE,
            quality = 95, customSize = ExportPixelSize(512, 67))
        fun finish(event: Result) {
            results.add(event)
            open.value = 0
        }
        val cancelled = Result(1)
        val delivered = Result(2, expected, PrecisionTiff16.ColorSpace.SRGB)
        left("Launch resize")
        // ActivityScenario.use closes even on an assertion. Preserve the primary failure
        // and reject teardown more than ten seconds past the action cutoff.
        Closeable {
            check(disposal.toList() == mounts.toList()) { "Unreleased dialog" }
            check(SystemClock.elapsedRealtime() < deadline + 10_000L) { "Late activity cleanup" }
        }.use {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                left("Attach resize")
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            val visit = open.value
                            if (visit != 0) key(visit) {
                                DisposableEffect(visit) {
                                    mounts.add(visit)
                                    onDispose { disposal.add(visit) }
                                }
                                RegularSizedNativeExportDialog(
                                    initialColorSpace = PrecisionTiff16.ColorSpace.SRGB,
                                    customPixelLimit = limit,
                                    onClose = { finish(Result(visit)) },
                                    fixedFormat = ImageExportFormat.PNG,
                                    allowProfileChoice = false,
                                    allowSharpening = false,
                                    limitToStandardDimensions = true
                                ) { settings, space, rights, sharpen ->
                                    finish(Result(visit, settings, space, rights, sharpen))
                                }
                            }
                        }
                    }
                }
                configure(cancel = true)
                check(results.toList() == listOf(cancelled)) { "Cancel submitted or repeated" }
                check(mounts.toList() == listOf(1) && disposal.toList() == listOf(1)) { "Cancel did not dispose" }
                main("Fresh resize") { open.value = 2 }
                configure(cancel = false)
                check(results.toList() == listOf(cancelled, delivered)) { "Wrong resize callback" }
                check(disposal.toList() == listOf(1, 2)) { "Resize did not dispose" }
                left("Close host")
            }
        }
        left("Host closed")
        check(results.toList() == listOf(cancelled, delivered)) { "Callback during cleanup" }
        check(disposal.toList() == listOf(1, 2)) { "Repeated disposal" }
        return checkNotNull(results.last().settings)
    }

    // Search the BT.2100 EOTF at half-code boundaries independently of the writer's inverse.
    // D65 neutrals preserve equal components under the conversion to Rec.2020.
    private fun pqCode(nits: Double): Int {
        var low = 0
        var high = 65535
        while (low < high) {
            val mid = (low + high) / 2
            val p = ((mid + .5) / 65535.0).pow(32.0 / 2523)
            val ratio = (p - 3424.0 / 4096).coerceAtLeast(0.0) / (2413.0 / 128 - 2392.0 / 128 * p)
            val boundary = 10000 * ratio.pow(16384.0 / 2610)
            if (boundary < nits) low = mid + 1 else high = mid
        }
        return low
    }

    private fun verifyRamp(rows: ByteBuffer, count: Int) {
        // +1 EV gives 203 nits at x=50. The first capped sample is x=443.
        val expected = IntArray(width) { x -> pqCode(minOf(1000.0, 203.0 * (50 + x) / 100)) }
        assertEquals(38055, expected[50])
        assertEquals(49271, expected[443])
        repeat(count) { y ->
            assertEquals("Filter at row $y", 0, rows.get().toInt())
            var previous = -1
            for (x in expected.indices) {
                var red = -1
                repeat(3) { channel ->
                    val actual = rows.short.toInt() and 65535
                    // The two rounded sRGB16 captures shift PQ by <0.25 code on this grid.
                    // Allow one rounded code before the cap and none on the clipped plateau.
                    val tolerance = if (x < 443) 1 else 0
                    check(abs(actual - expected[x]) <= tolerance) {
                        "PQ ($x,$y) channel $channel expected ${expected[x]} delta=${actual - expected[x]}"
                    }
                    if (channel == 0) red = actual
                    check(actual == red) { "Tint at ($x,$y) channel $channel" }
                }
                // All 443 pre-cap levels must be distinct on every row, then a flat cap.
                check(if (x <= 443) red > previous else red == previous) { "Ramp order at ($x,$y)" }
                previous = red
            }
        }
        check(!rows.hasRemaining()) { "Extra decoded raster" }
    }

    private fun verifySized(rows: ByteBuffer) {
        val stride = 1 + 6 * width
        val center = rows.duplicate()
        center.position(33 * stride)
        center.limit(34 * stride)
        verifyRamp(center.slice(), 1)

        // Fit adds one row at each end. With +1 vertical, source x at (476,15)
        // is 255.5 + (476 - 255.5) * 130/112 = 511 + 7/16. Only column 511
        // contributes. Its scene signal is 561/200, composited over linear white
        // before +1 EV, clipping and PQ. The adjacent samples are fully in and out.
        val white = pqCode(406.0)
        val edge = pqCode(406.0 * (9.0 / 16 * (561.0 / 200) + 7.0 / 16))
        assertEquals(42871, white)
        assertEquals(47839, edge)
        repeat(67) { y ->
            assertEquals("Sized filter at $y", 0, rows.get().toInt())
            repeat(width) { x ->
                val expected = when {
                    y == 0 || y == 66 -> white
                    y == 15 && x == 475 -> 49271
                    y == 15 && x == 476 -> edge
                    y == 15 && x == 477 -> white
                    else -> null
                }
                var red = -1
                repeat(3) { channel ->
                    val code = rows.short.toInt() and 65535
                    if (expected != null) {
                        val tolerance = if (expected == edge) 1 else 0
                        check(abs(code - expected) <= tolerance) {
                            "Sized PQ ($x,$y) channel $channel expected $expected delta=${code - expected}"
                        }
                    }
                    if (channel == 0) red = code
                    check(code == red) { "Sized tint ($x,$y) channel $channel" }
                }
            }
        }
        check(!rows.hasRemaining()) { "Extra sized raster" }
    }

    private fun decode(bytes: ByteArray, rows: Int): ByteBuffer {
        val compressed = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504e470d0a1a0aUL.toLong(), png.readLong())
            fun chunk(type: String): ByteArray {
                val size = png.readInt()
                check(size in 0..(png.available() - 8)) { "Invalid $type length" }
                val name = ByteArray(4).also(png::readFully)
                assertEquals(type, name.toString(Charsets.US_ASCII))
                val data = ByteArray(size).also(png::readFully)
                val crc = CRC32().apply { update(name); update(data) }
                assertEquals("$type CRC", crc.value.toInt(), png.readInt())
                return data
            }
            val header = ByteBuffer.allocate(13).putInt(width).putInt(rows)
                .put(byteArrayOf(16, 2, 0, 0, 0)).array()
            assertArrayEquals(header, chunk("IHDR"))
            assertArrayEquals(byteArrayOf(9, 16, 0, 1), chunk("cICP"))
            do {
                compressed.write(chunk("IDAT"))
            } while (png.available() > 12)
            assertEquals(0, chunk("IEND").size)
            assertEquals(-1, png.read())
        }
        val size = rows * (1 + width * 6)
        val raw = ByteArray(size + 1)
        val inflater = Inflater()
        try {
            inflater.setInput(compressed.toByteArray())
            var used = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(raw, used, raw.size - used)
                check(count > 0 || inflater.finished()) { "Incomplete zlib stream" }
                used += count
                check(used <= size) { "Excess raster" }
            }
            assertEquals(size, used)
            assertEquals(0, inflater.remaining)
        } finally {
            inflater.end()
        }
        return ByteBuffer.wrap(raw, 0, size)
    }
}
