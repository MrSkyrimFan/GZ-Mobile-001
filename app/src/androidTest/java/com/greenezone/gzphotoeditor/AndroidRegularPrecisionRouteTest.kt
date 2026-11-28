package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun precisionEntryExposureHistoryNamedReopenAndExportKeepTheExactSource() {
        WorkspaceFixture(target).use { fixture ->
            val original = sourcePng(16)
            val regularPng = sourcePng(8)
            val source = fixture.createMedia("source", original)
            val ordinary = fixture.createMedia("ordinary", regularPng)
            val destination = fixture.createMedia("output", SENTINEL)
            val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 1)
            val pickers = EditorPickers()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val isolatedContext = fixture.contextFor(activity)
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides isolatedContext,
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }

                openPhoto("Open 16-bit PNG…", pickers, source)
                waitText("Media opened")
                exposureValue("+0.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()

                compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
                exposureValue("+1.00")
                compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                exposureValue("+0.00")
                compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                exposureValue("+1.00")

                tap("Options")
                tap("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(fixture.storage, PROJECT))
                val manifest = requireNotNull(saved.content.linkedWork) {
                    "A native precision Save must carry its typed manifest."
                }
                assertEquals(source, saved.content.image)
                assertEquals(EXPOSURE, saved.content.document)
                val named = runBlocking {
                    when (val result = fixture.store.loadNamed(manifest, saved.project)) {
                        is NativeWorkResult.Ok -> result.value
                        is NativeWorkResult.Failed -> error("The precision project could not reopen: " + result.reason)
                    }
                }
                val namedRegular = requireNotNull(named.regular)
                assertEquals(identity, namedRegular.precision)
                assertEquals(saved.project, namedRegular.savedRef)
                assertEquals(EXPOSURE, namedRegular.clean)
                assertEquals(listOf(EditDocument()), namedRegular.history.undo)
                assertTrue(namedRegular.history.redo.isEmpty())
                val savedWorking = awaitRegular(fixture.store) {
                    it.savedRef == saved.project && it.clean == EXPOSURE
                }

                openPhoto("Open 16-bit PNG…", pickers, null)
                exposureValue("+1.00")
                openPhoto("Open 16-bit PNG…", pickers, ordinary)
                waitText("Only 16-bit RGB or RGBA PNG is supported.", substring = true)
                exposureValue("+1.00")
                val afterRejected = awaitRegular(fixture.store) { it.savedRef == saved.project }
                assertEquals(savedWorking, afterRejected)
                assertArrayEquals(original, fixture.read(source))

                // Leave the precision editor through the ordinary photo route, then reopen the named work.
                openPhoto("New Photo", pickers, ordinary)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty()
                }
                val ordinaryWork = awaitRegular(fixture.store) { it.uri == ordinary }
                assertNull(ordinaryWork.precision)
                assertEquals(EditDocument(), ordinaryWork.document)

                tap("Options")
                tap("Open project…")
                waitText(PROJECT)
                compose.onNodeWithText(PROJECT, substring = false).performScrollTo().performClick()
                tap("Open project")
                exposureValue("+1.00")
                compose.onNodeWithTag("photo-tools").assertDoesNotExist()
                val reopened = awaitRegular(fixture.store) {
                    it.savedRef == saved.project && it.precision == identity
                }
                assertNotEquals(savedWorking.ownerId, reopened.ownerId)
                assertNotEquals(ordinaryWork.ownerId, reopened.ownerId)
                assertEquals(source, reopened.uri)
                assertEquals(EXPOSURE, reopened.document)
                assertEquals(listOf(EditDocument()), reopened.history.undo)

                tap("Options")
                tap("Export image…")
                compose.waitUntil(15_000) { pickers.destinationReady }
                assertArrayEquals(SENTINEL, fixture.read(destination))
                compose.runOnIdle { pickers.deliverDestination(destination) }
                waitText("Saved 3 × 1 · 16-bit PNG", substring = true)
                assertPrecisionOutput(fixture.read(destination))
                assertNull(PendingExportJournal(fixture.storage.filesDir).read(ExportWorkspace.PHOTO))
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(regularPng, fixture.read(ordinary))
                compose.runOnIdle {
                    assertEquals(4, pickers.photoLaunches)
                    assertEquals(1, pickers.destinationLaunches)
                }
            }
        }
    }

    private fun openPhoto(command: String, pickers: EditorPickers, result: Uri?) {
        tap("Options")
        tap(command)
        compose.waitUntil(15_000) { pickers.photoReady }
        compose.runOnIdle { pickers.deliverPhoto(result) }
    }

    private fun exposureValue(value: String) {
        waitText(value)
        compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
            .assertIsDisplayed().assertIsEnabled()
    }

    private fun tap(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().performClick()
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitRegular(store: NativeWorkStore, predicate: (NativeRegularState) -> Boolean): NativeRegularState {
        var matched: NativeRegularState? = null
        compose.waitUntil(15_000) {
            val state = runBlocking {
                val catalog = when (val recovered = store.recover()) {
                    is NativeWorkResult.Ok -> recovered.value
                    is NativeWorkResult.Failed -> error("The isolated native catalog could not be read: " + recovered.reason)
                }
                val ref = catalog.active?.ref ?: return@runBlocking null
                when (val loaded = store.load(ref)) {
                    is NativeWorkResult.Ok -> loaded.value.state.regular
                    is NativeWorkResult.Failed -> {
                        check(loaded.reason == NativeWorkFailure.STALE)
                        null // The editor published a newer exact revision after reading the catalog.
                    }
                }
            }
            matched = state?.takeIf(predicate)
            matched != null
        }
        return requireNotNull(matched)
    }

    private class EditorPickers : ActivityResultRegistryOwner {
        @Volatile private var photoCode: Int? = null
        @Volatile private var destinationCode: Int? = null
        val photoReady: Boolean get() = photoCode != null
        val destinationReady: Boolean get() = destinationCode != null
        var photoLaunches = 0
            private set
        var destinationLaunches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        check(photoCode == null)
                        photoLaunches++
                        photoCode = requestCode
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                        assertEquals("image/png", intent.type)
                        assertEquals("GZEditorPro_16bit.png", intent.getStringExtra(Intent.EXTRA_TITLE))
                        check(destinationCode == null)
                        destinationLaunches++
                        destinationCode = requestCode
                    }
                    else -> error("Unexpected activity result contract: " + contract.javaClass.name)
                }
            }
        }

        fun deliverPhoto(uri: Uri?) {
            val code = requireNotNull(photoCode)
            photoCode = null
            val status = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            activityResultRegistry.dispatchResult(code, status, uri?.let { Intent().setData(it) })
        }

        fun deliverDestination(uri: Uri) {
            val code = requireNotNull(destinationCode)
            destinationCode = null
            activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private class WorkspaceFixture(private val target: Context) : Closeable {
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "r04-route-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val prefs = Collections.synchronizedSet(mutableSetOf<String>())
        private val resolver = target.contentResolver
        private val ownedMedia = mutableListOf<Uri>()
        val storage = contextFor(target)
        val store = NativeWorkStore(storage)

        fun contextFor(base: Context): Context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scoped = root.name + "-" + name
                prefs += scoped
                return super.getSharedPreferences(scoped, mode)
            }
        }

        fun createMedia(role: String, bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-r04-" + role + "-" + UUID.randomUUID() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            ownedMedia += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        override fun close() {
            ownedMedia.forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private fun sourcePng(depth: Int): ByteArray {
        val samples = intArrayOf(
            32_768, 0, 65_535, 0,
            32_769, 1, 2_047, 32_769,
            32_770, 2_048, 65_535, 65_535
        )
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(3)
            it.writeInt(1)
            it.write(byteArrayOf(depth.toByte(), 6, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(compressed)).use {
            it.writeByte(0)
            for (sample in samples) {
                if (depth == 16) it.writeShort(sample) else it.writeByte(sample ushr 8)
            }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use {
            it.write(SIGNATURE)
            chunk(it, "IHDR", header.toByteArray())
            chunk(it, "sRGB", byteArrayOf(2))
            chunk(it, "IDAT", compressed.toByteArray())
            chunk(it, "IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun chunk(writer: DataOutputStream, name: String, body: ByteArray) {
        val type = name.toByteArray(Charsets.US_ASCII)
        writer.writeInt(body.size)
        writer.write(type)
        writer.write(body)
        writer.writeInt(CRC32().apply { update(type); update(body) }.value.toInt())
    }

    private fun assertPrecisionOutput(bytes: ByteArray) {
        val compressed = ByteArrayOutputStream()
        val chunks = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { reader ->
            assertArrayEquals(SIGNATURE, ByteArray(8).also { reader.readFully(it) })
            while (true) {
                val size = reader.readInt()
                assertTrue(size in 0..1_024)
                val kind = ByteArray(4).also { reader.readFully(it) }
                val data = ByteArray(size).also { reader.readFully(it) }
                assertEquals(CRC32().apply { update(kind); update(data) }.value.toInt(), reader.readInt())
                val name = String(kind, Charsets.US_ASCII)
                chunks += name
                when (name) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(1, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 6, 0, 0, 0), ByteArray(5).also { b -> it.readFully(b) })
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(2), data)
                    "gAMA" -> DataInputStream(data.inputStream()).use { assertEquals(45_455, it.readInt()) }
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, reader.read())
                        break
                    }
                    else -> error("Unexpected chunk " + name)
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunks)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { pixels ->
            assertEquals(0, pixels.readUnsignedByte())
            val expected = intArrayOf(
                44_947, 0, 65_535, 0,
                44_948, 2, 3_893, 32_769,
                44_950, 3_894, 65_535, 65_535
            )
            assertArrayEquals(expected, IntArray(expected.size) { pixels.readUnsignedShort() })
            assertEquals(-1, pixels.read())
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val PROJECT = "Precision route fixture"
        val EXPOSURE = EditDocument(grade = Grade(exposure = 1f))
        val SENTINEL = byteArrayOf(11, 21, 31, 41)
        val SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    }
}
