package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLinkedProjectTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val size = ProPixelSize(64, 64)

    private class Work(
        val context: Context, val name: String, current: ProDocument, reset: ProDocument
    ) {
        val document = mutableStateOf(current)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = current,
            resetDocument = reset, selectedLayer = 1))
        val generation = mutableIntStateOf(0)
        val mounted = mutableStateOf(true)
        var archive: Uri? = null
        var photo: Uri? = null
        var target: Uri? = null
        var archivePicks = 0
        var sourcePicks = 0
    }

    @Test fun actualLinkedFileReportsUnresolvedSourcesAndNamedRelinkPreservesOwnedNativeEdits() {
        val app = rule.activity
        val folder = Files.createTempDirectory(app.cacheDir.toPath(), "pro-linked-project-route").toFile()
        val environment = object : ContextWrapper(app) {
            override fun getFilesDir() = File(folder, "files").apply { mkdirs() }
            override fun getCacheDir() = File(folder, "cache").apply { mkdirs() }
        }
        val nativeName = "Link test " + System.nanoTime().toString().takeLast(10)
        val owned = mutableListOf<Uri>()
        var active: Work? = null
        val permissionsBefore = storedReadPermissions()
        try {
            val red = png(Color.RED)
            val blue = png(Color.BLUE)
            val wrong = png(Color.GREEN)
            val first = media(owned, "first.png", "image/png", red)
            val reserve = media(owned, "reserve.png", "image/png", blue)
            val moved = media(owned, "moved.png", "image/png", red)
            val again = media(owned, "again.png", "image/png", red)
            val retainedBlue = media(owned, "reset-copy.png", "image/png", blue)
            val incorrect = media(owned, "different.png", "image/png", wrong)
            val linkedFile = media(owned, "portable.gzprolink", "application/octet-stream", byteArrayOf())
            val decodedPng = media(owned, "actual.png", "image/png", byteArrayOf(11, 13))
            val proof = source(red)
            val lower = image(first, id(1), "Bottom original")
            val upperSource = image(first, id(2), "Masked original")
            val upper = upperSource.copy(
                paintedMask = ProPaintedMask(id(10), id(2), requireNotNull(upperSource.nativePlacementId), proof,
                    ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .14f, 0)))),
                effectStack = ProEffectStack(requireNotNull(upperSource.effectOwner()),
                    listOf(ProEffectInstance(id(11), ProPixelEffect.INVERT)))
            )
            val group = ProLayerNode.Group(id(9), "Editable links",
                listOf(ProLayerNode.Layer(id(1)), ProLayerNode.Layer(id(2))))
            val current = ProDocument(listOf(lower, upper), background = ProBackground.TRANSPARENT, canvasSize = size,
                layerTree = ProLayerTree(listOf(group)))
            val sourceReset = image(reserve, id(3), "Reset blue")
            val reset = ProDocument(listOf(image(first, id(4), "Reset red"), sourceReset),
                background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(environment, nativeName, current, reset)
            active = work
            work.target = linkedFile
            mount(work)

            option("Export linked Pro file…")
            waitText("Export linked Pro project")
            touch("Choose destination…")
            waitText("Linked Pro project file exported.", substring = true)
            assertEquals(current, rule.runOnIdle { work.document.value })
            val archive = bytes(linkedFile)
            verifyRecipeOnly(archive)
            val decodedPlan = LinkedProProjectFile.read(environment, archive.inputStream()) {}
            assertEquals(2, decodedPlan.slots.size)
            val redIndex = decodedPlan.slots.indexOfFirst { it.source == proof } + 1
            val blueIndex = decodedPlan.slots.indexOfFirst { it.source == source(blue) } + 1
            assertTrue(redIndex in 1..2 && blueIndex in 1..2 && redIndex != blueIndex)
            assertEquals(listOf("Bottom original", "Masked original"),
                decodedPlan.slots[redIndex - 1].currentNames)
            assertEquals(listOf("Reset red"), decodedPlan.slots[redIndex - 1].resetNames)
            assertArrayEquals(red, bytes(first))
            assertArrayEquals(blue, bytes(reserve))
            val corrupted = media(owned, "corrupt.gzprolink", "application/octet-stream", archive + byteArrayOf(33))
            val dirty = current.copy(layers = current.layers.mapIndexed { i, layer ->
                if (i == 0) layer.copy(x = .375f) else layer
            })
            rule.runOnIdle {
                work.document.value = dirty
                work.session.value = ProWorkspaceSession(documentEstablished = true, entryDocument = current,
                    selectedLayer = 1, resetDocument = reset)
                work.generation.intValue++
                work.archive = corrupted
            }

            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Current work kept.", substring = true)
            rule.runOnIdle {
                assertEquals(dirty, work.document.value)
                assertEquals(reset, work.session.value.resetDocument)
                assertTrue(work.session.value.history.undo.isEmpty())
                work.archive = linkedFile
            }
            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Relink original photos")
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, redIndex, null)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, redIndex, incorrect)
            waitText("This file differs from the recorded original.", substring = true)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            touch("Cancel")
            waitText("Linked originals canceled.", substring = true)
            assertEquals(dirty, rule.runOnIdle { work.document.value })
            assertEquals(permissionsBefore, storedReadPermissions())

            option("Open linked Pro file…")
            waitText("Unsaved Pro changes")
            touch("Discard")
            waitText("Relink original photos")
            choose(work, redIndex, moved)
            waitText("Change original $redIndex…")
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, blueIndex, retainedBlue)
            waitText("Change original $blueIndex…")
            press("pro-link-confirm", scroll = false)
            waitText("Linked Pro project opened.")
            val expected = current.copy(layers = current.layers.map {
                it.copy(uri = moved.toString(), originalIdentity = proof)
            })
            val expectedReset = reset.copy(layers = listOf(
                reset.layers.first().copy(uri = moved.toString(), originalIdentity = proof),
                sourceReset.copy(uri = retainedBlue.toString(), originalIdentity = source(blue))
            ))
            rule.runOnIdle {
                assertEquals(expected, work.document.value)
                assertEquals(expectedReset, work.session.value.resetDocument)
                assertEquals(1, work.session.value.selectedLayer)
                assertEquals(current, work.session.value.history.undo.single().document)
            }
            verifyNativeWire(current, expected, expectedReset)
            for (uri in listOf(first, reserve)) {
                assertEquals(1, resolver.delete(uri, null, null))
                owned.remove(uri)
            }
            saveName(work, nativeName)
            val saved = requireNotNull(ProStore.loadNamed(environment, nativeName))
            val beforePixels = export(work, decodedPng)
            assertKnown(beforePixels)

            requireNotNull(resolver.openOutputStream(moved, "wt")).use { it.write(wrong) }
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            touch(nativeName, scroll = true)
            rule.waitUntil(20_000) {
                work.document.value == expected && work.session.value.saveTarget.savedRef == saved.project
            }
            waitText("This linked original changed. Relink the matching photo in Layers.")
            rule.openProTool("Layers")
            touch("Relink original…", scroll = true)
            waitText("Relink original photo")
            choose(work, 1, moved)
            waitText("This file differs from the recorded original.", substring = true)
            rule.onNodeWithTag("pro-link-confirm").assertIsNotEnabled()
            choose(work, 1, again)
            waitText("Change original 1…")
            press("pro-link-confirm", scroll = false)
            waitText("Original relinked. Layer edits preserved.")
            val after = expected.copy(layers = expected.layers.map { it.copy(uri = again.toString()) })
            val afterReset = expectedReset.copy(layers = listOf(
                expectedReset.layers.first().copy(uri = again.toString()), expectedReset.layers.last()
            ))
            rule.runOnIdle {
                assertEquals(after, work.document.value)
                assertEquals(afterReset, work.session.value.resetDocument)
                assertEquals(saved.project, work.session.value.saveTarget.savedRef)
                assertEquals(expected, work.session.value.history.undo.last().document)
            }
            assertArrayEquals(beforePixels, export(work, decodedPng))
            option("Save project")
            waitText("Editable Pro project saved")
            val continued = requireNotNull(ProStore.loadNamed(environment, nativeName))
            assertEquals(after, continued.content.document)
            assertEquals(afterReset, continued.content.resetDocument)
            rule.runOnIdle {
                assertEquals(3, work.archivePicks)
                assertEquals(6, work.sourcePicks)
            }
            assertEquals(permissionsBefore, storedReadPermissions())
            assertArrayEquals(red, bytes(again))
            assertArrayEquals(wrong, bytes(moved))
            assertArrayEquals(blue, bytes(retainedBlue))
            assertArrayEquals(archive, bytes(linkedFile))
        } finally {
            active?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(environment, nativeName)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test fun linkRecipeRejectsMalformedDataWithoutPublishingPartialBindings() {
        val document = ProDocument(background = ProBackground.TRANSPARENT, canvasSize = size)
        val raw = ByteArrayOutputStream().also {
            LinkedProProjectFile.write(rule.activity, ProStore.SavedProject(document, document), null, it) {}
        }.toByteArray()
        verifyRecipeOnly(raw)
        val opened = LinkedProProjectFile.read(rule.activity, raw.inputStream()) {}
        assertTrue(opened.slots.isEmpty())
        opened.resolve(rule.activity, emptyMap()) {}.use { linked ->
            assertEquals(document, linked.project.document)
        }
        val changed = raw.copyOf().apply {
            this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
        }
        for (invalid in listOf(raw.copyOf(raw.size - 2), changed, raw + byteArrayOf(1))) {
            assertThrows(java.io.IOException::class.java) {
                LinkedProProjectFile.read(rule.activity, invalid.inputStream()) {}
            }
        }
    }

    private fun verifyNativeWire(old: ProDocument, current: ProDocument, reset: ProDocument) {
        val oldWire = ProStore.encode(old)
        assertEquals(oldWire, ProStore.encode(requireNotNull(ProStore.decode(oldWire))))
        assertEquals(15, JSONObject(oldWire).getInt("version"))
        val newWire = ProStore.encode(current)
        val json = JSONObject(newWire)
        assertEquals(49, json.getInt("version"))
        val reopened = requireNotNull(ProStore.decode(newWire))
        assertEquals(current, reopened)
        assertEquals(newWire, ProStore.encode(reopened))
        val retired = requireNotNull(ProStore.decodeProject(
            ProStore.encodeProject(old, reset).toString(Charsets.UTF_8)
        ))
        assertEquals(reset, retired.resetDocument)
        assertNull(ProStore.decode(JSONObject(newWire).put("version", 48).toString()))
        assertNull(ProStore.decode(JSONObject(oldWire).put("version", 49).toString()))
        val malformed = JSONObject(newWire)
        malformed.getJSONArray("layers").getJSONObject(0).getJSONObject("originalIdentity").put("width", 64.3)
        assertNull(ProStore.decode(malformed.toString()))
        val mismatch = JSONObject(newWire)
        mismatch.getJSONArray("layers").getJSONObject(1).getJSONObject("originalIdentity").put("sha256", "7".repeat(64))
        assertNull(ProStore.decode(mismatch.toString()))
    }

    private fun verifyRecipeOnly(raw: ByteArray) {
        val magic = "GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII)
        val input = DataInputStream(ByteArrayInputStream(raw))
        val header = ByteArray(magic.size).also { input.readFully(it) }
        assertArrayEquals(magic, header)
        val metadata = input.readInt()
        assertTrue(metadata > 0)
        assertEquals(magic.size + 4 + 32 + metadata, raw.size)
        // There are no environment-local MediaStore or content-provider routes in the body.
        assertFalse(raw.toString(Charsets.UTF_8).contains("content://media/"))
    }

    private fun mount(work: Work) {
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    val intent = contract.createIntent(rule.activity, input)
                    val result = when (contract) {
                        is ActivityResultContracts.OpenDocument -> {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            val types = requireNotNull(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                            if (types.contains(LinkedProProjectFile.MIME)) {
                                work.archivePicks++
                                work.archive
                            } else {
                                assertArrayEquals(arrayOf("image/*"), types)
                                work.sourcePicks++
                                work.photo
                            }
                        }
                        is ActivityResultContracts.StartActivityForResult -> {
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                            if (intent.type == LinkedProProjectFile.MIME) {
                                assertEquals("GZEditorPro_Pro.gzprolink", intent.getStringExtra(Intent.EXTRA_TITLE))
                            } else assertEquals("image/png", intent.type)
                            work.target
                        }
                        else -> error("Unexpected Pro link fixture picker")
                    }
                    if (result == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(result))
                }
            }
        }
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides work.context, LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(work.document.value, { work.document.value = it }, {}, {},
                            work.session.value, { work.session.value = it })
                    }
                }
            }
        }
    }

    private fun choose(work: Work, number: Int, uri: Uri?) {
        rule.runOnIdle { work.photo = uri }
        press("pro-link-choose-$number", scroll = true)
    }

    private fun saveName(work: Work, name: String) {
        option("Save project")
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement(name)
        field.assertTextContains(name, substring = false)
        touch("Save")
        rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == name }
    }

    private fun export(work: Work, uri: Uri): IntArray {
        rule.runOnIdle { work.target = uri }
        option("Export image…")
        if (rule.onAllNodesWithText("JPEG · JPG  ▾", substring = false).fetchSemanticsNodes().isNotEmpty()) {
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
        }
        touch("Save PNG")
        waitText("Exported 64 × 64.", substring = true)
        rule.waitUntil(20_000) { PendingExportJournal(work.context.filesDir).read(ExportWorkspace.PRO) == null }
        val decoded = requireNotNull(resolver.openInputStream(uri)?.use(BitmapFactory::decodeStream))
        try {
            assertEquals(64, decoded.width)
            assertEquals(64, decoded.height)
            return IntArray(64 * 64).also { decoded.getPixels(it, 0, 64, 0, 0, 64, 64) }
        } finally { decoded.recycle() }
    }

    private fun assertKnown(pixels: IntArray) {
        assertEquals(Color.RED, pixels[32 * 64 + 32])
        assertEquals(Color.CYAN, pixels[32 * 64 + 16])
    }

    private fun storedReadPermissions() = resolver.persistedUriPermissions.filter { it.isReadPermission }
        .map { it.uri }.toSet()

    private fun id(index: Int) = "10000000-0000-4000-8000-" + index.toString().padStart(12, '0')

    private fun image(uri: Uri, id: String, name: String) =
        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = name, layerId = id), size)

    private fun source(bytes: ByteArray) = ProMaskSourceRef(NativeWorkFiles.digest(bytes), bytes.size.toLong(), size)

    private fun png(color: Int): ByteArray {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            return ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally { image.recycle() }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray): Uri {
        val collection = if (mime.startsWith("image/")) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-linked-pro-" + System.nanoTime() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return uri
    }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun press(tag: String, scroll: Boolean) {
        val node = rule.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String, substring: Boolean = false) {
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
}
