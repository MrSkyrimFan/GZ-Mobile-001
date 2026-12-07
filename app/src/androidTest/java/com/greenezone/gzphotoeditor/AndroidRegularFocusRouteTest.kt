package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularFocusStack
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularFocusRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realFocusStackSelectsBothFocalPlanesAndKeepsItsMapOnColdReopen() = verifyStack(useManualRegion = false)

    @Test fun actualManualFocusRegionChangesNativePngAndRemainsBoundToItsSourceOnNamedOpen() =
        verifyStack(useManualRegion = true)

    @Test fun correctedDarkFocusPhotoRetainsBothFocalPlanesAndExactNamedSource() =
        verifyStack(useManualRegion = false, correctDarkExposure = true)

    @Test fun portableFocusStackRetainsTheFocalPlanesAndExactExportWithoutTheProviders() = verifyPortableFocusPackage(linked = false)

    @Test fun linkedFocusPackageRebindsSeparatelyNamedOriginalsAndKeepsTheWinnerMap() = verifyPortableFocusPackage(linked = true)

    @Test fun linkedMixedFocusPackageRetainsTypedOriginalsAndOutput() =
        verifyPortableFocusPackage(linked = true, mixedTiff = true)

    @Test fun linkedMixedProfileFocusKeepsSignedColorsAndBothP3Formats() =
        verifyPortableFocusPackage(linked = true, mixedTiff = true, mixedProfiles = true)

    private fun verifyPortableFocusPackage(
        linked: Boolean, mixedTiff: Boolean = false, mixedProfiles: Boolean = false
    ) {
        val projectTitle = when {
            mixedProfiles -> "Mixed Profile Focus"
            mixedTiff -> "Mixed Focus Stack"
            linked -> "Linked native focus stack"
            else -> "Portable native focus stack"
        }
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var native: Uri? = null
        var imported: Uri? = null
        val firstBytes = source(true, 0, 0)
        val secondBytes = if (mixedProfiles) source(false, 0, 0, tiff = true, patch = P3_RED)
            else source(false, 2, -1, tiff = mixedTiff)
        val thirdBytes = if (mixedProfiles) source(true, 0, 0, patch = P3_GREEN) else null
        val originals = listOfNotNull(firstBytes, secondBytes, thirdBytes)
        val originalBytes = originals.associateBy(::sha)
        try {
            RegularDngWorkspace(target).use { sender ->
                val first = sender.png("focus-package-near", firstBytes)
                val second = if (mixedTiff) sender.tiff("focus-far", secondBytes)
                    else sender.png("focus-package-far", secondBytes)
                val third = thirdBytes?.let { sender.png("focus-p3-png", it) }
                val sourceUris = listOfNotNull(first, second, third)
                val archive = sender.photoPackage("complete-focus-stack")
                val beforeExport = if (mixedProfiles) sender.tiff("focus-p3-before", byteArrayOf(9, 31, 41))
                    else sender.png("focus-package-before", byteArrayOf(9, 31, 41))
                lateinit var captured: NativeRegularState
                lateinit var master: RegularFocusSource
                sender.withEditor(compose) { editor ->
                    if (mixedProfiles) {
                        val alphaBytes = source(true, 0, 0, patch = P3_GREEN, hasAlpha = true)
                        val alpha = sender.png("focus-p3-alpha", alphaBytes)
                        editor.chooseFocusPhotos(listOf(first, alpha))
                        submitFocusStack()
                        editor.waitText("Use opaque 16-bit RGB PNG or TIFF focus photos with a verified sRGB or Display P3 profile.")
                        compose.onNodeWithTag("regular-focus-stack-panel").assertIsDisplayed()
                        assertArrayEquals(alphaBytes, sender.read(alpha))
                        tap("Cancel")
                    }
                    editor.chooseFocusPhotos(sourceUris)
                    if (mixedProfiles) {
                        applyManualRegion("regular-focus-region", donor = 1, left = 0, right = 45)
                        applyManualRegion("regular-focus-region-2", donor = 2, left = 55, right = 100)
                    }
                    submitFocusStack()
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                    native = opened.uri
                    val nativeBytes = sender.read(opened.uri)
                    master = nativeBytes.inputStream().use { RegularFocusSource.open(it, opened.precision) }
                    assertEquals(when {
                        mixedProfiles -> 7
                        mixedTiff -> 6
                        else -> 1
                    }, nativeBytes[5].toInt())
                    val orderedFormats = master.recipe.inputs.associate { it.identity.sha256 to it.format }
                    assertEquals(RegularPrecisionFormat.PNG16, orderedFormats[sha(firstBytes)])
                    assertEquals(if (mixedTiff) RegularPrecisionFormat.TIFF16 else RegularPrecisionFormat.PNG16,
                        orderedFormats[sha(secondBytes)])
                    if (mixedProfiles) {
                        val pngHash = sha(requireNotNull(thirdBytes))
                        assertEquals(RegularPrecisionFormat.PNG16, orderedFormats[pngHash])
                        val profiles = master.recipe.inputs.associate { it.identity.sha256 to it.sourceColorSpace }
                        assertEquals(PrecisionTiff16.ColorSpace.SRGB, profiles[sha(firstBytes)])
                        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, profiles[sha(secondBytes)])
                        assertEquals(PrecisionTiff16.ColorSpace.DISPLAY_P3, profiles[pngHash])
                    }
                    editor.setExposure(-.5f, "-0.50")
                    captured = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == -.5f }
                    if (mixedProfiles) editor.sendTiff("Display P3", beforeExport) {}
                    else editor.sendExport(beforeExport) {}
                    val delivery = if (mixedProfiles) "16-bit TIFF · Display P3" else "16-bit PNG"
                    editor.waitText("Saved ${requireNotNull(captured.precision).width} × ${requireNotNull(captured.precision).height} · $delivery",
                        substring = true)
                    editor.sendPhotoPackage(archive, withOriginal = !linked)
                    editor.waitText("Photo package saved")
                    for ((uri, original) in sourceUris.zip(originals)) {
                        assertArrayEquals(original, sender.read(uri))
                    }
                }
                val bytes = sender.read(archive)
                val magic = (if (linked) "GZREGULAR-PHOTO-7\n" else "GZREGULAR-PHOTO-5\n").toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, bytes.copyOfRange(0, magic.size))
                if (linked) {
                    val wire = bytes.toString(Charsets.ISO_8859_1)
                    for (original in originals) assertFalse(wire.contains(original.toString(Charsets.ISO_8859_1)))
                }
                for (old in sourceUris + requireNotNull(native)) {
                    assertFalse(bytes.toString(Charsets.UTF_8).contains(old.toString()))
                }
                val expectedOutput = sender.read(beforeExport)
                if (mixedProfiles) {
                    assertMixedFocusColor(master, expectedOutput, sha(secondBytes), sha(requireNotNull(thirdBytes)))
                } else if (mixedTiff) {
                    val samples = independentPng16Pixels(expectedOutput, 62, 63, 21, listOf(26, 46))
                    for ((index, x) in listOf(26, 46).withIndex()) {
                        val linear = (scene(x, 22) + .07f).toDouble() * 2.0.pow(-.5)
                        val code = ((1.055 * linear.pow(1.0 / 2.4) - .055) * 65535).roundToInt()
                        for (channel in samples[index]) assertEquals(code.toDouble(), channel.toDouble(), 2.0)
                    }
                }
                sourceUris.forEach(sender::removeOwned)
                RegularDngWorkspace(target).use { receiver ->
                    val destination = if (mixedProfiles) receiver.tiff("focus-p3-after", byteArrayOf(4, 49, 18))
                        else receiver.png("focus-package-after", byteArrayOf(4, 49, 18))
                    val candidates = if (linked) listOfNotNull(
                        thirdBytes?.let { receiver.png("supplied-p3-png", it) },
                        if (mixedTiff) receiver.tiff("replacement-far", secondBytes)
                        else receiver.png("supplied-second-photo", secondBytes),
                        receiver.png("supplied-first-photo", firstBytes)
                    ) else emptyList()
                    lateinit var mounted: NativeRegularState
                    receiver.withEditor(compose) { editor ->
                        editor.openPhotoPackage(archive)
                        if (linked) {
                            editor.waitText("Original photos needed")
                            editor.choosePackageOriginals(candidates)
                        }
                        editor.waitText("Photo package opened")
                        mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT &&
                            it.document == captured.document }
                        imported = mounted.uri
                        assertNotEquals(captured.ownerId, mounted.ownerId)
                        assertEquals(captured.reset, mounted.reset)
                        assertEquals(captured.history, mounted.history)
                        editor.undo()
                        editor.exposureValue("+0.00")
                        editor.redo()
                        editor.exposureValue("-0.50")
                        candidates.forEach(receiver::removeOwned)
                        editor.saveProject(projectTitle)
                    }
                    receiver.withEditor(compose) { editor ->
                        editor.openProject(projectTitle)
                        val saved = editor.awaitRegular { it.ownerId != mounted.ownerId &&
                            it.savedRef?.name == projectTitle && it.document == captured.document }
                        assertEquals(mounted.uri, saved.uri)
                        assertEquals(mounted.precision, saved.precision)
                        val restored = receiver.read(saved.uri).inputStream().use { RegularFocusSource.open(it, saved.precision) }
                        assertEquals(master.recipe.crop, restored.recipe.crop)
                        assertEquals(master.recipe.inputs.map { it.format }, restored.recipe.inputs.map { it.format })
                        assertEquals(master.recipe.referenceSha256, restored.recipe.referenceSha256)
                        assertEquals(master.recipe.manualRegions, restored.recipe.manualRegions)
                        assertEquals(master.recipe.inputs, restored.recipe.inputs.zip(master.recipe.inputs).map { (after, before) ->
                            after.copy(uri = before.uri)
                        })
                        for (input in restored.recipe.inputs) {
                            assertArrayEquals(requireNotNull(originalBytes[input.identity.sha256]), receiver.read(Uri.parse(input.uri)))
                        }
                        val firstRow = FloatArray(restored.identity.width * 3)
                        val secondRow = FloatArray(firstRow.size)
                        for (y in 0 until restored.identity.height) {
                            master.copyRow(y, firstRow)
                            restored.copyRow(y, secondRow)
                            assertArrayEquals(firstRow, secondRow, 0f)
                            for (x in 0 until restored.identity.width) {
                                assertEquals(master.contribution(x, y).decision, restored.contribution(x, y).decision)
                                assertEquals(master.contribution(x, y).source.identity, restored.contribution(x, y).source.identity)
                            }
                        }
                        if (mixedProfiles) editor.sendTiff("Display P3", destination) {}
                        else editor.sendExport(destination) {}
                        val delivery = if (mixedProfiles) "16-bit TIFF · Display P3" else "16-bit PNG"
                        editor.waitText("Saved ${requireNotNull(captured.precision).width} × ${requireNotNull(captured.precision).height} · $delivery",
                            substring = true)
                        assertArrayEquals(expectedOutput, receiver.read(destination))
                        assertArrayEquals(bytes, sender.read(archive))
                    }
                }
            }
        } finally {
            native?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzfocus")) }?.let {
                File(File(target.applicationContext.filesDir, "regular-focus-v1"), it).delete()
            }
            imported?.let { uri ->
                val parts = uri.pathSegments
                check(uri.authority == target.packageName + ".nativework" && parts.size == 3 &&
                    parts.first() == "regular-package-sources" && parts.last() == "original.photo")
                val id = UUID.fromString(parts[1]).toString()
                check(id == parts[1])
                val dir = File(target.applicationContext.filesDir, "regular-package-sources-v1/$id")
                val expected = setOf("original.photo", "original.sha256", "managed.format") + originalBytes.keys.map { it + ".focus-input" }
                val files = requireNotNull(dir.listFiles())
                assertEquals(expected, files.map { it.name }.toSet())
                files.forEach { assertTrue(it.delete()) }
                assertTrue(dir.delete())
            }
        }
    }

    private fun submitFocusStack() {
        val ready = hasTestTag("regular-focus-stack-submit") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun applyManualRegion(control: String, donor: Int, left: Int, right: Int) {
        val ready = hasTestTag(control) and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(ready).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        compose.onNodeWithTag("regular-focus-region-source-$donor").performScrollTo()
            .assertIsDisplayed().performTouchInput { click(center) }
        for ((index, value) in listOf(left, 0, right, 100).withIndex()) {
            compose.onNodeWithTag("regular-focus-region-edge-$index").performScrollTo()
                .performTextReplacement(value.toString())
        }
        compose.onNodeWithTag("regular-focus-region-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        compose.onNodeWithTag("regular-focus-region-dialog").assertDoesNotExist()
    }

    private fun assertMixedFocusColor(master: RegularFocusSource, tiff: ByteArray, redHash: String, greenHash: String) {
        val width = master.identity.width
        val height = master.identity.height
        val data = ByteBuffer.wrap(tiff).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x002a4949, data.getInt(0))
        val ifd = data.getInt(4)
        val entries = (0 until data.getShort(ifd).toInt()).map { ifd + 2 + 12 * it }
            .associateBy { data.getShort(it).toInt() and 0xffff }
        fun value(tag: Int): Int = data.getInt(requireNotNull(entries[tag]) + 8)
        assertEquals(width, value(256))
        assertEquals(height, value(257))
        assertEquals(3, value(277))
        assertFalse(entries.containsKey(338))
        repeat(3) { channel -> assertEquals(16, data.getShort(value(258) + channel * 2).toInt()) }
        assertEquals(1, data.getInt(requireNotNull(entries[273]) + 4))
        val iccLength = data.getInt(requireNotNull(entries[34_675]) + 4)
        assertArrayEquals(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3),
            tiff.copyOfRange(value(34_675), value(34_675) + iccLength))

        val encodedPrimary = ((1.055 * 2.0.pow(-.5 / 2.4) - .055) * 65535).roundToInt()
        for ((patch, hash) in listOf(P3_RED to redHash, P3_GREEN to greenHash)) {
            val input = master.recipe.inputs.single { it.identity.sha256 == hash }
            val x = patch.x - master.recipe.crop.left - input.offset.dx
            val y = patch.y - master.recipe.crop.top - input.offset.dy
            val assigned = master.contribution(x, y)
            assertEquals(input, assigned.source)
            assertEquals(RegularFocusStack.Decision.MANUAL, assigned.decision)
            val row = FloatArray(width * 3)
            master.copyRow(y, row)
            val expected = if (patch.channel == 0) doubleArrayOf(1.22494018, -.04205695, -.01963755)
                else doubleArrayOf(-.22494018, 1.04205695, -.07863605)
            for (channel in 0..2) {
                assertEquals(expected[channel], row[x * 3 + channel].toDouble(), .000001)
                val at = value(273) + (y * width + x) * 6 + channel * 2
                val code = data.getShort(at).toInt() and 0xffff
                assertEquals(if (patch.channel == channel) encodedPrimary.toDouble() else 0.0, code.toDouble(), 2.0)
            }
        }
    }

    private fun verifyStack(useManualRegion: Boolean, correctDarkExposure: Boolean = false) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "r09-focus-").toFile()
        val files = File(root, "files").apply { check(mkdir()) }
        val cache = File(root, "cache").apply { check(mkdir()) }
        val prefs = mutableSetOf<String>()
        fun isolated(base: Context) = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val scoped = root.name + "-" + name
                synchronized(prefs) { prefs += scoped }
                return super.getSharedPreferences(scoped, mode)
            }
        }
        val storage = isolated(target)
        val store = NativeWorkStore(storage)
        val resolver = target.contentResolver
        val owned = mutableListOf<Uri>()
        fun fixture(name: String, bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-focus-" + name + "-" + UUID.randomUUID() + ".png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            owned += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }
        fun withEditor(pickers: FocusPickers, action: () -> Unit) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides isolated(activity),
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true)
                            }
                        }
                    }
                }
                action()
            }
        }
        try {
            val firstBytes = source(true, 0, 0)
            val secondBytes = source(false, 2, -1, if (correctDarkExposure) .5f else 1f)
            val first = fixture("near", firstBytes)
            val second = fixture("far", secondBytes)
            val sentinel = byteArrayOf(11, 23, 8, 9)
            val output = if (useManualRegion || correctDarkExposure) fixture("focus-output", sentinel) else null
            val opened = arrayOfNulls<NativeRegularState>(1)
            val edited = EditDocument(grade = Grade(exposure = -.5f))
            val pickers = FocusPickers()
            withEditor(pickers) {
                option("Focus stack…")
                tap("Choose focus photos…")
                compose.waitUntil(15_000) { pickers.ready }
                compose.runOnIdle { pickers.deliver(listOf(first, second)) }
                val ready = hasTestTag("regular-focus-stack-submit") and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                if (useManualRegion) {
                    configureManualRegion()
                    waitText("Edit focus region…")
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                    val nativeBefore = runBlocking { (store.recover() as? NativeWorkResult.Ok)?.value?.active?.ref }
                    val nativeDirectory = File(target.filesDir, "regular-focus-v1")
                    val stagesBefore = nativeDirectory.list().orEmpty().toSet()
                    val substitute = source(false, 1, 0)
                    assertNotEquals(sha(secondBytes), sha(substitute))
                    requireNotNull(resolver.openOutputStream(second, "wt")).use { it.write(substitute) }
                    assertArrayEquals(substitute, requireNotNull(resolver.openInputStream(second)).use { it.readBytes() })
                    compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
                    waitText("The focus region source changed. Restore the original or set the region again.")
                    assertEquals(nativeBefore, runBlocking { (store.recover() as? NativeWorkResult.Ok)?.value?.active?.ref })
                    assertEquals(stagesBefore, nativeDirectory.list().orEmpty().toSet())
                    val untouched = requireNotNull(output)
                    assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(untouched)).use { it.readBytes() })
                    requireNotNull(resolver.openOutputStream(second, "wt")).use { it.write(secondBytes) }
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
                } else if (correctDarkExposure) {
                    configureExposureCorrection()
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                    val nativeBefore = runBlocking { (store.recover() as? NativeWorkResult.Ok)?.value?.active?.ref }
                    val directory = File(target.filesDir, "regular-focus-v1")
                    val stagesBefore = directory.list().orEmpty().toSet()
                    val alternate = alterSrgbIntent(secondBytes)
                    assertEquals(secondBytes.size, alternate.size)
                    assertNotEquals(sha(secondBytes), sha(alternate))
                    requireNotNull(resolver.openOutputStream(second, "wt")).use { it.write(alternate) }
                    assertArrayEquals(alternate, requireNotNull(resolver.openInputStream(second)).use { it.readBytes() })
                    compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
                    waitText("A photo with exposure correction changed. Restore the original or set the correction again.")
                    assertEquals(nativeBefore, runBlocking { (store.recover() as? NativeWorkResult.Ok)?.value?.active?.ref })
                    assertEquals(stagesBefore, directory.list().orEmpty().toSet())
                    assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(requireNotNull(output))).use { it.readBytes() })
                    requireNotNull(resolver.openOutputStream(second, "wt")).use { it.write(secondBytes) }
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(ready).assertIsDisplayed().performTouchInput { click(center) }
                } else {
                    compose.onNode(ready).assertIsDisplayed().performClick()
                }
                val state = awaitRegular(store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                opened[0] = state
                owned += state.uri
                assertEquals(1, pickers.launches)
                assertEquals("content", state.uri.scheme)
                assertEquals(target.packageName + ".focusstack", state.uri.authority)
                val identity = requireNotNull(state.precision)
                assertEquals(62, identity.width)
                assertEquals(63, identity.height)
                val native = requireNotNull(resolver.openInputStream(state.uri)).use { it.readBytes() }
                assertEquals(if (correctDarkExposure) 3 else if (useManualRegion) 2 else 1, native[5].toInt())
                val focus = RegularFocusSource.open(native.inputStream(), identity)
                assertEquals(first, Uri.parse(focus.recipe.inputs.single { it.identity.sha256 == sha(firstBytes) }.uri))
                val left = focus.contribution(16, 21)
                val right = focus.contribution(46, 21)
                assertEquals(if (useManualRegion) RegularFocusStack.Decision.MANUAL
                    else RegularFocusStack.Decision.SHARPEST, left.decision)
                assertEquals(RegularFocusStack.Decision.SHARPEST, right.decision)
                assertEquals(sha(if (useManualRegion) secondBytes else firstBytes), left.source.identity.sha256)
                assertEquals(sha(secondBytes), right.source.identity.sha256)
                assertEquals(sha(firstBytes), focus.recipe.referenceSha256)
                assertEquals(0, focus.recipe.inputs.single { it.identity.sha256 == sha(firstBytes) }.exposureQuarterStops)
                assertEquals(if (correctDarkExposure) 4 else 0, right.source.exposureQuarterStops)
                val row = FloatArray(62 * 3)
                focus.copyRow(21, row)
                assertEquals(scene(16, 22) + if (useManualRegion) 0f else .07f, row[16 * 3], .0002f)
                assertEquals(scene(46, 22) + .07f, row[46 * 3], .0002f)
                assertEquals(EditDocument(), state.document)
                if (useManualRegion) {
                    val region = requireNotNull(focus.recipe.manualRegion)
                    assertEquals(sha(secondBytes), region.sourceSha256)
                    assertEquals(RegularFocusStack.Region(0, 0, 25, 63), region.region)
                    assertEquals(25 * 63, focus.count(RegularFocusStack.Decision.MANUAL))
                    assertEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(24, 21).decision)
                    assertNotEquals(RegularFocusStack.Decision.MANUAL, focus.contribution(25, 21).decision)
                    assertEquals(sha(firstBytes), focus.contribution(26, 21).source.identity.sha256)
                    assertEquals(scene(26, 22) + .07f, row[26 * 3], .0002f)
                }

                openInspection()
                compose.onNodeWithContentDescription("Color-coded source selection for each stack pixel")
                    .assertIsDisplayed()
                if (useManualRegion) assertManualMapVisible()
                if (correctDarkExposure) assertExposureMapVisible(secondBytes)
                tap("Close")
                compose.onNodeWithContentDescription("Adjust Exposure")
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-.5f)) }
                val changed = awaitRegular(store) { it.ownerId == state.ownerId && it.document == edited }
                assertEquals(listOf(EditDocument()), changed.history.undo)

                option("Focus stack…")
                waitText("Save this photo project, discard the unsaved changes, or cancel.")
                tap("Cancel")
                val preserved = awaitRegular(store) { it.ownerId == state.ownerId && it.document == edited }
                assertEquals(identity, preserved.precision)
                assertEquals(1, pickers.launches)

                if (output != null) {
                    option("Export image…")
                    compose.waitUntil(15_000) { pickers.outputReady }
                    assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(output)).use { it.readBytes() })
                    compose.runOnIdle { pickers.deliverOutput(output) }
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 62 × 63 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    val png = requireNotNull(resolver.openInputStream(output)).use { it.readBytes() }
                    val samples = independentPng16Pixels(png, 62, 63, 21, listOf(16, 26, 46))
                    val expected = listOf(scene(16, 22) + if (correctDarkExposure) .07f else 0f,
                        scene(26, 22) + .07f, scene(46, 22) + .07f)
                    for ((index, linear) in expected.withIndex()) {
                        val toned = linear.toDouble() * 2.0.pow(-.5)
                        val code = ((1.055 * toned.pow(1.0 / 2.4) - .055) * 65535).roundToInt()
                        for (channel in samples[index]) assertEquals(code.toDouble(), channel.toDouble(), 2.0)
                    }
                }

                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(PROJECT)
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(storage, PROJECT))
                assertNotNull(named.content.linkedWork)
                awaitRegular(store) {
                    it.ownerId == state.ownerId && it.savedRef == named.project &&
                        it.document == edited && it.clean == edited
                }
            }
            val firstOpen = requireNotNull(opened[0])
            withEditor(FocusPickers()) {
                waitText("Focus stack · Source map retained")
                val reopened = awaitRegular(store) { it.savedRef != null && it.document == edited }
                assertEquals(firstOpen.uri, reopened.uri)
                assertEquals(firstOpen.precision, reopened.precision)
                assertEquals(RegularPrecisionFormat.FOCUS_FLOAT, reopened.precisionFormat)
                if (useManualRegion || correctDarkExposure) {
                    option("Open project…")
                    tap(PROJECT)
                    tap("Open project")
                    val named = awaitRegular(store) { it.ownerId != reopened.ownerId && it.precision == firstOpen.precision }
                    assertEquals(reopened.savedRef, named.savedRef)
                    assertEquals(firstOpen.uri, named.uri)
                    assertEquals(edited, named.document)
                }
                openInspection()
                compose.onNodeWithContentDescription("Color-coded source selection for each stack pixel")
                    .assertIsDisplayed()
                if (useManualRegion) assertManualMapVisible()
                if (correctDarkExposure) assertExposureMapVisible(secondBytes)
                tap("Close")
            }
            assertArrayEquals(firstBytes, requireNotNull(resolver.openInputStream(first)).use { it.readBytes() })
            assertArrayEquals(secondBytes, requireNotNull(resolver.openInputStream(second)).use { it.readBytes() })
        } finally {
            owned.forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private fun configureExposureCorrection() {
        compose.onNodeWithTag("regular-focus-exposure-0").assertDoesNotExist()
        val change = compose.onNodeWithTag("regular-focus-exposure-1")
        fun setCorrection() {
            change.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            compose.onNodeWithTag("regular-focus-exposure-slider").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(1f)) }
            compose.onNodeWithText("+1.00 EV", substring = false).assertIsDisplayed()
        }
        setCorrection()
        compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().performTouchInput { click(center) }
        change.assertTextContains("Set exposure…")
        setCorrection()
        compose.onNodeWithTag("regular-focus-exposure-apply").assertIsDisplayed()
            .performTouchInput { click(center) }
        waitText("Exposure correction · +1.00 EV")
    }

    private fun assertExposureMapVisible(original: ByteArray) {
        val label = sha(original).take(8) + " · Exposure +1.00 EV"
        compose.onNodeWithText(label, substring = true).performScrollTo().assertIsDisplayed()
    }

    private fun alterSrgbIntent(original: ByteArray): ByteArray {
        val bytes = original.copyOf()
        val png = ByteBuffer.wrap(bytes)
        assertEquals(1, png.getInt(33))
        assertEquals(0x73524742, png.getInt(37))
        assertEquals(0, bytes[41].toInt())
        bytes[41] = 1
        val crc = CRC32().apply { update(bytes, 37, 5) }
        png.putInt(42, crc.value.toInt())
        return bytes
    }

    private fun configureManualRegion() {
        fun open() {
            compose.onNodeWithTag("regular-focus-region").performScrollTo().assertIsDisplayed()
                .performTouchInput { click(center) }
        }
        fun edge(index: Int, text: String) {
            val field = compose.onNodeWithTag("regular-focus-region-edge-" + index).performScrollTo()
            field.performTextReplacement(text)
            field.assertTextContains(text)
        }
        open()
        edge(2, "0")
        compose.onNodeWithTag("regular-focus-region-apply").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("regular-focus-region-cancel").assertIsDisplayed().performTouchInput { click(center) }
        compose.onNodeWithTag("regular-focus-region-dialog").assertDoesNotExist()
        compose.onNodeWithTag("regular-focus-region").assertTextContains("Set focus region…")
        open()
        compose.onNodeWithTag("regular-focus-region-source-1").performScrollTo().assertIsDisplayed()
            .performTouchInput { click(center) }
        edge(0, "0")
        edge(1, "0")
        edge(2, "40")
        edge(3, "100")
        compose.onNodeWithTag("regular-focus-region-apply").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        compose.onNodeWithTag("regular-focus-region-dialog").assertDoesNotExist()
    }

    private fun assertManualMapVisible() {
        compose.onNodeWithTag("regular-focus-manual-map").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Manual region · 0, 0 to 25, 63 px").assertIsDisplayed()
    }

    /** Independent RGB16 filter-zero export oracle, without the production PNG reader. */
    private fun independentPng16Pixels(
        bytes: ByteArray, width: Int, height: Int, y: Int, xs: List<Int>
    ): List<IntArray> {
        val compressed = ByteArrayOutputStream()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                val type = png.readInt()
                val data = ByteArray(size).also(png::readFully)
                png.readInt()
                when (type) {
                    0x49484452 -> DataInputStream(data.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        assertEquals(16, it.readUnsignedByte())
                        assertEquals(2, it.readUnsignedByte())
                    }
                    0x49444154 -> compressed.write(data)
                    0x49454E44 -> break
                }
            }
            assertEquals(-1, png.read())
        }
        val row = ByteArray(1 + width * 6)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            repeat(y + 1) {
                rows.readFully(row)
                assertEquals(0, row[0].toInt())
            }
        }
        return xs.map { x ->
            IntArray(3) { channel ->
                val at = 1 + x * 6 + channel * 2
                ((row[at].toInt() and 255) shl 8) or (row[at + 1].toInt() and 255)
            }
        }
    }

    private fun awaitRegular(store: NativeWorkStore, accept: (NativeRegularState) -> Boolean): NativeRegularState {
        var found: NativeRegularState? = null
        compose.waitUntil(15_000) {
            val candidate = runBlocking {
                val snapshot = (store.recover() as? NativeWorkResult.Ok)?.value
                val ref = snapshot?.active?.ref ?: return@runBlocking null
                (store.load(ref) as? NativeWorkResult.Ok)?.value?.state?.regular
            }
            found = candidate?.takeIf(accept)
            found != null
        }
        return requireNotNull(found)
    }

    private fun waitText(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tap(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().performClick()
    }

    private fun openInspection() {
        tap("Options")
        val available = hasTestTag("workspace-command-focus_map") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(available).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(available).assertIsDisplayed().performClick()
        val dialog = hasTestTag("regular-focus-map") and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(dialog).assertIsDisplayed()
    }

    private fun option(label: String) {
        tap("Options")
        tap(label)
    }

    private class FocusPickers : ActivityResultRegistryOwner {
        @Volatile private var request: Int? = null
        @Volatile private var output: Int? = null
        val ready get() = request != null
        val outputReady get() = output != null
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.OpenMultipleDocuments -> {
                        check((input as Array<*>).contentEquals(arrayOf("image/png", "image/tiff", "image/x-tiff")))
                        check(request == null)
                        request = requestCode
                        launches++
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        check(output == null)
                        output = requestCode
                    }
                    else -> error("Unexpected focus picker: " + contract.javaClass.name)
                }
            }
        }

        fun deliver(uris: List<Uri>) {
            val active = requireNotNull(request)
            request = null
            activityResultRegistry.dispatchResult(active, uris)
        }

        fun deliverOutput(uri: Uri) {
            val active = requireNotNull(output)
            output = null
            activityResultRegistry.dispatchResult(active, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private data class P3Patch(val x: Int, val y: Int, val channel: Int)

    private companion object {
        const val PROJECT = "Native focus stack fixture"
        val P3_RED = P3Patch(20, 24, 0)
        val P3_GREEN = P3Patch(44, 24, 1)

        fun scene(x: Int, y: Int): Float =
            (.48 + .12 * sin(.43 * x + .07 * y) + .09 * cos(.35 * y + .07 * x) +
                .055 * sin(.22 * x - .12 * y)).toFloat()

        fun source(
            sharpLeft: Boolean, dx: Int, dy: Int, exposure: Float = 1f, tiff: Boolean = false,
            patch: P3Patch? = null, hasAlpha: Boolean = false
        ): ByteArray {
            val bytes = ByteArrayOutputStream()
            val channels = if (hasAlpha) 4 else 3
            val fillRow: (Int, FloatArray) -> Unit = { y, row ->
                for (x in 0 until 64) {
                    val sx = x - dx
                    val sy = y - dy
                    val detail = if ((sx < 32) != sharpLeft) 0f else if ((sx + sy) % 2 == 0) .07f else -.07f
                    val at = x * channels
                    val inPatch = patch != null && sx in patch.x - 1..patch.x + 1 && sy in patch.y - 1..patch.y + 1
                    repeat(3) { channel ->
                        row[at + channel] = if (inPatch) {
                            if (channel == patch?.channel) 1f else 0f
                        } else (scene(sx, sy) + detail) * exposure
                    }
                    if (hasAlpha) row[at + 3] = .5f
                }
            }
            val colorSpace = if (patch == null) PrecisionTiff16.ColorSpace.SRGB else PrecisionTiff16.ColorSpace.DISPLAY_P3
            if (tiff) {
                PrecisionTiff16.writeLinearRgb(64, 64, bytes, colorSpace, PrecisionWorkingProfiles.bytes(colorSpace),
                    hasAlpha = hasAlpha, fillRow = fillRow)
            } else {
                PrecisionPng16.writeLinearRgb(64, 64, bytes, hasAlpha, colorSpace, exposureEv = 0f,
                    cancelCheck = {}, sourceFormat = RegularPrecisionFormat.PNG16, fillRow = fillRow)
            }
            return bytes.toByteArray()
        }

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
