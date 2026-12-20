package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.MediaStore
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class AndroidCollageNativeMigrationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private data class NamedFiles(val payload: File, val identity: File)
    private data class NamedBytes(val payload: ByteArray, val identity: ByteArray)
    private data class Source(val uri: Uri, val bytes: ByteArray, val width: Int, val height: Int)
    private data class Applied(val document: CollageDocument, val session: CollageWorkspaceSession)

    @Test fun opensCode23NamedCollageAndKeepsDirtyReceiverOnMalformedOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = context.filesDir.canonicalFile
        val marker = File(files, "collage-legacy-upgrade-seed-v1.json")
        val markerBytes = raw(marker, 32_768)
        val receiverReceipt = File(files, "collage-native-upgrade-receiver-v1.json")
        val receiverPart = File(files, ".collage-native-upgrade-receiver-v1.json.part")
        assertTrue(Files.notExists(receiverReceipt.toPath(), NOFOLLOW_LINKS))
        assertTrue(Files.notExists(receiverPart.toPath(), NOFOLLOW_LINKS))
        val seed = JSONObject(markerBytes.toString(Charsets.UTF_8))
        assertKeys(seed, "protocolVersion", "packageName", "versionCode", "uid", "pid",
            "userSerial", "project", "layout", "photos", "documentVersion")
        assertEquals(1L, seed.integer("protocolVersion"))
        assertEquals(1L, seed.integer("documentVersion"))
        assertEquals(context.packageName, seed.text("packageName"))
        assertEquals(23L, seed.integer("versionCode"))
        assertEquals(29L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals(Process.myUid(), context.applicationInfo.uid)
        assertEquals(Process.myUid().toLong(), seed.integer("uid"))
        val oldPid = seed.integer("pid")
        assertTrue(oldPid in 1..Int.MAX_VALUE.toLong())
        val actualPid = Process.myPid().toLong()
        assertTrue(actualPid > 0)
        assertNotEquals(oldPid, actualPid)
        val users = requireNotNull(context.getSystemService(UserManager::class.java))
        val serial = users.getSerialNumberForUser(Process.myUserHandle())
        assertTrue(serial >= 0)
        assertEquals(serial, seed.integer("userSerial"))

        val project = seed.getJSONObject("project")
        assertKeys(project, "name", "id", "version", "payloadPath", "payloadSize", "payloadSha256",
            "identityPath", "identitySize", "identitySha256")
        val oldName = project.text("name")
        assertTrue(oldName.isNotBlank())
        assertEquals(oldName, CollageStore.normalizedName(oldName))
        val oldId = project.text("id")
        assertEquals(oldId, UUID.fromString(oldId).toString())
        val oldFiles = named(files, oldName)
        assertEquals(oldFiles.payload.relativeTo(files).invariantSeparatorsPath, project.text("payloadPath"))
        assertEquals(oldFiles.identity.relativeTo(files).invariantSeparatorsPath, project.text("identityPath"))
        val oldBytes = snapshot(oldFiles)
        assertEquals(oldId, oldBytes.identity.toString(Charsets.UTF_8))
        assertEquals(oldBytes.payload.size.toLong(), project.integer("payloadSize"))
        assertEquals(oldBytes.identity.size.toLong(), project.integer("identitySize"))
        assertEquals(sha(oldBytes.payload), project.text("payloadSha256"))
        assertEquals(sha(oldBytes.payload), project.text("version"))
        assertEquals(sha(oldBytes.identity), project.text("identitySha256"))

        val native = JSONObject(oldBytes.payload.toString(Charsets.UTF_8))
        assertEquals(1L, native.integer("version"))
        val expectedLayout = CollageLayout(
            template = CollageTemplate.SIDE_BY_SIDE, aspect = CollageAspect.SQUARE,
            gap = .012f, margin = .025f, cornerRadius = .015f, border = 0f,
            background = CollageBackground.BLACK, cellMode = CollageCellMode.FIT, quality = CollageQuality.HIGH
        )
        val layoutFields = mapOf(
            "template" to expectedLayout.template.name, "aspect" to expectedLayout.aspect.name,
            "gap" to expectedLayout.gap.toDouble(), "margin" to expectedLayout.margin.toDouble(),
            "radius" to expectedLayout.cornerRadius.toDouble(), "border" to expectedLayout.border.toDouble(),
            "background" to expectedLayout.background.name, "mode" to expectedLayout.cellMode.name,
            "quality" to expectedLayout.quality.name
        )
        val seedLayout = seed.getJSONObject("layout")
        assertKeys(seedLayout, *layoutFields.keys.toTypedArray())
        for ((key, value) in layoutFields) {
            for (actual in listOf(seedLayout, native)) {
                if (value is Double) assertEquals(key, value, (actual.get(key) as Number).toDouble(), 0.0)
                else assertEquals(key, value, actual.text(key))
            }
        }

        val seedPhotos = seed.getJSONArray("photos")
        val rawPhotos = native.getJSONArray("photos")
        assertEquals(2, seedPhotos.length())
        assertEquals(2, rawPhotos.length())
        val expectedHashes = listOf(
            "ba73187d7c0ae2075503432589e79d08ecd5270fa7c71aea22ce0e007f1e2388",
            "21303d1422c0a025b3e4161eed3f026579821e1fa91050bbff62b9555241c972"
        )
        val sources = (0..1).map { index ->
            val declared = seedPhotos.getJSONObject(index)
            assertKeys(declared, "id", "uri", "size", "sha256", "editVersion")
            val uri = Uri.parse(declared.text("uri"))
            val bytes = original(context, uri, if (index == 0) 891 else 605)
            val edge = if (index == 0) 256 else 200
            assertEquals(bytes.size.toLong(), declared.integer("size"))
            assertEquals(expectedHashes[index], declared.text("sha256"))
            assertEquals(expectedHashes[index], sha(bytes))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            assertEquals("image/png", bounds.outMimeType)
            assertEquals(edge, bounds.outWidth)
            assertEquals(edge, bounds.outHeight)
            Source(uri, bytes, edge, edge)
        }
        assertNotEquals(sources[0].uri, sources[1].uri)
        val expectedPhotos = sources.mapIndexed { index, source ->
            val photo = rawPhotos.getJSONObject(index)
            val declared = seedPhotos.getJSONObject(index)
            val tile = photo.text("id")
            assertTrue(tile.length in 1..64)
            assertEquals(declared.text("id"), tile)
            assertEquals(source.uri.toString(), photo.text("uri"))
            assertTrue(!photo.has("sourceIdentity"))
            val recipe = photo.text("edits")
            assertTrue(recipe.all { it.code in 0..127 })
            assertEquals(listOf("1"), Regex("""\bversion=([0-9]+)\b""").findAll(recipe)
                .map { it.groupValues[1] }.toList())
            assertEquals(1L, declared.integer("editVersion"))
            assertEquals(EditDocument(), EditDocumentCodec.decode(recipe))
            CollagePhoto(source.uri.toString(), EditDocument(), tile)
        }
        assertNotEquals(expectedPhotos[0].id, expectedPhotos[1].id)
        val expected = CollageDocument(
            photos = expectedPhotos, layout = expectedLayout,
            creationTemplate = CollageTemplate.valueOf(native.optString("creationTemplate", expectedLayout.template.name)),
            creationAspect = CollageAspect.valueOf(native.optString("creationAspect", expectedLayout.aspect.name))
        )
        assertRow("old v23 bytes before any mount", oldBytes, oldFiles)

        val receiverName = "Migration receiver " + oldId.take(8)
        val rejectName = "Invalid migration " + oldId.take(8)
        val receiverFiles = named(files, receiverName)
        val rejectFiles = named(files, rejectName)
        requireAbsent(receiverFiles)
        requireAbsent(rejectFiles)
        val lifetime = Job()
        var view: ComposeView? = null
        var recomposer: Recomposer? = null
        var document by mutableStateOf(CollageDocument())
        var session by mutableStateOf(CollageWorkspaceSession())
        val applied = AtomicReference<Applied?>()
        val mountFiles = AtomicReference<File?>()
        var primary: Throwable? = null
        var rejectBytes: NamedBytes? = null
        var receiverBytes: NamedBytes? = null
        val deadline = SystemClock.elapsedRealtime() + 90_000
        fun await(label: String, condition: () -> Boolean) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            check(remaining > 0) { "Collage migration deadline elapsed before " + label }
            rule.waitUntil(label, remaining, condition)
        }
        fun displayed(matcher: SemanticsMatcher): Boolean =
            rule.onAllNodes(matcher).fetchSemanticsNodes().size == 1 && rule.onNode(matcher).isDisplayed()
        fun click(label: String, matcher: SemanticsMatcher) {
            val available = matcher and isEnabled()
            await(label) { displayed(available) }
            rule.onNode(available).performClick()
        }
        val inDialog = hasAnyAncestor(isDialog())
        val options = hasTestTag("workspace-options") and hasClickAction()
        fun openFromShelf(name: String) {
            click("Options", options)
            click("Open project", hasText("Open project…"))
            await("Saved collages shelf") { displayed(hasText("Saved collages") and inDialog) }
            click(name, hasText(name) and inDialog)
            click("selected shelf Open", hasText("Open") and inDialog)
        }
        fun expectDocument(label: String, want: CollageDocument) = await(label) {
            applied.get()?.document == want
        }
        val undo = hasContentDescription("Undo")
        val redo = hasContentDescription("Redo")

        try {
            rule.runOnUiThread {
                val activity = rule.activity
                assertEquals(files, activity.filesDir.canonicalFile)
                val host = ComposeView(activity)
                view = host
                val owner = host.createLifecycleAwareWindowRecomposer(AndroidUiDispatcher.Main + lifetime, activity.lifecycle)
                recomposer = owner
                host.setParentCompositionContext(owner)
                activity.addContentView(host, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                check(host.isAttachedToWindow)
                host.setContent {
                    val installedDocument = document
                    val installedSession = session
                    val scopedFiles = LocalContext.current.filesDir
                    SideEffect {
                        mountFiles.set(scopedFiles)
                        applied.set(Applied(installedDocument, installedSession))
                    }
                    MaterialTheme {
                        CollageWorkspaceScreenContent(
                            document = installedDocument, onDocument = { document = it },
                            onBack = { error("Unexpected Collage departure") },
                            onSwitch = { error("Unexpected workspace switch") },
                            session = installedSession, onSession = { session = it }
                        )
                    }
                }
            }
            await("attached empty Collage and actual target storage") {
                mountFiles.get()?.canonicalFile == files && applied.get()?.document == CollageDocument() &&
                    displayed(hasText("Use Options to add photos or open a saved project."))
            }
            openFromShelf(oldName)
            await("legacy named project applied and preview displayed") {
                val state = applied.get()
                val target = state?.session?.savedProject
                state?.document == expected && target != null && target.name == oldName && target.id == oldId &&
                    target.version == project.text("version") && displayed(hasContentDescription("Photo collage preview"))
            }
            assertRow("healthy legacy after current Open", oldBytes, oldFiles)
            val opened = requireNotNull(applied.get()).document
            assertEquals(expected, opened)
            assertRendered(opened, sources)

            click("receiver Options", options)
            click("Save as independent receiver", hasText("Save project as…"))
            val input = hasSetTextAction() and inDialog
            await("receiver name field") { displayed(input) }
            rule.onNode(input).performTextReplacement(receiverName)
            await("exact entered receiver name") { displayed(input and hasText(receiverName)) }
            click("receiver Save", hasText("Save") and inDialog)
            await("independent receiver published") {
                val state = applied.get()
                val target = state?.session?.savedProject
                state?.document == expected && target != null && target.name == receiverName && target.id != oldId
            }
            val receiverSession = requireNotNull(applied.get()).session
            val receiverTarget = requireNotNull(receiverSession.savedProject)
            val savedReceiver = snapshot(receiverFiles)
            receiverBytes = savedReceiver
            assertEquals(receiverTarget.id, savedReceiver.identity.toString(Charsets.UTF_8))
            assertEquals(receiverTarget.version, sha(savedReceiver.payload))
            assertRow("healthy legacy after independent Save", oldBytes, oldFiles)

            val dirty = expected.copy(layout = expected.layout.copy(cellMode = CollageCellMode.FILL))
            val redoDocument = dirty.copy(layout = dirty.layout.copy(template = CollageTemplate.GRID))
            click("Style deck", hasText("Style"))
            click("Fill tiles", hasText("Fill tiles"))
            expectDocument("Fill applied to independent receiver", dirty)
            click("Layouts deck", hasText("Layouts"))
            click("Grid layout", hasText("Grid"))
            expectDocument("Grid applied as second edit", redoDocument)
            click("one receiver Undo", undo)
            expectDocument("dirty receiver with both histories", dirty)
            await("both live history controls enabled") { displayed(undo and isEnabled()) && displayed(redo and isEnabled()) }

            val verified = expected.copy(photos = expected.photos.mapIndexed { index, photo ->
                val source = sources[index]
                photo.copy(sourceIdentity = ProMaskSourceRef(expectedHashes[index], source.bytes.size.toLong(),
                    ProPixelSize(source.width, source.height)))
            })
            val canonical = CollageStore.encode(verified)
            val invalid = JSONObject(canonical)
            assertEquals(2L, invalid.integer("version"))
            assertEquals(verified, CollageStore.decode(canonical))
            val firstPhoto = invalid.getJSONArray("photos").getJSONObject(0)
            val originalLocator = firstPhoto.text("uri")
            firstPhoto.put("uri", "")
            val invalidPayload = invalid.toString().toByteArray(Charsets.UTF_8)
            firstPhoto.put("uri", originalLocator)
            assertEquals(canonical, invalid.toString())
            val rejectIdentity = UUID.randomUUID().toString()
            assertNotEquals(oldId, rejectIdentity)
            assertNotEquals(receiverTarget.id, rejectIdentity)
            rejectFiles.payload.writeBytes(invalidPayload)
            assertTrue(rejectFiles.identity.parentFile?.isDirectory == true)
            rejectFiles.identity.writeText(rejectIdentity, Charsets.UTF_8)
            val stagedInvalid = snapshot(rejectFiles)
            rejectBytes = stagedInvalid
            assertArrayEquals(invalidPayload, stagedInvalid.payload)
            assertEquals(rejectIdentity, stagedInvalid.identity.toString(Charsets.UTF_8))

            assertRow("old named row immediately before malformed Open", oldBytes, oldFiles)
            assertRow("receiver named row immediately before malformed Open", savedReceiver, receiverFiles)
            openFromShelf(rejectName)
            await("malformed exact same-shelf refusal") {
                displayed(hasText("This saved collage could not be opened. Your current work is unchanged.") and inDialog) &&
                    displayed(hasText("Saved collages") and inDialog)
            }
            assertRow("malformed raw row preserved on refusal", stagedInvalid, rejectFiles)
            assertRow("healthy raw row preserved on refusal", oldBytes, oldFiles)
            assertRow("independent raw row preserved on refusal", savedReceiver, receiverFiles)
            val after = requireNotNull(applied.get())
            assertEquals(dirty, after.document)
            assertEquals(receiverSession.documentId, after.session.documentId)
            assertEquals(receiverTarget, after.session.savedProject)
            click("close retained same shelf", hasText("Cancel") and inDialog)
            await("both live history controls still enabled") {
                displayed(undo and isEnabled()) && displayed(redo and isEnabled())
            }
            click("live Undo after refusal", undo)
            expectDocument("original receiver baseline still in Undo", expected)
            click("live Redo to dirty receiver", redo)
            expectDocument("exact dirty predecessor survives", dirty)
            click("live Redo to second edit", redo)
            expectDocument("original next branch still in Redo", redoDocument)
            click("restore dirty receiver", undo)
            expectDocument("returned to the exact dirty receiver", dirty)
            assertEquals(receiverTarget, requireNotNull(applied.get()).session.savedProject)
            assertRow("healthy legacy final", oldBytes, oldFiles)
            assertRow("independent named receiver final", savedReceiver, receiverFiles)
            assertArrayEquals(markerBytes, raw(marker, 32_768))
            for (source in sources) assertArrayEquals(source.bytes, original(context, source.uri, source.bytes.size))
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                rule.runOnUiThread {
                    try {
                        view?.let { host ->
                            (host.parent as? ViewGroup)?.removeView(host)
                            host.disposeComposition()
                            check(!host.isAttachedToWindow)
                        }
                    } finally {
                        recomposer?.cancel()
                        lifetime.cancel()
                    }
                }
                runBlocking {
                    withTimeout(15_000) {
                        recomposer?.let { owner -> owner.currentState.first { it == Recomposer.State.ShutDown } }
                        lifetime.join()
                    }
                }
                if (primary == null) {
                    assertRow("healthy legacy after drain", oldBytes, oldFiles)
                    assertRow("active named receiver after drain", requireNotNull(receiverBytes), receiverFiles)
                    assertRow("fixture-only malformed row after drain", requireNotNull(rejectBytes), rejectFiles)
                    assertTrue(rejectFiles.payload.delete())
                    assertTrue(rejectFiles.identity.delete())
                    assertArrayEquals(markerBytes, raw(marker, 32_768))
                    for (source in sources) {
                        assertArrayEquals(source.bytes, original(context, source.uri, source.bytes.size))
                    }
                    assertEquals(actualPid, Process.myPid().toLong())
                    assertEquals(seed.integer("uid"), Process.myUid().toLong())
                    assertEquals(serial, users.getSerialNumberForUser(Process.myUserHandle()))
                    val receipt = JSONObject().put("protocolVersion", 1)
                        .put("seedSha256", sha(markerBytes)).put("uid", Process.myUid())
                        .put("pid", actualPid).put("userSerial", serial)
                        .toString().toByteArray(Charsets.UTF_8)
                    Files.createFile(receiverPart.toPath())
                    FileOutputStream(receiverPart).use { output ->
                        output.write(receipt)
                        output.fd.sync()
                    }
                    assertArrayEquals(receipt, raw(receiverPart, receipt.size.toLong()))
                    assertTrue(Files.notExists(receiverReceipt.toPath(), NOFOLLOW_LINKS))
                    Files.move(receiverPart.toPath(), receiverReceipt.toPath(), ATOMIC_MOVE)
                }
            } catch (cleanup: Throwable) {
                val failure = primary
                if (failure == null) throw cleanup
                failure.addSuppressed(cleanup)
            }
        }
    }

    private fun named(files: File, name: String): NamedFiles {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return NamedFiles(File(files, "gz_collages/" + key + ".gzc"),
            File(files, "named-project-identities/collage/" + key + ".id"))
    }

    private fun sidecars(file: File): List<File> =
        listOf("", ".save-pending", ".save-previous").flatMap { phase ->
            listOf("", ".bak", ".new").map { File(file.path + phase + it) }
        }.filter { it != file }

    private fun requireAbsent(files: NamedFiles) {
        val paths = listOf(files.payload, files.identity) + sidecars(files.payload) + sidecars(files.identity)
        for (path in paths) assertTrue(path.path, Files.notExists(path.toPath(), NOFOLLOW_LINKS))
    }

    private fun snapshot(files: NamedFiles): NamedBytes = synchronized(CollageStore) {
        val sidecars = sidecars(files.payload) + sidecars(files.identity)
        for (path in sidecars) assertTrue(path.path, Files.notExists(path.toPath(), NOFOLLOW_LINKS))
        NamedBytes(raw(files.payload, 3_000_000), raw(files.identity, 64))
    }

    private fun assertRow(label: String, expected: NamedBytes, files: NamedFiles) {
        val actual = snapshot(files)
        assertArrayEquals(label + " payload", expected.payload, actual.payload)
        assertArrayEquals(label + " UUID sidecar", expected.identity, actual.identity)
    }

    private fun raw(file: File, limit: Long): ByteArray {
        assertTrue(file.path, Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        val size = Files.size(file.toPath())
        assertTrue(file.path, size in 1..limit)
        return file.readBytes().also { assertEquals(file.path, size, it.size.toLong()) }
    }

    private fun original(context: Context, uri: Uri, expectedSize: Int): ByteArray {
        assertEquals("content", uri.scheme)
        assertEquals(MediaStore.AUTHORITY, uri.authority)
        val owner = MediaStore.MediaColumns.OWNER_PACKAGE_NAME
        val resolver = context.contentResolver
        resolver.query(uri, arrayOf(owner), null, null, null).use { cursor ->
            val row = requireNotNull(cursor)
            assertTrue(row.moveToFirst())
            assertEquals(context.packageName, row.getString(row.getColumnIndexOrThrow(owner)))
            assertTrue(!row.moveToNext())
        }
        return DataInputStream(requireNotNull(resolver.openInputStream(uri))).use { input ->
            val bytes = ByteArray(expectedSize)
            input.readFully(bytes)
            assertEquals(-1, input.read())
            bytes
        }
    }

    private fun assertRendered(document: CollageDocument, sources: List<Source>) {
        fun decoded(source: Source) = requireNotNull(BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size))
        val gold = decoded(sources[0])
        val patches = decoded(sources[1])
        try {
            val goldPixel = gold.getPixel(128, 128)
            assertEquals(255, Color.alpha(goldPixel))
            assertNotEquals(Color.BLACK, goldPixel)
            val probes = listOf(50 to 50, 150 to 50, 50 to 150, 150 to 150)
            val patchColors = probes.map { (x, y) -> patches.getPixel(x, y) }
            assertEquals(setOf(Color.BLACK, Color.WHITE, Color.RED, Color.rgb(128, 128, 128)), patchColors.toSet())
            val raster = CollageRaster.renderWithLoader(document, 400, 400, preview = false) { photo, _, _ ->
                decoded(sources.single { it.uri.toString() == photo.uri })
            }
            try {
                assertEquals(400, raster.width)
                assertEquals(400, raster.height)
                assertEquals(goldPixel, raster.getPixel(104, 200))
                assertEquals(Color.BLACK, raster.getPixel(104, 50))
                assertEquals(Color.BLACK, raster.getPixel(296, 350))
                val output = listOf(250 to 153, 342 to 153, 250 to 247, 342 to 247)
                assertEquals(patchColors, output.map { (x, y) -> raster.getPixel(x, y) })
            } finally { raster.recycle() }
        } finally {
            gold.recycle()
            patches.recycle()
        }
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun assertKeys(json: JSONObject, vararg expected: String) =
        assertEquals(expected.toSet(), json.keys().asSequence().toSet())

    private fun JSONObject.text(key: String): String = get(key) as String

    private fun JSONObject.integer(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Expected an integer for " + key)
    }
}
