package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.CRC32
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProSubjectBackgroundTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val resolver get() = rule.activity.contentResolver
    private val size = ProPixelSize(64, 64)

    @Test
    fun backgroundColorPhotoRestoreAndNamedReopenUseTheOwnedCutout() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "pro-subject-background-").toFile()
        val files = File(folder, "files").apply { check(mkdir()) }
        val context = object : ContextWrapper(activity) {
            override fun getFilesDir() = files
            override fun getCacheDir() = folder
        }
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        val name = "Subject background " + System.nanoTime().toString().takeLast(8)
        val owned = mutableListOf<Uri>()
        var hasContent = false
        try {
            val source = media("source") { out ->
                bitmap(size.width, size.height) { Color.MAGENTA }.useBitmap {
                    check(it.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            }.also(owned::add)
            val backdrop = media("backdrop") { out ->
                bitmap(96, 64) { x -> if (x in 13..82) Color.GREEN else Color.YELLOW }.useBitmap {
                    check(it.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            }.also(owned::add)
            val output = media("out") { it.write(byteArrayOf(11, 23, 37, 59)) }.also(owned::add)
            val sourceBytes = bytes(source)
            val backdropBytes = bytes(backdrop)
            val corrupt = media("corrupt") { it.write(damagedPng(backdropBytes)) }.also(owned::add)
            assertEquals(ProPixelSize(96, 64), ProImageGeometry.sourceSize(resolver, corrupt))
            val verified = ProMaskSource.open(context, source, size.edge, size.pixelCount)
            verified.bitmap.recycle()
            val initial = document(source.toString(), verified.source)
            val subject = initial.layers.single()
            val subjectId = requireNotNull(subject.layerId)
            val matte = checkNotNull(subject.paintedMask)
            ProRaster.renderOutput(context, initial, size, preview = false).useBitmap {
                assertEquals(0, it.getPixel(3, 32))
                assertEquals(128, Color.alpha(it.getPixel(23, 32)))
                assertEquals(Color.MAGENTA, it.getPixel(32, 32))
            }
            val live = mutableStateOf(initial)
            val session = mutableStateOf(ProWorkspaceSession())
            val picker = Destination(output)
            rule.setContent {
                if (mounted.value) key(generation.intValue) {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            ProWorkspaceScreenContent(document = live.value, onDocument = { live.value = it },
                                onBack = {}, onSwitch = {}, session = session.value, onSession = { session.value = it })
                        }
                    }
                }
            }
            hasContent = true
            rule.openProTool("Subject")
            awaitEnabled("pro-subject-background-open")
            tapTag("pro-subject-background-open")
            tapTag("pro-subject-background-photo")
            waitText("Background photo selection canceled.")
            rule.runOnIdle {
                assertEquals(1, picker.photoRequests)
                assertEquals(initial, live.value)
                assertTrue(session.value.history.undo.isEmpty())
            }

            tapTag("pro-subject-background-solid")
            rule.onNodeWithTag("pro-subject-background-colors").performScrollTo().assertIsDisplayed()
            rule.onNodeWithContentDescription("Blue", substring = false).performScrollTo()
                .assertIsDisplayed().performTouchInput { click(center) }
            waitText("Background color set.")
            val solid = rule.runOnIdle {
                val result = live.value
                assertEquals(subject, result.layers.last())
                assertEquals(subjectId, result.layers[session.value.selectedLayer].layerId)
                assertEquals(1, session.value.history.undo.size)
                assertEquals(ProLayerKind.SHAPE, result.layers.first().kind)
                result
            }
            val backgroundId = requireNotNull(solid.layers.first().layerId)
            ProRaster.renderOutput(context, solid, size, preview = false).useBitmap {
                assertEquals(0xff368fff.toInt(), it.getPixel(3, 32))
                assertEquals(Color.MAGENTA, it.getPixel(32, 32))
            }

            tapTag("pro-subject-background-cutout")
            waitText("Original photo shown.")
            val shown = rule.runOnIdle { live.value }
            assertEquals(matte.copy(enabled = false), shown.layers.last().paintedMask)
            ProRaster.renderOutput(context, shown, size, preview = false).useBitmap {
                assertEquals(Color.MAGENTA, it.getPixel(3, 32))
            }
            tapTag("pro-subject-background-cutout")
            waitText("Subject cutout restored.")
            rule.runOnIdle { assertEquals(solid, live.value) }

            rule.runOnIdle { picker.selected = corrupt }
            tapTag("pro-subject-background-photo")
            waitText("The background photo could not be opened.")
            rule.runOnIdle {
                assertEquals(2, picker.photoRequests)
                assertEquals(solid, live.value)
                assertEquals(3, session.value.history.undo.size)
            }

            rule.runOnIdle { picker.selected = backdrop }
            tapTag("pro-subject-background-photo")
            waitText("Background photo set.")
            val edited = rule.runOnIdle {
                val result = live.value
                assertEquals(3, picker.photoRequests)
                assertEquals(2, result.layers.size)
                assertEquals(backgroundId, result.layers.first().layerId)
                assertEquals(backdrop.toString(), result.layers.first().uri)
                assertEquals(ProPixelSize(96, 64), result.layers.first().sourceSize)
                assertNotNull(result.layers.first().edits.cropFrame)
                assertEquals(subject, result.layers.last())
                assertEquals(subjectId, result.layers[session.value.selectedLayer].layerId)
                assertEquals(4, session.value.history.undo.size)
                result
            }

            option("Export image…")
            tapText("JPEG · JPG  ▾")
            tapText("PNG · Lossless")
            tapText("Save PNG")
            waitText("Exported 64 × 64.", substring = true)
            rule.waitUntil(15_000) { PendingExportJournal(context.filesDir).read(ExportWorkspace.PRO) == null }
            requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream)).useBitmap { png ->
                assertEquals(size.width, png.width)
                assertEquals(size.height, png.height)
                assertEquals(Color.GREEN, png.getPixel(0, 2))
                assertEquals(Color.GREEN, png.getPixel(63, 61))
                assertEquals(Color.MAGENTA, png.getPixel(32, 32))
                val soft = png.getPixel(23, 32)
                assertEquals(255, Color.alpha(soft))
                assertTrue(Color.red(soft) in 126..129)
                assertTrue(Color.green(soft) in 126..129)
                assertTrue(Color.blue(soft) in 126..129)
            }

            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == solid }
            rule.onNodeWithContentDescription("Redo", substring = false).assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edited }

            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Editable Pro project saved")
            rule.waitUntil(15_000) { session.value.saveTarget.savedRef?.name == name }
            val ref = requireNotNull(rule.runOnIdle { session.value.saveTarget.savedRef })
            val saved = requireNotNull(ProStore.loadNamed(context, name))
            assertEquals(ref, saved.project)
            assertEquals(edited, saved.content.document)
            assertEquals(14, JSONObject(ProStore.encode(saved.content.document)).getInt("version"))
            rule.runOnIdle {
                live.value = ProDocument()
                session.value = ProWorkspaceSession()
                generation.intValue++
            }
            waitText("Open a photo or create a canvas from Options.")
            option("Open project…")
            tapText(name, scroll = true)
            rule.waitUntil(15_000) { live.value == edited && session.value.saveTarget.savedRef == saved.project }
            assertEquals(backgroundId, ProSubjectBackground.target(saved.content.document, subjectId)?.existing?.layerId)
            rule.openProTool("Layers")
            rule.selectProLayer("Subject portrait")
            rule.openProTool("Subject")
            awaitEnabled("pro-subject-background-open")
            tapTag("pro-subject-background-open")
            tapTag("pro-subject-background-remove")
            waitText("Background layer removed.")
            rule.runOnIdle { assertEquals(initial, live.value) }
            rule.onNodeWithContentDescription("Undo", substring = false).assertIsEnabled()
                .performTouchInput { click(center) }
            rule.waitUntil(15_000) { live.value == edited }
            assertArrayEquals(sourceBytes, bytes(source))
            assertArrayEquals(backdropBytes, bytes(backdrop))
        } finally {
            if (hasContent) {
                rule.runOnIdle { mounted.value = false }
                rule.waitForIdle()
            }
            ProStore.delete(context, name)
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun backgroundTransactionPreservesRootHierarchyAndRefusesLockedOrMovedBackdrop() {
        val original = document("content://subject-background/fixture", ProMaskSourceRef("a".repeat(64), 419L, size))
        val subject = original.layers.single()
        val subjectId = requireNotNull(subject.layerId)
        val group = ProLayerNode.Group(id(4), "Portrait group", listOf(ProLayerNode.Layer(subjectId)))
        val grouped = original.copy(layerTree = ProLayerTree(listOf(group)))
        val colored = requireNotNull(ProSubjectBackground.solid(grouped, subjectId, Color.CYAN))
        val target = requireNotNull(ProSubjectBackground.target(colored, subjectId))
        val root = ProLayerNode.Layer(target.id)
        assertEquals(listOf(root, group), colored.layerTree?.roots)
        assertEquals(subject, colored.layers.last())
        assertEquals(colored, ProSubjectBackground.solid(colored, subjectId, Color.CYAN))
        assertEquals(grouped, ProSubjectBackground.remove(colored, subjectId))
        val locked = colored.withLayerTree(ProLayerTree(listOf(root.copy(locked = true), group)))
        assertNull(ProSubjectBackground.solid(locked, subjectId, Color.BLUE))
        assertNull(ProSubjectBackground.remove(locked, subjectId))
        val moved = colored.withLayerTree(ProLayerTree(listOf(group, root)))
        assertNull(ProSubjectBackground.photo(moved, subjectId, "content://background/photo", size))
        assertNull(ProSubjectBackground.remove(moved, subjectId))
        val disabled = requireNotNull(ProSubjectBackground.cutout(colored, subjectId, false))
        assertEquals(colored.layers.first(), disabled.layers.first())
        assertEquals(subject.paintedMask?.copy(enabled = false), disabled.layers.last().paintedMask)
        assertEquals(colored, ProSubjectBackground.cutout(disabled, subjectId, true))
    }

    private fun document(uri: String, source: ProMaskSourceRef): ProDocument {
        val basis = ProSubjectBasis(id(1), "source-placement", source)
        val guide = ProSubjectHint(id(2), ProSubjectHintKind.KEEP, listOf(ProMaskPoint(.3f, .5f)), .02f)
        val samples = ByteArray(size.pixelCount.toInt()) { i ->
            when (i % size.width) {
                in 24..39 -> -1
                23, 40 -> 128.toByte()
                else -> 0
            }
        }
        val matte = ProSubjectMatte(ProSubjectMask.restore(basis, size, samples),
            ProSubjectGuidance(basis, listOf(guide)))
        val mask = ProPaintedMask(id(3), basis.layerId, basis.placementId, source, subject = matte)
        val layer = ProLayer(uri, name = "Subject portrait", aspect = 1f, sourceSize = size, layerId = basis.layerId,
            sourcePlacement = ProSourcePlacement(basis.placementId, .5f, .5f, 1f), paintedMask = mask)
        return ProDocument(listOf(layer), background = ProBackground.TRANSPARENT, canvasSize = size)
    }

    private fun bitmap(width: Int, height: Int, color: (Int) -> Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(width * height) { color(it % width) }
            setPixels(pixels, 0, width, 0, 0, width, height)
        }

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try { block(this) } finally { recycle() }

    private fun id(value: Int): String = "91300000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun awaitEnabled(tag: String) = rule.waitUntil(15_000) {
        rule.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun waitText(text: String, substring: Boolean = false) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tapText(text: String, scroll: Boolean = false) {
        val node = rule.onNodeWithText(text, substring = false)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun option(text: String) {
        tapText("Options")
        tapText(text, scroll = true)
    }

    private fun media(role: String, write: (OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gz-defringe-$role-${System.nanoTime()}.png")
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

    private fun damagedPng(original: ByteArray): ByteArray {
        val damaged = original.copyOf()
        val bytes = ByteBuffer.wrap(damaged)
        var offset = 8
        var found = false
        while (offset + 12 <= damaged.size) {
            val length = bytes.getInt(offset)
            val type = bytes.getInt(offset + 4)
            if (type == 0x49444154 && length > 0) {
                damaged.fill(0, offset + 8, offset + 8 + length)
                val crc = CRC32().apply { update(damaged, offset + 4, 4 + length) }
                bytes.putInt(offset + 8 + length, crc.value.toInt())
                found = true
            }
            offset += 12 + length
        }
        check(found)
        return damaged
    }

    private class Destination(val output: Uri) : ActivityResultRegistryOwner {
        var selected: Uri? = null
        var photoRequests: Int = 0

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia -> {
                        photoRequests++
                        val photo = selected
                        if (photo == null) dispatchResult(requestCode, Activity.RESULT_CANCELED, null as Intent?)
                        else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(photo))
                    }
                    is ActivityResultContracts.StartActivityForResult -> {
                        val request = input as Intent
                        check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/png")
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(output))
                    }
                    else -> error("Unexpected picker contract: $contract")
                }
            }
        }
    }
}
