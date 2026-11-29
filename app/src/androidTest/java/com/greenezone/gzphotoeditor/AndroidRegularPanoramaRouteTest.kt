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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
                compose.onNodeWithTag("regular-panorama-stitch-submit").performScrollTo().performClick()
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
        compose.onNode(available).assertIsDisplayed().performClick()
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
                        check((input as Array<*>).contentEquals(arrayOf("image/png")))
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

        fun source(originX: Int, originY: Int): ByteArray {
            val bytes = ByteArrayOutputStream()
            PrecisionPng16.writeLinearSrgb(72, 60, bytes) { y, row ->
                for (x in 0 until 72) {
                    val value = scene(x + originX, y + originY)
                    row[x * 3] = value
                    row[x * 3 + 1] = value * .8f
                    row[x * 3 + 2] = value * .65f
                }
            }
            return bytes.toByteArray()
        }

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
