package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/** Android uses zero for unspecified output color metadata. */
internal fun gifColorMetadata(output: Int?, source: Int?): Int? =
    output?.takeIf { it > 0 } ?: source?.takeIf { it > 0 }

private fun requiresAndroidColorConversion(standard: Int?, transfer: Int?): Boolean =
    standard == MediaFormat.COLOR_STANDARD_BT2020 ||
        transfer == MediaFormat.COLOR_TRANSFER_HLG ||
        transfer == MediaFormat.COLOR_TRANSFER_ST2084

/**
 * Bitmap decoder for edited SDR video. Forward reads decode packets in order; reverse
 * reads decode bounded windows forward and consume the selected pictures backwards.
 * The caller owns returned bitmaps. Export applies filtered downscaling.
 */
internal class EditedVideoPreviewReader private constructor(
    private val clip: GifVideoClip,
    private val extractor: MediaExtractor,
    private var decoder: MediaCodec,
    private val trackFormat: MediaFormat,
    private val rotation: Int,
    private val prefetchReverseFrames: Boolean,
    private val filterDownscaling: Boolean,
    private val bulkSampleRows: Boolean,
    private val reversePreviewWindow: ReversePreviewWindow?,
    private val checkActive: () -> Unit
) : GifFrameReader {
    private val times = clip.sourceTimesMs
    private val info = MediaCodec.BufferInfo()
    private val firstTrimmedIndex = indexAtOrBefore(clip.startMs)
    private val localWindow = ReversePreviewWindow()
    private val reverseFirstTime = if (reversePreviewWindow != null && clip.reverse)
        GifVideoMath.frameTimesMs(clip).firstOrNull() else null
    // One bounded memo belongs to this reader, never to retained pictures or global state.
    // The scalar sampling option is also the uncached exact-color test oracle.
    private val colorCache = if (bulkSampleRows) YuvColorCache() else null
    private val bitmapTiming = GifStageTiming()
    private val borrowedArgbTiming = GifStageTiming()
    private var borrowedArgb: GifFramePixels.BorrowedArgb? = null
    private var borrowedArgbFrames = 0L
    private var borrowedGroupedArgbFrames = 0L
    private val samplePackTiming = GifStageTiming()
    private var bitmapFrames = 0L
    private var timingReported = false
    private var sampleAxes: SampleAxes? = null
    private var reverseStorage: ReverseStorage? = null
    private var inputEnded = false
    private var lastIndex = -1
    private var started = false
    private var alternateTried = false
    internal val decoderName: String get() = decoder.canonicalName
    internal val sampleRowStorageBytes: Int get() = sampleAxes?.rowStorageBytes ?: 0
    internal val sampleExpansionRowBytes: Int get() = sampleAxes?.expansionRowBytes ?: 0

    override fun frame(atMs: Long, edge: Int): Bitmap = readFrame(atMs, edge,
        fromBitmap = { it }, fromPicture = { picture ->
            materializeBitmap { picture.toBitmap(checkActive, colorCache) }
        })

    /** The export synchronously consumes this plane before the next frame read. */
    internal fun frameForExport(atMs: Long, edge: Int): GifFramePixels = readFrame(atMs, edge,
        fromBitmap = { GifFramePixels.OwnedBitmap(it) }, fromPicture = { picture ->
            if (!clip.reverse && picture.borrowable) {
                borrowedArgbTiming.measure {
                    val width = picture.axes.width
                    val height = picture.axes.height
                    val frame = borrowedArgb?.takeIf { it.width == width && it.height == height }
                        ?: GifFramePixels.BorrowedArgb(width, height, IntArray(width * height))
                            .also { borrowedArgb = it }
                    if (picture.copyBorrowedArgbTo(frame.pixels, checkActive, colorCache)) borrowedGroupedArgbFrames++
                    borrowedArgbFrames++
                    frame
                }
            } else {
                GifFramePixels.OwnedBitmap(materializeBitmap { picture.toBitmap(checkActive, colorCache) })
            }
        })

    private inline fun <T> readFrame(
        atMs: Long, edge: Int, fromBitmap: (Bitmap) -> T, fromPicture: (SamplePicture) -> T
    ): T {
        checkActive()
        val target = indexAtOrBefore(atMs)
        val shared = reversePreviewWindow?.takeIf { clip.reverse }
        val window = shared ?: localWindow
        window.setEdge(edge)
        val (width, height) = clip.frameSize(edge)
        window.picture(target, consume = shared == null)?.let {
            return fromBitmap(materializeBitmap { storage(width, height).render(it, checkActive, colorCache) })
        }
        if (shared == null) window.clear()
        // A paused first reverse picture must already decode through the same GOP.
        // Keep that pass's pictures for Play, independent of the current grade.
        val prefetch = clip.reverse && (prefetchReverseFrames || atMs == reverseFirstTime)
        val first = if (prefetch) {
            // Export can produce much larger pictures. Bound the scan by the number of
            // packed planes that fit even when noisy footage does not compress.
            val window = if (filterDownscaling)
                (REVERSE_CACHE_BYTES / (3L * width * height) + 1).coerceAtMost(MAX_REVERSE_PICTURES.toLong()).toInt()
                else MAX_REVERSE_PICTURES
            (target - window + 1).coerceIn(firstTrimmedIndex.coerceAtMost(target), target)
        } else target
        val packed = if (first < target || shared != null && prefetch) storage(width, height) else null
        if (!started || lastIndex < 0 || first <= lastIndex || clip.reverse ||
            times[first] - times[lastIndex] > 1_000L) {
            if (started) decoder.flush()
            seekTo(first)
        }
        var lastOutput = SystemClock.uptimeMillis()
        while (true) {
            checkActive()
            feedAvailableInput()
            val output = decoder.dequeueOutputBuffer(info, 3_000)
            if (output < 0) {
                if (SystemClock.uptimeMillis() - lastOutput > 2_500L) {
                    if (!trySoftwareAvc()) throw IOException("Edited video decoder stopped producing frames")
                    seekTo(first)
                    lastOutput = SystemClock.uptimeMillis()
                }
                continue
            }
            lastOutput = SystemClock.uptimeMillis()
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            var retainedIndex = -1
            var retainedColor: PreviewColor? = null
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val pts = (info.presentationTimeUs + 500L) / 1_000L
                    val index = times.binarySearch(pts)
                    if (index >= 0) lastIndex = index
                    if (pts > times[target]) throw IOException("Video decoder missed the requested frame")
                    if (index in first..target && !window.contains(index)) {
                        val image = decoder.getOutputImage(output)
                            ?: throw IOException("Video decoder cannot supply editable pictures")
                        image.use {
                            val picture = samplePicture(it, decoder.getOutputFormat(output), width, height)
                            if (index == target && (shared == null || !prefetch)) {
                                return fromPicture(picture)
                            }
                            samplePackTiming.measure { requireNotNull(packed).sample(picture, checkActive) }
                            retainedIndex = index
                            retainedColor = picture.color
                        }
                    }
                }
            } finally {
                decoder.releaseOutputBuffer(output, false)
            }
            retainedColor?.let { color ->
                val storage = requireNotNull(packed)
                val picture = storage.compress(color, checkActive)
                window.retain(retainedIndex, picture)
                if (retainedIndex == target) {
                    return fromBitmap(materializeBitmap { storage.render(picture, checkActive, colorCache) })
                }
            }
            if (end) throw IOException("Video ended before the requested frame")
        }
    }

    /** Includes sampling/restore, exact color lookup/conversion and bitmap allocation. */
    private fun materializeBitmap(render: () -> Bitmap): Bitmap =
        bitmapTiming.measure(render).also { bitmapFrames++ }

    private fun indexAtOrBefore(timeMs: Long): Int {
        val found = times.binarySearch(timeMs)
        return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
    }

    private fun storage(width: Int, height: Int): ReverseStorage {
        val existing = reverseStorage
        if (existing != null && existing.width == width && existing.height == height) return existing
        existing?.close()
        return ReverseStorage(width, height).also { reverseStorage = it }
    }

    private fun seekTo(index: Int) {
        extractor.seekTo(times[index] * 1_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        started = true
        inputEnded = false
        lastIndex = -1
    }

    /** Try one verified Android software route when the selected direct AVC codec stalls. */
    internal fun trySoftwareAvc(): Boolean {
        if (alternateTried || trackFormat.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_VIDEO_AVC ||
            decoderName == SOFTWARE_AVC) return false
        alternateTried = true
        checkActive()
        val available = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any {
            !it.isAlias && !it.isEncoder && it.isSoftwareOnly && it.canonicalName == SOFTWARE_AVC &&
                runCatching { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFormatSupported(trackFormat) }
                    .getOrDefault(false)
        }
        if (!available) return false

        val replacement = try {
            MediaCodec.createByCodecName(SOFTWARE_AVC).also { codec ->
                try {
                    codec.configure(trackFormat, null, null, 0)
                    codec.start()
                    checkActive()
                } catch (failure: Throwable) {
                    try { codec.release() } catch (release: Exception) { failure.addSuppressed(release) }
                    throw failure
                }
            }
        } catch (unavailable: IOException) {
            Log.w("GzGifReaderStage", "Compatible software AVC decoder could not open", unavailable)
            return false
        } catch (unavailable: MediaCodec.CodecException) {
            Log.w("GzGifReaderStage", "Compatible software AVC decoder could not start", unavailable)
            return false
        } catch (unavailable: IllegalArgumentException) {
            Log.w("GzGifReaderStage", "Compatible software AVC decoder refused the format", unavailable)
            return false
        }

        val preferred = decoder
        val previousName = preferred.canonicalName
        decoder = replacement
        started = false
        inputEnded = false
        lastIndex = -1
        localWindow.clear()
        reversePreviewWindow?.clear()
        try {
            preferred.release()
        } catch (release: Exception) {
            Log.w("GzGifReaderStage", "Could not close the stalled AVC decoder", release)
        }
        Log.i("GzGifReaderStage", "directAvcRecovery=$previousName -> $SOFTWARE_AVC")
        return true
    }

    private fun feedAvailableInput() {
        if (inputEnded) return
        // B-frame reordering needs packets ahead of the output frame. Refill the
        // available codec slots without waiting on input while output is ready.
        repeat(8) {
            checkActive()
            val input = decoder.dequeueInputBuffer(0)
            if (input < 0) return
            val buffer = requireNotNull(decoder.getInputBuffer(input))
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) {
                decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputEnded = true
                return
            }
            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
            extractor.advance()
        }
    }

    private fun samplePicture(image: Image, format: MediaFormat, width: Int, height: Int): SamplePicture {
        val planes = image.planes
        if (image.format != ImageFormat.YUV_420_888 || planes.size != 3) {
            throw IOException("Video decoder returned an unsupported pixel format")
        }
        val crop = image.cropRect
        if (crop.width() <= 0 || crop.height() <= 0) throw IOException("Invalid video picture bounds")
        fun colorMetadata(key: String) = gifColorMetadata(format.number(key), trackFormat.number(key))
        val standard = colorMetadata(MediaFormat.KEY_COLOR_STANDARD)
        val transfer = colorMetadata(MediaFormat.KEY_COLOR_TRANSFER)
        if (requiresAndroidColorConversion(standard, transfer)) {
            throw IOException("Use Android's image conversion for wide-gamut or HDR video")
        }
        val fullRange = colorMetadata(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        val hd = standard == MediaFormat.COLOR_STANDARD_BT709 ||
            (standard == null && maxOf(clip.width, clip.height) >= 1280)
        val axes = sampleAxes?.takeIf { it.width == width && it.height == height && it.crop == crop }
            ?: SampleAxes(width, height, crop, rotation, filterDownscaling, bulkSampleRows).also { sampleAxes = it }
        // Missing tags retain the same 8-bit SDR defaults as the bitmap converter.
        val borrowedSdr = (transfer == null || transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO) &&
            (standard == null || standard == MediaFormat.COLOR_STANDARD_BT709 ||
                standard == MediaFormat.COLOR_STANDARD_BT601_NTSC || standard == MediaFormat.COLOR_STANDARD_BT601_PAL)
        return SamplePicture(Plane(planes[0], axes.lumaRows), Plane(planes[1], axes.uRows),
            Plane(planes[2], axes.vRows), axes, PreviewColor(hd, fullRange),
            borrowedSdr && (axes.equalSize || axes.expansionRowBytes > 0) &&
                width.toLong() * height <= MAX_STREAMING_GIF_PIXELS)
    }

    private class SampleAxes(
        val width: Int,
        val height: Int,
        val crop: Rect,
        rotation: Int,
        filterDownscaling: Boolean,
        private val bulkSampleRows: Boolean
    ) {
        private val upright = rotation == 0
        private val transposed = rotation == 90 || rotation == 270
        private val sourceXs = sampleCoordinates(
            if (transposed) height else width, crop.left, crop.width(), rotation == 180 || rotation == 270)
        private val sourceYs = sampleCoordinates(
            if (transposed) width else height, crop.top, crop.height(), rotation == 90 || rotation == 180)

        private fun sampleCoordinates(count: Int, start: Int, span: Int, reverse: Boolean): IntArray =
            IntArray(count) { position ->
                val fraction = (position + .5) / count
                start + ((if (reverse) 1 - fraction else fraction) * span).toInt()
            }

        private val sourceColumns = if (transposed) height else width
        private val sourceRows = if (transposed) width else height
        val equalSize = sourceColumns == crop.width() && sourceRows == crop.height()
        private val filtered = filterDownscaling && (sourceColumns < crop.width() || sourceRows < crop.height())
        val lumaRows = if (filtered || bulkSampleRows) FilterRows() else null
        val uRows = if (filtered || bulkSampleRows) FilterRows() else null
        val vRows = if (filtered || bulkSampleRows) FilterRows() else null
        private val expansionRow = if (upright && bulkSampleRows && !filtered &&
            sourceColumns > crop.width() && sourceRows == crop.height()) IntArray(crop.width()) else null
        val expansionRowBytes: Int get() = (expansionRow?.size ?: 0) * Int.SIZE_BYTES
        val rowStorageBytes: Int get() = listOfNotNull(lumaRows, uRows, vRows)
            .sumOf { it.upper.size + it.lower.size } + expansionRowBytes
        private val xWeights = if (filtered) filterCoordinates(sourceColumns, crop.left, crop.width(),
            rotation == 180 || rotation == 270) else emptyArray()
        private val yWeights = if (filtered) filterCoordinates(sourceRows, crop.top, crop.height(),
            rotation == 90 || rotation == 180) else emptyArray()

        private fun filterCoordinates(count: Int, start: Int, span: Int, reverse: Boolean): Array<FilterTaps> =
            Array(count) { position ->
                val fraction = (position + .5) / count
                val coordinate = (start + (if (reverse) 1 - fraction else fraction) * span - .5)
                    .coerceIn(start.toDouble(), (start + span - 1).toDouble())
                val low = coordinate.toInt()
                FilterTaps(low, (low + 1).coerceAtMost(start + span - 1),
                    ((coordinate - low) * 256).roundToInt())
            }

        fun copyUprightArgb(
            y: Plane, u: Plane, v: Plane, pixels: IntArray, color: PreviewColor,
            cache: YuvColorCache, checkActive: () -> Unit
        ): Boolean {
            val expanded = expansionRow
            if (!upright || (!equalSize && expanded == null) || !bulkSampleRows || y.pixelStride != 1) return false
            var previousChromaRow = -1
            val sourceWidth = crop.width()
            for (row in 0 until height) {
                if (row % 32 == 0) checkActive()
                val sourceRow = crop.top + row
                val chromaRow = sourceRow / 2
                val sameChromaRow = chromaRow == previousChromaRow
                y.cacheRow(sourceRow, crop, 0, keepPrevious = sameChromaRow)
                if (!sameChromaRow) {
                    u.cacheRow(sourceRow, crop, 1)
                    v.cacheRow(sourceRow, crop, 1)
                    previousChromaRow = chromaRow
                }
                val offset = row * width
                // Both rows use the same chroma samples, color metadata, and output coordinates.
                if (sameChromaRow &&
                    cache.reuseOriginalArgbRow(y.cachedBytes(), y.previousCachedBytes(), pixels, offset, width)
                ) continue
                cache.copyOriginalRow(
                    y.cachedBytes(), u.cachedBytes(), v.cachedBytes(), u.pixelStride, v.pixelStride,
                    sourceWidth, crop.left % 2 != 0, expanded ?: pixels, if (expanded == null) offset else 0, color
                )
                if (expanded != null) {
                    // An upright display-width expansion reuses source samples.
                    // Map the converted row using the same nearest coordinates as the scalar path.
                    for (column in 0 until width) pixels[offset + column] = expanded[sourceXs[column] - crop.left]
                }
            }
            return true
        }

        inline fun forEachSample(
            y: Plane,
            u: Plane,
            v: Plane,
            checkActive: () -> Unit,
            consume: (Int, Int) -> Unit
        ) {
            // Scan along decoded rows. Original-size sampling also bulk-reads each YUV row,
            // avoiding three direct-buffer calls per output pixel with identical coordinates.
            // A sideways picture visits destination columns first and keeps the same output indexes.
            val byColumn = (filtered || bulkSampleRows) && transposed
            val rows = if (byColumn) width else height
            val columns = if (byColumn) height else width
            for (outer in 0 until rows) {
                if (outer % 32 == 0) checkActive()
                if (filtered) {
                    val taps = yWeights[outer]
                    y.cacheRows(taps, crop, 0)
                    u.cacheRows(taps, crop, 1)
                    v.cacheRows(taps, crop, 1)
                } else if (bulkSampleRows) {
                    val sourceRow = sourceYs[outer]
                    y.cacheRow(sourceRow, crop, 0)
                    u.cacheRow(sourceRow, crop, 1)
                    v.cacheRow(sourceRow, crop, 1)
                }
                for (inner in 0 until columns) {
                    val row = if (byColumn) inner else outer
                    val column = if (byColumn) outer else inner
                    consume(row * width + column, sample(y, u, v, row, column))
                }
            }
        }

        private fun sample(y: Plane, u: Plane, v: Plane, row: Int, column: Int): Int {
            val xIndex = if (transposed) row else column
            val yIndex = if (transposed) column else row
            if (filtered) {
                val x = xWeights[xIndex]
                val yy = yWeights[yIndex]
                return y.bilinear(x, yy, 0) or (u.bilinear(x, yy, 1) shl 8) or
                    (v.bilinear(x, yy, 1) shl 16)
            }
            val x = sourceXs[xIndex]
            val yy = sourceYs[yIndex]
            if (bulkSampleRows) {
                return y.readCached(x) or (u.readCached(x / 2) shl 8) or
                    (v.readCached(x / 2) shl 16)
            }
            return y.read(x, yy) or (u.read(x / 2, yy / 2) shl 8) or
                (v.read(x / 2, yy / 2) shl 16)
        }
    }

    private class SamplePicture(
        private val y: Plane,
        private val u: Plane,
        private val v: Plane,
        val axes: SampleAxes,
        val color: PreviewColor,
        val borrowable: Boolean
    ) {
        fun toBitmap(checkActive: () -> Unit, cache: YuvColorCache?): Bitmap {
            val pixels = IntArray(axes.width * axes.height)
            copyArgbTo(pixels, checkActive, cache)
            return Bitmap.createBitmap(pixels, axes.width, axes.height, Bitmap.Config.ARGB_8888)
        }

        fun copyArgbTo(pixels: IntArray, checkActive: () -> Unit, cache: YuvColorCache?) {
            if (cache != null && axes.expansionRowBytes > 0 &&
                axes.copyUprightArgb(y, u, v, pixels, color, cache, checkActive)) return
            axes.forEachSample(y, u, v, checkActive) { index, sample ->
                pixels[index] = cache?.pixel(sample, color)
                    ?: color.pixel(sample and 255, (sample shr 8) and 255, sample shr 16)
            }
        }

        fun copyBorrowedArgbTo(pixels: IntArray, checkActive: () -> Unit, cache: YuvColorCache?): Boolean {
            if (cache != null && axes.copyUprightArgb(y, u, v, pixels, color, cache, checkActive)) return true
            copyArgbTo(pixels, checkActive, cache)
            return false
        }

        fun copySamplesTo(samples: ByteArray, checkActive: () -> Unit) {
            val pitch = axes.width * axes.height
            axes.forEachSample(y, u, v, checkActive) { index, sample ->
                samples[index] = sample.toByte()
                samples[pitch + index] = (sample shr 8).toByte()
                samples[2 * pitch + index] = (sample shr 16).toByte()
            }
        }
    }

    /**
     * Exact memoization only: a collision recomputes the original conversion.
     * Keys include all YUV bytes and both matrix/range bits; no quantization occurs.
     * Each 64-bit entry retains the full key and its opaque ARGB value in one lookup.
     * The 4096 entries still occupy exactly 32768 bytes.
     */
    internal class YuvColorCache {
        private val entries = LongArray(CAPACITY) { -1L }
        var hits = 0L
            private set
        var misses = 0L
            private set
        var reusedArgbRows = 0L
            private set
        val storageBytes: Int get() = entries.size * Long.SIZE_BYTES

        fun pixel(sample: Int, color: PreviewColor): Int {
            val packed = sample and 0x00ffffff
            val key = packed or (color.cacheIdentity shl 24)
            val slot = (key * -1_640_531_527) ushr 20
            val cached = entries[slot]
            if ((cached ushr Int.SIZE_BITS).toInt() == key) {
                hits++
                return cached.toInt()
            }
            misses++
            val exact = color.pixel(packed and 255, (packed ushr 8) and 255, packed ushr 16)
            entries[slot] = (key.toLong() shl Int.SIZE_BITS) or (exact.toLong() and 0xffff_ffffL)
            return exact
        }

        /** Caller has established identical chroma samples, color metadata, and output coordinates. */
        fun reuseOriginalArgbRow(
            currentLuma: ByteArray, previousLuma: ByteArray, pixels: IntArray, offset: Int, width: Int
        ): Boolean {
            if (!currentLuma.contentEquals(previousLuma)) return false
            pixels.copyInto(pixels, offset, offset - width, offset)
            reusedArgbRows++
            return true
        }

        /** Adjacent upright pixels share one chroma sample except across an odd crop boundary. */
        fun copyOriginalRow(
            y: ByteArray, u: ByteArray, v: ByteArray, uStride: Int, vStride: Int, width: Int,
            oddLeft: Boolean, destination: IntArray, offset: Int, color: PreviewColor
        ) {
            var x = 0
            var chroma = 0
            if (oddLeft) {
                destination[offset] = pixel(packedChroma(u[0], v[0]) or (y[0].toInt() and 255), color)
                x = 1
                chroma = 1
            }
            while (x + 1 < width) {
                val packed = packedChroma(u[chroma * uStride], v[chroma * vStride])
                val firstY = y[x]
                val secondY = y[x + 1]
                val first = pixel(packed or (firstY.toInt() and 255), color)
                destination[offset + x] = first
                destination[offset + x + 1] = if (firstY == secondY) first
                    else pixel(packed or (secondY.toInt() and 255), color)
                x += 2
                chroma++
            }
            if (x < width) {
                val packed = packedChroma(u[chroma * uStride], v[chroma * vStride])
                destination[offset + x] = pixel(packed or (y[x].toInt() and 255), color)
            }
        }

        private fun packedChroma(u: Byte, v: Byte): Int =
            ((u.toInt() and 255) shl 8) or ((v.toInt() and 255) shl 16)

        private companion object { const val CAPACITY = 4096 }
    }

    internal class PreviewColor(hd: Boolean, fullRange: Boolean) {
        internal val cacheIdentity: Int = (if (hd) 2 else 0) or (if (fullRange) 1 else 0)
        private val uToBlue = if (hd) 1.8556 else 1.772
        private val vToRed = if (hd) 1.5748 else 1.402
        private val uToGreen = if (hd) -.1873 else -.344136
        private val vToGreen = if (hd) -.4681 else -.714136
        private val chromaScale = if (fullRange) 1.0 else 255.0 / 224
        private val lumaScale = if (fullRange) 1.0 else 255.0 / 219
        private val lumaOffset = if (fullRange) 0 else 16

        fun pixel(y: Int, u: Int, v: Int): Int {
            val luma = (y - lumaOffset) * lumaScale
            val blueDelta = (u - 128) * chromaScale
            val redDelta = (v - 128) * chromaScale
            val red = channel(luma + vToRed * redDelta)
            val green = channel(luma + uToGreen * blueDelta + vToGreen * redDelta)
            val blue = channel(luma + uToBlue * blueDelta)
            return -0x1000000 or (red shl 16) or (green shl 8) or blue
        }

        private fun channel(value: Double) = value.roundToInt().coerceIn(0, 255)
    }

    internal data class ReversePicture(val samples: ByteArray, val color: PreviewColor)

    /** Packed pixels only. Preview owns this across seek/play readers under its reader lock. */
    internal class ReversePreviewWindow {
        private val pictures = linkedMapOf<Int, ReversePicture>()
        private var bytes = 0
        private var edge = 0

        internal fun setEdge(requested: Int) {
            if (edge == requested) return
            clear()
            edge = requested
        }

        internal fun contains(index: Int): Boolean = pictures.containsKey(index)

        internal fun picture(index: Int, consume: Boolean): ReversePicture? =
            if (consume) pictures.remove(index)?.also { bytes -= it.samples.size }
            else pictures[index]

        internal fun retain(index: Int, picture: ReversePicture) {
            pictures.put(index, picture)?.let { bytes -= it.samples.size }
            bytes += picture.samples.size
            val oldest = pictures.values.iterator()
            while (bytes > REVERSE_CACHE_BYTES || pictures.size > MAX_REVERSE_PICTURES) {
                bytes -= oldest.next().samples.size
                oldest.remove()
            }
        }

        internal fun clear() {
            pictures.clear()
            bytes = 0
        }
    }

    /**
     * Retain exact source samples at the preview dimensions and render color only when needed.
     * Lossless compression retains longer GOPs without another seek or a larger bitmap budget.
     * Noisy frames that do not compress are stored as raw planes under the same byte limit.
     */
    private class ReverseStorage(val width: Int, val height: Int) : AutoCloseable {
        private val pitch = width * height
        private val raw = ByteArray(3 * pitch)
        private val compressed = ByteArray(raw.size)
        private val deflater = Deflater(Deflater.BEST_SPEED)
        private val inflater = Inflater()

        fun sample(picture: SamplePicture, checkActive: () -> Unit) {
            picture.copySamplesTo(raw, checkActive)
        }

        fun compress(color: PreviewColor, checkActive: () -> Unit): ReversePicture {
            deflater.reset()
            deflater.setInput(raw)
            deflater.finish()
            val length = deflater.deflate(compressed)
            checkActive()
            val samples = if (deflater.finished() && length < raw.size) compressed.copyOf(length)
                else raw.copyOf()
            return ReversePicture(samples, color)
        }

        fun render(picture: ReversePicture, checkActive: () -> Unit, cache: YuvColorCache?): Bitmap {
            val samples = if (picture.samples.size == raw.size) picture.samples else {
                inflater.reset()
                inflater.setInput(picture.samples)
                if (inflater.inflate(raw) != raw.size || !inflater.finished()) {
                    throw IOException("Cannot restore the cached reverse preview picture")
                }
                raw
            }
            return previewBitmap(width, height, checkActive) { _, _, index ->
                val y = samples[index].toInt() and 255
                val u = samples[pitch + index].toInt() and 255
                val v = samples[2 * pitch + index].toInt() and 255
                cache?.pixel(y or (u shl 8) or (v shl 16), picture.color)
                    ?: picture.color.pixel(y, u, v)
            }
        }

        override fun close() {
            try { deflater.end() } finally { inflater.end() }
        }
    }

    private data class FilterTaps(val low: Int, val high: Int, val highWeight: Int)

    private class FilterRows {
        var start = 0
        var upper = ByteArray(0)
        var lower = ByteArray(0)

        fun reserve(size: Int) {
            if (upper.size >= size) return
            upper = ByteArray(size)
            lower = ByteArray(size)
        }
    }

    private class Plane(plane: Image.Plane, private val filtered: FilterRows?) {
        private val buffer = plane.buffer
        private val rowBuffer = if (filtered != null) buffer.duplicate() else null
        private val origin = buffer.position()
        private val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        fun read(x: Int, y: Int) = buffer.get(origin + y * rowStride + x * pixelStride).toInt() and 255

        fun cacheRow(sourceY: Int, crop: Rect, subsampleShift: Int, keepPrevious: Boolean = false) {
            val rows = requireNotNull(filtered)
            val view = requireNotNull(rowBuffer)
            val start = crop.left shr subsampleShift
            val end = (crop.right - 1) shr subsampleShift
            val byteCount = (end - start) * pixelStride + 1
            rows.start = start
            rows.reserve(byteCount)
            if (keepPrevious) {
                // Use the existing second row buffer to retain the other luma row in the pair.
                val previous = rows.upper
                rows.upper = rows.lower
                rows.lower = previous
            }
            view.position(origin + (sourceY shr subsampleShift) * rowStride + start * pixelStride)
            view.get(rows.upper, 0, byteCount)
        }

        fun cachedBytes(): ByteArray = requireNotNull(filtered).upper
        fun previousCachedBytes(): ByteArray = requireNotNull(filtered).lower

        fun readCached(x: Int): Int {
            val rows = requireNotNull(filtered)
            return rows.upper[(x - rows.start) * pixelStride].toInt() and 255
        }

        fun cacheRows(y: FilterTaps, crop: Rect, subsampleShift: Int) {
            val rows = requireNotNull(filtered)
            val view = requireNotNull(rowBuffer)
            val start = crop.left shr subsampleShift
            val end = (crop.right - 1) shr subsampleShift
            val byteCount = (end - start) * pixelStride + 1
            val left = origin + start * pixelStride
            val top = y.low shr subsampleShift
            val bottom = y.high shr subsampleShift
            rows.start = start
            rows.reserve(byteCount)
            view.position(left + top * rowStride)
            view.get(rows.upper, 0, byteCount)
            if (top != bottom && y.highWeight != 0) {
                view.position(left + bottom * rowStride)
                view.get(rows.lower, 0, byteCount)
            }
        }

        fun bilinear(x: FilterTaps, y: FilterTaps, subsampleShift: Int): Int {
            val rows = requireNotNull(filtered)
            val left = x.low shr subsampleShift
            val right = x.high shr subsampleShift
            val horizontal = if (left == right) 0 else x.highWeight
            val vertical = if ((y.low shr subsampleShift) == (y.high shr subsampleShift)) 0 else y.highWeight
            val leftOffset = (left - rows.start) * pixelStride
            val rightOffset = (right - rows.start) * pixelStride
            val first = rows.upper[leftOffset].toInt() and 255
            if (horizontal == 0 && vertical == 0) return first
            val upper = first * (256 - horizontal) +
                (if (horizontal == 0) 0 else (rows.upper[rightOffset].toInt() and 255) * horizontal)
            if (vertical == 0) return (upper + 128) shr 8
            val lower = (rows.lower[leftOffset].toInt() and 255) * (256 - horizontal) +
                (if (horizontal == 0) 0 else (rows.lower[rightOffset].toInt() and 255) * horizontal)
            return (upper * (256 - vertical) + lower * vertical + 32768) shr 16
        }
    }

    override fun close() {
        try {
            localWindow.clear()
            borrowedArgb = null
            try { reverseStorage?.close() } finally {
                try { decoder.release() } finally { extractor.release() }
            }
        } finally {
            if (!timingReported) {
                timingReported = true
                Log.d("GzGifReaderStage", "bulkRows=" + bulkSampleRows +
                    " colorMemo=" + (colorCache != null) + " bitmapFrames=" + bitmapFrames +
                    " bitmapConvertMs=" + bitmapTiming.wallMs + " bitmapConvertCpuMs=" + bitmapTiming.cpuMs +
                    " samplePackMs=" + samplePackTiming.wallMs + " samplePackCpuMs=" + samplePackTiming.cpuMs +
                    " colorCacheHits=" + (colorCache?.hits ?: 0L) +
                    " colorCacheMisses=" + (colorCache?.misses ?: 0L) +
                    " reusedArgbRows=" + (colorCache?.reusedArgbRows ?: 0L) +
                    " colorCacheBytes=" + (colorCache?.storageBytes ?: 0) +
                    " sampleRowBytes=" + sampleRowStorageBytes + " expansionRowBytes=" + sampleExpansionRowBytes +
                    " borrowedArgbFrames=" + borrowedArgbFrames + " borrowedArgbConvertMs=" + borrowedArgbTiming.wallMs +
                    " borrowedArgbConvertCpuMs=" + borrowedArgbTiming.cpuMs +
                    " borrowedGroupedArgbFrames=" + borrowedGroupedArgbFrames)
            }
        }
    }

    companion object {
        private const val MAX_REVERSE_PICTURES = 96
        private const val REVERSE_CACHE_BYTES = 16 * 1024 * 1024
        private const val SOFTWARE_AVC = "c2.android.avc.decoder"

        private inline fun previewBitmap(
            width: Int,
            height: Int,
            checkActive: () -> Unit,
            sourcePixel: (row: Int, column: Int, index: Int) -> Int
        ): Bitmap {
            val pixels = IntArray(width * height)
            for (row in 0 until height) {
                if (row % 32 == 0) checkActive()
                for (column in 0 until width) {
                    val index = row * width + column
                    pixels[index] = sourcePixel(row, column, index)
                }
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }

        private fun MediaFormat.number(key: String): Int? =
            if (containsKey(key)) getInteger(key) else null

        fun open(
            context: Context,
            clip: GifVideoClip,
            prefetchReverseFrames: Boolean = false,
            filterDownscaling: Boolean = false,
            // Scalar access remains a test oracle for exact bulk-row pixel equivalence.
            bulkSampleRows: Boolean = true,
            reversePreviewWindow: ReversePreviewWindow? = null,
            checkActive: () -> Unit
        ): EditedVideoPreviewReader {
            if (clip.isGif || clip.sourceTimesMs.isEmpty()) throw IOException("Video timestamps unavailable")
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, Uri.parse(clip.uri), null)
                checkActive()
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                } ?: throw IOException("No video track")
                val format = extractor.getTrackFormat(track)
                val transfer = format.number(MediaFormat.KEY_COLOR_TRANSFER)
                val standard = format.number(MediaFormat.KEY_COLOR_STANDARD)
                if (requiresAndroidColorConversion(standard, transfer)) {
                    throw IOException("Use Android's image conversion for wide-gamut or HDR video")
                }
                val rotation = (format.number(MediaFormat.KEY_ROTATION) ?: 0).mod(360)
                format.setInteger(MediaFormat.KEY_ROTATION, 0)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                extractor.selectTrack(track)
                val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
                try {
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    return EditedVideoPreviewReader(clip, extractor, decoder, format, rotation,
                        prefetchReverseFrames, filterDownscaling, bulkSampleRows, reversePreviewWindow, checkActive)
                } catch (error: Throwable) {
                    decoder.release()
                    throw error
                }
            } catch (error: Throwable) {
                extractor.release()
                throw error
            }
        }
    }
}
