package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageQuality
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.CollageTileRecoveryStore
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.CollageWorkspaceSession
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCollageInheritedTypographyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectedDuplicateSourceTileKeepsEditableParagraphAndSiblingPixels() {
        val activity = rule.activity
        val folder = Files.createTempDirectory(activity.cacheDir.toPath(), "collage-typography-").toFile()
        val storage = object : ContextWrapper(activity) {
            override fun getFilesDir() = folder
        }
        val resolver = activity.contentResolver
        val media = mutableListOf<Uri>()
        fun provider(name: String, bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-collage-child-" + UUID.randomUUID() + "-" + name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            media += uri
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        }
        fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        val solid = Color.rgb(31, 58, 99)
        val originalBytes = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(solid)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            } finally { bitmap.recycle() }
        }
        val mounted = mutableStateOf(true)
        val epoch = mutableIntStateOf(0)
        val shown = mutableStateOf(CollageDocument())
        var launches = 0
        var destination: Uri? = null
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, input.action)
                    assertEquals("image/png", input.type)
                    launches++
                    dispatchResult(code, Activity.RESULT_OK, Intent().setData(requireNotNull(destination)))
                }
            }
        }
        try {
            val source = provider("original.png", originalBytes)
            val proof = ProMaskSourceRef(NamedProjectIdentity.version(originalBytes),
                originalBytes.size.toLong(), ProPixelSize(320, 320))
            val original = CollageDocument(List(2) { CollagePhoto(source.toString(), sourceIdentity = proof) },
                CollageLayout(template = CollageTemplate.SIDE_BY_SIDE, quality = CollageQuality.STANDARD))
            assertTrue(CollageStore.save(storage, "Collage typography base", original))
            val baseline = requireNotNull(CollageStore.loadNamed(storage, "Collage typography base"))
            val initial = mutableStateOf(original)
            rule.setContent {
                if (mounted.value) key(epoch.intValue) {
                    val work = remember { mutableStateOf(initial.value) }
                    val session = remember { mutableStateOf(CollageWorkspaceSession(entryDocument = initial.value)) }
                    CompositionLocalProvider(LocalContext provides storage,
                        LocalActivityResultRegistryOwner provides picker) {
                        CollageWorkspaceScreenContent(work.value, {
                            work.value = it
                            shown.value = it
                        }, {}, {}, session.value, { session.value = it })
                    }
                }
            }
            fun export(name: String, expectedLaunch: Int): Bitmap {
                val marker = byteArrayOf(9, 4, 3, 6)
                val target = provider(name, marker)
                destination = target
                option("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                rule.waitUntil(45_000) {
                    launches == expectedLaunch && rule.onAllNodesWithText("Collage saved", substring = true)
                        .fetchSemanticsNodes().isNotEmpty() && bytes(target).size > marker.size
                }
                val data = bytes(target)
                return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
            }
            val noText = export("before.png", 1)
            try {
                choose("collage-sections", "Photos")
                tap("Photo 2")
                choose("collage-tile-actions", "Edit selected")
                rule.waitUntil(24_000) {
                    rule.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().size == 1
                }
                choose("photo-tools", "Text")
                tap("+ Add text")
                val caption = "Café BOX BOX WIDE\nTYPE A C"
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(caption)
                dialogAction("Apply")
                tap("Typewriter")
                rule.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
                tap("Paragraph")
                choose("regular-text-paragraph-directions", "Left to right")
                choose("regular-text-paragraph-directions", "Justify")
                tap("Done")
                rule.waitUntil(30_000) {
                    shown.value.photos.getOrNull(1)?.edits?.creative?.text?.singleOrNull()?.paragraph?.justified == true
                }
                val completed = shown.value
                assertEquals(original.photos.first(), completed.photos.first())
                val text = completed.photos[1].edits.creative.text.single()
                assertEquals(caption, text.content)
                assertEquals("monospace", text.font.family)
                assertEquals(TextDirection.LTR, text.paragraph?.direction)
                assertEquals(original.photos.map { it.id }, completed.photos.map { it.id })
                assertEquals(original.photos.map { it.uri }, completed.photos.map { it.uri })
                val childReceipt = requireNotNull(CollageTileRecoveryStore.read(storage).draft)
                assertEquals(original.photos[1].id, childReceipt.selectedTileId)
                assertEquals(completed, childReceipt.document)

                rule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(original, shown.value) }
                rule.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()
                rule.runOnIdle { assertEquals(completed, shown.value) }
                option("Save project as…")
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                    .performTextReplacement("Collage typography copy")
                dialogAction("Save")
                rule.waitUntil(25_000) {
                    CollageStore.loadNamed(storage, "Collage typography copy")?.content == completed
                }

                rule.runOnIdle {
                    initial.value = CollageDocument()
                    shown.value = CollageDocument()
                    epoch.intValue++
                }
                option("Open project…")
                waitText("Collage typography copy")
                tap("Collage typography copy")
                dialogAction("Open")
                rule.waitUntil(24_000) { shown.value == completed }
                val withText = export("after.png", 2)
                try {
                    assertEquals(noText.width, withText.width)
                    assertEquals(noText.height, withText.height)
                    assertTrue(withText.width >= 961)
                    val left = IntArray(withText.width)
                    val right = IntArray(withText.width)
                    var ink = 0
                    for (y in 0 until withText.height) {
                        noText.getPixels(left, 0, left.size, 0, y, left.size, 1)
                        withText.getPixels(right, 0, right.size, 0, y, right.size, 1)
                        for (x in 0 until withText.width / 2) assertEquals(left[x], right[x])
                        for (x in withText.width / 2 until withText.width) {
                            if (Color.red(left[x]) < 90 && Color.red(right[x]) > 185 &&
                                Color.green(right[x]) > 185 && Color.blue(right[x]) > 185) ink++
                        }
                    }
                    assertTrue("The exported right tile must show the authored paragraph", ink > 200)
                } finally { withText.recycle() }
                assertEquals(baseline, CollageStore.loadNamed(storage, "Collage typography base"))
                assertArrayEquals(originalBytes, bytes(source))
            } finally { noText.recycle() }
        } finally {
            rule.runOnIdle { mounted.value = false }
            rule.waitForIdle()
            media.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun option(label: String) {
        rule.onNodeWithTag("workspace-options").performClick()
        tap(label)
    }

    private fun tap(label: String) {
        val node = rule.onNodeWithText(label, substring = false)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun choose(tag: String, label: String) {
        rule.onNodeWithTag(tag).performScrollToNode(hasText(label, substring = false))
        rule.onNodeWithText(label, substring = false).assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
    }

    private fun dialogAction(label: String) =
        rule.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog())).performClick()

    private fun waitText(label: String) = rule.waitUntil(24_000) {
        rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
    }
}
