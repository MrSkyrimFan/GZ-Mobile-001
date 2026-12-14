package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifMath
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifUndoStack
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVerifiedVideo
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Native edit recovery, independent of named projects and staged GIF exports. */
internal object GifRootRecoveryStore {
    private const val FILE_NAME = "gz_gif_last_root"
    private const val VIDEO_CAPTION_VIEW_VERSION = 4
    private const val PHOTO_CAPTION_VIEW_VERSION = 5
    private const val MULTIPLE_VIDEO_RELINK_VERSION = 6
    private const val MAX_BYTES = 12_000_000L
    private const val MAX_HISTORY = 30
    private const val MAX_PHOTO_RELINKS = (2 + 2 * MAX_HISTORY) * GifMath.MAX_FRAMES
    private const val MAX_IDENTITIES = 1 + 4 * MAX_HISTORY
    private const val MAX_RECIPES = 1 + 2 * MAX_IDENTITIES + 2 * MAX_HISTORY
    private const val MAX_SOURCES = 240
    private const val MAX_SOURCE_BYTES = 512L * 1024 * 1024
    private const val MAX_VERIFY_BYTES = 768L * 1024 * 1024
    private val hex = Regex("[0-9a-f]{64}")

    data class Capture(val document: GifDocument, val session: GifWorkspaceSession, val revision: Long)

    internal data class SourceKey(val ownerId: String, val uri: String)
    internal data class Fingerprint(val bytes: Long, val sha256: String) {
        init {
            require(bytes in 1..MAX_SOURCE_BYTES && hex.matches(sha256))
        }
    }

    data class Draft internal constructor(
        val capture: Capture,
        internal val sources: Map<SourceKey, Fingerprint>
    )

    data class Snapshot(val draft: Draft?, val version: String?)
    data class Retirement(val previous: Snapshot, val version: String)

    class SourceUnavailable(val source: SourceKey, cause: Exception) :
        IOException("An original GIF source could not be verified.", cause)

    class MissingOriginal(
        val version: String, val source: SourceKey, val picker: GifMediaPickKind, val photoFrame: Int?
    ) : IOException("Locate the original file to recover this GIF project.")

    fun missingOriginal(snapshot: Snapshot, unavailable: SourceUnavailable): MissingOriginal? {
        val draft = snapshot.draft ?: return null
        val capture = draft.capture
        val active = capture.session.identity ?: return null
        val key = unavailable.source
        val owner = capture.session.identities[key.ownerId] ?: return null
        val expected = draft.sources[key] ?: return null
        val current = capture.document.takeIf { owner.ownerId == active.ownerId }
        val clip = videoAtOriginal(capture, owner, current, key.uri, expected)?.video
        val photoFrame = current?.photoTrack?.frames?.indexOfFirst {
            it.matchesOriginal(key.uri, expected)
        }?.takeIf { it >= 0 }?.plus(1)
        val picker = when {
            clip != null ->
                if (clip.isGif) GifMediaPickKind.RELINK_GIF else GifMediaPickKind.RELINK_VIDEO
            current?.video == null && (photoFrame != null || hasRetainedPhoto(capture, owner, key.uri, expected)) ->
                GifMediaPickKind.RELINK_PHOTO
            else -> return null
        }
        return MissingOriginal(checkNotNull(snapshot.version), key, picker, photoFrame)
    }

    fun replaceMissingOriginal(snapshot: Snapshot, missing: MissingOriginal, uri: Uri): Draft {
        check(snapshot.version == missing.version) { "The saved GIF work changed." }
        val previous = checkNotNull(snapshot.draft)
        val capture = previous.capture
        val session = capture.session
        val active = checkNotNull(session.identity)
        val identity = session.identities.getValue(missing.source.ownerId)
        val current = capture.document.takeIf { identity.ownerId == active.ownerId }
        val owner = current?.let(identity::keepingCurrentLocators) ?: identity
        require(uri.scheme == "content")
        if (uri.toString() == missing.source.uri) return previous
        val retained = documents(capture).filter { it.first == owner.ownerId }.map { it.second }
        val expected = checkNotNull(previous.sources[missing.source])
        val rebound = if (missing.picker == GifMediaPickKind.RELINK_PHOTO) {
            rebuildPhotoLocators(owner, current, missing.source, expected, uri.toString(), retained)
        } else {
            val original = checkNotNull(videoAtOriginal(capture, owner, current, missing.source.uri, expected))
            val video = checkNotNull(original.video)
            require(missing.picker == if (video.isGif) GifMediaPickKind.RELINK_GIF else GifMediaPickKind.RELINK_VIDEO)
            owner.rebindingVideo(original, video.copy(uri = uri.toString()), retained)
        }
        val document = if (current == null) capture.document else rebound.readable(current)
        val revision = Math.addExact(capture.revision, 1L)
        val mounted = forMount(Capture(document, session.copy(identity = if (current == null) active else rebound,
            identities = session.identities + (rebound.ownerId to rebound), contentRevision = revision), revision))
        return Draft(mounted, requirements(mounted))
    }

    private fun rebuildPhotoLocators(
        identity: GifDocumentIdentity, currentDocument: GifDocument?, key: SourceKey,
        expected: Fingerprint, replacement: String, retained: List<GifDocument>
    ): GifDocumentIdentity {
        val current = currentDocument?.let(identity::keepingCurrentLocators) ?: identity
        val retainedFrames = retained.flatMap { it.photoTrack?.frames.orEmpty() }
        val source = retainedFrames.asSequence().map { current.photoRelinks[it.id]?.resolve(it) ?: it }
            .firstOrNull { it.matchesOriginal(key.uri, expected) }?.sourceIdentity
            ?: error("The remembered GIF photo changed.")
        val matching = retainedFrames.filter {
            val resolved = current.photoRelinks[it.id]?.resolve(it) ?: it
            resolved.uri == key.uri && resolved.sourceIdentity == source
        }.groupBy { it.id }
        val bindings = current.photoRelinks.toMutableMap()
        for ((id, frames) in matching) {
            val replaced = frames.mapTo(mutableSetOf()) { it.uri } + key.uri - replacement
            bindings[id] = GifPhotoRelink(replacement, source, replaced)
        }
        return current.copy(photoRelinks = bindings)
    }

    private fun hasRetainedPhoto(
        capture: Capture, owner: GifDocumentIdentity, uri: String, expected: Fingerprint
    ): Boolean {
        val current = if (owner.ownerId == capture.session.identity?.ownerId)
            owner.keepingCurrentLocators(capture.document) else owner
        return documents(capture).any { (id, document) ->
            id == owner.ownerId && current.readable(document).photoTrack?.frames.orEmpty().any {
                it.matchesOriginal(uri, expected)
            }
        }
    }

    private fun videoAtOriginal(
        capture: Capture, owner: GifDocumentIdentity, current: GifDocument?, uri: String, expected: Fingerprint
    ): GifDocument? {
        fun matches(document: GifDocument): Boolean {
            val clip = document.video ?: return false
            val fingerprint = clip.fingerprint ?: return false
            return clip.uri == uri && Fingerprint(fingerprint.bytes, fingerprint.sha256) == expected
        }
        if (current != null && matches(current)) return current
        val effectiveOwner = current?.let(owner::keepingCurrentLocators) ?: owner
        return documents(capture).asSequence().filter { it.first == owner.ownerId }
            .map { effectiveOwner.readable(it.second) }.firstOrNull(::matches)
    }

    private fun GifPhotoFrame.matchesOriginal(uri: String, expected: Fingerprint): Boolean =
        this.uri == uri && sourceIdentity?.let { Fingerprint(it.bytes, it.sha256) == expected } == true

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized fun read(context: Context): Snapshot = read(file(context))

    fun bind(context: Context, capture: Capture, previous: Draft?, checkActive: () -> Unit): Draft {
        val requirements = requirements(capture)
        val earlier = previous?.sources.orEmpty()
        require(requirements.all { (key, expected) -> earlier[key] == null || earlier[key] == expected }) {
            "A GIF source identity changed."
        }
        val sourcesToRead = requirements.filter { (key, _) -> key !in earlier }
        verifySources(context, sourcesToRead, checkActive)
        return Draft(capture, requirements)
    }

    fun verify(context: Context, draft: Draft, checkActive: () -> Unit) =
        verify(context, draft, null, checkActive)

    fun verify(context: Context, draft: Draft, selected: SourceKey?, checkActive: () -> Unit) {
        val fingerprints = draft.sources
        check(requirements(draft.capture) == fingerprints) { "A GIF source identity changed." }
        // Authenticate the just-picked original before asking for another unavailable source.
        val ordered = if (selected == null) fingerprints else
            linkedMapOf(selected to checkNotNull(fingerprints[selected])).apply { putAll(fingerprints) }
        verifySources(context, ordered, checkActive)
        val session = draft.capture.session
        for (owner in session.identities.values) {
            val reference = owner.project ?: continue
            checkActive()
            val named = GifStore.loadNamed(context, reference.name)
            check(named != null && named.project == reference && named.content == owner.savedDocument) {
                "A saved GIF project changed."
            }
        }
    }

    @Synchronized fun publish(context: Context, expected: Snapshot, draft: Draft,
        checkActive: () -> Unit): Snapshot {
        val path = file(context)
        val current = read(path)
        check(current.version == expected.version) { "The GIF recovery copy changed." }
        val before = current.draft?.capture
        val after = draft.capture
        if (before?.session?.identity?.ownerId == after.session.identity?.ownerId && before != null) {
            check(before.revision <= after.revision) { "A newer GIF edit already exists." }
            if (before.revision == after.revision) check(before.document == after.document) { "Two GIF edits share one revision." }
        }
        if (current.draft == draft) return current
        val bytes = encode(draft)
        return Snapshot(draft, publish(path, bytes, checkActive))
    }

    @Synchronized fun retire(context: Context, ownerId: String, expectedVersion: String?): Retirement? {
        val path = file(context)
        val current = read(path)
        if (current.draft?.capture?.session?.identity?.ownerId != ownerId) return null
        if (current.version != expectedVersion) throw IOException("A newer GIF recovery copy already exists.")
        val marker = JSONObject().put("version", 1).put("retired", UUID.randomUUID().toString())
            .toString().toByteArray(Charsets.UTF_8)
        return Retirement(current, publish(path, marker) {})
    }

    @Synchronized fun undoRetirement(context: Context, retired: Retirement) {
        val path = file(context)
        val current = read(path)
        if (current.version != retired.version || current.draft != null) return
        val bytes = encode(checkNotNull(retired.previous.draft))
        check(NamedProjectIdentity.version(bytes) == retired.previous.version)
        publish(path, bytes) {}
    }

    private fun publish(file: File, bytes: ByteArray, checkActive: () -> Unit): String =
        NamedProjectIdentity.publish(file, bytes, MAX_BYTES) { path, expected, max ->
            checkActive()
            NamedProjectIdentity.verify(path, expected, max)
            GifRootPublishProbe.onVerifiedCandidate?.invoke(path)
            checkActive()
        }

    private fun read(file: File): Snapshot {
        val parsed = NamedProjectIdentity.readPayload(file, MAX_BYTES) { stream, length ->
            val raw = ByteArray(length.toInt())
            java.io.DataInputStream(stream).readFully(raw)
            if (stream.read() != -1) return@readPayload null
            decode(raw)
        }
        if (parsed != null) return parsed.content.copy(version = parsed.version)
        if (file.exists() || File(file.path + ".bak").exists()) throw IOException("The GIF recovery copy is damaged.")
        return Snapshot(null, null)
    }

    private fun validId(value: String): Boolean = UUID.fromString(value).let {
        it.toString() == value && it != UUID(0L, 0L)
    }

    private fun route(document: GifDocument) =
        if (document.video == null && (document.frames.isNotEmpty() || document.photoTrack != null))
            GifWorkspaceRoute.PHOTOS else GifWorkspaceRoute.VIDEO

    private fun documents(capture: Capture): List<Pair<String, GifDocument>> = buildList {
        val session = capture.session
        val active = checkNotNull(session.identity)
        add(active.ownerId to capture.document)
        for (identity in session.identities.values) {
            add(identity.ownerId to identity.entryDocument)
            identity.savedDocument?.let { add(identity.ownerId to it) }
        }
        for (entry in session.history.undo + session.history.redo) {
            add(checkNotNull(entry.identity).ownerId to entry.document)
        }
    }.distinct()

    private fun recoveryIdentities(capture: Capture): Map<String, GifDocumentIdentity> {
        val session = capture.session
        val active = checkNotNull(session.identity)
        return session.identities + (active.ownerId to active.keepingCurrentLocators(capture.document))
    }

    /** Resolve historical locators only after cold recovery has verified its originals. */
    fun forMount(capture: Capture): Capture {
        val session = capture.session
        val identities = recoveryIdentities(capture)
        if (identities.values.none { it.videoRelinks.isNotEmpty() || it.photoRelinks.isNotEmpty() }) return capture
        val head = GifProjectSnapshot(capture.document, session.savedName, checkNotNull(session.route), session.identity,
            capture.document.photoTrack?.frames?.getOrNull(session.photoIndex)?.id)

        fun resolveStack(entries: List<GifProjectSnapshot>): List<GifProjectSnapshot> = buildList {
            var nearest = head
            for (entry in entries.asReversed()) {
                val owner = identities.getValue(checkNotNull(entry.identity).ownerId)
                val resolved = entry.copy(document = owner.readable(entry.document))
                // The old locator is already replaced in the mounted history. Keep each authored edit.
                val transportOnly = resolved.document != entry.document && resolved.document == nearest.document &&
                    entry.route == nearest.route && entry.identity?.ownerId == nearest.identity?.ownerId &&
                    entry.savedName == nearest.savedName && entry.selectedPhotoId == nearest.selectedPhotoId
                if (!transportOnly) {
                    add(resolved)
                    nearest = resolved
                }
            }
        }.asReversed()

        val history = session.history
        return capture.copy(session = session.copy(history =
            GifUndoStack(resolveStack(history.undo), resolveStack(history.redo))))
    }

    private fun requirements(capture: Capture): Map<SourceKey, Fingerprint> {
        val active = capture.document
        val currentVideo = active.video
        val currentPhotos = active.photoTrack
        require(if (currentVideo != null) currentVideo.fingerprint != null
            else currentPhotos != null && currentPhotos.frames.all { it.sourceIdentity != null }) {
            "Verify the current GIF originals before keeping this work for recovery."
        }
        val output = linkedMapOf<SourceKey, Fingerprint?>()
        fun add(owner: String, uri: String, expected: Fingerprint?) {
            require(uri.startsWith("content://") && uri.length <= 4096)
            val key = SourceKey(owner, uri)
            val prior = output[key]
            require(prior == null || expected == null || prior == expected)
            output[key] = prior ?: expected
            require(output.size <= MAX_SOURCES)
        }
        val identities = recoveryIdentities(capture)
        for ((owner, declared) in documents(capture)) {
            val document = identities.getValue(owner).readable(declared)
            val video = document.video
            if (video != null) {
                add(owner, video.uri, video.fingerprint?.let { Fingerprint(it.bytes, it.sha256) })
            } else {
                for ((i, uri) in document.frames.withIndex()) {
                    val identity = document.photoTrack?.frames?.getOrNull(i)?.sourceIdentity
                    add(owner, uri, identity?.let { Fingerprint(it.bytes, it.sha256) })
                }
            }
        }
        val bound = output.mapValues { (_, value) ->
            requireNotNull(value) { "A source in the GIF edit history could not be verified." }
        }
        require(bound.isNotEmpty()) { "No GIF originals are available for recovery." }
        require(bound.entries.distinctBy { (key, expected) -> key.uri to expected }
            .sumOf { it.value.bytes } <= MAX_VERIFY_BYTES) { "This GIF recovery copy is too large to verify." }
        return bound
    }

    private fun verifySources(context: Context, sources: Map<SourceKey, Fingerprint>, checkActive: () -> Unit) {
        val inputs = sources.entries.distinctBy { (key, expected) -> key.uri to expected }
        require(inputs.sumOf { it.value.bytes } <= MAX_VERIFY_BYTES) { "This GIF recovery copy is too large to verify." }
        for ((key, expected) in inputs) {
            checkActive()
            try {
                GifVerifiedVideo.verify(context, Uri.parse(key.uri),
                    GifVideoFingerprint(expected.sha256, expected.bytes), checkActive)
            } catch (failure: IOException) {
                throw SourceUnavailable(key, failure)
            } catch (failure: SecurityException) {
                throw SourceUnavailable(key, failure)
            }
        }
    }

    /** The first part of an occurrence is already represented by its ordinary seek position. */
    fun isInteriorVideoCaptionTick(document: GifDocument, frame: Int, tick: Long): Boolean {
        if (document.video?.fingerprint == null) return false
        val schedule = document.captionSchedule() ?: return false
        val part = schedule.partAt(tick) ?: return false
        return part.sourceIndex == frame && part.start == tick && tick > schedule.periodParts(frame).first().start
    }

    /** A photo index alone selects the first part of its first playback occurrence. */
    fun isNonDefaultPhotoCaptionTick(document: GifDocument, index: Int, tick: Long): Boolean {
        if (document.video != null) return false
        val photo = document.photoTrack?.frames?.getOrNull(index) ?: return false
        if (photo.sourceIdentity == null) return false
        val playback = document.photoPlayback() ?: return false
        val schedule = document.captionSchedule() ?: return false
        val part = schedule.partAt(tick) ?: return false
        val firstOccurrence = playback.indexOfFirst { it.frame.id == photo.id }
        return firstOccurrence >= 0 && part.start == tick && playback[part.sourceIndex].frame.id == photo.id &&
            (part.sourceIndex != firstOccurrence || tick > schedule.periodParts(firstOccurrence).first().start)
    }

    private fun validate(capture: Capture) {
        val s = capture.session
        require(GifMath.validForRecovery(capture.document) && capture.revision >= 0 &&
            route(capture.document) == s.route)
        require(capture.revision == s.contentRevision)
        require(s.photoIndex in 0..GifMath.MAX_FRAMES && s.videoSeek >= 0 && s.videoPosition >= 0)
        s.videoCaptionTick?.let { tick ->
            require(s.route == GifWorkspaceRoute.VIDEO && s.videoPosition == s.videoSeek &&
                isInteriorVideoCaptionTick(capture.document, s.videoSeek, tick))
        }
        s.photoCaptionTick?.let { tick ->
            require(s.route == GifWorkspaceRoute.PHOTOS &&
                isNonDefaultPhotoCaptionTick(capture.document, s.photoIndex, tick))
        }
        val active = checkNotNull(s.identity)
        require(s.identities[active.ownerId] == active && active.project?.name == s.savedName)
        require(s.history.undo.size <= MAX_HISTORY && s.history.redo.size <= MAX_HISTORY)
        require(s.identities.size <= 1 + 2 * MAX_HISTORY)
        for ((id, owner) in s.identities) {
            require(id == owner.ownerId && validId(id))
            require((owner.project == null) == (owner.savedDocument == null))
            owner.project?.let {
                require(it.kind == ProjectKind.GIF && validId(it.id) && hex.matches(it.version) &&
                    it.name.isNotBlank() && it.name.length <= 36)
            }
        }
        for (entry in s.history.undo + s.history.redo) {
            val id = checkNotNull(entry.identity)
            require(id.ownerId in s.identities && (entry.document == GifDocument() || entry.route == route(entry.document)))
            require(entry.savedName == null || entry.savedName.length in 1..36)
            entry.selectedPhotoId?.let { selected ->
                require(entry.document.photoTrack?.frames?.any { it.id == selected } == true)
            }
        }
    }

    private fun encode(draft: Draft): ByteArray {
        val capture = draft.capture
        validate(capture)
        val s = capture.session
        val declarations = requirements(capture)
        val sources = draft.sources
        require(sources == declarations)
        val recipes = linkedMapOf<GifDocument, Int>()
        val identities = linkedMapOf<GifDocumentIdentity, Int>()
        fun recipe(doc: GifDocument): Int = recipes.getOrPut(doc) { recipes.size }
        fun identity(value: GifDocumentIdentity): Int = identities.getOrPut(value) { identities.size }
        fun entries(items: List<GifProjectSnapshot>): JSONArray = JSONArray().apply {
            items.forEach { item ->
                put(JSONObject().put("doc", recipe(item.document)).put("owner", identity(checkNotNull(item.identity)))
                    .put("name", item.savedName.orEmpty()).put("route", item.route.name)
                    .put("selected", item.selectedPhotoId.orEmpty()))
            }
        }
        val storedIdentities = s.identities.values + (s.history.undo + s.history.redo).mapNotNull { it.identity }
        val version = when {
            storedIdentities.any { it.videoRelinks.size > 1 } -> MULTIPLE_VIDEO_RELINK_VERSION
            s.photoCaptionTick != null -> PHOTO_CAPTION_VIEW_VERSION
            s.videoCaptionTick != null -> VIDEO_CAPTION_VIEW_VERSION
            storedIdentities.any { it.photoRelinks.isNotEmpty() } -> 3
            storedIdentities.any { it.videoRelinks.isNotEmpty() } -> 2
            else -> 1
        }
        val root = JSONObject().put("version", version).put("revision", capture.revision)
            .put("active", recipe(capture.document)).put("owner", identity(checkNotNull(s.identity)))
            .put("route", checkNotNull(s.route).name).put("tool", s.photoTool.name).put("photo", s.photoIndex)
            .put("tab", s.videoTab.name).put("seek", s.videoSeek).put("position", s.videoPosition)
            .put("collapsed", s.videoCollapsed).put("photoChrome", s.photoChromeVisible)
            .put("videoChrome", s.videoChromeVisible).put("photoExpanded", s.photoToolsExpanded)
            .put("offerExport", s.offerExportRecoveryOnEntry)
            .put("owners", JSONArray(s.identities.values.sortedBy { it.ownerId }.map(::identity)))
            .put("undo", entries(s.history.undo)).put("redo", entries(s.history.redo))
        s.videoCaptionTick?.let { root.put("videoCaptionTick", it) }
        s.photoCaptionTick?.let { root.put("photoCaptionTick", it) }
        val identityTable = JSONArray()
        for (value in identities.keys) {
            val item = JSONObject().put("id", value.ownerId).put("entry", recipe(value.entryDocument))
            value.project?.let {
                item.put("name", it.name).put("project", it.id).put("version", it.version)
                    .put("saved", recipe(checkNotNull(value.savedDocument)))
            }
            when (value.videoRelinks.size) {
                0 -> Unit
                1 -> item.put("videoRelink", encodeVideoRelink(value.videoRelinks.single()))
                else -> item.put("videoRelinks", JSONArray().apply {
                    value.videoRelinks.forEach { binding -> put(encodeVideoRelink(binding)) }
                })
            }
            if (value.photoRelinks.isNotEmpty()) {
                item.put("photoRelinks", JSONArray().apply {
                    for ((frame, binding) in value.photoRelinks.toSortedMap()) {
                        put(JSONObject().put("frame", frame).put("uri", binding.uri)
                            .put("sha256", binding.source.sha256).put("bytes", binding.source.bytes)
                            .put("width", binding.source.size.width).put("height", binding.source.size.height)
                            .put("replaced", JSONArray(binding.replaced.sorted())))
                    }
                })
            }
            identityTable.put(item)
        }
        root.put("identity", identityTable)
        require(recipes.size in 1..MAX_RECIPES)
        val table = JSONArray()
        var recipeBytes = 0L
        for (doc in recipes.keys) {
            val text = if (doc == GifDocument()) "" else GifStore.encodeRecovery(doc)
            val decoded = if (text.isEmpty()) GifDocument() else GifStore.decodeRecovery(text)
            require(decoded == doc)
            recipeBytes += text.toByteArray(Charsets.UTF_8).size
            require(recipeBytes <= MAX_BYTES)
            table.put(text)
        }
        root.put("recipes", table)
        root.put("sources", JSONArray().apply {
            for ((key, value) in sources.entries.sortedWith(compareBy({ it.key.ownerId }, { it.key.uri }))) {
                put(JSONObject().put("owner", key.ownerId).put("uri", key.uri)
                    .put("bytes", value.bytes).put("sha256", value.sha256))
            }
        })
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong() <= MAX_BYTES)
        check(decode(bytes)?.draft == draft) { "The GIF recovery copy could not be read back." }
        return bytes
    }

    private fun decodeRelinkUris(value: JSONObject): Set<String> {
        val replaced = value.getJSONArray("replaced")
        require(replaced.length() in 1..64)
        val uris = List(replaced.length()) { replaced.getString(it) }.toSet()
        require(uris.size == replaced.length())
        return uris
    }

    private fun encodeVideoRelink(binding: GifVideoRelink): JSONObject =
        JSONObject().put("uri", binding.uri)
            .put("sha256", binding.fingerprint.sha256).put("bytes", binding.fingerprint.bytes)
            .put("gif", binding.isGif).put("replaced", JSONArray(binding.replaced.sorted()))

    private fun decodeVideoRelink(value: JSONObject): GifVideoRelink =
        GifVideoRelink(value.getString("uri"),
            GifVideoFingerprint(value.getString("sha256"), value.getLong("bytes")),
            value.getBoolean("gif"), decodeRelinkUris(value))

    private fun decode(bytes: ByteArray): Snapshot? {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        val version = root.getInt("version")
        if (version !in 1..MULTIPLE_VIDEO_RELINK_VERSION) return null
        if (root.has("retired")) {
            return if (version == 1 && root.length() == 2 && validId(root.getString("retired"))) Snapshot(null, null) else null
        }
        val multipleBindings = version == MULTIPLE_VIDEO_RELINK_VERSION
        val hasVideoCaptionView = root.has("videoCaptionTick")
        val hasPhotoCaptionView = root.has("photoCaptionTick")
        if (hasVideoCaptionView && hasPhotoCaptionView ||
            !multipleBindings && (hasVideoCaptionView != (version == VIDEO_CAPTION_VIEW_VERSION) ||
                hasPhotoCaptionView != (version == PHOTO_CAPTION_VIEW_VERSION))) return null
        if ((multipleBindings || hasVideoCaptionView || hasPhotoCaptionView) && root.get("version") != version) return null
        val captionTick = if (hasVideoCaptionView || hasPhotoCaptionView) {
            val field = if (hasPhotoCaptionView) "photoCaptionTick" else "videoCaptionTick"
            when (val tick = root.get(field)) {
                is Int -> tick.toLong()
                is Long -> tick
                else -> return null
            }
        } else null
        val values = root.getJSONArray("recipes")
        if (values.length() !in 1..MAX_RECIPES) return null
        val recipes = List(values.length()) { i ->
            val text = values.getString(i)
            if (text.isEmpty()) GifDocument() else GifStore.decodeRecovery(text) ?: return null
        }
        val raw = root.getJSONArray("identity")
        if (raw.length() !in 1..MAX_IDENTITIES) return null
        val identities = List(raw.length()) { i ->
            val item = raw.getJSONObject(i)
            val name = item.optString("name")
            val bindings = when {
                item.has("videoRelinks") -> {
                    if (!multipleBindings || item.has("videoRelink")) return null
                    val group = item.getJSONArray("videoRelinks")
                    if (group.length() !in 2..GifDocumentIdentity.MAX_VIDEO_RELINKS) return null
                    List(group.length()) { index -> decodeVideoRelink(group.getJSONObject(index)) }
                }
                item.has("videoRelink") -> {
                    if (version < 2) return null
                    listOf(decodeVideoRelink(item.getJSONObject("videoRelink")))
                }
                else -> emptyList()
            }
            val photos = if (item.has("photoRelinks")) {
                if (version < 3) return null
                val array = item.getJSONArray("photoRelinks")
                if (array.length() !in 1..MAX_PHOTO_RELINKS) return null
                val entries = List(array.length()) { index ->
                    val value = array.getJSONObject(index)
                    val frame = value.getString("frame")
                    if (!validId(frame)) return null
                    val source = ProMaskSourceRef(value.getString("sha256"), value.getLong("bytes"),
                        ProPixelSize(value.getInt("width"), value.getInt("height")))
                    frame to GifPhotoRelink(value.getString("uri"), source, decodeRelinkUris(value))
                }.toMap()
                if (entries.size != array.length()) return null
                entries
            } else emptyMap()
            GifDocumentIdentity(item.getString("id"), recipes[item.getInt("entry")],
                if (name.isEmpty()) null else NamedProjectRef(ProjectKind.GIF,
                    item.getString("project"), name, item.getString("version")),
                if (name.isEmpty()) null else recipes[item.getInt("saved")], bindings, photos)
        }
        if (multipleBindings != identities.any { it.videoRelinks.size > 1 }) return null
        val owner = identities[root.getInt("owner")]
        val keys = root.getJSONArray("owners")
        if (keys.length() !in 1..1 + 2 * MAX_HISTORY) return null
        val retained = List(keys.length()) { identities[keys.getInt(it)] }.associateBy { it.ownerId }
        if (retained.size != keys.length()) return null
        fun entries(name: String): List<GifProjectSnapshot> {
            val list = root.getJSONArray(name)
            require(list.length() <= MAX_HISTORY)
            return List(list.length()) { i ->
                val entry = list.getJSONObject(i)
                GifProjectSnapshot(recipes[entry.getInt("doc")], entry.getString("name").ifBlank { null },
                    GifWorkspaceRoute.valueOf(entry.getString("route")),
                    identities[entry.getInt("owner")], entry.getString("selected").ifBlank { null })
            }
        }
        val capture = Capture(recipes[root.getInt("active")], GifWorkspaceSession(
            route = GifWorkspaceRoute.valueOf(root.getString("route")),
            photoTool = GifTool.valueOf(root.getString("tool")),
            photoIndex = if (hasPhotoCaptionView) root.get("photo") as Int else root.getInt("photo"),
            history = GifUndoStack(entries("undo"), entries("redo")), savedName = owner.project?.name,
            videoTab = VideoGifTab.valueOf(root.getString("tab")),
            videoSeek = if (hasVideoCaptionView) root.get("seek") as Int else root.getInt("seek"),
            videoPosition = if (hasVideoCaptionView) root.get("position") as Int else root.getInt("position"),
            videoCollapsed = root.getBoolean("collapsed"),
            identity = owner, identities = retained, photoChromeVisible = root.getBoolean("photoChrome"),
            videoChromeVisible = root.getBoolean("videoChrome"), photoToolsExpanded = root.getBoolean("photoExpanded"),
            offerExportRecoveryOnEntry = root.getBoolean("offerExport"), contentRevision = root.getLong("revision"),
            videoCaptionTick = captionTick.takeIf { hasVideoCaptionView },
            photoCaptionTick = captionTick.takeIf { hasPhotoCaptionView }
        ), root.getLong("revision"))
        validate(capture)
        val table = root.getJSONArray("sources")
        if (table.length() !in 1..MAX_SOURCES) return null
        val sources = buildMap {
            repeat(table.length()) {
                val row = table.getJSONObject(it)
                val key = SourceKey(row.getString("owner"), row.getString("uri"))
                if (put(key, Fingerprint(row.getLong("bytes"), row.getString("sha256"))) != null)
                    throw IOException("A GIF source was recorded twice.")
            }
        }
        val requirements = requirements(capture)
        if (sources != requirements) return null
        return Snapshot(Draft(capture, sources), null)
    }
}
