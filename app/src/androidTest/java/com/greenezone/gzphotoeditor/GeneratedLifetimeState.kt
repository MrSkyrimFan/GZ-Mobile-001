package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NativeManifestRef
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/** One new namespace for both compositions. No ProjectStore, journal or catalog recovery reads. */
internal class GeneratedLifetimeState(base: Context, private val preparedInput: () -> Uri) : ContextWrapper(base) {
    private val input: Uri get() = preparedInput()
    private val root = Files.createTempDirectory(base.cacheDir.toPath(), "generated-lifetime-").toFile()
    private val work = File(root, "files").also { check(it.mkdir()) }
    private val scratch = File(root, "cache").also { check(it.mkdir()) }
    private val scoped = mutableSetOf<String>()
    override fun getDataDir(): File = root // Includes the legacy project's raw shared_prefs migration path.
    override fun getFilesDir(): File = work
    override fun getCacheDir(): File = scratch

    @Synchronized
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        check('/' !in name && '\\' !in name)
        val key = root.name + "-" + name
        if (scoped.add(key)) check(noPrefs(key))
        return super.getSharedPreferences(key, mode)
    }

    private fun noPrefs(key: String): Boolean = listOf(".xml", ".xml.bak").all {
        absent(File(baseContext.dataDir, "shared_prefs/" + key + it))
    }

    private val native = NativeWorkFiles(this)
    private val journal = File(work, "pending-exports")
    private val index = File(work, "gz-photo-projects-v2/index.json")
    private val manifestByRevision = mutableMapOf<Int, String>()
    private val images = linkedMapOf<File, Pin>()
    private val directories = linkedMapOf<File, Node>()
    private val basic = EditDocument()
    private val exposed = EditDocument(grade = Grade(exposure = .5f))
    private val calibrated = exposed.copy(precisionLens = RegularLensEdits(calibrationProfile =
        RegularLensProfile("2d877dd0e553ed123e45a1cc88692e9b5196cfaaaadc7044e0f5f9d7d49d9f84",
            4752, 3168, 1600.0, 1600.0, 2352.0, 1584.0, .0025, 0.0, 0.0, 0.0, 0.0)))
    private val format = RegularPrecisionFormat.CANON_500D_CR2
    private val records = listOf(basic, exposed, calibrated).map {
        EditDocumentCodec.encodeBounded(it).toByteArray()
    }.associateBy { digest(it) }.also { check(it.size == 3) }
    private var producer = ""
    private var receiver = ""
    private var reopenedWork = ""
    private var named: NamedProjectRef? = null
    private var generation = ""
    private var revision = 0
    val title = "Generated lens"
    private data class Node(val device: Long, val inode: Long)
    private data class Pin(val node: Node, val length: Long, val hash: String)
    private fun digest(bytes: ByteArray) = NamedProjectIdentity.version(bytes)
    private fun absent(file: File) = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun uuid(id: String) = id.also { check(UUID.fromString(it).toString() == it) }

    private fun node(file: File, directory: Boolean): Node {
        val info = Os.lstat(file.path)
        if (directory) check(OsConstants.S_ISDIR(info.st_mode))
        else check(OsConstants.S_ISREG(info.st_mode) && info.st_nlink.toLong() == 1L)
        return Node(info.st_dev, info.st_ino)
    }

    private fun directory(dir: File) {
        if (dir != root) directory(requireNotNull(dir.parentFile))
        val now = node(dir, true)
        check(directories.getOrPut(dir) { now } == now)
    }

    init {
        directory(work)
        directory(scratch)
        check(children(root) == setOf(work, scratch))
        check(children(work).isEmpty() && children(scratch).isEmpty())
    }

    private fun children(dir: File): Set<File> = requireNotNull(dir.listFiles()).toSet()

    private fun read(file: File): ByteArray {
        directory(requireNotNull(file.parentFile))
        val before = node(file, false)
        val length = file.length()
        check(length in 1L..2_000_000L)
        return file.inputStream().use { stream ->
            val fd = Os.fstat(stream.fd)
            check(Node(fd.st_dev, fd.st_ino) == before && fd.st_size == length)
            val data = ByteArray(length.toInt())
            var at = 0
            while (at < data.size) {
                val count = stream.read(data, at, data.size - at)
                check(count > 0)
                at += count
            }
            check(stream.read() == -1 && node(file, false) == before && file.length() == length)
            data
        }
    }

    private fun pinned(file: File): ByteArray {
        val id = node(file, false)
        val data = read(file)
        val pin = Pin(id, data.size.toLong(), digest(data))
        check(node(file, false) == id && images.getOrPut(file) { pin } == pin)
        return data
    }

    private fun keys(json: JSONObject, vararg names: String) {
        check(json.keys().asSequence().toSet() == names.toSet())
    }

    private fun json(data: ByteArray): JSONObject = JSONObject(data.toString(Charsets.UTF_8)).also {
        check(it.toString().toByteArray().contentEquals(data))
    }

    // Pending publication protects a still-live predecessor. Never invoke a repairing API to settle it.
    private fun settling(file: File): Boolean =
        listOf(".new", ".bak", ".save-previous", ".save-pending", ".save-pending.bak",
            ".save-pending.new", ".save-previous.new", ".save-previous.bak").any { !absent(File(file.path + it)) }

    var status = "no catalog observation"
        private set

    fun ready(next: Int): Boolean {
        check(next == revision + 1)
        status = "catalog expected=$next not settled"
        if (settling(native.catalog) || absent(native.catalog)) return false
        val old = images[native.catalog]
        if (old != null && old.node == node(native.catalog, false)) return false
        val observed = json(read(native.catalog)).getInt("revision")
        status = "catalog expected=$next actual=$observed"
        check(observed == revision || observed == next) { status }
        return observed == next && !settling(native.catalog) && !settling(index)
    }

    private fun indexProof(): NamedProjectRef {
        val header = json(pinned(index))
        keys(header, "version", "rows")
        val rows = header.getJSONArray("rows")
        check(header.getInt("version") == 1 && rows.length() == 1)
        val row = rows.getJSONObject(0)
        keys(row, "name", "id", "generation", "version", "readable", "byteCount")
        check(row.getString("name") == title && row.get("readable") == true)
        val id = uuid(row.getString("id"))
        val gen = uuid(row.getString("generation"))
        if (generation.isEmpty()) generation = gen
        check(generation == gen && gen != id)
        val bytes = pinned(File(work, "gz-photo-projects-v2/records/$gen.raw"))
        val manifest = NativeManifestRef(manifestByRevision.getValue(5))
        check(bytes.contentEquals(NativeWorkCodec.namedBytes(manifest)))
        check(NativeWorkCodec.namedManifest(json(bytes)) == manifest)
        val sha = digest(bytes)
        check(row.getString("version") == sha && row.getLong("byteCount") == bytes.size.toLong())
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(title.toByteArray())
        check(pinned(File(work, "named-project-identities/photo/$key.id")).contentEquals(id.toByteArray()))
        check(pinned(File(work, "gz-photo-projects-v2/cutover")).contentEquals("gzphotoeditor.projects.v2\n".toByteArray()))
        return NamedProjectRef(ProjectKind.PHOTO, id, title, sha).also {
            if (named == null) named = it
            check(named == it)
        }
    }

    private fun checkActive(row: JSONObject, step: Int) {
        keys(row, "id", "revision", "mode", "manifest", "owners", "modes")
        val workId = uuid(row.getString("id"))
        val owners = row.getJSONArray("owners")
        val modes = row.getJSONArray("modes")
        check(owners.length() == 1 && modes.length() == 1 && modes.getString(0) == "REGULAR")
        val owner = uuid(owners.getString(0))
        check(row.getInt("revision") == step && row.getString("mode") == "REGULAR")
        if (step == 1 && producer.isEmpty()) producer = owner
        if (step == 8) {
            if (receiver.isEmpty()) { receiver = owner; reopenedWork = workId }
            check(owner == receiver && reopenedWork == workId && setOf(workId, producer, owner).size == 3)
        } else check(workId == producer && owner == producer)
        val sha = row.getString("manifest")
        check(NativeWorkFiles.validSha(sha) && manifestByRevision.getOrPut(step) { sha } == sha)
        val raw = pinned(native.manifest(sha))
        check(digest(raw) == sha)
        val body = json(raw)
        keys(body, "version", "id", "mode", "regular", "records", "derivatives")
        check(body.getInt("version") == 39 && body.getJSONArray("derivatives").length() == 0)
        val refs = body.getJSONArray("records")
        val expected = records.keys.take(minOf(step, 3))
        check(refs.length() == expected.size && List(refs.length()) { refs.getString(it) }.toSet() == expected.toSet())
        for (hash in expected) check(pinned(native.record(hash)).contentEquals(records.getValue(hash)))
        val undo = when (step) {
            1 -> emptyList()
            2, 4 -> listOf(basic)
            else -> listOf(basic, exposed)
        }
        val document = when (step) { 1 -> basic; 2, 4 -> exposed; else -> calibrated }
        val state = NativeRegularState(owner, producer, 0L, minOf(5, step).toLong(), input,
            document, basic, if (step >= 6) calibrated else basic, basic,
            EditHistory(undo, if (step == 4) listOf(calibrated) else emptyList()),
            if (step >= 6) requireNotNull(named) else null, GeneratedSensorStream.identity, format)
        // NativeWorkCodec.decode is a non-writing parser over the already pinned immutable records.
        check(NativeWorkCodec(native).decode(NativeManifestRef(sha)) ==
            NativeWorkState(workId, NativeWorkMode.REGULAR, state, null, null))
    }

    fun observe(step: Int) {
        check(step in 1..9 && (step == revision || step == revision + 1))
        check(!settling(native.catalog) && !settling(index))
        if (step != revision) images.remove(native.catalog)
        val catalog = json(pinned(native.catalog))
        check(catalog.getInt("version") == 1 && catalog.getInt("revision") == step)
        check(catalog.getJSONArray("retired").length() == 0 && catalog.getJSONArray("drafts").length() == 0)
        if (step >= 6) indexProof()
        if (step == 7 || step == 9) {
            keys(catalog, "version", "revision", "drafts", "retired")
        } else {
            keys(catalog, "version", "revision", "drafts", "retired", "active", "route")
            check(catalog.getString("route") == "REGULAR")
            checkActive(catalog.getJSONObject("active"), step)
        }
        check(manifestByRevision.values.toSet().size == manifestByRevision.size)
        verifyInventory()
        revision = step
    }

    private fun verifyInventory() {
        if (!absent(journal)) directory(journal)
        // NativeWorkStore.collect can inspect Pro names on its first recovery.
        val pro = File(work, "gz_pro_projects")
        if (!absent(pro)) directory(pro)
        val files = images.keys.toSet()
        val dirs = directories.keys.toSet()
        dirs.forEach { folder ->
            check(node(folder, true) == directories.getValue(folder))
            check(children(folder) == (files + dirs).filter { it.parentFile == folder }.toSet())
        }
        files.forEach { pinned(it) }
    }

    private var pending = ""
    fun checkRequest(phase: String, output: Uri? = null) {
        check(revision == 8)
        val file = File(journal, "PHOTO.json")
        val body = json(read(file))
        check(children(journal) == setOf(file) && body.getInt("version") == 1)
        val fields = listOf("version", "workspace", "phase", "filename", "id", "nativeOwnerId",
            "mime", "recipe", "restoreNativeDraft") + if (output == null) emptyList() else listOf("destination")
        keys(body, *fields.toTypedArray())
        check(body.getString("workspace") == "PHOTO" && body.getString("phase") == phase)
        val id = uuid(body.getString("id"))
        if (phase == "PICKING") {
            check(pending.isEmpty() && output == null)
            pending = id
        } else check(output != null && body.getString("destination") == output.toString())
        check(pending == id && body.getString("nativeOwnerId") == receiver && body.get("restoreNativeDraft") == true)
        check(body.getString("mime") == "image/png" && body.getString("filename") == "GZEditorPro_16bit.png")
        val expected = PhotoExportRequest(input, ExportSettings(format = ImageExportFormat.PNG,
            background = ExportBackground.TRANSPARENT), calibrated, GeneratedSensorStream.identity, format)
        check(body.getString("recipe") == expected.encode())
    }

    fun checkStage() {
        val stage = children(scratch).single()
        check(stage.name.startsWith("gz-image-") && stage.name.endsWith(".tmp"))
        node(stage, false)
        check(stage.length() > 0L)
    }

    fun delivered() {
        check(pending.isNotEmpty() && children(journal).isEmpty() && children(scratch).isEmpty())
        observe(8)
    }

    suspend fun drained() {
        check(NativeWorkStore(this).outstandingStageLeasesForTest() == 0)
    }

    // Only after both scoped compositions, callbacks and children are gone. Never enumerate for deletion.
    fun retire(active: () -> Unit) {
        active()
        check(revision == 9 && pending.isNotEmpty() && manifestByRevision.size == 7)
        observe(9)
        check(scoped.all(::noPrefs))
        val files = listOf(File(work, "gz-photo-projects-v2/cutover"), index,
            File(work, "gz-photo-projects-v2/records/$generation.raw"), File(work, "named-project-identities/photo/" +
                Base64.getUrlEncoder().withoutPadding().encodeToString(title.toByteArray()) + ".id"),
            native.catalog) + manifestByRevision.values.map(native::manifest) + records.keys.map(native::record)
        check(files.toSet() == images.keys && files.size == images.size)
        val folders = directories.keys.filter { it != root && it != scratch }.sortedByDescending { it.absolutePath.length }
        for (file in files) {
            active()
            verifyInventory()
            val pin = images.getValue(file)
            pinned(file)
            check(node(file, false) == pin.node)
            active()
            check(file.delete() && absent(file))
            images.remove(file)
        }
        for (dir in folders) {
            active()
            verifyInventory()
            check(children(dir).isEmpty() && node(dir, true) == directories.getValue(dir))
            active()
            check(dir.delete() && absent(dir))
            directories.remove(dir)
        }
        released()
        active()
    }

    fun released() {
        check(images.isEmpty() && directories.keys == setOf(root, scratch))
        check(node(root, true) == directories.getValue(root) && children(root) == setOf(scratch))
        check(node(scratch, true) == directories.getValue(scratch) && children(scratch).isEmpty())
        check(absent(work) && scoped.all(::noPrefs))
    }

    fun finish(active: () -> Unit) {
        released()
        active()
        check(scratch.delete() && absent(scratch))
        check(node(root, true) == directories.getValue(root) && children(root).isEmpty())
        active()
        check(root.delete() && absent(root))
        active()
    }
}
