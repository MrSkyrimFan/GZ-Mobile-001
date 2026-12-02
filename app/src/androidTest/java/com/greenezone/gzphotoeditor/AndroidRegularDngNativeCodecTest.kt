package com.greenezone.gzphotoeditor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeManifestRef
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkLink
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularDngNativeCodecTest {
    @Test fun legacyRegularAndPngPrecisionManifestsReopenAndReencodeExactly() = withCodec { files ->
        val neutral = EditDocument()
        val recipe = EditDocumentCodec.encode(neutral).toByteArray(Charsets.UTF_8)
        val recipeSha = sha256(recipe)
        files.put(files.record(recipeSha), recipe, NativeWorkFiles.MAX_REGULAR_BYTES)
        val recipeRef = """{"sha":"$recipeSha","bytes":${recipe.size}}"""
        val regularFields = """
            "owner":"owner","source":"source","sourceRevision":7,"contentRevision":9,"uri":${JSONObject.quote(URI.toString())},
            "document":$recipeRef,"entry":$recipeRef,"clean":$recipeRef,"reset":$recipeRef,"history":{"undo":[],"redo":[]}
        """.trimIndent().replace("\n", "")
        val precisionFields = ""","precisionSource":{"sha256":"${PNG_IDENTITY.sha256}","bytes":103,"width":3,"height":1}"""
        for ((version, payload) in listOf(1 to "", 2 to precisionFields)) {
            // This is the original on-disk manifest, sourced from independent custody fields.
            val bytes = """{"version":$version,"id":"work","mode":"REGULAR","regular":{$regularFields$payload},"records":["$recipeSha"],"derivatives":[]}"""
                .toByteArray(Charsets.UTF_8)
            val ref = writeManifest(files, bytes)
            val expected = if (version == 1) null else PNG_IDENTITY
            val decoded = NativeWorkCodec(files).decode(ref)
            val decodedRegular = requireNotNull(decoded.regular)
            assertEquals(expected, decodedRegular.precision)
            assertEquals(RegularPrecisionFormat.PNG16, decodedRegular.precisionFormat)
            assertEquals(neutral, decodedRegular.document)
            assertEquals(EditHistory(), decodedRegular.history)
            assertEquals(regular(precision = expected), decodedRegular)
            assertEquals(ref, NativeWorkCodec(files).encode(decoded).manifest)
            assertArrayEquals(bytes, readManifest(files, ref))
        }
    }

    @Test fun dngManifestRetainsExactSourceFormatAndEveryExposureRevision() = withCodec { files ->
        val neutral = EditDocument()
        val reduced = EditDocument(grade = Grade(exposure = -1f))
        val brightened = EditDocument(grade = Grade(exposure = 1f))
        val regular = regular(DNG_IDENTITY, RegularPrecisionFormat.DNG).copy(
            document = reduced,
            clean = reduced,
            history = EditHistory(undo = listOf(neutral), redo = listOf(brightened))
        )
        val workState = state(regular)
        val prepared = NativeWorkCodec(files).encode(workState)
        val bytes = readManifest(files, prepared.manifest)
        assertEquals(sha256(bytes), prepared.manifest.sha)
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(3, json.getInt("version"))
        assertFalse(json.has("link"))
        val source = json.getJSONObject("regular").getJSONObject("precisionSource")
        assertEquals(setOf("sha256", "bytes", "width", "height", "format"), source.keys().asSequence().toSet())
        assertEquals(DNG_IDENTITY.sha256, source.getString("sha256"))
        assertEquals(498L, source.getLong("bytes"))
        assertEquals(3, source.getInt("width"))
        assertEquals(4, source.getInt("height"))
        assertEquals("DNG", source.getString("format"))
        assertEquals(workState, NativeWorkCodec(files).decode(prepared.manifest))
        assertArrayEquals(
            """{"gzNativeWork":1,"manifest":"${prepared.manifest.sha}"}""".toByteArray(Charsets.US_ASCII),
            NativeWorkCodec.namedBytes(prepared.manifest)
        )
        assertEquals(prepared.manifest, NativeWorkCodec(files).encode(workState).manifest)

        // Same dimensions and length cannot collapse two distinct source identities.
        val otherIdentity = DNG_IDENTITY.copy(sha256 = "a".repeat(64))
        val changed = NativeWorkCodec(files).encode(state(regular.copy(precision = otherIdentity)))
        assertNotEquals(prepared.manifest, changed.manifest)
        assertEquals(otherIdentity, NativeWorkCodec(files).decode(changed.manifest).regular?.precision)
    }

    @Test fun invalidFormatAndVersionCombinationsCannotReadAsAValidWorkingState() = withCodec { files ->
        val dng = NativeWorkCodec(files).encode(state(regular(DNG_IDENTITY, RegularPrecisionFormat.DNG))).manifest
        val png = NativeWorkCodec(files).encode(state(regular(PNG_IDENTITY))).manifest
        val untyped = NativeWorkCodec(files).encode(state(regular())).manifest

        fun rejectManifest(ref: NativeManifestRef, edit: JSONObject.() -> Unit) {
            val input = JSONObject(String(readManifest(files, ref), Charsets.UTF_8)).apply(edit)
            val rejected = writeManifest(files, input.toString().toByteArray(Charsets.UTF_8))
            assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).decode(rejected) }
        }

        rejectManifest(dng) { put("version", 1) }
        rejectManifest(dng) { put("version", 2) }
        rejectManifest(dng) { put("version", "3") }
        rejectManifest(dng) { put("version", 4) }
        rejectManifest(dng) { getJSONObject("regular").remove("precisionSource") }
        rejectManifest(dng) { precision().remove("format") }
        rejectManifest(dng) { precision().put("format", "PNG16") }
        rejectManifest(dng) { precision().put("format", "dng") }
        rejectManifest(dng) { precision().put("format", 1) }
        rejectManifest(dng) { precision().put("format", JSONObject.NULL) }
        rejectManifest(dng) { precision().put("sha256", "invalid") }
        rejectManifest(dng) { precision().put("sha256", true) }
        rejectManifest(dng) { precision().put("bytes", "498") }
        rejectManifest(dng) { precision().put("width", 1) }
        rejectManifest(dng) { put("link", JSONObject()) }
        rejectManifest(png) { put("version", 3) }
        rejectManifest(png) { precision().put("format", "PNG16") }
        rejectManifest(untyped) { put("version", 2) }
    }

    @Test fun dngRequiresAnIdentityUnlinkedOwnershipAndExposureOnlyHistory() = withCodec { files ->
        assertThrows(IllegalArgumentException::class.java) { regular(format = RegularPrecisionFormat.DNG) }
        val dng = regular(DNG_IDENTITY, RegularPrecisionFormat.DNG)
        val impossibleCrop = dng.copy(precision = DNG_IDENTITY.copy(width = 1))
        assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).encode(state(impossibleCrop)) }
        assertThrows(IllegalArgumentException::class.java) {
            NativeWorkCodec(files).encode(state(dng).copy(link = NativeWorkLink()))
        }
        val incompatible = EditDocument(quarterTurns = 1)
        val changed = dng.copy(history = EditHistory(redo = listOf(incompatible)))
        assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).encode(state(changed)) }
    }

    @Test fun explicitPngSourceAssignmentKeepsItsOwnCanonicalManifestAndRejectsDowngrades() = withCodec { files ->
        val assignments = listOf(RegularWorkingProfile.SRGB to "sRGB", RegularWorkingProfile.DISPLAY_P3 to "displayP3")
        val legacy = NativeWorkCodec(files).encode(state(regular(PNG_IDENTITY))).manifest
        val legacyBytes = readManifest(files, legacy)
        val newReferences = assignments.map { (profile, token) ->
            val source = PNG_IDENTITY.copy(assignedSourceProfile = profile)
            val work = state(regular(source).copy(document = EditDocument(grade = Grade(exposure = .5f))))
            val ref = NativeWorkCodec(files).encode(work).manifest
            val bytes = readManifest(files, ref)
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            assertEquals(17, json.getInt("version"))
            assertEquals(setOf("sha256", "bytes", "width", "height", "assignedSourceProfile"),
                json.precision().keys().asSequence().toSet())
            assertEquals(token, json.precision().getString("assignedSourceProfile"))
            assertEquals(PNG_IDENTITY.sha256, json.precision().getString("sha256"))
            val reopened = NativeWorkCodec(files).decode(ref)
            assertEquals(work, reopened)
            assertEquals(ref, NativeWorkCodec(files).encode(reopened).manifest)

            fun reject(edit: JSONObject.() -> Unit) {
                val changed = JSONObject(String(bytes, Charsets.UTF_8)).apply(edit)
                val bad = writeManifest(files, changed.toString().toByteArray(Charsets.UTF_8))
                assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).decode(bad) }
            }
            reject { put("version", 2) }
            reject { precision().remove("assignedSourceProfile") }
            reject { precision().put("assignedSourceProfile", "adobeRGB") }
            reject { precision().put("assignedSourceProfile", JSONObject.NULL) }
            reject { precision().put("format", "PNG16") }
            reject { put("link", JSONObject()) }
            ref
        }
        assertNotEquals(newReferences[0], newReferences[1])
        assertEquals(PNG_IDENTITY, NativeWorkCodec(files).decode(legacy).regular?.precision)
        assertArrayEquals(legacyBytes, readManifest(files, legacy))
    }

    private fun JSONObject.precision(): JSONObject = getJSONObject("regular").getJSONObject("precisionSource")

    private fun state(regular: NativeRegularState) =
        NativeWorkState("work", NativeWorkMode.REGULAR, regular, null, null)

    private fun regular(
        precision: RegularPrecisionSource.Identity? = null,
        format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
    ): NativeRegularState {
        val neutral = EditDocument()
        return NativeRegularState(
            "owner", "source", 7, 9, URI, neutral, neutral, neutral, neutral, EditHistory(), null, precision, format
        )
    }

    private fun writeManifest(files: NativeWorkFiles, bytes: ByteArray): NativeManifestRef =
        NativeManifestRef(sha256(bytes)).also {
            files.put(files.manifest(it.sha), bytes, NativeWorkFiles.MAX_INDEX_BYTES)
        }

    private fun readManifest(files: NativeWorkFiles, ref: NativeManifestRef): ByteArray {
        val file = files.manifest(ref.sha)
        return files.read(file, file.length(), NativeWorkFiles.MAX_INDEX_BYTES)
    }

    private fun withCodec(test: (NativeWorkFiles) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "r05-native-codec-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        try {
            test(NativeWorkFiles(isolated))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        val URI: Uri = Uri.parse("content://com.greenezone.gzphotoeditor.fixture/source")
        val PNG_IDENTITY = RegularPrecisionSource.Identity("0".repeat(64), 103L, 3, 1)
        val DNG_IDENTITY = RegularPrecisionSource.Identity(
            "9a99a34bbe477222463334344e368e561328a2014c082a0980e54606d99565f0", 498L, 3, 4
        )
    }
}
