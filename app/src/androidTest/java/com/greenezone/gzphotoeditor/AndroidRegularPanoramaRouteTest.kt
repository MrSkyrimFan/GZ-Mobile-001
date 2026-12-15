package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.util.Log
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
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
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPanoramaRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realGuidedPanoramaStitchPublishesItsAlphaAndReopensExactShotPlacement() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "r09-panorama-").toFile()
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
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-panorama-" + name + "-" + UUID.randomUUID() + ".png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            owned += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            return uri
        }
        fun withEditor(pickers: PanoramaPickers, action: () -> Unit) {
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
            val firstBytes = source(0, 0)
            val secondBytes = source(42, -3)
            val first = fixture("left", firstBytes)
            val second = fixture("right", secondBytes)
            val sentinel = byteArrayOf(31, 17, 8, 99)
            val destination = fixture("destination", sentinel)
            val opened = arrayOfNulls<NativeRegularState>(1)
            val edited = EditDocument(grade = Grade(exposure = -.5f))
            val pickers = PanoramaPickers()
            withEditor(pickers) {
                option("Stitch panorama…")
                tap("Choose panorama shots…")
                compose.waitUntil(15_000) { pickers.ready }
                compose.runOnIdle { pickers.deliver(listOf(second, first)) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("regular-panorama-move-up-1").performScrollTo().performClick()
                compose.onNodeWithTag("regular-panorama-stitch-submit").assertIsDisplayed().performClick()
                val state = awaitRegular(store) { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                opened[0] = state
                owned += state.uri
                assertEquals(1, pickers.launches)
                assertEquals(target.packageName + ".panoramastitch", state.uri.authority)
                val identity = requireNotNull(state.precision)
                assertEquals(114, identity.width)
                assertEquals(63, identity.height)
                val native = requireNotNull(resolver.openInputStream(state.uri)).use {
                    RegularPanoramaSource.open(it, identity)
                }
                assertEquals(RegularPanoramaSource.Direction.HORIZONTAL, native.recipe.direction)
                assertEquals(35, native.recipe.overlapGuide)
                assertEquals(RegularPanoramaMerge.Bounds(0, -3, 114, 63), native.recipe.bounds)
                assertEquals(listOf(sha(firstBytes), sha(secondBytes)), native.recipe.inputs.map { it.identity.sha256 })
                assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(42, -3)),
                    native.recipe.inputs.map { it.position })
                assertEquals(1_710, native.overlapPixels)
                assertEquals(252, native.uncoveredPixels)
                val row = FloatArray(114 * 4)
                native.copyRow(0, row)
                assertEquals(0f, row[3], 0f)
                assertEquals(1f, row[50 * 4 + 3], 0f)
                native.copyRow(22, row)
                for (x in listOf(20, 52, 98)) {
                    assertEquals(scene(x, 19), row[x * 4], .00015f)
                    assertEquals(1f, row[x * 4 + 3], 0f)
                }
                assertEquals(EditDocument(), state.document)

                openInspection()
                compose.onNodeWithText("Horizontal planar stitch · 114 × 63 px").assertIsDisplayed()
                tap("Close")
                compose.onNodeWithContentDescription("Adjust Exposure")
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-.5f)) }
                val changed = awaitRegular(store) { it.ownerId == state.ownerId && it.document == edited }
                assertEquals(listOf(EditDocument()), changed.history.undo)
                option("Stitch panorama…")
                waitText("Save this photo project, discard the unsaved changes, or cancel.")
                tap("Cancel")
                assertEquals(identity, awaitRegular(store) { it.ownerId == state.ownerId && it.document == edited }.precision)
                assertEquals(1, pickers.launches)

                option("Export image…")
                compose.waitUntil(15_000) { pickers.outputReady }
                assertArrayEquals(sentinel, requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() })
                compose.runOnIdle { pickers.deliverOutput(destination) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Saved 114 × 63 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val actualPng = requireNotNull(resolver.openInputStream(destination)).use { it.readBytes() }
                assertEquals(16, actualPng[24].toInt())
                assertEquals(6, actualPng[25].toInt())
                val exported = PrecisionPng16.read(actualPng.inputStream())
                assertTrue(exported.info.hasAlpha)
                exported.writeLinearSrgbRow(0, row)
                assertEquals(0f, row[3], 0f)
                assertEquals(1f, row[50 * 4 + 3], 0f)
                exported.writeLinearSrgbRow(22, row)
                assertEquals(scene(52, 19) / sqrt(2f), row[52 * 4], .0002f)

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
            withEditor(PanoramaPickers()) {
                waitText("Panorama · Planar stitch")
                val reopened = awaitRegular(store) { it.savedRef != null && it.document == edited }
                assertEquals(firstOpen.uri, reopened.uri)
                assertEquals(firstOpen.precision, reopened.precision)
                assertEquals(RegularPrecisionFormat.PANORAMA_FLOAT, reopened.precisionFormat)
                openInspection()
                compose.onNodeWithText("Horizontal planar stitch · 114 × 63 px").assertIsDisplayed()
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

    @Test fun ambiguousPanoramaPairAcceptsManualOverlapAndReopensItsExactNamedResult() =
        verifyManualPanoramaPlacement(threeShots = false)

    @Test fun ambiguousThreeShotPanoramaAcceptsManualPositionsAndReopensItsExactNamedResult() =
        verifyManualPanoramaPlacement(threeShots = true)

    private fun verifyManualPanoramaPlacement(threeShots: Boolean) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.filesDir, "regular-panorama-v1")
        fun stages() = directory.listFiles().orEmpty().filter { it.extension == "gzpano" }.toSet()
        val inherited = stages()

        fun solid(red: Float, green: Float, blue: Float): ByteArray = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeLinearSrgb(64, 64, output) { _, row ->
                for (x in 0 until 64) {
                    row[x * 3] = red
                    row[x * 3 + 1] = green
                    row[x * 3 + 2] = blue
                }
            }
        }.toByteArray()

        fun touch(tag: String, scroll: Boolean = false) {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun retainedClick(tag: String, scroll: Boolean = false): () -> Boolean {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            return requireNotNull(node.assertIsDisplayed().assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        }

        fun preview() {
            val tag = "regular-panorama-seam-preview-action"
            val ready = compose.onNode(hasTestTag(tag) and isEnabled())
            compose.waitUntil(15_000) { ready.isDisplayed() }
            touch(tag)
        }

        val firstBytes = solid(.20f, .25f, .40f)
        val secondBytes = solid(.60f, .35f, .20f)
        val thirdBytes = solid(.30f, .55f, .40f)
        val sentinel = byteArrayOf(11, 27, 81)
        val projectName = if (threeShots) "Panorama manual positions" else "Panorama manual pair"
        val width = if (threeShots) 146 else 104
        val height = if (threeShots) 68 else 66
        try {
            RegularDngWorkspace(target).use { fixture ->
                val first = fixture.png("panorama-flat-first", firstBytes)
                val second = fixture.png("panorama-flat-second", secondBytes)
                val third = if (threeShots) fixture.png("panorama-flat-third", thirdBytes) else null
                val shots = listOfNotNull(first, second, third)
                val shotBytes = listOf(firstBytes, secondBytes, thirdBytes).take(shots.size)
                fun verifyOriginals() {
                    shots.zip(shotBytes).forEach { (uri, bytes) -> assertArrayEquals(bytes, fixture.read(uri)) }
                }
                val output = fixture.pngInDownloads("panorama-manual-proof", sentinel)
                lateinit var saved: NativeRegularState
                lateinit var savedBytes: ByteArray
                fixture.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(shots)
                    preview()
                    waitText("The guided overlap has too little usable detail.")
                    assertEquals(inherited, stages())
                    assertNull((runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.active)

                    val manual = "regular-panorama-manual-placement"
                    val retiredManual = retainedClick(manual, scroll = true)
                    touch("regular-panorama-move-down-0", scroll = true)
                    compose.runOnIdle { retiredManual() }
                    compose.onNodeWithTag("regular-panorama-manual-x").assertDoesNotExist()
                    touch("regular-panorama-move-up-1", scroll = true)

                    touch(manual, scroll = true)
                    val secondX = compose.onNodeWithTag("regular-panorama-manual-x")
                    val secondY = compose.onNodeWithTag("regular-panorama-manual-y")
                    val lastX = if (threeShots) compose.onNodeWithTag("regular-panorama-manual-3-x") else secondX
                    val lastPosition = if (threeShots) 82 else 40
                    compose.onNodeWithTag("regular-panorama-seam-feather").performScrollTo().performTextReplacement("0")
                    secondY.performScrollTo().assertIsDisplayed().performTextReplacement("2")
                    secondY.performImeAction()
                    if (threeShots) {
                        secondX.performScrollTo().assertIsDisplayed().performTextReplacement("40")
                        secondX.performImeAction()
                        compose.onNodeWithTag("regular-panorama-seam-preview-action").assertIsNotEnabled()
                        val thirdY = compose.onNodeWithTag("regular-panorama-manual-3-y")
                        thirdY.performScrollTo().assertIsDisplayed().performTextReplacement("4")
                        thirdY.performImeAction()
                    }
                    lastX.performScrollTo().assertIsDisplayed().performTextReplacement((lastPosition + 23).toString())
                    lastX.performImeAction()
                    preview()
                    waitText(if (threeShots) {
                        "Keep shot 3 within the guided overlap and translation bounds of the previous shot."
                    } else "Keep the second shot within the guided overlap and translation bounds.")
                    assertEquals(inherited, stages())

                    lastX.performScrollTo().assertIsDisplayed().performTextReplacement(lastPosition.toString())
                    lastX.performImeAction()
                    preview()
                    val reviewed = compose.onNodeWithTag("regular-panorama-seam-preview")
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("regular-panorama-seam-preview")
                        .fetchSemanticsNodes().isNotEmpty() }
                    reviewed.performScrollTo().assertIsDisplayed()
                    val obsoleteOpen = retainedClick("regular-panorama-stitch-submit")
                    lastX.performScrollTo().performTextReplacement((lastPosition + 1).toString())
                    lastX.performImeAction()
                    compose.waitUntil(15_000) { stages() == inherited }
                    compose.runOnIdle { obsoleteOpen() }
                    compose.onNodeWithTag("regular-panorama-stitch-submit").assertIsDisplayed().assertIsEnabled()
                        .assertTextContains("Stitch and open")
                    compose.onNodeWithTag("regular-panorama-seam-preview").assertDoesNotExist()
                    assertEquals(inherited, stages())
                    assertNull((runBlocking { fixture.store.recover() } as NativeWorkResult.Ok).value.active)
                    verifyOriginals()

                    lastX.performScrollTo().performTextReplacement(lastPosition.toString())
                    lastX.performImeAction()
                    preview()
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("regular-panorama-seam-preview")
                        .fetchSemanticsNodes().isNotEmpty() }
                    reviewed.performScrollTo().assertIsDisplayed()
                    val previewBytes = (stages() - inherited).single().readBytes()
                    touch("regular-panorama-stitch-submit")
                    val opened = awaitRegular(fixture.store) { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    savedBytes = fixture.read(opened.uri)
                    assertArrayEquals(previewBytes, savedBytes)
                    val native = RegularPanoramaSource.open(savedBytes.inputStream(), opened.precision)
                    assertEquals(RegularPanoramaSource.Direction.HORIZONTAL, native.recipe.direction)
                    assertEquals(35, native.recipe.overlapGuide)
                    assertEquals(0, native.recipe.feather)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, width, height), native.recipe.bounds)
                    val positions = listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(40, 2),
                        RegularPanoramaSource.Position(82, 4))
                    assertEquals(positions.take(shots.size), native.recipe.inputs.map { it.position })
                    assertEquals(shots.map { it.toString() }, native.recipe.inputs.map { it.uri })
                    assertEquals(shotBytes.map { sha(it) }, native.recipe.inputs.map { it.identity.sha256 })

                    editor.sendExport(output) { assertArrayEquals(sentinel, fixture.read(output)) }
                    editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
                    val rows = ByteBuffer.wrap(independentRgba16(fixture.read(output), width, height))
                    fun pixel(x: Int, y: Int, color: List<Double>) {
                        val offset = y * (1 + width * 8) + 1 + x * 8
                        for ((channel, linear) in color.withIndex()) {
                            val expected = ((1.055 * linear.pow(1.0 / 2.4) - .055) * 65_535).roundToInt()
                            val actual = rows.getShort(offset + channel * 2).toInt() and 0xffff
                            assertTrue("Color at $x,$y channel $channel was $actual", actual in (expected - 1)..(expected + 1))
                        }
                        assertEquals(65_535, rows.getShort(offset + 6).toInt() and 0xffff)
                    }
                    pixel(8, 10, listOf(.20, .25, .40))
                    pixel(50, 20, listOf(.40, .30, .30))
                    pixel(if (threeShots) 75 else 90, 20, listOf(.60, .35, .20))
                    if (threeShots) {
                        pixel(90, 20, listOf(.45, .45, .30))
                        pixel(120, 20, listOf(.30, .55, .40))
                    }
                    for ((xPixel, yPixel) in listOf((width - 24) to 0, 3 to (height - 1))) {
                        val offset = yPixel * (1 + width * 8) + 1 + xPixel * 8
                        assertEquals(0L, rows.getLong(offset))
                    }
                    editor.saveProject(projectName, scrollToCommand = true)
                    saved = awaitRegular(fixture.store) { it.ownerId == opened.ownerId && it.savedRef != null }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    val savedRef = requireNotNull(saved.savedRef)
                    assertEquals(projectName, savedRef.name)
                    editor.openProject(savedRef.name, restoredPhoto = true)
                    val reopened = awaitRegular(fixture.store) {
                        it.ownerId != saved.ownerId && it.savedRef == savedRef && it.uri == saved.uri
                    }
                    assertEquals(saved.precision, reopened.precision)
                    assertArrayEquals(savedBytes, fixture.read(reopened.uri))
                    verifyOriginals()
                })
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
        }
    }

    @Test fun repeatedTexturePanoramaRefusesAmbiguousAlignmentThenReopensManualPlacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.applicationContext.filesDir, "regular-panorama-v1")
        fun stages() = directory.listFiles().orEmpty().filter {
            it.extension == "gzpano" || (it.name.startsWith("stage-") && it.extension == "part")
        }.toSet()
        val inherited = stages()
        val shotWidth = 72
        val height = 60
        val shift = 45
        val width = shotWidth + shift
        val priorName = "Before panorama alignment"
        val panoramaName = "Repeated texture panorama"
        val sentinel = byteArrayOf(42, 81, 12)
        val previewTag = "regular-panorama-seam-preview"
        val submitTag = "regular-panorama-stitch-submit"
        val stripe = floatArrayOf(.12f, .44f, .20f, .36f)

        fun patternedShot(worldLeft: Int, markerColumn: Int? = null): ByteArray =
            ByteArrayOutputStream().also { output ->
                PrecisionPng16.writeLinearSrgb(shotWidth, height, output) { y, row ->
                    for (x in 0 until shotWidth) {
                        val value = stripe[(worldLeft + x) % stripe.size]
                        val marker = y == 0 && x == markerColumn
                        row[x * 3] = if (marker) 0f else value
                        row[x * 3 + 1] = if (marker) 1f else value
                        row[x * 3 + 2] = if (marker) 1f else value
                    }
                }
            }.toByteArray()

        fun touch(tag: String, scroll: Boolean = false) {
            val enabled = hasTestTag(tag) and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(enabled)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val priorBytes = source(0, 0)
                // The guided anchors are on rows 11 through 48. Even with the allowed Y offsets,
                // row zero cannot break the tie between X = 41, 45, 49 and 53.
                val referenceBytes = patternedShot(worldLeft = 0)
                val donorBytes = patternedShot(worldLeft = shift, markerColumn = 61)
                val priorUri = workspace.png("before-repeated-texture", priorBytes)
                val reference = workspace.png("repeated-texture-reference", referenceBytes)
                val donor = workspace.png("repeated-texture-donor", donorBytes)
                val output = workspace.pngInDownloads("repeated-texture-export", sentinel)
                lateinit var prior: NativeRegularState
                lateinit var panorama: NativeRegularState
                lateinit var panoramaBytes: ByteArray

                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.openPrecisionPng(priorUri, scrollToCommand = true)
                    val initial = editor.awaitRegular {
                        it.uri == priorUri && it.precisionFormat == RegularPrecisionFormat.PNG16
                    }
                    editor.saveProject(priorName, scrollToCommand = true)
                    val priorRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, priorName)).project
                    assertEquals(priorName, priorRef.name)
                    prior = editor.awaitRegular {
                        it.ownerId == initial.ownerId && it.savedRef == priorRef && it.viewport == null
                    }
                    val beforePreview = stages()

                    editor.choosePanoramaShots(listOf(reference, donor))
                    val secondReady = hasTestTag("regular-panorama-move-up-1") and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(secondReady).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasSetTextAction() and isEnabled() and
                        !hasTestTag("regular-panorama-seam-feather") and
                        hasAnyAncestor(hasTestTag("regular-panorama-stitch-panel")))
                        .performScrollTo().assertIsDisplayed().assertTextContains("35")
                    val previewAction = "regular-panorama-seam-preview-action"
                    touch(previewAction)
                    val refusal = "The overlap could not be aligned confidently. Check shot order and adjust the overlap guide."
                    waitText(refusal)
                    compose.onNodeWithTag("regular-panorama-status").assertIsDisplayed()
                        .assertTextContains(refusal)
                    compose.onNodeWithTag(previewTag).assertDoesNotExist()
                    assertEquals("An ambiguous alignment must publish no stage", beforePreview, stages())
                    assertEquals(prior, editor.awaitRegular { true })
                    assertEquals(priorRef, ProjectStore.loadNamed(workspace.storage, priorName)?.project)
                    assertArrayEquals(sentinel, workspace.read(output))

                    touch("regular-panorama-manual-placement", scroll = true)
                    compose.onNodeWithTag("regular-panorama-seam-feather").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTextReplacement("0")
                    val xField = compose.onNodeWithTag("regular-panorama-manual-x")
                    xField.performScrollTo().assertIsDisplayed().assertIsEnabled()
                        .performTextReplacement(shift.toString())
                    xField.performImeAction()
                    compose.onNodeWithTag("regular-panorama-manual-y").performScrollTo()
                        .assertIsDisplayed().assertTextContains("0")
                    touch(previewAction)
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag(previewTag).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(previewTag).performScrollTo().assertIsDisplayed()
                    val reviewed = (stages() - beforePreview).single().readBytes()
                    assertEquals(prior, editor.awaitRegular { true })
                    compose.onNodeWithTag(submitTag).assertIsDisplayed().assertIsEnabled()
                        .assertTextContains("Open previewed panorama")
                    touch(submitTag)

                    val opened = editor.awaitRegular {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    assertNull(opened.savedRef)
                    panoramaBytes = workspace.read(opened.uri)
                    assertArrayEquals(reviewed, panoramaBytes)
                    val native = RegularPanoramaSource.open(panoramaBytes.inputStream(), opened.precision)
                    assertEquals(RegularPanoramaSource.Direction.HORIZONTAL, native.recipe.direction)
                    assertEquals(35, native.recipe.overlapGuide)
                    assertEquals(0, native.recipe.feather)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, width, height), native.recipe.bounds)
                    assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(shift, 0)),
                        native.recipe.inputs.map { it.position })
                    assertEquals(listOf(reference.toString(), donor.toString()), native.recipe.inputs.map { it.uri })
                    assertEquals(listOf(sha(referenceBytes), sha(donorBytes)), native.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(1_620, native.overlapPixels)
                    assertEquals(0, native.uncoveredPixels)
                    editor.saveProject(panoramaName, scrollToCommand = true)
                    val panoramaRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, panoramaName)).project
                    assertEquals(panoramaName, panoramaRef.name)
                    assertNotEquals(priorRef, panoramaRef)
                    panorama = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == panoramaRef }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    editor.openProject(priorName, restoredPhoto = true)
                    val original = editor.awaitRegular {
                        it.ownerId != prior.ownerId && it.savedRef == prior.savedRef && it.precision == prior.precision
                    }
                    assertEquals(prior.document, original.document)
                    assertArrayEquals(priorBytes, workspace.read(original.uri))
                    editor.openProject(panoramaName, restoredPhoto = true)
                    val reopened = editor.awaitRegular {
                        it.ownerId != panorama.ownerId && it.savedRef == panorama.savedRef &&
                            it.precision == panorama.precision && it.document == panorama.document
                    }
                    assertArrayEquals(panoramaBytes, workspace.read(reopened.uri))

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
                    val rows = ByteBuffer.wrap(independentRgba16(workspace.read(output), width, height))
                    fun sample(x: Int, y: Int, channel: Int): Int {
                        val offset = y * (1 + width * 8) + 1 + x * 8 + channel * 2
                        return rows.getShort(offset).toInt() and 65_535
                    }
                    fun pixel(x: Int, y: Int) = List(4) { channel -> sample(x, y, channel) }
                    assertEquals("Reference stripe", listOf(24_975, 24_975, 24_975, 65_535), pixel(8, 25))
                    assertEquals("Matched overlap stripe", listOf(41_566, 41_566, 41_566, 65_535), pixel(55, 25))
                    assertEquals("Marker at the chosen X = 45 placement", listOf(0, 65_535, 65_535, 65_535), pixel(106, 0))
                    assertEquals("No marker at the competing X = 49 placement",
                        listOf(31_754, 31_754, 31_754, 65_535), pixel(110, 0))
                    for (y in 0 until height) for (x in 0 until width) {
                        assertEquals("Coverage at $x,$y", 65_535, sample(x, y, 3))
                    }
                    assertEquals(prior.savedRef, ProjectStore.loadNamed(workspace.storage, priorName)?.project)
                    assertEquals(panorama.savedRef, ProjectStore.loadNamed(workspace.storage, panoramaName)?.project)
                    assertArrayEquals(priorBytes, workspace.read(priorUri))
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(donorBytes, workspace.read(donor))
                })
            }
        } finally {
            (stages() - inherited).filter { it.extension == "gzpano" }.forEach { it.delete() }
        }
    }

    @Test fun parallaxPanoramaRefusesConflictingDepthsThenReopensAlignedShots() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.applicationContext.filesDir, "regular-panorama-v1")
        fun stages() = directory.listFiles().orEmpty().filter {
            it.extension == "gzpano" || (it.name.startsWith("stage-") && it.extension == "part")
        }.toSet()
        val inherited = stages()
        val shotWidth = 72
        val height = 60
        val split = 30
        val nearShift = 43
        val farShift = 51
        val width = shotWidth + nearShift
        val priorName = "Before parallax"
        val panoramaName = "Aligned depth panorama"
        val panelTag = "regular-panorama-stitch-panel"
        val previewTag = "regular-panorama-seam-preview"
        val previewAction = "regular-panorama-seam-preview-action"
        val openAction = "regular-panorama-stitch-submit"
        val sentinel = byteArrayOf(27, 44, 83)

        // Different seeded textures make each plane uniquely alignable within the 35% guide.
        // The parallax pair's best whole-frame score is about .185, beyond the .08 limit.
        fun texture(worldX: Int, y: Int): Float {
            val seed = if (y < split) 0x17ac61d1 else 0x39de27bf
            var bits = ((worldX + 1) * 73_856_093) xor ((y + 1) * 19_349_663) xor seed
            bits = (bits xor (bits ushr 16)) * 0x45d9f3b
            bits = (bits xor (bits ushr 16)) * 0x45d9f3b
            return .08f + ((bits xor (bits ushr 16)) and 255) * (.68f / 255f)
        }

        fun shot(near: Int, far: Int, right: Boolean): ByteArray =
            ByteArrayOutputStream().also { output ->
                PrecisionPng16.writeLinearSrgb(shotWidth, height, output) { y, row ->
                    val offset = if (y < split) near else far
                    for (x in 0 until shotWidth) {
                        val channel = x * 3
                        if (y == 0) {
                            // The top row is outside alignment scoring and marks the rendered seam.
                            row[channel] = if (right) 0f else 1f
                            row[channel + 1] = 0f
                            row[channel + 2] = if (right) 1f else 0f
                        } else {
                            val value = texture(offset + x, y)
                            row[channel] = value
                            row[channel + 1] = value
                            row[channel + 2] = value
                        }
                    }
                }
            }.toByteArray()

        fun touchAction(tag: String, label: String) {
            val action = compose.onNode(hasTestTag(tag) and isEnabled())
            compose.waitUntil(15_000) { action.isDisplayed() }
            action.assertIsDisplayed().assertIsEnabled().assertTextContains(label)
                .performTouchInput { click(center) }
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val priorBytes = source(0, 0)
                val firstBytes = shot(0, 0, right = false)
                val parallaxBytes = shot(nearShift, farShift, right = true)
                val alignedBytes = shot(nearShift, nearShift, right = true)
                val priorUri = workspace.png("before-parallax", priorBytes)
                val first = workspace.png("depth-reference", firstBytes)
                val parallax = workspace.png("depth-conflicting-shifts", parallaxBytes)
                val aligned = workspace.png("depth-matching-shift", alignedBytes)
                val output = workspace.pngInDownloads("depth-panorama-export", sentinel)
                fun assertOriginals() {
                    assertArrayEquals(priorBytes, workspace.read(priorUri))
                    assertArrayEquals(firstBytes, workspace.read(first))
                    assertArrayEquals(parallaxBytes, workspace.read(parallax))
                    assertArrayEquals(alignedBytes, workspace.read(aligned))
                }
                lateinit var prior: NativeRegularState
                lateinit var panorama: NativeRegularState
                lateinit var panoramaBytes: ByteArray

                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.openPrecisionPng(priorUri, scrollToCommand = true)
                    val initial = editor.awaitRegular {
                        it.uri == priorUri && it.precisionFormat == RegularPrecisionFormat.PNG16
                    }
                    editor.saveProject(priorName, scrollToCommand = true)
                    val priorRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, priorName)).project
                    assertEquals(priorName, priorRef.name)
                    prior = editor.awaitRegular {
                        it.ownerId == initial.ownerId && it.savedRef == priorRef && it.viewport == null
                    }
                    val beforePreview = stages()

                    editor.choosePanoramaShots(listOf(first, parallax))
                    val secondReady = hasTestTag("regular-panorama-move-up-1") and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(secondReady).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasSetTextAction() and isEnabled() and
                        !hasTestTag("regular-panorama-seam-feather") and hasAnyAncestor(hasTestTag(panelTag)))
                        .performScrollTo().assertIsDisplayed().assertTextContains("35")
                    touchAction(previewAction, "Preview seam blend")
                    val refusal = "The overlap could not be aligned confidently. Check shot order and adjust the overlap guide."
                    waitText(refusal)
                    compose.onNodeWithTag("regular-panorama-status").assertIsDisplayed().assertTextContains(refusal)
                    compose.onNodeWithTag(previewTag).assertDoesNotExist()
                    assertEquals("Conflicting depth shifts must publish no preview", beforePreview, stages())
                    assertEquals(prior, editor.awaitRegular { true })
                    assertEquals(priorRef, ProjectStore.loadNamed(workspace.storage, priorName)?.project)
                    assertArrayEquals(sentinel, workspace.read(output))
                    assertOriginals()

                    compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click(center) }
                    compose.onNodeWithTag(panelTag).assertDoesNotExist()
                    assertEquals(prior, editor.awaitRegular { true })

                    editor.choosePanoramaShots(listOf(first, aligned))
                    touchAction(previewAction, "Preview seam blend")
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag(previewTag).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag(previewTag).performScrollTo().assertIsDisplayed()
                    val reviewed = (stages() - beforePreview).single().readBytes()
                    assertEquals(prior, editor.awaitRegular { true })
                    touchAction(openAction, "Open previewed panorama")

                    val opened = editor.awaitRegular {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    assertNull(opened.savedRef)
                    panoramaBytes = workspace.read(opened.uri)
                    assertArrayEquals(reviewed, panoramaBytes)
                    val native = RegularPanoramaSource.open(panoramaBytes.inputStream(), opened.precision)
                    assertEquals(RegularPanoramaSource.Direction.HORIZONTAL, native.recipe.direction)
                    assertEquals(35, native.recipe.overlapGuide)
                    assertEquals(16, native.recipe.feather)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, width, height), native.recipe.bounds)
                    assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(nearShift, 0)),
                        native.recipe.inputs.map { it.position })
                    assertEquals(listOf(first.toString(), aligned.toString()), native.recipe.inputs.map { it.uri })
                    assertEquals(listOf(sha(firstBytes), sha(alignedBytes)), native.recipe.inputs.map { it.identity.sha256 })
                    assertEquals((shotWidth - nearShift) * height, native.overlapPixels)
                    assertEquals(0, native.uncoveredPixels)

                    editor.saveProject(panoramaName, scrollToCommand = true)
                    val panoramaRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, panoramaName)).project
                    assertEquals(panoramaName, panoramaRef.name)
                    assertNotEquals(priorRef, panoramaRef)
                    panorama = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == panoramaRef }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    editor.openProject(priorName, restoredPhoto = true)
                    val original = editor.awaitRegular { it.ownerId != prior.ownerId && it.savedRef == prior.savedRef }
                    assertEquals(prior.precision, original.precision)
                    assertEquals(prior.document, original.document)
                    assertEquals(prior.history, original.history)
                    assertArrayEquals(priorBytes, workspace.read(original.uri))
                    editor.openProject(panoramaName, restoredPhoto = true)
                    val reopened = editor.awaitRegular {
                        it.ownerId != panorama.ownerId && it.savedRef == panorama.savedRef
                    }
                    assertEquals(panorama.precision, reopened.precision)
                    assertEquals(panorama.document, reopened.document)
                    assertEquals(panorama.history, reopened.history)
                    assertArrayEquals(panoramaBytes, workspace.read(reopened.uri))

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
                    val rows = ByteBuffer.wrap(independentRgba16(workspace.read(output), width, height))
                    fun topPixel(x: Int) = List(4) { channel ->
                        rows.getShort(1 + x * 8 + channel * 2).toInt() and 65_535
                    }
                    val seam = listOf(48_192, 0, 48_192, 65_535)
                    assertEquals("Before the donor begins", listOf(65_535, 0, 0, 65_535), topPixel(nearShift - 1))
                    assertEquals("First shared column at X = 43", seam, topPixel(nearShift))
                    assertEquals("Last shared column", seam, topPixel(shotWidth - 1))
                    assertEquals("After the reference ends", listOf(0, 0, 65_535, 65_535), topPixel(shotWidth))
                    assertEquals(prior.savedRef, ProjectStore.loadNamed(workspace.storage, priorName)?.project)
                    assertEquals(panorama.savedRef, ProjectStore.loadNamed(workspace.storage, panoramaName)?.project)
                    assertOriginals()
                })
            }
        } finally {
            (stages() - inherited).forEach { it.delete() }
        }
    }

    @Test fun completePanoramaPackageReopensEveryShotAndTheExactTransparentOutput() = verifyPortablePanoramaPackage(linked = false)

    @Test fun linkedPanoramaRebindsSeparatelyNamedOriginalsAndKeepsTransparentOutput() = verifyPortablePanoramaPackage(linked = true)

    @Test fun embeddedMixedPanoramaPackageReopensTheExactTiffOriginal() =
        verifyPortablePanoramaPackage(linked = false, mixedTiff = true)

    @Test fun linkedMixedProfilePanoramaKeepsSignedOverlapAndNativeShots() =
        verifyPortablePanoramaPackage(linked = true, mixedTiff = true, mixedProfile = true)

    private fun verifyPortablePanoramaPackage(
        linked: Boolean, mixedTiff: Boolean = false, mixedProfile: Boolean = false
    ) {
        val projectTitle = when {
            mixedProfile -> "Mixed Profile Panorama"
            mixedTiff -> "Mixed panorama package"
            linked -> "Linked panorama shots"
            else -> "Portable panorama shots"
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val leftBytes = source(0, 0)
        val rightBytes = source(42, -3, tiff = mixedTiff, displayP3 = mixedProfile)
        val originals = mapOf(sha(leftBytes) to leftBytes, sha(rightBytes) to rightBytes)
        var native: Uri? = null
        var imported: Uri? = null
        try {
            RegularDngWorkspace(context).use { sender ->
                val left = sender.png("portable-panorama-left", leftBytes)
                val right = if (mixedTiff) sender.tiff("portable-panorama-right", rightBytes)
                    else sender.png("portable-panorama-right", rightBytes)
                val archive = sender.photoPackage("complete-native-panorama")
                val before = if (mixedProfile) sender.tiff("panorama-p3-before", byteArrayOf(17, 12, 91))
                    else sender.png("panorama-before-package", byteArrayOf(17, 12, 91))
                lateinit var state: NativeRegularState
                lateinit var original: RegularPanoramaSource
                sender.withEditor(compose) { editor ->
                    editor.choosePanoramaShots(listOf(right, left))
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("regular-panorama-move-up-1").performScrollTo().performClick()
                    compose.onNodeWithTag("regular-panorama-stitch-submit").assertIsDisplayed().performTouchInput { click(center) }
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    native = opened.uri
                    val nativeBytes = sender.read(opened.uri)
                    original = nativeBytes.inputStream().use { RegularPanoramaSource.open(it, opened.precision) }
                    assertEquals(RegularPanoramaMerge.Bounds(0, -3, 114, 63), original.recipe.bounds)
                    if (mixedProfile) {
                        assertEquals(5, nativeBytes[5].toInt())
                        assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(42, -3)),
                            original.recipe.inputs.map { it.position })
                        assertEquals(listOf(PrecisionTiff16.ColorSpace.SRGB, PrecisionTiff16.ColorSpace.DISPLAY_P3),
                            original.recipe.inputs.map { it.sourceColorSpace })
                        assertEquals(30 * 57, original.overlapPixels)
                        assertEquals(42 * 6, original.uncoveredPixels)
                    }
                    if (mixedTiff) {
                        assertEquals(listOf(RegularPrecisionFormat.PNG16, RegularPrecisionFormat.TIFF16),
                            original.recipe.inputs.map { it.format })
                    }
                    editor.setExposure(-.5f, "-0.50")
                    state = editor.awaitRegular { it.ownerId == opened.ownerId && it.document.grade.exposure == -.5f }
                    if (mixedProfile) editor.sendTiff("Display P3", before) {} else editor.sendExport(before) {}
                    val delivery = if (mixedProfile) "16-bit TIFF · Display P3" else "16-bit PNG"
                    editor.waitText("Saved 114 × 63 · $delivery", substring = true)
                    editor.sendPhotoPackage(archive, withOriginal = !linked)
                    editor.waitText("Photo package saved")
                    assertArrayEquals(leftBytes, sender.read(left))
                    assertArrayEquals(rightBytes, sender.read(right))
                }
                val portable = sender.read(archive)
                val magic = (if (linked) "GZREGULAR-PHOTO-7\n" else "GZREGULAR-PHOTO-6\n").toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, portable.copyOfRange(0, magic.size))
                if (linked) {
                    val wire = portable.toString(Charsets.ISO_8859_1)
                    for (originalBytes in listOf(leftBytes, rightBytes)) {
                        org.junit.Assert.assertFalse(wire.contains(originalBytes.toString(Charsets.ISO_8859_1)))
                    }
                }
                for (uri in listOf(left, right, requireNotNull(native))) {
                    org.junit.Assert.assertFalse(portable.toString(Charsets.UTF_8).contains(uri.toString()))
                }
                val expectedOutput = sender.read(before)
                val expectedPng = if (mixedProfile) {
                    assertMixedPanoramaColor(original, expectedOutput)
                    null
                } else {
                    independentRgba16(expectedOutput, 114, 63).also { rgba ->
                        assertEquals(0.toByte(), rgba[7])
                        assertEquals(0.toByte(), rgba[8])
                        assertEquals(0xff.toByte(), rgba[7 + 50 * 8])
                        assertEquals(0xff.toByte(), rgba[8 + 50 * 8])
                    }
                }
                sender.removeOwned(left)
                sender.removeOwned(right)

                RegularDngWorkspace(context).use { receiver ->
                    val destination = if (mixedProfile) receiver.tiff("panorama-p3-after", byteArrayOf(1, 6, 12))
                        else receiver.png("panorama-after-package", byteArrayOf(1, 6, 12))
                    val candidates = if (linked) listOf(
                        if (mixedTiff) receiver.tiff("supplied-second-shot", rightBytes)
                        else receiver.png("supplied-second-photo", rightBytes),
                        receiver.png("supplied-first-photo", leftBytes)
                    ) else emptyList()
                    lateinit var mounted: NativeRegularState
                    receiver.withEditor(compose) { editor ->
                        editor.openPhotoPackage(archive)
                        if (linked) {
                            editor.waitText("Original photos needed")
                            editor.choosePackageOriginals(candidates)
                        }
                        editor.waitText("Photo package opened")
                        mounted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT &&
                            it.document == state.document }
                        imported = mounted.uri
                        assertNotEquals(state.ownerId, mounted.ownerId)
                        assertEquals(state.history, mounted.history)
                        assertEquals(state.reset, mounted.reset)
                        candidates.forEach(receiver::removeOwned)
                        editor.saveProject(projectTitle)
                    }
                    receiver.withEditor(compose) { editor ->
                        editor.openProject(projectTitle)
                        val restored = editor.awaitRegular { it.ownerId != mounted.ownerId &&
                            it.savedRef?.name == projectTitle && it.document == state.document }
                        assertEquals(mounted.uri, restored.uri)
                        assertEquals(mounted.precision, restored.precision)
                        val actual = receiver.read(restored.uri).inputStream().use {
                            RegularPanoramaSource.open(it, restored.precision)
                        }
                        assertEquals(original.recipe.bounds, actual.recipe.bounds)
                        assertEquals(original.recipe.direction, actual.recipe.direction)
                        assertEquals(original.recipe.overlapGuide, actual.recipe.overlapGuide)
                        assertEquals(original.recipe.feather, actual.recipe.feather)
                        assertEquals(original.recipe.inputs, actual.recipe.inputs.zip(original.recipe.inputs).map { (next, prev) ->
                            next.copy(uri = prev.uri)
                        })
                        assertEquals(original.uncoveredPixels, actual.uncoveredPixels)
                        assertEquals(original.overlapPixels, actual.overlapPixels)
                        for (input in actual.recipe.inputs) {
                            assertArrayEquals(requireNotNull(originals[input.identity.sha256]), receiver.read(Uri.parse(input.uri)))
                        }
                        val masterRow = FloatArray(114 * 4)
                        val restoredRow = FloatArray(114 * 4)
                        for (y in 0 until 63) {
                            original.copyRow(y, masterRow)
                            actual.copyRow(y, restoredRow)
                            assertArrayEquals(masterRow, restoredRow, 0f)
                        }
                        if (mixedProfile) {
                            editor.sendTiff("Display P3", destination) {}
                            editor.waitText("Saved 114 × 63 · 16-bit TIFF · Display P3", substring = true)
                            assertArrayEquals(expectedOutput, receiver.read(destination))
                        } else {
                            editor.sendExport(destination) {}
                            editor.waitText("Saved 114 × 63 · 16-bit PNG", substring = true)
                            assertArrayEquals(requireNotNull(expectedPng), independentRgba16(receiver.read(destination), 114, 63))
                        }
                        assertArrayEquals(portable, sender.read(archive))
                    }
                }
            }
        } finally {
            native?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzpano")) }?.let {
                File(File(context.applicationContext.filesDir, "regular-panorama-v1"), it).delete()
            }
            imported?.let { uri ->
                val parts = uri.pathSegments
                check(uri.authority == context.packageName + ".nativework" && parts.size == 3 &&
                    parts.first() == "regular-package-sources" && parts.last() == "original.photo")
                val id = UUID.fromString(parts[1]).toString()
                check(id == parts[1])
                val directory = File(context.applicationContext.filesDir, "regular-package-sources-v1/$id")
                val allowed = setOf("original.photo", "original.sha256", "managed.format") + originals.keys.map { it + ".panorama-input" }
                val owned = requireNotNull(directory.listFiles())
                assertEquals(allowed, owned.map { it.name }.toSet())
                owned.forEach { assertTrue(it.delete()) }
                assertTrue(directory.delete())
            }
        }
    }

    private fun assertMixedPanoramaColor(master: RegularPanoramaSource, tiff: ByteArray) {
        val data = ByteBuffer.wrap(tiff).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x002a4949, data.getInt(0))
        val ifd = data.getInt(4)
        val entries = (0 until data.getShort(ifd).toInt()).map { ifd + 2 + it * 12 }
            .associateBy { data.getShort(it).toInt() and 0xffff }
        fun tag(id: Int): Int = data.getInt(requireNotNull(entries[id]) + 8)
        val width = tag(256)
        val height = tag(257)
        assertEquals(114, width)
        assertEquals(63, height)
        assertEquals(4, tag(277))
        assertEquals(2, tag(338))
        repeat(4) { channel -> assertEquals(16, data.getShort(tag(258) + channel * 2).toInt()) }
        assertEquals(1, data.getInt(requireNotNull(entries[273]) + 4))
        val icc = tag(34_675)
        val iccSize = data.getInt(requireNotNull(entries[34_675]) + 4)
        assertArrayEquals(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3),
            tiff.copyOfRange(icc, icc + iccSize))
        fun sample(x: Int, y: Int, c: Int): Int =
            data.getShort(tag(273) + (y * width + x) * 8 + c * 2).toInt() and 0xffff
        assertEquals(0, sample(0, 0, 3))
        assertEquals(65_535, sample(50, 0, 3))

        val y = 28
        val row = FloatArray(width * 4)
        master.copyRow(y, row)
        val primary = doubleArrayOf(1.224940176, -.042056955, -.019637555)
        for (channel in primary.indices) assertEquals(primary[channel], row[90 * 4 + channel].toDouble(), 1e-6)
        assertEquals(65_535, sample(90, y, 3))

        fun encode(linear: Double): Int {
            val c = linear.coerceIn(0.0, 1.0)
            val code = if (c <= .0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - .055
            return (code * 65_535).roundToInt()
        }
        fun decodedSource(linear: Double): Double {
            val code = encode(linear) / 65_535.0
            return if (code <= .04045) code / 12.92 else ((code + .055) / 1.055).pow(2.4)
        }
        val left = scene(55, 25)
        val r = decodedSource(left.toDouble())
        val g = decodedSource((left * .8f).toDouble())
        val b = decodedSource((left * .65f).toDouble())
        val weight = 27.0 / 59.0 // 13.5 px feather distance on the right, full priority on the left.
        val srgb = doubleArrayOf(r, g, b)
        val p3 = doubleArrayOf(.822461969 * r + .177538031 * g, .033194199 * r + .966805801 * g,
            .017082631 * r + .072397441 * g + .910519929 * b)
        val exposure = 2.0.pow(-.5)
        for (channel in primary.indices) {
            assertEquals(srgb[channel] * (1 - weight) + primary[channel] * weight,
                row[55 * 4 + channel].toDouble(), 1e-6)
            val pure = if (channel == 0) 1.0 else 0.0
            assertEquals(encode(pure * exposure).toDouble(), sample(90, y, channel).toDouble(), 2.0)
            val blended = p3[channel] * (1 - weight) + pure * weight
            assertEquals(encode(blended * exposure).toDouble(), sample(55, y, channel).toDouble(), 2.0)
        }
        assertEquals(65_535, sample(55, y, 3))
    }

    @Test fun panoramaSeamPreviewFencesChangedInputsAndReopensItsExactNativeResult() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "r09-panorama-seam-").toFile()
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
        val media = mutableListOf<Uri>()
        val nativeFiles = mutableSetOf<Uri>()
        val directory = File(target.filesDir, "regular-panorama-v1")
        fun stages(): Set<File> = directory.listFiles().orEmpty().filter { it.name.endsWith(".gzpano") }.toSet()
        val otherStages = stages()

        fun replace(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }
        fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun sourceFile(bytes: ByteArray): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-panorama-seam-" + UUID.randomUUID() + ".png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)).also {
                media += it
                replace(it, bytes)
            }
        }
        lateinit var mountedActivity: MainActivity
        fun withEditor(pickers: PanoramaPickers, action: () -> Unit) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    mountedActivity = activity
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
        fun touch(tag: String) {
            compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
        }
        fun feather(value: String) {
            val field = compose.onNodeWithTag("regular-panorama-seam-feather").performScrollTo()
            field.performTextReplacement(value)
            field.assertTextContains(value)
        }
        fun preview() {
            val button = compose.onNodeWithTag("regular-panorama-seam-preview-action")
            val field = compose.onNodeWithTag("regular-panorama-seam-feather")
            fun previewExists() =
                compose.onAllNodesWithTag("regular-panorama-seam-preview").fetchSemanticsNodes().isNotEmpty()
            fun status(): String? = compose.onAllNodesWithTag("regular-panorama-status").fetchSemanticsNodes()
                .singleOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            fun viewState(): String {
                val owner = field.fetchSemanticsNode()
                val bounds = button.fetchSemanticsNode().boundsInWindow
                val window = compose.runOnIdle {
                    val view = mountedActivity.window.decorView
                    val visible = Rect().also(view::getWindowVisibleDisplayFrame)
                    val insets = ViewCompat.getRootWindowInsets(view)
                    val ime = WindowInsetsCompat.Type.ime()
                    "windowPx=${view.width}x${view.height}, visible=${visible.toShortString()}, " +
                        "IME=${insets?.isVisible(ime)}/${insets?.getInsets(ime)?.bottom}"
                }
                return "feather=${owner.config.getOrNull(SemanticsProperties.EditableText)?.text}, " +
                    "fieldFocused=${owner.config.getOrNull(SemanticsProperties.Focused)}, buttonBounds=$bounds, $window"
            }
            val priorFiles = stages()
            val before = viewState()
            Log.i("PanoramaPreviewTouch", "before physical Preview: " + before)
            touch("regular-panorama-seam-preview-action")
            try {
                compose.waitUntil(15_000) { previewExists() }
            } catch (failure: ComposeTimeoutException) {
                val after = viewState()
                val feedback = status()
                val filesUnchanged = stages() == priorFiles
                val accessibility = if (feedback == null && filesUnchanged && !previewExists()) {
                    runCatching {
                        // Diagnose delivery through the existing accessibility entry point.
                        // The failed physical action remains a failed test.
                        button.assertIsDisplayed().assertIsEnabled().performClick()
                        compose.waitUntil(5_000) {
                            val phase = status()
                            previewExists() || (phase != null && phase != "Aligning and stitching…")
                        }
                        "preview=${previewExists()}, status=${status()}, newFiles=${(stages() - priorFiles).size}"
                    }.getOrElse { "no settled result: " + it.message }
                } else "unused after a working/error transition"
                throw AssertionError(
                    "Physical Panorama Preview did not settle. Before: $before. After: $after. " +
                        "status=$feedback, filesUnchanged=$filesUnchanged, accessibility=$accessibility", failure
                )
            }
            compose.onNodeWithTag("regular-panorama-seam-preview").performScrollTo().assertIsDisplayed()
        }
        try {
            val redOffset = .045f
            val firstBytes = source(0, 0)
            val secondBytes = source(42, -3, redOffset)
            val first = sourceFile(firstBytes)
            val second = sourceFile(secondBytes)
            val sentinel = byteArrayOf(31, 11, 99, 3)
            val destination = sourceFile(sentinel)
            val pickers = PanoramaPickers()
            fun choose() {
                option("Stitch panorama…")
                tap("Choose panorama shots…")
                compose.waitUntil(15_000) { pickers.ready }
                compose.runOnIdle { pickers.deliver(listOf(first, second)) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                }
            }
            val submitTag = "regular-panorama-stitch-submit"
            val submit = compose.onNodeWithTag(submitTag)
            data class FirstSubmitUi(
                val id: Int?, val ready: Boolean, val feedback: String?, val label: String?, val details: String
            )
            fun firstSubmitUi(): FirstSubmitUi? = runCatching {
                val node = compose.onAllNodesWithTag(submitTag).fetchSemanticsNodes().singleOrNull()
                val feedback = compose.onAllNodesWithTag("regular-panorama-status").fetchSemanticsNodes()
                    .singleOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                val label = node?.config?.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                val shown = node != null && submit.isDisplayed()
                val enabled = node != null && !node.config.contains(SemanticsProperties.Disabled)
                val window = compose.runOnIdle {
                    val decor = mountedActivity.window.decorView
                    val frame = Rect().also(decor::getWindowVisibleDisplayFrame)
                    val insets = ViewCompat.getRootWindowInsets(decor)
                    val ime = WindowInsetsCompat.Type.ime()
                    "window=${decor.width}x${decor.height}, frame=${frame.toShortString()}, " +
                        "focus=${decor.hasWindowFocus()}, IME=${insets?.isVisible(ime)}/${insets?.getInsets(ime)?.bottom}"
                }
                val visibleNotices = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                    .fetchSemanticsNodes().asSequence()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().asSequence() }
                    .map { it.text }
                    .filter { it.contains("panorama", ignoreCase = true) || it.contains("source", ignoreCase = true) ||
                        it.contains("could not", ignoreCase = true) || it.contains("unavailable", ignoreCase = true) }
                    .distinct().take(6).map { it.take(110) }.toList()
                FirstSubmitUi(node?.id, shown && enabled, feedback, label,
                    "shown=$shown enabled=$enabled bounds=${node?.boundsInWindow} $window notices=$visibleNotices")
            }.getOrNull()
            fun firstSubmitStageFiles(): List<String>? = runCatching {
                if (!directory.exists()) emptyList()
                else checkNotNull(directory.listFiles())
                    .filter { it.name.endsWith(".gzpano") || (it.name.startsWith("stage-") && it.name.endsWith(".part")) }
                    .map { "${it.name}:${it.length()}:${it.lastModified()}" }.sorted()
            }.getOrNull()
            fun firstSubmitOwner(): Pair<String, NativeRegularState?>? = runCatching {
                runBlocking {
                    val catalog = (store.recover() as? NativeWorkResult.Ok)?.value ?: return@runBlocking null
                    val active = catalog.active?.ref
                    val owner = if (active == null) null else {
                        (store.load(active) as? NativeWorkResult.Ok)?.value?.state?.regular ?: return@runBlocking null
                    }
                    "rev=${catalog.revision} active=${active?.id} owner=${owner?.ownerId} " +
                        "contentRev=${owner?.contentRevision} format=${owner?.precisionFormat} " +
                        "sourceSha=${owner?.precision?.sha256}" to owner
                }
            }.getOrNull()
            fun originalWitness(uri: Uri, expected: ByteArray): Pair<Boolean, String> = runCatching {
                DataInputStream(requireNotNull(resolver.openInputStream(uri))).use { input ->
                    val actual = ByteArray(expected.size)
                    input.readFully(actual)
                    val exact = input.read() == -1 && expected.contentEquals(actual)
                    exact to "${actual.size} bytes, SHA256=${sha(actual)}, exact=$exact"
                }
            }.getOrElse { false to (it.javaClass.simpleName + ": " + it.message.orEmpty().take(120)) }
            fun firstSubmitSources() = listOf(originalWitness(first, firstBytes), originalWitness(second, secondBytes))

            var result: NativeRegularState? = null
            withEditor(pickers) {
                choose()
                val before = firstSubmitUi()
                val beforeStages = firstSubmitStageFiles()
                val beforeOwner = firstSubmitOwner()
                val beforeSources = firstSubmitSources()
                Log.i("PanoramaFirstStitch", "before physical submit: ui=$before owner=${beforeOwner?.first} " +
                    "stages=${beforeStages?.take(8)} sources=$beforeSources")
                touch(submitTag)
                val prior = try {
                    awaitRegular(store) { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                } catch (failure: ComposeTimeoutException) {
                    val after = firstSubmitUi()
                    val afterStages = firstSubmitStageFiles()
                    val afterOwner = firstSubmitOwner()
                    val afterSources = firstSubmitSources()
                    val noStartObserved = listOf(before, after).all {
                        it?.ready == true && it.feedback == null && it.label == "Stitch and open"
                    } && before?.id != null && before.id == after?.id &&
                        beforeStages != null && beforeStages == afterStages &&
                        beforeOwner != null && beforeOwner == afterOwner &&
                        beforeSources == afterSources && afterSources.all { it.first }
                    val diagnostic = if (noStartObserved) runCatching {
                        // This second, semantic route diagnoses delivery only. The physical submit still failed.
                        Log.i("PanoramaFirstStitch", "diagnostic-only semantic submit after the physical timeout")
                        submit.assertIsDisplayed().assertIsEnabled().performClick()
                        compose.waitUntil(5_000) {
                            val phase = firstSubmitUi()
                            (phase?.feedback != null && phase.feedback != "Aligning and stitching…") ||
                                (phase != null && phase.label == null &&
                                    firstSubmitOwner()?.second?.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT)
                        }
                        "settled"
                    }.getOrElse { "no settled semantic result: ${it.javaClass.simpleName}" }
                    else "semantic submit skipped after a visible transition or unverified observations"
                    val semanticOwner = if (noStartObserved) firstSubmitOwner() else null
                    listOfNotNull(afterOwner?.second, semanticOwner?.second).forEach {
                        if (it.ownerId != beforeOwner?.second?.ownerId &&
                            it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT) nativeFiles += it.uri
                    }
                    val message = "physical timeout: after=$after owner=${afterOwner?.first} " +
                        "stages=${afterStages?.take(8)} sources=$afterSources noStart=$noStartObserved " +
                        "diagnostic=$diagnostic semanticUi=${if (noStartObserved) firstSubmitUi() else null} " +
                        "semanticOwner=${semanticOwner?.first} semanticStages=${if (noStartObserved) firstSubmitStageFiles()?.take(8) else null}"
                    Log.i("PanoramaFirstStitch", message)
                    failure.addSuppressed(AssertionError(message))
                    throw failure
                }
                Log.i("PanoramaFirstStitch", "physical submit opened: ui=${firstSubmitUi()} owner=${prior.ownerId} " +
                    "sourceSha=${prior.precision?.sha256} stages=${firstSubmitStageFiles()?.take(8)}")
                nativeFiles += prior.uri
                val retained = stages()
                assertEquals(1, (retained - otherStages).size)
                waitText("Panorama · Planar stitch")
                choose()
                feather("49")
                compose.onNodeWithTag("regular-panorama-seam-preview-action").assertIsDisplayed().assertIsNotEnabled()
                compose.onNodeWithTag("regular-panorama-stitch-submit").assertIsDisplayed().assertIsNotEnabled()
                assertEquals(retained, stages())
                feather("0")
                preview()
                val equalFile = (stages() - retained).single()
                val equal = equalFile.inputStream().use { RegularPanoramaSource.open(it) }
                assertEquals(0, equal.recipe.feather)
                val row = FloatArray(114 * 4)
                equal.copyRow(23, row)
                assertEquals(scene(43, 20) + redOffset / 2f, row[43 * 4], .00015f)

                replace(second, source(42, -3, .035f))
                touch("regular-panorama-stitch-submit")
                val changedShot = "A previewed shot changed or became unavailable. Build a new preview."
                waitText(changedShot)
                compose.onNodeWithText(changedShot).assertIsDisplayed()
                assertEquals(retained, stages())
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                replace(second, secondBytes)

                preview()
                assertEquals(1, (stages() - retained).size)
                compose.onNodeWithText("Cancel").assertIsDisplayed().performTouchInput { click(center) }
                waitText("Panorama · Planar stitch")
                assertEquals(retained, stages())
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })

                choose()
                feather("0")
                preview()
                feather("48")
                compose.onNodeWithTag("regular-panorama-seam-preview").assertDoesNotExist()
                assertEquals(retained, stages())
                preview()
                val wideFile = (stages() - retained).single()
                val previewSha = sha(wideFile.readBytes())
                touch("regular-panorama-stitch-submit")
                val opened = awaitRegular(store) { it.ownerId != prior.ownerId &&
                    it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                nativeFiles += opened.uri
                result = opened
                val identity = requireNotNull(opened.precision)
                assertEquals(previewSha, identity.sha256)
                val wide = bytes(opened.uri).inputStream().use { RegularPanoramaSource.open(it, identity) }
                assertEquals(48, wide.recipe.feather)
                assertEquals(equal.recipe.inputs, wide.recipe.inputs)
                assertEquals(equal.recipe.bounds, wide.recipe.bounds)
                waitText("Panorama · Planar stitch")
                openInspection()
                compose.onNodeWithText("Seam feather · 48 px").assertIsDisplayed()
                tap("Close")

                option("Export image…")
                compose.waitUntil(15_000) { pickers.outputReady }
                assertArrayEquals(sentinel, bytes(destination))
                compose.runOnIdle { pickers.deliverOutput(destination) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Saved 114 × 63 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val decoded = independentRgba16(bytes(destination), 114, 63)
                fun sample(x: Int, y: Int, channel: Int): Int {
                    val index = y * (1 + 114 * 8) + 1 + x * 8 + channel * 2
                    return ((decoded[index].toInt() and 255) shl 8) or (decoded[index + 1].toInt() and 255)
                }
                fun srgb16(linear: Float): Int =
                    ((1.055 * linear.toDouble().pow(1.0 / 2.4) - .055) * 65535).roundToInt()
                fun assertRed(expected: Float, x: Int, y: Int) {
                    assertEquals(srgb16(expected).toDouble(), sample(x, y, 0).toDouble(), 2.0)
                }
                // World (43.5,20.5) samples an edge distance of 20.5 px in shot 1 and 1.5 px in shot 2.
                assertRed(scene(43, 20) + redOffset * (1.5f / 22f), 43, 23)
                assertRed(scene(20, 20), 20, 23)
                assertRed(scene(98, 20) + redOffset, 98, 23)
                assertEquals(65535, sample(43, 23, 3))
                assertEquals(0, sample(0, 0, 3))

                option("Save project")
                waitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Panorama seam fixture")
                tap("Save")
                waitText("Project saved on your phone")
                val named = requireNotNull(ProjectStore.loadNamed(storage, "Panorama seam fixture"))
                awaitRegular(store) { it.ownerId == opened.ownerId && it.savedRef == named.project }
            }
            val priorOpen = requireNotNull(result)
            withEditor(PanoramaPickers()) {
                waitText("Panorama · Planar stitch")
                val reopened = awaitRegular(store) { it.savedRef != null && it.precision == priorOpen.precision }
                assertEquals(priorOpen.uri, reopened.uri)
                openInspection()
                compose.onNodeWithText("Seam feather · 48 px").assertIsDisplayed()
                tap("Close")
            }
            assertArrayEquals(firstBytes, bytes(first))
            assertArrayEquals(secondBytes, bytes(second))
        } finally {
            (media + nativeFiles).forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    @Test fun retainedPanoramaReblendPublishesACopyAndRestoresTheExactPreviousWorkingDraft() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "r09-panorama-reblend-").toFile()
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
        val media = mutableListOf<Uri>()
        val directory = File(target.filesDir, "regular-panorama-v1")
        fun artifacts(): Set<File> = directory.listFiles().orEmpty()
            .filter { it.name.endsWith(".gzpano") }.toSet()
        val suiteArtifacts = artifacts()
        fun replace(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }
        fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun fixture(payload: ByteArray, tiff: Boolean = false): Uri {
            val collection = if (tiff) MediaStore.Downloads.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val extension = if (tiff) ".tif" else ".png"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-panorama-reblend-" + UUID.randomUUID() + extension)
                put(MediaStore.MediaColumns.MIME_TYPE, if (tiff) "image/tiff" else "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return requireNotNull(resolver.insert(collection, values)).also { uri ->
                media += uri
                replace(uri, payload)
            }
        }

        var beforePublish: (suspend () -> Unit)? = null
        fun withEditor(pickers: PanoramaPickers, action: () -> Unit) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalContext provides isolated(activity),
                            LocalActivityResultRegistryOwner provides pickers
                        ) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                PhotoEditorScreen(recoverStandaloneRegular = true, beforeNativeOpenPublication = {
                                    val pending = beforePublish
                                    beforePublish = null
                                    pending?.invoke()
                                    Unit
                                })
                            }
                        }
                    }
                }
                action()
            }
        }
        fun touch(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        fun prepareReblend(): File {
            val priorFiles = artifacts()
            openInspection()
            compose.onNodeWithTag("regular-panorama-reblend-open").performScrollTo().assertIsDisplayed()
                .performTouchInput { click(center) }
            compose.onNodeWithTag("regular-panorama-reblend-feather").performScrollTo()
                .performTextReplacement("0")
            touch("regular-panorama-reblend-render")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("regular-panorama-reblend-preview").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("regular-panorama-reblend-preview").performScrollTo().assertIsDisplayed()
            return (artifacts() - priorFiles).single()
        }
        fun save(name: String) {
            option("Save project")
            waitText("Save editable project")
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            tap("Save")
            waitText("Project saved on your phone")
        }
        fun catalog() = runBlocking { (store.recover() as NativeWorkResult.Ok).value }
        try {
            val firstBytes = source(0, 0)
            val offset = .045f
            val secondBytes = source(42, -3, offset, tiff = true)
            val alteredBytes = changeTiffResolution(secondBytes)
            val originalTiff = PrecisionTiff16Reader.read(secondBytes.inputStream())
            val alteredTiff = PrecisionTiff16Reader.read(alteredBytes.inputStream())
            assertEquals(originalTiff.info, alteredTiff.info)
            assertEquals(originalTiff.identity.byteLength, alteredTiff.identity.byteLength)
            assertNotEquals(originalTiff.identity.sha256, alteredTiff.identity.sha256)
            val originalRow = FloatArray(originalTiff.info.width * 3)
            val alteredRow = FloatArray(originalRow.size)
            for (y in 0 until originalTiff.info.height) {
                originalTiff.writeLinearRgbRow(y, originalRow)
                alteredTiff.writeLinearRgbRow(y, alteredRow)
                assertArrayEquals(originalRow, alteredRow, 0f)
            }
            val first = fixture(firstBytes)
            val second = fixture(secondBytes, tiff = true)
            val sentinel = byteArrayOf(23, 12, 9)
            val output = fixture(sentinel)
            val originalName = "Prior panorama working copy"
            val revisedName = "Reblended panorama copy"
            val exposure = -.5f
            val edits = EditDocument(grade = Grade(exposure = exposure))
            val pickers = PanoramaPickers()
            lateinit var prior: NativeRegularState
            lateinit var revised: NativeRegularState
            withEditor(pickers) {
                option("Stitch panorama…")
                tap("Choose panorama shots…")
                compose.waitUntil(15_000) { pickers.ready }
                compose.runOnIdle { pickers.deliver(listOf(first, second)) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                }
                touch("regular-panorama-stitch-submit")
                val original = awaitRegular(store) { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                assertNull(original.savedRef)
                val originalBytes = bytes(original.uri)
                DataInputStream(originalBytes.inputStream()).use {
                    assertEquals(0x475A504E, it.readInt())
                    assertEquals(4, it.readUnsignedShort())
                }
                val native = RegularPanoramaSource.open(originalBytes.inputStream(), original.precision)
                assertEquals(listOf(RegularPrecisionFormat.PNG16, RegularPrecisionFormat.TIFF16),
                    native.recipe.inputs.map { it.format })
                assertEquals(listOf(first.toString(), second.toString()), native.recipe.inputs.map { it.uri })
                assertEquals(listOf(sha(firstBytes), sha(secondBytes)), native.recipe.inputs.map { it.identity.sha256 })
                assertEquals(listOf(firstBytes.size.toLong(), secondBytes.size.toLong()),
                    native.recipe.inputs.map { it.identity.byteLength })
                assertEquals(listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(42, -3)),
                    native.recipe.inputs.map { it.position })
                waitText("Panorama · Planar stitch")
                save(originalName)
                val named = requireNotNull(ProjectStore.loadNamed(storage, originalName))
                assertEquals(originalName, named.project.name)
                awaitRegular(store) { it.savedRef == named.project }
                compose.onNodeWithContentDescription("Adjust Exposure")
                    .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(exposure)) }
                prior = awaitRegular(store) { it.ownerId == original.ownerId && it.document == edits }
                assertEquals(named.project, prior.savedRef)
                assertEquals(EditDocument(), prior.clean)
                assertEquals(listOf(EditDocument()), prior.history.undo)
                assertArrayEquals(sentinel, bytes(output))

                val oldFiles = artifacts()
                prepareReblend()
                compose.onNodeWithText("Cancel").assertIsDisplayed().performTouchInput { click(center) }
                compose.waitUntil(15_000) { artifacts() == oldFiles }
                tap("Close")
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                assertTrue(catalog().drafts.isEmpty())

                prepareReblend()
                compose.runOnIdle {
                    beforePublish = { withContext(Dispatchers.IO) { replace(second, alteredBytes) } }
                }
                touch("regular-panorama-reblend-adopt")
                waitText("A retained panorama shot changed or became unavailable. Your panorama is unchanged.")
                tap("OK")
                compose.waitUntil(15_000) { artifacts() == oldFiles }
                assertArrayEquals(alteredBytes, bytes(second))
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                assertTrue(catalog().drafts.isEmpty())
                assertArrayEquals(sentinel, bytes(output))
                replace(second, secondBytes)

                prepareReblend()
                val journal = PendingExportJournal(files)
                lateinit var pendingExport: PendingExport
                compose.runOnIdle {
                    beforePublish = {
                        withContext(Dispatchers.IO) {
                            val request = PhotoExportRequest(
                                prior.uri, ExportSettings(format = ImageExportFormat.PNG,
                                    background = ExportBackground.TRANSPARENT),
                                prior.document, prior.precision, prior.precisionFormat
                            )
                            val chooser = journal.begin(ExportWorkspace.PHOTO, request.mime,
                                "original-panorama.png", request.encode(), prior.ownerId)
                            val preparing = requireNotNull(journal.claim(chooser, output))
                            pendingExport = requireNotNull(journal.failed(preparing))
                        }
                    }
                }
                touch("regular-panorama-reblend-adopt")
                waitText("Finish or dismiss the previous export before reblending. Your panorama is unchanged.")
                tap("OK")
                compose.waitUntil(15_000) { artifacts() == oldFiles }
                assertTrue(pendingExport.restoreNativeDraft)
                assertEquals(pendingExport, journal.read(ExportWorkspace.PHOTO))
                assertArrayEquals(sentinel, bytes(output))
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                assertTrue(catalog().drafts.isEmpty())
                assertTrue(journal.discard(pendingExport))

                prepareReblend()
                val preRace = catalog()
                compose.runOnIdle {
                    beforePublish = {
                        val existing = (store.load(requireNotNull(preRace.active).ref) as NativeWorkResult.Ok).value
                        val newer = (store.prepare(existing.state) as NativeWorkResult.Ok).value
                        try {
                            val raced = (store.acknowledge(preRace.revision, newer) as NativeWorkResult.Ok).value
                            assertEquals(preRace.active?.ref?.id, raced.active?.ref?.id)
                            assertTrue(preRace.active?.ref != raced.active?.ref)
                        } finally {
                            store.release(newer)
                        }
                    }
                }
                touch("regular-panorama-reblend-adopt")
                waitText("Could not open the work")
                tap("OK")
                compose.waitUntil(15_000) { artifacts() == oldFiles }
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                assertTrue(catalog().drafts.isEmpty())
                assertEquals(named.project, ProjectStore.loadNamed(storage, originalName)?.project)
            }

            val nextPickers = PanoramaPickers()
            withEditor(nextPickers) {
                waitText("Panorama · Planar stitch")
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                val previewBytes = prepareReblend().readBytes()
                val oldBytes = bytes(prior.uri)
                touch("regular-panorama-reblend-adopt")
                revised = awaitRegular(store) { it.ownerId != prior.ownerId && it.document == edits }
                waitText("Revised panorama opened. Previous panorama kept in working drafts.")
                assertEquals(null, revised.savedRef)
                assertEquals(sha(previewBytes), revised.precision?.sha256)
                assertArrayEquals(previewBytes, bytes(revised.uri))
                assertArrayEquals(oldBytes, bytes(prior.uri))
                val previousSource = RegularPanoramaSource.open(oldBytes.inputStream(), prior.precision)
                val nextSource = RegularPanoramaSource.open(previewBytes.inputStream(), revised.precision)
                assertEquals(previousSource.recipe.direction, nextSource.recipe.direction)
                assertEquals(previousSource.recipe.overlapGuide, nextSource.recipe.overlapGuide)
                assertEquals(previousSource.recipe.bounds, nextSource.recipe.bounds)
                assertEquals(previousSource.recipe.inputs, nextSource.recipe.inputs)
                assertEquals(16, previousSource.recipe.feather)
                assertEquals(0, nextSource.recipe.feather)
                val parked = catalog().drafts.single().ref
                assertEquals(prior, runBlocking { (store.load(parked) as NativeWorkResult.Ok).value.state.regular })
                assertEquals(prior.savedRef, ProjectStore.loadNamed(storage, originalName)?.project)

                option("Export image…")
                compose.waitUntil(15_000) { nextPickers.outputReady }
                assertArrayEquals(sentinel, bytes(output))
                compose.runOnIdle { nextPickers.deliverOutput(output) }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Saved 114 × 63 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val decoded = independentRgba16(bytes(output), 114, 63)
                fun sample(x: Int, y: Int, c: Int): Int {
                    val index = y * (1 + 114 * 8) + 1 + x * 8 + c * 2
                    return ((decoded[index].toInt() and 255) shl 8) or (decoded[index + 1].toInt() and 255)
                }
                fun assertRed(sceneRed: Float, x: Int) {
                    val exposed = sceneRed.toDouble() / sqrt(2.0)
                    val expected = ((1.055 * exposed.pow(1.0 / 2.4) - .055) * 65535).roundToInt()
                    assertEquals(expected.toDouble(), sample(x, 23, 0).toDouble(), 2.0)
                }
                assertRed(scene(43, 20) + offset / 2f, 43)
                assertRed(scene(20, 20), 20)
                assertRed(scene(98, 20) + offset, 98)
                assertEquals(65535, sample(43, 23, 3))
                assertEquals(0, sample(0, 0, 3))

                save(revisedName)
                val named = requireNotNull(ProjectStore.loadNamed(storage, revisedName))
                assertEquals(revisedName, named.project.name)
                revised = awaitRegular(store) { it.ownerId == revised.ownerId && it.savedRef == named.project }
            }

            withEditor(PanoramaPickers()) {
                waitText("Panorama · Planar stitch")
                assertEquals(revised, awaitRegular(store) { it.ownerId == revised.ownerId })
                openInspection()
                compose.onNodeWithText("Seam feather · 0 px").assertIsDisplayed()
                tap("Close")
                option("Open project…")
                waitText(revisedName)
                compose.onNodeWithText(revisedName, substring = false).performScrollTo().performClick()
                tap("Open project")
                val reopened = awaitRegular(store) {
                    it.ownerId != revised.ownerId && it.savedRef == revised.savedRef && it.precision == revised.precision
                }
                assertEquals(revised.uri, reopened.uri)
                openInspection()
                compose.onNodeWithText("Seam feather · 0 px").assertIsDisplayed()
                tap("Close")
                option("Open project…")
                tap("Photo working draft")
                assertEquals(prior, awaitRegular(store) { it.ownerId == prior.ownerId })
                openInspection()
                compose.onNodeWithText("Seam feather · 16 px").assertIsDisplayed()
                tap("Close")
                assertEquals(prior.savedRef, ProjectStore.loadNamed(storage, originalName)?.project)
                assertEquals(revised.savedRef, ProjectStore.loadNamed(storage, revisedName)?.project)
            }
            assertArrayEquals(firstBytes, bytes(first))
            assertArrayEquals(secondBytes, bytes(second))
        } finally {
            media.forEach { resolver.delete(it, null, null) }
            (artifacts() - suiteArtifacts).forEach { it.delete() }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    @Test fun shotPositionNudgesMoveAnExportedLandmarkAndKeepBothNamedPanoramas() =
        verifyPanoramaReblend(manualSeam = false)

    @Test fun manualSeamMovesBlendOwnershipAndReopensBothNamedPanoramas() =
        verifyPanoramaReblend(manualSeam = true)

    private fun verifyPanoramaReblend(manualSeam: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureRoot = File(context.filesDir, "regular-hdr-v1").apply { check(isDirectory || mkdirs()) }
        val fixtures = Files.createTempDirectory(fixtureRoot.toPath(), "panorama-placement-").toFile()
        val nativeRoot = File(context.filesDir, "regular-panorama-v1")
        fun artifacts() = nativeRoot.listFiles()?.filter { it.extension == "gzpano" }?.toSet().orEmpty()
        val inheritedArtifacts = artifacts()
        fun png(name: String, bytes: ByteArray): Uri {
            val file = File(fixtures, "$name.png").apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
        }
        fun tapTag(tag: String, scroll: Boolean = false) {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun previewMovedShot(editor: RegularDngEditor) {
            editor.openMountedPhotoOption("Panorama placement")
            tapTag("regular-panorama-reblend-open", scroll = true)
            if (manualSeam) {
                tapTag("regular-panorama-manual-seam", scroll = true)
                fun setSlider(tag: String, value: Float) {
                    compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
                }
                setSlider("regular-panorama-seam-position", 60f)
                setSlider("regular-panorama-manual-feather", 0f)
                compose.onNodeWithText("Hard seam").performScrollTo().assertIsDisplayed()
            } else {
                tapTag("regular-panorama-adjust-shot", scroll = true)
                assertTrue(compose.onAllNodesWithText("Shot 1", substring = false).fetchSemanticsNodes().isEmpty())
                tapTag("regular-panorama-adjust-left", scroll = true)
                compose.onNodeWithTag("regular-panorama-adjust-left").assertIsDisplayed().assertIsNotEnabled()
                repeat(3) { tapTag("regular-panorama-adjust-right", scroll = true) }
                repeat(4) { tapTag("regular-panorama-adjust-down", scroll = true) }
                compose.onNodeWithText("X 44 px").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Y 1 px").performScrollTo().assertIsDisplayed()
            }
            tapTag("regular-panorama-reblend-render")
            val preview = compose.onNodeWithTag("regular-panorama-reblend-preview")
            fun failure() = compose.onAllNodesWithTag("regular-panorama-reblend-status").fetchSemanticsNodes()
                .singleOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-panorama-reblend-preview").fetchSemanticsNodes().isNotEmpty() ||
                        failure() != null
                }
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError("Panorama Preview did not settle after the physical tap. Status: ${failure()}", timeout)
            }
            assertNull("Panorama Preview failed", failure())
            preview.performScrollTo().assertIsDisplayed()
        }
        fun sample(rows: ByteArray, width: Int, x: Int, y: Int, channel: Int): Int {
            val offset = y * (1 + width * 8) + 1 + x * 8 + channel * 2
            return ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
        }

        fun expectedSrgb(linear: Float): Double {
            val value = linear.toDouble()
            val encoded = if (value <= .0031308) 12.92 * value
                else 1.055 * Math.pow(value, 1.0 / 2.4) - .055
            return encoded * 65_535
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val redOffset = if (manualSeam) .045f else 0f
                val leftBytes = source(0, 0)
                val rightBytes = source(42, -3, redOffset)
                val left = png("left", leftBytes)
                val right = png("right", rightBytes)
                val marker = byteArrayOf(29, 12, 66)
                val before = png("original-output", marker)
                val after = png("revised-output", marker)
                val originalName = "Original shot placement"
                val revisedName = "Adjusted shot placement"
                lateinit var prior: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var priorBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(listOf(left, right))
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                    }
                    tapTag("regular-panorama-stitch-submit")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.waitText("Panorama · Planar stitch")
                    editor.saveProject(originalName, scrollToCommand = true)
                    val originalSaved = requireNotNull(ProjectStore.loadNamed(workspace.storage, originalName))
                    prior = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == originalSaved.project }
                    priorBytes = workspace.read(prior.uri)
                    val original = RegularPanoramaSource.open(priorBytes.inputStream(), prior.precision)
                    val reference = RegularPanoramaSource.Position(0, 0)
                    assertEquals(listOf(reference, RegularPanoramaSource.Position(42, -3)), original.recipe.inputs.map { it.position })
                    assertEquals(listOf(left.toString(), right.toString()), original.recipe.inputs.map { it.uri })
                    assertEquals(listOf(sha(leftBytes), sha(rightBytes)), original.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(RegularPanoramaMerge.Bounds(0, -3, 114, 63), original.recipe.bounds)
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(before) { assertArrayEquals(marker, workspace.read(before)) }
                    editor.waitText("Saved 114 × 63 · 16-bit PNG", substring = true)
                    val beforeRows = independentRgba16(workspace.read(before), 114, 63)
                    // Right shot local (40, 20) was generated at scene (82, 17), with linear red .5765.
                    assertEquals(expectedSrgb(scene(82, 17) + redOffset),
                        sample(beforeRows, 114, 82, 20, 0).toDouble(), 2.0)
                    assertNull(original.recipe.seamPercent)
                    assertEquals(1, DataInputStream(priorBytes.inputStream()).use { it.readInt(); it.readUnsignedShort() })
                    assertEquals(65535, sample(beforeRows, 114, 82, 20, 3))

                    val priorFiles = artifacts()
                    previewMovedShot(editor)
                    assertEquals(1, (artifacts() - priorFiles).size)
                    compose.onNodeWithText("Cancel").assertIsDisplayed().performTouchInput { click(center) }
                    compose.waitUntil(15_000) { artifacts() == priorFiles }
                    tap("Close")
                    assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })
                    assertArrayEquals(priorBytes, workspace.read(prior.uri))

                    previewMovedShot(editor)
                    val previewBytes = (artifacts() - priorFiles).single().readBytes()
                    tapTag("regular-panorama-reblend-adopt")
                    val adopted = editor.awaitRegular {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    editor.waitText("Revised panorama opened. Previous panorama kept in working drafts.")
                    assertEquals(null, adopted.savedRef)
                    assertEquals(prior.document, adopted.document)
                    revisedBytes = workspace.read(adopted.uri)
                    assertArrayEquals(previewBytes, revisedBytes)
                    val adjusted = RegularPanoramaSource.open(revisedBytes.inputStream(), adopted.precision)
                    if (manualSeam) {
                        assertEquals(original.recipe.bounds, adjusted.recipe.bounds)
                        assertEquals(original.recipe.inputs, adjusted.recipe.inputs)
                        assertEquals(60, adjusted.recipe.seamPercent)
                        assertEquals(0, adjusted.recipe.feather)
                        assertEquals(2, DataInputStream(revisedBytes.inputStream()).use {
                            it.readInt()
                            it.readUnsignedShort()
                        })
                    } else {
                        assertEquals(RegularPanoramaMerge.Bounds(0, 0, 116, 61), adjusted.recipe.bounds)
                        assertEquals(original.recipe.feather, adjusted.recipe.feather)
                        assertEquals(original.recipe.inputs.first(), adjusted.recipe.inputs.first())
                        assertEquals(original.recipe.inputs[1].copy(position = RegularPanoramaSource.Position(44, 1)),
                            adjusted.recipe.inputs[1])
                    }
                    assertArrayEquals(priorBytes, workspace.read(prior.uri))
                    val parked = (runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value.drafts.single().ref
                    assertEquals(prior, (runBlocking { workspace.store.load(parked) } as NativeWorkResult.Ok).value.state.regular)

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(after) { assertArrayEquals(marker, workspace.read(after)) }
                    if (manualSeam) {
                        editor.waitText("Saved 114 × 63 · 16-bit PNG", substring = true)
                        val rows = independentRgba16(workspace.read(after), 114, 63)
                        // Shot overlap is world x ∈ [42, 72). A 60% seam switches at x = 60.
                        assertEquals(expectedSrgb(scene(50, 17)), sample(rows, 114, 50, 20, 0).toDouble(), 2.0)
                        assertEquals(expectedSrgb(scene(58, 17)), sample(rows, 114, 58, 20, 0).toDouble(), 2.0)
                        assertEquals(expectedSrgb(scene(61, 17) + redOffset),
                            sample(rows, 114, 61, 20, 0).toDouble(), 2.0)
                        assertNotEquals(sample(beforeRows, 114, 50, 20, 0), sample(rows, 114, 50, 20, 0))
                        assertEquals(sample(beforeRows, 114, 82, 20, 0), sample(rows, 114, 82, 20, 0))
                        assertEquals(65535, sample(rows, 114, 57, 20, 3))
                        assertEquals(0, sample(rows, 114, 3, 0, 3))
                    } else {
                        editor.waitText("Saved 116 × 61 · 16-bit PNG", substring = true)
                        val afterRows = independentRgba16(workspace.read(after), 116, 61)
                        assertEquals(51357.0, sample(afterRows, 116, 84, 21, 0).toDouble(), 2.0)
                        assertEquals(65535, sample(afterRows, 116, 84, 21, 3))
                        // New source local (38, 19) at the old output location has linear red .3675.
                        assertEquals(41955.0, sample(afterRows, 116, 82, 20, 0).toDouble(), 2.0)
                        assertEquals(0, sample(afterRows, 116, 115, 0, 3))
                    }

                    editor.saveProject(revisedName, scrollToCommand = true)
                    val revisedSaved = requireNotNull(ProjectStore.loadNamed(workspace.storage, revisedName))
                    revised = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == revisedSaved.project }
                }, afterRecreate = { editor ->
                    assertEquals(revised, editor.awaitRegular { it.ownerId == revised.ownerId && it.savedRef == revised.savedRef })
                    editor.openProject(originalName, restoredPhoto = true)
                    val reopenedPrior = editor.awaitRegular { it.savedRef == prior.savedRef && it.precision == prior.precision }
                    assertArrayEquals(priorBytes, workspace.read(reopenedPrior.uri))
                    editor.openProject(revisedName, restoredPhoto = true)
                    val reopenedRevised = editor.awaitRegular { it.savedRef == revised.savedRef && it.precision == revised.precision }
                    assertArrayEquals(revisedBytes, workspace.read(reopenedRevised.uri))
                    assertEquals(prior.savedRef, ProjectStore.loadNamed(workspace.storage, originalName)?.project)
                    assertEquals(revised.savedRef, ProjectStore.loadNamed(workspace.storage, revisedName)?.project)
                })
                assertArrayEquals(leftBytes, workspace.read(left))
                assertArrayEquals(rightBytes, workspace.read(right))
            }
        } finally {
            (artifacts() - inheritedArtifacts).forEach { it.delete() }
            fixtures.deleteRecursively()
        }
    }

    @Test fun savedPanoramaTurnsOnlyShotTwoAndKeepsItsNamedAndEmbeddedPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.applicationContext.filesDir, "regular-panorama-v1")
        fun artifacts() = nativeRoot.listFiles()?.filter { it.extension == "gzpano" }?.toSet().orEmpty()
        val inherited = artifacts()
        val leftBytes = source(0, 0)
        val rightBytes = source(42, -3, turnMarker = true)
        val photoBytes = mapOf(sha(leftBytes) to leftBytes, sha(rightBytes) to rightBytes)
        val untouched = byteArrayOf(27, 51, 93)
        val originalName = "Original two-shot panorama"
        val turnedName = "Turned second panorama shot"
        val positions = listOf(RegularPanoramaSource.Position(0, 0), RegularPanoramaSource.Position(42, -3))
        val turnedBounds = RegularPanoramaMerge.Bounds(0, -7, 117, 68)
        var imported: Uri? = null

        fun touch(tag: String, scroll: Boolean = false) {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun awaitOptions() {
            val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
            compose.waitUntil(15_000) { options.isDisplayed() }
        }

        fun previewTurn(editor: RegularDngEditor) {
            editor.openMountedPhotoOption("Panorama placement")
            touch("regular-panorama-reblend-open", scroll = true)
            touch("regular-panorama-turn-open", scroll = true)
            repeat(5) { touch("regular-panorama-turn-right", scroll = true) }
            compose.onNodeWithText("Shot 2 turn · +5°", substring = false).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("regular-panorama-turn-right").performScrollTo().assertIsNotEnabled()
            assertTrue(compose.onAllNodesWithTag("regular-panorama-manual-seam").fetchSemanticsNodes().isEmpty())
            touch("regular-panorama-reblend-render")
            val preview = compose.onNodeWithTag("regular-panorama-reblend-preview")
            fun failure() = compose.onAllNodesWithTag("regular-panorama-reblend-status").fetchSemanticsNodes()
                .singleOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("regular-panorama-reblend-preview").fetchSemanticsNodes().isNotEmpty() ||
                        failure() != null
                }
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError("Panorama turn preview did not settle. Status ${failure()}", timeout)
            }
            assertNull("Panorama turn preview failed", failure())
            preview.performScrollTo().assertIsDisplayed()
        }

        fun export(editor: RegularDngEditor, workspace: RegularDngWorkspace, output: Uri, width: Int, height: Int): ByteArray {
            editor.openMountedPhotoOption("Export image…")
            editor.deliverPngExport(output) { assertArrayEquals(untouched, workspace.read(output)) }
            editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
            return independentRgba16(workspace.read(output), width, height)
        }

        fun sample(rows: ByteArray, width: Int, x: Int, y: Int, channel: Int): Int {
            val index = y * (1 + width * 8) + 1 + (x * 4 + channel) * 2
            return ((rows[index].toInt() and 255) shl 8) or (rows[index + 1].toInt() and 255)
        }

        try {
            RegularDngWorkspace(context).use { sender ->
                val left = sender.png("turn-left-original", leftBytes)
                val right = sender.png("turn-right-original", rightBytes)
                val before = sender.png("turn-original-export", untouched)
                val after = sender.png("turn-reopened-export", untouched)
                val archive = sender.photoPackage("turned-panorama")
                lateinit var prior: NativeRegularState
                lateinit var saved: NativeRegularState
                lateinit var originalMaster: ByteArray
                lateinit var turnedMaster: ByteArray
                lateinit var originalRows: ByteArray
                lateinit var turnedRows: ByteArray
                lateinit var recipe: RegularPanoramaSource.Recipe
                sender.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(listOf(left, right))
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-move-up-1").fetchSemanticsNodes().isNotEmpty()
                    }
                    touch("regular-panorama-stitch-submit")
                    val stitched = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.saveProject(originalName, scrollToCommand = true)
                    val originalRef = requireNotNull(ProjectStore.loadNamed(sender.storage, originalName)).project
                    prior = editor.awaitRegular { it.ownerId == stitched.ownerId && it.savedRef == originalRef }
                    originalMaster = sender.read(prior.uri)
                    val original = RegularPanoramaSource.open(originalMaster.inputStream(), prior.precision).recipe
                    assertEquals(1, originalMaster[5].toInt())
                    assertEquals(positions, original.inputs.map { it.position })
                    assertEquals(listOf(sha(leftBytes), sha(rightBytes)), original.inputs.map { it.identity.sha256 })
                    assertEquals(0, original.turnDegrees)
                    originalRows = export(editor, sender, before, 114, 63)
                    assertEquals(65_535, sample(originalRows, 114, 104, 7, 0))

                    val beforeTurn = artifacts()
                    previewTurn(editor)
                    assertEquals(1, (artifacts() - beforeTurn).size)
                    compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed()
                        .performTouchInput { click(center) }
                    compose.waitUntil(15_000) { artifacts() == beforeTurn }
                    tap("Close")
                    assertEquals(prior, editor.awaitRegular { it.ownerId == prior.ownerId })
                    assertArrayEquals(originalMaster, sender.read(prior.uri))

                    previewTurn(editor)
                    val preview = (artifacts() - beforeTurn).single().readBytes()
                    touch("regular-panorama-reblend-adopt")
                    editor.waitText("Revised panorama opened. Previous panorama kept in working drafts.")
                    val adopted = editor.awaitRegular {
                        it.ownerId != prior.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    assertNull(adopted.savedRef)
                    assertEquals(prior.document, adopted.document)
                    turnedMaster = sender.read(adopted.uri)
                    assertArrayEquals(preview, turnedMaster)
                    assertEquals(7, turnedMaster[5].toInt())
                    recipe = RegularPanoramaSource.open(turnedMaster.inputStream(), adopted.precision).recipe
                    assertEquals(turnedBounds, recipe.bounds)
                    assertEquals(original.feather, recipe.feather)
                    assertEquals(original.overlapGuide, recipe.overlapGuide)
                    assertEquals(original.direction, recipe.direction)
                    assertEquals(listOf(original.inputs.first(), original.inputs[1].copy(turnDegrees = 5)), recipe.inputs)
                    assertTrue(recipe.seamPositions().isEmpty())
                    editor.saveProject(turnedName, scrollToCommand = true)
                    val turnedRef = requireNotNull(ProjectStore.loadNamed(sender.storage, turnedName)).project
                    saved = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == turnedRef }
                }, afterRecreate = { editor ->
                    val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef }
                    editor.openProject(originalName, restoredPhoto = true)
                    val old = editor.awaitRegular {
                        it.ownerId != cold.ownerId && it.savedRef == prior.savedRef && it.precision == prior.precision
                    }
                    assertArrayEquals(originalMaster, sender.read(old.uri))
                    editor.openProject(turnedName, restoredPhoto = true)
                    val reopened = editor.awaitRegular {
                        it.ownerId != old.ownerId && it.savedRef == saved.savedRef && it.precision == saved.precision
                    }
                    assertArrayEquals(turnedMaster, sender.read(reopened.uri))
                    assertEquals(recipe.inputs, RegularPanoramaSource.open(turnedMaster.inputStream(), reopened.precision).recipe.inputs)
                    editor.openMountedPhotoOption("Panorama placement")
                    compose.onNodeWithText("Turn 5°", substring = true).performScrollTo().assertIsDisplayed()
                    touch("regular-panorama-reblend-open", scroll = true)
                    compose.onNodeWithTag("regular-panorama-manual-seam").performScrollTo().assertIsNotEnabled()
                    compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed().performTouchInput { click(center) }
                    tap("Close")
                    turnedRows = export(editor, sender, after, 117, 68)

                    // At +5° the relocated marker covers world pixel (106,6). The new top edge is -7.
                    assertEquals(65_535, sample(turnedRows, 117, 106, 13, 0))
                    assertEquals(0, sample(turnedRows, 117, 106, 13, 1))
                    assertEquals(65_535, sample(turnedRows, 117, 106, 13, 3))
                    assertEquals(35_199.0, sample(turnedRows, 117, 104, 11, 0).toDouble(), 2.0)
                    assertEquals(65_535, sample(turnedRows, 117, 104, 11, 3))
                    repeat(4) { assertEquals(0, sample(turnedRows, 117, 114, 1, it)) }
                    for (y in 0 until 60) for (x in 0 until 36) repeat(4) { channel ->
                        assertEquals(sample(originalRows, 114, x, y + 3, channel),
                            sample(turnedRows, 117, x, y + 7, channel))
                    }
                    awaitOptions()
                    editor.sendPhotoPackage(archive)
                    editor.waitText("Photo package saved")
                })

                val portable = sender.read(archive)
                val magic = "GZREGULAR-PHOTO-6\n".toByteArray(Charsets.US_ASCII)
                assertArrayEquals(magic, portable.copyOfRange(0, magic.size))
                RegularDngWorkspace(context).use { receiving ->
                    val delivered = receiving.png("turn-embedded-export", untouched)
                    receiving.withEditor(compose) { editor ->
                        editor.waitText("Choose Options → New Photo to begin.")
                        awaitOptions()
                        editor.openPhotoPackage(archive)
                        editor.waitText("Photo package opened")
                        val restored = editor.awaitRegular {
                            it.uri.authority == context.packageName + ".nativework" &&
                                it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                        }
                        imported = restored.uri
                        assertNotEquals(saved.ownerId, restored.ownerId)
                        assertNull(restored.savedRef)
                        val restoredBytes = receiving.read(restored.uri)
                        assertEquals(7, restoredBytes[5].toInt())
                        val actual = RegularPanoramaSource.open(restoredBytes.inputStream(), restored.precision).recipe
                        assertEquals(turnedBounds, actual.bounds)
                        assertEquals(5, actual.turnDegrees)
                        assertEquals(recipe.inputs, actual.inputs.zip(recipe.inputs).map { (next, original) ->
                            assertNotEquals(original.uri, next.uri)
                            assertArrayEquals(requireNotNull(photoBytes[next.identity.sha256]), receiving.read(Uri.parse(next.uri)))
                            next.copy(uri = original.uri)
                        })
                        assertArrayEquals(turnedRows, export(editor, receiving, delivered, 117, 68))
                    }
                }
                assertEquals(prior.savedRef, ProjectStore.loadNamed(sender.storage, originalName)?.project)
                assertEquals(saved.savedRef, ProjectStore.loadNamed(sender.storage, turnedName)?.project)
                assertArrayEquals(leftBytes, sender.read(left))
                assertArrayEquals(rightBytes, sender.read(right))
                assertArrayEquals(portable, sender.read(archive))
            }
        } finally {
            (artifacts() - inherited).forEach { it.delete() }
            imported?.let { uri ->
                val parts = uri.pathSegments
                check(uri.authority == context.packageName + ".nativework" && parts.size == 3 &&
                    parts.first() == "regular-package-sources" && parts.last() == "original.photo")
                val id = UUID.fromString(parts[1]).toString()
                check(id == parts[1])
                val directory = File(context.applicationContext.filesDir, "regular-package-sources-v1/$id")
                val allowed = setOf("original.photo", "original.sha256", "managed.format") +
                    photoBytes.keys.map { it + ".panorama-input" }
                val owned = requireNotNull(directory.listFiles())
                assertEquals(allowed, owned.map { it.name }.toSet())
                owned.forEach { assertTrue(it.delete()) }
                assertTrue(directory.delete())
            }
        }
    }

    @Test fun threeShotReblendRetainsBothGuidedCorrectionsAndReopensTheirRenderedPlacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-panorama-v1")
        fun artifacts() = nativeRoot.listFiles()?.filter { it.extension == "gzpano" }?.toSet().orEmpty()
        val inherited = artifacts()
        fun touch(tag: String, scroll: Boolean = false) {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun move(direction: String) = touch("regular-panorama-adjust-$direction", scroll = true)
        fun chooseShot(number: Int) = touch("regular-panorama-adjust-select-$number", scroll = true)
        fun assertPosition(x: Int, y: Int) {
            compose.onNodeWithText("X $x px", substring = false).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Y $y px", substring = false).performScrollTo().assertIsDisplayed()
        }
        fun previewBoth(editor: RegularDngEditor) {
            editor.openMountedPhotoOption("Panorama placement")
            touch("regular-panorama-reblend-open", scroll = true)
            touch("regular-panorama-adjust-shot", scroll = true)
            assertPosition(42, -3)
            move("right")
            assertPosition(43, -3)
            // Advancing Shot 2 further would take its step to Shot 3 below the saved guide minimum of 41.
            compose.onNodeWithTag("regular-panorama-adjust-right").performScrollTo().assertIsNotEnabled()
            chooseShot(3)
            assertPosition(84, 0)
            repeat(2) { move("right") }
            repeat(2) { move("down") }
            chooseShot(2)
            assertPosition(43, -3)
            move("right")
            repeat(2) { move("down") }
            assertPosition(44, -1)
            chooseShot(3)
            assertPosition(86, 2)
            touch("regular-panorama-reblend-render")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("regular-panorama-reblend-preview").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("regular-panorama-reblend-preview").performScrollTo().assertIsDisplayed()
        }
        fun sample(rows: ByteArray, x: Int, y: Int, channel: Int): Int {
            val offset = y * (1 + 158 * 8) + 1 + x * 8 + channel * 2
            return ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val originals = listOf(source(0, 0), source(42, -3), source(84, 0))
                val uris = originals.mapIndexed { index, bytes -> workspace.png("three-shot-$index", bytes) }
                val sentinel = byteArrayOf(21, 62, 79)
                val output = workspace.pngInDownloads("three-shot-export", sentinel)
                val baselineName = "Three shot reference"
                val revisedName = "Three shot corrected"
                lateinit var baseline: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(uris)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-move-up-2").fetchSemanticsNodes().isNotEmpty()
                    }
                    touch("regular-panorama-stitch-submit")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.waitText("Panorama · Planar stitch")
                    editor.saveProject(baselineName, scrollToCommand = true)
                    val named = requireNotNull(ProjectStore.loadNamed(workspace.storage, baselineName))
                    baseline = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == named.project }
                    originalBytes = workspace.read(baseline.uri)
                    val original = RegularPanoramaSource.open(originalBytes.inputStream(), baseline.precision)
                    val zero = RegularPanoramaSource.Position(0, 0)
                    assertEquals(listOf(zero, RegularPanoramaSource.Position(42, -3), RegularPanoramaSource.Position(84, 0)),
                        original.recipe.inputs.map { it.position })
                    assertEquals(originals.map(::sha), original.recipe.inputs.map { it.identity.sha256 })

                    val retained = artifacts()
                    previewBoth(editor)
                    assertEquals(1, (artifacts() - retained).size)
                    tap("Cancel")
                    compose.waitUntil(15_000) { artifacts() == retained }
                    tap("Close")
                    assertEquals(baseline, editor.awaitRegular { it.ownerId == baseline.ownerId })
                    assertArrayEquals(originalBytes, workspace.read(baseline.uri))

                    previewBoth(editor)
                    val previewBytes = (artifacts() - retained).single().readBytes()
                    touch("regular-panorama-reblend-adopt")
                    val adopted = editor.awaitRegular {
                        it.ownerId != baseline.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    revisedBytes = workspace.read(adopted.uri)
                    assertArrayEquals(previewBytes, revisedBytes)
                    assertNull(adopted.savedRef)
                    val adjusted = RegularPanoramaSource.open(revisedBytes.inputStream(), adopted.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, -1, 158, 63), adjusted.recipe.bounds)
                    val oldInputs = original.recipe.inputs
                    assertEquals(listOf(oldInputs[0],
                        oldInputs[1].copy(position = RegularPanoramaSource.Position(44, -1)),
                        oldInputs[2].copy(position = RegularPanoramaSource.Position(86, 2))), adjusted.recipe.inputs)
                    assertEquals(original.recipe.feather, adjusted.recipe.feather)
                    assertEquals(baseline.document, adopted.document)
                    assertArrayEquals(originalBytes, workspace.read(baseline.uri))
                    editor.saveProject(revisedName, scrollToCommand = true)
                    val newName = requireNotNull(ProjectStore.loadNamed(workspace.storage, revisedName))
                    revised = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == newName.project }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    assertEquals(revised, editor.awaitRegular { it.ownerId == revised.ownerId && it.savedRef == revised.savedRef })
                    editor.openProject(baselineName, restoredPhoto = true)
                    val old = editor.awaitRegular { it.savedRef == baseline.savedRef && it.precision == baseline.precision }
                    assertArrayEquals(originalBytes, workspace.read(old.uri))
                    editor.openProject(revisedName, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.savedRef == revised.savedRef && it.precision == revised.precision }
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved 158 × 63 · 16-bit PNG", substring = true)
                    val rows = independentRgba16(workspace.read(output), 158, 63)
                    // Shot 2 local (34,20) maps to output (78,20). Shot 3 local (40,20) maps to (126,23).
                    // Independent IEC sRGB 16-bit encodings of the two original scene red values .7305 and .5435.
                    assertEquals(57055.0, sample(rows, 78, 20, 0).toDouble(), 2.0)
                    assertEquals(50024.0, sample(rows, 126, 23, 0).toDouble(), 2.0)
                    assertEquals(65535, sample(rows, 78, 20, 3))
                    assertEquals(65535, sample(rows, 126, 23, 3))
                    assertEquals(0, sample(rows, 157, 0, 3))
                })
                for ((index, uri) in uris.withIndex()) assertArrayEquals(originals[index], workspace.read(uri))
            }
        } finally {
            (artifacts() - inherited).forEach { it.delete() }
        }
    }

    @Test fun savedPanoramaExcludesItsLastShotInASeparateEditableCopy() =
        verifySavedPanoramaEndpointExclusion(excludeFirst = false)

    @Test fun savedPanoramaExcludesItsFirstShotInASeparateEditableCopy() =
        verifySavedPanoramaEndpointExclusion(excludeFirst = true)

    private fun verifySavedPanoramaEndpointExclusion(excludeFirst: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-panorama-v1")
        fun artifacts() = nativeRoot.listFiles()?.filter { it.extension == "gzpano" }?.toSet().orEmpty()
        val inherited = artifacts()
        val excludeFirstTag = "regular-panorama-exclude-first"
        val excludeLastTag = "regular-panorama-exclude-last"
        val excludeTag = if (excludeFirst) excludeFirstTag else excludeLastTag
        val previewTag = "regular-panorama-reblend-preview"
        val renderTag = "regular-panorama-reblend-render"
        val adoptTag = "regular-panorama-reblend-adopt"

        fun touch(tag: String, scroll: Boolean = false) {
            val enabled = hasTestTag(tag) and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(enabled)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun excludeShot() {
            if (excludeFirst) compose.onNodeWithTag(excludeTag).assertTextContains("Exclude first shot")
            touch(excludeTag, scroll = true)
            val selected = compose.onNodeWithTag(excludeTag).fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.Selected)
            assertEquals(true, selected)
        }

        fun previewExclusion() {
            touch(renderTag)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag(previewTag).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag(previewTag).performScrollTo().assertIsDisplayed()
        }

        fun openReblend(editor: RegularDngEditor) {
            editor.openMountedPhotoOption("Panorama placement")
            touch("regular-panorama-reblend-open", scroll = true)
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val firstRedOffset = if (excludeFirst) -.02f else 0f
                val originals = listOf(source(0, 0, redOffset = firstRedOffset), source(42, -3),
                    source(84, 0, redOffset = .045f))
                val uris = originals.mapIndexed { index, bytes -> workspace.png("exclude-shot-$index", bytes) }
                val sentinel = byteArrayOf(21, 62, 79)
                val output = workspace.pngInDownloads("two-shot-copy-export", sentinel)
                val baselineName = "Panorama three-shot base"
                val copyName = "Panorama two-shot copy"
                lateinit var baseline: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray

                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(uris)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-move-up-2").fetchSemanticsNodes().isNotEmpty()
                    }
                    touch("regular-panorama-stitch-submit")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.waitText("Panorama · Planar stitch")
                    editor.saveProject(baselineName, scrollToCommand = true)
                    val baselineRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, baselineName)).project
                    baseline = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == baselineRef }
                    originalBytes = workspace.read(baseline.uri)
                    val original = RegularPanoramaSource.open(originalBytes.inputStream(), baseline.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, -3, 156, 63), original.recipe.bounds)
                    assertEquals(originals.map(::sha), original.recipe.inputs.map { it.identity.sha256 })

                    val retained = artifacts()
                    openReblend(editor)
                    if (excludeFirst) {
                        touch("regular-panorama-adjust-shot", scroll = true)
                        touch("regular-panorama-adjust-right", scroll = true)
                    }
                    excludeShot()
                    if (excludeFirst) {
                        compose.onNodeWithText("X 41 px", substring = false).performScrollTo().assertIsDisplayed()
                        compose.onNodeWithText("Reset all positions", substring = false).performScrollTo()
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        compose.onNodeWithText("X 42 px", substring = false).performScrollTo().assertIsDisplayed()
                    }
                    previewExclusion()
                    val retiredAdopt = requireNotNull(compose.onNodeWithTag(adoptTag).assertIsEnabled()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                    assertEquals(1, (artifacts() - retained).size)
                    touch(excludeTag, scroll = true)
                    compose.waitUntil(15_000) { artifacts() == retained }
                    compose.onNodeWithTag(adoptTag).assertDoesNotExist()
                    compose.runOnIdle { retiredAdopt() }
                    compose.onNodeWithTag(adoptTag).assertDoesNotExist()
                    assertEquals(retained, artifacts())
                    assertEquals(baseline, editor.awaitRegular { it.ownerId == baseline.ownerId })
                    assertArrayEquals(originalBytes, workspace.read(baseline.uri))

                    excludeShot()
                    previewExclusion()
                    val approved = (artifacts() - retained).single().readBytes()
                    touch(adoptTag)
                    val adopted = editor.awaitRegular {
                        it.ownerId != baseline.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    editor.waitText("Revised panorama opened. Previous panorama kept in working drafts.")
                    assertNull(adopted.savedRef)
                    assertEquals(baseline.document, adopted.document)
                    revisedBytes = workspace.read(adopted.uri)
                    assertArrayEquals(approved, revisedBytes)
                    val copy = RegularPanoramaSource.open(revisedBytes.inputStream(), adopted.precision)
                    if (excludeFirst) {
                        assertEquals(RegularPanoramaMerge.Bounds(0, 0, 114, 63), copy.recipe.bounds)
                        assertEquals(listOf(
                            original.recipe.inputs[1].copy(position = RegularPanoramaSource.Position(0, 0)),
                            original.recipe.inputs[2].copy(position = RegularPanoramaSource.Position(42, 3))
                        ), copy.recipe.inputs)
                    } else {
                        assertEquals(RegularPanoramaMerge.Bounds(0, -3, 114, 63), copy.recipe.bounds)
                        assertEquals(original.recipe.inputs.take(2), copy.recipe.inputs)
                    }
                    assertEquals(original.recipe.feather, copy.recipe.feather)
                    val parked = (runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value.drafts.single().ref
                    assertEquals(baseline,
                        (runBlocking { workspace.store.load(parked) } as NativeWorkResult.Ok).value.state.regular)
                    assertEquals(baselineRef, ProjectStore.loadNamed(workspace.storage, baselineName)?.project)
                    assertArrayEquals(originalBytes, workspace.read(baseline.uri))

                    editor.saveProject(copyName, scrollToCommand = true)
                    val copyRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, copyName)).project
                    revised = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == copyRef }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    assertEquals(revised, editor.awaitRegular { it.ownerId == revised.ownerId && it.savedRef == revised.savedRef })
                    editor.openProject(baselineName, restoredPhoto = true)
                    val old = editor.awaitRegular { it.savedRef == baseline.savedRef && it.precision == baseline.precision }
                    assertArrayEquals(originalBytes, workspace.read(old.uri))
                    editor.openProject(copyName, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.savedRef == revised.savedRef && it.precision == revised.precision }
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))

                    if (excludeFirst) {
                        openReblend(editor)
                        compose.onNodeWithTag(renderTag).assertIsDisplayed().assertIsNotEnabled()
                        compose.onNode(hasTestTag(excludeFirstTag) and isEnabled()).assertDoesNotExist()
                        compose.onNode(hasTestTag(excludeLastTag) and isEnabled()).assertDoesNotExist()
                        compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed()
                            .performTouchInput { click(center) }
                        compose.onNodeWithText("Close", substring = false).assertIsDisplayed()
                            .performTouchInput { click(center) }
                    }
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved 114 × 63 · 16-bit PNG", substring = true)
                    val width = 114
                    val rows = independentRgba16(workspace.read(output), width, 63)
                    fun sample(x: Int, y: Int, channel: Int): Int {
                        val offset = y * (1 + width * 8) + 1 + x * 8 + channel * 2
                        return ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
                    }
                    fun expectedRed(linearRed: Float): Double =
                        (1.055 * linearRed.toDouble().pow(1.0 / 2.4) - .055) * 65535

                    if (excludeFirst) {
                        // The new origin is world (42, -3). The first sample was also covered by
                        // the removed, tinted shot. The second is unique to the surviving right shot.
                        assertEquals(expectedRed(scene(55, 20)), sample(13, 23, 0).toDouble(), 2.0)
                        assertEquals(65535, sample(13, 23, 3))
                        assertEquals(expectedRed(scene(130, 25) + .045f), sample(88, 28, 0).toDouble(), 2.0)
                        assertEquals(65535, sample(88, 28, 3))
                        assertEquals(0, sample(113, 0, 3))
                    } else {
                        // World (100, 20) is covered by the second shot and previously also the excluded third shot.
                        assertEquals(expectedRed(scene(100, 20)), sample(100, 23, 0).toDouble(), 2.0)
                        assertEquals(65535, sample(100, 23, 3))
                        assertEquals(0, sample(0, 0, 3))
                    }
                })
                for ((index, uri) in uris.withIndex()) assertArrayEquals(originals[index], workspace.read(uri))
            }
        } finally {
            (artifacts() - inherited).forEach { it.delete() }
        }
    }

    @Test fun savedPanoramaExcludesInteriorShotAndKeepsAnUnchangedPairSeam() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "regular-panorama-v1")
        fun artifacts() = directory.listFiles().orEmpty().filter { it.extension == "gzpano" }.toSet()
        val inherited = artifacts()
        val positions = listOf(0, 24, 48, 84, 120).map { RegularPanoramaSource.Position(it, 0) }
        val reds = listOf(.20f, .60f, .40f, .50f, .68f)
        val width = 192
        val height = 60
        val baselineName = "Panorama five-shot base"
        val copyName = "Panorama four-shot copy"
        val previewTag = "regular-panorama-reblend-preview"

        fun touch(tag: String, scroll: Boolean = false) {
            val enabled = hasTestTag(tag) and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(enabled)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun reblend(editor: RegularDngEditor) {
            editor.openMountedPhotoOption("Panorama placement")
            touch("regular-panorama-reblend-open", scroll = true)
        }

        fun previewAndOpen() {
            touch("regular-panorama-reblend-render")
            compose.waitUntil(15_000) { compose.onAllNodesWithTag(previewTag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(previewTag).performScrollTo().assertIsDisplayed()
            touch("regular-panorama-reblend-adopt")
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val originals = reds.map { red ->
                    ByteArrayOutputStream().also { output ->
                        PrecisionPng16.writeLinearSrgb(72, height, output) { _, row ->
                            for (x in 0 until 72) {
                                row[x * 3] = red
                                row[x * 3 + 1] = .25f
                                row[x * 3 + 2] = .35f
                            }
                        }
                    }.toByteArray()
                }
                val uris = originals.mapIndexed { index, bytes -> workspace.png("interior-shot-$index", bytes) }
                val sentinel = byteArrayOf(21, 62, 79)
                val output = workspace.pngInDownloads("interior-edit-export", sentinel)
                lateinit var baseline: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var baselineBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(uris)
                    val fifthShotReady = hasTestTag("regular-panorama-move-up-4") and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(fifthShotReady).fetchSemanticsNodes().isNotEmpty() }
                    val overlap = compose.onNode(hasSetTextAction() and isEnabled() and
                        !hasTestTag("regular-panorama-seam-feather") and
                        hasAnyAncestor(hasTestTag("regular-panorama-stitch-panel")))
                    overlap.performScrollTo().assertIsDisplayed().assertTextContains("35").performTextReplacement("58")
                    compose.onNodeWithTag("regular-panorama-seam-feather").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTextReplacement("0")
                    touch("regular-panorama-manual-placement", scroll = true)
                    positions.drop(1).forEachIndexed { index, position ->
                        val tag = if (index == 0) "regular-panorama-manual-x" else "regular-panorama-manual-" + (index + 2) + "-x"
                        val field = compose.onNodeWithTag(tag)
                        field.performScrollTo().assertIsDisplayed().assertIsEnabled().performTextReplacement(position.x.toString())
                        field.performImeAction()
                    }
                    touch("regular-panorama-stitch-submit")
                    val stitched = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    reblend(editor)
                    touch("regular-panorama-seam-pair-3", scroll = true)
                    touch("regular-panorama-manual-seam", scroll = true)
                    compose.onNodeWithTag("regular-panorama-seam-position").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(60f)) }
                    previewAndOpen()
                    val seamed = editor.awaitRegular { it.ownerId != stitched.ownerId && it.precisionFormat == stitched.precisionFormat }
                    editor.saveProject(baselineName, scrollToCommand = true)
                    val baselineRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, baselineName)).project
                    baseline = editor.awaitRegular { it.ownerId == seamed.ownerId && it.savedRef == baselineRef }
                    baselineBytes = workspace.read(baseline.uri)
                    val original = RegularPanoramaSource.open(baselineBytes.inputStream(), baseline.precision)
                    assertEquals(58, original.recipe.overlapGuide)
                    assertEquals(0, original.recipe.feather)
                    assertEquals(positions, original.recipe.inputs.map { it.position })
                    assertEquals(originals.map(::sha), original.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(mapOf(3 to 60), original.recipe.seamPositions())

                    reblend(editor)
                    val exclude = "regular-panorama-exclude-shot-2"
                    compose.onNodeWithTag(exclude).assertTextContains("Exclude shot 2")
                    touch(exclude, scroll = true)
                    assertEquals(true, compose.onNodeWithTag(exclude).fetchSemanticsNode()
                        .config.getOrNull(SemanticsProperties.Selected))
                    previewAndOpen()
                    val adopted = editor.awaitRegular { it.ownerId != baseline.ownerId && it.precisionFormat == baseline.precisionFormat }
                    assertNull(adopted.savedRef)
                    assertEquals(baseline.document, adopted.document)
                    revisedBytes = workspace.read(adopted.uri)
                    val revisedPanorama = RegularPanoramaSource.open(revisedBytes.inputStream(), adopted.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, width, height), revisedPanorama.recipe.bounds)
                    assertEquals(original.recipe.inputs.filterIndexed { index, _ -> index != 1 }, revisedPanorama.recipe.inputs)
                    assertEquals(mapOf(2 to 60), revisedPanorama.recipe.seamPositions())
                    assertEquals(baselineRef, ProjectStore.loadNamed(workspace.storage, baselineName)?.project)
                    assertArrayEquals(baselineBytes, workspace.read(baseline.uri))

                    editor.saveProject(copyName, scrollToCommand = true)
                    val copyRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, copyName)).project
                    revised = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == copyRef }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    editor.openProject(baselineName, restoredPhoto = true)
                    val old = editor.awaitRegular { it.savedRef == baseline.savedRef && it.precision == baseline.precision }
                    assertArrayEquals(baselineBytes, workspace.read(old.uri))
                    editor.openProject(copyName, restoredPhoto = true)
                    val reopened = editor.awaitRegular { it.savedRef == revised.savedRef && it.precision == revised.precision }
                    assertArrayEquals(revisedBytes, workspace.read(reopened.uri))

                    reblend(editor)
                    touch("regular-panorama-adjust-shot", scroll = true)
                    touch("regular-panorama-adjust-up", scroll = true)
                    compose.onNodeWithText("Y -1 px", substring = false).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("regular-panorama-reblend-render").assertIsDisplayed().assertIsEnabled()
                    compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed().performTouchInput { click(center) }
                    compose.onNodeWithText("Close", substring = false).assertIsDisplayed().performTouchInput { click(center) }

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved 192 × 60 · 16-bit PNG", substring = true)
                    val rows = independentRgba16(workspace.read(output), width, height)
                    fun sample(x: Int, channel: Int): Int {
                        val offset = 25 * (1 + width * 8) + 1 + x * 8 + channel * 2
                        return ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
                    }
                    fun assertRed(x: Int, linearRed: Float) {
                        val expected = (1.055 * linearRed.toDouble().pow(1.0 / 2.4) - .055) * 65535
                        assertEquals(expected, sample(x, 0).toDouble(), 2.0)
                        assertEquals(65535, sample(x, 3))
                    }
                    assertRed(30, reds[0])
                    assertRed(60, (reds[0] + reds[2]) / 2)
                    assertRed(130, reds[3])
                    assertRed(150, reds[4])
                })
                uris.zip(originals).forEach { (uri, bytes) -> assertArrayEquals(bytes, workspace.read(uri)) }
            }
        } finally {
            (artifacts() - inherited).forEach { it.delete() }
        }
    }

    @Test fun savedPanoramaRepairsAnInteriorExclusionBeforeOpeningANamedCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "regular-panorama-v1")
        fun stages() = directory.listFiles().orEmpty().filter {
            it.extension == "gzpano" || (it.name.startsWith("stage-") && it.extension == "part")
        }.toSet()
        val inherited = stages()
        val baselineName = "Panorama repair base"
        val copyName = "Panorama repaired copy"
        val positions = listOf(0, 31, 62).map { RegularPanoramaSource.Position(it, 0) }
        val exclude = "regular-panorama-exclude-shot-2"
        val status = "regular-panorama-reblend-status"
        val render = "regular-panorama-reblend-render"
        val preview = "regular-panorama-reblend-preview"

        fun touch(tag: String, scroll: Boolean = false) {
            val enabled = hasTestTag(tag) and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(enabled)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun assertSelected(tag: String, expected: Boolean) {
            val node = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            assertEquals(tag, expected, node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        }

        fun assertRepairBlockedAt(x: Int) {
            assertSelected(exclude, true)
            compose.onNodeWithText("X $x px", substring = false).performScrollTo().assertIsDisplayed()
            assertSelected("regular-panorama-adjust-select-3", true)
            compose.onNodeWithTag(status).performScrollTo().assertIsDisplayed()
                .assertTextContains("Keep enough overlap between neighboring panorama shots.")
            compose.onNodeWithTag(render).assertIsDisplayed().assertIsNotEnabled()
            assertTrue("No preview may be published at X $x px",
                compose.onAllNodesWithTag(preview).fetchSemanticsNodes().isEmpty())
        }

        try {
            RegularDngWorkspace(context).use { workspace ->
                val originals = List(3) { channel ->
                    ByteArrayOutputStream().also { output ->
                        PrecisionPng16.writeLinearSrgb(72, 60, output) { _, row ->
                            row.fill(0f)
                            for (x in 0 until 72) row[x * 3 + channel] = 1f
                        }
                    }.toByteArray()
                }
                val uris = originals.mapIndexed { index, bytes -> workspace.png("repair-shot-$index", bytes) }
                val sentinel = byteArrayOf(10, 39, 62)
                val output = workspace.pngInDownloads("repair-copy-export", sentinel)
                lateinit var baseline: NativeRegularState
                lateinit var baselineBytes: ByteArray

                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(uris)
                    val thirdReady = hasTestTag("regular-panorama-move-up-2") and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(thirdReady).fetchSemanticsNodes().isNotEmpty() }
                    val overlap = compose.onNode(hasSetTextAction() and isEnabled() and
                        !hasTestTag("regular-panorama-seam-feather") and
                        hasAnyAncestor(hasTestTag("regular-panorama-stitch-panel")))
                    overlap.performScrollTo().assertIsDisplayed().assertTextContains("35").performTextReplacement("49")
                    compose.onNodeWithTag("regular-panorama-seam-feather").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTextReplacement("0")
                    touch("regular-panorama-manual-placement", scroll = true)
                    positions.drop(1).forEachIndexed { index, position ->
                        val tag = if (index == 0) "regular-panorama-manual-x" else "regular-panorama-manual-3-x"
                        val field = compose.onNodeWithTag(tag)
                        field.performScrollTo().assertIsDisplayed().assertIsEnabled()
                            .performTextReplacement(position.x.toString())
                        field.performImeAction()
                    }
                    touch("regular-panorama-stitch-submit")
                    val stitched = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.saveProject(baselineName, scrollToCommand = true)
                    val baselineRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, baselineName)).project
                    assertEquals(baselineName, baselineRef.name)
                    baseline = editor.awaitRegular { it.ownerId == stitched.ownerId && it.savedRef == baselineRef }
                    baselineBytes = workspace.read(baseline.uri)
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    editor.openProject(baselineName, restoredPhoto = true)
                    val retained = editor.awaitRegular {
                        it.ownerId != baseline.ownerId && it.savedRef == baseline.savedRef &&
                            it.precision == baseline.precision
                    }
                    assertArrayEquals(baselineBytes, workspace.read(retained.uri))
                    val original = RegularPanoramaSource.open(baselineBytes.inputStream(), retained.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, 134, 60), original.recipe.bounds)
                    assertEquals(49, original.recipe.overlapGuide)
                    assertEquals(0, original.recipe.feather)
                    assertTrue(original.recipe.seamPositions().isEmpty())
                    assertEquals(positions, original.recipe.inputs.map { it.position })
                    assertEquals(originals.map(::sha), original.recipe.inputs.map { it.identity.sha256 })

                    val existingStages = stages()
                    val baselineWork = requireNotNull(
                        (runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value.active
                    ).ref
                    editor.openMountedPhotoOption("Panorama placement")
                    touch("regular-panorama-reblend-open", scroll = true)
                    touch(exclude, scroll = true)
                    assertRepairBlockedAt(62)
                    assertEquals("Stages after starting exclusion", existingStages, stages())
                    touch("regular-panorama-adjust-left", scroll = true)
                    assertRepairBlockedAt(61)
                    assertEquals("Stages after the first adjustment", existingStages, stages())
                    assertEquals(retained, editor.awaitRegular { true })
                    assertArrayEquals(sentinel, workspace.read(output))

                    touch(exclude, scroll = true)
                    assertSelected(exclude, false)
                    compose.onNodeWithTag(render).assertIsDisplayed().assertIsNotEnabled()
                    assertEquals("Stages after undoing the exclusion", existingStages, stages())
                    touch(exclude, scroll = true)
                    assertRepairBlockedAt(62)
                    touch("regular-panorama-adjust-left", scroll = true)
                    touch("regular-panorama-adjust-left", scroll = true)
                    compose.onNodeWithText("X 60 px", substring = false).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag(render).assertIsDisplayed().assertIsEnabled()
                    assertTrue(compose.onAllNodesWithTag(status).fetchSemanticsNodes().isEmpty())
                    assertEquals("Stages before Preview", existingStages, stages())

                    touch(render)
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag(preview).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(preview).performScrollTo().assertIsDisplayed()
                    val renderedBytes = (stages() - existingStages).single().readBytes()
                    touch("regular-panorama-reblend-adopt")
                    val adopted = editor.awaitRegular {
                        it.ownerId != retained.ownerId && it.precisionFormat == retained.precisionFormat &&
                            it.precision?.sha256 == sha(renderedBytes)
                    }
                    editor.waitText("Revised panorama opened. Previous panorama kept in working drafts.")
                    assertNull(adopted.savedRef)
                    assertEquals(retained.document, adopted.document)
                    assertArrayEquals(renderedBytes, workspace.read(adopted.uri))
                    val parked = (runBlocking { workspace.store.recover() } as NativeWorkResult.Ok).value.drafts
                        .single { it.ref.id == baselineWork.id }.ref
                    assertEquals(retained, (runBlocking { workspace.store.load(parked) } as NativeWorkResult.Ok)
                        .value.state.regular)
                    val repaired = RegularPanoramaSource.open(renderedBytes.inputStream(), adopted.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, 0, 132, 60), repaired.recipe.bounds)
                    assertEquals(original.recipe.direction, repaired.recipe.direction)
                    assertEquals(25, repaired.recipe.overlapGuide)
                    assertEquals(0, repaired.recipe.feather)
                    assertTrue(repaired.recipe.seamPositions().isEmpty())
                    assertEquals(listOf(original.recipe.inputs[0], original.recipe.inputs[2].copy(
                        position = RegularPanoramaSource.Position(60, 0)
                    )), repaired.recipe.inputs)
                    assertEquals(720, repaired.overlapPixels)
                    assertEquals(0, repaired.uncoveredPixels)

                    editor.openMountedPhotoOption("Save project as…")
                    editor.waitText("Save editable project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(copyName)
                    tap("Save")
                    editor.waitText("Project saved on your phone")
                    val copyRef = requireNotNull(ProjectStore.loadNamed(workspace.storage, copyName)).project
                    assertEquals(copyName, copyRef.name)
                    assertNotEquals(baseline.savedRef, copyRef)
                    editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == copyRef }
                    assertEquals(baseline.savedRef, ProjectStore.loadNamed(workspace.storage, baselineName)?.project)
                    editor.openProject(baselineName, restoredPhoto = true)
                    val old = editor.awaitRegular {
                        it.ownerId != retained.ownerId && it.savedRef == baseline.savedRef &&
                            it.precision == baseline.precision
                    }
                    assertEquals(baseline.document, old.document)
                    assertArrayEquals(baselineBytes, workspace.read(old.uri))
                    editor.openProject(copyName, restoredPhoto = true)
                    val reopened = editor.awaitRegular {
                        it.ownerId != adopted.ownerId && it.savedRef == copyRef && it.precision == adopted.precision
                    }
                    assertEquals(adopted.document, reopened.document)
                    assertArrayEquals(renderedBytes, workspace.read(reopened.uri))

                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(output) { assertArrayEquals(sentinel, workspace.read(output)) }
                    editor.waitText("Saved 132 × 60 · 16-bit PNG", substring = true)
                    val rows = independentRgba16(workspace.read(output), 132, 60)
                    fun pixel(x: Int): List<Int> = List(4) { channel ->
                        val offset = 25 * (1 + 132 * 8) + 1 + x * 8 + channel * 2
                        ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
                    }
                    assertEquals("Reference only", listOf(65_535, 0, 0, 65_535), pixel(59))
                    val equalBlend = listOf(48_192, 0, 48_192, 65_535)
                    assertEquals("First overlap pixel", equalBlend, pixel(60))
                    assertEquals("Last overlap pixel", equalBlend, pixel(71))
                    assertEquals("Surviving shot only", listOf(0, 0, 65_535, 65_535), pixel(72))
                })
                uris.zip(originals).forEach { (uri, bytes) -> assertArrayEquals(bytes, workspace.read(uri)) }
            }
        } finally {
            (stages() - inherited).filter { it.extension == "gzpano" }.forEach { it.delete() }
        }
    }

    @Test fun threeShotPanoramaReblendsOnlyTheChosenSeamAndReopensItExactly() =
        verifyThreeShotPanoramaSeams(multiple = false)

    @Test fun threeShotPanoramaKeepsBothSeamSettingsAndReopensTheirPixels() =
        verifyThreeShotPanoramaSeams(multiple = true)

    @Test fun partlySharedPanoramaOverlapKeepsAutomaticPixelsUnderTheThirdShot() =
        verifyThreeShotPanoramaSeams(multiple = false, partlyShared = true)

    private fun verifyThreeShotPanoramaSeams(multiple: Boolean, partlyShared: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeRoot = File(context.filesDir, "regular-panorama-v1")
        fun artifacts() = nativeRoot.listFiles()?.filter { it.extension == "gzpano" }?.toSet().orEmpty()
        val inherited = artifacts()
        fun touch(tag: String, scroll: Boolean = false) {
            val node = compose.onNodeWithTag(tag)
            if (scroll) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        fun slider(tag: String, value: Float) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        val secondX = if (partlyShared) 26 else 42
        val lastX = secondX * 2
        val width = lastX + 72
        val height = 63
        val markerBytes = byteArrayOf(21, 62, 79)
        val firstRedOffset = if (multiple) -.025f else 0f
        val lastRedOffset = .045f
        fun sample(rows: ByteArray, x: Int, y: Int, band: Int): Int {
            val offset = y * (1 + width * 8) + 1 + x * 8 + band * 2
            return ((rows[offset].toInt() and 255) shl 8) or (rows[offset + 1].toInt() and 255)
        }
        fun encodedRed(x: Int, outputY: Int, offset: Float): Double {
            val linear = (scene(x, outputY - 3) + offset).toDouble()
            return (1.055 * Math.pow(linear, 1.0 / 2.4) - .055) * 65535
        }
        try {
            RegularDngWorkspace(context).use { workspace ->
                val originals = listOf(
                    source(0, 0, firstRedOffset), source(secondX, -3), source(lastX, 0, lastRedOffset)
                )
                val uris = originals.mapIndexed { index, bytes -> workspace.png("seam-pair-$index", bytes) }
                val firstOutput = workspace.pngInDownloads("baseline-panorama-seam", markerBytes)
                val revisedOutput = workspace.pngInDownloads("revised-panorama-seam", markerBytes)
                val baselineName = "Three shot seam base"
                val revisedName = "Three shot seam edit"
                lateinit var originalBytes: ByteArray
                lateinit var revisedBytes: ByteArray
                lateinit var baseline: NativeRegularState
                lateinit var revised: NativeRegularState
                lateinit var baselineRows: ByteArray
                workspace.withRecreatedEditor(compose, beforeRecreate = { editor ->
                    editor.choosePanoramaShots(uris)
                    val featherTag = "regular-panorama-seam-feather"
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(hasTestTag(featherTag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag(featherTag).performScrollTo().assertIsEnabled().performTextReplacement("0")
                    if (partlyShared) {
                        val thirdShotReady = hasTestTag("regular-panorama-move-up-2") and isEnabled()
                        compose.waitUntil(15_000) { compose.onAllNodes(thirdShotReady).fetchSemanticsNodes().isNotEmpty() }
                        val guide = compose.onNode(hasSetTextAction() and isEnabled() and
                            !hasTestTag(featherTag) and hasAnyAncestor(hasTestTag("regular-panorama-stitch-panel")))
                        guide.performScrollTo().assertIsDisplayed().assertTextContains("35").performTextReplacement("64")
                        touch("regular-panorama-manual-placement", scroll = true)
                        fun position(tag: String, number: Int) {
                            val field = compose.onNodeWithTag(tag)
                            field.performScrollTo().assertIsDisplayed().assertIsEnabled().performTextReplacement(number.toString())
                            field.performImeAction()
                        }
                        position("regular-panorama-manual-x", secondX)
                        position("regular-panorama-manual-y", -3)
                        position("regular-panorama-manual-3-x", lastX)
                        position("regular-panorama-manual-3-y", 0)
                    }
                    touch("regular-panorama-stitch-submit")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT }
                    editor.saveProject(baselineName, scrollToCommand = true)
                    val prior = requireNotNull(ProjectStore.loadNamed(workspace.storage, baselineName)).project
                    baseline = editor.awaitRegular { it.ownerId == opened.ownerId && it.savedRef == prior }
                    originalBytes = workspace.read(baseline.uri)
                    val original = RegularPanoramaSource.open(originalBytes.inputStream(), baseline.precision)
                    assertEquals(RegularPanoramaMerge.Bounds(0, -3, width, height), original.recipe.bounds)
                    assertEquals(listOf(RegularPanoramaSource.Position(0, 0),
                        RegularPanoramaSource.Position(secondX, -3), RegularPanoramaSource.Position(lastX, 0)),
                        original.recipe.inputs.map { it.position })
                    assertNull(original.recipe.seamPercent)
                    assertEquals(0, original.recipe.feather)
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(firstOutput) { assertArrayEquals(markerBytes, workspace.read(firstOutput)) }
                    editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
                    baselineRows = independentRgba16(workspace.read(firstOutput), width, height)

                    editor.openMountedPhotoOption("Panorama placement")
                    touch("regular-panorama-reblend-open", scroll = true)
                    if (multiple) {
                        touch("regular-panorama-seam-pair-0", scroll = true)
                        touch("regular-panorama-manual-seam", scroll = true)
                        slider("regular-panorama-seam-position", 35f)
                    }
                    touch("regular-panorama-seam-pair-1", scroll = true)
                    touch("regular-panorama-manual-seam", scroll = true)
                    slider("regular-panorama-seam-position", 60f)
                    if (partlyShared) {
                        compose.onNodeWithText("Position in overlap · 60%").performScrollTo().assertIsDisplayed()
                        compose.onNodeWithText("Where another shot covers this overlap, blending stays automatic.")
                            .performScrollTo().assertIsDisplayed()
                    }
                    if (multiple) {
                        touch("regular-panorama-seam-pair-0", scroll = true)
                        compose.onNodeWithText("Position in overlap · 35%").performScrollTo().assertIsDisplayed()
                        touch("regular-panorama-seam-pair-1", scroll = true)
                        compose.onNodeWithText("Position in overlap · 60%").performScrollTo().assertIsDisplayed()
                    }
                    touch("regular-panorama-reblend-render")
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("regular-panorama-reblend-preview").fetchSemanticsNodes().isNotEmpty()
                    }
                    touch("regular-panorama-reblend-adopt")
                    val adopted = editor.awaitRegular {
                        it.ownerId != baseline.ownerId && it.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT
                    }
                    revisedBytes = workspace.read(adopted.uri)
                    val input = DataInputStream(revisedBytes.inputStream())
                    input.readInt()
                    assertEquals(if (multiple) 6 else 3, input.readUnsignedShort())
                    val updated = RegularPanoramaSource.open(revisedBytes.inputStream(), adopted.precision)
                    assertEquals(original.recipe.inputs, updated.recipe.inputs)
                    assertEquals(original.recipe.bounds, updated.recipe.bounds)
                    assertEquals(if (multiple) mapOf(0 to 35, 1 to 60) else mapOf(1 to 60), updated.recipe.seamPositions())
                    if (multiple) {
                        val duplicatePair = revisedBytes.copyOf()
                        duplicatePair[13] = duplicatePair[11]
                        assertThrows(IllegalArgumentException::class.java) {
                            RegularPanoramaSource.open(duplicatePair.inputStream())
                        }
                    } else {
                        assertEquals(1, updated.recipe.seamPair)
                        assertEquals(60, updated.recipe.seamPercent)
                    }
                    assertEquals(original.recipe.feather, updated.recipe.feather)
                    assertArrayEquals(originalBytes, workspace.read(baseline.uri))
                    editor.saveProject(revisedName, scrollToCommand = true)
                    val replacement = requireNotNull(ProjectStore.loadNamed(workspace.storage, revisedName)).project
                    revised = editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef == replacement }
                }, afterRecreate = { editor ->
                    editor.awaitRecreatedPrecisionPhoto()
                    assertEquals(revised, editor.awaitRegular { it.savedRef == revised.savedRef })
                    editor.openProject(baselineName, restoredPhoto = true)
                    val first = editor.awaitRegular { it.savedRef == baseline.savedRef }
                    assertArrayEquals(originalBytes, workspace.read(first.uri))
                    editor.openProject(revisedName, restoredPhoto = true)
                    val second = editor.awaitRegular { it.savedRef == revised.savedRef }
                    assertArrayEquals(revisedBytes, workspace.read(second.uri))
                    editor.openMountedPhotoOption("Export image…")
                    editor.deliverPngExport(revisedOutput) { assertArrayEquals(markerBytes, workspace.read(revisedOutput)) }
                    editor.waitText("Saved $width × $height · 16-bit PNG", substring = true)
                    val rows = independentRgba16(workspace.read(revisedOutput), width, height)
                    // The 60% seam is at x=79.6 in the shared case, with x=52 through 71 still automatic.
                    val leftSample = if (partlyShared) 75 else 96
                    val rightSample = if (partlyShared) 86 else 106
                    assertEquals(encodedRed(leftSample, 20, 0f), sample(rows, leftSample, 20, 0).toDouble(), 2.0)
                    assertEquals(encodedRed(rightSample, 20, lastRedOffset), sample(rows, rightSample, 20, 0).toDouble(), 2.0)
                    assertNotEquals(sample(baselineRows, leftSample, 20, 0), sample(rows, leftSample, 20, 0))
                    if (partlyShared) {
                        assertEquals(encodedRed(61, 20, lastRedOffset / 3f), sample(rows, 61, 20, 0).toDouble(), 2.0)
                    }
                    if (multiple) {
                        assertEquals(encodedRed(47, 20, firstRedOffset), sample(rows, 47, 20, 0).toDouble(), 2.0)
                        assertEquals(encodedRed(60, 20, 0f), sample(rows, 60, 20, 0).toDouble(), 2.0)
                        assertNotEquals(sample(baselineRows, 47, 20, 0), sample(rows, 47, 20, 0))
                    }
                    for (y in 0 until height) for (x in 0 until width) {
                        val exclusiveStart = if (partlyShared) 72 else lastX
                        val editedOverlap = x in exclusiveStart until (secondX + 72) || (multiple && x in 42 until 72)
                        if (editedOverlap && y in 3 until 60) continue
                        for (band in 0..3) assertEquals(sample(baselineRows, x, y, band), sample(rows, x, y, band))
                    }
                })
                for ((index, uri) in uris.withIndex()) assertArrayEquals(originals[index], workspace.read(uri))
            }
        } finally {
            (artifacts() - inherited).forEach { it.delete() }
        }
    }

    private fun changeTiffResolution(original: ByteArray): ByteArray = original.copyOf().also { altered ->
        val tiff = ByteBuffer.wrap(altered).order(ByteOrder.LITTLE_ENDIAN)
        val directory = tiff.getInt(4)
        val xResolution = (0 until tiff.getShort(directory).toInt())
            .map { directory + 2 + it * 12 }
            .single { tiff.getShort(it).toInt() == 282 }
        val rational = tiff.getInt(xResolution + 8)
        assertEquals(1, tiff.getInt(rational))
        tiff.putInt(rational, 2)
    }

    private fun changePngIntent(original: ByteArray): ByteArray {
        val changed = original.copyOf()
        val input = ByteBuffer.wrap(changed)
        input.position(8)
        while (input.remaining() >= 12) {
            val length = input.int
            val typeOffset = input.position()
            val type = input.int
            if (type == 0x73524742) {
                require(length == 1)
                val value = input.get().toInt() and 255
                changed[typeOffset + 4] = ((value + 1) % 4).toByte()
                val crc = CRC32().apply { update(changed, typeOffset, 5) }
                input.putInt(crc.value.toInt())
                return changed
            }
            input.position(input.position() + length + 4)
        }
        error("Fixture has no sRGB intent chunk")
    }

    /** Test-only reader for the unfiltered RGBA16 rows written by the export route. */
    private fun independentRgba16(bytes: ByteArray, width: Int, height: Int): ByteArray {
        val input = DataInputStream(bytes.inputStream())
        assertEquals(0x89504E470D0A1A0AUL.toLong(), input.readLong())
        val compressed = ByteArrayOutputStream()
        var sawHeader = false
        while (true) {
            val size = input.readInt()
            val type = input.readInt()
            val data = ByteArray(size)
            input.readFully(data)
            input.readInt() // checksum
            when (type) {
                0x49484452 -> {
                    DataInputStream(data.inputStream()).use { header ->
                        assertEquals(width, header.readInt())
                        assertEquals(height, header.readInt())
                        assertEquals(16, header.readUnsignedByte())
                        assertEquals(6, header.readUnsignedByte())
                    }
                    sawHeader = true
                }
                0x49444154 -> compressed.write(data)
                0x49454E44 -> break
            }
        }
        assertTrue(sawHeader)
        assertEquals(-1, input.read())
        val stride = 1 + width * 8
        return ByteArray(stride * height).also { rows ->
            DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { inflater ->
                inflater.readFully(rows)
                assertEquals(-1, inflater.read())
            }
            for (y in 0 until height) assertEquals(0, rows[y * stride].toInt())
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
        val available = hasTestTag("workspace-command-panorama_placement") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(available).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(available).performScrollTo().assertIsDisplayed().performClick()
        val dialog = hasTestTag("regular-panorama-placement") and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(dialog).assertIsDisplayed()
    }

    private fun option(label: String) {
        tap("Options")
        tap(label)
    }

    private class PanoramaPickers : ActivityResultRegistryOwner {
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
                        assertEquals(listOf("image/png", "image/tiff", "image/x-tiff"), (input as Array<*>).toList())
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
                    else -> error("Unexpected panorama picker")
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

    private companion object {
        const val PROJECT = "Native panorama fixture"

        fun scene(x: Int, y: Int): Float {
            val hash = (x * 37 + y * 73 + x * y * 11) xor ((x + 17) * (y + 29))
            return .12f + (hash and 127) * .0055f
        }

        fun source(
            originX: Int, originY: Int, redOffset: Float = 0f, tiff: Boolean = false, displayP3: Boolean = false,
            turnMarker: Boolean = false
        ): ByteArray {
            val bytes = ByteArrayOutputStream()
            val fillRow: (Int, FloatArray) -> Unit = { y, row ->
                for (x in 0 until 72) {
                    val value = scene(x + originX, y + originY)
                    val redPrimary = displayP3 && y == 28 && (x == 13 || x == 48)
                    if (turnMarker && x in 58..67 && y in 3..12) {
                        row[x * 3] = if (x in 61..63 && y in 6..8) 1f else .25f
                        row[x * 3 + 1] = 0f
                        row[x * 3 + 2] = 0f
                    } else {
                        row[x * 3] = if (redPrimary) 1f else value + redOffset
                        row[x * 3 + 1] = if (redPrimary) 0f else value * .8f
                        row[x * 3 + 2] = if (redPrimary) 0f else value * .65f
                    }
                }
            }
            if (tiff) {
                val space = if (displayP3) PrecisionTiff16.ColorSpace.DISPLAY_P3 else PrecisionTiff16.ColorSpace.SRGB
                PrecisionTiff16.writeLinearRgb(72, 60, bytes, space, PrecisionWorkingProfiles.bytes(space), fillRow = fillRow)
            } else {
                PrecisionPng16.writeLinearSrgb(72, 60, bytes, fillRow = fillRow)
            }
            return bytes.toByteArray()
        }

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
