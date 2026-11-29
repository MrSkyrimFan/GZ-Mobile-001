package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.xml.sax.SAXException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularJpegMetadataTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = target.contentResolver

    @Test fun selectedExifSurvivesRestoredPickerAndMatchesTheRenderedJpeg() = verifyRoute(changeSource = false)

    @Test fun equalLengthSourceSubstitutionFailsBeforeTheJpegDestinationIsTouched() = verifyRoute(changeSource = true)

    @Test fun selectedCreditAndUsageTermsSurviveColdJpegPickerWithTheSelectedExif() =
        verifyRoute(changeSource = false, withRights = true)

    @Test fun rightsOnlyWritesStandardXmpWithoutTransferringAnyExifOrPrivateMetadata() =
        verifyRoute(changeSource = false, withRights = true, rightsOnly = true)

    @Test fun changedEmbeddedMetadataCannotReplaceTheSourceFrozenInThePendingExport() =
        verifyRoute(changeSource = true, withRights = true)

    private fun verifyRoute(changeSource: Boolean, withRights: Boolean = false, rightsOnly: Boolean = false) {
        val scope = Files.createTempDirectory(target.cacheDir.toPath(), "regular-exif-").toFile()
        val files = File(scope, "files").also { check(it.mkdir()) }
        val cache = File(scope, "cache").also { check(it.mkdir()) }
        val prefs = mutableSetOf<String>()
        fun isolate(base: Context) = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val scopedName = scope.name + "-" + name
                synchronized(prefs) { prefs += scopedName }
                return super.getSharedPreferences(scopedName, mode)
            }
        }
        val journal = PendingExportJournal(files)
        val source = insert("source")
        val output = insert("output")
        val unclaimed = insert("unclaimed")
        try {
            val fixture = sourceJpeg(scope)
            val plain = fixture.readBytes()
            val bytes = if (withRights) withForeignRights(plain) else plain
            assertNotNull(ExifInterface(fixture.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            write(source, bytes)
            write(output, SENTINEL)
            write(unclaimed, SENTINEL)

            val picker = FixturePicker(source)
            compose.setContent { editor(isolate(LocalContext.current), picker) }
            tap("Options")
            tap("New Photo")
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-tools").fetchSemanticsNodes().isNotEmpty() }
            tap("Options")
            tap("Export image…")
            tap("JPEG metadata…", scroll = true)
            waitText("Source orientation · 90° clockwise")
            if (!rightsOnly) {
                tap("Use source fields", scroll = true)
                compose.onNodeWithTag("regular-jpeg-exif-description").performScrollTo()
                    .performTextReplacement(EDITED_DESCRIPTION)
            }
            if (withRights) {
                tap("Use source credit and rights", scroll = true)
                val credit = compose.onNodeWithTag("regular-jpeg-xmp-credit")
                val terms = compose.onNodeWithTag("regular-jpeg-xmp-terms")
                credit.performScrollTo().assertTextContains(SOURCE_CREDIT).performTextReplacement(EDITED_CREDIT)
                terms.performScrollTo().assertTextContains(SOURCE_TERMS).performTextReplacement(EDITED_TERMS)
            }
            tap("Use selected metadata")
            tap("Save JPG")
            compose.waitUntil(15_000) { picker.code != null }

            val existing = requireNotNull(journal.read(ExportWorkspace.PHOTO))
            assertEquals(PendingExportPhase.PICKING, existing.phase)
            val frozen = requireNotNull(PhotoExportRequest.decode(existing)?.jpegMetadata)
            assertEquals(RegularJpegMetadata.Source(sha(bytes), bytes.size.toLong()), frozen.source)
            if (rightsOnly) assertTrue(frozen.values.isEmpty()) else {
                assertEquals(EDITED_DESCRIPTION, frozen.values[RegularJpegMetadata.Field.DESCRIPTION])
                assertEquals(DATE, frozen.values[RegularJpegMetadata.Field.CAPTURE_DATE])
            }
            if (withRights) {
                assertEquals(RegularJpegRights(EDITED_CREDIT, EDITED_TERMS), frozen.rights)
                val image = requireNotNull(PendingImageRecipe.decode(existing.recipe))
                val tampered = JSONObject(image.payload).apply {
                    getJSONObject("jpegMetadata").getJSONObject("rights").put("sourceGps", "unauthorized")
                }
                assertNull(PhotoExportRequest.decode(existing.copy(
                    recipe = image.copy(payload = tampered.toString()).encode()
                )))
            } else assertNull(frozen.rights)
            assertArrayEquals(SENTINEL, read(output))

            val registryState = Bundle()
            val originalActivity = compose.activity
            val code = compose.runOnIdle {
                picker.activityResultRegistry.onSaveInstanceState(registryState)
                requireNotNull(picker.code)
            }
            compose.activityRule.scenario.recreate()
            val restored = FixturePicker(source, code)
            compose.activityRule.scenario.onActivity { activity ->
                assertNotSame(originalActivity, activity)
                restored.activityResultRegistry.onRestoreInstanceState(registryState)
                activity.setContent { editor(isolate(activity), restored) }
            }
            compose.waitForIdle()
            assertEquals(existing.id, journal.read(ExportWorkspace.PHOTO)?.id)
            assertEquals(0, restored.launches)

            if (changeSource) {
                val changed = bytes.copyOf()
                val oldText = (if (withRights) SOURCE_CREDIT else ORIGINAL_DESCRIPTION).toByteArray(Charsets.US_ASCII)
                val offset = changed.indices.first { start -> start + oldText.size <= changed.size &&
                    oldText.indices.all { changed[start + it] == oldText[it] } }
                changed[offset] = 'B'.code.toByte()
                assertNotEquals(sha(bytes), sha(changed))
                assertEquals(bytes.size, changed.size)
                write(source, changed)
                compose.runOnIdle { restored.deliver(output) }
                waitText("The JPEG source changed after its metadata was selected.", substring = true)
                val retry = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                assertEquals(PendingExportPhase.RETRY, retry.phase)
                assertEquals(existing.recipe, retry.recipe)
                assertArrayEquals(SENTINEL, read(output))
                assertArrayEquals(changed, read(source))
                assertArrayEquals(SENTINEL, read(unclaimed))
            } else {
                compose.runOnIdle {
                    restored.deliver(output)
                    restored.deliver(unclaimed)
                }
                waitText("Saved 64 × 120", substring = true)
                assertNull(journal.read(ExportWorkspace.PHOTO))
                val exported = read(output)
                assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), exported.copyOf(3))
                val file = File(scope, "output.jpg").also { it.writeBytes(exported) }
                val exif = ExifInterface(file.path)
                if (rightsOnly) {
                    assertTrue(jpegHeader(exported).none { it.marker == 0xe1 && it.body.begins(EXIF) })
                    RegularJpegMetadata.Field.entries.forEach { assertNull(exif.getAttribute(it.tag)) }
                } else {
                    assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
                    assertEquals(DATE, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                    assertEquals("Fixture Camera", exif.getAttribute(ExifInterface.TAG_MAKE))
                    assertEquals("Model 4", exif.getAttribute(ExifInterface.TAG_MODEL))
                    assertEquals("Fixture Author", exif.getAttribute(ExifInterface.TAG_ARTIST))
                    assertEquals(EDITED_DESCRIPTION, exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
                    assertEquals("Fixture Copyright", exif.getAttribute(ExifInterface.TAG_COPYRIGHT))
                }
                assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
                if (withRights) assertIndependentRights(exported, !rightsOnly) else {
                    assertTrue(jpegHeader(exported).none { it.marker == 0xe1 && it.body.begins(XMP) })
                }
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
                try {
                    assertEquals(64, bitmap.width)
                    assertEquals(120, bitmap.height)
                    val top = bitmap.getPixel(24, 25)
                    val bottom = bitmap.getPixel(24, 94)
                    assertTrue(Color.red(top) > Color.blue(top) + 80)
                    assertTrue(Color.blue(bottom) > Color.red(bottom) + 80)
                } finally { bitmap.recycle() }
                assertArrayEquals(SENTINEL, read(unclaimed))
                assertArrayEquals(bytes, read(source))
            }
        } finally {
            journal.read(ExportWorkspace.PHOTO)?.let { journal.discard(it) }
            listOf(source, output, unclaimed).forEach { resolver.delete(it, null, null) }
            synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
            scope.deleteRecursively()
        }
    }

    @Composable
    private fun editor(context: Context, registry: FixturePicker) {
        CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides registry) {
            MaterialTheme(colorScheme = darkColorScheme()) { PhotoEditorScreen() }
        }
    }

    private fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String, scroll: Boolean = false) {
        waitText(label)
        val action = compose.onNodeWithText(label, substring = false)
        if (scroll) action.performScrollTo()
        action.assertIsDisplayed().performClick()
    }

    private fun insert(name: String): Uri = requireNotNull(resolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-exif-" + name + "-" + UUID.randomUUID() + ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    ))

    private fun write(uri: Uri, bytes: ByteArray) {
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sourceJpeg(root: File): File {
        val fixture = File(root, "source.jpg")
        val pixels = IntArray(120 * 64) { if (it % 120 < 60) Color.RED else Color.BLUE }
        val bitmap = Bitmap.createBitmap(pixels, 120, 64, Bitmap.Config.ARGB_8888)
        try {
            fixture.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(fixture.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DATE)
            setAttribute(ExifInterface.TAG_MAKE, "Fixture Camera")
            setAttribute(ExifInterface.TAG_MODEL, "Model 4")
            setAttribute(ExifInterface.TAG_ARTIST, "Fixture Author")
            setAttribute(ExifInterface.TAG_COPYRIGHT, "Fixture Copyright")
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, ORIGINAL_DESCRIPTION)
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,2/1,3/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        return fixture
    }

    /** Independent origin fixture. Native EXIF is present; XMP also carries fields never offered for export. */
    private fun withForeignRights(source: ByteArray): ByteArray {
        val foreign = """
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about="" xmlns:ps="http://ns.adobe.com/photoshop/1.0/"
                  xmlns:lic="http://ns.adobe.com/xap/1.0/rights/" xmlns:xmp="http://ns.adobe.com/xap/1.0/"
                  xmlns:exif="http://ns.adobe.com/exif/1.0/" ps:Credit="$SOURCE_CREDIT" xmp:Rating="5">
                <lic:UsageTerms><rdf:Alt>
                  <rdf:li xml:lang="x-default">$SOURCE_TERMS</rdf:li>
                  <rdf:li xml:lang="fr-FR">Contenu non sélectionné.</rdf:li>
                </rdf:Alt></lic:UsageTerms>
                <exif:GPSLatitude>51,30.00N</exif:GPSLatitude>
              </rdf:Description>
            </rdf:RDF>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val insertion = jpegHeader(source).first { it.marker != 0xe0 && !it.body.begins(EXIF) }.start
        val size = XMP.size + foreign.size
        val segment = ByteBuffer.allocate(4 + size).putShort(0xffe1.toShort()).putShort((2 + size).toShort())
            .put(XMP).put(foreign).array()
        return source.copyOfRange(0, insertion) + segment + source.copyOfRange(insertion, source.size)
    }

    private fun assertIndependentRights(jpeg: ByteArray, withExif: Boolean) {
        val header = jpegHeader(jpeg)
        val xmp = header.single { it.marker == 0xe1 && it.body.begins(XMP) }
        assertTrue(xmp.start < header.last().start) // The final header record is the first SOS.
        if (withExif) assertTrue(header.single { it.marker == 0xe1 && it.body.begins(EXIF) }.start < xmp.start)
        assertTrue(header.filter { it.marker == 0xe0 }.all { it.start < xmp.start })
        val xml = xmp.body.copyOfRange(XMP.size, xmp.body.size)
        val parser = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        parser.setEntityResolver { _, _ -> throw SAXException("Unexpected external resource") }
        val document = parser.parse(xml.inputStream())
        fun nodes(ns: String, key: String) = document.getElementsByTagNameNS(ns, key)
        val credit = nodes("http://ns.adobe.com/photoshop/1.0/", "Credit")
        assertEquals(1, credit.length)
        assertEquals(EDITED_CREDIT, credit.item(0).textContent)
        val usage = nodes("http://ns.adobe.com/xap/1.0/rights/", "UsageTerms")
        assertEquals(1, usage.length)
        val alt = nodes("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "Alt")
        assertEquals(1, alt.length)
        assertEquals(usage.item(0), alt.item(0).parentNode)
        val values = nodes("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "li")
        assertEquals(1, values.length)
        assertEquals(alt.item(0), values.item(0).parentNode)
        assertEquals("x-default", values.item(0).attributes
            .getNamedItemNS("http://www.w3.org/XML/1998/namespace", "lang").nodeValue)
        assertEquals(EDITED_TERMS, values.item(0).textContent)
        assertEquals(0, nodes("http://ns.adobe.com/exif/1.0/", "GPSLatitude").length)
        assertFalse(xml.toString(Charsets.UTF_8).contains("Rating"))
        assertFalse(xml.toString(Charsets.UTF_8).contains("Contenu non sélectionné"))
    }

    private data class Marker(val marker: Int, val start: Int, val body: ByteArray)

    private fun jpegHeader(bytes: ByteArray): List<Marker> {
        val view = ByteBuffer.wrap(bytes)
        assertEquals(0xffd8, view.short.toInt() and 0xffff)
        val segments = ArrayList<Marker>()
        while (view.remaining() >= 4) {
            val offset = view.position()
            val wire = view.short.toInt() and 0xffff
            assertEquals(0xff, wire shr 8)
            val count = (view.short.toInt() and 0xffff) - 2
            assertTrue(count in 0..view.remaining())
            segments += Marker(wire and 255, offset, ByteArray(count).also { view.get(it) })
            if (wire == 0xffda) return segments
        }
        error("JPEG header had no scan")
    }

    private fun ByteArray.begins(bytes: ByteArray): Boolean =
        size >= bytes.size && copyOfRange(0, bytes.size).contentEquals(bytes)

    private class FixturePicker(private val source: Uri, started: Int? = null) : ActivityResultRegistryOwner {
        @Volatile var code: Int? = started
            private set
        var launches = 0
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.PickVisualMedia ->
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(source))
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/jpeg", intent.type)
                        code = requestCode
                        launches++
                    }
                    else -> error("Unexpected JPEG metadata test picker contract")
                }
            }
        }

        fun deliver(destination: Uri) {
            activityResultRegistry.dispatchResult(requireNotNull(code), Activity.RESULT_OK, Intent().setData(destination))
        }
    }

    private companion object {
        const val DATE = "2024:02:29 03:04:05"
        const val ORIGINAL_DESCRIPTION = "Original camera caption"
        const val EDITED_DESCRIPTION = "New export caption"
        const val SOURCE_CREDIT = "Archived credit"
        const val SOURCE_TERMS = "Existing editorial license."
        const val EDITED_CREDIT = "Crédito © <Archivio> & 影像"
        const val EDITED_TERMS = "Editorial <use> only.\nCrédit requis & lié."
        val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val EXIF = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
        val SENTINEL = byteArrayOf(13, 22, 37, 49)
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
