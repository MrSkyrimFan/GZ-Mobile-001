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
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportPlacement
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.writeDevelopedPng
import com.greenezone.gzphotoeditor.editor.writeSizedNativeDelivery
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

/** Mounted production sliders, in-memory serialized recipes and native writers. No picker or project store. */
@RunWith(AndroidJUnit4::class)
class AndroidRegularTextureDeliveryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class Budget(val control: DevelopControl) {
        private val caller = Thread.currentThread()
        val deadline = SystemClock.elapsedRealtime() + 90_000L
        @Volatile var phase = "input"
        @Volatile var sample = "none"
        fun checkTime() {
            val left = deadline - SystemClock.elapsedRealtime()
            check(left > 0L && !caller.isInterrupted && !Thread.currentThread().isInterrupted) {
                "$control $phase leftMs=$left sample=$sample"
            }
        }

        fun enter(next: String) {
            phase = next
            sample = "none"
            checkTime()
        }
    }

    // The debug ui-test-manifest supplies a blank host. Never start an editor that could restore user work.
    private class Mount(private val time: Budget) {
        val control = time.control
        var target: EditDocument? = null
        val document = mutableStateOf(EditDocument())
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
                                onCommit = { unexpected++ }, onSlide = { edit ->
                                    if (edit != target) unexpected++
                                    else {
                                        time.checkTime()
                                        target = null
                                        document.value = edit
                                        slides++
                                    }
                                },
                                onFinish = {}, readSelectedControl = { control }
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

    @Test fun signedTexturePrecedesReductionAndOutputSharpening() {
        exercise(DevelopControl.TEXTURE)
    }

    @Test fun developSharpenPrecedesReductionWithOutputSharpeningOff() {
        exercise(DevelopControl.SHARPEN)
    }

    private fun exercise(control: DevelopControl) {
        val time = Budget(control)
        val bytes = chart(time)
        val id = RegularPrecisionSource.Identity(digest(bytes), bytes.size.toLong(), 256, 128)
        val source = bytes.inputStream().use { RegularPrecisionSource.open(it, id, time::checkTime) }
        check(source.identity == id)
        val mount = Mount(time)
        time.enter("launch")
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        var primary: Throwable? = null
        var interrupted = false
        try {
            time.enter("mount")
            host.onActivity { activity ->
                time.checkTime()
                mount.install(activity)
                time.checkTime()
            }
            val sharpen = control == DevelopControl.SHARPEN
            val cases = if (sharpen) sharpenReferences else references
            val values = if (sharpen) listOf(0f, 1f) else listOf(0f, 1f, -1f)
            val frozen = mutableListOf<Frozen>()
            for ((index, value) in values.withIndex()) {
                if (index != 0) adjust(mount, index - 1, value, time)
                val actual = observe(mount, index, value, time)
                time.enter("freeze $index")
                for (proof in cases.filter { it.value == value }) {
                    check(proof.control == control)
                    frozen.add(freeze(actual, id, proof))
                    time.checkTime()
                }
            }
            val expected = if (sharpen) 2 else 10
            check(frozen.size == expected && frozen.map { it.pending.recipe }.distinct().size == expected)
            check(frozen.map { it.pending.id }.distinct().size == expected)
            // No delivered request has this value. Re-reading the current document would corrupt every case.
            adjust(mount, values.lastIndex, .5f, time)
            val live = observe(mount, values.size, .5f, time)
            for (item in frozen) {
                time.enter("recover ${item.proof.label}")
                val request = restore(item, id)
                check(request.edits != live)
                if (sharpen) check(request.sizedPrecision && !request.sharpenPngOutput)
                deliver(request, source, item.proof, time)
            }
            check(observe(mount, values.size, .5f, time) == live)
            time.enter("original")
            check(digest(bytes) == id.sha256 && source.identity == id)
            time.checkTime()
        } catch (failure: Throwable) {
            primary = failure
            interrupted = failure is InterruptedException
            failure.addSuppressed(AssertionError("$control ${time.phase} leftMs=" +
                "${time.deadline - SystemClock.elapsedRealtime()} sample=${time.sample}"))
            throw failure
        } finally {
            val caller = Thread.currentThread()
            interrupted = interrupted || caller.isInterrupted
            val start = SystemClock.elapsedRealtime()
            val retireBy = minOf(time.deadline, start) + 15_000L
            try {
                host.close()
                val retired = mount.destroyed.get() && mount.mounts.get() == 1 && mount.disposals.get() == 1
                val left = retireBy - SystemClock.elapsedRealtime()
                check(retired && start < time.deadline && left > 0L && !interrupted && !caller.isInterrupted) {
                    "$control close destroyed=${mount.destroyed} mounts=${mount.mounts} " +
                        "disposed=${mount.disposals} leftMs=$left"
                }
            } catch (cleanup: Throwable) {
                interrupted = interrupted || cleanup is InterruptedException
                val original = primary ?: throw cleanup
                if (cleanup !== original) original.addSuppressed(cleanup)
            } finally {
                if (interrupted) caller.interrupt()
            }
            if (primary == null) {
                check(mount.unexpected == 0 && mount.target == null)
                check(SystemClock.elapsedRealtime() < retireBy && !caller.isInterrupted) {
                    "Late or interrupted retirement"
                }
            }
        }
    }

    private fun slider(control: DevelopControl) =
        compose.onNodeWithContentDescription("Adjust " + control.label, substring = false)
            .assertIsDisplayed().assertIsEnabled()

    private fun adjust(
        mount: Mount, count: Int, value: Float, time: Budget
    ) {
        val control = mount.control
        time.enter("set $control $value")
        slider(control).performSemanticsAction(SemanticsActions.SetProgress) { set ->
            mount.requireLive(count, time)
            check(mount.target == null)
            mount.target = document(value, control)
            try {
                time.checkTime()
                check(set(value)) { "$control progress rejected $value" }
                mount.requireLive(count + 1, time)
                check(mount.target == null)
            } finally {
                mount.target = null
            }
        }
        time.checkTime()
    }

    private fun observe(
        mount: Mount, count: Int, value: Float, time: Budget
    ): EditDocument {
        val control = mount.control
        time.enter("display $control $value")
        val progress = slider(control).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        val range = if (control == DevelopControl.SHARPEN) 0f..1f else -1f..1f
        time.sample = "expected=$value observed=${progress.current} range=${progress.range}"
        time.checkTime()
        check(progress.current == value && progress.range == range) { time.sample }
        val label = String.format(Locale.US, "%+.2f", value)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed()
        time.checkTime()
        return compose.runOnIdle {
            mount.requireLive(count, time)
            val actual = mount.document.value
            check(mount.target == null)
            check(actual == document(value, control)) { "$control $value differs from the entire expected edit" }
            actual
        }.also { time.checkTime() }
    }

    private fun document(value: Float, control: DevelopControl) = EditDocument(precisionDetail = when (control) {
        DevelopControl.TEXTURE -> RegularDetailEdits(texture = value)
        DevelopControl.SHARPEN -> RegularDetailEdits(sharpen = value)
        else -> error("Unexpected detail control")
    })

    private data class Reference(
        val value: Float, val sharpen: Boolean, val reduced: Boolean, val samples: IntArray,
        val control: DevelopControl = DevelopControl.TEXTURE
    ) {
        val label = "$control=$value outputSharpen=$sharpen reduced=$reduced"
        val width = if (reduced) 128 else 256
        val height = if (reduced) 64 else 128
    }

    // Fixed independent 1-D references. Replicated rows and constant coverage cancel all vertical weights.
    // In linear sRGB the Texture band is the difference of three- and five-sample means, weighted by
    // 0.9 * texture * (1 - 1.4 * abs(gray - 0.5)). Reduction averages pairs. Only then add one eighth
    // of the second difference (2*center - left - right), and encode with the sRGB transfer curve.
    // For reduced +1/on the line center is 45779. Sharpening early gives 44606, Texture late 44703.
    private val fullSites = intArrayOf(20, 22, 64, 79, 80, 81, 127, 128, 152, 192, 193, 196, 197)
    private val smallSites = intArrayOf(10, 11, 32, 39, 40, 41, 63, 64, 76, 96, 97, 98, 99)
    private val references = listOf(
        Reference(0f, false, false, intArrayOf(
            32768, 49152, 32768, 32768, 49152, 32768, 32768, 49152, 49152, 32768, 32768, 49152, 49152)),
        Reference(0f, true, false, intArrayOf(
            29879, 50741, 32768, 29879, 52267, 29879, 29879, 50741, 49152, 29879, 32768, 50741, 49152)),
        Reference(1f, false, false, intArrayOf(
            29410, 52056, 32768, 34295, 50631, 34295, 31970, 49899, 49152, 31970, 30294, 49899, 51350)),
        Reference(1f, true, false, intArrayOf(
            24632, 54075, 32768, 31968, 53763, 31968, 28909, 51424, 49152, 28909, 30076, 51424, 51527)),
        Reference(-1f, true, false, intArrayOf(
            34171, 47091, 32768, 27590, 50712, 27590, 30811, 50045, 49152, 30811, 35207, 50045, 46617)),
        Reference(0f, false, true, intArrayOf(
            32768, 49152, 32768, 32768, 41996, 32768, 32768, 49152, 49152, 32768, 32768, 49152, 49152)),
        Reference(0f, true, true, intArrayOf(
            26590, 52267, 32768, 31365, 43928, 31365, 29879, 50741, 49152, 29879, 29879, 50741, 50741)),
        Reference(1f, false, true, intArrayOf(
            29410, 52056, 32768, 32372, 43461, 31561, 31146, 50631, 49152, 31146, 31146, 50631, 50631)),
        Reference(1f, true, true, intArrayOf(
            18318, 56001, 32768, 30562, 45779, 29465, 27164, 52616, 49152, 27411, 27411, 52443, 52443)),
        Reference(-1f, true, true, intArrayOf(
            32505, 48146, 32768, 32143, 41971, 33131, 32316, 48770, 49152, 32115, 32115, 48960, 48960))
    )

    // Linear gray, constant alpha. Subtract the [0.72, 1, 0.72] weighted mean,
    // remove the 0.0015 dead band, add 0.65 times that signed residual, then
    // average adjacent pairs and encode sRGB. x39 and x41 must differ at +1.
    private val sharpenReferences = listOf(
        Reference(1f, false, true, intArrayOf(
            28264, 51525, 32768, 30620, 43488, 32768, 30620, 50357, 49152, 30620, 30620, 50357, 50357),
            DevelopControl.SHARPEN),
        Reference(0f, false, true, intArrayOf(
            32768, 49152, 32768, 32768, 41996, 32768, 32768, 49152, 49152, 32768, 32768, 49152, 49152),
            DevelopControl.SHARPEN)
    )

    private data class Frozen(val proof: Reference, val encodedDocument: String, val pending: PendingExport)

    private fun settings(reduced: Boolean): ExportSettings {
        val original = ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT)
        return if (!reduced) original else original.copy(
            preset = SocialPreset.ORIGINAL, placement = ExportPlacement.FIT,
            customSize = ExportPixelSize(128, 64)
        )
    }

    // A recipe identifier only. No resolver, grants, files or journal entries.
    private val input = Uri.parse("content://texture.invalid/rgba16")

    private fun freeze(
        actual: EditDocument, id: RegularPrecisionSource.Identity, proof: Reference
    ): Frozen {
        val encoded = EditDocumentCodec.encode(actual)
        val decoded = requireNotNull(EditDocumentCodec.decode(encoded))
        check(decoded == actual && decoded == document(proof.value, proof.control))
        val request = PhotoExportRequest(
            source = input, settings = settings(proof.reduced), edits = decoded, precision = id,
            sharpenPngOutput = proof.sharpen, sizedPrecision = proof.reduced
        )
        return Frozen(proof, encoded, PendingExport(
            ExportWorkspace.PHOTO, UUID.randomUUID().toString(), PendingExportPhase.PICKING,
            "image/png", "texture.png", request.encode()
        ))
    }

    private fun restore(item: Frozen, id: RegularPrecisionSource.Identity): PhotoExportRequest {
        val proof = item.proof
        val expected = document(proof.value, proof.control)
        check(EditDocumentCodec.decode(item.encodedDocument) == expected)
        val wire = item.pending.recipe
        val image = requireNotNull(PendingImageRecipe.decode(wire))
        val payload = JSONObject(image.payload)
        check(payload.getString("precisionSchema") == "srgb-png16-v1")
        check(payload.has("detail") == (proof.value != 0f))
        if (proof.value != 0f) {
            val bits = proof.value.toRawBits()
            val detail = if (proof.control == DevelopControl.SHARPEN) "0,0,$bits" else "0,0,0,$bits"
            check(payload.getString("detail") == detail)
        }
        check(payload.has("outputSharpening") == proof.sharpen)
        if (proof.sharpen) check(payload.getString("outputSharpening") == "linear-luma-v1")
        check(payload.has("sizedPrecisionVersion") == proof.reduced)
        if (proof.reduced) check(payload.getInt("sizedPrecisionVersion") == 2)
        val actual = requireNotNull(PhotoExportRequest.decode(item.pending))
        check(actual.encode() == wire)
        check(actual == PhotoExportRequest(
            source = input, settings = settings(proof.reduced), edits = expected, precision = id,
            sharpenPngOutput = proof.sharpen, sizedPrecision = proof.reduced
        )) { "Frozen request changed ${proof.label}" }
        check(EditDocumentCodec.encode(actual.edits) == item.encodedDocument)
        return actual
    }

    // Unlike ByteArrayOutputStream this sink can no longer be written after close.
    // Never expose the backing storage, even if a caller retains the stream.
    private class PngSink(private val limit: Int, private val time: Budget) : java.io.OutputStream() {
        private val buffer = ByteArrayOutputStream()
        private var closed = false
        private var refused = false

        private fun writable(count: Int) {
            if (closed || count !in 0..(limit - buffer.size())) {
                refused = true
                error("Late or excessive PNG write")
            }
            time.checkTime()
        }

        @Synchronized override fun write(value: Int) {
            writable(1)
            buffer.write(value)
        }

        @Synchronized override fun write(bytes: ByteArray, offset: Int, length: Int) {
            writable(length)
            buffer.write(bytes, offset, length)
        }

        @Synchronized override fun close() {
            closed = true
        }

        @Synchronized fun snapshot(): ByteArray {
            check(closed && !refused && buffer.size() > 0)
            time.checkTime()
            return buffer.toByteArray()
        }
    }

    private fun deliver(
        request: PhotoExportRequest, source: RegularPrecisionSource, proof: Reference, time: Budget
    ) {
        time.enter("write ${proof.label}")
        check(request.precision == source.identity)
        val scratch = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        time.checkTime()
        val output = PngSink((1 + 8 * proof.width) * proof.height + 16384, time)
        output.use {
            if (request.sizedPrecision) {
                val size = source.writeSizedNativeDelivery(
                    output, request.settings, PrecisionTiff16.ColorSpace.SRGB, request.edits,
                    scratch, null, request.sharpenPngOutput, time::checkTime
                )
                check(size.width == proof.width) { "Reduced width expected=${proof.width} actual=${size.width}" }
                check(size.height == proof.height) { "Reduced height expected=${proof.height} actual=${size.height}" }
            } else {
                val info = source.writeDevelopedPng(
                    output, request.edits, scratch, request.sharpenPngOutput, time::checkTime
                )
                check(info.width == proof.width) { "Original width expected=${proof.width} actual=${info.width}" }
                check(info.height == proof.height) { "Original height expected=${proof.height} actual=${info.height}" }
                check(info.hasAlpha) { "Original-size delivery lost alpha" }
            }
            time.checkTime()
        }
        time.checkTime()
        time.enter("decode ${proof.label}")
        val raw = decode(output.snapshot(), proof.width, proof.height, time)
        time.enter("samples ${proof.label}")
        val sites = if (proof.reduced) smallSites else fullSites
        check(proof.samples.size == sites.size)
        val stride = 1 + 8 * proof.width
        for (y in 0 until proof.height) {
            time.checkTime()
            val row = y * stride
            check(raw[row] == 0.toByte()) { "Unexpected filter on row $y" }
            for (x in 0 until proof.width) {
                val alpha = sample(raw, row + 1 + 8 * x + 6)
                check(alpha == 32769) { "Alpha at $x,$y expected=32769 actual=$alpha" }
            }
            for (i in sites.indices) {
                val x = sites[i]
                val expected = proof.samples[i]
                val tolerance = if (i == 2 || i == 8 || (proof.value == 0f && !proof.sharpen &&
                    !proof.reduced)) 0 else 1
                for (channel in 0..2) {
                    val actual = sample(raw, row + 1 + 8 * x + 2 * channel)
                    check(abs(actual - expected) <= tolerance) {
                        "${proof.label} x=$x y=$y channel=$channel expected=$expected actual=$actual limit=$tolerance"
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

    // Two square waves at 1/4 and 1/8 cycle per source pixel, flats, a one-pixel line and a step.
    private fun chart(time: Budget): ByteArray {
        val payload = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(payload)).use { data ->
            repeat(128) {
                time.checkTime()
                data.writeByte(0)
                for (x in 0 until 256) {
                    val high = when (x) {
                        in 8..39 -> x % 4 >= 2
                        in 160..223 -> x % 8 >= 4
                        else -> x == 80 || x >= 128
                    }
                    repeat(3) { data.writeShort(if (high) 49152 else 32768) }
                    data.writeShort(32769)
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
            val header = ByteBuffer.allocate(13).putInt(256).putInt(128).put(byteArrayOf(16, 6, 0, 0, 0))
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
