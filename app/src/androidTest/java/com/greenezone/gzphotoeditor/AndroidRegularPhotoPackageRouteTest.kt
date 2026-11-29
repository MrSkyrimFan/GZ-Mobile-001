package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPhotoPackageRouteTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun packageRetainsExactDngAndHistoryOnAnIndependentWorkspace() {
        val original = RegularDngTestBytes.supported()
        val retained = arrayListOf<Uri>()
        try {
            RegularDngWorkspace(context).use { sending ->
                val negative = sending.sensor("pack-dng", original)
                val packageUri = sending.photoPackage("with-original")
                lateinit var captured: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openDng(negative)
                    val opened = editor.awaitRegular { it.uri == negative }
                    assertEquals(RegularPrecisionFormat.DNG, opened.precisionFormat)
                    editor.setExposure(-1f, "-1.00")
                    captured = editor.awaitRegular { it.document.grade.exposure == -1f }
                    assertEquals(listOf(opened.document), captured.history.undo)
                    editor.sendPhotoPackage(negative)
                    editor.waitText("Photo package could not be saved")
                    assertArrayEquals(original, sending.read(negative))
                    editor.sendPhotoPackage(packageUri, retry = true)
                    editor.waitText("Photo package saved")
                    assertArrayEquals(original, sending.read(negative))
                    assertEquals(captured, editor.awaitRegular { it.ownerId == captured.ownerId })
                }
                val bytes = sending.read(packageUri)
                assertTrue(bytes.size > original.size)
                assertFalse(bytes.toString(Charsets.UTF_8).contains(negative.toString()))
                val damaged = sending.photoPackage("damaged", bytes.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 0x80).toByte()
                })
                sending.removeOwned(negative)
                RegularDngWorkspace(context).use { receiving ->
                    val prior = receiving.png("prior", RegularDngTestBytes.regularPng())
                    val destination = receiving.png("developed", byteArrayOf(12, 25, 36, 49))
                    val name = "Portable DNG"
                    lateinit var mounted: NativeRegularState
                    RegularPortablePhotoFile.open(receiving.storage, packageUri) {}.use { verified ->
                        assertArrayEquals(original, receiving.read(verified.uri))
                        assertEquals(captured.precision, verified.precision)
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.openOrdinary(prior)
                        val previous = editor.awaitRegular { it.uri == prior }
                        editor.openPhotoPackage(damaged)
                        editor.waitText("This photo package could not be opened", substring = true)
                        assertEquals(previous, editor.awaitRegular { it.ownerId == previous.ownerId })
                        editor.openPhotoPackage(packageUri)
                        awaitPackageOpened()
                        mounted = editor.awaitRegular {
                            it.precisionFormat == RegularPrecisionFormat.DNG && it.document == captured.document
                        }
                        retained += mounted.uri
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertNull(mounted.savedRef)
                        assertEquals(captured.precision, mounted.precision)
                        assertEquals(captured.history, mounted.history)
                        assertEquals(captured.reset, mounted.reset)
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        editor.undo()
                        editor.exposureValue("+0.00")
                        editor.redo()
                        editor.exposureValue("-1.00")
                        editor.saveProject(name)
                    }
                    receiving.withEditor(compose) { editor ->
                        editor.openProject(name)
                        val reopened = editor.awaitRegular { it.savedRef?.name == name }
                        assertEquals(mounted.uri, reopened.uri)
                        assertEquals(captured.document, reopened.document)
                        assertEquals(captured.precision, reopened.precision)
                        val alias = mounted.uri.buildUpon().appendQueryParameter("fixture", "same-private-original").build()
                        assertNotEquals(mounted.uri, alias)
                        assertArrayEquals(original, receiving.read(alias))
                        val journal = PendingExportJournal(receiving.storage.filesDir)
                        editor.sendExport(alias) {}
                        editor.waitText("Export destination cannot overwrite the original.", substring = true)
                        val retainedAttempt = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                        assertEquals(PendingExportPhase.RETRY, retainedAttempt.phase)
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        compose.onNodeWithText("Retry export").assertIsDisplayed().assertIsEnabled().performClick()
                        editor.deliverPngExport(destination) {
                            assertNotEquals(retainedAttempt.id, requireNotNull(journal.read(ExportWorkspace.PHOTO)).id)
                            assertArrayEquals(byteArrayOf(12, 25, 36, 49), receiving.read(destination))
                        }
                        editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                        RegularDngTestBytes.assertNativePngAtMinusOneEv(receiving.read(destination))
                        assertArrayEquals(original, receiving.read(mounted.uri))
                        assertArrayEquals(bytes, sending.read(packageUri))
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun ordinaryPackageRejectsChangedOriginalAndReopensVerifiedRasterBytes() {
        val red = raster(Color.RED)
        val blue = raster(Color.BLUE)
        val retained = arrayListOf<Uri>()
        try {
            RegularDngWorkspace(context).use { sending ->
                val photo = sending.png("ordinary-original", red)
                val packageUri = sending.photoPackage("ordinary-package")
                lateinit var sourceState: NativeRegularState
                sending.withEditor(compose) { editor ->
                    editor.openOrdinary(photo)
                    sourceState = editor.awaitRegular { it.uri == photo }
                    replace(photo, blue)
                    editor.requestPhotoPackage()
                    editor.waitText("The original changed after opening", substring = true)
                    assertEquals(sourceState, editor.awaitRegular { it.uri == photo })
                    assertArrayEquals(blue, sending.read(photo))
                    replace(photo, red)
                    editor.sendPhotoPackage(packageUri)
                    editor.waitText("Photo package saved")
                }
                sending.removeOwned(photo)
                RegularDngWorkspace(context).use { receiving ->
                    receiving.withEditor(compose) { editor ->
                        editor.openPhotoPackage(packageUri)
                        awaitPackageOpened()
                        val restored = editor.awaitRegular { it.uri.authority == context.packageName + ".nativework" }
                        retained += restored.uri
                        assertNotEquals(sourceState.ownerId, restored.ownerId)
                        assertNull(restored.precision)
                        assertEquals(EditDocument(), restored.document)
                        assertArrayEquals(red, receiving.read(restored.uri))
                        val witness = requireNotNull(RegularPortablePhotoFile.retainedRasterProof(context, restored.uri))
                        assertEquals(7, witness.size.width)
                        assertEquals(5, witness.size.height)
                        assertEquals(NativeWorkFiles.digest(red), witness.sha256)
                    }
                }
            }
        } finally {
            retained.forEach(::removeFixtureSource)
        }
    }

    @Test fun unavailableArtworkInInactiveHistoryCannotBeWrittenAsPortableWork() {
        val installed = RegularStickerLibrary.load(context).entries.first()
        val broken = StickerOverlay(UUID.randomUUID(), installed.ref, "0".repeat(64))
        val photo = EditDocument()
        val damagedHistory = photo.copy(creative = photo.creative.copy(stickers = listOf(broken)))
        val invalid = RegularPortablePhotoRecipe(photo, photo, EditHistory(undo = listOf(damagedHistory)), null, 7, 5)
        assertThrows(IOException::class.java) { invalid.validateArtwork(context) {} }
        val healthy = damagedHistory.copy(creative = damagedHistory.creative.copy(
            stickers = listOf(broken.copy(artworkSha256 = installed.sha256))))
        RegularPortablePhotoRecipe(photo, photo, EditHistory(undo = listOf(healthy)), null, 7, 5)
            .validateArtwork(context) {}
        val unknown = Uri.parse("content://" + context.packageName + ".nativework/unknown/original.photo")
        assertThrows(IllegalArgumentException::class.java) { NativeWorkFiles(context).derivativeSha(unknown) }
    }

    private fun awaitPackageOpened() {
        compose.waitUntil(20_000L) {
            for (reason in listOf("This photo package could not be opened", "Could not open photo",
                "Current work was kept", "Could not open the work")) {
                if (compose.onAllNodesWithText(reason, substring = true, useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()) {
                    fail("The actual photo package UI reported: " + reason)
                }
            }
            compose.onAllNodesWithText("Photo package opened", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun raster(color: Int): ByteArray {
        val image = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun replace(uri: Uri, bytes: ByteArray) {
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun removeFixtureSource(uri: Uri) {
        val segments = uri.pathSegments
        check(uri.authority == context.packageName + ".nativework" && segments.size == 3 &&
            segments.first() == "regular-package-sources" && segments.last() == "original.photo")
        val id = UUID.fromString(segments[1]).toString()
        val folder = File(context.filesDir, "regular-package-sources-v1/$id")
        check(folder.list()?.toSet() == setOf("original.photo", "original.sha256"))
        assertTrue(File(folder, "original.photo").delete())
        assertTrue(File(folder, "original.sha256").delete())
        assertTrue(folder.delete())
    }
}
