package com.greenezone.gzphotoeditor

import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NativeManifestRef
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single fresh, private Regular session, default viewport. Keep inside use {} across both
 * hosts. Call verify once per settled Step BEFORE any recovery reader. The caller owns
 * actual actions, input custody, lease checks, producer drain and blank receiver evidence.
 * This witness never opens the original, repairs storage, retires files or grants authority.
 */
internal class T1iLensStateWitness(
    private val filesDir: File,
    private val source: Uri,
    private val identity: RegularPrecisionSource.Identity,
    profile: RegularLensProfile,
    private val name: String
) : Closeable {
    enum class Step(val revision: Long, val content: Long) {
        B(1, 1), E(2, 2), C(3, 3), UNDO(4, 4), REDO(5, 5), SAVED(6, 5),
        CLOSED(7, 0), DRAINED(7, 0), BLANK(7, 0), REOPENED(8, 5)
    }

    data class Proof(
        val revision: Long, val active: NativeWorkState?, val manifest: NativeManifestRef?,
        val named: NamedProjectRef?, val generation: String?, val linked: NativeManifestRef?
    )

    private val format = RegularPrecisionFormat.CANON_500D_CR2
    private val b = EditDocument()
    private val e = b.copy(grade = Grade(exposure = .5f))
    private val c = e.copy(precisionLens = RegularLensEdits(calibrationProfile = profile))
    private val native = File(filesDir, "native-work-v1")
    private val catalog = File(native, "catalog.json")
    private val projects = File(filesDir, "gz-photo-projects-v2")
    private val identities = File(filesDir, "named-project-identities")
    private val kept = linkedMapOf<File, ByteArray>()
    private val handles = mutableListOf<FileDescriptor>()
    private val pins = mutableMapOf<File, FileDescriptor>()
    private var next = 0
    private var halted = false
    private var previousCatalog: ByteArray? = null
    private var cutoff = 0L
    private var limit: Long? = null
    private var prior: Proof? = null
    private lateinit var original: String

    init {
        require(source.scheme == "content" && !source.authority.isNullOrBlank())
        require(identity.matchesFormat(format) && identity.assignedSourceProfile == null)
        require(profile.width == identity.width && profile.height == identity.height)
        require(name.isNotBlank() && name.length <= 28 && name.trim().replace(Regex("\\s+"), " ") == name)
    }

    private fun guard() {
        check(!Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < cutoff) {
            "T1i raw observation expired or interrupted at step $next"
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun uuid(raw: String): String {
        check(raw.length == 36 && UUID.fromString(raw).toString() == raw)
        return raw
    }

    private fun pin(path: File, directory: Boolean): FileDescriptor {
        guard()
        check(path.canonicalFile == path)
        val fd = pins.getOrPut(path) {
            Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
                .also { handles.add(it) }
        }
        val stat = Os.fstat(fd)
        val live = Os.lstat(path.path)
        check(stat.st_dev == live.st_dev && stat.st_ino == live.st_ino) { "T1i entry replaced" }
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
        return fd
    }

    private fun read(path: File): ByteArray {
        val fd = pin(path, false)
        val bytes = payload(fd)
        pin(path, false)
        return bytes
    }

    private fun payload(fd: FileDescriptor): ByteArray {
        val size = Os.fstat(fd).st_size
        check(size in 1L..262_144L)
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            guard()
            val count = Os.pread(fd, bytes, offset, bytes.size - offset, offset.toLong())
            check(count in 1..(bytes.size - offset))
            offset += count
        }
        check(Os.fstat(fd).st_size == size)
        guard()
        return bytes
    }

    private fun directory(path: File, expected: Set<String>) {
        pin(path, true)
        val missing = expected.toMutableSet()
        Files.newDirectoryStream(path.toPath()).use { stream ->
            for (entry in stream) {
                guard()
                check(missing.remove(entry.fileName.toString())) { "Unexpected or pending T1i entry" }
            }
        }
        check(missing.isEmpty()) { "Missing T1i entries: ${missing.size}" }
        pin(path, true)
    }

    private fun absent(path: File) = Files.notExists(path.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun expect(path: File, bytes: ByteArray) {
        val previous = kept.getOrPut(path) { bytes }
        check(previous.contentEquals(bytes) && read(path).contentEquals(previous)) { "T1i immutable bytes differ" }
    }

    private fun named(link: NativeManifestRef): Pair<NamedProjectRef, String> {
        val ids = File(identities, "photo")
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())
        directory(identities, setOf("photo"))
        directory(ids, setOf("$key.id"))
        val idFile = File(ids, "$key.id")
        val id = uuid(String(read(idFile), Charsets.US_ASCII))
        expect(idFile, id.toByteArray())
        directory(projects, setOf("index.json", "records", "cutover"))
        expect(File(projects, "cutover"), "gzphotoeditor.projects.v2\n".toByteArray())
        val index = File(projects, "index.json")
        val generation = uuid(JSONObject(String(read(index), Charsets.UTF_8))
            .getJSONArray("rows").getJSONObject(0).getString("generation"))
        check(generation != id && id != original && generation != original)
        val records = File(projects, "records")
        directory(records, setOf("$generation.raw"))
        val bytes = """{"gzNativeWork":1,"manifest":"${link.sha}"}""".toByteArray()
        val ref = NamedProjectRef(ProjectKind.PHOTO, id, name, digest(bytes))
        expect(File(records, "$generation.raw"), bytes)
        val row = JSONObject().put("id", id).put("name", name).put("version", ref.version)
            .put("byteCount", bytes.size).put("readable", true).put("generation", generation)
        expect(index, JSONObject().put("version", 1).put("rows", JSONArray().put(row)).toString().toByteArray())
        return ref to generation
    }

    private fun state(step: Step, active: JSONObject, project: NamedProjectRef?): NativeWorkState {
        val work = uuid(active.getString("id"))
        val owner = uuid(active.getJSONArray("owners").getString(0))
        if (step == Step.B) original = owner
        if (step == Step.REOPENED) {
            val priorIds = setOf(original, checkNotNull(project).id, checkNotNull(prior?.generation))
            check(work != owner && work !in priorIds && owner !in priorIds) { "T1i stale named owner" }
        } else check(work == original && owner == original)
        val (doc, history) = when (step) {
            Step.B -> b to EditHistory()
            Step.E -> e to EditHistory(undo = listOf(b))
            Step.UNDO -> e to EditHistory(undo = listOf(b), redo = listOf(c))
            Step.C, Step.REDO, Step.SAVED, Step.REOPENED -> c to EditHistory(undo = listOf(b, e))
            else -> error("Expected empty T1i catalog")
        }
        val photo = NativeRegularState(owner, original, 0L, step.content, source, doc, b,
            if (project == null) b else c, b, history, project, identity, format)
        return NativeWorkState(work, NativeWorkMode.REGULAR, photo, pro = null, link = null)
    }

    // Rebuild the exact v39 producer bytes from the expected edit sequence. Comparing
    // complete bytes also rejects duplicate fields, coercions and undeclared links.
    private fun manifest(state: NativeWorkState): NativeManifestRef {
        val photo = checkNotNull(state.regular)
        val hashes = linkedSetOf<String>()
        fun ref(doc: EditDocument): JSONObject {
            val wire = EditDocumentCodec.encodeBounded(doc)
            check(EditDocumentCodec.decode(wire) == doc)
            val raw = wire.toByteArray()
            val sha = digest(raw)
            if (hashes.add(sha)) expect(File(native, "records/$sha.raw"), raw)
            return JSONObject().put("sha", sha).put("bytes", raw.size)
        }
        val body = JSONObject().put("owner", photo.ownerId).put("source", original)
            .put("sourceRevision", 0L).put("contentRevision", photo.contentRevision)
            .put("uri", source.toString()).put("document", ref(photo.document)).put("entry", ref(b))
            .put("clean", ref(photo.clean)).put("reset", ref(b))
            .put("history", JSONObject().put("undo", JSONArray(photo.history.undo.map(::ref)))
                .put("redo", JSONArray(photo.history.redo.map(::ref))))
        photo.savedRef?.let { saved ->
            body.put("saved", JSONObject().put("id", saved.id).put("name", name).put("version", saved.version))
        }
        body.put("precisionSource", JSONObject().put("sha256", identity.sha256).put("bytes", identity.byteLength)
            .put("width", identity.width).put("height", identity.height).put("format", format.name))
        val raw = JSONObject().put("version", 39).put("id", state.id).put("mode", "REGULAR")
            .put("regular", body).put("records", JSONArray(hashes.toList())).put("derivatives", JSONArray())
            .toString().toByteArray()
        val hash = digest(raw)
        expect(File(native, "manifests/$hash.json"), raw)
        return NativeManifestRef(hash)
    }

    private fun roots(saved: Boolean) {
        pin(filesDir, true)
        directory(native, setOf("catalog.json", "manifests", "records"))
        pin(File(native, "manifests"), true)
        pin(File(native, "records"), true)
        val pending = File(filesDir, "pending-exports")
        if (!absent(pending)) directory(pending, emptySet())
        if (!saved) {
            check(absent(identities)) { "Unexpected T1i project identity before Save" }
            if (!absent(projects)) {
                // A clean, already migrated empty store is legal before the first Save.
                val records = File(projects, "records")
                pin(projects, true)
                val present = !absent(records)
                val members = if (present) setOf("index.json", "cutover", "records") else setOf("index.json", "cutover")
                directory(projects, members)
                if (present) directory(records, emptySet())
                expect(File(projects, "cutover"), "gzphotoeditor.projects.v2\n".toByteArray())
                val path = File(projects, "index.json")
                check(read(path).contentEquals("""{"version":1,"rows":[]}""".toByteArray()))
            }
        }
    }

    private fun start(step: Step, cutoffMs: Long) {
        check(!halted && next == step.ordinal) { "T1i expected step $next, got $step" }
        cutoff = minOf(limit ?: cutoffMs, cutoffMs)
        limit = cutoff
        guard()
    }

    // Readiness only. Wait on the prior descriptor, never a store open or a guessed delay.
    // Call only after the action. A pass still requires verify() at the same cutoff.
    fun waiting(step: Step, cutoffMs: Long): String? {
        start(step, cutoffMs)
        pin(filesDir, true)
        val old = pins[catalog]
        val pending = when {
            step.revision == prior?.revision -> null
            old != null && Os.fstat(old).st_nlink.toLong() == 1L -> "catalog expected=replaced actual=previous"
            absent(native) -> "native root expected=present actual=absent"
            else -> {
                pin(native, true)
                listOf("", ".bak", ".new", ".save-pending", ".save-pending.bak", ".save-pending.new",
                    ".save-previous", ".save-previous.bak", ".save-previous.new").firstOrNull { suffix ->
                    absent(File(catalog.path + suffix)) == suffix.isEmpty()
                }?.let { if (it.isEmpty()) "catalog expected=present actual=absent"
                    else "catalog$it expected=absent actual=present" }
            }
        }
        guard()
        return pending
    }

    private fun snapshot(step: Step, previous: Proof?): Proof {
        val saved = step >= Step.SAVED
        roots(saved)
        val link = if (step == Step.SAVED) checkNotNull(previous?.manifest) else previous?.linked
        val target = link?.let { named(it) }
        check((target != null) == saved)
        if (previous?.named != null) {
            check(target?.first == previous.named && target?.second == previous.generation) { "Stale T1i generation" }
        }
        val bytes = read(catalog)
        val expected = JSONObject().put("version", 1).put("revision", step.revision)
            .put("drafts", JSONArray()).put("retired", JSONArray())
        val current = if (step.content == 0L) null else
            state(step, JSONObject(String(bytes, Charsets.UTF_8)).getJSONObject("active"), target?.first)
        val active = current?.let {
            val ref = manifest(it)
            check(ref != link) { "Save acknowledgment reused the pre-ack manifest" }
            val owner = checkNotNull(it.regular).ownerId
            val row = JSONObject().put("id", it.id).put("revision", step.revision).put("mode", "REGULAR")
                .put("manifest", ref.sha).put("owners", JSONArray().put(owner)).put("modes", JSONArray().put("REGULAR"))
            expected.put("active", row).put("route", "REGULAR")
            ref
        }
        check(bytes.contentEquals(expected.toString().toByteArray())) { "T1i catalog mismatch at $step" }
        for (folder in listOf(File(native, "manifests"), File(native, "records"))) {
            directory(folder, kept.keys.filter { it.parentFile == folder }.map { it.name }.toSet())
        }
        for ((path, retained) in kept) {
            check(read(path).contentEquals(retained)) { "T1i retained bytes changed at $step" }
        }
        if (link != null) check(named(link) == target)
        roots(saved)
        check(bytes.contentEquals(read(catalog))) { "T1i catalog changed during $step" }
        previousCatalog = bytes
        return Proof(step.revision, current, active, target?.first, target?.second, link)
    }

    // The closed catalog must survive the entire drain and the new blank composition.
    // A failed or late observation cannot be retried on the same witness.
    fun verify(step: Step, cutoffMs: Long): Proof {
        start(step, cutoffMs)
        val previous = prior
        halted = true
        if (previous != null && step.revision != previous.revision) {
            val old = checkNotNull(pins.remove(catalog))
            check(Os.fstat(old).st_nlink.toLong() == 0L) { "T1i catalog not replaced" }
            check(payload(old).contentEquals(checkNotNull(previousCatalog))) { "T1i former catalog mutated" }
            if (step == Step.SAVED) pins.remove(File(projects, "index.json"))?.let {
                check(Os.fstat(it).st_nlink.toLong() == 0L) { "Empty project index not replaced" }
            }
        }
        val verified = snapshot(step, previous)
        if (previous?.revision == step.revision) check(verified == previous)
        guard()
        prior = verified
        next = step.ordinal + 1
        limit = null
        halted = false
        return verified
    }

    override fun close() {
        halted = true
        var failure: Throwable? = null
        for (fd in handles.asReversed()) try {
            Os.close(fd)
        } catch (error: Throwable) {
            val first = failure
            if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
        }
        handles.clear()
        failure?.let { throw it }
    }
}
