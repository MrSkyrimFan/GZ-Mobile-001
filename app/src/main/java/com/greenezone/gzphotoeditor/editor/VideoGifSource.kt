package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class GifVideoClip(
    val uri: String,
    val durationMs: Long,
    val startMs: Long = 0,
    val endMs: Long = durationMs,
    val fps: Int = 0,
    val speedPercent: Int = 100,
    val reverse: Boolean = false,
    val width: Int = 480,
    val height: Int = 480,
    val sourceTimesMs: List<Long> = emptyList(),
    val isGif: Boolean = false,
    val loopCount: Int = -1,
    val displayWidth: Int? = null,
    val displayHeight: Int? = null,
    val pingPong: Boolean = false,
    val fingerprint: GifVideoFingerprint? = null,
    val segments: GifVideoSegments? = null,
    val frameHolds: GifVideoFrameHolds? = null
) {
    internal val hasFrameHolds get() = frameHolds != null || segments?.hasFrameHolds == true
    internal val schedule by lazy { GifVideoMath.schedule(this) }
    internal val hasCorrectedGeometry get() = displayWidth != null && displayHeight != null

    internal fun frameSize(edge: Int): Pair<Int, Int> {
        val rasterWidth = displayWidth ?: width
        val rasterHeight = displayHeight ?: height
        val scale = minOf(1.0, edge.toDouble() / maxOf(rasterWidth, rasterHeight))
        return (rasterWidth * scale).roundToInt().coerceAtLeast(1) to
            (rasterHeight * scale).roundToInt().coerceAtLeast(1)
    }
}

/** Timestamps and delays are kept together so reversing variable-rate footage also
 * reverses its holds. Round cumulative time once per boundary to avoid playback drift. */
internal data class GifSchedule(val times: List<Long>, val delays: List<Int>, val segments: List<String>? = null)

object GifVideoMath {
    private const val MAX_VIDEO_EDGE = 65_535
    const val MAX_CLIP_MS = 86_400_000L
    const val MAX_OUTPUT_FRAMES = 150_000
    val FRAME_RATES = listOf(0, 4, 6, 8, 10, 12, 15, 20, 24, 30)
    val SPEEDS = listOf(50, 100, 200)

    /** Keep the selected rate and clamp authored trims to the frame budget. */
    internal fun maxTrimDurationMs(clip: GifVideoClip, fps: Int = clip.fps): Long {
        require(fps in FRAME_RATES)
        if (fps == 0 && clip.sourceTimesMs.isNotEmpty()) return clip.durationMs
        val effective = if (fps == 0) 24 else fps
        val cap = if (clip.pingPong) (MAX_OUTPUT_FRAMES + 2) / 2 else MAX_OUTPUT_FRAMES
        return minOf(clip.durationMs, cap * 1_000L / effective)
    }

    fun fitsFrameBudget(clip: GifVideoClip, fps: Int = clip.fps): Boolean {
        clip.segments?.let { track ->
            if (clip.frameHolds != null || fps !in FRAME_RATES ||
                track.items.any { it.startMs < clip.startMs || it.endMs > clip.endMs }) return false
            val span = track.items.sumOf { it.endMs - it.startMs }
            val extraTicks = track.items.sumOf { segment -> segment.frameHolds?.items?.sumOf { it.extraTicks } ?: 0 }
            if (!withinHeldDuration(span, extraTicks, clip.speedPercent)) return false
            val limit = if (clip.pingPong) (MAX_OUTPUT_FRAMES + 2) / 2 else MAX_OUTPUT_FRAMES
            val estimated = track.items.sumOf { segment -> estimateFrames(clip, fps, segment.startMs, segment.endMs) }
            // A later split or sampling change can turn any hold into an extra pinned frame.
            val reserved = track.items.sumOf { it.frameHolds?.items?.size ?: 0 }
            return estimated + reserved <= limit
        }
        if (fps !in FRAME_RATES || clip.endMs <= clip.startMs ||
            clip.endMs - clip.startMs > maxTrimDurationMs(clip, fps)) return false
        clip.frameHolds?.let { holds ->
            val durationFits = withinHeldDuration(clip.endMs - clip.startMs, holds.items.sumOf { it.extraTicks },
                clip.speedPercent)
            val cap = if (clip.pingPong) (MAX_OUTPUT_FRAMES + 2) / 2 else MAX_OUTPUT_FRAMES
            return durationFits && holds.items.all { it.sourceTimeMs in clip.startMs until clip.endMs } &&
                estimateFrames(clip, fps, clip.startMs, clip.endMs) + holds.items.size <= cap
        }
        if (!clip.pingPong || fps != 0 || clip.sourceTimesMs.isEmpty()) return true
        val source = clip.sourceTimesMs
        val first = source.binarySearch(clip.startMs).let { if (it >= 0) it + 1 else -it - 1 }
        val last = source.binarySearch(clip.endMs).let { if (it >= 0) it else -it - 1 }
        val originalFrames = 1 + (last - first).coerceAtLeast(0)
        return originalFrames <= (MAX_OUTPUT_FRAMES + 2) / 2
    }

    private fun withinHeldDuration(spanMs: Long, extraTicks: Int, speedPercent: Int): Boolean =
        spanMs * 100L + extraTicks * 10L * speedPercent <= MAX_CLIP_MS * 100L

    private fun estimateFrames(clip: GifVideoClip, fps: Int, startMs: Long, endMs: Long): Int {
        val source = clip.sourceTimesMs
        if (fps == 0 && source.isNotEmpty()) {
            val first = source.binarySearch(startMs).let { if (it >= 0) it + 1 else -it - 1 }
            val last = source.binarySearch(endMs).let { if (it >= 0) it else -it - 1 }
            return 1 + (last - first).coerceAtLeast(0)
        }
        val rate = if (fps == 0) 24 else fps
        return ((endMs - startMs) * rate / 1000.0).roundToInt().coerceAtLeast(1)
    }

    /** The dragged endpoint stops at the limit; the opposite endpoint stays put. */
    internal fun trimWithinFrameBudget(
        clip: GifVideoClip,
        requestedMs: Long,
        movingEnd: Boolean,
        gestureHolds: GifVideoFrameHolds? = clip.frameHolds
    ): GifVideoClip {
        val maxSpan = maxTrimDurationMs(clip)
        val wanted = if (movingEnd) {
            requestedMs.coerceIn(clip.startMs + 1, minOf(clip.durationMs, clip.startMs + maxSpan))
        } else {
            requestedMs.coerceIn(maxOf(0L, clip.endMs - maxSpan), clip.endMs - 1)
        }
        fun withEndpoint(value: Long): GifVideoClip {
            val start = if (movingEnd) clip.startMs else value
            val end = if (movingEnd) value else clip.endMs
            return clip.copy(startMs = start, endMs = end, frameHolds = gestureHolds?.inRange(start, end))
        }
        val candidate = withEndpoint(wanted)
        if (fitsFrameBudget(candidate)) return candidate
        val original = if (movingEnd) clip.endMs else clip.startMs
        var allowed = 0L
        var exceeded = kotlin.math.abs(wanted - original)
        val direction = if (movingEnd) 1 else -1
        while (exceeded - allowed > 1L) {
            val middle = (exceeded + allowed) / 2
            if (fitsFrameBudget(withEndpoint(original + direction * middle))) allowed = middle
            else exceeded = middle
        }
        return withEndpoint(original + direction * allowed)
    }

    internal fun resolveDisplaySize(
        width: Int, height: Int, aspect: Pair<Double, Double>?, sideways: Boolean
    ): Pair<Int, Int> {
        val displayWidth = if (aspect == null) width.toDouble() else width * aspect.first / aspect.second
        if (displayWidth > MAX_VIDEO_EDGE || height > MAX_VIDEO_EDGE) {
            throw IOException("This video's display dimensions exceed the GIF limit of 65,535 pixels per side.")
        }
        val rasterWidth = displayWidth.roundToInt().coerceAtLeast(1)
        return if (sideways) height to rasterWidth else rasterWidth to height
    }

    fun valid(clip: GifVideoClip): Boolean =
        clip.uri.startsWith("content://") && clip.uri.length <= 4096 &&
        clip.durationMs in 1..MAX_CLIP_MS && clip.startMs in 0 until clip.endMs &&
        clip.endMs <= clip.durationMs && clip.fps in FRAME_RATES && clip.speedPercent in SPEEDS &&
        clip.width in 1..MAX_VIDEO_EDGE && clip.height in 1..MAX_VIDEO_EDGE &&
        ((clip.displayWidth == null && clip.displayHeight == null) ||
            (clip.displayWidth != null && clip.displayWidth in 1..MAX_VIDEO_EDGE &&
                clip.displayHeight != null && clip.displayHeight in 1..MAX_VIDEO_EDGE)) &&
        clip.sourceTimesMs.size <= MAX_OUTPUT_FRAMES && clip.loopCount in -1..65535 &&
        fitsFrameBudget(clip)

    internal fun schedule(clip: GifVideoClip): GifSchedule {
        require(valid(clip))
        clip.segments?.let { return scheduleSegments(clip, it) }
        val span = clip.endMs - clip.startMs
        val source = clip.sourceTimesMs
        val times = ArrayList<Long>()
        val delays = ArrayList<Int>()
        var tick = 0L
        var current = clip.startMs
        fun accept(next: Long, last: Boolean = false) {
            if (next <= current) return
            val boundary = Math.round((next - clip.startMs) * 10.0 / clip.speedPercent)
            // Widely used GIF players reinterpret sub-20ms delays as 100ms.
            // Sample high-rate motion within that limit, retaining the complete duration.
            val delay = boundary - tick
            if (!last && delay < 2) return
            if (last && delay < 2 && delays.isNotEmpty()) {
                delays[delays.lastIndex] += (delay * 10).toInt()
            } else {
                times.add(current)
                delays.add((delay.coerceAtLeast(2) * 10).toInt())
            }
            tick = boundary
            current = next
        }
        if (clip.fps == 0 && source.isNotEmpty()) {
            var i = source.binarySearch(clip.startMs).let { if (it >= 0) it + 1 else -it - 1 }
            while (i < source.size && source[i] < clip.endMs) accept(source[i++])
        } else {
            val fps = if (clip.fps == 0) 24 else clip.fps
            val count = (span * fps / 1000.0).roundToInt().coerceAtLeast(1)
            require(count <= MAX_OUTPUT_FRAMES) {
                "Clip is too long for this FPS. Trim the clip or lower FPS."
            }
            for (i in 1 until count) accept(clip.startMs + span * i / count)
        }
        accept(clip.endMs, last = true)
        val adjusted = clip.frameHolds?.let {
            insertFrameHolds(times, delays, clip.startMs, clip.endMs, it, 0L, clip.speedPercent)
        } ?: GifSchedule(times, delays)
        val ordered = if (clip.reverse) GifSchedule(adjusted.times.asReversed(), adjusted.delays.asReversed())
            else adjusted
        if (!clip.pingPong || ordered.times.size < 3) return ordered
        return GifSchedule(
            ordered.times + ordered.times.subList(1, ordered.times.lastIndex).asReversed(),
            ordered.delays + ordered.delays.subList(1, ordered.delays.lastIndex).asReversed()
        )
    }

    private fun scheduleSegments(clip: GifVideoClip, track: GifVideoSegments): GifSchedule {
        val times = ArrayList<Long>()
        val delays = ArrayList<Int>()
        val identities = ArrayList<String>()
        var sourceElapsed = 0L
        var roundedTicks = 0L
        for (segment in track.items) {
            var current = segment.startMs
            val firstFrame = times.size
            fun accept(next: Long, last: Boolean = false) {
                if (next <= current) return
                val boundary = Math.round((sourceElapsed + next - segment.startMs) * 10.0 / clip.speedPercent)
                val hold = boundary - roundedTicks
                if (!last && hold < 2) return
                if (last && hold < 2 && times.size > firstFrame) {
                    delays[delays.lastIndex] += (hold * 10).toInt()
                } else {
                    times.add(current)
                    delays.add((hold.coerceAtLeast(2L) * 10L).toInt())
                    identities.add(segment.id)
                }
                roundedTicks = boundary
                current = next
            }
            val source = clip.sourceTimesMs
            if (clip.fps == 0 && source.isNotEmpty()) {
                var index = source.binarySearch(segment.startMs).let { if (it >= 0) it + 1 else -it - 1 }
                while (index < source.size && source[index] < segment.endMs) accept(source[index++])
            } else {
                val rate = if (clip.fps == 0) 24 else clip.fps
                val span = segment.endMs - segment.startMs
                val count = (span * rate / 1000.0).roundToInt().coerceAtLeast(1)
                for (index in 1 until count) accept(segment.startMs + span * index / count)
            }
            accept(segment.endMs, last = true)
            segment.frameHolds?.let { holds ->
                val tailTimes = times.subList(firstFrame, times.size)
                val tailDelays = delays.subList(firstFrame, delays.size)
                val adjusted = insertFrameHolds(tailTimes, tailDelays, segment.startMs, segment.endMs,
                    holds, sourceElapsed, clip.speedPercent)
                tailTimes.clear()
                tailDelays.clear()
                identities.subList(firstFrame, identities.size).clear()
                times.addAll(adjusted.times)
                delays.addAll(adjusted.delays)
                repeat(adjusted.times.size) { identities.add(segment.id) }
            }
            sourceElapsed += segment.endMs - segment.startMs
        }

        fun <T> order(input: List<T>): List<T> {
            val forward = if (clip.reverse) input.asReversed() else input
            return if (clip.pingPong && input.size > 2)
                forward + forward.subList(1, forward.lastIndex).asReversed() else forward
        }
        return GifSchedule(order(times), order(delays), order(identities))
    }

    private fun insertFrameHolds(
        baseTimes: List<Long>,
        baseDelays: List<Int>,
        startMs: Long,
        endMs: Long,
        holds: GifVideoFrameHolds,
        sourceElapsed: Long,
        speedPercent: Int
    ): GifSchedule {
        val times = ArrayList<Long>(baseTimes.size + holds.items.size)
        val delays = ArrayList<Int>(baseTimes.size + holds.items.size)
        var pin = 0
        fun sourceTick(atMs: Long) = Math.round((sourceElapsed + atMs - startMs) * 10.0 / speedPercent)

        for (i in baseTimes.indices) {
            var time = baseTimes[i]
            val lastTime = baseTimes.getOrNull(i + 1) ?: endMs
            val firstTick = sourceTick(time)
            val endTick = baseDelays[i] / 10
            var cursor = 0
            var extra = 0
            while (pin < holds.items.size && holds.items[pin].sourceTimeMs < lastTime) {
                val hold = holds.items[pin++]
                if (hold.sourceTimeMs != time) {
                    // A pin filtered by the current FPS becomes a real frame inside
                    // the old interval. The prior unheld sample still gets two ticks.
                    val split = (sourceTick(hold.sourceTimeMs) - firstTick).coerceIn(2L, endTick.toLong()).toInt()
                    times.add(time)
                    delays.add((split - cursor + extra) * 10)
                    cursor = split
                    time = hold.sourceTimeMs
                }
                extra = hold.extraTicks
            }
            times.add(time)
            delays.add((endTick - cursor + extra) * 10)
        }
        return GifSchedule(times, delays)
    }

    internal fun reverseStartFrame(clip: GifVideoClip, position: Int, playing: Boolean): Int {
        if (!playing) return 0
        val count = frameCount(clip)
        if (count < 2) return 0
        val frame = position.coerceIn(0, count - 1)
        if (!clip.pingPong) return if (frame > 0) count - 1 - frame else 0

        // Reflect the cycle around its turn, preserving the occurrence and segment at the playhead.
        return (count / 2 - frame + count) % count
    }

    fun frameCount(clip: GifVideoClip) = clip.schedule.times.size
    fun frameTimesMs(clip: GifVideoClip): List<Long> = clip.schedule.times
    fun frameDelaysMs(clip: GifVideoClip): List<Int> = clip.schedule.delays
    fun frameDelayMs(clip: GifVideoClip, index: Int): Int = clip.schedule.delays[index]
    fun gifDelayMs(clip: GifVideoClip): Int = frameDelayMs(clip, 0)
    fun defaultClip(uri: String, durationMs: Long) = GifVideoClip(uri, durationMs)
}

interface GifFrameReader : Closeable {
    fun frame(atMs: Long, edge: Int): Bitmap
}

internal const val MAX_STREAMING_GIF_PIXELS = 2_073_600L
private val neutralGifEdits = EditDocument()

internal fun supportsBorrowedGifArgb(doc: GifDocument): Boolean {
    val clip = doc.video ?: return false
    return !clip.isGif && !clip.reverse && !clip.pingPong && clip.segments == null && !clip.hasFrameHolds &&
        clip.sourceTimesMs.isNotEmpty() && doc.size == GifSize.SOURCE && doc.aspect == GifAspect.SOURCE && doc.edits == neutralGifEdits &&
        doc.timedCaptions == null
}

object VideoGifSource {
    private fun isGif(context: Context, uri: Uri): Boolean =
        context.contentResolver.openInputStream(uri)?.buffered()?.use {
            val header = ByteArray(6)
            java.io.DataInputStream(it).readFully(header)
            String(header, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a")
        } ?: throw IOException("Cannot open source")

    fun document(context: Context, uri: Uri, checkActive: () -> Unit = {}): GifDocument {
        val clip = inspect(context, uri, checkActive)
        return GifDocument(video = clip, forever = clip.loopCount == 0,
            repeatCount = clip.loopCount.takeIf { it > 0 })
    }

    fun inspect(context: Context, uri: Uri, checkActive: () -> Unit = {}): GifVideoClip {
        checkActive()
        require(uri.scheme == "content")
        if (isGif(context, uri)) {
            return context.contentResolver.openInputStream(uri)!!.buffered().use {
                GifSourceMetadata.read(it, uri.toString(), checkActive)
            }
        }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            fun meta(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0L
            val containerDuration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            require(w > 0 && h > 0) { "This file has no readable video track" }
            val clip = withVideoTrack(context, uri) { extractor, format ->
                requireHdrDecode(format, reader, w, h)
                val duration = durationMs(format) ?: containerDuration
                require(duration > 0) { "This video has no readable duration" }
                val rotation = format.integer(MediaFormat.KEY_ROTATION)
                    ?: meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
                val sideways = rotation.mod(180) != 0
                val trackWidth = format.integer(MediaFormat.KEY_WIDTH)?.takeIf { it > 0 } ?: w
                val trackHeight = format.integer(MediaFormat.KEY_HEIGHT)?.takeIf { it > 0 } ?: h
                val coded = if (sideways) trackHeight to trackWidth else trackWidth to trackHeight
                val display = displaySize(context, uri, format, trackWidth, trackHeight, sideways)
                    .takeUnless { it == coded }
                GifVideoClip(uri.toString(), duration, width = coded.first, height = coded.second,
                    sourceTimesMs = sampleTimes(extractor, duration, checkActive),
                    displayWidth = display?.first, displayHeight = display?.second)
            }
            require(GifVideoMath.valid(clip)) { "Video dimensions or duration are unsupported" }
            return clip
        } finally { reader.release() }
    }

    private fun isHdrTransfer(transfer: Int?): Boolean =
        transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG

    internal fun hdrTransfer(track: Int?, retriever: Int?): Int? =
        track?.takeIf(::isHdrTransfer) ?: retriever?.takeIf(::isHdrTransfer)

    private fun retrieverColorTransfer(reader: MediaMetadataRetriever): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull() }
                .getOrNull()
        } else null

    /** Consult Android's second metadata route once before direct SDR decoding. */
    internal fun retrieverColorTransfer(context: Context, uri: Uri, checkActive: () -> Unit): Int? {
        checkActive()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            checkActive()
            val transfer = retrieverColorTransfer(reader)
            checkActive()
            transfer
        } finally { reader.release() }
    }

    internal fun isVerifiedSdrFrame(bitmap: Bitmap): Boolean =
        bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true

    private fun requireHdrDecode(format: MediaFormat, reader: MediaMetadataRetriever, width: Int, height: Int) {
        val trackTransfer = format.integer(MediaFormat.KEY_COLOR_TRANSFER)
        val transfer = hdrTransfer(trackTransfer, retrieverColorTransfer(reader)) ?: return

        // The GIF renderer consumes device-decoded SDR bitmaps. The presence of a video
        // track or advertised HEVC support does not make a Main 10 frame readable.
        val decoder = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
        }.getOrNull()
        val edge = 256.0 / maxOf(width, height)
        val scale = minOf(1.0, edge)
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val sample = runCatching {
            val option = MediaMetadataRetriever.OPTION_CLOSEST
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val params = MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
                reader.getScaledFrameAtTime(0L, option, targetWidth, targetHeight, params)
            } else reader.getScaledFrameAtTime(0L, option, targetWidth, targetHeight)
        }.getOrNull()
        if (sample == null) {
            Log.w("GzGifHdrAdmission", "Unreadable HDR preview transfer=$transfer decoder=$decoder")
            throw IOException("This device could not decode the HDR video for GIF. Your current work stays open.")
        }
        try {
            if (!isVerifiedSdrFrame(sample)) {
                throw IOException("This device could not supply SDR frames from the HDR video for GIF.")
            }
        } finally { sample.recycle() }
    }

    private fun requiresHdrFrameValidation(context: Context, uri: Uri, reader: MediaMetadataRetriever): Boolean {
        if (isHdrTransfer(retrieverColorTransfer(reader))) return true
        // A missing or SDR retriever label does not clear an HDR declaration in the video track.
        return isHdrTransfer(runCatching {
            withVideoTrack(context, uri) { _, format -> format.integer(MediaFormat.KEY_COLOR_TRANSFER) }
        }.getOrNull())
    }

    private fun MediaFormat.integer(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private fun croppedSize(start: Int?, end: Int?, fullSize: Int): Int =
        if (start != null && end != null && start in 0 until fullSize && end in start until fullSize)
            end - start + 1 else fullSize

    private fun displaySize(
        context: Context,
        uri: Uri,
        format: MediaFormat,
        width: Int,
        height: Int,
        sideways: Boolean
    ): Pair<Int, Int> {
        // Read the string keys on API 29, where the Java MediaFormat constants are unavailable.
        val sarWidth = format.integer("sar-width")
        val sarHeight = format.integer("sar-height")
        val aspect = if (sarWidth != null && sarWidth > 0 && sarHeight != null && sarHeight > 0)
            sarWidth.toDouble() to sarHeight.toDouble() else Mp4VideoAspect.read(context, uri)
        val cropWidth = croppedSize(format.integer("crop-left"), format.integer("crop-right"), width)
        val cropHeight = croppedSize(format.integer("crop-top"), format.integer("crop-bottom"), height)
        return GifVideoMath.resolveDisplaySize(cropWidth, cropHeight, aspect, sideways)
    }

    // MediaMetadataRetriever reports the longest track in the container, including audio.
    private fun durationMs(format: MediaFormat): Long? {
        if (!format.containsKey(MediaFormat.KEY_DURATION)) return null
        return ((format.getLong(MediaFormat.KEY_DURATION) + 500L) / 1000L).takeIf { it > 0L }
    }

    internal fun visualDurationMs(context: Context, uri: Uri): Long? =
        withVideoTrack(context, uri) { _, format -> durationMs(format) }

    private inline fun <T> withVideoTrack(context: Context, uri: Uri,
        read: (MediaExtractor, MediaFormat) -> T): T {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("No video track")
            extractor.selectTrack(track)
            return read(extractor, extractor.getTrackFormat(track))
        } finally { extractor.release() }
    }

    private fun sampleTimes(extractor: MediaExtractor, duration: Long, checkActive: () -> Unit): List<Long> {
        val times = ArrayList<Long>()
        while (extractor.sampleTime >= 0L) {
            checkActive()
            val time = (extractor.sampleTime + 500L) / 1000L
            if (time < duration) times.add(time)
            require(times.size <= GifVideoMath.MAX_OUTPUT_FRAMES) { "Source exceeds 150,000 frames" }
            if (!extractor.advance()) break
        }
        checkActive()
        require(times.isNotEmpty()) { "The video has no readable frames" }
        // Encoded packet order may differ from presentation order with B frames.
        times.sort()
        return times.distinct()
    }

    @Suppress("DEPRECATION")
    fun open(context: Context, clip: GifVideoClip, batchFrames: Boolean = false,
             allowScaledBatches: Boolean = false): GifFrameReader {
        require(GifVideoMath.valid(clip))
        val uri = Uri.parse(clip.uri)
        if (clip.isGif) {
            val movie = context.contentResolver.openInputStream(uri)?.buffered()?.use { Movie.decodeStream(GifSourceMetadata.indexedStream(it)) }
                ?: throw IOException("Android cannot decode this GIF")
            return object : GifFrameReader {
                private val pending = mutableMapOf<Int, Bitmap>()
                private var previousEdge = 0

                private fun draw(index: Int, width: Int, height: Int): Bitmap {
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.scale(width.toFloat() / clip.width, height.toFloat() / clip.height)
                    movie.setTime(GifSourceMetadata.decoderTime(index))
                    movie.draw(canvas, 0f, 0f)
                    return bitmap
                }

                override fun frame(atMs: Long, edge: Int): Bitmap {
                    val t = atMs.coerceIn(0, clip.durationMs - 1)
                    val boundary = clip.sourceTimesMs.binarySearch(t)
                    val index = if (boundary >= 0) boundary else (-boundary - 2).coerceAtLeast(0)
                    if (previousEdge == edge) pending.remove(index)?.let { return it }
                    clearPending()
                    previousEdge = edge
                    val (width, height) = if (clip.hasCorrectedGeometry) clip.frameSize(edge) else {
                        val scale = minOf(1f, edge.toFloat() / maxOf(clip.width, clip.height))
                        (clip.width * scale).roundToInt().coerceAtLeast(1) to
                            (clip.height * scale).roundToInt().coerceAtLeast(1)
                    }
                    if (batchFrames && clip.reverse && clip.fps == 0) {
                        // GIF disposal is sequential. Composite a small window forwards once,
                        // then hand its pixels to the caller in reverse display order.
                        val window = (4L * 1024 * 1024 / (4L * width * height)).coerceIn(1, 8).toInt()
                        for (sample in (index - window + 1).coerceAtLeast(0) until index) {
                            pending[sample] = draw(sample, width, height)
                        }
                    }
                    return draw(index, width, height)
                }

                private fun clearPending() {
                    pending.values.forEach { it.recycle() }
                    pending.clear()
                }
                override fun close() = clearPending()
            }
        }
        val reader = MediaMetadataRetriever()
        try { reader.setDataSource(context, uri) } catch (e: Throwable) { reader.release(); throw e }
        return object : GifFrameReader {
            private val validateHdrFrames by lazy(LazyThreadSafetyMode.NONE) {
                requiresHdrFrameValidation(context, uri, reader)
            }
            // A timestamp seek can decode an entire GOP. Read consecutive original-size
            // frames together, also for reverse output, within a fixed bitmap budget.
            private val cache = mutableMapOf<Int, Bitmap>()
            private val params = MediaMetadataRetriever.BitmapParams().apply {
                preferredConfig = Bitmap.Config.ARGB_8888
            }
            private val budget = 24L * 1024 * 1024
            private val originalBytes = 4L * clip.width * clip.height
            private var cachedWidth = 0
            private var cachedHeight = 0
            private var batching = batchFrames && !clip.hasCorrectedGeometry &&
                clip.fps == 0 && clip.sourceTimesMs.isNotEmpty() &&
                reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ==
                    clip.sourceTimesMs.size

            private fun readAtTime(sample: Long, width: Int, height: Int): Bitmap {
                val bitmap = if (android.os.Build.VERSION.SDK_INT >= 30)
                    reader.getScaledFrameAtTime(sample * 1000, MediaMetadataRetriever.OPTION_CLOSEST, width, height, params)
                    else reader.getScaledFrameAtTime(sample * 1000, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
                val decoded = bitmap ?: throw IOException("Cannot decode video frame at ${sample}ms")
                if (!isVerifiedSdrFrame(decoded) && validateHdrFrames) {
                    decoded.recycle()
                    throw IOException("Android could not supply an SDR frame for this HDR video at ${sample}ms.")
                }
                if (!clip.hasCorrectedGeometry || (decoded.width == width && decoded.height == height)) {
                    return decoded
                }
                // The retriever may already apply SAR. Resizing its complete picture to the
                // target raster handles either backend without multiplying SAR a second time.
                return try {
                    Bitmap.createScaledBitmap(decoded, width, height, true)
                } finally {
                    decoded.recycle()
                }
            }

            private fun clearCache() {
                cache.values.forEach { it.recycle() }
                cache.clear()
            }

            private fun readBatch(index: Int, width: Int, height: Int, countLimit: Int): Bitmap? {
                if (width == cachedWidth && height == cachedHeight) cache.remove(index)?.let { return it }
                clearCache()
                cachedWidth = width
                cachedHeight = height
                val start = if (clip.reverse) (index - countLimit + 1).coerceAtLeast(0) else index
                val count = minOf(countLimit, clip.sourceTimesMs.size - start)
                val frames = try {
                    reader.getFramesAtIndex(start, count, params)
                } catch (_: RuntimeException) { emptyList() }
                val scaled = width != clip.width || height != clip.height
                val reserve = if (scaled) 4L * width * height else 0L
                if (frames.size != count || frames.any {
                        it.width != clip.width || it.height != clip.height ||
                            (!isVerifiedSdrFrame(it) && validateHdrFrames)
                    } ||
                    frames.sumOf { it.allocationByteCount.toLong() } + reserve > budget) {
                    frames.forEach { it.recycle() }
                    batching = false
                    return null
                }
                try {
                    frames.forEachIndexed { offset, bitmap ->
                        cache[start + offset] = if (scaled) {
                            Bitmap.createScaledBitmap(bitmap, width, height, true).also { bitmap.recycle() }
                        } else bitmap
                    }
                } catch (failed: Throwable) {
                    clearCache()
                    frames.forEach { if (!it.isRecycled) it.recycle() }
                    throw failed
                }
                if (scaled) {
                    // Verify the PTS anchor of each batch against the ordinary seek. Some
                    // providers report frame counts yet return differently indexed frames.
                    val reference = readAtTime(clip.sourceTimesMs[index], width, height)
                    if (!sameSample(cache.getValue(index), reference)) {
                        clearCache()
                        batching = false
                        return reference
                    }
                    reference.recycle()
                }
                return cache.remove(index)
            }

            override fun frame(atMs: Long, edge: Int): Bitmap {
                val t = atMs.coerceIn(0L, clip.durationMs - 1)
                val times = clip.sourceTimesMs
                val index = if (times.isEmpty()) -1 else times.binarySearch(t)
                val floor = if (index >= 0) index else (-index - 2).coerceAtLeast(0)
                val (w, h) = clip.frameSize(edge)
                val originalSize = edge >= maxOf(clip.width, clip.height)
                if (batching && (originalSize || allowScaledBatches)) {
                    // Full decoded buffers and one scaled buffer coexist during reduction.
                    val reserve = if (originalSize) 0L else 4L * w * h
                    val count = ((budget - reserve) / originalBytes).coerceAtMost(12).toInt()
                    if (count > 1) readBatch(floor, w, h, count)?.let { return it }
                }
                return readAtTime(if (times.isEmpty()) t else times[floor], w, h)
            }
            override fun close() {
                clearCache()
                reader.release()
            }
        }
    }

    private fun sameSample(frame: Bitmap, reference: Bitmap): Boolean {
        if (frame.width != reference.width || frame.height != reference.height) return false
        var difference = 0
        for (row in 0 until 8) for (column in 0 until 8) {
            val x = (2 * column + 1) * frame.width / 16
            val y = (2 * row + 1) * frame.height / 16
            val a = frame.getPixel(x, y)
            val b = reference.getPixel(x, y)
            for (shift in 0..16 step 8)
                difference += kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255))
        }
        // The platform's fused rotation/scale can round differently from Bitmap filtering.
        return difference <= 64 * 3 * 4
    }

    fun preview(context: Context, clip: GifVideoClip, atMs: Long, edge: Int): Bitmap =
        open(context, clip).use { it.frame(atMs, edge) }

    fun write(
        context: Context, doc: GifDocument, out: OutputStream,
        cancel: (() -> Unit)? = null,
        onProgress: ((Int, Int) -> Unit)? = null
    ) {
        writeWithArgbPreference(context, doc, out, preferBorrowedArgb = true, cancel = cancel, onProgress = onProgress)
    }

    /** Runs the actual Save writer with a matched bitmap control and reports consumed ARGB frames. */
    internal fun writeWithArgbPreference(
        context: Context, doc: GifDocument, out: OutputStream, preferBorrowedArgb: Boolean,
        cancel: (() -> Unit)? = null, onProgress: ((Int, Int) -> Unit)? = null
    ): Int = writeWithArgbPreference(context, doc, out, preferBorrowedArgb,
        allowPrefetch = true, cancel = cancel, onProgress = onProgress)

    internal fun writeWithArgbPreference(
        context: Context, doc: GifDocument, out: OutputStream, preferBorrowedArgb: Boolean,
        allowPrefetch: Boolean, cancel: (() -> Unit)? = null, onProgress: ((Int, Int) -> Unit)? = null
    ): Int {
        val clip = requireNotNull(doc.video)
        require(GifMath.valid(doc))
        if (clip.isGif && clip.segments == null && !clip.hasFrameHolds && clip.startMs == 0L && clip.endMs == clip.durationMs &&
            !clip.reverse && !clip.pingPong && clip.speedPercent == 100 && clip.fps == 0 &&
            doc.edits == EditDocument() && doc.timedCaptions == null && doc.encodingPalette == GifEncodingPalette.DEFAULT &&
            doc.size == GifSize.SOURCE && doc.aspect == GifAspect.SOURCE &&
            doc.loopCount == clip.loopCount) {
            Log.d("GzGifExportRoute", "route=untouched-gif-copy")
            context.contentResolver.openInputStream(Uri.parse(clip.uri))?.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    cancel?.invoke()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
            } ?: throw IOException("Cannot open original GIF")
            out.flush()
            val count = GifVideoMath.frameCount(clip)
            onProgress?.invoke(count, count)
            return 0
        }
        val (width, height) = GifMath.dimensions(doc)
        val sourceEdge = maxOf(clip.width, clip.height)
        val decodedScale = minOf(1.0, maxOf(width, height).toDouble() / sourceEdge)
        val decodedPixels = (clip.width * decodedScale).roundToInt().coerceAtLeast(1).toLong() *
            (clip.height * decodedScale).roundToInt().coerceAtLeast(1)
        // Keep the codec's reverse window and working planes bounded even at Original size.
        val canStream = !clip.isGif && !clip.pingPong && clip.segments == null && !clip.hasFrameHolds &&
            clip.sourceTimesMs.isNotEmpty() &&
            decodedPixels <= MAX_STREAMING_GIF_PIXELS
        Log.d("GzGifExportRoute", if (canStream) "route=streaming-codec" else "route=gif-or-retriever")
        return if (canStream) {
            val useArgb = preferBorrowedArgb && supportsBorrowedGifArgb(doc)
            val prefetch = useArgb && allowPrefetch && hasIncreasingSourceFrames(clip)
            writeWithReader(doc, out, cancel, onProgress, prefetch) { readCancel, sampling ->
                openStreamingExport(context, clip, useArgb, prefetch && !sampling, readCancel, sampling)
            }
        } else {
            writeVideoFrames(context, doc, out, allowScaledBatches = true, cancel = cancel, onProgress = onProgress)
            0
        }
    }

    private interface ExportFrameReader : Closeable {
        fun frame(atMs: Long, edge: Int): GifFramePixels
    }

    private fun hasIncreasingSourceFrames(clip: GifVideoClip): Boolean {
        val times = GifVideoMath.frameTimesMs(clip)
        if (times.size < 2) return false
        var prior = -1
        for (time in times) {
            val index = sourceIndex(clip.sourceTimesMs, time)
            if (index <= prior) return false
            prior = index
        }
        return true
    }

    private fun sourceIndex(times: List<Long>, time: Long): Int {
        val found = times.binarySearch(time)
        return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
    }

    private fun openStreamingExport(
        context: Context, clip: GifVideoClip, preferArgb: Boolean,
        prefetch: Boolean, cancel: (() -> Unit)?, sampling: Boolean
    ): ExportFrameReader = object : ExportFrameReader {
        private var codec = try {
            EditedVideoPreviewReader.open(context, clip, prefetchReverseFrames = clip.reverse && !sampling,
                filterDownscaling = true) { cancel?.invoke() }
        } catch (failed: Exception) {
            if (failed is CancellationException) throw failed
            cancel?.invoke()
            null
        }
        private var retriever: GifFrameReader? = null
        private val schedule = GifVideoMath.frameTimesMs(clip)
        private var nextIndex = 0
        private var repeatedPicture: GifFramePixels? = null

        private fun readFallback(time: Long, edge: Int): GifFramePixels {
            val reader = retriever ?: open(context, clip, batchFrames = !sampling, allowScaledBatches = true)
                .also { retriever = it; Log.d("GzGifExportRoute", "route=streaming-fallback-retriever") }
            return GifFramePixels.OwnedBitmap(reader.frame(time, edge))
        }

        override fun frame(atMs: Long, edge: Int): GifFramePixels {
            cancel?.invoke()
            // The palette pass skips frame positions. Repeat handling needs the sequential encode.
            if (sampling) return readFrame(atMs, edge, 0)
            val slot = if (prefetch) nextIndex and 1 else 0
            val picture = repeatedPicture?.also { repeatedPicture = null } ?: readFrame(atMs, edge, slot)
            val next = schedule.getOrNull(++nextIndex)
            if (next != null && sourceIndex(clip.sourceTimesMs, next) == sourceIndex(clip.sourceTimesMs, atMs)) {
                // Borrowed pixels survive consecutive holds because no physical decode runs
                // until the hold ends. A delivered bitmap still belongs to the encoder.
                repeatedPicture = picture
                if (picture is GifFramePixels.OwnedBitmap) {
                    val copy = picture.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IOException("Cannot copy the repeated video picture")
                    return GifFramePixels.OwnedBitmap(copy)
                }
            }
            return picture
        }

        private fun readFrame(atMs: Long, edge: Int, slot: Int): GifFramePixels {
            val streaming = codec ?: return readFallback(atMs, edge)
            return try {
                if (preferArgb) streaming.frameForExport(atMs, edge, slot)
                else GifFramePixels.OwnedBitmap(streaming.frame(atMs, edge))
            } catch (failed: Exception) {
                if (failed is CancellationException) throw failed
                cancel?.invoke()
                codec = null
                try { streaming.close() } catch (closeFailed: Exception) {
                    failed.addSuppressed(closeFailed)
                }
                // GIF blocks already written remain valid. Retry this picture before encoding it.
                try { readFallback(atMs, edge) } catch (fallbackFailed: Exception) {
                    fallbackFailed.addSuppressed(failed)
                    throw fallbackFailed
                }
            }
        }

        override fun close() {
            repeatedPicture?.release()
            repeatedPicture = null
            try { codec?.close() } finally { retriever?.close() }
        }
    }

    internal fun writeVideoFrames(context: Context, doc: GifDocument, out: OutputStream,
         allowScaledBatches: Boolean, cancel: (() -> Unit)? = null,
         onProgress: ((Int, Int) -> Unit)? = null) {
        val clip = requireNotNull(doc.video)
        writeWithReader(doc, out, cancel, onProgress) { _, sampling ->
            val reader = open(context, clip, batchFrames = !sampling && !clip.pingPong,
                allowScaledBatches = allowScaledBatches)
            object : ExportFrameReader {
                override fun frame(atMs: Long, edge: Int) = GifFramePixels.OwnedBitmap(reader.frame(atMs, edge))
                override fun close() = reader.close()
            }
        }
    }

    private fun writeWithReader(doc: GifDocument, out: OutputStream,
                                cancel: (() -> Unit)?, onProgress: ((Int, Int) -> Unit)?,
                                prefetch: Boolean = false,
                                openReader: (cancel: (() -> Unit)?, sampling: Boolean) -> ExportFrameReader): Int {
        val clip = requireNotNull(doc.video)
        val times = GifVideoMath.frameTimesMs(clip)
        val delays = GifVideoMath.frameDelaysMs(clip)
        val (w, h) = GifMath.dimensions(doc)
        val start = System.nanoTime()
        val totalTiming = GifStageTiming()
        val openTiming = GifStageTiming()
        val readTiming = GifStageTiming()
        val progressTiming = GifStageTiming()
        val closeTiming = GifStageTiming()
        val paletteSampleTiming = if (doc.encodingPalette.sharedAdaptive) GifStageTiming() else null
        var firstFrameNanos = 0L
        val stopping = if (prefetch) AtomicBoolean() else null
        val readCancel = if (stopping != null) {
            {
                if (stopping.get()) throw CancellationException("GIF frame read stopped")
                cancel?.invoke()
                Unit
            }
        } else cancel
        val borrowedFrames = totalTiming.measure {
            val preparedPalette = paletteSampleTiming?.measure {
                // Close the sparse reader before opening the sequential export reader.
                openReader(cancel, true).use { sampler ->
                    GifEncoder.prepareSharedPalette(doc, times.size, delays::get, cancel) { index ->
                        sampler.frame(times[index], maxOf(w, h))
                    }
                }
            }
            val opened = openTiming.measure { openReader(readCancel, false) }
            // Keep use()'s close and suppressed-exception behavior, while measuring
            // release separately from frame retrieval and color/encoding work.
            val measured = object : ExportFrameReader by opened {
                override fun close() = closeTiming.measure { opened.close() }
            }
            measured.use { reader ->
                fun read(index: Int): GifFramePixels {
                    val frame = readTiming.measure { reader.frame(times[index], maxOf(w, h)) }
                    if (index == 0) firstFrameNanos = System.nanoTime() - start
                    return frame
                }
                fun encode(load: (Int) -> GifFramePixels): Int =
                    GifEncoder.writeSourceFrames(out, doc, times.size, delays.first(), cancel,
                        delayAt = { delays[it] }, preparedAdaptivePalette = preparedPalette) { index ->
                        val frame = load(index)
                        try {
                            progressTiming.measure { onProgress?.invoke(index + 1, times.size) }
                            frame
                        } catch (failed: Throwable) {
                            frame.release()
                            throw failed
                        }
                    }
                if (stopping != null) {
                    GifFramePrefetch(times.size, stopping, ::read).use { encode(it::frame) }
                } else {
                    encode(::read)
                }
            }
        }
        val totalCpuMs = totalTiming.cpuMs + if (prefetch) readTiming.cpuMs else 0L
        Log.d("GzGifExportStage",
            "frames=${times.size} canvas=${w}x$h sourceReadMs=${readTiming.wallMs} " +
                "firstFrameMs=${firstFrameNanos / 1_000_000} totalMs=${totalTiming.wallMs} " +
                "sourceReadCpuMs=${readTiming.cpuMs} openMs=${openTiming.wallMs} openCpuMs=${openTiming.cpuMs} " +
                "progressMs=${progressTiming.wallMs} progressCpuMs=${progressTiming.cpuMs} " +
                "closeMs=${closeTiming.wallMs} closeCpuMs=${closeTiming.cpuMs} totalCpuMs=$totalCpuMs " +
                "borrowedArgbFrames=$borrowedFrames prefetch=$prefetch" +
                paletteSampleTiming?.let { " paletteSampleMs=${it.wallMs}" }.orEmpty())
        return borrowedFrames
    }
}

/** One pending read. Frames are delivered in order and the encoder keeps only the current frame. */
private class GifFramePrefetch(
    private val count: Int,
    private val stopping: AtomicBoolean,
    private val load: (Int) -> GifFramePixels
) : Closeable {
    private val producer = Executors.newSingleThreadExecutor { Thread(it, "gz-gif-frame-read") }
    private var pending: Future<GifFramePixels>? = null
    private var expected = 0

    private fun submit(index: Int): Future<GifFramePixels> = producer.submit<GifFramePixels> { load(index) }

    fun frame(index: Int): GifFramePixels {
        check(index == expected && index < count)
        val next = pending ?: submit(index).also { pending = it }
        val current = try {
            next.get()
        } catch (failed: ExecutionException) {
            throw failed.cause ?: failed
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        }
        pending = null
        expected++
        try {
            if (expected < count) pending = submit(expected)
            return current
        } catch (failed: Throwable) {
            current.release()
            throw failed
        }
    }

    override fun close() {
        stopping.set(true)
        producer.shutdown()
        val abandoned = pending ?: return
        pending = null
        var interrupted = false
        try {
            while (true) {
                try {
                    abandoned.get().release()
                    return
                } catch (_: InterruptedException) {
                    interrupted = true
                } catch (_: ExecutionException) {
                    return
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
