package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProHarmonicFillTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val size = ProPixelSize(128, 128)
    private val resolver get() = rule.activity.contentResolver

    @Test
    fun actualFillRemovesSmallMarkAndKeepsTheSourceMaskThroughUndoPngAndNamedReopen() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-edge-fill-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val name = "Edge fill proof"
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val owned = mutableListOf<Uri>()
        var composed = false
        try {
            val source = media("source") { output ->
                val picture = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    val colors = IntArray(size.pixelCount.toInt()) { index ->
                        val x = index % size.width
                        val y = index / size.width
                        if (x in 62..65 && y in 62..65) Color.RED else field(x, y)
                    }
                    picture.setPixels(colors, 0, size.width, 0, 0, size.width, size.height)
                    check(picture.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { picture.recycle() }
            }.also(owned::add)
            val destination = media("destination") { it.write(byteArrayOf(1, 12, 23, 34)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val checked = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            checked.bitmap.recycle()
            val initial = document(source.toString(), checked.source)
            val before = render(context, initial)
            assertEquals(Color.RED, before[64 * size.width + 64])
            assertEquals(0, Color.alpha(before[19 * size.width + 19]))
            val live = mutableStateOf(initial)
            val session = mutableStateOf(ProWorkspaceSession())
            val picker = exportTo(destination)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-fill-from-edges").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.onNodeWithText("Fill from edges · ${initial.layers.single().name}", substring = false).assertExists()
            awaitEditableCanvas().performTouchInput { click(center) }
            waitText("Filled from nearby edges.")
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                val result = live.value
                val current = result.layers.single()
                val original = initial.layers.single()
                assertEquals(original, current.copy(authoredClone = null))
                val retained = requireNotNull(current.authoredClone)
                val op = retained.recipe.operations.single()
                assertEquals(checked.source, retained.source)
                assertEquals(original.layerId, op.donor.ref.target.layerId)
                assertEquals(original.nativePlacementId, op.donor.ref.target.placementId)
                assertEquals(ProCloneOperationKind.HARMONIC_FILL, op.kind)
                assertEquals(op.stroke.destination.points.first(), op.stroke.donor)
                assertTrue(ProHarmonicFill.supported(op.donor.ref.region))
                result
            }
            val repaired = render(context, edited)
            val center = repaired[64 * size.width + 64]
            val expected = field(64, 64)
            assertTrue("center color " + Integer.toHexString(center),
                Color.red(center) in (Color.red(expected) - 2)..(Color.red(expected) + 2) &&
                    Color.green(center) in (Color.green(expected) - 2)..(Color.green(expected) + 2) &&
                    Color.blue(center) == Color.blue(expected) && Color.alpha(center) == 255)
            for (i in before.indices) {
                val x = i % size.width
                val y = i / size.width
                if (x !in 56..72 || y !in 56..72) assertEquals("outside $x,$y", before[i], repaired[i])
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 128 × 128.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            requireNotNull(resolver.openInputStream(destination)?.use(BitmapFactory::decodeStream)).let { image ->
                try { assertArrayEquals(repaired, pixels(image)) }
                finally { image.recycle() }
            }
            tapHistory("Undo")
            rule.waitUntil(15_000) { live.value == initial }
            rule.runOnIdle { assertTrue(session.value.history.undo.isEmpty()) }
            tapHistory("Redo")
            rule.waitUntil(15_000) { live.value == edited }

            val wire = ProStore.encode(edited)
            assertEquals(31, JSONObject(wire).getInt("version"))
            assertEquals(wire, ProStore.encode(requireNotNull(ProStore.decode(wire))))
            fun reject(mutate: (JSONObject, JSONObject) -> Unit) {
                val root = JSONObject(wire)
                val stroke = root.getJSONArray("layers").getJSONObject(0).getJSONObject("authoredClone")
                    .getJSONArray("strokes").getJSONObject(0)
                mutate(root, stroke)
                assertNull(ProStore.decode(root.toString()))
            }
            reject { root, _ -> root.put("version", 30) }
            reject { _, op -> op.remove("kind") }
            reject { _, op -> op.put("kind", "DONOR") }
            reject { _, op -> op.getJSONArray("donor").put(0, .25f.toBits()) }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(edited, saved.content.document)
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertArrayEquals(repaired, render(context, live.value))
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun cancelHeldFillReleasesItsStageAndAllowsAFeatheredRetry() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-cancel-fill-").toFile()
        val storedFiles = File(folder, "projects").apply { check(mkdir()) }
        val original = File(folder, "original.png")
        val destination = File(folder, "destination.png").apply { writeBytes(byteArrayOf(12, 34, 56, 78)) }
        val fixtureAuthority = activity.packageName + ".fill-fixture"
        val originalUri = Uri.parse("content://$fixtureAuthority/original.png")
        val outputUri = Uri.parse("content://$fixtureAuthority/destination.png")
        val nextRead = AtomicReference<ParcelFileDescriptor?>()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?) = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?,
                selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = when {
                uri == outputUri -> ParcelFileDescriptor.open(destination, ParcelFileDescriptor.parseMode(mode))
                uri == originalUri && mode == "r" ->
                    nextRead.getAndSet(null) ?: ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
                else -> throw FileNotFoundException(uri.toString())
            }
        }
        provider.attachInfo(activity, ProviderInfo().apply {
            authority = fixtureAuthority
            exported = false
        })
        val testResolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = storedFiles
            override fun getCacheDir() = folder
            override fun getContentResolver() = testResolver
        }
        val mounted = mutableStateOf(true)
        var composed = false
        try {
            val picture = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                for (y in 0 until size.height) for (x in 0 until size.width) {
                    val base = field(x, y)
                    val pixel = when {
                        x in 61..67 && y in 63..65 -> Color.RED
                        x in 46..75 && y in 91..95 -> Color.rgb(235, 28, 64)
                        x in 45..76 && y in 90..96 -> Color.rgb(
                            (235 + Color.red(base)) / 2, (28 + Color.green(base)) / 2, (64 + Color.blue(base)) / 2
                        )
                        else -> base
                    }
                    picture.setPixel(x, y, pixel)
                }
                original.outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { picture.recycle() }
            val originalBytes = original.readBytes()
            val verified = ProMaskSource.open(context, originalUri, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val initial = document(originalUri.toString(), verified.source)
            val before = render(context, initial)
            val live = mutableStateOf(initial)
            val session = mutableStateOf(ProWorkspaceSession())
            val picker = exportTo(outputUri)
            rule.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalContext provides context, LocalActivityResultRegistryOwner provides picker
                ) {
                    MaterialTheme {
                        ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                            onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                    }
                }
            }
            composed = true
            rule.openProTool("Repair")
            rule.onNodeWithTag("pro-fill-from-edges").performScrollTo().assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            rule.onNodeWithContentDescription("Hardness").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.35f)) }
            fun stages() = folder.listFiles().orEmpty().count { it.name.startsWith("pro-mask-source-") }
            fun cancelHeldStroke(stroke: () -> Unit) {
                rule.waitUntil(15_000) { stages() == 0 }
                val (previous, history) = rule.runOnIdle { live.value to session.value.history }
                val pipe = ParcelFileDescriptor.createPipe()
                pipe[1].use {
                    nextRead.set(pipe[0])
                    stroke()
                    rule.waitUntil(15_000) { nextRead.get() == null && stages() == 1 }
                    rule.onNodeWithTag("pro-cancel-repair-capture").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    waitText("Unfinished fill stroke canceled.")
                    // The reader's stage disappears while the provider writer still holds the pipe open.
                    rule.waitUntil(15_000) { stages() == 0 }
                    rule.runOnIdle {
                        assertEquals(previous, live.value)
                        assertEquals(history, session.value.history)
                    }
                }
            }
            fun centerMark() {
                awaitEditableCanvas().performTouchInput { click(center) }
            }
            cancelHeldStroke(::centerMark)
            rule.runOnIdle {
                assertEquals(initial, live.value)
                assertTrue(session.value.history.undo.isEmpty())
            }
            centerMark()
            waitText("Filled from nearby edges.")
            val edited = rule.runOnIdle {
                assertEquals(1, session.value.history.undo.size)
                val edit = requireNotNull(live.value.layers.single().authoredClone).recipe.operations.single()
                assertEquals(.35f, edit.stroke.destination.hardness, .001f)
                live.value
            }
            val after = render(context, edited)
            val center = after[64 * size.width + 64]
            val skirt = after[64 * size.width + 67]
            assertTrue(Color.green(center) in 76..80)
            assertTrue(Color.green(skirt) in 1..75)
            for (index in before.indices) {
                val x = index % size.width
                val y = index / size.width
                if (x !in 56..72 || y !in 56..72) assertEquals("outside $x,$y", before[index], after[index])
            }
            assertArrayEquals(originalBytes, original.readBytes())

            fun markLongObject() {
                awaitEditableCanvas().performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    val y = (93.5f / size.height - .5f) * edge
                    swipe(this.center + Offset((47.5f / size.width - .5f) * edge, y),
                        this.center + Offset((73.5f / size.width - .5f) * edge, y), durationMillis = 400)
                }
            }
            cancelHeldStroke(::markLongObject)
            assertArrayEquals(originalBytes, original.readBytes())
            markLongObject()
            waitText("2 fill strokes")
            val finished = rule.runOnIdle {
                assertEquals(2, session.value.history.undo.size)
                assertEquals(edited, session.value.history.undo.last().document)
                live.value
            }
            val operations = requireNotNull(finished.layers.single().authoredClone).recipe.operations
            assertEquals(requireNotNull(edited.layers.single().authoredClone).recipe.operations.single(), operations.first())
            assertEquals(initial.layers.single(), finished.layers.single().copy(authoredClone = null))
            val longMark = operations.last()
            assertEquals(ProCloneOperationKind.HARMONIC_FILL, longMark.kind)
            assertEquals(.35f, longMark.stroke.destination.hardness, .001f)
            assertTrue(longMark.stroke.destination.points.size > 2)
            val region = longMark.donor.ref.region
            assertTrue(region.width >= 30 && region.width > region.height)
            assertTrue(ProHarmonicFill.supported(region))

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 128 × 128.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val exportedImage = requireNotNull(BitmapFactory.decodeFile(destination.absolutePath))
            val result = try { pixels(exportedImage) } finally { exportedImage.recycle() }
            assertArrayEquals(render(context, finished), result)

            val core = result[93 * size.width + 60]
            val reference = field(60, 93)
            assertEquals(255, Color.alpha(core))
            assertTrue(Color.red(core) in (Color.red(reference) - 2)..(Color.red(reference) + 2))
            assertTrue(Color.green(core) in (Color.green(reference) - 2)..(Color.green(reference) + 2))
            assertTrue(Color.blue(core) in (Color.blue(reference) - 2)..(Color.blue(reference) + 2))
            val softEdge = 96 * size.width + 60
            assertTrue(Color.green(result[softEdge]) in
                (Color.green(after[softEdge]) + 1) until Color.green(field(60, 96)))
            assertOutsideFillSupport(after, result, listOf(longMark.stroke.destination))
            assertOutsideFillSupport(before, result, operations.map { it.stroke.destination })
            assertEquals(0, Color.alpha(result[19 * size.width + 19]))

            tapHistory("Undo")
            rule.waitUntil(15_000) { live.value == edited }
            assertArrayEquals(after, render(context, live.value))
            tapHistory("Redo")
            rule.waitUntil(15_000) { live.value == finished }
            val reopened = requireNotNull(ProStore.decode(ProStore.encode(finished)))
            assertEquals(finished, reopened)
            assertArrayEquals(result, render(context, reopened))
            rule.waitUntil(15_000) { stages() == 0 }
            assertArrayEquals(originalBytes, original.readBytes())
        } finally {
            nextRead.getAndSet(null)?.close()
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun cancelDuringHarmonicRelaxationRetiresTheCaptureWorker() = runBlocking {
        val width = 5
        val even = 2 * width + 2
        val odd = even - 1
        val low = 8 shl 8
        val high = 24 shl 8
        val initial = (5 * low + high) / 6
        val started = CompletableDeferred<Unit>()
        val continueSweep = CountDownLatch(1)
        val unwound = AtomicBoolean(false)
        val solved = AtomicBoolean(false)
        val capture = launch {
            ProMaskSource.ReadCancellation().run {
                val job = currentCoroutineContext()
                val values = IntArray(width * width) { index -> if (index % width < 3) low else high }
                values[even] = initial
                values[odd] = initial
                try {
                    relaxRepairHarmonicPlane(values, width, intArrayOf(even), 1, intArrayOf(odd), 1, maxSweeps = 4) {
                        // Wait at a sweep boundary only after both cells change in the actual solver scratch.
                        if (values[even] != initial && values[odd] != initial && started.complete(Unit)) {
                            check(continueSweep.await(15, TimeUnit.SECONDS)) { "Timed out waiting to cancel the fill" }
                        }
                        job.ensureActive()
                    }
                    solved.set(true)
                } finally {
                    unwound.set(true)
                }
            }
        }
        try {
            withTimeout(15_000) { started.await() }
            capture.cancel()
        } finally {
            continueSweep.countDown()
        }
        withTimeout(15_000) { capture.join() }
        assertTrue("The capture job should be canceled", capture.isCancelled)
        assertTrue("The worker must unwind before its canceled capture completes", unwound.get())
        assertFalse("A canceled solver must not return a completed plane", solved.get())
    }

    @Test
    fun earlierFillCanBeRemovedAfterNamedReopenWithoutChangingTheLaterFill() =
        editEarlierFill(adjustStrength = false)

    @Test
    fun earlierFillStrengthCanBeEditedAndReopenedWithoutChangingTheLaterFill() =
        editEarlierFill(adjustStrength = true)

    private fun editEarlierFill(adjustStrength: Boolean) {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "gz-review-earlier-fill-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val name = "Two owned fills"
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val owned = mutableListOf<Uri>()
        var composed = false
        try {
            val field = Color.rgb(24, 144, 64)
            val firstX = 40
            val laterX = 88
            val row = 64
            val first = row * size.width + firstX
            val later = row * size.width + laterX
            val source = media("two-marks") { output ->
                val picture = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    val input = IntArray(size.pixelCount.toInt()) { index ->
                        val x = index % size.width
                        val y = index / size.width
                        when {
                            y !in 62..65 -> field
                            x in 38..41 -> Color.RED
                            x in 86..89 -> Color.BLUE
                            else -> field
                        }
                    }
                    picture.setPixels(input, 0, size.width, 0, 0, size.width, size.height)
                    check(picture.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally { picture.recycle() }
            }.also(owned::add)
            val destination = media("fill-review-output") { it.write(byteArrayOf(1, 12, 23, 34)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val checked = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            checked.bitmap.recycle()
            assertEquals(size, checked.source.size)
            assertEquals(sourceBytes.size.toLong(), checked.source.bytes)
            val initial = document(source.toString(), checked.source)
            val live = mutableStateOf(initial)
            val session = mutableStateOf(ProWorkspaceSession())
            val picker = exportTo(destination)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            composed = true

            fun tag(value: String) = rule.onNodeWithTag(value).performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performTouchInput { click(center) }
            fun awaitReady(value: String) = rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag(value) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            fun marks() = live.value.layers.single().authoredClone?.recipe?.operations.orEmpty()
            fun fill(x: Int, count: Int) {
                awaitEditableCanvas().performTouchInput {
                    val scale = minOf(width, height).toFloat() / size.width
                    click(center + Offset((x + .5f - size.width / 2f) * scale, .5f * scale))
                }
                rule.waitUntil(15_000) { marks().size == count && session.value.history.undo.size == count }
            }

            rule.openProTool("Repair")
            tag("pro-fill-from-edges")
            fill(firstX, 1)
            fill(laterX, 2)
            val both = rule.runOnIdle { live.value }
            val operations = rule.runOnIdle { marks() }
            assertEquals(listOf(ProCloneOperationKind.HARMONIC_FILL, ProCloneOperationKind.HARMONIC_FILL),
                operations.map { it.kind })
            assertNotEquals(operations.first().id, operations.last().id)
            val bothPixels = render(context, both)
            assertEquals(field, bothPixels[first])
            assertEquals(field, bothPixels[later])

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(both, saved.content.document)
            fun reopen(document: ProDocument) {
                val named = requireNotNull(ProStore.loadNamed(context, name))
                assertEquals(document, named.content.document)
                rule.runOnIdle {
                    live.value = ProDocument()
                    session.value = ProWorkspaceSession()
                    generation.intValue++
                }
                waitText("Open a photo or create a canvas from Options.")
                option("Open project…")
                tapText(name, scroll = true)
                rule.waitUntil(15_000) { live.value == document && session.value.saveTarget.savedRef == named.project }
            }
            reopen(both)

            rule.openProTool("Repair")
            tag("pro-fill-from-edges")
            tag("pro-fill-review-open")
            rule.onNodeWithTag("pro-fill-review-row-1").assertExists()
            val history = rule.runOnIdle { session.value.history }
            fun previewFirstFill() {
                tag("pro-fill-review-row-0")
                if (adjustStrength) {
                    tag("pro-fill-review-adjust-strength")
                    rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
                    rule.onNodeWithContentDescription("Fill strength", substring = false)
                        .performScrollTo().assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(128f)) }
                    waitText("Fill strength · 50%")
                }
                tag("pro-fill-review-before")
                rule.onNodeWithTag("pro-fill-review-before").assertIsSelected()
                rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
                tag("pro-fill-review-after")
                awaitReady("pro-fill-review-apply")
                assertEquals(both, rule.runOnIdle { live.value })
                assertEquals(history, rule.runOnIdle { session.value.history })
            }

            previewFirstFill()
            tag("pro-fill-review-cancel")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("pro-fill-review-row-0").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(both, rule.runOnIdle { live.value })
            assertEquals(history, rule.runOnIdle { session.value.history })

            previewFirstFill()
            tag("pro-fill-review-apply")
            val expected = if (adjustStrength) {
                listOf(operations.first().copy(stroke = operations.first().stroke.copy(strength = 128)), operations.last())
            } else listOf(operations.last())
            rule.waitUntil(15_000) {
                marks() == expected && session.value.history.undo.size == history.undo.size + 1
            }
            val changed = rule.runOnIdle { live.value }
            val retained = requireNotNull(changed.layers.single().authoredClone)
            assertEquals(checked.source, retained.source)
            assertEquals(both, rule.runOnIdle { session.value.history.undo.last().document })
            assertEquals(both.layers.single().paintedMask, changed.layers.single().paintedMask)
            if (rule.onAllNodesWithTag("pro-fill-review-close").fetchSemanticsNodes().isNotEmpty()) {
                tag("pro-fill-review-close")
            }

            if (adjustStrength) {
                tapHistory("Undo")
                rule.waitUntil(15_000) { live.value == both && session.value.history.undo.size == history.undo.size }
                assertArrayEquals(bothPixels, render(context, rule.runOnIdle { live.value }))
                tapHistory("Redo")
                rule.waitUntil(15_000) { live.value == changed }
                option("Save project")
                waitText("Editable Pro project saved")
                assertEquals(changed, ProStore.decode(ProStore.encode(changed)))
                reopen(changed)
                assertEquals(expected, rule.runOnIdle { marks() })

                rule.openProTool("Repair")
                tag("pro-fill-from-edges")
                tag("pro-fill-review-open")
                tag("pro-fill-review-row-0")
                tag("pro-fill-review-adjust-strength")
                waitText("Fill strength · 50%")
                rule.onNodeWithTag("pro-fill-review-apply").assertIsNotEnabled()
                tag("pro-fill-review-close")
                assertEquals(changed, rule.runOnIdle { live.value })
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 128 × 128.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            val exported = requireNotNull(resolver.openInputStream(destination)?.use(BitmapFactory::decodeStream))
            try {
                val result = pixels(exported)
                // Straight opaque RGB at strength 128/255 blends red with the constant solved field.
                assertEquals(if (adjustStrength) Color.rgb(139, 72, 32) else Color.RED, result[first])
                assertEquals(field, result[later])
                for (i in result.indices) {
                    val x = i % size.width
                    val y = i / size.width
                    if (x !in 38..41 || y !in 62..65) assertEquals("unchanged $x,$y", bothPixels[i], result[i])
                }
            } finally { exported.recycle() }

            if (!adjustStrength) {
                tapHistory("Undo")
                rule.waitUntil(15_000) { live.value == both && session.value.history.undo.size == history.undo.size }
                assertArrayEquals(bothPixels, render(context, rule.runOnIdle { live.value }))
                assertEquals(saved, ProStore.loadNamed(context, name))
            }
            assertArrayEquals(sourceBytes, bytes(source))
        } finally {
            if (composed) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    /** Compare pixel centers to the authored stroke path without the app's coverage sampler. */
    private fun assertOutsideFillSupport(before: IntArray, after: IntArray, strokes: List<ProMaskStroke>) {
        var verified = 0
        for (index in before.indices) {
            val px = index % size.width + .5
            val py = index / size.width + .5
            val inside = strokes.any { stroke ->
                val radius = stroke.radius.toDouble() * minOf(size.width, size.height)
                val radiusSquared = radius * radius
                val points = stroke.points
                (0 until maxOf(1, points.lastIndex)).any { segment ->
                    val start = points[segment]
                    val end = points[minOf(segment + 1, points.lastIndex)]
                    val ax = start.x.toDouble() * size.width
                    val ay = start.y.toDouble() * size.height
                    val dx = (end.x.toDouble() - start.x) * size.width
                    val dy = (end.y.toDouble() - start.y) * size.height
                    val lengthSquared = dx * dx + dy * dy
                    val t = if (lengthSquared == 0.0) 0.0
                        else (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0.0, 1.0)
                    val x = px - ax - t * dx
                    val y = py - ay - t * dy
                    x * x + y * y <= radiusSquared
                }
            }
            if (!inside) {
                assertEquals("outside stroke support at $px,$py", before[index], after[index])
                verified++
            }
        }
        assertTrue(verified > before.size * 9 / 10)
    }

    private fun document(uri: String, source: ProMaskSourceRef): ProDocument {
        val layer = "71500000-0000-4000-8000-000000000001"
        val placement = "verified-edge-fill"
        val mask = ProPaintedMask("71500000-0000-4000-8000-000000000002", layer, placement, source,
            ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.15f, .15f)), .034f, 0))))
        val photo = ProLayer(uri, name = "Original photo", sourceSize = size, layerId = layer,
            sourcePlacement = ProSourcePlacement(placement, .5f, .5f, 1f), paintedMask = mask)
        return ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun field(x: Int, y: Int): Int = Color.rgb(35 + x / 2, 46 + y / 2, 132)

    private fun render(context: Context, document: ProDocument): IntArray {
        val image = ProRaster.renderOutput(context, document, size, preview = false)
        return try { pixels(image) } finally { image.recycle() }
    }

    private fun pixels(image: Bitmap): IntArray {
        assertEquals(size.width, image.width)
        assertEquals(size.height, image.height)
        return IntArray(size.pixelCount.toInt()).also { image.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }
    }

    private fun awaitEditableCanvas(): SemanticsNodeInteraction {
        val editable = hasTestTag("pro-canvas") and hasContentDescription("Pro editable composition", substring = false)
        rule.waitUntil(15_000) { rule.onAllNodes(editable).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNode(editable).assertIsDisplayed()
    }

    private fun tapHistory(label: String) {
        rule.onNodeWithContentDescription(label, substring = false).assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun tapText(label: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(label, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun option(label: String) {
        tapText("Options")
        tapText(label, scroll = true)
    }

    private fun waitText(label: String, substring: Boolean = false) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-edge-fill-" + role + "-" + System.nanoTime() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun bytes(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun exportTo(uri: Uri) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val request = input as Intent
                check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/png")
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }
}
