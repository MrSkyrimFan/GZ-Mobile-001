package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularFocusStack
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularFocusRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realFocusStackSelectsBothFocalPlanesAndKeepsItsMapOnColdReopen() {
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
            val secondBytes = source(false, 2, -1)
            val first = fixture("near", firstBytes)
            val second = fixture("far", secondBytes)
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
                compose.onNode(ready).assertIsDisplayed().performClick()
                val state = awaitRegular(store) { it.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT }
                opened[0] = state
                owned += state.uri
                assertEquals(1, pickers.launches)
                assertEquals("content", state.uri.scheme)
                assertEquals(target.packageName + ".focusstack", state.uri.authority)
                val identity = requireNotNull(state.precision)
                assertEquals(62, identity.width)
                assertEquals(63, identity.height)
                val focus = requireNotNull(resolver.openInputStream(state.uri)).use { RegularFocusSource.open(it, identity) }
                assertEquals(first, Uri.parse(focus.recipe.inputs.single { it.identity.sha256 == sha(firstBytes) }.uri))
                val left = focus.contribution(16, 21)
                val right = focus.contribution(46, 21)
                assertEquals(RegularFocusStack.Decision.SHARPEST, left.decision)
                assertEquals(RegularFocusStack.Decision.SHARPEST, right.decision)
                assertEquals(sha(firstBytes), left.source.identity.sha256)
                assertEquals(sha(secondBytes), right.source.identity.sha256)
                val row = FloatArray(62 * 3)
                focus.copyRow(21, row)
                assertEquals(scene(16, 22) + .07f, row[16 * 3], .0002f)
                assertEquals(scene(46, 22) + .07f, row[46 * 3], .0002f)
                assertEquals(EditDocument(), state.document)

                openInspection()
                compose.onNodeWithContentDescription("Color-coded source selection for each stack pixel")
                    .assertIsDisplayed()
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
                openInspection()
                compose.onNodeWithContentDescription("Color-coded source selection for each stack pixel")
                    .assertIsDisplayed()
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
        val ready get() = request != null
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.OpenMultipleDocuments)
                check((input as Array<*>).contentEquals(arrayOf("image/png")))
                check(request == null)
                request = requestCode
                launches++
            }
        }

        fun deliver(uris: List<Uri>) {
            val active = requireNotNull(request)
            request = null
            activityResultRegistry.dispatchResult(active, uris)
        }
    }

    private companion object {
        const val PROJECT = "Native focus stack fixture"

        fun scene(x: Int, y: Int): Float =
            (.48 + .12 * sin(.43 * x + .07 * y) + .09 * cos(.35 * y + .07 * x) +
                .055 * sin(.22 * x - .12 * y)).toFloat()

        fun source(sharpLeft: Boolean, dx: Int, dy: Int): ByteArray {
            val bytes = ByteArrayOutputStream()
            PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
                for (x in 0 until 64) {
                    val sx = x - dx
                    val sy = y - dy
                    val detail = if ((sx < 32) != sharpLeft) 0f else if ((sx + sy) % 2 == 0) .07f else -.07f
                    repeat(3) { row[x * 3 + it] = scene(sx, sy) + detail }
                }
            }
            return bytes.toByteArray()
        }

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
