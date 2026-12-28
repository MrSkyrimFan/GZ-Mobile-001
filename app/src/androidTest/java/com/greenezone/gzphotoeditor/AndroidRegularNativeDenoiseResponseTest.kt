package com.greenezone.gzphotoeditor

import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.writeDevelopedPng
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularDevelopDock
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Mounted production sliders, in-memory serialized recipes and original-size PNG16. No picker or project store. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularNativeDenoiseResponseTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class Budget {
        val deadline = SystemClock.elapsedRealtime() + 90_000L
        @Volatile var phase = "input"
        @Volatile var sample = "none"
        fun checkTime() {
            val left = deadline - SystemClock.elapsedRealtime()
            check(left > 0L && !Thread.currentThread().isInterrupted) {
                "Denoise $phase leftMs=$left sample=$sample"
            }
        }

        fun enter(next: String) {
            phase = next
            sample = "none"
            checkTime()
        }
    }

    // The debug ui-test-manifest supplies a blank host. Never start an editor that could restore user work.
    private class Mount {
        val document = mutableStateOf(EditDocument())
        val selected = mutableStateOf(DevelopControl.LUMINANCE_NOISE)
        val mounts = AtomicInteger()
        val disposals = AtomicInteger()
        val destroyed = AtomicBoolean()
        lateinit var view: ComposeView
        var slides = 0
        var unexpected = 0

        fun install(activity: ComponentActivity) {
            activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    destroyed.set(true)
                }
            })
            view = ComposeView(activity)
            view.setContent {
                DisposableEffect(Unit) {
                    mounts.incrementAndGet()
                    onDispose { disposals.incrementAndGet() }
                }
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column {
                            RegularDevelopDock(
                                document = document.value, enabled = true, proof = null, proofReady = false,
                                onProofChange = { unexpected++ }, onCancel = { unexpected++ },
                                onCommit = { unexpected++ }, onSlide = { document.value = it; slides++ },
                                onFinish = {}, readSelectedControl = { selected.value }
                            )
                        }
                    }
                }
            }
            activity.setContentView(view)
        }

        fun requireLive(count: Int, time: Budget) {
            val attached = view.isAttachedToWindow
            val shown = view.isShown && view.windowVisibility == View.VISIBLE
            val ready = view.hasComposition && view.isLaidOut && view.width > 0 && view.height > 0
            time.sample = "attached=$attached shown=$shown ready=$ready mounts=$mounts disposed=$disposals " +
                "destroyed=$destroyed slides=$slides expected=$count unexpected=$unexpected"
            check(attached && shown && ready && mounts.get() == 1 && disposals.get() == 0 &&
                !destroyed.get() && slides == count && unexpected == 0) { time.sample }
            time.checkTime()
        }
    }

    @Test fun nativeDenoiseSeparatesStripesAndFlatInPng16() {
        val time = Budget()
        val bytes = chart(time)
        verify(bytes, Choice.NEUTRAL, time)
        time.enter("open source")
        val id = RegularPrecisionSource.Identity(digest(bytes), bytes.size.toLong(), 128, 24)
        val source = bytes.inputStream().use { RegularPrecisionSource.open(it, id, time::checkTime) }
        check(source.identity == id)
        val mount = Mount()
        time.enter("launch")
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        var primary: Throwable? = null
        try {
            time.enter("mount")
            host.onActivity { activity ->
                time.checkTime()
                mount.install(activity)
                time.checkTime()
            }
            val frozen = mutableListOf<Frozen>()
            val neutral = EditDocument()
            var slides = 0
            val luma = DevelopControl.LUMINANCE_NOISE
            val initial = observe(mount, slides, luma, 0f, neutral, time)
            time.enter("freeze neutral")
            frozen.add(freeze(initial, id, Choice.NEUTRAL))
            time.checkTime()
            for (choice in listOf(Choice.LUMA, Choice.COLOR, Choice.TEXTURE)) {
                val control = choice.control
                if (control != luma) {
                    // The harness chooses the dock tool. Only its real SetProgress action changes the recipe.
                    time.enter("select $control")
                    compose.runOnIdle {
                        mount.requireLive(slides, time)
                        check(mount.document.value == neutral)
                        mount.selected.value = control
                    }
                    time.checkTime()
                    observe(mount, slides, control, 0f, neutral, time)
                }
                adjust(mount, slides, control, 1f, time)
                slides++
                val actual = observe(mount, slides, control, 1f, choice.expected, time)
                time.enter("freeze $choice")
                frozen.add(freeze(actual, id, choice))
                time.checkTime()
                if (choice != Choice.TEXTURE) {
                    adjust(mount, slides, control, 0f, time)
                    slides++
                    observe(mount, slides, control, 0f, neutral, time)
                }
            }
            check(slides == 5 && frozen.size == 4 && frozen.map { it.pending.recipe }.distinct().size == 4)
            val texture = DevelopControl.TEXTURE
            adjust(mount, slides, texture, .5f, time)
            slides++
            val live = EditDocument(precisionDetail = RegularDetailEdits(texture = .5f))
            observe(mount, slides, texture, .5f, live, time)
            // Read the original again last. The four retained requests all differ from the current edit.
            for (item in frozen.drop(1) + frozen.first()) {
                time.enter("recover ${item.choice}")
                val request = restore(item, id)
                check(request.edits != live)
                deliver(request, source, item.choice, time)
            }
            observe(mount, slides, texture, .5f, live, time)
            time.enter("original")
            check(digest(bytes) == id.sha256 && source.identity == id)
            time.checkTime()
        } catch (failure: Throwable) {
            primary = failure
            failure.addSuppressed(AssertionError("Denoise ${time.phase} leftMs=" +
                "${time.deadline - SystemClock.elapsedRealtime()} sample=${time.sample}"))
            throw failure
        } finally {
            try {
                val retireBy = minOf(time.deadline, SystemClock.elapsedRealtime()) + 15_000L
                host.close()
                val left = retireBy - SystemClock.elapsedRealtime()
                check(mount.destroyed.get() && mount.mounts.get() == 1 && mount.disposals.get() == 1 &&
                    left > 0L) {
                    "Denoise close destroyed=${mount.destroyed} mounts=${mount.mounts} " +
                        "disposed=${mount.disposals} leftMs=$left"
                }
            } catch (cleanup: Throwable) {
                val original = primary ?: throw cleanup
                if (cleanup !== original) original.addSuppressed(cleanup)
            }
        }
    }

    private fun slider(control: DevelopControl) =
        compose.onNodeWithContentDescription("Adjust " + control.label, substring = false)
            .assertIsDisplayed().assertIsEnabled()

    private fun adjust(mount: Mount, count: Int, control: DevelopControl, value: Float, time: Budget) {
        time.enter("set $control $value")
        slider(control).performSemanticsAction(SemanticsActions.SetProgress) { set ->
            mount.requireLive(count, time)
            check(mount.selected.value == control)
            check(set(value)) { "$control progress rejected $value" }
            time.checkTime()
        }
        time.checkTime()
    }

    private fun observe(
        mount: Mount, count: Int, control: DevelopControl, value: Float, expected: EditDocument, time: Budget
    ): EditDocument {
        time.enter("display $control $value")
        val progress = slider(control).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        time.sample = "expected=$value observed=${progress.current} range=${progress.range}"
        time.checkTime()
        val range = if (control == DevelopControl.TEXTURE) -1f..1f else 0f..1f
        check(progress.current == value && progress.range == range) { time.sample }
        val label = String.format(Locale.US, "%+.2f", value)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed()
        time.checkTime()
        return compose.runOnIdle {
            mount.requireLive(count, time)
            check(mount.selected.value == control)
            val actual = mount.document.value
            check(actual == expected) { "$control $value differs from the entire expected edit" }
            actual
        }.also { time.checkTime() }
    }

    private enum class Choice(val control: DevelopControl, detail: RegularDetailEdits, val wire: String?) {
        NEUTRAL(DevelopControl.LUMINANCE_NOISE, RegularDetailEdits(), null),
        LUMA(DevelopControl.LUMINANCE_NOISE, RegularDetailEdits(luminanceNoise = 1f), "1065353216,0,0"),
        COLOR(DevelopControl.COLOR_NOISE, RegularDetailEdits(colorNoise = 1f), "0,1065353216,0"),
        TEXTURE(DevelopControl.TEXTURE, RegularDetailEdits(texture = 1f), "0,0,0,1065353216");

        val expected = EditDocument(precisionDetail = detail)
    }

    private data class Frozen(val choice: Choice, val encodedDocument: String, val pending: PendingExport)

    // A recipe identifier only. No resolver, grants, files or journal entries.
    private val input = Uri.parse("content://denoise.invalid/chart")
    private val settings = ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT)

    private fun freeze(actual: EditDocument, id: RegularPrecisionSource.Identity, choice: Choice): Frozen {
        val encoded = EditDocumentCodec.encode(actual)
        val decoded = requireNotNull(EditDocumentCodec.decode(encoded))
        check(decoded == actual && decoded == choice.expected)
        val request = PhotoExportRequest(source = input, settings = settings, edits = decoded, precision = id)
        return Frozen(choice, encoded, PendingExport(
            ExportWorkspace.PHOTO, UUID.randomUUID().toString(), PendingExportPhase.PICKING,
            "image/png", "denoise.png", request.encode()
        ))
    }

    private fun restore(item: Frozen, id: RegularPrecisionSource.Identity): PhotoExportRequest {
        val expected = item.choice.expected
        check(EditDocumentCodec.decode(item.encodedDocument) == expected)
        val wire = item.pending.recipe
        val image = requireNotNull(PendingImageRecipe.decode(wire))
        val payload = JSONObject(image.payload)
        check(payload.getString("precisionSchema") == "srgb-png16-v1")
        val detail = item.choice.wire
        check(payload.has("detail") == (detail != null))
        if (detail != null) check(payload.getString("detail") == detail)
        check(!payload.has("outputSharpening") && !payload.has("sizedPrecisionVersion"))
        val actual = requireNotNull(PhotoExportRequest.decode(item.pending))
        check(actual.encode() == wire)
        check(actual == PhotoExportRequest(
            source = input, settings = settings, edits = expected, precision = id
        )) { "Frozen request changed ${item.choice}" }
        check(EditDocumentCodec.encode(actual.edits) == item.encodedDocument)
        return actual
    }

    private fun deliver(
        request: PhotoExportRequest, source: RegularPrecisionSource, choice: Choice, time: Budget
    ) {
        time.enter("write $choice")
        check(request.precision == source.identity) { "$choice source identity changed" }
        check(!request.sizedPrecision) { "$choice unexpectedly resized" }
        check(!request.sharpenPngOutput) { "$choice unexpectedly sharpened" }
        val output = ByteArrayOutputStream()
        val info = source.writeDevelopedPng(
            output, request.edits, null, request.sharpenPngOutput, time::checkTime
        )
        time.checkTime()
        check(info.width == 128) { "$choice width=${info.width}" }
        check(info.height == 24) { "$choice height=${info.height}" }
        check(info.hasAlpha) { "$choice lost alpha" }
        check(info.colorSpace == PrecisionTiff16.ColorSpace.SRGB) { "$choice color=${info.colorSpace}" }
        check(info.renderingIntent == 0) { "$choice intent=${info.renderingIntent}" }
        verify(output.toByteArray(), choice, time)
    }

    private fun original(x: Int) = if (
        (x in 8..39 && x % 2 == 0) || (x in 56..87 && x % 4 == 0) || x >= 104
    ) 34000 else 32000

    // Frozen before delivery. Repeated opaque rows cancel the vertical weights. For linear gray L
    // and opposite level L+D, let q sum the opposite taps among [35,72,100,72,35]. At Luma +1 the
    // displacement is D*q / (314 + 4*(314-q)*(D/(.053+.05*L))^2). Texture uses the difference of
    // three- and five-tap means times .9*(1-1.4*abs(L-.5)). Encode back to sRGB and round once.
    // At x=10, processing encoded values gives 33307 and dropping the guide gives 33102, versus 33371.
    // Color alone leaves this achromatic signal intact. Its recipe, unlike its output, differs from neutral.
    private fun expected(choice: Choice, x: Int): Int {
        if (choice == Choice.NEUTRAL || choice == Choice.COLOR) return original(x)
        val luma = choice == Choice.LUMA
        return when (x) {
            6, 40, 54, 86, 102 -> if (luma) 32134 else 31780
            7, 39, 55, 85 -> if (luma) 32291 else 32145
            8, 38 -> if (luma) 33164 else 33928
            in 9..37 -> if (x % 2 == 0) {
                if (luma) 33371 else 33710
            } else {
                if (luma) 32653 else 32290
            }
            in 56..84 -> when (x % 4) {
                0 -> if (luma) 32927 else 34144
                2 -> if (luma) 32282 else 31559
                else -> if (luma) 32291 else 32145
            }
            103 -> if (luma) 32457 else 31927
            104 -> if (luma) 33563 else 34072
            105 -> if (luma) 33873 else 34216
            else -> original(x)
        }
    }

    private fun verify(bytes: ByteArray, choice: Choice, time: Budget) {
        time.enter("decode $choice")
        val raw = decode(bytes, 128, 24, time)
        time.enter("samples $choice")
        for (y in 0 until 24) {
            time.checkTime()
            val row = y * (1 + 8 * 128)
            check(raw[row] == 0.toByte()) { "$choice unexpected filter on row $y" }
            for (x in 0 until 128) {
                val offset = row + 1 + 8 * x
                val alpha = sample(raw, offset + 6)
                check(alpha == 65535) { "$choice alpha at $x,$y expected=65535 actual=$alpha" }
                val target = expected(choice, x)
                val tolerance = if (target == original(x)) 0 else 1
                for (channel in 0..2) {
                    val actual = sample(raw, offset + 2 * channel)
                    check(abs(actual - target) <= tolerance) {
                        "$choice x=$x y=$y channel=$channel expected=$target actual=$actual limit=$tolerance"
                    }
                }
            }
        }
        time.checkTime()
    }

    private fun sample(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 255) shl 8) or (bytes[at + 1].toInt() and 255)

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }

    // One bright column in two, one in four, then a single step separating the two flats.
    private fun chart(time: Budget): ByteArray {
        val payload = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(payload)).use { data ->
            repeat(24) {
                time.checkTime()
                data.writeByte(0)
                for (x in 0 until 128) {
                    repeat(3) { data.writeShort(original(x)) }
                    data.writeShort(65535)
                }
            }
        }
        val file = ByteArrayOutputStream()
        DataOutputStream(file).use { data ->
            fun chunk(type: String, bytes: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                val crc = CRC32()
                crc.update(name)
                crc.update(bytes)
                data.writeInt(bytes.size)
                data.write(name)
                data.write(bytes)
                data.writeInt(crc.value.toInt())
            }
            data.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val header = ByteBuffer.allocate(13).putInt(128).putInt(24).put(byteArrayOf(16, 6, 0, 0, 0))
            chunk("IHDR", header.array())
            chunk("sRGB", byteArrayOf(0))
            chunk("gAMA", ByteBuffer.allocate(4).putInt(45455).array())
            chunk("IDAT", payload.toByteArray())
            chunk("IEND", byteArrayOf())
        }
        return file.toByteArray()
    }

    // Deliberately restricted to this writer's RGBA16 sRGB envelope. No app decoder or Bitmap conversion.
    private fun decode(bytes: ByteArray, width: Int, height: Int, time: Budget): ByteArray {
        val length = (1 + 8 * width) * height
        check(bytes.size in 8..(length + 16384)) { "Unexpected PNG length ${bytes.size}" }
        val data = ByteBuffer.wrap(bytes)
        check(data.int == 0x89504e47.toInt() && data.int == 0x0d0a1a0a) { "PNG signature" }
        var chunks = 0
        fun readChunk(): Pair<String, ByteArray> {
            time.checkTime()
            check(++chunks <= 1024 && data.remaining() >= 12) { "PNG chunk $chunks incomplete or excessive" }
            val size = data.int
            check(size in 0..(data.remaining() - 8)) { "PNG chunk $chunks size=$size" }
            val crc = CRC32()
            crc.update(bytes, data.position(), size + 4)
            val name = ByteArray(4)
            data.get(name)
            val payload = ByteArray(size)
            data.get(payload)
            check(data.int == crc.value.toInt()) { "PNG chunk $chunks CRC" }
            return String(name, Charsets.US_ASCII) to payload
        }
        fun required(type: String, size: Int): ByteBuffer {
            val (name, payload) = readChunk()
            check(name == type && payload.size == size) { "Expected $type of size $size at chunk $chunks" }
            return ByteBuffer.wrap(payload)
        }
        val header = required("IHDR", 13)
        check(header.int == width && header.int == height) { "Expected ${width}x$height" }
        check(header.int == 0x10060000 && header.get().toInt() == 0) { "Expected noninterlaced RGBA16" }
        check(required("sRGB", 1).get().toInt() == 0) { "sRGB rendering intent" }
        check(required("gAMA", 4).int == 45455) { "sRGB gamma" }
        val compressed = ByteArrayOutputStream()
        while (true) {
            val (name, payload) = readChunk()
            if (name == "IEND") {
                check(payload.isEmpty() && !data.hasRemaining()) { "Nonterminal IEND" }
                break
            }
            check(name == "IDAT" && payload.isNotEmpty()) { "Expected image data at chunk $chunks" }
            compressed.write(payload)
        }
        check(compressed.size() > 0) { "Missing IDAT" }
        val inflater = Inflater()
        try {
            inflater.setInput(compressed.toByteArray())
            val rows = ByteArray(length + 1)
            var used = 0
            while (!inflater.finished()) {
                time.checkTime()
                val count = inflater.inflate(rows, used, rows.size - used)
                check(count > 0 || inflater.finished()) { "PNG inflate stalled at $used" }
                used += count
                check(used <= length) { "Excess PNG row data" }
            }
            check(used == length && inflater.remaining == 0) {
                "PNG bytes=$used expected=$length remaining=${inflater.remaining}"
            }
            time.checkTime()
            return rows.copyOf(length)
        } finally {
            inflater.end()
        }
    }
}
