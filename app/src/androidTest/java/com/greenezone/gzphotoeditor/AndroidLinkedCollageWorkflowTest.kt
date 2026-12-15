package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.RegularCustomStickerStore
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.EmbeddedCollageFile
import com.greenezone.gzphotoeditor.editor.LinkedCollageFile
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkUnavailable
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.VerifiedNewDocument
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreen
import com.greenezone.gzphotoeditor.ui.LocalPhotoPackageFontVerifier
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidLinkedCollageWorkflowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    @Volatile private var current = CollageDocument()

    @Test fun linkedFileUsesOneExactOriginalForTwoIndependentTilesAndAdoptsOnlyAfterRelink() {
        val media = mutableListOf<Uri>()
        val suffix = UUID.randomUUID().toString()
        fun publish(collection: Uri, name: String, mime: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        fun raster(color: Int): ByteArray = java.io.ByteArrayOutputStream().let { pixels ->
            val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(color)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, pixels))
                pixels.toByteArray()
            } finally {
                image.recycle()
            }
        }
        fun photo(label: String, data: ByteArray) =
            publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "$suffix-$label.png", "image/png", data)
        fun file(label: String, data: ByteArray) =
            publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "$suffix-$label.gzcollage", LinkedCollageFile.MIME, data)
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val name = "Linked test " + suffix.take(10)
        val receiverName = "Linked receiver " + suffix.take(10)
        try {
            val redBytes = raster(Color.RED)
            val blueBytes = raster(Color.BLUE)
            val red = photo("red", redBytes)
            val copy = photo("copy", redBytes)
            val blue = photo("blue", blueBytes)
            val wrongBytes = raster(Color.GREEN)
            val wrong = photo("wrong", wrongBytes)
            val sentinel = byteArrayOf(20, 81, 77)
            val occupied = file("occupied", sentinel)
            val archive = file("portable", ByteArray(0))
            val original = CollageDocument(
                photos = listOf(CollagePhoto(red.toString(), id = "tile-a"),
                    CollagePhoto(red.toString(), EditDocument(flipVertical = true), id = "tile-b"),
                    CollagePhoto(blue.toString(), id = "tile-c")),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, margin = .03f, gap = .025f)
            )
            val picker = Picker()
            current = original
            rule.setContent { mount(original, picker) }
            fun saveLinked(destination: Uri, call: Int) {
                option("Save linked collage file…")
                rule.waitUntil(30_000) { picker.exportCount == call }
                rule.runOnIdle { picker.deliver(destination) }
            }
            saveLinked(occupied, 1)
            waitFor("Choose a new, empty document for the linked collage.")
            assertArrayEquals(sentinel, bytes(occupied))
            assertEquals(original, current)
            saveLinked(archive, 2)
            waitFor("Linked collage file saved")
            val encoded = bytes(archive)
            assertTrue(encoded.isNotEmpty())
            val asText = encoded.toString(Charsets.UTF_8)
            assertFalse(asText.contains(red.toString()))
            assertFalse(asText.contains(blue.toString()))
            val parsed = LinkedCollageFile.open(context, encoded.inputStream()) {}
            assertEquals(listOf(2, 1), parsed.links.map { it.tileCount })
            assertEquals(original.layout, parsed.document.layout)
            assertEquals(original.photos.map { it.id to it.edits }, parsed.document.photos.map { it.id to it.edits })

            // Simulate a provider changing the earlier original while a later grant is acquired.
            // The verification itself reads and authenticates the actual owned media bytes.
            val selected = LinkedCollageFile.resolved(context, parsed,
                mapOf(parsed.links[0].key to copy, parsed.links[1].key to blue)) {}
            val checked = mutableListOf<Uri>()
            fun writeCopy(data: ByteArray) {
                requireNotNull(resolver.openOutputStream(copy, "wt")).use { it.write(data) }
            }
            try {
                assertThrows(ProMaskSource.Changed::class.java) {
                    LinkedCollageFile.verifyDuringRestore(selected, verify = { uri, proof ->
                        checked += uri
                        LinkedCollageFile.verifyPhoto(context, uri, proof) {}
                    }, retainGrants = { uris ->
                        assertEquals(setOf(copy, blue), uris)
                        assertEquals(listOf(copy, blue), checked)
                        writeCopy(bytes(wrong))
                        true
                    })
                }
                assertEquals(listOf(copy, blue, copy), checked)
                assertEquals(original, current)
            } finally {
                writeCopy(redBytes)
            }
            val tampered = encoded.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            assertThrows(IOException::class.java) { LinkedCollageFile.open(context, tampered.inputStream()) {} }

            // Change a checksum byte, leaving the recognized header and readable recipe untouched.
            val prefix = "GZCOLLAGE-LINK-1\n".toByteArray(Charsets.US_ASCII)
            assertArrayEquals(prefix, encoded.copyOfRange(0, prefix.size))
            val damagedBytes = encoded.copyOf().apply { this[prefix.size] = (this[prefix.size].toInt() xor 1).toByte() }
            val damagedArchive = file("damaged-checksum", damagedBytes)
            assertTrue(CollageStore.save(context, receiverName, original))
            val savedReceiver = requireNotNull(CollageStore.loadNamed(context, receiverName))
            assertEquals(original, savedReceiver.content)

            physicalOption("Open project…")
            rule.onNodeWithText("Open linked collage file…", substring = false).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil("Damaged linked file was requested through Open project", 15_000) { picker.importCount == 1 }
            rule.runOnIdle { picker.deliver(damagedArchive) }
            val checksumFailure = "The linked collage file is incomplete or changed."
            rule.waitUntil("Damaged checksum must be reported before offering original relink", 30_000) {
                rule.onAllNodesWithText(checksumFailure, substring = false).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText(checksumFailure, substring = false).assertIsDisplayed()
            rule.onNodeWithText("Relink original photos", substring = false).assertDoesNotExist()
            rule.onNodeWithText("Keep your collage edits?", substring = false).assertDoesNotExist()
            assertEquals("Checksum failure must not launch an original picker", 0, picker.sourceCount)
            assertEquals("Rejected linked archive must preserve the populated receiver", original, current)
            assertEquals("Rejected linked archive must preserve the receiver's named copy", savedReceiver,
                CollageStore.loadNamed(context, receiverName))
            assertArrayEquals(encoded, bytes(archive))
            assertArrayEquals(damagedBytes, bytes(damagedArchive))
            assertArrayEquals(redBytes, bytes(red))
            assertArrayEquals(redBytes, bytes(copy))
            assertArrayEquals(blueBytes, bytes(blue))
            assertArrayEquals(wrongBytes, bytes(wrong))

            val restored = Picker()
            current = CollageDocument()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(CollageDocument(), restored) } }
            option("Open project…")
            rule.onNodeWithText("Open linked collage file…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.importCount == 1 }
            rule.runOnIdle { restored.deliver(archive) }
            waitFor("Relink original photos")
            rule.onNodeWithText("Open linked collage", substring = false).assertIsNotEnabled()
            rule.onNodeWithText("Choose original 1…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 1 }
            rule.runOnIdle { restored.deliver(wrong) }
            waitFor("Choose the original photo with the matching bytes.")
            assertTrue(current.photos.isEmpty())
            rule.onNodeWithText("Cancel", substring = false).performClick()
            assertTrue(current.photos.isEmpty())
            option("Open project…")
            rule.onNodeWithText("Open linked collage file…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.importCount == 2 }
            rule.runOnIdle { restored.deliver(archive) }
            waitFor("Relink original photos")
            rule.onNodeWithText("Choose original 1…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 2 }
            rule.runOnIdle { restored.deliver(copy) }
            waitFor("Change photo 1…")
            rule.onNodeWithText("Choose original 2…").performScrollTo().performClick()
            rule.waitUntil(15_000) { restored.sourceCount == 3 }
            rule.runOnIdle { restored.deliver(blue) }
            waitFor("Change photo 2…")
            rule.onNodeWithText("Open linked collage", substring = false).assertIsEnabled().performClick()
            waitFor("Linked collage opened")
            val adopted = current
            assertEquals(listOf(copy, copy, blue).map(Uri::toString), adopted.photos.map { it.uri })
            assertEquals(original.photos.map { it.id to it.edits }, adopted.photos.map { it.id to it.edits })
            assertTrue(adopted.photos.all { it.sourceIdentity != null })
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save", substring = false).performClick()
            rule.waitUntil(15_000) { CollageStore.load(context, name) == adopted }
            assertArrayEquals(encoded, bytes(archive))
            assertArrayEquals(redBytes, bytes(red))
            assertArrayEquals(redBytes, bytes(copy))
            assertArrayEquals(blueBytes, bytes(blue))
            assertArrayEquals(sentinel, bytes(occupied))
            assertArrayEquals(damagedBytes, bytes(damagedArchive))
            assertEquals(savedReceiver, CollageStore.loadNamed(context, receiverName))
            assertEquals("The rejected transfer must not launch a late original picker", 0, picker.sourceCount)
        } finally {
            CollageStore.delete(context, receiverName)
            CollageStore.delete(context, name)
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun truncatedPreparedCopyReportsThePartialDestinationAndKeepsTheOriginal() {
        val media = mutableListOf<Uri>()
        val suffix = UUID.randomUUID().toString().take(8)
        fun document(label: String, data: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$suffix-$label.gzcollage")
                put(MediaStore.MediaColumns.MIME_TYPE, LinkedCollageFile.MIME)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        val chunk = 65_536
        val prepared = ByteArray(chunk + 11) { (it * 31).toByte() }
        val digest = NativeWorkFiles.digest(prepared)
        try {
            val original = document("original", prepared)
            val refused = assertThrows(IOException::class.java) {
                VerifiedNewDocument.write(context, original, "linked collage", prepared.size.toLong(), digest,
                    source = { error("A refused destination must not read the source.") }, checkActive = {},
                    protectedOriginals = listOf(original), onWriting = { error("Writing should not start.") })
            }
            assertEquals("Choose a new, empty document for the linked collage.", refused.message)

            val early = document("early", ByteArray(0))
            val emptySource = assertThrows(IOException::class.java) {
                VerifiedNewDocument.write(context, early, "linked collage", prepared.size.toLong(), digest,
                    source = { ByteArray(0).inputStream() }, checkActive = {}, protectedOriginals = listOf(original))
            }
            assertEquals("The prepared linked collage supplied no data before writing.", emptySource.message)
            assertArrayEquals(ByteArray(0), bytes(early))

            val partial = document("partial", ByteArray(0))
            val truncatedCopy = assertThrows(IOException::class.java) {
                VerifiedNewDocument.write(context, partial, "linked collage", prepared.size.toLong(), digest,
                    source = { bytes(original).copyOf(chunk).inputStream() }, checkActive = {},
                    protectedOriginals = listOf(original))
            }
            assertEquals("The linked collage copy could not be verified. The destination may contain part or all of the copy. " +
                "Choose a new, empty document to try again.", truncatedCopy.message)
            assertArrayEquals(prepared.copyOf(chunk), bytes(partial))
            assertArrayEquals(prepared, bytes(original))
        } finally {
            media.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun embeddedPackageReopensEditableTilesAfterOriginalProviderFilesAreGone() {
        val media = mutableListOf<Uri>()
        val suffix = UUID.randomUUID().toString()
        val folder = java.io.File(context.filesDir, "collage-package-sources-v1")
        fun batches() = folder.list()?.toSet().orEmpty()
        val beforeBatches = batches()
        fun publish(collection: Uri, name: String, mime: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$suffix-$name")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        fun raster(color: Int, mark: Int): ByteArray {
            val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(color)
                for (y in 4 until 20) for (x in 6 until 34) image.setPixel(x, y, mark)
                return java.io.ByteArrayOutputStream().also {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
            } finally {
                image.recycle()
            }
        }
        fun read(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun pixels(document: CollageDocument): IntArray = kotlinx.coroutines.runBlocking {
            CollageSourceSnapshots(context).use { sources ->
                val bitmap = sources.render(document, 320, 240, preview = false) {}
                try {
                    IntArray(320 * 240).also { bitmap.getPixels(it, 0, 320, 0, 0, 320, 240) }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        val name = "Package test " + suffix.take(10)
        try {
            val redBytes = raster(Color.RED, Color.YELLOW)
            val blueBytes = raster(Color.BLUE, Color.CYAN)
            val red = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "red.png", "image/png", redBytes)
            val blue = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "blue.png", "image/png", blueBytes)
            val archive = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "edit.gzcollagepack",
                LinkedCollageFile.MIME, ByteArray(0))
            val occupiedBytes = byteArrayOf(12, 27, 43, 18)
            val occupied = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "occupied.gzcollagepack",
                LinkedCollageFile.MIME, occupiedBytes)
            val original = CollageDocument(
                photos = listOf(CollagePhoto(red.toString(), id = "package-a"),
                    CollagePhoto(red.toString(), EditDocument(flipVertical = true,
                        creative = CreativeDocument(text = listOf(TextOverlay("سلام", y = .75f, size = .05f,
                            font = TextFont.NOTO_NASKH_ARABIC_2_021)))), id = "package-b"),
                    CollagePhoto(blue.toString(), EditDocument(
                        creative = CreativeDocument(text = listOf(TextOverlay("ईँ क्षि", y = .75f, size = .05f,
                            font = TextFont.NOTO_SANS_DEVANAGARI_2_007)))), id = "package-c")),
                layout = CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, gap = .03f,
                    cellMode = CollageCellMode.FIT)
            )
            val expectedPixels = pixels(original)
            assertTrue("The red source marker must be visible in the fitted collage",
                expectedPixels.count { it == Color.YELLOW } > 20)
            assertTrue("The blue source marker must be visible in the fitted collage",
                expectedPixels.count { it == Color.CYAN } > 20)
            val unchangedSecondTile = original.copy(photos = original.photos.mapIndexed { index, photo ->
                if (index == 1) photo.copy(edits = EditDocument()) else photo
            })
            assertFalse("The distinct second tile edit must move the marker in the reference",
                expectedPixels.contentEquals(pixels(unchangedSecondTile)))
            val picker = Picker()
            current = original
            rule.setContent { mount(original, picker) }

            fun export(destination: Uri, count: Int) {
                physicalOption("Save collage with originals…")
                rule.waitUntil(30_000) { picker.exportCount == count }
                rule.runOnIdle { picker.deliver(destination) }
            }
            export(occupied, 1)
            waitFor("Choose a new, empty document for the collage package.")
            assertArrayEquals(occupiedBytes, read(occupied))
            export(archive, 2)
            waitFor("Collage package saved")
            val encoded = read(archive)
            java.io.DataInputStream(encoded.inputStream()).use { input ->
                val prefix = "GZCOLLAGE-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(prefix, ByteArray(prefix.size).also(input::readFully))
                val recipe = ByteArray(input.readInt()).also(input::readFully)
                val recipeText = recipe.toString(Charsets.UTF_8)
                assertFalse(recipeText.contains(red.toString()))
                assertFalse(recipeText.contains(blue.toString()))
                assertArrayEquals(redBytes, ByteArray(redBytes.size).also(input::readFully))
                assertArrayEquals(blueBytes, ByteArray(blueBytes.size).also(input::readFully))
                assertEquals(-1, input.read())
            }
            assertArrayEquals(redBytes, read(red))
            assertArrayEquals(blueBytes, read(blue))

            val damagedBytes = encoded.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            val corrupted = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "damaged.gzcollagepack",
                LinkedCollageFile.MIME, damagedBytes)
            assertThrows(IOException::class.java) {
                EmbeddedCollageFile.open(context, (encoded + 3.toByte()).inputStream()) {}.close()
            }
            assertEquals(beforeBatches, batches())

            val restored = Picker()
            val fontUnavailable = mutableStateOf<TextFont?>(null)
            current = CollageDocument()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalPhotoPackageFontVerifier provides { font, bold, italic ->
                        if (fontUnavailable.value == font) throw IOException("Injected unavailable bundled font")
                        RegularBundledTypeface.verify(font, bold, italic)
                    }) { mount(CollageDocument(), restored) }
                }
            }
            fun openPackage(uri: Uri, count: Int) {
                physicalOption("Open project…")
                rule.onNodeWithText("Open collage with originals…").performScrollTo()
                    .assertIsDisplayed().performTouchInput { click(center) }
                rule.waitUntil(15_000) { restored.importCount == count }
                rule.runOnIdle { restored.deliver(uri) }
            }
            openPackage(corrupted, 1)
            waitFor("A collage original does not match the recipe.")
            assertTrue(current.photos.isEmpty())
            assertEquals(beforeBatches, batches())
            rule.runOnIdle { fontUnavailable.value = TextFont.NOTO_NASKH_ARABIC_2_021 }
            openPackage(archive, 2)
            waitFor("Noto Naskh Arabic 2.021 could not be verified. " +
                "Use an app installation with the verified bundled font. Your current edits are unchanged.")
            assertTrue(current.photos.isEmpty())
            assertEquals(beforeBatches, batches())
            assertArrayEquals(encoded, read(archive))
            rule.runOnIdle { fontUnavailable.value = TextFont.NOTO_SANS_DEVANAGARI_2_007 }
            openPackage(archive, 3)
            waitFor("Noto Sans Devanagari 2.007 could not be verified. " +
                "Use an app installation with the verified bundled font. Your current edits are unchanged.")
            assertTrue(current.photos.isEmpty())
            assertEquals(beforeBatches, batches())
            assertArrayEquals(encoded, read(archive))
            rule.runOnIdle { fontUnavailable.value = null }
            for (uri in listOf(red, blue)) {
                assertEquals(1, resolver.delete(uri, null, null))
                media.remove(uri)
            }

            openPackage(archive, 4)
            waitFor("Collage package opened")
            val adopted = current
            assertEquals(original.layout, adopted.layout)
            assertEquals(original.photos.map { it.id to it.edits }, adopted.photos.map { it.id to it.edits })
            assertTrue(adopted.photos.all { it.sourceIdentity != null })
            assertEquals(adopted.photos[0].uri, adopted.photos[1].uri)
            assertNotEquals(adopted.photos[0].uri, adopted.photos[2].uri)
            assertArrayEquals(redBytes, read(Uri.parse(adopted.photos[0].uri)))
            assertArrayEquals(blueBytes, read(Uri.parse(adopted.photos[2].uri)))
            assertArrayEquals(expectedPixels, pixels(adopted))
            assertEquals(1, (batches() - beforeBatches).size)
            val originalUri = Uri.parse(adopted.photos.first().uri)
            assertTrue(EmbeddedCollageFile.requireSource(context, originalUri))
            assertNull(NativeWorkFiles(context).derivativeSha(originalUri))
            assertThrows(NativeWorkUnavailable::class.java) {
                EmbeddedCollageFile.requireSource(context, originalUri.buildUpon().appendQueryParameter("edit", "1").build())
            }

            physicalOption("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            rule.onNodeWithText("Save", substring = false).assertIsDisplayed().performTouchInput { click(center) }
            rule.waitUntil(15_000) { CollageStore.load(context, name) == adopted }
            val reopened = Picker()
            current = CollageDocument()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(CollageDocument(), reopened) } }
            physicalOption("Open project…")
            rule.onNodeWithText(name).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            rule.onNodeWithText("Open", substring = false).assertIsDisplayed().performTouchInput { click(center) }
            waitFor("Saved collage opened")
            assertEquals(adopted, current)
            assertArrayEquals(expectedPixels, pixels(current))
            assertArrayEquals(encoded, read(archive))
        } finally {
            CollageStore.delete(context, name)
            media.forEach { resolver.delete(it, null, null) }
            (batches() - beforeBatches).forEach { java.io.File(folder, it).deleteRecursively() }
        }
    }

    @Test fun embeddedPackageReopensMissingCustomArtworkWithoutAlteringTheVisibleStickerLibrary() {
        val beforeFolders = java.io.File(context.filesDir, "collage-package-sources-v1").list()?.toSet().orEmpty()
        val media = mutableListOf<Uri>()
        val token = UUID.randomUUID().toString()
        val packageFolder = java.io.File(context.filesDir, "collage-package-sources-v1")
        val savedOriginal = java.io.File(context.cacheDir, "$token-art-original")
        var localOriginal: java.io.File? = null
        var originallyAvailable = false
        fun publish(collection: Uri, label: String, mime: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$token-$label")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun raster(sticker: Boolean): ByteArray {
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(if (sticker) Color.TRANSPARENT else Color.BLUE)
                if (sticker) for (y in 11 until 55) for (x in 13 until 54) {
                    image.setPixel(x, y, if (x > 24 && y > 24) Color.MAGENTA else Color.YELLOW)
                }
                return java.io.ByteArrayOutputStream().also {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
            } finally {
                image.recycle()
            }
        }
        fun pixels(document: CollageDocument): IntArray = kotlinx.coroutines.runBlocking {
            CollageSourceSnapshots(context).use { sources ->
                val bitmap = sources.render(document, 160, 160, preview = false) {}
                try {
                    IntArray(160 * 160).also { bitmap.getPixels(it, 0, 160, 0, 0, 160, 160) }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        try {
            val originBytes = raster(false)
            val artBytes = raster(true)
            val photo = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "photo.png", "image/png", originBytes)
            val artUri = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "art.png", "image/png", artBytes)
            val archive = publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "art.gzcollagepack",
                LinkedCollageFile.MIME, ByteArray(0))
            val store = RegularCustomStickerStore(context)
            val visibleBefore = store.list()
            val art = store.prepare(artUri) {}.use { prepared ->
                val file = java.io.File(context.filesDir, "regular-custom-stickers-v1/" + prepared.choice.sha256 + ".art")
                originallyAvailable = file.isFile
                localOriginal = file
                store.retain(prepared) {}
                prepared.choice
            }
            val placement = StickerOverlay(UUID.randomUUID(), art.ref, art.sha256, width = .5f, height = .5f)
            val recipe = CollageDocument(photos = listOf(CollagePhoto(photo.toString(),
                EditDocument(creative = CreativeDocument(stickers = listOf(placement))), id = "embeds-art")))
            val expected = pixels(recipe)
            assertEquals(Color.MAGENTA, expected[80 * 160 + 80])
            assertEquals(Color.BLUE, expected[25 * 160 + 25])
            val picker = Picker()
            val mounted = mutableStateOf(recipe.copy(photos = recipe.photos.map { it.copy(edits = EditDocument()) }))
            current = mounted.value
            rule.setContent { mount(mounted, picker) }

            rule.onNodeWithText("Options").assertIsDisplayed().performTouchInput { click(center) }
            val linked = rule.onNodeWithTag("workspace-command-export_alternate")
            val heldLinkedSave = requireNotNull(linked.performScrollTo().assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            rule.runOnIdle {
                mounted.value = recipe
                current = recipe
            }
            val customStickerReason = "Custom stickers require Save collage with originals…"
            linked.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                .assert(hasText(customStickerReason, substring = false))
                .performTouchInput { click(center) }
            linked.assertIsDisplayed().assertIsNotEnabled()
            assertEquals(0, picker.exportCount)

            rule.runOnIdle { assertTrue(heldLinkedSave()) }
            linked.assertDoesNotExist()
            waitFor(customStickerReason)
            assertEquals(0, picker.exportCount)
            assertEquals(recipe, current)
            assertArrayEquals(originBytes, requireNotNull(resolver.openInputStream(photo)).use { it.readBytes() })

            physicalOption("Save collage with originals…")
            rule.waitUntil(30_000) { picker.exportCount == 1 }
            val alias = photo.buildUpon().appendQueryParameter("fixture-alias", "1").build()
            requireNotNull(resolver.openOutputStream(photo, "wt")).use { }
            try {
                rule.runOnIdle { picker.deliver(alias) }
                waitFor("The destination matches an original source file.")
                assertTrue(requireNotNull(resolver.openInputStream(photo)).use { it.readBytes() }.isEmpty())
            } finally {
                requireNotNull(resolver.openOutputStream(photo, "wt")).use { it.write(originBytes) }
            }
            physicalOption("Save collage with originals…")
            rule.waitUntil(30_000) { picker.exportCount == 2 }
            rule.runOnIdle { picker.deliver(archive) }
            waitFor("Collage package saved")
            val encoded = requireNotNull(resolver.openInputStream(archive)).use { it.readBytes() }
            java.io.DataInputStream(encoded.inputStream()).use { input ->
                val magic = "GZCOLLAGE-EMBEDDED-2\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, ByteArray(magic.size).also(input::readFully))
                val recipeBytes = ByteArray(input.readInt()).also(input::readFully)
                assertFalse(recipeBytes.toString(Charsets.UTF_8).contains(photo.toString()))
                assertFalse(recipeBytes.toString(Charsets.UTF_8).contains(artUri.toString()))
                assertEquals(artBytes.size.toLong(), input.readLong())
                assertArrayEquals(originBytes, ByteArray(originBytes.size).also(input::readFully))
                assertArrayEquals(artBytes, ByteArray(artBytes.size).also(input::readFully))
                assertEquals(-1, input.read())
            }

            val file = requireNotNull(localOriginal)
            java.nio.file.Files.move(file.toPath(), savedOriginal.toPath())
            assertTrue(EmbeddedCollageFile.packagedArtworkCandidates(context, art.sha256).isEmpty())
            val damaged = artBytes.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            file.writeBytes(damaged)
            val restored = Picker()
            current = CollageDocument()
            rule.activityRule.scenario.recreate()
            rule.activityRule.scenario.onActivity { it.setContent { mount(CollageDocument(), restored) } }
            physicalOption("Open project…")
            rule.onNodeWithText("Portable files restore the layout and applied edits. Undo starts with new edits.",
                substring = false).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Open collage with originals…").performScrollTo().assertIsDisplayed()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { restored.importCount == 1 }
            rule.runOnIdle { restored.deliver(archive) }
            waitFor("Collage package opened")
            rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
            rule.onNodeWithContentDescription("Redo").assertIsNotEnabled()
            assertEquals(recipe.layout, current.layout)
            val adopted = current.photos.single()
            assertEquals(listOf(placement), adopted.edits.creative.stickers)
            assertArrayEquals(originBytes, requireNotNull(resolver.openInputStream(Uri.parse(adopted.uri))).use {
                it.readBytes()
            })
            val owned = EmbeddedCollageFile.packagedArtworkCandidates(context, art.sha256).single()
            assertArrayEquals(artBytes, owned.readBytes())
            assertArrayEquals(artBytes, store.portable(art.sha256) {}.source().use { it.readBytes() })
            // Preview and export above exercise full-size artwork only. This separate cache key
            // forces a decode after the damaged local file has already been mounted.
            val thumb = store.bitmap(art.ref, art.sha256, thumbnail = true) {}
            assertEquals(Color.MAGENTA, thumb.getPixel(thumb.width / 2, thumb.height / 2))
            assertEquals(Color.TRANSPARENT, thumb.getPixel(0, 0))
            assertArrayEquals(expected, pixels(current))
            assertEquals(visibleBefore, store.list())
            assertArrayEquals(damaged, file.readBytes())
        } finally {
            val file = localOriginal
            if (savedOriginal.isFile && file != null && originallyAvailable) {
                java.nio.file.Files.move(savedOriginal.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } else {
                savedOriginal.delete()
                if (!originallyAvailable) file?.delete()
            }
            media.forEach { resolver.delete(it, null, null) }
            (packageFolder.list()?.toSet().orEmpty() - beforeFolders).forEach {
                java.io.File(packageFolder, it).deleteRecursively()
            }
        }
    }

    private fun physicalOption(label: String) {
        rule.onNodeWithText("Options").assertIsDisplayed().performTouchInput { click(center) }
        rule.onNodeWithText(label).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        rule.onNodeWithText("Options").performClick()
        rule.onNodeWithText(label).performClick()
    }

    private fun waitFor(text: String) {
        rule.waitUntil(30_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Composable private fun mount(initial: CollageDocument, picker: Picker) {
        mount(remember { mutableStateOf(initial) }, picker)
    }

    @Composable private fun mount(document: MutableState<CollageDocument>, picker: Picker) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
            MaterialTheme {
                CollageWorkspaceScreen(document.value,
                    onDocument = { document.value = it; current = it },
                    onBack = {})
            }
        }
    }

    private class Picker : ActivityResultRegistryOwner {
        @Volatile var importCount = 0
        @Volatile var exportCount = 0
        @Volatile var sourceCount = 0
        private var code: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(code == null)
                code = requestCode
                when (contract) {
                    is ActivityResultContracts.CreateDocument -> exportCount++
                    is ActivityResultContracts.OpenDocument -> {
                        val types = input as Array<*>
                        if (types.single() == "image/*") sourceCount++ else importCount++
                    }
                    else -> error("Unexpected linked collage picker.")
                }
            }
        }

        fun deliver(uri: Uri) {
            val pending = requireNotNull(code)
            code = null
            activityResultRegistry.dispatchResult(pending, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
