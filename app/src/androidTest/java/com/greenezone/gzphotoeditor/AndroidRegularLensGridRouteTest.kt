package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkRef
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.NativeWorkSummary
import com.greenezone.gzphotoeditor.editor.OpenCvLensProfile
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularOptics
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularLensGridRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    private var deadline = 0L
    private var drainLimit = 0L
    @Volatile private var draining = false
    private val failure = AtomicReference<Throwable?>()
    private fun record(error: Throwable) {
        if (!failure.compareAndSet(null, error)) {
            val first = checkNotNull(failure.get())
            if (first !== error && first.suppressed.none { it === error }) first.addSuppressed(error)
        }
    }

    private fun attempt(action: () -> Unit) {
        try { action() } catch (error: Throwable) { record(error) }
    }

    private fun remaining(phase: String, cutoff: Long = deadline): Long {
        if (!draining) failure.get()?.let { throw it }
        return (cutoff - SystemClock.elapsedRealtime()).also { check(it > 0) { "Late at $phase" } }
    }

    private fun <T> bounded(phase: String, cutoff: Long = deadline, action: suspend () -> T): T {
        try {
            val result = runBlocking { withTimeout(remaining(phase, cutoff)) { action() } }
            remaining(phase, cutoff)
            return result
        } catch (timeout: TimeoutCancellationException) {
            timeout.addSuppressed(AssertionError("Suspended at $phase"))
            throw timeout
        }
    }

    private fun onMain(phase: String, action: () -> Unit) = bounded(phase, drainLimit) {
        withContext(AndroidUiDispatcher.Main) { action() }
    }

    private fun key(file: File, directory: Boolean): Pair<Long, Long> {
        check(file.canonicalFile == file)
        val stat = Os.lstat(file.path)
        if (directory) check(OsConstants.S_ISDIR(stat.st_mode))
        else check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L)
        return stat.st_dev to stat.st_ino
    }

    private fun <T> NativeWorkResult<T>.ok(): T = when (this) {
        is NativeWorkResult.Ok -> value
        is NativeWorkResult.Failed -> error("Grid fixture: $reason")
    }

    private data class Grid(val bytes: ByteArray, val model: RegularLensProfile)

    // Accept each exact file on its own lattice before challenging another one.
    private fun checked(json: String, expected: RegularLensProfile): Grid {
        val bytes = json.toByteArray(Charsets.UTF_8)
        check(NativeWorkFiles.digest(bytes) == expected.sha256)
        val actual = bytes.inputStream().use { OpenCvLensProfile.read(it, expected.width, expected.height) }
        check(actual == expected) { "Decoded calibration fields changed" }
        val lens = actual.calibration(actual.width, actual.height)
        check(lens.centerX == (expected.centerX + .5) / expected.width)
        check(lens.centerY == (expected.centerY + .5) / expected.height)
        return Grid(bytes, actual)
    }

    private fun reject(grid: Grid, width: Int, height: Int) {
        try {
            grid.bytes.inputStream().use { OpenCvLensProfile.read(it, width, height) }
            error("Wrong grid accepted for $width × $height")
        } catch (wrong: IllegalArgumentException) {
            if (wrong.message != "The calibration dimensions must match the original photo.") throw wrong
        }
    }

    // Frozen pixel-coordinate projections. The dyadic source planes, including XY on the
    // small grid, interpolate exactly before Float rounding. These are interior samples.
    private fun sample(grid: Grid, x: Int, y: Int, vararg expected: Double) {
        val model = grid.model
        val w = model.width
        val h = model.height
        val optics = RegularOptics(w, h, false, model.calibration(w, h)) { j, row ->
            for (i in 0 until w) {
                row[3 * i] = i / (if (w == 9) 8f else 8192f)
                row[3 * i + 1] = j / (if (w == 9) 8f else 8192f)
                row[3 * i + 2] = if (w == 9) i * j / 64f else (i + 2 * j) / 16384f
            }
        }
        val result = FloatArray(w * 3)
        optics.writeRow(y, result)
        check(expected.size == 3)
        for (c in 0..2) {
            val actual = result[3 * x + c]
            check(abs(actual - expected[c]) <= 1e-6) { "Row ($x,$y) c=$c expected=${expected[c]} actual=$actual" }
        }
    }

    private fun grids(): List<Grid> {
        fun large(width: Int, height: Int, hash: String) = checked("""
            {
              "image_width": $width,
              "image_height": $height,
              "fisheye_model": false,
              "camera_matrix": {
                "type_id": "opencv-matrix",
                "rows": 3,
                "cols": 3,
                "dt": "d",
                "data": [1752.0, 0.0, 1751.5, 0.0, 1168.0, 1167.5, 0.0, 0.0, 1.0]
              },
              "distortion_coefficients": {
                "type_id": "opencv-matrix",
                "rows": 5,
                "cols": 1,
                "dt": "d",
                "data": [0.05, 0.0, 0.0, 0.0, 0.0]
              }
            }
        """.trimIndent(), RegularLensProfile(hash, width, height, 1752.0, 1168.0, 1751.5, 1167.5,
            .05, 0.0, 0.0, 0.0, 0.0))
        val files = listOf(
            large(3504, 2336, "a45bd4e056d7e0fc9a4cea7c36f0ef218d0bfb5e1ef80c037a43e0d68151ff23"),
            large(3596, 2336, "bc8880de55b96e708133151ac93d8c8f8377bc8a83904d8762fc37e8402cd11a"),
            large(3504, 2360, "afa99ca4039a3f4739efc673166d575c94b7c5d39e7c073c94b4b441a43428a8"),
            large(3596, 2360, "dcf3839536352ff5ff185e916f008f46fa273212ffdfa7acbe9d2b62f1e0376d")
        )
        for (bad in files.drop(1)) {
            reject(bad, 3504, 2336)
            reject(files.first(), bad.model.width, bad.model.height)
        }
        val asymmetric = checked(
            """{"image_width":3504,"image_height":2336,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[4800,0,950,0,900,1850,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[0.0049320865306631155,-0.0007586674433459487,0.001162598006555639,0.0001119393350906612,0]}}""",
            RegularLensProfile("c8540c4ac4c304a6cbb8dc3d9a637fef90100c25274ec9de792c21fae1fdf148",
                3504, 2336, 4800.0, 900.0, 950.0, 1850.0, .0049320865306631155,
                -.0007586674433459487, .001162598006555639, .0001119393350906612, 0.0))
        sample(asymmetric, 2102, 770, .2571046206, .0937967397, .2223490500)

        fun small(width: Int, height: Int, hash: String, k: Double = -.0625) = checked(
            """{"image_width":$width,"image_height":$height,"camera_model":"pinhole","camera_matrix":{"type_id":"opencv-matrix","rows":3,"cols":3,"dt":"d","data":[8,0,3.5,0,6,2.5,0,0,1]},"distortion_coefficients":{"type_id":"opencv-matrix","rows":1,"cols":5,"dt":"d","data":[$k,0.015625,0.0078125,-0.00390625,-0.001953125]}}""",
            RegularLensProfile(hash, width, height, 8.0, 6.0, 3.5, 2.5, k,
                .015625, .0078125, -.00390625, -.001953125))
        val local = listOf(
            small(9, 7, "15aa401cb836e22172461876bb0775e7dc23ac0019025461aef77c8fe744fb37"),
            small(10, 7, "b07e5fe589ee6ecb73f2f0e64e8a2e244516c4101ff3543f6e6d22a4859c458b"),
            small(9, 8, "f9366179978c44f1021fbca1f07d18f3176beb9cf3dd1bb97b5594171e85e2a7"),
            small(10, 8, "fd6cdb561cb8dd7741e886b046935019dacbe9f5f0aed077715a9bdf7b5c5091"),
            small(9, 7, "38a364d7d9200fb1198e057993dc4f32cf108b1c811eb966770e2d035829652c", -.03125)
        )
        local.subList(1, 4).forEach { reject(it, 9, 7) }
        sample(local.first(), 7, 5, .8658154004, .6215968089, .5381880900)
        sample(local.last(), 7, 5, .8708058721, .6251614316, .5443942457)
        return local
    }

    private val handles = mutableListOf<java.io.FileDescriptor>()
    private inner class Pin(val file: File, val folder: Boolean) {
        val id = key(file, folder)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            .also { handles.add(it) }
        val bytes = if (folder) null else read(1)

        fun links(): Long {
            val info = Os.fstat(fd)
            check((info.st_dev to info.st_ino) == id)
            check(if (folder) OsConstants.S_ISDIR(info.st_mode) else OsConstants.S_ISREG(info.st_mode))
            return info.st_nlink.toLong()
        }

        private fun read(count: Long): ByteArray {
            check(links() == count)
            val size = Os.fstat(fd).st_size
            check(size in 1L..NativeWorkFiles.MAX_INDEX_BYTES)
            val data = ByteArray(size.toInt())
            var p = 0
            while (p < data.size) {
                val n = Os.pread(fd, data, p, data.size - p, p.toLong())
                check(n in 1..(data.size - p))
                p += n
            }
            check(links() == count && Os.fstat(fd).st_size == size)
            return data
        }

        fun verify(detached: Boolean = false) {
            if (!detached) check(key(file, folder) == id)
            if (folder) check(!detached && links() > 0L)
            else check(read(if (detached) 0 else 1).contentEquals(checkNotNull(bytes))) { "Pinned bytes changed" }
        }
    }

    // No sweep, no recovery reader before checking raw custody. Never retire on a
    // failed observation. A retained workspace may still depend on every input.
    private inner class Workspace(val target: Context) {
        private val cache = Pin(target.cacheDir.canonicalFile, true)
        private val storageBase = Pin(target.filesDir.canonicalFile, true)
        private val shared = File(storageBase.file, "regular-focus-v1")
        private val madeShared = shared.mkdir()
        private val base = Pin(shared, true)
        private val pins = linkedMapOf<File, Pin>()
        private var former: Pin? = null
        private val inputs = folder(Files.createTempDirectory(shared.toPath(), "grid-files-").toFile())
        private val root = folder(Files.createTempDirectory(cache.file.toPath(), "grid-editor-").toFile())
        private val files = File(root, "files")
        private val native = File(files, "native-work-v1")
        private val catalog = File(native, "catalog.json")
        private val manifests = File(native, "manifests")
        private val records = File(native, "records")
        private val recordHashes = linkedSetOf<String>()
        private val manifestFiles = mutableListOf<File>()
        private val originals = linkedMapOf<Uri, File>()
        private val fixture = RegularDngWorkspace(target, root)
        val storage = object : ContextWrapper(fixture.storage) {
            override fun getApplicationContext(): Context = this
            override fun getDataDir(): File = root
        }
        val store = NativeWorkStore(storage)

        init {
            check(storage.filesDir == folder(files))
            check(storage.cacheDir == folder(File(root, "cache")))
            check(storage.dataDir == root && storage.applicationContext === storage)
            verify()
            check(bounded("Cold empty grid store") { store.recover().ok() } == NativeWorkCatalog())
            folder(File(files, "gz_pro_projects"))
            verify()
        }

        private fun hold(path: File, directory: Boolean): Pin {
            val pin = pins.getOrPut(path) { Pin(path, directory) }
            check(pin.folder == directory)
            pin.verify()
            return pin
        }

        private fun folder(path: File) = path.also { hold(it, true) }

        fun verify() {
            cache.verify()
            storageBase.verify()
            base.verify()
            former?.verify(detached = true)
            val keys = mutableSetOf<Pair<Long, Long>>()
            for ((path, pin) in pins) {
                check(keys.add(pin.id))
                pin.verify()
                if (pin.folder) {
                    val found = checkNotNull(path.listFiles()).toSet()
                    val expected = pins.keys.filter { it.parentFile == path }.toSet()
                    check(found == expected) { "Grid inventory changed expected=${expected.size} actual=${found.size}" }
                }
            }
        }

        fun input(name: String, bytes: ByteArray): Uri {
            verify()
            val file = File(inputs, name)
            check(file.parentFile == inputs)
            Files.write(file.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            val pin = hold(file, false)
            check(bytes.contentEquals(pin.bytes))
            val authority = target.packageName + ".focusstack"
            val uri = FileProvider.getUriForFile(target, authority, file)
            check(uri.scheme == "content" && uri.authority == authority)
            check(uri.pathSegments == listOf("focus-stacks", inputs.name, name))
            check(uri !in originals && !NativeWorkFiles(target).ownsHdrSourceUri(uri))
            originals[uri] = file
            checkNotNull(target.contentResolver.openInputStream(uri)).use { stream ->
                val copy = ByteArray(bytes.size)
                java.io.DataInputStream(stream).readFully(copy)
                check(copy.contentEquals(bytes) && stream.read() == -1)
            }
            verify()
            return uri
        }

        fun preserveInputs() {
            // On failure the workspace may still be writing. Do not read or retire
            // the working catalog. Verify only the original independent input pins.
            storageBase.verify()
            base.verify()
            pins.getValue(inputs).verify()
            for (file in originals.values) attempt { pins.getValue(file).verify() }
            check(checkNotNull(inputs.listFiles()).toSet() == originals.values.toSet())
        }

        fun publishObserved(): Boolean {
            val links = pins.getValue(catalog).links()
            check(links == 1L || links == 0L) { "Catalog links=$links" }
            return links == 0L
        }

        private fun json(file: File, hash: String? = null): org.json.JSONObject {
            val raw = checkNotNull(hold(file, false).bytes)
            if (hash != null) check(NativeWorkFiles.digest(raw) == hash)
            return org.json.JSONObject(String(raw, Charsets.UTF_8))
        }

        fun accept(state: NativeWorkState, revision: Long, seedHash: String? = null) {
            remaining("Pin publication $revision")
            if (revision == 1L) {
                check(seedHash != null && manifestFiles.isEmpty())
                folder(native)
                folder(manifests)
                folder(records)
            } else {
                check(revision == 2L && manifestFiles.size == 1 && publishObserved())
                former = checkNotNull(pins.remove(catalog)).also { it.verify(detached = true) }
            }
            val body = json(catalog)
            check(body.getLong("revision") == revision)
            check(body.getJSONArray("drafts").length() == 0 && body.getJSONArray("retired").length() == 0)
            val active = body.getJSONObject("active")
            check(active.getJSONArray("owners").length() == 1 && active.getJSONArray("owners").getString(0) == state.id)
            check(active.getString("id") == state.id && active.getLong("revision") == revision)
            val hash = active.getString("manifest")
            check(NativeWorkFiles.validSha(hash) && (seedHash == null || seedHash == hash))
            val file = File(manifests, "$hash.json")
            check(file !in pins)
            val manifest = json(file, hash)
            manifestFiles += file
            check(manifest.getString("id") == state.id)
            val regular = manifest.getJSONObject("regular")
            val expected = checkNotNull(state.regular)
            check(regular.getString("owner") == expected.ownerId && regular.getString("source") == expected.sourceId)
            check(regular.getString("uri") == expected.uri.toString() && expected.uri in originals)
            check(regular.getLong("contentRevision") == expected.contentRevision && !regular.has("saved"))
            val source = regular.getJSONObject("precisionSource")
            val proof = checkNotNull(expected.precision)
            check(source.getString("sha256") == proof.sha256 && source.getLong("bytes") == proof.byteLength)
            check(source.getInt("width") == 9 && source.getInt("height") == 7 && !source.has("format"))
            val refs = manifest.getJSONArray("records")
            val current = regular.getJSONObject("document").getString("sha")
            val reset = regular.getJSONObject("reset").getString("sha")
            if (revision == 1L) check(recordHashes.add(reset))
            check(reset in recordHashes && recordHashes.add(current))
            check(recordHashes.size == revision.toInt() + 1 && refs.length() == recordHashes.size)
            check((0 until refs.length()).map { refs.getString(it) }.toSet() == recordHashes)
            for (sha in recordHashes) {
                check(NativeWorkFiles.validSha(sha))
                check(NativeWorkFiles.digest(checkNotNull(hold(File(records, "$sha.raw"), false).bytes)) == sha)
            }
            verify()
        }

        fun assertState(state: NativeWorkState, revision: Long, cutoff: Long = deadline) {
            remaining("Check catalog $revision", cutoff)
            verify()
            val ref = NativeWorkRef(state.id, revision)
            val mode = NativeWorkMode.REGULAR
            val expected = NativeWorkCatalog(revision, NativeWorkSummary(ref, mode, setOf(mode)), route = mode)
            bounded("Verify intact edit $revision", cutoff) {
                check(store.outstandingStageLeasesForTest() == 0)
                check(store.recover().ok() == expected) { "Catalog drift at $revision" }
                val loaded = store.load(ref).ok()
                check(loaded.ref == ref && loaded.state == state) { "Photo, owner or history changed at $revision" }
            }
            verify()
            remaining("Verified catalog $revision", cutoff)
        }

        fun release() {
            check(former != null) { "Missing predecessor catalog" }
            check(recordHashes.size == 3) { "Grid records expected=3 actual=${recordHashes.size}" }
            check(manifestFiles.size == 2) { "Grid manifests expected=2 actual=${manifestFiles.size}" }
            check(originals.size == 6) { "Grid inputs expected=6 actual=${originals.size}" }
            val order = listOf(catalog) + manifestFiles.asReversed() +
                recordHashes.map { File(records, "$it.raw") } +
                listOf(manifests, records, native, File(files, "gz_pro_projects"), files, storage.cacheDir, root) +
                originals.values.toList().asReversed() + inputs
            check(order.size == pins.size && order.toSet() == pins.keys)
            for ((index, path) in order.withIndex()) {
                failure.get()?.let { throw it }
                remaining("Retire grid member $index", drainLimit)
                verify()
                val pin = pins.getValue(path)
                if (pin.folder) check(checkNotNull(path.list()).isEmpty())
                pin.verify()
                failure.get()?.let { throw it }
                remaining("Delete grid member $index", drainLimit)
                Files.delete(path.toPath())
                check(Files.notExists(path.toPath(), LinkOption.NOFOLLOW_LINKS))
                if (!pin.folder) pin.verify(detached = true)
                check(pins.remove(path) === pin)
            }
            verify()
            if (madeShared) {
                check(checkNotNull(shared.list()).isEmpty())
                base.verify()
                failure.get()?.let { throw it }
                remaining("Delete shared grid directory", drainLimit)
                Files.delete(shared.toPath())
                check(Files.notExists(shared.toPath(), LinkOption.NOFOLLOW_LINKS))
            }
            remaining("Retired grid workspace", drainLimit)
        }
    }

    private class DockTarget(val row: SemanticsNode) {
        private val chain = generateSequence(row.parent) { it.parent }.toList()
        private val scroller = chain.single { SemanticsProperties.HorizontalScrollAxisRange in it.config }
        val root = checkNotNull(row.root)
        private val axis = scroller.config[SemanticsProperties.HorizontalScrollAxisRange]
        private val offset = axis.value()
        private val maximum = axis.maxValue()
        private val viewport = scroller.boundsInRoot
        private val origin = row.positionInRoot
        private val size = row.size
        private val clip = row.boundsInRoot
        private val right = origin.x + size.width
        private val bottom = origin.y + size.height

        init {
            check(chain.none { androidx.compose.ui.test.isDialog().matches(it) || androidx.compose.ui.test.isPopup().matches(it) })
            check(hasTestTag("regular-develop-tools").matches(scroller)) { "Wrong develop row" }
            for (node in listOf(row, scroller)) {
                check(node.root === root && node.layoutInfo.isAttached && node.layoutInfo.isPlaced) {
                    "Detached or replaced lens row"
                }
            }
            check(SemanticsProperties.Disabled !in row.config && row.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            check(!axis.reverseScrolling && maximum.isFinite() && offset in 0f..maximum) {
                "Lens row range offset=$offset max=$maximum"
            }
            check(size.width > 0 && size.height > 0 && size.width <= viewport.width &&
                origin.y >= viewport.top && bottom <= viewport.bottom) {
                "Lens target cannot fit origin=$origin size=$size viewport=$viewport"
            }
        }

        fun request(): Float {
            if (origin.x >= viewport.left && right <= viewport.right) return 0f
            val delta = (origin.x + size.width / 2f - viewport.center.x).roundToInt().toFloat()
                .coerceIn(-offset, maximum - offset)
            check(delta != 0f) { "Lens target clipped without range at $offset/$maximum" }
            return delta
        }

        suspend fun move(delta: Float) {
            val scroll = checkNotNull(scroller.config.getOrNull(SemanticsActions.ScrollByOffset))
            val used = scroll(Offset(delta, 0f))
            check(used.y == 0f && used.x * delta > 0f && abs(used.x - delta) <= .5f) {
                "Lens requested=$delta consumed=$used"
            }
        }

        fun verify(first: DockTarget, delta: Float, visible: Boolean) {
            check(root === first.root && scroller.id == first.scroller.id &&
                scroller.layoutInfo === first.scroller.layoutInfo && row.id == first.row.id &&
                row.layoutInfo === first.row.layoutInfo) { "Lens owner or target changed" }
            val travel = offset - first.offset
            val moved = first.origin.x - origin.x
            val progress = if (delta == 0f) travel == 0f else travel * delta > 0f && abs(travel - delta) <= .5f
            check(viewport == first.viewport && maximum == first.maximum && size == first.size &&
                origin.y == first.origin.y && progress && moved == travel) {
                "Lens requested=$delta travel=$travel moved=$moved origin=$origin viewport=$viewport"
            }
            if (visible) check(request() == 0f && clip.left == origin.x && clip.top == origin.y &&
                clip.right == right && clip.bottom == bottom) { "Lens clipped origin=$origin size=$size clip=$clip" }
        }
    }
    private fun misses(vararg errors: String?) = errors.filterNotNull().firstOrNull()
    private fun mismatch(label: String, expected: Any, actual: Any) =
        if (expected == actual) null else "$label expected=$expected actual=$actual"

    private inner class Host(private val work: Workspace) {
        private val storage = work.storage
        private val store = work.store
        private val restored = CopyOnWriteArrayList<String>()
        private val pickers = RegularDngPickers()
        @Volatile private var disposed = false
        private val parent = SupervisorJob()
        private val dispatcher = AndroidUiDispatcher.Main + parent + CoroutineExceptionHandler { _, e -> record(e) }
        private val engine = Recomposer(dispatcher)
        private lateinit var runner: Job
        private lateinit var view: ComposeView
        var drained = false
            private set

        fun mount(activity: ComponentActivity) {
            remaining("Install grid host")
            runner = CoroutineScope(dispatcher).launch(start = CoroutineStart.UNDISPATCHED) {
                engine.runRecomposeAndApplyChanges()
            }
            val scoped = object : ContextWrapper(activity) {
                override fun getApplicationContext(): Context = storage
                override fun getDataDir(): File = storage.dataDir
                override fun getFilesDir(): File = storage.filesDir
                override fun getCacheDir(): File = storage.cacheDir
                override fun getSharedPreferences(name: String, mode: Int) = storage.getSharedPreferences(name, mode)
            }
            view = ComposeView(activity)
            view.setParentCompositionContext(engine)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalContext provides scoped, LocalActivityResultRegistryOwner provides pickers) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true, onNativeRestoreStage = {
                            if (disposed) record(AssertionError("Restore callback after shutdown"))
                            restored.add(it)
                        })
                    }
                }
            }
        }

        private fun healthy(phase: String) {
            remaining(phase)
            val state = engine.currentState.value
            val reason = misses(mismatch("parent active", true, parent.isActive),
                mismatch("runner active", true, runner.isActive),
                if (state == Recomposer.State.Idle || state == Recomposer.State.PendingWork) null
                else "recomposer expected=Idle/PendingWork actual=$state")
            check(reason == null) { "$phase $reason" }
        }

        fun frames(phase: String, idle: Boolean = true, cutoff: Long = deadline) {
            var first: Long? = null
            var latest: Long? = null
            var duplicates = 0L
            var step = "entry"
            fun guard() {
                failure.get()?.let { throw it }
                remaining("$phase $step", cutoff)
            }
            try {
                guard()
                healthy(phase)
                step = "frame delivery"
                bounded("$phase frame delivery", cutoff) {
                    withContext(AndroidUiDispatcher.Main) {
                        Snapshot.sendApplyNotifications()
                        guard()
                        val start = withFrameNanos { it }
                        first = start
                        latest = start
                        while (true) {
                            guard()
                            val next = withFrameNanos { it }
                            latest = next
                            if (next == start) duplicates++
                            guard()
                            check(next >= start) { "Frame time regressed at $phase" }
                            if (next > start) break
                            // The same vsync can be delivered again. Relinquish the UI thread
                            // without replaying an action or starting a new timeout.
                            step = "duplicate pause"
                            kotlinx.coroutines.delay(minOf(16L, remaining("$phase duplicate pause", cutoff)))
                            step = "frame delivery"
                        }
                    }
                }
                if (idle) {
                    step = "private idle"
                    guard()
                    bounded("$phase private idle", cutoff) { engine.awaitIdle() }
                }
                step = "return"
                healthy(phase)
                guard()
            } catch (error: Throwable) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                val left = cutoff - SystemClock.elapsedRealtime()
                error.addSuppressed(AssertionError("$phase at $step firstNs=$first latestNs=$latest " +
                    "duplicates=$duplicates leftMs=$left"))
                throw error
            }
        }

        private fun await(phase: String, sample: () -> String?) {
            var first: String? = null
            var last = "no sample"
            var count = 0
            var step = "start"
            fun note() = AssertionError("$phase at $step samples=$count first=${first ?: "none"} last=$last")
            try {
                compose.waitUntil(remaining(phase)) {
                    step = "frames"
                    frames(phase, idle = false)
                    step = "sample"
                    val unmet = sample()
                    count++
                    first = first ?: unmet
                    last = unmet ?: "matched"
                    step = "return"
                    healthy(phase)
                    unmet == null
                }
                healthy(phase)
            } catch (timeout: ComposeTimeoutException) {
                timeout.addSuppressed(note())
                throw timeout
            } catch (error: Throwable) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                error.addSuppressed(note())
                throw error
            }
        }

        private fun layout(phase: String, cutoff: Long = deadline): String? = bounded(phase, cutoff) {
            withContext(AndroidUiDispatcher.Main) {
                val width = view.width
                val height = view.height
                misses(mismatch("attached", true, view.isAttachedToWindow),
                    mismatch("shown", true, view.isShown), mismatch("laid out", true, view.isLaidOut),
                    mismatch("composition", true, view.hasComposition),
                    if (width > 0) null else "width expected>0 actual=$width",
                    if (height > 0) null else "height expected>0 actual=$height")
            }
        }


        private val field = hasText("Lens calibration") and hasAnyAncestor(hasTestTag("regular-develop-tools"))
        private val choose = hasText("Open calibration…")
        private val active = hasTestTag("regular-lens-calibration-active") and hasText("Calibration active · 9 × 7")
        private val rejected = hasText("Could not open calibration. Use a supported pinhole OpenCV JSON calibration " +
            "for the developed 9 × 7 pixel grid.")
        private val apply = hasText("Apply calibration") and hasAnyAncestor(isDialog())
        private val title = hasText("Apply lens calibration?") and hasAnyAncestor(isDialog())

        private fun count(match: SemanticsMatcher) = compose.onAllNodes(match).fetchSemanticsNodes().size

        private fun quiet(pending: Boolean = false) {
            check(pickers.inputReady == pending && !pickers.bracketReady && !pickers.destinationReady &&
                !pickers.packageDestinationReady && !pickers.packageOriginalsReady)
            check(pickers.dngLaunches == 0 && pickers.tiffLaunches == 0 &&
                pickers.ordinaryLaunches == 0 && pickers.destinationLaunches == 0)
        }

        private fun panel(pending: Boolean, notice: Boolean, prior: Boolean = true) {
            quiet(pending)
            check(count(isDialog()) == 0 && count(hasText("Apply calibration")) == 0)
            check(count(hasText("Reading calibration…")) == 0)
            compose.onNode(active).assertIsDisplayed()
            if (!pending) {
                val vignette = compose.onNode(hasText("Use Vignette with calibration"))
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                val selected = vignette.config.getOrNull(SemanticsProperties.Selected)
                check((selected == true) == prior) { "Vignette state expected=$prior actual=$selected" }
            }
            compose.onNode(hasContentDescription("Undo")).assertIsEnabled()
            val open = compose.onNode(choose).assertIsDisplayed().fetchSemanticsNode()
            check((SemanticsProperties.Disabled in open.config) == pending)
            check(count(rejected) == if (notice) 1 else 0)
            if (notice) compose.onNode(rejected).assertIsDisplayed()
            check(count(active) == 1)
            healthy("Verified grid panel")
        }

        // A single, consumed horizontal reveal. Never scroll again to hide a stale target.
        private fun reveal(): SemanticsMatcher {
            val first = DockTarget(compose.onNode(field).fetchSemanticsNode())
            val delta = bounded("Reveal calibration") {
                withContext(AndroidUiDispatcher.Main) {
                    val row = first.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                        .single { field.matches(it) }
                    val target = DockTarget(row)
                    target.verify(first, 0f, false)
                    val distance = target.request()
                    if (distance != 0f) {
                        healthy("Scroll calibration")
                        target.move(distance)
                        healthy("Scrolled calibration")
                    }
                    distance
                }
            }
            frames("Revealed calibration")
            return SemanticsMatcher("Revealed calibration") { node ->
                if (!field.matches(node)) false else {
                    DockTarget(node).verify(first, delta, true)
                    true
                }
            }
        }

        private fun tap(label: String, match: SemanticsMatcher, modal: Boolean = false) {
            val node = compose.onNode(match).assertIsDisplayed().assertIsEnabled()
            val first = node.fetchSemanticsNode()
            val root = checkNotNull(first.root)
            val origin = first.positionInRoot
            val size = first.size
            val panel = if (modal) compose.onNode(isDialog()).fetchSemanticsNode() else null
            frames("Settle $label")
            check(layout("Layout before $label") == null)
            val live = SemanticsMatcher("Stable $label") { now ->
                if (!match.matches(now)) false else {
                    val clip = now.boundsInRoot
                    check(now.id == first.id && now.layoutInfo === first.layoutInfo &&
                        now.layoutInfo.isAttached && now.layoutInfo.isPlaced && now.root === root &&
                        now.positionInRoot == origin && now.size == size && size.width > 0 && size.height > 0 &&
                        clip.left == origin.x && clip.top == origin.y && clip.width == size.width.toFloat() &&
                        clip.height == size.height.toFloat()) { "$label moved, detached or clipped" }
                    check(SemanticsProperties.Disabled !in now.config &&
                        now.config.getOrNull(SemanticsActions.OnClick)?.action != null)
                    if (panel != null) {
                        val owner = generateSequence(now.parent) { it.parent }.single { isDialog().matches(it) }
                        check(owner.id == panel.id) { "Confirmation dialog replaced" }
                        check(owner.layoutInfo === panel.layoutInfo) { "Confirmation layout replaced" }
                        check(owner.root === root) { "Confirmation root changed" }
                    }
                    healthy("Located $label")
                    true
                }
            }
            quiet()
            check(count(isDialog()) == if (modal) 1 else 0)
            compose.onNode(live).assertIsDisplayed().assertIsEnabled().performTouchInput {
                healthy("Inject $label")
                click(center)
            }
            healthy("Injected $label")
            frames("Touched $label")
        }

        fun exercise(original: NativeWorkState, updated: NativeWorkState, files: List<Uri>) {
            await("Grid host") { layout("Grid layout") }
            val required = listOf("Store recovery started", "Store recovered", "Active record load started",
                "Active record loaded", "Photo preparation started", "Photo prepared", "Work installed", "Editor marked ready")
            fun milestones() = restored.toList().filter { it in required }
            await("Restore prior edit") {
                val seen = milestones()
                check(seen == required.take(seen.size)) { "Unexpected restore sequence" }
                mismatch("restored stages", required.size, seen.size)
            }
            frames("Verify prior edit")
            compose.onNode(hasText("+0.50")).assertIsDisplayed()
            work.assertState(original, 1L)
            tap("Lens calibration", reveal())
            compose.onNode(hasText("Pinhole OpenCV JSON must match the developed 9 × 7 pixel grid.")).assertIsDisplayed()
            panel(pending = false, notice = false)
            check(files.size == 4 && files.distinct().size == 4)
            for ((index, uri) in files.withIndex()) {
                val valid = index == files.lastIndex
                val visit = listOf("width", "height", "both", "replacement")[index]
                panel(pending = false, notice = index > 0)
                tap("Open $visit", choose)
                panel(pending = true, notice = false)
                work.assertState(original, 1L)
                bounded("Supply $visit") {
                    withContext(AndroidUiDispatcher.Main) {
                        healthy("Send $visit")
                        quiet(pending = true)
                        pickers.deliverInput(uri, RegularFixtureInput.LENS_CALIBRATION)
                        quiet()
                    }
                }
                await("Parse $visit") {
                    quiet()
                    val dialogs = count(isDialog())
                    val failures = count(rejected)
                    check(dialogs <= 1 && failures <= 1)
                    if (valid) {
                        check(failures == 0) { "Valid replacement rejected" }
                        mismatch("confirmation count", 1, dialogs)
                    } else {
                        check(dialogs == 0 && count(hasText("Apply calibration")) == 0) { "Accepted wrong $visit" }
                        mismatch("fresh $visit refusal", 1, failures)
                    }
                }
                frames("Settled $visit")
                work.assertState(original, 1L)
                if (!valid) {
                    panel(pending = false, notice = true)
                    continue
                }
                check(count(rejected) == 0 && count(isDialog()) == 1)
                compose.onNode(title).assertIsDisplayed()
                tap("Apply replacement", apply, modal = true)
                await("One replacement checkpoint") {
                    quiet()
                    check(count(rejected) == 0)
                    val published = work.publishObserved()
                    val stages = bounded("Read publication leases") { store.outstandingStageLeasesForTest() }
                    misses(mismatch("previous catalog detached", true, published),
                        mismatch("remaining stage leases", 0, stages), mismatch("remaining dialogs", 0, count(isDialog())))
                }
                work.accept(updated, 2L)
                frames("Settled replacement")
                panel(pending = false, notice = false, prior = false)
                work.assertState(updated, 2L)
            }
            check(milestones() == required)
            healthy("Finished four visits")
        }

        fun stop() {
            draining = true
            drainLimit = minOf(deadline + 30_000L, SystemClock.elapsedRealtime() + 30_000L)
            disposed = true
            if (::runner.isInitialized) attempt { check(runner.isActive) }
            if (::view.isInitialized) {
                attempt { onMain("Detach grid view") { (view.parent as? ViewGroup)?.removeView(view) } }
                attempt { onMain("Dispose grid composition") { view.disposeComposition() } }
            }
            attempt { engine.cancel() }
            attempt { parent.cancel() }
            attempt {
                bounded("Drain grid recomposer", drainLimit) { engine.join() }
                if (::runner.isInitialized) bounded("Join grid runner", drainLimit) { runner.join() }
                bounded("Drain grid children", drainLimit) { parent.join() }
                bounded("Retire grid leases", drainLimit) { check(store.outstandingStageLeasesForTest() == 0) }
                check(parent.isCompleted) { "Parent still active" }
                check(parent.children.none()) { "Reader or writer still active" }
                check(!::runner.isInitialized || runner.isCompleted) { "Runner still active" }
                check(engine.currentState.value == Recomposer.State.ShutDown)
                if (::view.isInitialized) onMain("Verify grid detachment") { check(!view.isAttachedToWindow && !view.hasComposition) }
                quiet()
                remaining("Confirm grid shutdown", drainLimit)
                drained = true
            }
        }
    }

    private fun seed(work: Workspace, state: NativeWorkState) {
        val store = work.store
        work.verify()
        val hash = bounded("Seed grid edit") {
            val prepared = store.prepare(state).ok()
            try {
                val initial = store.acknowledge(0L, prepared).ok()
                check(initial.revision == 1L)
                prepared.manifest.sha
            } catch (error: Throwable) {
                record(error)
                throw error
            } finally {
                try { withContext(NonCancellable) { store.release(prepared) } }
                catch (error: Throwable) { record(error) }
            }
        }
        work.accept(state, 1L, hash)
        work.assertState(state, 1L)
    }

    @Test fun calibrationGridRefusalsPreserveTheActiveEdit() {
        deadline = SystemClock.elapsedRealtime() + 90_000L
        drainLimit = deadline + 30_000L
        try {
            val local = grids()
            val png = ByteArrayOutputStream().apply {
                PrecisionPng16.writeLinearSrgb(9, 7, this) { y, row ->
                    for (x in 0 until 9) {
                        row[x * 3] = x / 8f
                        row[x * 3 + 1] = y / 8f
                        row[x * 3 + 2] = x * y / 64f
                    }
                }
            }.toByteArray()
            val identity = RegularPrecisionSource.Identity(NativeWorkFiles.digest(png), png.size.toLong(), 9, 7)
            check(png.inputStream().use { RegularPrecisionSource.open(it, identity).identity } == identity)
            val work = Workspace(InstrumentationRegistry.getInstrumentation().targetContext)
            val source = work.input("lattice.png", png)
            val files = local.mapIndexed { i, grid -> work.input("pinhole-$i.json", grid.bytes) }
            val id = UUID.randomUUID().toString()
            val blank = EditDocument()
            val lens = RegularLensEdits(edgeLight = .25f, calibrationProfile = local.first().model,
                useVignetteWithCalibration = true)
            val prior = blank.copy(grade = Grade(exposure = .5f), precisionLens = lens)
            val photo = NativeRegularState(id, id, 0L, 1L, source, prior, blank, blank, blank,
                EditHistory(undo = listOf(blank)), savedRef = null, precision = identity)
            val initial = NativeWorkState(id, NativeWorkMode.REGULAR, photo, pro = null, link = null)
            val applied = prior.copy(precisionLens = lens.copy(calibrationProfile = local.last().model,
                useVignetteWithCalibration = false))
            val expected = initial.copy(regular = photo.copy(contentRevision = 2L, document = applied,
                history = EditHistory(undo = listOf(blank, prior))))
            seed(work, initial)
            val host = Host(work)
            var stopped = false
            try {
                remaining("Launch grid host")
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    try {
                        scenario.onActivity { activity -> attempt { host.mount(activity) } }
                        remaining("Mounted grid host")
                        host.exercise(initial, expected, files.drop(1))
                    } catch (error: Throwable) {
                        record(error)
                    } finally {
                        stopped = true
                        host.stop()
                    }
                }
            } catch (error: Throwable) {
                record(error)
            } finally {
                if (!stopped) attempt { host.stop() }
            }
            if (failure.get() != null) {
                attempt { work.preserveInputs() }
                throw checkNotNull(failure.get())
            }
            check(host.drained)
            work.assertState(expected, 2L, drainLimit)
            work.release()
        } catch (error: Throwable) {
            record(error)
        } finally {
            for (fd in handles.asReversed()) attempt { Os.close(fd) }
            attempt { remaining("Closed grid handles", drainLimit) }
        }
        failure.get()?.let { throw it }
    }
}
