package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Movie
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GifCaptionTone
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoPixelPins
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.GifTimedCaption
import com.greenezone.gzphotoeditor.editor.GifTimedCaptions
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.ui.GifMakerScreenContent
import com.greenezone.gzphotoeditor.ui.GifWorkspaceSession
import com.greenezone.gzphotoeditor.ui.PendingGifRecipe
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A mutable provider cannot publish different decoded originals for one repeated photo. */
@RunWith(AndroidJUnit4::class)
class GifPhotoSourceExportTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Volatile private var current = GifDocument()
    @Volatile private var retained = GifWorkspaceSession()

    @Test fun legacyRepeatedSourceRetriesSafely() = verifyChangedSource(SourceCase.LEGACY)

    @Test fun mixedIdentityCaptionedSourceRetriesSafely() {
        verifyDecodedPrecisionAndOwnership()
        verifyChangedSource(SourceCase.MIXED)
    }

    @Test fun pingPongSourceRetriesSafely() = verifyChangedSource(SourceCase.PING_PONG)

    private enum class SourceCase { LEGACY, MIXED, PING_PONG }

    @Suppress("DEPRECATION")
    private fun verifyChangedSource(case: SourceCase) {
        val folder = Files.createTempDirectory(target.cacheDir.toPath(), "gif-source-export-").toFile()
        val files = File(folder, "files").apply { check(mkdirs()) }
        val cache = File(folder, "cache").apply { check(mkdirs()) }
        val backing = listOf("red" to Color.RED, "green" to Color.GREEN, "blue" to Color.BLUE)
            .associate { (name, color) ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                val payload = try {
                    bitmap.eraseColor(color)
                    java.io.ByteArrayOutputStream().also {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }.toByteArray()
                } finally { bitmap.recycle() }
                File(folder, "$name.png").apply { writeBytes(payload) } to payload
            }
        val red = backing.keys.single { it.name == "red.png" }
        val green = backing.keys.single { it.name == "green.png" }
        val blue = backing.keys.single { it.name == "blue.png" }
        val sentinel = byteArrayOf(19, 39, 59, 79)
        val output = File(folder, "output.gif").apply { writeBytes(sentinel) }
        val providerAuthority = "gz.fixture." + UUID.randomUUID().toString().replace("-", "")
        val provider = ChangingPhotoProvider(providerAuthority, mapOf("A" to red, "B" to green, "C" to blue), output)
        provider.attachInfo(target, ProviderInfo().apply {
            authority = providerAuthority
            exported = false
            grantUriPermissions = true
        })
        val wrapped = ContentResolver.wrap(provider)
        val storage = object : ContextWrapper(rule.activity) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getContentResolver(): ContentResolver = wrapped
            override fun getApplicationContext(): Context = this
        }
        val picker = ExportPicker()
        val journal = PendingExportJournal(files)
        var bodyFailure: Throwable? = null
        var phase = "validate immutable sources"
        var expectedDocument: GifDocument? = null
        try {
            val decodedColors = mutableSetOf<Int>()
            backing.forEach { (file, payload) ->
                val expectedColor = when (file) {
                    red -> Color.RED
                    green -> Color.GREEN
                    else -> Color.BLUE
                }
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(payload, 0, payload.size))
                try {
                    assertEquals(32, decoded.width)
                    assertEquals(32, decoded.height)
                    val pixels = IntArray(32 * 32)
                    decoded.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                    assertTrue(file.name + " has distinct source pixels", pixels.all { it == expectedColor })
                    decodedColors += decoded.getPixel(0, 0)
                } finally { decoded.recycle() }
            }
            assertEquals(3, decodedColors.size)
            val paths = if (case == SourceCase.PING_PONG) listOf("A", "B", "C") else listOf("A", "B", "A")
            val uris = paths.map { provider.uri(it).toString() }
            val redBytes = backing.getValue(red)
            val redIdentity = ProMaskSourceRef(
                MessageDigest.getInstance("SHA-256").digest(redBytes).joinToString("") { "%02x".format(it) },
                redBytes.size.toLong(), ProPixelSize(32, 32))
            val track = if (case == SourceCase.LEGACY) null else GifPhotoTrack(uris.mapIndexed { index, uri ->
                GifPhotoFrame(UUID.randomUUID().toString(), uri, 200,
                    sourceIdentity = redIdentity.takeIf { case == SourceCase.MIXED && index == 0 })
            })
            // The two A occurrences legitimately have different final pixels. Source checks
            // must precede their captions, and must include the unverified occurrence too.
            val captions = if (case == SourceCase.MIXED) GifTimedCaptions(listOf(
                GifTimedCaption(UUID.randomUUID().toString(), "FIRST", 0, 20),
                GifTimedCaption(UUID.randomUUID().toString(), "AGAIN", 40, 60,
                    initialTone = GifCaptionTone.GOLD)
            )) else null
            val initial = GifDocument(frames = uris, delayMs = 200, size = GifSize.SMALL,
                forever = false, photoTrack = track,
                photoDirection = if (case == SourceCase.PING_PONG) GifPhotoDirection.PING_PONG
                    else GifPhotoDirection.FORWARD,
                timedCaptions = captions)
            expectedDocument = initial
            val seedName = "Source " + case.name.lowercase()
            val savedName = "Saved " + case.name.lowercase()
            assertTrue(GifStore.save(storage, seedName, initial))
            val seed = requireNotNull(GifStore.loadNamed(storage, seedName))
            assertEquals(initial, seed.content)
            current = GifDocument()
            retained = GifWorkspaceSession()
            rule.setContent {
                var document by remember { mutableStateOf(GifDocument()) }
                var session by remember { mutableStateOf(GifWorkspaceSession()) }
                CompositionLocalProvider(LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        GifMakerScreenContent(document, { document = it; current = it }, {}, {},
                            session, { session = it; retained = it })
                    }
                }
            }
            phase = "open named seed"
            openNamed(seedName, initial)
            awaitPreview(Color.RED)
            phase = "edit finite repeats"
            selectTool("Timing")
            rule.onNodeWithText("Repeat…", substring = false).performScrollTo().assertIsEnabled().performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("2")
            rule.onNodeWithText("Apply repeats", substring = false).assertIsEnabled().performClick()
            val edited = initial.copy(repeatCount = 2)
            expectedDocument = edited
            rule.waitUntil(15_000) { current == edited }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(initial, current) }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(edited, current) }
            phase = "save named copy"
            option("Save project as…")
            rule.onNode(hasSetTextAction()).performTextReplacement(savedName)
            rule.onNodeWithText("Save", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(20_000) {
                GifStore.loadNamed(storage, savedName)?.content == edited &&
                    retained.identity?.project?.name == savedName
            }
            val saved = requireNotNull(GifStore.loadNamed(storage, savedName))
            phase = "settle source preview"
            selectTool("Photos")
            rule.onNodeWithText("Photo 1", substring = false).performScrollTo().assertIsEnabled().performClick()
            awaitPreview(Color.RED)
            selectTool("Output colors")
            val previewAction = hasText("Preview encoded GIF", substring = false) and hasClickAction() and isEnabled()
            rule.onNode(previewAction).performScrollTo().assertIsEnabled()
            val owner = rule.runOnIdle { requireNotNull(retained.identity) }
            val history = rule.runOnIdle { retained.history }
            assertTrue(history.undo.isNotEmpty())

            fun assertCustody() {
                rule.runOnIdle {
                    assertEquals(edited, current)
                    assertEquals(owner, retained.identity)
                    assertEquals(history, retained.history)
                }
                assertEquals(seed, GifStore.loadNamed(storage, seedName))
                assertEquals(saved, GifStore.loadNamed(storage, savedName))
                backing.forEach { (file, payload) -> assertArrayEquals(file.name, payload, file.readBytes()) }
            }

            // Source/named previews have finished. Only opening the intervening source
            // arms the replacement returned for the later occurrence; no file is edited.
            val changedKey = if (case == SourceCase.PING_PONG) "B" else "A"
            val triggerKey = if (case == SourceCase.PING_PONG) "C" else "B"
            val replacement = if (case == SourceCase.PING_PONG) red else blue
            phase = "changed source refusal"
            provider.arm(changedKey, triggerKey, replacement)
            rule.onNode(previewAction).performClick()
            val changedMessage = "A photo changed while preparing this GIF. Try again after the source finishes changing."
            fun failureShown() = rule.onAllNodes(hasText(changedMessage, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
            fun previewShown() = rule.onAllNodesWithTag("staged-gif-encoded-preview")
                .fetchSemanticsNodes().isNotEmpty()
            rule.waitUntil(30_000) { failureShown() || previewShown() }
            assertTrue("A changed repeated original must fail before a completed preview is published", failureShown())
            rule.onNodeWithText("Resume export", substring = false).assertIsDisplayed()
            assertFalse(previewShown())
            val reads = provider.observedReads()
            val firstRead = changedKey + ":" + if (changedKey == "A") red.name else green.name
            val triggerRead = triggerKey + ":" + if (triggerKey == "B") green.name else blue.name
            val changedRead = changedKey + ":" + replacement.name
            assertTrue("The first occurrence preceded the intervening source: $reads",
                reads.indexOf(firstRead) >= 0 && reads.indexOf(firstRead) < reads.indexOf(triggerRead))
            assertTrue("The later occurrence used different decoded pixels: $reads",
                reads.indexOf(triggerRead) >= 0 && reads.indexOf(changedRead) > reads.indexOf(triggerRead))
            val failed = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertEquals(PendingExportPhase.RETRY, failed.phase)
            assertTrue(failed.reviewGifBeforeSaving)
            assertNull(failed.destination)
            assertEquals(owner.ownerId, failed.nativeOwnerId)
            val captured = requireNotNull(PendingGifRecipe.decode(failed.recipe))
            assertEquals(edited, captured.document)
            assertEquals(savedName, captured.savedName)
            assertEquals(saved.project, captured.savedProject)
            val stage = File(cache, "gz-gif-export/" + failed.stageKey + ".gif")
            assertFalse(stage.exists())
            assertFalse(File(stage.parentFile, failed.id + ".part").exists())
            assertEquals(0, picker.exportCount)
            assertEquals(0, provider.outputWrites)
            assertArrayEquals(sentinel, output.readBytes())
            assertCustody()

            // Real retry uses the captured recipe. The same immutable original now
            // remains available at every occurrence, including distinct caption treatments.
            phase = "stable retry"
            provider.stable()
            rule.onNodeWithText("Retry export", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(30_000) { previewShown() }
            val retry = requireNotNull(journal.read(ExportWorkspace.GIF))
            assertNotEquals(failed.id, retry.id)
            assertEquals(failed.stageKey, retry.stageKey)
            assertEquals(failed.recipe, retry.recipe)
            assertEquals(failed.nativeOwnerId, retry.nativeOwnerId)
            assertEquals(PendingExportPhase.PICKING, retry.phase)
            assertTrue(retry.reviewGifBeforeSaving)
            assertNull(retry.destination)
            assertEquals(0, picker.exportCount)
            assertEquals(0, provider.outputWrites)
            assertArrayEquals(sentinel, output.readBytes())
            assertTrue(stage.isFile)
            assertFalse(File(stage.parentFile, retry.id + ".part").exists())
            val stagedBytes = stage.readBytes()
            val colors = if (case == SourceCase.PING_PONG)
                listOf(Color.RED, Color.GREEN, Color.BLUE, Color.GREEN)
                else listOf(Color.RED, Color.GREEN, Color.RED)
            assertEquals(GifStructure(List(colors.size) { 20 }, 2), readGif(stagedBytes))
            assertAnimation(stagedBytes, colors, case == SourceCase.MIXED)
            assertCustody()
            phase = "copy actual output"
            rule.onNodeWithText("Save this GIF", substring = false).assertIsEnabled().performClick()
            rule.waitUntil(15_000) { picker.exportCount == 1 }
            assertArrayEquals(sentinel, output.readBytes())
            assertArrayEquals(stagedBytes, stage.readBytes())
            rule.runOnIdle { picker.deliver(provider.uri("output")) }
            rule.waitUntil(30_000) {
                journal.read(ExportWorkspace.GIF) == null && !stage.exists() && output.readBytes().startsWithGif()
            }
            assertTrue(provider.outputWrites > 0)
            assertArrayEquals(stagedBytes, output.readBytes())
            assertEquals(GifStructure(List(colors.size) { 20 }, 2), readGif(output.readBytes()))
            assertCustody()
            phase = "history after output"
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(initial, current) }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(edited, current) }
            assertEquals(seed, GifStore.loadNamed(storage, seedName))
            assertEquals(saved, GifStore.loadNamed(storage, savedName))
            backing.forEach { (file, payload) -> assertArrayEquals(payload, file.readBytes()) }
        } catch (failure: Throwable) {
            runCatching {
                val pending = journal.read(ExportWorkspace.GIF)
                val stageFiles = File(cache, "gz-gif-export").listFiles()?.map {
                    it.name + ":" + it.length()
                }?.sorted().orEmpty()
                "Source case=" + case + "; phase=" + phase +
                    "; journal=" + pending?.phase + "; currentMatches=" + (current == expectedDocument) +
                    "; reads=" + provider.observedReads() + "; pickers=" + picker.exportCount +
                    "; writes=" + provider.outputWrites + "; stageFiles=" + stageFiles
            }.onSuccess { failure.addSuppressed(AssertionError(it)) }
                .onFailure { failure.addSuppressed(it) }
            bodyFailure = failure
            throw failure
        } finally {
            provider.stable()
            try {
                rule.runOnUiThread {
                    rule.activityRule.scenario.onActivity { activity ->
                        activity.setContentView(android.widget.FrameLayout(activity))
                    }
                }
                check(folder.deleteRecursively())
            } catch (cleanupFailure: Throwable) {
                val primary = bodyFailure ?: throw cleanupFailure
                primary.addSuppressed(cleanupFailure)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun assertAnimation(bytes: ByteArray, colors: List<Int>, differentCaptions: Boolean) {
        val movie = requireNotNull(Movie.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(colors.size * 200, movie.duration())
        assertEquals(320, movie.width())
        assertEquals(320, movie.height())
        val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
        val decoded = mutableListOf<IntArray>()
        try {
            val canvas = Canvas(bitmap)
            colors.forEachIndexed { index, color ->
                bitmap.eraseColor(Color.TRANSPARENT)
                movie.setTime(index * 200 + 100)
                movie.draw(canvas, 0f, 0f)
                assertEquals("Source color at occurrence $index", color,
                    bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                if (!differentCaptions || index == 1) {
                    assertTrue("Uncaptioned occurrence $index keeps all source pixels", pixels.all { it == color })
                } else assertTrue("Caption is present at occurrence $index", pixels.any { it != color })
                decoded += pixels
            }
            if (differentCaptions) {
                assertFalse("Same original supports different per-occurrence captions",
                    decoded.first().contentEquals(decoded.last()))
            }
        } finally { bitmap.recycle() }
    }


    /** Precision checks are tiny native bitmap controls inside the existing mixed-case selector. */
    private fun verifyDecodedPrecisionAndOwnership() {
        verifyDecodedPrecision(Bitmap.Config.RGBA_F16, 0x3800, 0x3801)
        if (Build.VERSION.SDK_INT >= 33) {
            verifyDecodedPrecision(Bitmap.Config.RGBA_1010102, 512, 513)
        }
    }

    private fun verifyDecodedPrecision(config: Bitmap.Config, firstRed: Int, nextRed: Int) {
        fun create(red: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(1, 1, config, true, ColorSpace.get(ColorSpace.Named.SRGB))
            try {
                val raw = ByteBuffer.allocate(bitmap.byteCount).order(ByteOrder.nativeOrder())
                if (config == Bitmap.Config.RGBA_F16) {
                    raw.putShort(red.toShort())
                    raw.putShort(0)
                    raw.putShort(0)
                    raw.putShort(0x3c00.toShort())
                } else {
                    raw.putInt(0xc0000000.toInt() or red)
                }
                raw.rewind()
                bitmap.copyPixelsFromBuffer(raw)
                return requireNotNull(bitmap.copy(config, false))
            } finally { bitmap.recycle() }
        }
        fun bytes(bitmap: Bitmap): ByteArray =
            ByteBuffer.allocate(bitmap.byteCount).also { bitmap.copyPixelsToBuffer(it) }.array()

        val first = create(firstRed)
        val changed = create(nextRed)
        try {
            assertFalse(first.isMutable)
            assertFalse(changed.isMutable)
            assertEquals(config, first.config)
            assertEquals(config, changed.config)
            val firstBytes = bytes(first)
            val changedBytes = bytes(changed)
            val firstSpace = first.colorSpace
            val changedSpace = changed.colorSpace
            assertFalse(firstBytes.contentEquals(changedBytes))
            assertEquals("An 8-bit pixel comparison would miss this " + config + " change",
                first.getPixel(0, 0), changed.getPixel(0, 0))
            fun assertOriginals() {
                assertFalse(first.isRecycled)
                assertFalse(changed.isRecycled)
                assertEquals(firstSpace, first.colorSpace)
                assertEquals(changedSpace, changed.colorSpace)
                assertArrayEquals(firstBytes, bytes(first))
                assertArrayEquals(changedBytes, bytes(changed))
            }

            val locator = "content://gz.precision/repeated"
            val document = GifDocument(frames = listOf(locator, locator))
            val pins = GifPhotoPixelPins(document)
            pins.check(locator, first) {}
            assertOriginals()
            pins.check(locator, first) {}
            assertOriginals()
            try {
                pins.check(locator, changed) {}
                fail("Distinct decoded low bits must reject the repeated " + config + " source")
            } catch (failure: IOException) {
                assertEquals("A photo changed while preparing this GIF. Try again after the source finishes changing.",
                    failure.message)
            }
            assertOriginals()

            val canceledPins = GifPhotoPixelPins(document)
            val cancellation = CancellationException("fixture cancellation during pixel scan")
            var checks = 0
            try {
                canceledPins.check(locator, first) {
                    checks++
                    // Entry is check 1; check 2 runs inside the pixel scan after any temporary tag.
                    if (checks == 2) throw cancellation
                }
                fail("Cancellation must escape the decoded pixel scan")
            } catch (failure: CancellationException) {
                assertSame(cancellation, failure)
            }
            assertEquals(2, checks)
            assertOriginals()
        } finally {
            first.recycle()
            changed.recycle()
        }
    }

    /** ContentResolver.wrap exercises real descriptor/image-decoder behavior without a manifest provider. */
    private class ChangingPhotoProvider(
        private val authority: String,
        private val originals: Map<String, File>,
        private val output: File
    ) : ContentProvider() {
        private val lock = Any()
        private var changedKey: String? = null
        private var triggerKey: String? = null
        private var replacement: File? = null
        private var triggered = false
        private val reads = mutableListOf<String>()
        @Volatile var outputWrites = 0
            private set

        fun uri(key: String): Uri = Uri.parse("content://$authority/$key")

        fun arm(changed: String, trigger: String, alternate: File) = synchronized(lock) {
            changedKey = changed
            triggerKey = trigger
            replacement = alternate
            triggered = false
            reads.clear()
        }

        fun stable() = synchronized(lock) {
            changedKey = null
            triggerKey = null
            replacement = null
            triggered = false
        }

        fun observedReads(): List<String> = synchronized(lock) { reads.toList() }

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String =
            if (uri.lastPathSegment == "output") "image/gif" else "image/png"

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val key = requireNotNull(uri.lastPathSegment)
            val file = if (key == "output") output else originals[key] ?: throw FileNotFoundException(key)
            return MatrixCursor(columns).apply {
                addRow(columns.map { column -> when (column) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                } }.toTypedArray<Any?>())
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val key = requireNotNull(uri.lastPathSegment)
            val file = synchronized(lock) {
                if (key == "output") {
                    if (mode.contains('w')) outputWrites++
                    output
                } else {
                    check(mode == "r")
                    val original = originals[key] ?: throw FileNotFoundException(key)
                    val selected = if (key == changedKey && triggered) requireNotNull(replacement) else original
                    if (changedKey != null) {
                        reads += key + ":" + selected.name
                        if (key == triggerKey) triggered = true
                    }
                    selected
                }
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException()
    }

    private fun option(label: String) {
        val options = hasText("Options", substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(options).fetchSemanticsNodes().size == 1 }
        rule.onNode(options).performClick()
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        rule.onNode(action).performClick()
    }

    private fun selectTool(label: String) {
        // The same label also appears in the non-actionable Tools-bar summary.
        val action = hasText(label, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        rule.onNode(action).performScrollTo().performClick()
    }

    private fun openNamed(name: String, expected: GifDocument) {
        option("Open project…")
        val savedRow = hasText(name, substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(savedRow).fetchSemanticsNodes().size == 1 }
        rule.onNode(savedRow).performScrollTo().performClick()
        rule.waitUntil(20_000) { current == expected && retained.identity?.project?.name == name }
        val photos = hasText("Photos", substring = false) and hasClickAction() and isEnabled()
        rule.waitUntil(15_000) { rule.onAllNodes(photos).fetchSemanticsNodes().size == 1 }
    }

    private fun awaitPreview(color: Int) {
        val preview = rule.onNodeWithContentDescription("Animated GIF frame preview", substring = false)
        rule.waitUntil(20_000) {
            rule.onAllNodesWithContentDescription("Animated GIF frame preview", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        fun tapExposedCanvas() = preview.performTouchInput { click(Offset(width / 2f, height * .32f)) }
        tapExposedCanvas()
        rule.onNodeWithTag("workspace-options").assertDoesNotExist()
        try {
            rule.waitUntil(20_000) {
                val picture = preview.captureToImage().asAndroidBitmap()
                try { picture.getPixel(picture.width / 2, picture.height / 2) == color }
                finally { picture.recycle() }
            }
        } finally {
            tapExposedCanvas()
            rule.onNodeWithTag("workspace-options").assertIsDisplayed()
        }
    }

    private class ExportPicker : ActivityResultRegistryOwner {
        @Volatile private var exportCode: Int? = null
        @Volatile var exportCount: Int = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val intent = input as Intent
                check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/gif")
                exportCode = requestCode
                exportCount++
            }
        }
        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requireNotNull(exportCode),
                Activity.RESULT_OK, Intent().setData(uri)))
        }
    }

    private data class GifStructure(val delays: List<Int>, val repeats: Int?)

    private fun ByteArray.startsWithGif(): Boolean =
        size >= 13 && copyOfRange(0, 6).toString(Charsets.US_ASCII) == "GIF89a"

    /** Independent container check: parse the actual image controls and Netscape loop extension. */
    private fun readGif(bytes: ByteArray): GifStructure {
        assertTrue(bytes.startsWithGif())
        var offset = 13
        fun byte(): Int = bytes[offset++].toInt() and 255
        fun paletteSize(packed: Int): Int = if (packed and 0x80 == 0) 0 else 3 * (2 shl (packed and 7))
        fun skipBlocks() {
            while (true) {
                val count = byte()
                if (count == 0) return
                offset += count
            }
        }
        offset += paletteSize(bytes[10].toInt() and 255)
        var delay: Int? = null
        var repeats: Int? = null
        val delays = mutableListOf<Int>()
        while (true) when (byte()) {
            0x21 -> when (byte()) {
                0xF9 -> {
                    assertEquals(4, byte())
                    byte()
                    val low = byte()
                    delay = low or (byte() shl 8)
                    byte()
                    assertEquals(0, byte())
                }
                0xFF -> {
                    val length = byte()
                    val name = bytes.copyOfRange(offset, offset + length).toString(Charsets.US_ASCII)
                    offset += length
                    if (name == "NETSCAPE2.0") {
                        assertEquals(3, byte())
                        assertEquals(1, byte())
                        val low = byte()
                        repeats = low or (byte() shl 8)
                        assertEquals(0, byte())
                    } else skipBlocks()
                }
                else -> skipBlocks()
            }
            0x2C -> {
                offset += 8
                val localPalette = paletteSize(byte())
                offset += localPalette
                byte()
                skipBlocks()
                delays += requireNotNull(delay)
                delay = null
            }
            0x3B -> {
                assertEquals(bytes.size, offset)
                return GifStructure(delays, repeats)
            }
            else -> error("Unexpected GIF block")
        }
    }
}
