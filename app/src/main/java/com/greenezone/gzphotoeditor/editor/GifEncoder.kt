package com.greenezone.gzphotoeditor.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Debug
import android.util.Log
import java.io.BufferedOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

/** Aggregate wall/thread CPU time only; no source identifiers or per-frame records. */
internal class GifStageTiming {
    private var wallNanos = 0L
    private var cpuNanos = 0L
    private var cpuAvailable = true
    val wallNs get() = wallNanos
    val cpuNs get() = if (cpuAvailable) cpuNanos else -1L
    val wallMs get() = wallNanos / 1_000_000
    val cpuMs get() = if (cpuAvailable) cpuNanos / 1_000_000 else -1L

    fun <T> measure(block: () -> T): T {
        val wallStart = System.nanoTime()
        val cpuStart = Debug.threadCpuTimeNanos()
        try {
            return block()
        } finally {
            val cpuEnd = Debug.threadCpuTimeNanos()
            wallNanos += System.nanoTime() - wallStart
            if (cpuStart >= 0 && cpuEnd >= cpuStart) cpuNanos += cpuEnd - cpuStart
            else cpuAvailable = false
        }
    }
}

/**
 * One encoder input. Borrowed pixels are reader-owned opaque sRGB, valid only until
 * the next frame load. The encoder consumes them synchronously and retains no plane.
 */
internal sealed interface GifFramePixels {
    data class OwnedBitmap(val bitmap: Bitmap) : GifFramePixels

    data class BorrowedArgb(val width: Int, val height: Int, val pixels: IntArray) : GifFramePixels {
        init {
            require(width > 0 && height > 0 && width.toLong() * height <= MAX_STREAMING_GIF_PIXELS)
            require(pixels.size == width * height)
        }
    }

    fun release() {
        if (this is OwnedBitmap) bitmap.recycle()
    }
}

/** Streaming GIF89a writer with per-frame palettes or one shared color table. */
object GifEncoder {
    private const val MAX_DELAY_TICKS = 65535
    private const val MAX_PALETTE_SAMPLES = 32
    private val neutral = EditDocument()
    private fun OutputStream.byte(value: Int) { write(value and 255) }
    private fun OutputStream.short(value: Int) { byte(value); byte(value shr 8) }
    private fun OutputStream.ascii(value: String) { write(value.toByteArray(Charsets.US_ASCII)) }

    /** The dictionary and GIF data sub-block buffer are reused for the whole export. */
    internal class LzwWriter(private val out: OutputStream, private val cancel: (() -> Unit)?) {
        // The 20-bit joined key and 12-bit nonzero code share one dictionary entry.
        private val dictionary = IntArray(8192)
        private val block = ByteArray(255)
        private var length = 0
        private var bits = 0
        private var used = 0
        private var width = 9
        private fun emitByte(n: Int) {
            block[length++] = n.toByte()
            if (length == 255) flushBlock()
        }
        private fun flushBlock() {
            if (length > 0) {
                out.write(length)
                out.write(block, 0, length)
                length = 0
            }
        }
        private fun code(n: Int) {
            bits = bits or (n shl used)
            used += width
            while (used >= 8) {
                emitByte(bits and 255)
                bits = bits ushr 8
                used -= 8
            }
        }

        fun write(data: ByteArray) {
            bits = 0; used = 0; width = 9
            dictionary.fill(0)
            code(256)
            var next = 258
            var prefix = data[0].toInt() and 255
            for (i in 1 until data.size) {
                if ((i and 65535) == 0) cancel?.invoke()
                val value = data[i].toInt() and 255
                val joined = (prefix shl 8) or value
                var slot = (joined * -1640531527) ushr 19
                var entry = dictionary[slot]
                while (entry != 0 && (entry ushr 12) != joined) {
                    slot = (slot + 1) and 8191
                    entry = dictionary[slot]
                }
                if (entry != 0) prefix = entry and 4095
                else {
                    code(prefix)
                    if (next < 4096) {
                        dictionary[slot] = (joined shl 12) or next
                        next++
                        // The encoder creates each entry one code before the GIF decoder.
                        if (next > (1 shl width) && width < 12) width++
                    } else {
                        code(256)
                        dictionary.fill(0)
                        next = 258; width = 9
                    }
                    prefix = value
                }
            }
            code(prefix)
            if (next == (1 shl width) && width < 12) width++
            code(257)
            if (used > 0) emitByte(bits and 255)
            flushBlock()
            out.write(0)
        }
    }

    /** One shared composition recipe for animated preview and final GIF frames. */
    fun renderFrame(source: Bitmap, doc: GifDocument, maxEdge: Int? = null,
                    cancel: (() -> Unit)? = null, timedCaption: GifTimedCaption? = null): Bitmap =
        renderFrame(source, doc, maxEdge, cancel, null, listOfNotNull(timedCaption?.let { GifCaptionPresentation(it) }))

    internal fun renderCaptionFrame(source: Bitmap, doc: GifDocument, maxEdge: Int? = null,
                                    cancel: (() -> Unit)? = null, appearance: GifCaptionStack?,
                                    colors: ImagePipeline.GifColors? = null): Bitmap =
        renderFrame(source, doc, maxEdge, cancel, colors, appearance?.layers.orEmpty())

    private fun renderFrame(
        source: Bitmap, doc: GifDocument, maxEdge: Int?, cancel: (() -> Unit)?,
        colors: ImagePipeline.GifColors?, overlays: List<GifCaptionPresentation>
    ): Bitmap {
        require(source.width > 0 && source.height > 0 && !source.isRecycled)
        val (w, h) = GifMath.dimensions(doc, maxEdge)
        require(w.toLong() * h <= 16_777_216L) { "Choose a smaller export size for this canvas" }
        val target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var edited: Bitmap? = null
        try {
            val input = if (doc.edits == neutral) source
                else ImagePipeline.render(source, doc.edits, colors, cancel)
            edited = input
            val canvas = Canvas(target)
            if (doc.video?.isGif != true) canvas.drawColor(Color.BLACK)
            val scale = if (doc.fit == GifFit.FIT) {
                min(w.toFloat() / input.width, h.toFloat() / input.height)
            } else max(w.toFloat() / input.width, h.toFloat() / input.height)
            val rw = input.width * scale
            val rh = input.height * scale
            canvas.drawBitmap(input, null,
                RectF((w - rw) / 2f, (h - rh) / 2f, (w + rw) / 2f, (h + rh) / 2f),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            for (overlay in overlays) {
                when (overlay.caption.kind) {
                    GifTimedOverlayKind.TEXT -> CreativeRaster.drawIntoCanvas(canvas,
                        CreativeDocument(text = listOf(TextOverlay(content = overlay.caption.text,
                            y = overlay.placement.centerY(), width = .9f,
                            size = overlay.textSizePercent?.let { .075f * (it / 100f) } ?: .075f,
                            bold = true, outline = .14f,
                            color = overlay.tone.color))), w, h, cancel)
                    GifTimedOverlayKind.COLOR_BAR -> drawTimedBar(canvas, w, h, overlay, cancel)
                }
            }
            return target
        } catch (failed: Throwable) {
            target.recycle()
            throw failed
        } finally {
            if (edited != null && edited !== source) edited.recycle()
        }
    }

    private fun GifCaptionPlacement.centerY(): Float = when (this) {
        GifCaptionPlacement.TOP -> .16f
        GifCaptionPlacement.CENTER -> .5f
        GifCaptionPlacement.BOTTOM -> .84f
    }

    private fun drawTimedBar(canvas: Canvas, width: Int, height: Int, appearance: GifCaptionPresentation,
                             cancel: (() -> Unit)?) {
        cancel?.invoke()
        if (appearance.barOpacityPercent == 0) return
        val center = appearance.placement.centerY() * height
        val size = appearance.colorBarSize
        val halfHeight = (height * (size?.heightPercent?.div(200f) ?: .045f)).coerceAtLeast(.5f)
        val halfWidth = size?.widthPercent?.div(200f)
        val left = halfWidth?.let { .5f - it } ?: .125f
        val right = halfWidth?.let { .5f + it } ?: .875f
        canvas.drawRect(width * left, (center - halfHeight).coerceAtLeast(0f),
            width * right, (center + halfHeight).coerceAtMost(height.toFloat()),
            Paint().apply {
                color = appearance.tone.color
                alpha = (appearance.barOpacityPercent * 255 + 50) / 100
            })
    }

    /** Caller owns output stream; loader transfers ownership of each temporary bitmap. */
    fun write(
        output: OutputStream,
        doc: GifDocument,
        cancel: (() -> Unit)? = null,
        loader: (position: Int) -> Bitmap
    ) {
        require(doc.video == null && GifMath.valid(doc))
        val plan = doc.photoPlayback()
        if (plan == null) {
            writeFrames(output, doc, doc.frames.size, doc.delayMs, cancel, loader = loader)
        } else {
            val positions = requireNotNull(doc.photoTrack).frames.mapIndexed { index, frame -> frame.id to index }.toMap()
            writeFrames(output, doc, plan.size, doc.delayMs, cancel,
                delayAt = { plan[it].delayCentiseconds * 10 }) { index ->
                loader(positions.getValue(plan[index].frame.id))
            }
        }
    }

    /** Stream frames from either a photo sequence or a timestamped native video decoder. */
    fun writeFrames(
        output: OutputStream,
        doc: GifDocument,
        frameCount: Int,
        frameDelayMs: Int,
        cancel: (() -> Unit)? = null,
        delayAt: (Int) -> Int = { frameDelayMs },
        loader: (position: Int) -> Bitmap
    ) {
        writeSourceFrames(output, doc, frameCount, frameDelayMs, cancel, delayAt) { index ->
            GifFramePixels.OwnedBitmap(loader(index))
        }
    }

    private data class PaletteSample(val sourceIndex: Int, val appearance: GifCaptionStack?)

    private fun paletteSamples(frameCount: Int, captions: GifCaptionSchedule?): List<PaletteSample> {
        if (captions != null && captions.outputFrameCount <= MAX_PALETTE_SAMPLES) {
            return (0 until frameCount).flatMap { index ->
                captions.periodParts(index).map { PaletteSample(index, it.appearance) }
            }
        }
        val samples = linkedSetOf<PaletteSample>()
        val sourceSlots = if (captions == null) MAX_PALETTE_SAMPLES else MAX_PALETTE_SAMPLES * 3 / 4
        val count = min(frameCount, sourceSlots)
        // Include both ends and cover the frame order even when a single hold dominates the duration.
        repeat(count) { slot ->
            val index = slot * (frameCount - 1) / (count - 1).coerceAtLeast(1)
            samples += PaletteSample(index, captions?.periodParts(index)?.first()?.appearance)
        }
        if (captions != null) {
            val remaining = MAX_PALETTE_SAMPLES - samples.size
            // Also sample output time so changes within a held picture can contribute.
            repeat(remaining) { slot ->
                val tick = slot * (captions.duration - 1) / (remaining - 1).coerceAtLeast(1)
                val part = requireNotNull(captions.partAt(tick))
                samples += PaletteSample(part.sourceIndex, part.appearance)
            }
        }
        return samples.toList()
    }

    private fun composeSource(
        source: Bitmap, doc: GifDocument, width: Int, height: Int, colors: ImagePipeline.GifColors?,
        appearance: GifCaptionStack?, cancel: (() -> Unit)?
    ): Bitmap {
        // Photo sequences composite transparent input onto the same black canvas as preview.
        val needsPhotoBackground = doc.video == null && source.hasAlpha()
        return if (source.width == width && source.height == height && doc.edits == neutral &&
            !needsPhotoBackground && appearance == null) source
        else renderFrame(source, doc, maxEdge = null, cancel = cancel, colors = colors,
            overlays = appearance?.layers.orEmpty())
    }

    private fun captionSchedule(
        doc: GifDocument, frameCount: Int, delayAt: (Int) -> Int
    ): GifCaptionSchedule? {
        val captions = doc.timedCaptions?.let { GifCaptionSchedule(frameCount, delayAt, it) }
        require(captions == null || captions.outputFrameCount <= GifVideoMath.MAX_OUTPUT_FRAMES) {
            "Timed captions exceed the GIF frame limit. Shorten the source or remove a caption."
        }
        return captions
    }

    /** Consume up to 32 rendered samples and keep only their shared palette and index mapping. */
    internal fun prepareSharedPalette(
        doc: GifDocument, frameCount: Int, delayAt: (Int) -> Int, cancel: (() -> Unit)?,
        loader: (position: Int) -> GifFramePixels
    ): GifPalette {
        require(doc.encodingPalette.sharedAdaptive && frameCount in 1..GifVideoMath.MAX_OUTPUT_FRAMES)
        val (width, height) = GifMath.dimensions(doc)
        require(width.toLong() * height <= 16_777_216L) { "Choose a smaller export size for this canvas" }
        val captions = captionSchedule(doc, frameCount, delayAt)
        val colors = ImagePipeline.GifColors.forGrade(doc.edits.grade)
        val borrowAllowed = supportsBorrowedGifArgb(doc)
        val palette = GifPalette(width, cancel, reserveTransparency = doc.video?.isGif == true,
            options = doc.encodingPalette)
        val samples = paletteSamples(frameCount, captions).sortedBy { it.sourceIndex }.groupBy { it.sourceIndex }
        for ((index, appearances) in samples) {
            cancel?.invoke()
            val source = loader(index)
            try {
                when (source) {
                    is GifFramePixels.BorrowedArgb -> {
                        require(source.width == width && source.height == height && borrowAllowed && captions == null)
                        palette.sample(source)
                    }
                    is GifFramePixels.OwnedBitmap -> {
                        for (sample in appearances) {
                            cancel?.invoke()
                            val target = composeSource(source.bitmap, doc, width, height, colors, sample.appearance, cancel)
                            try {
                                palette.sample(target)
                            } finally {
                                if (target !== source.bitmap) target.recycle()
                            }
                        }
                    }
                }
            } finally {
                source.release()
            }
        }
        palette.finishShared()
        return palette
    }

    internal fun writeSourceFrames(
        output: OutputStream,
        doc: GifDocument,
        frameCount: Int,
        frameDelayMs: Int,
        cancel: (() -> Unit)? = null,
        delayAt: (Int) -> Int = { frameDelayMs },
        loader: (position: Int) -> GifFramePixels
    ): Int = writeSourceFrames(output, doc, frameCount, frameDelayMs, cancel, delayAt, null, loader)

    internal fun writeSourceFrames(
        output: OutputStream,
        doc: GifDocument,
        frameCount: Int,
        frameDelayMs: Int,
        cancel: (() -> Unit)?,
        delayAt: (Int) -> Int,
        preparedAdaptivePalette: GifPalette?,
        loader: (position: Int) -> GifFramePixels
    ): Int {
        require(frameCount in 1..GifVideoMath.MAX_OUTPUT_FRAMES)
        val (w, h) = GifMath.dimensions(doc)
        require(w.toLong() * h <= 16_777_216L) { "Choose a smaller export size for this canvas" }
        val totalTiming = GifStageTiming()
        val loaderTiming = GifStageTiming()
        val renderTiming = GifStageTiming()
        val paletteTiming = GifStageTiming()
        val encodeTiming = GifStageTiming()
        val sinkTiming = GifStageTiming()
        var borrowedArgbFrames = 0
        val borrowAllowed = supportsBorrowedGifArgb(doc)
        val captions = captionSchedule(doc, frameCount, delayAt)
        val colors = totalTiming.measure {
            val colors = ImagePipeline.GifColors.forGrade(doc.edits.grade)
            // Separate the encoder's work from calls into its buffered/staged sink.
            // The caller still owns close and measures physical file flush/close separately.
            val measuredSink = object : OutputStream() {
                override fun write(value: Int) = sinkTiming.measure { output.write(value) }
                override fun write(bytes: ByteArray, offset: Int, length: Int) =
                    sinkTiming.measure { output.write(bytes, offset, length) }
                override fun flush() = sinkTiming.measure { output.flush() }
            }
            val stream = BufferedOutputStream(measuredSink, 64 * 1024)
            val writer = LzwWriter(stream, cancel)
            val palette = if (doc.encodingPalette.sharedAdaptive) {
                preparedAdaptivePalette ?: paletteTiming.measure {
                    prepareSharedPalette(doc, frameCount, delayAt, cancel, loader)
                }
            } else GifPalette(w, cancel, reserveTransparency = doc.video?.isGif == true, options = doc.encodingPalette)
            val pixels = ByteArray(w * h)
            val table = ByteArray(256 * 3)
            val sharedTable = doc.encodingPalette.sharedTable
            fun populateTable() {
                palette.colors.forEachIndexed { index, color ->
                    table[index * 3] = (color ushr 16).toByte()
                    table[index * 3 + 1] = (color ushr 8).toByte()
                    table[index * 3 + 2] = color.toByte()
                }
            }
            encodeTiming.measure {
                stream.ascii("GIF89a")
                stream.short(w); stream.short(h)
                // Keep the logical background at the same index as the GCE transparency.
                stream.byte(if (sharedTable) 0xf7 else 0xf0); stream.byte(0); stream.byte(0)
                if (sharedTable) {
                    populateTable()
                    stream.write(table)
                } else stream.write(ByteArray(6))
                if (doc.loopCount >= 0) {
                    stream.byte(0x21); stream.byte(0xff); stream.byte(11)
                    stream.ascii("NETSCAPE2.0")
                    stream.byte(3); stream.byte(1); stream.short(doc.loopCount); stream.byte(0)
                }
            }
            for (i in 0 until frameCount) {
                cancel?.invoke()
                val source = loaderTiming.measure { loader(i) }
                val sourceBitmap = (source as? GifFramePixels.OwnedBitmap)?.bitmap
                try {
                    val parts = captions?.periodParts(i)
                    for (part in 0 until (parts?.size ?: 1)) {
                        if (part > 0) cancel?.invoke()
                        val cue = parts?.get(part)
                        var target: Bitmap? = null
                        try {
                            if (sourceBitmap != null) {
                                target = renderTiming.measure {
                                    composeSource(sourceBitmap, doc, w, h, colors, cue?.appearance, cancel)
                                }
                            }
                            paletteTiming.measure {
                                when (source) {
                                    is GifFramePixels.OwnedBitmap -> palette.index(requireNotNull(target), pixels)
                                    is GifFramePixels.BorrowedArgb -> {
                                        require(source.width == w && source.height == h && borrowAllowed &&
                                            captions == null)
                                        palette.index(source, pixels)
                                        borrowedArgbFrames++
                                    }
                                }
                                if (!sharedTable) populateTable()
                            }
                            encodeTiming.measure {
                                var ticks = cue?.delay ?: GifCaptionSchedule.toTicks(delayAt(i))
                                while (ticks > 0) {
                                    // Readers treat a one-tick hold as a fallback. Borrow a tick for the final block.
                                    val hold = if (ticks == MAX_DELAY_TICKS + 1) MAX_DELAY_TICKS - 1
                                        else min(MAX_DELAY_TICKS, ticks)
                                    stream.byte(0x21); stream.byte(0xf9); stream.byte(4)
                                    stream.byte(if (palette.transparent) 0x09 else 0x04)
                                    stream.short(hold); stream.byte(0); stream.byte(0)
                                    stream.byte(0x2c); stream.short(0); stream.short(0)
                                    stream.short(w); stream.short(h); stream.byte(if (sharedTable) 0 else 0x87)
                                    if (!sharedTable) stream.write(table)
                                    stream.byte(8)
                                    writer.write(pixels)
                                    ticks -= hold
                                }
                            }
                        } finally {
                            if (target != null && target !== sourceBitmap) target.recycle()
                        }
                    }
                } finally {
                    source.release()
                }
            }
            encodeTiming.measure {
                stream.byte(0x3b)
                stream.flush()
            }
            colors
        }
        Log.d("GzGifEncodeStage",
            "frames=$frameCount canvas=${w}x$h loaderMs=${loaderTiming.wallMs} loaderCpuMs=${loaderTiming.cpuMs} " +
                "renderMs=${renderTiming.wallMs} renderCpuMs=${renderTiming.cpuMs} " +
                "paletteMs=${paletteTiming.wallMs} paletteCpuMs=${paletteTiming.cpuMs} " +
                "lzwOutputMs=${encodeTiming.wallMs} lzwOutputCpuMs=${encodeTiming.cpuMs} " +
                "sinkCallMs=${sinkTiming.wallMs} sinkCallCpuMs=${sinkTiming.cpuMs} " +
                "lzwExclusiveMs=${(encodeTiming.wallNs - sinkTiming.wallNs).coerceAtLeast(0) / 1_000_000} " +
                "lzwExclusiveCpuMs=${if (encodeTiming.cpuNs < 0 || sinkTiming.cpuNs < 0) -1 else
                    (encodeTiming.cpuNs - sinkTiming.cpuNs).coerceAtLeast(0) / 1_000_000} " +
                "colorCacheHits=${colors?.hits ?: 0} colorCacheMisses=${colors?.misses ?: 0} " +
                "totalMs=${totalTiming.wallMs} totalCpuMs=${totalTiming.cpuMs} borrowedArgbFrames=$borrowedArgbFrames")
        return borrowedArgbFrames
    }
}
