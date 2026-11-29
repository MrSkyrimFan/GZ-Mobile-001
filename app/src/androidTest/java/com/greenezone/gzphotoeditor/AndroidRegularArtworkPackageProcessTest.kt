package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularArtworkPackageProcessTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.cacheDir, "gz-regular-artwork-process-editor")
    private val witness get() = File(context.filesDir, "regular-artwork-package-process-fixture.json")
    private val exported get() = File(context.filesDir, "regular-artwork-package-process-export.png")

    @Test fun seedAcknowledgedArtworkPackageBeforeAnExternalProcessStop() {
        check(InstrumentationRegistry.getArguments().getString("regularArtworkPackageProcess") == "seed")
        check(!root.exists() && !witness.exists() && root.mkdir())
        val original = originalPhoto()
        val inputSticker = png(24, 24) { image ->
            Canvas(image).drawRect(2f, 2f, 11f, 11f, Paint().apply { color = Color.RED })
        }
        val receiver = RegularDngWorkspace(context, root)
        lateinit var mounted: NativeRegularState
        RegularDngWorkspace(context).use { sender ->
            val photo = sender.png("artwork-cold-photo", original)
            val sourceSticker = sender.png("artwork-cold-sticker", inputSticker)
            val archive = sender.photoPackage("artwork-cold-package")
            val custom = RegularCustomStickerStore(sender.storage)
            val choice = custom.prepare(sourceSticker) {}.use { prepared ->
                custom.retain(prepared) {}
                custom.show(prepared)
            }
            val item = StickerOverlay(UUID.randomUUID(), choice.ref, choice.sha256, width = .5f, height = .5f)
            val base = EditDocument()
            val edits = base.copy(creative = base.creative.copy(stickers = listOf(item)))
            assertTrue(ProjectStore.save(sender.storage, "Portable artwork sender", photo, edits))
            sender.withEditor(compose) { editor ->
                editor.openProject("Portable artwork sender")
                editor.awaitRegular { it.document == edits && it.uri == photo }
                editor.sendPhotoPackage(archive)
                editor.waitText("Photo package saved")
            }
            sender.removeOwned(photo)
            sender.removeOwned(sourceSticker)

            receiver.withEditor(compose) { editor ->
                editor.openPhotoPackage(archive)
                editor.waitText("Photo package opened")
                val adopted = editor.awaitRegular { it.document == edits }
                assertArrayEquals(original, receiver.read(adopted.uri))
                editor.saveProject(NAME)
                mounted = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef?.name == NAME }
                assertEquals(edits, mounted.document)
            }
            sender.removeOwned(archive)
        }
        val store = RegularCustomStickerStore(receiver.storage)
        val item = mounted.document.creative.stickers.single()
        assertEquals(Color.RED, store.bitmap(item.artwork, item.artworkSha256, false) {}.getPixel(4, 4))
        val folder = fixtureFolder(mounted.uri)
        val accepted = File(folder, "artwork.accepted")
        val ready = File(folder, "artwork.ready")
        // Reproduce the filesystem boundary after durable owner publication and before marker promotion.
        assertTrue(accepted.isFile)
        assertTrue(accepted.renameTo(ready))
        assertFalse(accepted.exists())
        assertThrows(IOException::class.java) { store.bitmap(item.artwork, item.artworkSha256, false) {} }
        val state = JSONObject().put("pid", Process.myPid()).put("original", mounted.uri.toString())
            .put("owner", mounted.ownerId).put("sourceSha", sha(original))
            .put("stickerId", item.id.toString()).put("artworkSha", item.artworkSha256)
        FileOutputStream(witness).use { file ->
            file.write(state.toString().toByteArray(Charsets.UTF_8))
            file.fd.sync()
        }
        Log.i(TAG, "seed pid=${Process.myPid()} owner=${mounted.ownerId} sourceSha=${sha(original)} ready=true")
    }

    @Test fun aFreshProcessPromotesOnlyTheAcknowledgedArtworkAndExportsTheNativePixels() {
        check(InstrumentationRegistry.getArguments().getString("regularArtworkPackageProcess") == "reopen")
        val state = JSONObject(witness.readText())
        assertNotEquals(state.getInt("pid"), Process.myPid())
        val expectedUri = Uri.parse(state.getString("original"))
        val folder = fixtureFolder(expectedUri)
        val original = originalPhoto()
        val accepted = File(folder, "artwork.accepted")
        val ready = File(folder, "artwork.ready")
        assertEquals(state.getString("sourceSha"), sha(original))
        assertTrue(ready.isFile)
        assertFalse(accepted.exists())
        try {
            RegularDngWorkspace(context, root).use { fixture ->
                val target = fixture.png("artwork-cold-native-output", byteArrayOf(1, 9, 5))
                fixture.withEditor(compose) { editor ->
                    val recovered = editor.awaitRegular {
                        it.ownerId == state.getString("owner") && it.savedRef?.name == NAME && it.uri == expectedUri
                    }
                    val item = recovered.document.creative.stickers.single()
                    assertEquals(state.getString("stickerId"), item.id.toString())
                    assertEquals(state.getString("artworkSha"), item.artworkSha256)
                    // The durable owner exists before the mounted recovery effect promotes its artwork.
                    compose.waitUntil(15_000) { accepted.isFile && !ready.exists() }
                    assertTrue(accepted.isFile)
                    assertFalse(ready.exists())
                    val store = RegularCustomStickerStore(fixture.storage)
                    assertTrue(store.list().isEmpty())
                    assertEquals(Color.RED, store.bitmap(item.artwork, item.artworkSha256, false) {}.getPixel(4, 4))
                    assertArrayEquals(original, fixture.read(recovered.uri))
                    editor.openProject(NAME)
                    val named = editor.awaitRegular {
                        it.ownerId != recovered.ownerId && it.savedRef == recovered.savedRef &&
                            it.document == recovered.document && it.uri == expectedUri
                    }
                    assertEquals(recovered.reset, named.reset)
                    assertEquals(recovered.history, named.history)
                    editor.sendOrdinaryPng(target) {}
                    editor.waitText("Saved 64 × 64", substring = true)
                    val data = fixture.read(target)
                    exported.writeBytes(data)
                    assertArrayEquals(original, fixture.read(named.uri))
                    Log.i(TAG, "reopen pid=${Process.myPid()} owner=${named.ownerId} sourceSha=${sha(original)} " +
                        "pngSha=${sha(data)} accepted=true visibleLibrary=false")
                }
            }
        } finally {
            val files = requireNotNull(folder.listFiles())
            for (file in files) {
                check(file.name in setOf("original.photo", "original.sha256", "artwork.ready", "artwork.accepted") ||
                    file.name.matches(Regex("[0-9a-f]{64}\\.sticker")))
                assertTrue(file.delete())
            }
            assertTrue(folder.delete())
        }
    }

    private fun fixtureFolder(uri: Uri): File {
        val parts = uri.pathSegments
        check(uri.authority == context.packageName + ".nativework" && parts.size == 3 &&
            parts.first() == "regular-package-sources" && parts.last() == "original.photo")
        val id = UUID.fromString(parts[1]).toString()
        check(parts[1] == id)
        return File(context.filesDir, "regular-package-sources-v1/$id")
    }

    private fun originalPhoto(): ByteArray = png(64, 64) { it.eraseColor(Color.WHITE) }

    private fun png(width: Int, height: Int, draw: (Bitmap) -> Unit): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(bitmap)
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    companion object {
        private const val TAG = "GzRegularArtworkPackageProcess"
        private const val NAME = "Cold retained artwork"
    }
}
