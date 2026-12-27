package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.util.AtomicFile
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.Base64

/** Local-only GIF projects: source references plus order, tempo and output options. */
object GifStore {
    private const val MAX_FILES = 12
    private const val MAX_BYTES = 2_400_000
    private const val SHARED_COLOR_TABLE_VERSION = 15
    private const val TIMED_GRAPHIC_VERSION = 16
    private const val TIMED_OVERLAP_VERSION = 17
    private const val TIMED_STACKING_VERSION = 18
    private const val TIMED_TEXT_LAYER_VERSION = 19
    private const val TIMED_OVERLAY_ORDER_VERSION = 20
    private const val TIMED_COLOR_BAR_SIZE_VERSION = 21
    private const val SHARED_GRAYSCALE_VERSION = 22
    private const val KEYED_COLOR_BAR_SIZE_VERSION = 23
    private const val DIFFUSION_DITHER_VERSION = 24
    private const val INITIAL_OVERLAY_TONE_VERSION = 25
    private const val TIMED_TEXT_SIZE_VERSION = 26
    private const val SHARED_ADAPTIVE_VERSION = 27
    private const val SHARED_ADAPTIVE_DIFFUSION_VERSION = 28
    private const val TIMED_BAR_OPACITY_VERSION = 29
    private const val PROJECT_DIRECTORY = "gz_gif_projects"
    private fun folder(context: Context) = File(context.filesDir, PROJECT_DIRECTORY).also { it.mkdirs() }
    internal fun projectName(name: String): String? =
        name.trim().replace(Regex("\\s+"), " ").take(32).takeUnless(String::isBlank)

    private fun id(name: String): String? = name.takeUnless(String::isBlank)?.let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8))
    }

    private fun storedName(context: Context, input: String): String? {
        val exact = id(input)?.let { File(folder(context), "$it.gzgif") }
        return if (exact != null && (exact.isFile || File(exact.path + ".bak").isFile || NamedProjectIdentity.hasPendingPublication(exact))) input
            else projectName(input)
    }

    internal enum class SaveResult { SAVED, NAME_IN_USE, FULL, FAILED }
    fun encode(doc: GifDocument): String = encode(doc, forRecovery = false)

    internal fun encodeRecovery(doc: GifDocument): String = encode(doc, forRecovery = true)

    private fun encode(doc: GifDocument, forRecovery: Boolean): String {
        require(if (forRecovery) GifMath.validForRecovery(doc) else GifMath.valid(doc))
        return JSONObject().apply {
            put("version", when {
                doc.timedCaptions?.items?.any { caption ->
                    caption.barOpacityPercent != GifTimedCaption.DEFAULT_BAR_OPACITY ||
                        caption.appearanceKeys?.items.orEmpty().any { it.barOpacityPercent != null }
                } == true -> TIMED_BAR_OPACITY_VERSION
                doc.encodingPalette.sharedAdaptiveDiffusion -> SHARED_ADAPTIVE_DIFFUSION_VERSION
                doc.encodingPalette.sharedAdaptive -> SHARED_ADAPTIVE_VERSION
                doc.timedCaptions?.items?.any { caption ->
                    caption.textSizePercent != null ||
                        caption.appearanceKeys?.items.orEmpty().any { it.textSizePercent != null }
                } == true -> TIMED_TEXT_SIZE_VERSION
                doc.timedCaptions?.items?.any { it.initialTone != GifCaptionTone.WHITE } == true ->
                    INITIAL_OVERLAY_TONE_VERSION
                doc.encodingPalette.diffusionDither -> DIFFUSION_DITHER_VERSION
                doc.timedCaptions?.items?.any { caption ->
                    caption.appearanceKeys?.items.orEmpty().any { it.colorBarSize != null }
                } == true -> KEYED_COLOR_BAR_SIZE_VERSION
                doc.encodingPalette.sharedGrayscale -> SHARED_GRAYSCALE_VERSION
                doc.timedCaptions?.items?.any { it.colorBarSize != null } == true -> TIMED_COLOR_BAR_SIZE_VERSION
                doc.timedCaptions?.stackOrder != null -> TIMED_OVERLAY_ORDER_VERSION
                doc.timedCaptions?.items?.any { it.frontTextLayer } == true -> TIMED_TEXT_LAYER_VERSION
                doc.timedCaptions?.items?.any { it.aboveCaption } == true -> TIMED_STACKING_VERSION
                doc.timedCaptions?.hasOverlap == true -> TIMED_OVERLAP_VERSION
                doc.timedCaptions?.items?.any { it.kind == GifTimedOverlayKind.COLOR_BAR } == true ->
                    TIMED_GRAPHIC_VERSION
                doc.encodingPalette.sharedTable -> SHARED_COLOR_TABLE_VERSION
                doc.video?.hasFrameHolds == true -> 14
                doc.timedCaptions?.items?.any { it.appearanceKeys != null } == true -> 13
                doc.video?.segments != null -> 12
                doc.video?.fingerprint != null -> 11
                doc.photoTrack?.frames?.any { it.sourceIdentity != null } == true -> 10
                doc.encodingPalette != GifEncodingPalette.DEFAULT -> 9
                doc.video?.pingPong == true -> 8
                doc.timedCaptions != null -> 7
                doc.photoTrack != null -> 6
                else -> 5
            })
            put("delayMs", doc.delayMs)
            put("size", doc.size.name)
            put("fit", doc.fit.name)
            put("aspect", doc.aspect.name)
            put("forever", doc.forever)
            if (doc.encodingPalette != GifEncodingPalette.DEFAULT) {
                put("encodingPalette", JSONObject().put("style", doc.encodingPalette.style.name)
                    .put("orderedDither", doc.encodingPalette.orderedDither).apply {
                        if (doc.encodingPalette.sharedTable) put("sharedTable", true)
                        if (doc.encodingPalette.diffusionDither) put("diffusionDither", true)
                    })
            }
            doc.repeatCount?.let { put("repeatCount", it) }
            if (doc.edits != EditDocument()) put("edits", EditDocumentCodec.encode(doc.edits))
            put("frames", JSONArray(doc.frames))
            doc.photoTrack?.let { track ->
                put("photoTrack", JSONObject().apply {
                    put("direction", doc.photoDirection.name)
                    put("speed", doc.photoSpeedPercent)
                    put("frames", JSONArray().also { frames ->
                        track.frames.forEach { frame ->
                            frames.put(JSONObject().put("id", frame.id).put("uri", frame.uri)
                                .put("holdMs", frame.holdMs).apply {
                                    frame.sourceIdentity?.let { source ->
                                        put("source", JSONObject().put("sha256", source.sha256)
                                            .put("bytes", source.bytes).put("width", source.size.width)
                                            .put("height", source.size.height))
                                    }
                                })
                        }
                    })
                })
            }
            doc.timedCaptions?.let { track ->
                track.stackOrder?.let { put("timedOverlayOrder", JSONArray(it)) }
                put("timedCaptions", JSONArray().also { captions ->
                    for (caption in track.items) {
                        captions.put(JSONObject().put("id", caption.id).put("text", caption.text)
                            .put("start", caption.start).put("end", caption.end).put("placement", caption.placement.name)
                            .apply {
                                if (caption.kind == GifTimedOverlayKind.COLOR_BAR) put("kind", caption.kind.name)
                                if (caption.aboveCaption) put("aboveCaption", true)
                                if (caption.frontTextLayer) put("frontTextLayer", true)
                                if (caption.initialTone != GifCaptionTone.WHITE) put("initialTone", caption.initialTone.name)
                                caption.textSizePercent?.let { put("textSize", it) }
                                if (caption.barOpacityPercent != GifTimedCaption.DEFAULT_BAR_OPACITY) {
                                    put("barOpacity", caption.barOpacityPercent)
                                }
                                caption.colorBarSize?.let { size ->
                                    put("colorBarSize", size.toJson())
                                }
                                caption.appearanceKeys?.let { keys ->
                                    put("appearanceKeys", JSONArray().also { values ->
                                        keys.items.forEach { key ->
                                            values.put(JSONObject().put("offset", key.offset)
                                                .put("placement", key.placement.name).put("tone", key.tone.name).apply {
                                                    key.colorBarSize?.let { put("colorBarSize", it.toJson()) }
                                                    key.textSizePercent?.let { put("textSize", it) }
                                                    key.barOpacityPercent?.let { put("barOpacity", it) }
                                                })
                                        }
                                    })
                                }
                            })
                    }
                })
            }
            doc.video?.let { clip ->
                put("video", JSONObject().apply {
                    put("uri", clip.uri); put("durationMs", clip.durationMs)
                    put("startMs", clip.startMs); put("endMs", clip.endMs)
                    put("fps", clip.fps); put("speed", clip.speedPercent)
                    put("reverse", clip.reverse)
                    if (clip.pingPong) put("pingPong", true)
                    put("width", clip.width); put("height", clip.height)
                    clip.displayWidth?.let { put("displayWidth", it) }
                    clip.displayHeight?.let { put("displayHeight", it) }
                    put("isGif", clip.isGif); put("loopCount", clip.loopCount)
                    put("times", JSONArray(clip.sourceTimesMs))
                    clip.segments?.let { track ->
                        put("segments", JSONArray().also { list ->
                            track.items.forEach { segment ->
                                list.put(JSONObject().put("id", segment.id)
                                    .put("start", segment.startMs).put("end", segment.endMs).apply {
                                        segment.frameHolds?.let { put("holds", encodeFrameHolds(it)) }
                                    })
                            }
                        })
                    }
                    clip.frameHolds?.let { put("holds", encodeFrameHolds(it)) }
                    clip.fingerprint?.let { source ->
                        put("fingerprint", JSONObject().put("sha256", source.sha256).put("bytes", source.bytes))
                    }
                })
            }
        }.toString().also { require(it.length <= MAX_BYTES) }
    }
    fun decode(data: String): GifDocument? = readProject(data, null)

    internal fun decodeRecovery(data: String): GifDocument? = readProject(data, null, forRecovery = true)

    private fun readProject(data: String, context: Context?, forRecovery: Boolean = false): GifDocument? {
        if (data.length > MAX_BYTES) return null
        return try {
            val obj = JSONObject(data)
            val version = obj.optInt("version", 0)
            val hasOverlayOrder = obj.has("timedOverlayOrder")
            if (version !in 1..TIMED_BAR_OPACITY_VERSION || (version < 6 && obj.has("photoTrack")) ||
                (version == TIMED_OVERLAY_ORDER_VERSION && !hasOverlayOrder) ||
                (version < TIMED_OVERLAY_ORDER_VERSION && hasOverlayOrder) ||
                (version < 7 && obj.has("timedCaptions")) ||
                (version < 9 && obj.has("encodingPalette"))) return null
            val array = obj.optJSONArray("frames") ?: return null
            if (array.length() > GifMath.MAX_FRAMES) return null
            val list = (0 until array.length()).map { array.optString(it, "") }
            val v = obj.optJSONObject("video")
            val fingerprint = if (v?.has("fingerprint") == true) {
                if (version < 11) return null
                val source = v.getJSONObject("fingerprint")
                require(source.length() == 2)
                val bytes = source.get("bytes")
                require(bytes is Int || bytes is Long)
                GifVideoFingerprint(source.get("sha256") as String, (bytes as Number).toLong())
            } else {
                if (version == 11) return null
                null
            }
            val segments = if (v?.has("segments") == true) {
                if (version < 12) return null
                val items = v.getJSONArray("segments")
                require(items.length() in 1..GifVideoSegments.LIMIT)
                GifVideoSegments(List(items.length()) { index ->
                    val item = items.getJSONObject(index)
                    val holds = item.readFrameHolds(version)
                    require(item.length() == if (holds != null) 4 else 3)
                    GifVideoSegment(item.get("id") as String, exactLong(item, "start"), exactLong(item, "end"), holds)
                })
            } else {
                if (version == 12) return null
                null
            }
            val frameHolds = v?.readFrameHolds(version)
            if (frameHolds != null && segments != null) return null
            if (version == 14 && frameHolds == null && segments?.hasFrameHolds != true) return null
            if (version < 8 && v?.has("pingPong") == true) return null
            if (version == 8 && v?.optBoolean("pingPong", false) != true) return null
            val clip = if (v != null && obj.optInt("version") >= 2) {
                val times = if (v.has("times")) v.getJSONArray("times") else null
                if (times != null && times.length() > GifVideoMath.MAX_OUTPUT_FRAMES) return null
                val duration = v.optLong("durationMs", 0)
                val stamps = if (times == null) emptyList() else (0 until times.length()).map { index ->
                    when (val stamp = times.get(index)) {
                        is Int -> stamp.toLong()
                        is Long -> stamp
                        else -> return null
                    }
                }
                if (!validSourceTimes(stamps, duration)) return null
                GifVideoClip(
                    uri = v.optString("uri", ""),
                    durationMs = duration,
                    startMs = v.optLong("startMs", 0),
                    endMs = v.optLong("endMs", 0),
                    fps = v.optInt("fps", 8),
                    speedPercent = v.optInt("speed", 100),
                    reverse = v.optBoolean("reverse", false),
                    width = v.optInt("width", 480), height = v.optInt("height", 480),
                    sourceTimesMs = stamps, isGif = v.optBoolean("isGif"),
                    loopCount = v.optInt("loopCount", -1),
                    displayWidth = if (version >= 5 && v.has("displayWidth")) v.getInt("displayWidth") else null,
                    displayHeight = if (version >= 5 && v.has("displayHeight")) v.getInt("displayHeight") else null,
                    pingPong = version >= 8 && v.optBoolean("pingPong", false),
                    fingerprint = fingerprint,
                    segments = segments,
                    frameHolds = frameHolds
                )
            } else null
            fun <T : Enum<T>> find(items: Array<T>, key: String, fallback: T): T =
                items.firstOrNull { it.name == obj.optString(key) } ?: fallback
            val typed = when {
                version == 6 || (version >= 7 && obj.has("photoTrack")) -> obj.getJSONObject("photoTrack")
                else -> null
            }
            val track = typed?.let { timeline ->
                require(timeline.length() == 3 && clip == null && obj.get("version") == version)
                val frames = timeline.getJSONArray("frames")
                val minimum = if (forRecovery) 0 else 2
                require(frames.length() in minimum..GifMath.MAX_FRAMES)
                GifPhotoTrack(List(frames.length()) { index ->
                    val frame = frames.getJSONObject(index)
                    val source = if (frame.has("source")) {
                        require(version >= 10 && frame.length() == 4)
                        val value = frame.getJSONObject("source")
                        require(value.length() == 4)
                        val bytes = value.get("bytes")
                        require(bytes is Int || bytes is Long)
                        ProMaskSourceRef(value.get("sha256") as String, (bytes as Number).toLong(),
                            ProPixelSize(value.get("width") as Int, value.get("height") as Int))
                    } else {
                        require(frame.length() == 3)
                        null
                    }
                    GifPhotoFrame(frame.get("id") as String, frame.get("uri") as String,
                        frame.get("holdMs") as Int, source)
                })
            }
            val stackOrder = if (hasOverlayOrder) {
                val order = obj.getJSONArray("timedOverlayOrder")
                require(order.length() in 1..GifTimedCaptions.LIMIT)
                List(order.length()) { order.get(it) as String }
            } else null
            val captions = if (version == 7 || (version >= 8 && obj.has("timedCaptions"))) {
                val entries = obj.getJSONArray("timedCaptions")
                require(entries.length() in 1..GifTimedCaptions.LIMIT)
                fun tick(value: Any): Long = when (value) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> throw IllegalArgumentException("Invalid timed caption position.")
                }
                GifTimedCaptions(List(entries.length()) { index ->
                    val entry = entries.getJSONObject(index)
                    val kind = if (entry.has("kind")) {
                        require(version >= TIMED_GRAPHIC_VERSION && entry.get("kind") == GifTimedOverlayKind.COLOR_BAR.name)
                        GifTimedOverlayKind.COLOR_BAR
                    } else GifTimedOverlayKind.TEXT
                    val aboveCaption = entry.has("aboveCaption")
                    if (aboveCaption) require(version >= TIMED_STACKING_VERSION &&
                        kind == GifTimedOverlayKind.COLOR_BAR && entry.get("aboveCaption") == true)
                    val frontTextLayer = entry.has("frontTextLayer")
                    if (frontTextLayer) require(version >= TIMED_TEXT_LAYER_VERSION &&
                        kind == GifTimedOverlayKind.TEXT && entry.get("frontTextLayer") == true)
                    val size = if (entry.has("colorBarSize")) {
                        require(version >= TIMED_COLOR_BAR_SIZE_VERSION && kind == GifTimedOverlayKind.COLOR_BAR)
                        entry.readColorBarSize()
                    } else null
                    val tone = if (entry.has("initialTone")) {
                        require(version >= INITIAL_OVERLAY_TONE_VERSION)
                        GifCaptionTone.valueOf(entry.get("initialTone") as String).also {
                            require(it != GifCaptionTone.WHITE)
                        }
                    } else GifCaptionTone.WHITE
                    fun textSize(record: JSONObject): Int? {
                        if (!record.has("textSize")) return null
                        require(version >= TIMED_TEXT_SIZE_VERSION && kind == GifTimedOverlayKind.TEXT)
                        return (record.get("textSize") as? Int)?.takeIf { it in GifTimedCaption.TEXT_SIZE_RANGE }
                            ?: throw IllegalArgumentException("Invalid GIF text size")
                    }
                    fun barOpacity(record: JSONObject): Int? {
                        if (!record.has("barOpacity")) return null
                        require(version >= TIMED_BAR_OPACITY_VERSION && kind == GifTimedOverlayKind.COLOR_BAR)
                        return (record.get("barOpacity") as? Int)?.takeIf { it in GifTimedCaption.BAR_OPACITY_RANGE }
                            ?: throw IllegalArgumentException("Invalid GIF color bar opacity")
                    }
                    val startingSize = textSize(entry)
                    val startingOpacity = barOpacity(entry)
                    require(startingOpacity != GifTimedCaption.DEFAULT_BAR_OPACITY)
                    val baseFields = 5 + listOf(kind == GifTimedOverlayKind.COLOR_BAR, aboveCaption,
                        frontTextLayer, size != null, tone != GifCaptionTone.WHITE, startingSize != null,
                        startingOpacity != null).count { it }
                    val keys = if (entry.has("appearanceKeys")) {
                        require(version >= 13 && entry.length() == baseFields + 1)
                        val values = entry.getJSONArray("appearanceKeys")
                        require(values.length() in 1..GifCaptionAppearanceKeys.LIMIT)
                        GifCaptionAppearanceKeys(List(values.length()) { position ->
                            val value = values.getJSONObject(position)
                            val hasSize = value.has("colorBarSize")
                            val keyedSize = textSize(value)
                            val keyedOpacity = barOpacity(value)
                            val extraFields = listOf(hasSize, keyedSize != null, keyedOpacity != null).count { it }
                            require(value.length() == 3 + extraFields)
                            if (hasSize) require(version >= KEYED_COLOR_BAR_SIZE_VERSION &&
                                kind == GifTimedOverlayKind.COLOR_BAR)
                            GifCaptionAppearanceKey(tick(value.get("offset")),
                                GifCaptionPlacement.valueOf(value.get("placement") as String),
                                GifCaptionTone.valueOf(value.get("tone") as String),
                                if (hasSize) value.readColorBarSize() else null, keyedSize, keyedOpacity)
                        })
                    } else {
                        require(entry.length() == baseFields)
                        null
                    }
                    GifTimedCaption(entry.get("id") as String, entry.get("text") as String,
                        tick(entry.get("start")), tick(entry.get("end")),
                        GifCaptionPlacement.valueOf(entry.get("placement") as String), keys, kind,
                        aboveCaption, frontTextLayer, size, tone, startingSize,
                        startingOpacity ?: GifTimedCaption.DEFAULT_BAR_OPACITY)
                }, stackOrder)
            } else null
            if (stackOrder != null && captions == null) return null
            val encodingPalette = if (version == 9 || (version >= 10 && obj.has("encodingPalette"))) {
                val values = obj.getJSONObject("encodingPalette")
                val sharedTable = values.has("sharedTable")
                val diffusion = values.has("diffusionDither")
                require(values.length() == 2 + (if (sharedTable) 1 else 0) + (if (diffusion) 1 else 0))
                require(!sharedTable || (version >= SHARED_COLOR_TABLE_VERSION && values.get("sharedTable") == true))
                require(!diffusion || (version >= DIFFUSION_DITHER_VERSION && values.get("diffusionDither") == true))
                GifEncodingPalette(GifPaletteStyle.valueOf(values.getString("style")),
                    values.get("orderedDither") as Boolean, sharedTable = sharedTable, diffusionDither = diffusion)
            } else GifEncodingPalette.DEFAULT
            if (version <= SHARED_ADAPTIVE_DIFFUSION_VERSION &&
                ((version >= SHARED_ADAPTIVE_VERSION) != encodingPalette.sharedAdaptive ||
                    (version == SHARED_ADAPTIVE_DIFFUSION_VERSION) != encodingPalette.sharedAdaptiveDiffusion)) return null
            if (version <= DIFFUSION_DITHER_VERSION &&
                (version == DIFFUSION_DITHER_VERSION) != encodingPalette.diffusionDither) return null
            if (version <= SHARED_GRAYSCALE_VERSION &&
                (version == SHARED_GRAYSCALE_VERSION) != encodingPalette.sharedGrayscale) return null
            if (version == SHARED_COLOR_TABLE_VERSION && !encodingPalette.sharedTable) return null
            if (version == TIMED_GRAPHIC_VERSION &&
                captions?.items?.any { it.kind == GifTimedOverlayKind.COLOR_BAR } != true) return null
            if (version < TIMED_STACKING_VERSION &&
                (version == TIMED_OVERLAP_VERSION) != (captions?.hasOverlap == true)) return null
            if (version == TIMED_STACKING_VERSION && captions?.items?.any { it.aboveCaption } != true) return null
            if (version == TIMED_TEXT_LAYER_VERSION && captions?.items?.any { it.frontTextLayer } != true) return null
            val document = GifDocument(
                frames = list, delayMs = obj.optInt("delayMs", 350),
                size = find(GifSize.entries.toTypedArray(), "size", GifSize.MEDIUM),
                fit = find(GifFit.entries.toTypedArray(), "fit", GifFit.FIT),
                aspect = find(GifAspect.entries.toTypedArray(), "aspect", GifAspect.SQUARE),
                forever = obj.optBoolean("forever", true),
                repeatCount = if (obj.has("repeatCount")) obj.getInt("repeatCount").also {
                    if (it !in 1..GifMath.MAX_REPEAT_COUNT) return null
                } else null,
                edits = if (obj.has("edits")) EditDocumentCodec.decode(obj.getString("edits")) ?: return null
                    else EditDocument(),
                video = clip,
                photoTrack = track,
                photoDirection = typed?.let { GifPhotoDirection.valueOf(it.get("direction") as String) }
                    ?: GifPhotoDirection.FORWARD,
                photoSpeedPercent = typed?.let { it.get("speed") as Int } ?: 100,
                timedCaptions = captions,
                encodingPalette = encodingPalette
            ).takeIf { if (forRecovery) GifMath.validForRecovery(it) else GifMath.valid(it) } ?: return null
            if (version >= 6 && encode(document, forRecovery) != data) return null
            if (context == null || clip == null) document else restoreTimeline(context, document, clip, version)
        } catch (_: Exception) { null }
    }
    private fun GifColorBarSize.toJson(): JSONObject =
        JSONObject().put("width", widthPercent).put("height", heightPercent)

    private fun JSONObject.readColorBarSize(): GifColorBarSize {
        val value = getJSONObject("colorBarSize")
        require(value.length() == 2)
        return GifColorBarSize(value.get("width") as Int, value.get("height") as Int)
    }

    private fun encodeFrameHolds(holds: GifVideoFrameHolds): JSONArray =
        JSONArray().also { entries ->
            for (hold in holds.items) entries.put(JSONObject().put("at", hold.sourceTimeMs).put("ticks", hold.extraTicks))
        }

    private fun JSONObject.readFrameHolds(version: Int): GifVideoFrameHolds? {
        if (!has("holds")) return null
        require(version >= 14)
        val entries = getJSONArray("holds")
        require(entries.length() in 1..GifVideoFrameHolds.LIMIT)
        return GifVideoFrameHolds(List(entries.length()) { index ->
            val hold = entries.getJSONObject(index)
            require(hold.length() == 2)
            GifVideoFrameHold(exactLong(hold, "at"), hold.get("ticks") as Int)
        })
    }

    private fun validSourceTimes(stamps: List<Long>, duration: Long): Boolean {
        var previous = -1L
        for (time in stamps) {
            if (time <= previous || time >= duration) return false
            previous = time
        }
        return true
    }

    private fun exactLong(item: JSONObject, key: String): Long {
        val value = item.get(key)
        require(value is Int || value is Long)
        return (value as Number).toLong()
    }

    private fun restoreTimeline(context: Context, document: GifDocument, clip: GifVideoClip,
        version: Int): GifDocument? {
        val uri = Uri.parse(clip.uri)
        val source = when {
            // v2 saved edit parameters without frame timestamps or geometry.
            clip.fingerprint != null || clip.segments != null || clip.hasFrameHolds -> return document
            clip.sourceTimesMs.isEmpty() -> VideoGifSource.inspect(context, uri)
            version < 4 && !clip.isGif -> {
                // v3 used container duration. Keep existing projects readable offline.
                val visualEnd = try { VideoGifSource.visualDurationMs(context, uri) }
                    catch (_: Exception) { null }
                if (visualEnd == null || visualEnd >= clip.durationMs) return document
                clip.copy(durationMs = visualEnd, sourceTimesMs = clip.sourceTimesMs.takeWhile { it < visualEnd })
            }
            else -> return document
        }
        // A saved selection ending at the source boundary follows the corrected end.
        // Preserve explicit selections, even a deliberate hold inside the old audio tail.
        val end = if (clip.endMs == clip.durationMs && clip.startMs < source.durationMs)
            minOf(clip.endMs, source.durationMs) else clip.endMs
        val restored = source.copy(durationMs = maxOf(source.durationMs, end),
            startMs = clip.startMs, endMs = end, fps = clip.fps,
            speedPercent = clip.speedPercent, reverse = clip.reverse,
            displayWidth = clip.displayWidth, displayHeight = clip.displayHeight, pingPong = clip.pingPong)
        return document.copy(video = restored).takeIf(GifMath::valid)
    }

    @Synchronized fun names(context: Context): List<String> {
        NamedProjectIdentity.recoverDirectory(folder(context), ".gzgif", MAX_BYTES.toLong())
        return folder(context).listFiles()?.mapNotNull {
        val projectName = it.name.removeSuffix(".bak").removeSuffix(".save-pending")
        if (!it.isFile || !projectName.endsWith(".gzgif")) return@mapNotNull null
        try { String(Base64.getUrlDecoder().decode(projectName.removeSuffix(".gzgif")),
            Charsets.UTF_8) } catch (_: Exception) { null }
    }?.distinct()?.sortedBy { it.lowercase() } ?: emptyList()
    }

    fun save(context: Context, name: String, doc: GifDocument): Boolean =
        saveProject(context, name, doc, replaceExisting = true) == SaveResult.SAVED

    internal fun saveProject(context: Context, name: String, doc: GifDocument,
        replaceExisting: Boolean): SaveResult =
        when (val result = write(context, name, doc, null, replaceExisting)) {
            is ProjectSaveResult.Saved -> SaveResult.SAVED
            is ProjectSaveResult.Exists -> SaveResult.NAME_IN_USE
            is ProjectSaveResult.Rejected -> if (result.reason == ProjectSaveFailure.FULL)
                SaveResult.FULL else SaveResult.FAILED
        }

    fun saveNamed(context: Context, intent: ProjectSaveIntent,
        document: GifDocument): ProjectSaveResult =
        write(context, intent.requestedName, document, intent, replaceExisting = true)

    @Synchronized private fun write(context: Context, input: String, doc: GifDocument,
        intent: ProjectSaveIntent?, replaceExisting: Boolean): ProjectSaveResult {
        val clip = doc.video
        if ((clip != null && !validSourceTimes(clip.sourceTimesMs, clip.durationMs)) || !GifMath.valid(doc))
            return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
        if (intent?.expectedProject?.kind?.let { it != ProjectKind.GIF } == true)
            return ProjectSaveResult.Rejected(ProjectSaveFailure.TARGET_CHANGED)
        return try {
            val name = storedName(context, input)
                ?: return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_NAME)
            val key = id(name) ?: return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_NAME)
            val file = File(folder(context), "$key.gzgif")
            val data = encode(doc).toByteArray(Charsets.UTF_8)
            if (data.size > MAX_BYTES) return ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
            NamedProjectIdentity.recoverPublication(file, MAX_BYTES.toLong())
            val exists = file.exists() || File(file.path + ".bak").isFile
            val current = if (exists) NamedProjectIdentity.reference(context, ProjectKind.GIF,
                name, NamedProjectIdentity.fileVersion(file, MAX_BYTES.toLong())
                    ?: return ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)) else null
            if (intent != null) NamedProjectIdentity.authorize(ProjectKind.GIF, intent, current)
                ?.let { return it }
            else if (current != null && !replaceExisting) return ProjectSaveResult.Exists(current)
            if (!exists && names(context).size >= MAX_FILES)
                return ProjectSaveResult.Rejected(ProjectSaveFailure.FULL)
            val identity = current?.id ?: NamedProjectIdentity.reserve(context, ProjectKind.GIF,
                name, payloadExists = false)
            val version = NamedProjectIdentity.publish(file, data, MAX_BYTES.toLong())
            ProjectSaveResult.Saved(NamedProjectRef(ProjectKind.GIF, identity, name, version))
        } catch (_: OutOfMemoryError) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: IllegalArgumentException) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: Exception) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
        }
    }

    @Synchronized fun loadNamed(context: Context, input: String): NamedProject<GifDocument>? = try {
        val name = storedName(context, input)
        val key = name?.let(::id)
        if (name == null || key == null) null else {
            val file = File(folder(context), "$key.gzgif")
            val backup = File(file.path + ".bak")
            val staging = File(file.path + ".new")
            // A staging obstruction can coexist with a healthy published base.
            // Keep ambiguous backup states untouched and let the shared reader
            // verify the acknowledged payload without removing the obstruction.
            val obstructedStage = staging.exists() && !staging.isFile
            val blocked = (file.exists() && !file.isFile) || (backup.exists() && !backup.isFile) ||
                (obstructedStage && (backup.exists() || !file.isFile ||
                    NamedProjectIdentity.hasPendingPublication(file)))
            if (blocked) null else NamedProjectIdentity.readPayload(file, MAX_BYTES.toLong()) { stream, _ ->
                readProject(stream.bufferedReader(Charsets.UTF_8).readText(), context)
            }?.let { loaded ->
                NamedProject(NamedProjectIdentity.reference(context, ProjectKind.GIF,
                    name, loaded.version), loaded.content)
            }
        }
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    @Synchronized internal fun matchesSettledNamed(
        context: Context, expected: List<NamedProject<GifDocument>>
    ): Boolean = expected.all { matchesSettledNamedProject(context, it) }

    private fun matchesSettledNamedProject(context: Context, expected: NamedProject<GifDocument>): Boolean {
        val project = expected.project
        if (project.kind != ProjectKind.GIF) return false
        return try {
            val base = namedDeleteBase(context, project.name) ?: return false
            if (!isCleanDeleteBase(base)) return false
            val bytes = readBoundedPrimary(base) ?: return false
            val reference = NamedProjectIdentity.existingReference(
                context, ProjectKind.GIF, project.name, NamedProjectIdentity.version(bytes)
            )
            if (reference != project || !isCleanDeleteBase(base)) return false

            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            if ('\u0000' in text) return false
            val json = JSONTokener(text)
            val recipe = json.nextValue() as? JSONObject ?: return false
            if (json.nextClean() != '\u0000') return false
            val version = recipe.opt("version") as? Int ?: return false
            val document = decode(text) ?: return false
            // These older video recipes would need a provider read in restoreTimeline.
            val clip = document.video
            val needsHydration = clip != null && clip.fingerprint == null && clip.segments == null &&
                !clip.hasFrameHolds && (clip.sourceTimesMs.isEmpty() || (version < 4 && !clip.isGif))
            !needsHydration && document == expected.content
        } catch (_: JSONException) {
            false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: OutOfMemoryError) {
            false
        }
    }

    internal sealed class NamedDeleteTarget(val project: NamedProjectRef)
    private class LoadedDeleteTarget(project: NamedProjectRef) : NamedDeleteTarget(project)
    private class UnreadableBaseDeleteTarget(project: NamedProjectRef) : NamedDeleteTarget(project)

    @Synchronized internal fun identifyNamedDelete(context: Context, input: String): NamedDeleteTarget? {
        val base = namedDeleteBase(context, input)
        val cleanBeforeLoad = base != null && isCleanDeleteBase(base)
        loadNamed(context, input)?.let { return LoadedDeleteTarget(it.project) }
        if (base == null || !cleanBeforeLoad) return null
        return unreadableDeleteReference(context, input, base)?.let(::UnreadableBaseDeleteTarget)
    }

    @Synchronized internal fun deleteNamed(context: Context, target: NamedDeleteTarget): Boolean =
        when (target) {
            is LoadedDeleteTarget -> deleteNamed(context, target.project)
            is UnreadableBaseDeleteTarget -> {
                val expected = target.project
                val base = namedDeleteBase(context, expected.name)
                if (base == null || unreadableDeleteReference(context, expected.name, base) != expected)
                    false
                else try {
                    // The confirmed base is the only payload. Do not run recovery on this path.
                    Files.delete(base.toPath())
                    NamedProjectIdentity.forget(context, ProjectKind.GIF, expected.name)
                    true
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
        }

    private fun namedDeleteBase(context: Context, name: String): File? {
        val key = id(name) ?: return null
        return File(File(context.filesDir, PROJECT_DIRECTORY), "$key.gzgif")
    }

    private fun isCleanDeleteBase(base: File): Boolean = try {
        val path = base.toPath()
        if (!Files.isDirectory(path.parent, NOFOLLOW_LINKS) || !Files.isRegularFile(path, NOFOLLOW_LINKS))
            false
        else listOf(
            ".bak", ".new",
            ".save-pending", ".save-pending.bak", ".save-pending.new",
            ".save-previous", ".save-previous.bak", ".save-previous.new",
        ).all { suffix -> Files.notExists(path.resolveSibling(path.fileName.toString() + suffix), NOFOLLOW_LINKS) }
    } catch (_: SecurityException) {
        false
    }

    private fun readBoundedPrimary(base: File): ByteArray? {
        return Files.newByteChannel(base.toPath(), READ, NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            if (length !in 1L..MAX_BYTES.toLong()) return null
            val data = ByteArray(length.toInt())
            val input = DataInputStream(Channels.newInputStream(channel))
            input.readFully(data)
            if (input.read() != -1 || channel.size() != length) return null
            data
        }
    }

    private fun unreadableDeleteReference(context: Context, name: String, base: File): NamedProjectRef? {
        return try {
            if (!isCleanDeleteBase(base)) return null
            val bytes = readBoundedPrimary(base) ?: return null
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            if ('\u0000' in text) return null
            val json = JSONTokener(text)
            val recipe = json.nextValue() as? JSONObject ?: return null
            if (json.nextClean() != '\u0000') return null
            val version = recipe.opt("version") as? Int ?: return null
            if (version !in 1..TIMED_BAR_OPACITY_VERSION) return null

            // This required field is checked before any source/provider lookup.
            if (recipe.optJSONArray("frames") != null || !isCleanDeleteBase(base)) return null
            NamedProjectIdentity.existingReference(context, ProjectKind.GIF, name, NamedProjectIdentity.version(bytes))
        } catch (_: JSONException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    @Synchronized fun deleteNamed(context: Context, expected: NamedProjectRef): Boolean {
        if (expected.kind != ProjectKind.GIF) return false
        val current = loadNamed(context, expected.name)?.project ?: return false
        return current == expected && deleteProject(context, current.name)
    }

    @Synchronized internal fun deleteProject(context: Context, name: String): Boolean {
        val canonical = storedName(context, name) ?: return false
        val id = id(canonical) ?: return false
        val file = File(folder(context), "$id.gzgif")
        try { NamedProjectIdentity.recoverPublication(file, MAX_BYTES.toLong()) }
        catch (_: Exception) { return false }
        val backup = File(file.path + ".bak")
        val staged = File(file.path + ".new")
        if (!file.isFile && !backup.isFile) return false
        val files = listOf(staged, file, backup)
        if (files.any { it.exists() && !it.isFile }) return false
        // A legacy backup is authoritative until recovery. Remove it last.
        return try {
            val deleted = files.all { !it.exists() || it.delete() }
            if (deleted) NamedProjectIdentity.forget(context, ProjectKind.GIF, canonical)
            deleted
        } catch (_: SecurityException) { false }
    }

    @Synchronized fun load(context: Context, name: String): GifDocument? {
        val id = storedName(context, name)?.let(::id) ?: return null
        val file = File(folder(context), "$id.gzgif")
        try { NamedProjectIdentity.recoverPublication(file, MAX_BYTES.toLong()) }
        catch (_: Exception) { return null }
        // Legacy AtomicFile restores the backup first, including when there is no base file.
        val backup = File(file.path + ".bak")
        val recoverable = if (backup.exists()) backup else file
        if (!recoverable.isFile || recoverable.length() > MAX_BYTES) return null
        return try {
            AtomicFile(file).openRead().bufferedReader().use { readProject(it.readText(), context) }
        } catch (_: Exception) { null }
    }
}
