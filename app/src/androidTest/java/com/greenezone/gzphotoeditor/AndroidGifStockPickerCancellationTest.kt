package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.UiAutomation
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoDirection
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifStockPickerCancellationTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    private val rootFile get() = File(context.filesDir, "gz_gif_last_root")

    private data class NamedBytes(val payload: ByteArray, val identity: ByteArray)
    private data class History(val owner: String, val name: String, val route: String,
                               val selected: String, val recipe: String)
    private data class Original(val bytes: Long, val sha256: String)
    private data class Root(val bytes: ByteArray, val revision: Long, val tool: String,
                            val current: History, val saved: NamedProjectRef, val sources: Map<String, Original>,
                            val savedRecipe: String, val undo: List<History>, val redo: List<History>)
    private data class Focus(val windowToken: String, val user: Int, val component: ComponentName)
    private data class PickerWindow(val focus: Focus, val accessibilityId: Int)

    @Test fun cancelNewPhotoSequenceKeepsDirtyNamedPhotoWork() {
        assertTrue("This check requires an exclusive fresh API 29 or 35 emulator",
            (Build.VERSION.SDK_INT == 29 || Build.VERSION.SDK_INT == 35) &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"))
        assertEquals("0", shell("am get-current-user").trim())
        assertAbsentFamily(rootFile)
        val exportJournal = File(context.filesDir, "pending-exports/GIF.json")
        assertAbsentFamily(exportJournal)
        val systemPackages = shell("pm list packages -s --user 0").lineSequence()
            .map(String::trim).filter { it.startsWith("package:") }.map { it.removePrefix("package:") }.toSet()
        assertTrue("Could not verify installed system packages", systemPackages.isNotEmpty())

        val name = "Picker cancel " + UUID.randomUUID().toString().take(12)
        val colors = listOf(Color.RED, Color.BLUE)
        val uris = listOf(publishPhoto("gz-recover-red.png", colors[0]), publishPhoto("gz-recover-blue.png", colors[1]))
        assertEquals("Two distinct returned original URIs", 2, uris.toSet().size)
        val originals = uris.associateWith(::readOriginal)
        val frames = uris.mapIndexed { index, uri ->
            val raw = originals.getValue(uri)
            assertDecodedPhoto(raw, colors[index])
            val source = GifPhotoSource.verify(context, uri, expected = null, checkActive = {})
            assertEquals("Exact original bytes at the verified URI", Original(raw.size.toLong(), sha(raw)),
                Original(source.bytes, source.sha256))
            assertEquals(32, source.size.width)
            assertEquals(32, source.size.height)
            GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), 450, source)
        }
        val sourceProof = originals.map { (uri, raw) -> uri.toString() to Original(raw.size.toLong(), sha(raw)) }.toMap()
        assertEquals("Distinct original PNG hashes", 2, sourceProof.values.map { it.sha256 }.toSet().size)
        val forward = GifDocument(frames = uris.map(Uri::toString), delayMs = 450,
            size = GifSize.SMALL, forever = false, photoTrack = GifPhotoTrack(frames))
        val reversed = forward.copy(photoDirection = GifPhotoDirection.REVERSE)
        val forwardRecipe = GifStore.encodeRecovery(forward)
        val reverseRecipe = GifStore.encodeRecovery(reversed)
        val saved = synchronized(GifStore) {
            val (payload, identity) = namedPaths(name)
            assertAbsentFamily(payload)
            assertAbsentFamily(identity)
            (GifStore.saveNamed(context, ProjectSaveIntent.Create(name), forward) as ProjectSaveResult.Saved).project
        }
        assertEquals(name, saved.name)
        val originalNamed = namedBytes(saved)
        assertArrayEquals(GifStore.encode(forward).toByteArray(Charsets.UTF_8), originalNamed.payload)

        val automation = instrumentation.uiAutomation
        val service = requireNotNull(automation.serviceInfo)
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service
        assertAbsentFamily(exportJournal)
        // The exclusive guest owns these originals and both of its GIF stores until VM retirement.
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val chooser = hasContentDescription("Choose editing workspace")
            click(chooser, "workspace chooser")
            click(hasText("GIF maker"), "GIF workspace")
            val options = hasTestTag("workspace-options")
            click(options, "GIF Options before Open")
            click(hasText("Open project…"), "named Open")
            click(hasText(name), "exact named GIF")
            click(hasText("Timing"), "mounted photo Timing")
            val before = awaitRoot("forward named photo root") {
                it.current.recipe == forwardRecipe && it.saved == saved && it.tool == "TIMING"
            }
            assertEquals("PHOTOS", before.current.route)
            assertEquals(frames.first().id, before.current.selected)
            assertEquals(forwardRecipe, before.savedRecipe)
            assertEquals(sourceProof, before.sources)
            assertTrue(before.redo.isEmpty())

            click(hasText("Reverse"), "one photo direction edit")
            val dirty = awaitRoot("acknowledged dirty reverse root") { it.current.recipe == reverseRecipe }
            assertEquals(before.revision + 1L, dirty.revision)
            assertEquals(before.current.copy(recipe = reverseRecipe), dirty.current)
            assertEquals(before.undo + before.current, dirty.undo)
            assertTrue(dirty.redo.isEmpty())
            assertEquals(saved, dirty.saved)
            assertEquals(forwardRecipe, dirty.savedRecipe)
            assertEquals(sourceProof, dirty.sources)

            val observation = GifStockPickerObservation(dirty.current.owner, dirty.revision)
            lateinit var ownerActivity: MainActivity
            scenario.onActivity { activity ->
                assertTrue(activity.hasWindowFocus())
                assertNull(activity.gifStockPickerObservation)
                ownerActivity = activity
                activity.gifStockPickerObservation = observation
            }
            click(options, "GIF Options before New")
            click(hasText("New photo sequence"), "new photo sequence")
            awaitNode(hasText("Save the current photo GIF project before leaving these edits?"), "dirty departure")
            click(hasText("Discard") and hasAnyAncestor(isDialog()), "provisional Discard")

            val deadline = SystemClock.elapsedRealtime() + 25_000L
            val external = awaitExternalPicker(automation, observation, systemPackages, deadline)
            val launched = requireNotNull(observation.launch)
            assertEquals(dirty.current.owner, launched.token.ownerId)
            assertEquals(dirty.revision, launched.token.contentRevision)
            assertTrue(launched.requestCode > 0)
            assertArrayEquals("Dirty recovery while the picker is open", dirty.bytes, requireNotNull(readRoot()).bytes)
            assertCustody(saved, originalNamed, originals)
            assertTrue("External picker focus deadline expired before Back", SystemClock.elapsedRealtime() < deadline)
            assertEquals("Same visible stock picker before Back", external, visiblePicker(automation, launched, systemPackages))
            assertTrue("External picker focus deadline expired during final confirmation", SystemClock.elapsedRealtime() < deadline)
            assertEquals(1, observation.launchCount)
            assertEquals(0, observation.rawResultCount)
            assertEquals(0, observation.registeredResultCount)
            assertNull(observation.delivery)
            pressNativeBack(automation) { action ->
                if (action == KeyEvent.ACTION_DOWN) {
                    assertEquals("External input window at Back down", external.focus, defaultDisplayFocus())
                } else {
                    assertEquals("Same visible stock picker after Back down", external,
                        visiblePicker(automation, launched, systemPackages))
                }
                assertEquals("Raw callback before Back up", 0, observation.rawResultCount)
                assertEquals("Registered callback before Back up", 0, observation.registeredResultCount)
                assertNull(observation.delivery)
            }
            Log.i("GzGifStockPicker", "external action=" + launched.action + " component=" +
                external.focus.component.flattenToShortString() + " user=" + external.focus.user +
                " display=0 accessibilityWindow=" + external.accessibilityId + " requestCode=" + launched.requestCode +
                " backDownAccepted=true backUpAccepted=true")

            try {
                rule.waitUntil("same Activity resumed after the registered picker callback", 25_000) {
                    observation.delivery != null && scenario.state == Lifecycle.State.RESUMED
                }
            } catch (failure: Throwable) {
                failure.addSuppressed(AssertionError("Picker launch/raw/registered counts=" +
                    observation.launchCount + "/" + observation.rawResultCount + "/" +
                    observation.registeredResultCount + " accepted=" + (observation.delivery != null)))
                throw failure
            }
            val delivery = requireNotNull(observation.delivery)
            assertEquals(launched.token, delivery.token)
            assertEquals(launched.requestCode, delivery.raw.requestCode)
            assertEquals(Activity.RESULT_CANCELED, delivery.raw.resultCode)
            assertFalse("Picker returned an Intent data URI", delivery.raw.hasDataUri)
            assertFalse("Picker returned a ClipData URI", delivery.raw.hasClipUri)
            assertEquals("Registered picker callback selected URIs", 0, delivery.uriCount)
            awaitNode(hasContentDescription("Undo") and isEnabled(), "editable photo GIF after cancellation")
            scenario.onActivity { activity ->
                assertSame(ownerActivity, activity)
                assertTrue(activity.hasWindowFocus())
                assertSame(observation, activity.gifStockPickerObservation)
            }
            assertArrayEquals("Same acknowledged dirty recovery after cancellation", dirty.bytes, requireNotNull(readRoot()).bytes)
            assertCustody(saved, originalNamed, originals)

            click(hasContentDescription("Undo"), "one live Undo")
            val undone = awaitRoot("same owner live Undo with forward recipe") { it.revision > dirty.revision }
            assertEquals(dirty.revision + 1L, undone.revision)
            assertEquals(before.current, undone.current)
            assertEquals(before.undo, undone.undo)
            assertEquals(listOf(dirty.current), undone.redo)
            assertEquals(saved, undone.saved)
            assertEquals(forwardRecipe, undone.savedRecipe)
            assertEquals(sourceProof, undone.sources)
            assertCustody(saved, originalNamed, originals)

            click(hasContentDescription("Redo"), "one live Redo")
            val redone = awaitRoot("same owner live Redo with reverse recipe") { it.revision > undone.revision }
            assertEquals(undone.revision + 1L, redone.revision)
            assertEquals(dirty.current, redone.current)
            assertEquals(dirty.undo, redone.undo)
            assertEquals(dirty.redo, redone.redo)
            assertEquals(saved, redone.saved)
            assertEquals(forwardRecipe, redone.savedRecipe)
            assertEquals(sourceProof, redone.sources)
            assertCustody(saved, originalNamed, originals)
            scenario.onActivity { activity ->
                assertSame(ownerActivity, activity)
                assertTrue(activity.hasWindowFocus())
                assertEquals(1, observation.launchCount)
                assertEquals(1, observation.rawResultCount)
                assertEquals(1, observation.registeredResultCount)
                activity.gifStockPickerObservation = null
            }
            Log.i("GzGifStockPicker", "same host raw canceled requestCode=" + delivery.raw.requestCode +
                " oneBack=true undoRedo=true originalAndNamedIntact=true")
        }
    }

    private fun awaitNode(matcher: SemanticsMatcher, name: String) {
        val enabled = matcher and isEnabled()
        rule.waitUntil("one displayed " + name, 20_000) {
            rule.onAllNodes(enabled).fetchSemanticsNodes().size == 1 && rule.onNode(enabled).isDisplayed()
        }
    }

    private fun click(matcher: SemanticsMatcher, name: String) {
        awaitNode(matcher, name)
        rule.onNode(matcher and isEnabled()).assertIsDisplayed().performClick()
    }

    private fun awaitExternalPicker(automation: UiAutomation, observation: GifStockPickerObservation,
                                    systemPackages: Set<String>, deadline: Long): PickerWindow {
        while (SystemClock.elapsedRealtime() < deadline) {
            var launch = observation.launch
            if (launch == null) {
                // This wall-clock poll must drive the test scheduler until Compose launches the picker.
                rule.mainClock.advanceTimeByFrame()
                if (SystemClock.elapsedRealtime() >= deadline) break
                launch = observation.launch
            }
            if (launch != null) {
                assertEquals("image/*", launch.mimeType)
                val window = visiblePicker(automation, launch, systemPackages)
                if (window != null && SystemClock.elapsedRealtime() < deadline) return window
            }
            SystemClock.sleep(100)
        }
        val launch = observation.launch
        throw AssertionError("No attributable visible external picker before Back. Actual action=" +
            launch?.action + " explicit=" + launch?.component +
            ", launchRecorded=" + (launch != null) + ", " + observation.launchDiagnostics())
    }

    private fun visiblePicker(automation: UiAutomation, launch: GifStockPickerObservation.Launch,
                              systemPackages: Set<String>): PickerWindow? {
        val focus = defaultDisplayFocus() ?: return null
        val owner = focus.component.packageName
        if (focus.user != 0 || owner !in systemPackages || !isSupportedPicker(launch.action, focus.component) ||
            (launch.component != null && launch.component != focus.component)) return null

        val windows = if (Build.VERSION.SDK_INT >= 30) {
            automation.windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty()
        } else automation.windows
        val window = windows.singleOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.isFocused
        } ?: return null
        val root = automation.rootInActiveWindow ?: return null
        if (!root.refresh() || root.windowId != window.id || root.packageName?.toString() != owner || !root.isVisibleToUser) {
            return null
        }
        val windowBounds = Rect()
        window.getBoundsInScreen(windowBounds)
        if (windowBounds.isEmpty || !hasVisiblePickerContent(root, owner, windowBounds)) return null

        // Match the exact WindowManager focus on both sides of the live accessibility sample.
        return PickerWindow(focus, window.id).takeIf { defaultDisplayFocus() == focus }
    }

    private fun hasVisiblePickerContent(root: AccessibilityNodeInfo, owner: String, windowBounds: Rect): Boolean {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        val bounds = Rect()
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 128) {
            val node = pending.removeFirst()
            if (node.windowId != root.windowId || node.packageName?.toString() != owner || !node.isVisibleToUser) continue
            if (node !== root && (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) &&
                node.refresh() && node.windowId == root.windowId && node.packageName?.toString() == owner &&
                node.isVisibleToUser && (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())) {
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty && Rect.intersects(bounds, windowBounds)) return true
            }
            for (index in 0 until minOf(node.childCount, 128 - pending.size)) {
                node.getChild(index)?.let(pending::addLast)
            }
        }
        return false
    }

    private fun isSupportedPicker(action: String?, component: ComponentName): Boolean =
        when (Build.VERSION.SDK_INT) {
            29 -> action == Intent.ACTION_OPEN_DOCUMENT &&
                component.packageName in setOf("com.android.documentsui", "com.google.android.documentsui") &&
                component.className.endsWith(".documentsui.picker.PickActivity")
            35 -> action == MediaStore.ACTION_PICK_IMAGES &&
                component.className.endsWith(".photopicker.PhotoPickerActivity")
            else -> false
        }

    private fun defaultDisplayFocus(): Focus? {
        val lines = shell("dumpsys -t 3 window displays").lineSequence().map(String::trim).toList()
        val header = Regex("""Display: mDisplayId=(\d+)\b.*""")
        val display = lines.withIndex().filter { header.matches(it.value) }.singleOrNull() ?: return null
        if (header.matchEntire(display.value)?.groupValues?.get(1) != "0") return null
        val row = lines.asSequence().drop(display.index + 1)
            .singleOrNull { it.startsWith("mCurrentFocus=") } ?: return null
        val match = Regex("""mCurrentFocus=Window\{([0-9a-f]+) u(\d+) (\S+)\}""").matchEntire(row) ?: return null
        val component = ComponentName.unflattenFromString(match.groupValues[3]) ?: return null
        return Focus(match.groupValues[1], match.groupValues[2].toInt(), component)
    }

    private fun pressNativeBack(automation: UiAutomation, confirmTarget: (Int) -> Unit) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        val closed = -1
        val nextAction = AtomicInteger(KeyEvent.ACTION_DOWN)
        val task = FutureTask<Unit> {
            fun inject(action: Int, downTime: Long, eventTime: Long, successor: Int, edge: String) {
                val event = KeyEvent(downTime, eventTime, action, KeyEvent.KEYCODE_BACK, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                assertTrue("Back " + edge + " admission expired", SystemClock.elapsedRealtime() < deadline &&
                    nextAction.compareAndSet(action, successor))
                assertTrue("Back " + edge + " could not enter Android before the deadline", SystemClock.elapsedRealtime() < deadline)
                assertTrue("Android declined Back " + edge, automation.injectInputEvent(event, true))
            }

            // There is a single focused display, and Android synchronizes input windows on key-down.
            assertTrue("Back deadline expired before the focus check", SystemClock.elapsedRealtime() < deadline)
            confirmTarget(KeyEvent.ACTION_DOWN)
            val downTime = SystemClock.uptimeMillis()
            inject(KeyEvent.ACTION_DOWN, downTime, downTime, KeyEvent.ACTION_UP, "down")
            assertTrue("Back deadline expired before the post-down focus check",
                SystemClock.elapsedRealtime() < deadline && nextAction.get() == KeyEvent.ACTION_UP)
            confirmTarget(KeyEvent.ACTION_UP)
            inject(KeyEvent.ACTION_UP, downTime, SystemClock.uptimeMillis(), closed, "up")
        }
        Thread(task, "GzStockPickerBackInput").apply {
            isDaemon = true
            start()
        }
        try {
            task.get((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            assertTrue("Back input exceeded the existing deadline", SystemClock.elapsedRealtime() < deadline)
        } catch (timeout: TimeoutException) {
            throw AssertionError("Back input did not complete inside the existing deadline", timeout)
        } catch (failed: ExecutionException) {
            throw failed.cause ?: failed
        } finally {
            // A committed edge can finish after timeout. Closing admission prevents any following edge.
            nextAction.set(closed)
            task.cancel(false)
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun awaitRoot(stage: String, predicate: (Root) -> Boolean): Root {
        var current: Root? = null
        rule.waitUntil(stage, 25_000) {
            current = readRoot()
            current?.let(predicate) == true
        }
        return requireNotNull(current)
    }

    /** Only the exact bytes already committed to the base are parsed. No recovering reader is used. */
    private fun readRoot(): Root? = synchronized(GifRootRecoveryStore) {
        if (Files.notExists(rootFile.toPath(), NOFOLLOW_LINKS)) return@synchronized null
        val bytes = settledBytes(rootFile, 12_000_000L)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val identities = json.getJSONArray("identity")
        val recipes = json.getJSONArray("recipes")
        val owner = identities.getJSONObject(json.getInt("owner"))
        val ownerId = owner.getString("id")
        val active = recipes.getString(json.getInt("active"))
        val activeFrames = JSONObject(active).getJSONObject("photoTrack").getJSONArray("frames")
        val current = History(ownerId, owner.getString("name"), json.getString("route"),
            activeFrames.getJSONObject(json.getInt("photo")).getString("id"), active)
        fun history(rows: JSONArray): List<History> = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            History(identities.getJSONObject(row.getInt("owner")).getString("id"),
                row.getString("name"), row.getString("route"), row.getString("selected"), recipes.getString(row.getInt("doc")))
        }
        val sourceRows = json.getJSONArray("sources")
        val sources = buildMap {
            repeat(sourceRows.length()) { index ->
                val row = sourceRows.getJSONObject(index)
                if (row.getString("owner") == ownerId) {
                    val previous = put(row.getString("uri"), Original(row.getLong("bytes"), row.getString("sha256")))
                    assertNull("Duplicate current-owner source in raw recovery", previous)
                }
            }
        }
        Root(bytes, json.getLong("revision"), json.getString("tool"), current,
            NamedProjectRef(ProjectKind.GIF, owner.getString("project"), owner.getString("name"), owner.getString("version")),
            sources, recipes.getString(owner.getInt("saved")), history(json.getJSONArray("undo")), history(json.getJSONArray("redo")))
    }

    private fun namedPaths(name: String): Pair<File, File> {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "gz_gif_projects/" + key + ".gzgif") to
            File(context.filesDir, "named-project-identities/gif/" + key + ".id")
    }

    private fun namedBytes(saved: NamedProjectRef): NamedBytes = synchronized(GifStore) {
        val (payloadPath, identityPath) = namedPaths(saved.name)
        val payload = settledBytes(payloadPath, 12_000_000L)
        val identity = settledBytes(identityPath, 64L)
        assertEquals(saved.id, identity.toString(Charsets.UTF_8))
        assertEquals(saved.version, sha(payload))
        NamedBytes(payload, identity)
    }

    private fun assertCustody(saved: NamedProjectRef, before: NamedBytes, originals: Map<Uri, ByteArray>) {
        val named = namedBytes(saved)
        assertArrayEquals("Named GIF payload", before.payload, named.payload)
        assertArrayEquals("Named GIF identity", before.identity, named.identity)
        for ((uri, bytes) in originals) assertArrayEquals("GIF original bytes", bytes, readOriginal(uri))
    }

    private fun settledBytes(file: File, limit: Long): ByteArray {
        assertClean(file)
        assertTrue("Unexpected raw file " + file.name,
            Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1L..limit)
        return file.readBytes().also { assertClean(file) }
    }

    private fun assertAbsentFamily(file: File) {
        assertTrue("Fresh guest already has " + file.name, Files.notExists(file.toPath(), NOFOLLOW_LINKS))
        assertClean(file)
    }

    private fun assertClean(file: File) {
        val families = listOf("", ".save-pending", ".save-previous")
        for (family in families) {
            for (suffix in listOf("", ".new", ".bak")) {
                if (family.isEmpty() && suffix.isEmpty()) continue
                val path = File(file.path + family + suffix).toPath()
                assertTrue("Unsettled raw authority " + path.fileName, Files.notExists(path, NOFOLLOW_LINKS))
            }
        }
    }

    private fun publishPhoto(name: String, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri)).use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun assertDecodedPhoto(raw: ByteArray, color: Int) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size))
        try {
            assertEquals(32, bitmap.width)
            assertEquals(32, bitmap.height)
            val pixels = IntArray(32 * 32)
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            val actual = ByteBuffer.allocate(pixels.size * Int.SIZE_BYTES)
            actual.asIntBuffer().put(pixels)
            val expected = ByteBuffer.allocate(actual.capacity())
            repeat(pixels.size) { expected.putInt(color) }
            assertEquals("Independent decoded original ARGB SHA-256", sha(expected.array()), sha(actual.array()))
        } finally {
            bitmap.recycle()
        }
    }

    private fun readOriginal(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
