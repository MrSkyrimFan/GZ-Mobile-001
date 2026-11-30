package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EmbeddedGifFile
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSourceMetadata
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifVideoClip
import com.greenezone.gzphotoeditor.editor.GifVideoFingerprint
import com.greenezone.gzphotoeditor.editor.GifVideoMath
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.VideoGifSource
import com.greenezone.gzphotoeditor.ui.GifMakerScreen
import com.greenezone.gzphotoeditor.ui.VideoGifScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class AndroidEmbeddedGifProjectTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val resolver get() = context.contentResolver

    @Suppress("DEPRECATION")
    @Test fun photoPackageOpensFromTheEmptyWorkspaceAndReexportsAfterRemovingItsExternalOriginals() {
        val phase = InstrumentationRegistry.getArguments().getString("embeddedGifProcessPhase")
        require(phase == null || phase == "seed" || phase == "reopen")
        if (phase == "reopen") {
            reopenAfterExternalStop()
            return
        }
        var keepForReopen = false
        val owned = mutableListOf<Uri>()
        val name = "Packed GIF " + UUID.randomUUID().toString().take(8)
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        var managed = emptyList<Uri>()
        try {
            val redBytes = raster(Color.RED)
            val blueBytes = raster(Color.BLUE)
            val red = media(owned, "red.png", "image/png", redBytes)
            val blue = media(owned, "blue.png", "image/png", blueBytes)
            val archive = media(owned, "photos.gzgifpack", EmbeddedGifFile.MIME)
            val bad = media(owned, "damaged.gzgifpack", EmbeddedGifFile.MIME)
            val output = media(owned, "packed-output.gif", "image/gif")
            val ids = List(3) { UUID.randomUUID().toString() }
            val initial = GifDocument(frames = listOf(red, blue, red).map(Uri::toString),
                photoTrack = GifPhotoTrack(listOf(GifPhotoFrame(ids[0], red.toString(), 230),
                    GifPhotoFrame(ids[1], blue.toString(), 420), GifPhotoFrame(ids[2], red.toString(), 610))),
                photoDirection = GifPhotoDirection.REVERSE_PING_PONG, photoSpeedPercent = 200)
            val document = mutableStateOf(initial)
            val picker = Picker()
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            if (document.value.frames.isNotEmpty() && document.value.video == null) {
                                GifMakerScreen(document.value, { document.value = it }, {}, {})
                            } else {
                                VideoGifScreen(document.value, { document.value = it }, {}, {},
                                    { photos -> document.value = photos })
                            }
                        }
                    }
                }
            }
            option("Save GIF project with originals…")
            deliver(picker, 1, red)
            await("GIF package could not be saved")
            assertArrayEquals(redBytes, bytes(red))
            tap("Choose another destination")
            deliver(picker, 2, archive)
            await("GIF package saved")
            val packed = bytes(archive)
            assertTrue(packed.isNotEmpty())
            assertFalse(packed.toString(Charsets.UTF_8).contains(red.toString()))
            assertFalse(packed.toString(Charsets.UTF_8).contains(blue.toString()))
            assertArrayEquals(blueBytes, bytes(blue))
            val damaged = packed.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            requireNotNull(resolver.openOutputStream(bad, "wt")).use { it.write(damaged) }

            option("Open GIF package…")
            deliver(picker, 3, bad)
            await("The GIF package or its originals could not be verified.", substring = true)
            rule.runOnIdle { assertEquals(initial, document.value) }

            removeFixtureOriginal(owned, red)
            removeFixtureOriginal(owned, blue)
            Log.i("GzGifPackageProcess", "external originals removed; opening the package through video workspace routing")
            rule.runOnIdle { document.value = GifDocument(); epoch.intValue++ }
            option("Open GIF package…")
            deliver(picker, 4, archive)
            rule.waitUntil(45_000) { document.value.photoTrack?.frames?.map { it.id } == ids }
            val adopted = rule.runOnIdle { document.value }
            Log.i("GzGifPackageProcess", "received photo route with frame count=" + adopted.frames.size)
            managed = adopted.frames.map(Uri::parse).distinct()
            assertEquals(2, managed.size)
            assertTrue(managed.all { it.authority == context.packageName + ".nativework" })
            assertEquals(listOf(230, 420, 610), adopted.photoTrack?.frames?.map { it.holdMs })
            assertEquals(adopted.frames[0], adopted.frames[2])
            assertArrayEquals(redBytes, bytes(managed[0]))
            assertArrayEquals(blueBytes, bytes(managed[1]))
            assertEquals(initial.photoDirection, adopted.photoDirection)
            assertEquals(initial.photoSpeedPercent, adopted.photoSpeedPercent)
            assertTrue(adopted.photoTrack?.frames?.all { it.sourceIdentity != null } == true)
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            tap("Save")
            rule.waitUntil(25_000) { GifStore.loadNamed(context, name)?.content == adopted }
            rule.runOnIdle { document.value = GifDocument(); epoch.intValue++ }
            option("Open project…")
            await(name)
            tap(name)
            rule.waitUntil(25_000) { document.value == adopted }
            option("Export GIF…")
            deliver(picker, 5, output)
            await("GIF exported · 4 frames · no watermark")
            val exported = bytes(output)
            verifyOutput(exported, output)
            assertArrayEquals(packed, bytes(archive))
            if (phase == "seed") {
                val receipt = processReceipt()
                check(!receipt.exists())
                val record = JSONObject().put("pid", Process.myPid()).put("name", name)
                    .put("native", NativeWorkFiles.digest(GifStore.encode(adopted).toByteArray(Charsets.UTF_8)))
                    .put("red", NativeWorkFiles.digest(redBytes)).put("blue", NativeWorkFiles.digest(blueBytes))
                    .put("output", NativeWorkFiles.digest(exported))
                FileOutputStream(receipt).use { sink ->
                    sink.write(record.toString().toByteArray(Charsets.UTF_8))
                    sink.fd.sync()
                }
                NativeWorkFiles.syncDirectory(context.filesDir)
                keepForReopen = true
                Log.i("GzGifPackageProcess", "seed pid=" + Process.myPid() + " saved=" + record.getString("native"))
            }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            if (!keepForReopen) {
                GifStore.loadNamed(context, name)?.project?.let { GifStore.deleteNamed(context, it) }
                releaseManaged(managed)
            }
            owned.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun videoPackageReopensInVideoWorkspaceAndExportsAfterExternalOriginalRemoval() {
        openPackagedVideo("gif_sample_2sec_h264.mp4") { clip, output, digest ->
            assertEquals(digest, NativeWorkFiles.digest(bytes(Uri.parse(clip.uri))))
            assertEquals((0 until 16).map { it * 125L }, clip.sourceTimesMs)
            val metadata = GifSourceMetadata.read(output.inputStream(), clip.uri)
            assertEquals(32 to 24, metadata.width to metadata.height)
            assertEquals(List(16) { if (it % 2 == 0) 120 else 130 }, GifVideoMath.frameDelaysMs(metadata))
            assertEquals(2_000L, metadata.durationMs)
            assertEquals(-1, metadata.loopCount)
            val movie = requireNotNull(Movie.decodeStream(output.inputStream()))
            val decoded = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
            val original = MediaMetadataRetriever()
            try {
                original.setDataSource(context, Uri.parse(clip.uri))
                var decodedFrames = 0
                for ((index, moment) in listOf(0 to 1_875_000L, 15 to 0L)) {
                    val time = metadata.sourceTimesMs[index].toInt() + 45
                    movie.setTime(time)
                    decoded.eraseColor(Color.TRANSPARENT)
                    movie.draw(Canvas(decoded), 0f, 0f)
                    val expected = requireNotNull(original.getFrameAtTime(moment, MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        assertEquals(32 to 24, expected.width to expected.height)
                        var error = 0L
                        for (y in 0 until 24) for (x in 0 until 32) {
                            val actual = decoded.getPixel(x, y)
                            val witness = expected.getPixel(x, y)
                            for (shift in 0..16 step 8) {
                                error += kotlin.math.abs((actual ushr shift and 255) - (witness ushr shift and 255))
                            }
                        }
                        assertTrue("Packaged video color diverged at output frame " + index,
                            error < 32 * 24 * 3 * 12)
                        decodedFrames++
                    } finally { expected.recycle() }
                }
                assertEquals(2, decodedFrames)
            } finally {
                original.release()
                decoded.recycle()
            }
        }
    }

    @Test fun animatedGifPackageReopensInVideoWorkspaceAndRetainsReverseTimingAndColors() {
        openPackagedVideo("gif_source_timing.gif") { clip, output, digest ->
            assertEquals(digest, NativeWorkFiles.digest(bytes(Uri.parse(clip.uri))))
            val metadata = GifSourceMetadata.read(output.inputStream(), clip.uri)
            assertEquals(18 to 12, metadata.width to metadata.height)
            assertEquals(listOf(310, 130, 70), GifVideoMath.frameDelaysMs(metadata))
            assertEquals(510L, metadata.durationMs)
            assertEquals(2, metadata.loopCount)
            val movie = requireNotNull(Movie.decodeStream(output.inputStream()))
            val decoded = Bitmap.createBitmap(18, 12, Bitmap.Config.ARGB_8888)
            try {
                for ((time, x, color) in listOf(Triple(35, 12, Color.rgb(29, 163, 137)),
                    Triple(360, 7, Color.rgb(181, 91, 39)), Triple(475, 2, Color.rgb(71, 103, 141)))) {
                    decoded.eraseColor(Color.TRANSPARENT)
                    movie.setTime(time)
                    movie.draw(Canvas(decoded), 0f, 0f)
                    assertEquals("Independent decoded color at " + time, color, decoded.getPixel(x, 5))
                }
            } finally { decoded.recycle() }
        }
    }

    private fun openPackagedVideo(
        asset: String, verify: (GifVideoClip, ByteArray, String) -> Unit
    ) {
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val name = "Packed video " + UUID.randomUUID().toString().take(8)
        var managed = emptyList<Uri>()
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val directory = Files.createTempDirectory(providerRoot.toPath(), "gz-embedded-gif-").toFile()
        fun fixtureDocument(fileName: String): Uri {
            val file = File(directory, fileName)
            check(file.createNewFile())
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
        }
        val cleanup = Closeable {
            Closeable { check(directory.deleteRecursively()) }.use {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
                GifStore.loadNamed(context, name)?.project?.let { GifStore.deleteNamed(context, it) }
                releaseManaged(managed)
            }
        }
        cleanup.use {
            val original = instrument.context.assets.open(asset).use { it.readBytes() }
            val originalDigest = NativeWorkFiles.digest(original)
            val external = fixtureDocument(asset)
            requireNotNull(resolver.openOutputStream(external, "wt")).use { it.write(original) }
            val source = VideoGifSource.document(context, external)
            val clip = requireNotNull(source.video).copy(reverse = true,
                fingerprint = GifVideoFingerprint(originalDigest, original.size.toLong()))
            val authored = source.copy(video = clip)
            val archive = fixtureDocument("saved-video.gzgifpack")
            val target = fixtureDocument("saved-from-package.gif")
            assertEquals(3, setOf(external, archive, target).size)
            val picker = Picker()
            val document = mutableStateOf(authored)
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            VideoGifScreen(document.value, { document.value = it }, {}, {},
                                { error("An embedded video or GIF must stay in its video workspace") })
                        }
                    }
                }
            }
            option("Save GIF project with originals…")
            deliver(picker, 1, archive)
            await("GIF package saved")
            val exactArchive = bytes(archive)
            assertTrue(exactArchive.isNotEmpty())
            assertFalse(exactArchive.toString(Charsets.UTF_8).contains(external.toString()))
            assertArrayEquals(original, bytes(external))
            assertEquals(1, resolver.delete(external, null, null))
            assertFixtureOriginalUnavailable(external)
            rule.runOnIdle { document.value = GifDocument(); epoch.intValue++ }
            option("Open GIF package…")
            deliver(picker, 2, archive)
            await("GIF package opened")
            val adopted = rule.runOnIdle { document.value }
            val restored = requireNotNull(adopted.video)
            val restoredUri = Uri.parse(restored.uri)
            managed = listOf(restoredUri)
            assertNotEquals(external, restoredUri)
            assertEquals(context.packageName + ".nativework", restoredUri.authority)
            assertEquals(authored.copy(video = clip.copy(uri = restored.uri)), adopted)
            assertArrayEquals(original, bytes(restoredUri))
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextInput(name)
            tap("Save")
            rule.waitUntil(25_000) { GifStore.loadNamed(context, name)?.content == adopted }
            rule.runOnIdle { document.value = GifDocument(); epoch.intValue++ }
            option("Open project…")
            await(name)
            tap(name)
            rule.waitUntil(25_000) { document.value == adopted }
            option("Export GIF…")
            deliver(picker, 3, target)
            await("GIF saved")
            verify(restored, bytes(target), originalDigest)
            assertArrayEquals(exactArchive, bytes(archive))
            assertArrayEquals(original, bytes(restoredUri))
        }
    }

    @Test fun thePackagePreservesActualVideoAndAnimationOriginalsAndRejectsExtraOrChangedBytes() {
        val owned = mutableListOf<Uri>()
        try {
            for ((asset, mime) in listOf("gif_sample_2sec_h264.mp4" to "video/mp4",
                "gif_source_timing.gif" to "image/gif")) {
                val original = instrument.context.assets.open(asset).use { it.readBytes() }
                val uri = media(owned, asset, mime, original)
                val clip = VideoGifSource.inspect(context, uri).copy(reverse = true,
                    fingerprint = GifVideoFingerprint(NativeWorkFiles.digest(original), original.size.toLong()))
                val authored = GifDocument(video = clip, forever = false, repeatCount = 3)
                val destination = media(owned, "portable.gzgifpack", EmbeddedGifFile.MIME)
                val archive = EmbeddedGifFile.create(context, authored) {}.use { stage ->
                    stage.write(context, destination) {}
                    bytes(destination)
                }
                assertFalse(archive.toString(Charsets.UTF_8).contains(uri.toString()))
                assertArrayEquals(original, bytes(uri))
                val invalid = archive.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
                assertThrows(IOException::class.java) { EmbeddedGifFile.open(context, invalid.inputStream()) {} }
                assertThrows(IOException::class.java) {
                    EmbeddedGifFile.open(context, (archive + 0.toByte()).inputStream()) {}
                }
                removeFixtureOriginal(owned, uri)
                EmbeddedGifFile.open(context, archive.inputStream()) {}.use { stage ->
                    val restored = stage.publish(context) {}
                    try {
                        val media = Uri.parse(requireNotNull(restored.document.video).uri)
                        assertEquals(authored.copy(video = clip.copy(uri = media.toString())), restored.document)
                        assertArrayEquals(original, bytes(media))
                        val inspected = VideoGifSource.inspect(context, media)
                        assertEquals(clip.sourceTimesMs, inspected.sourceTimesMs)
                        assertEquals(clip.isGif, inspected.isGif)
                    } finally { restored.discardUnadopted() }
                }
            }
        } finally { owned.forEach { resolver.delete(it, null, null) } }
    }

    private fun reopenAfterExternalStop() {
        val receipt = processReceipt()
        check(NativeWorkFiles.regular(receipt) && receipt.length() in 1..4096L)
        val record = JSONObject(receipt.readText())
        val name = record.getString("name")
        check(name.matches(Regex("Packed GIF [0-9a-f]{8}")))
        assertNotEquals(record.getInt("pid"), Process.myPid())
        val owned = mutableListOf<Uri>()
        val mounted = mutableStateOf(true)
        val document = mutableStateOf(GifDocument())
        val picker = Picker()
        var managed = emptyList<Uri>()
        try {
            val output = media(owned, "cold.gif", "image/gif")
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme {
                        if (document.value.frames.isNotEmpty() && document.value.video == null) {
                            GifMakerScreen(document.value, { document.value = it }, {}, {})
                        } else {
                            VideoGifScreen(document.value, { document.value = it }, {}, {},
                                    { photos -> document.value = photos })
                        }
                    }
                }
            }
            option("Open project…")
            await(name)
            tap(name)
            rule.waitUntil(25_000) { document.value.frames.size == 3 }
            val reopened = rule.runOnIdle { document.value }
            assertEquals(record.getString("native"),
                NativeWorkFiles.digest(GifStore.encode(reopened).toByteArray(Charsets.UTF_8)))
            managed = reopened.frames.map(Uri::parse).distinct()
            assertEquals(2, managed.size)
            assertEquals(record.getString("red"), NativeWorkFiles.digest(bytes(managed[0])))
            assertEquals(record.getString("blue"), NativeWorkFiles.digest(bytes(managed[1])))
            option("Export GIF…")
            deliver(picker, 1, output)
            await("GIF exported · 4 frames · no watermark")
            val exported = bytes(output)
            verifyOutput(exported, output)
            assertEquals(record.getString("output"), NativeWorkFiles.digest(exported))
            Log.i("GzGifPackageProcess", "reopen pid=" + Process.myPid() + " oldPid=" + record.getInt("pid") +
                " saved=" + record.getString("native"))
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            GifStore.loadNamed(context, name)?.project?.let { GifStore.deleteNamed(context, it) }
            releaseManaged(managed)
            owned.forEach { resolver.delete(it, null, null) }
            receipt.delete()
        }
    }

    private fun processReceipt() = File(context.filesDir, "gif-embedded-process-fixture.json")

    @Suppress("DEPRECATION")
    private fun verifyOutput(exported: ByteArray, output: Uri) {
        val timing = GifSourceMetadata.read(exported.inputStream(), output.toString())
        assertEquals(listOf(310, 210, 110, 210), GifVideoMath.frameDelaysMs(timing))
        val movie = requireNotNull(Movie.decodeStream(exported.inputStream()))
        val frame = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        try {
            assertEquals(480, movie.width())
            assertEquals(480, movie.height())
            for ((time, color) in listOf(150 to Color.RED, 410 to Color.BLUE, 560 to Color.RED, 720 to Color.BLUE)) {
                frame.eraseColor(Color.TRANSPARENT)
                movie.setTime(time)
                movie.draw(Canvas(frame), 0f, 0f)
                assertEquals("Decoded center at " + time, color, frame.getPixel(240, 240))
            }
        } finally { frame.recycle() }
    }

    private fun releaseManaged(uris: List<Uri>) {
        val keys = uris.map { it.pathSegments }.map { segments ->
            check(segments.size == 3 && segments.first() == "gif-package-sources")
            UUID.fromString(segments[1]).toString()
        }.distinct()
        for (id in keys) {
            val folder = File(context.filesDir, "gif-package-sources-v1/" + id)
            folder.listFiles()?.forEach { file ->
                check(file.name.matches(Regex("source-[1-9][0-9]*\\.(img|gif|video)")))
                assertTrue(file.delete())
            }
            assertTrue(folder.delete())
        }
    }

    private fun removeFixtureOriginal(owned: MutableList<Uri>, uri: Uri) {
        assertEquals(1, resolver.delete(uri, null, null))
        assertTrue(owned.remove(uri))
        assertFixtureOriginalUnavailable(uri)
    }

    private fun assertFixtureOriginalUnavailable(uri: Uri) {
        val readable = try {
            resolver.openInputStream(uri)?.use { it.read() != -1 } ?: false
        } catch (_: java.io.FileNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        assertFalse("The deleted fixture original must be unavailable", readable)
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun raster(color: Int): ByteArray {
        val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
    }

    private fun media(owned: MutableList<Uri>, name: String, mime: String, bytes: ByteArray = byteArrayOf()): Uri {
        val table = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val record = requireNotNull(resolver.insert(table, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, UUID.randomUUID().toString() + "-" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += record
        requireNotNull(resolver.openOutputStream(record, "wt")).use { it.write(bytes) }
        assertEquals(1, resolver.update(record,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
        return record
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").assertIsDisplayed().performTouchInput { click(center) }
        rule.onNodeWithText(label, substring = false).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun tap(label: String) {
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun await(label: String, substring: Boolean = false) {
        rule.waitUntil(35_000) {
            rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun deliver(picker: Picker, launches: Int, uri: Uri) {
        rule.waitUntil(60_000) { picker.launches == launches }
        rule.runOnIdle { picker.deliver(uri) }
    }

    private class Picker : ActivityResultRegistryOwner {
        @Volatile var launches = 0
        private var code: Int? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(code == null)
                when (contract) {
                    is ActivityResultContracts.OpenDocument ->
                        assertEquals(listOf(EmbeddedGifFile.MIME), (input as Array<*>).toList())
                    is ActivityResultContracts.CreateDocument -> assertTrue((input as String).endsWith(".gzgifpack"))
                    is ActivityResultContracts.StartActivityForResult ->
                        assertEquals("image/gif", (input as Intent).type)
                    else -> error("Unexpected GIF package picker")
                }
                code = requestCode
                launches++
            }
        }

        fun deliver(uri: Uri) {
            val request = requireNotNull(code)
            code = null
            activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
