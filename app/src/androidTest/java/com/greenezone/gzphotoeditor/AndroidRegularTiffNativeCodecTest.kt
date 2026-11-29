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
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularTiffNativeCodecTest {
    @Test fun priorRegularPng16AndDngManifestsRetainTheirCanonicalBytes() = withStorage { _, files ->
        val recipe = EditDocumentCodec.encode(EditDocument()).toByteArray()
        val sha = sha256(recipe)
        files.put(files.record(sha), recipe, NativeWorkFiles.MAX_REGULAR_BYTES)
        val revision = """{"sha":"$sha","bytes":${recipe.size}}"""
        val regular = """
            "owner":"tiff-owner","source":"tiff-source","sourceRevision":8,"contentRevision":11,
            "uri":${JSONObject.quote(URI.toString())},"document":$revision,"entry":$revision,
            "clean":$revision,"reset":$revision,"history":{"undo":[],"redo":[]}
        """.trimIndent().replace("\n", "")
        val png = ""","precisionSource":{"sha256":"${PNG.sha256}","bytes":103,"width":3,"height":1}"""
        val dng = ""","precisionSource":{"sha256":"${DNG.sha256}","bytes":498,"width":3,"height":4,"format":"DNG"}"""
        for ((version, precision) in listOf(1 to "", 2 to png, 3 to dng)) {
            val source = """{"version":$version,"id":"tiff-work","mode":"REGULAR","regular":{$regular$precision},"records":["$sha"],"derivatives":[]}"""
                .toByteArray(Charsets.UTF_8)
            val ref = putManifest(files, source)
            val decoded = NativeWorkCodec(files).decode(ref)
            val expectedFormat = if (version == 3) RegularPrecisionFormat.DNG else RegularPrecisionFormat.PNG16
            val identity = when (version) {
                2 -> PNG
                3 -> DNG
                else -> null
            }
            assertEquals(expectedFormat, decoded.regular?.precisionFormat)
            assertEquals(identity, decoded.regular?.precision)
            assertEquals(ref, NativeWorkCodec(files).encode(decoded).manifest)
            assertArrayEquals(source, manifestBytes(files, ref))
        }
    }

    @Test fun nativeTiffNamedSaveAndReopenRetainV4IdentityAndBothHistorySides() = withStorage { context, files ->
        runBlocking {
            val state = current()
            val store = NativeWorkStore(context)
            val prepared = when (val result = store.prepare(state)) {
                is NativeWorkResult.Ok -> result.value
                is NativeWorkResult.Failed -> error("TIFF prepare failed " + result.reason)
            }
            val saved = try {
                store.saveNamed(ProjectSaveIntent.Create("TIFF source codec fixture"), prepared) as ProjectSaveResult.Saved
            } finally {
                store.release(prepared)
            }
            val name = requireNotNull(ProjectStore.loadNamed(context, saved.project.name))
            assertEquals(saved.project, name.project)
            assertEquals(prepared.manifest, name.content.linkedWork)
            assertEquals(URI, name.content.image)
            val root = JSONObject(String(manifestBytes(files, prepared.manifest), Charsets.UTF_8))
            assertEquals(4, root.getInt("version"))
            val source = root.getJSONObject("regular").getJSONObject("precisionSource")
            assertEquals("TIFF16", source.getString("format"))
            assertEquals(TIFF.sha256, source.getString("sha256"))
            assertEquals(TIFF.byteLength, source.getLong("bytes"))
            assertEquals(TIFF.width, source.getInt("width"))
            assertEquals(TIFF.height, source.getInt("height"))
            assertEquals(state, NativeWorkCodec(files).decode(prepared.manifest))
            val reopened = when (val result = store.loadNamed(prepared.manifest, saved.project)) {
                is NativeWorkResult.Ok -> requireNotNull(result.value.regular)
                is NativeWorkResult.Failed -> error("TIFF reopen failed " + result.reason)
            }
            val original = requireNotNull(state.regular)
            assertNotEquals(original.ownerId, reopened.ownerId)
            assertEquals(original.sourceId, reopened.sourceId)
            assertEquals(TIFF, reopened.precision)
            assertEquals(RegularPrecisionFormat.TIFF16, reopened.precisionFormat)
            assertEquals(original.document, reopened.document)
            assertEquals(original.document, reopened.clean)
            assertEquals(original.history, reopened.history)
            assertEquals(saved.project, reopened.savedRef)
        }
    }

    @Test fun tiffManifestRejectsLegacyAliasMissingIdentityAndNonExposureHistory() = withStorage { _, files ->
        val state = current()
        val ref = NativeWorkCodec(files).encode(state).manifest
        val sourceBytes = manifestBytes(files, ref)
        fun reject(edit: JSONObject.() -> Unit) {
            val json = JSONObject(String(sourceBytes, Charsets.UTF_8)).apply(edit)
            val invalid = putManifest(files, json.toString().toByteArray(Charsets.UTF_8))
            assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).decode(invalid) }
        }
        reject { put("version", 1) }
        reject { put("version", 2) }
        reject { put("version", 3) }
        reject { put("version", "4") }
        reject { put("version", 5) }
        reject { getJSONObject("regular").remove("precisionSource") }
        reject { precision().remove("format") }
        reject { precision().put("format", "DNG") }
        reject { precision().put("format", "PNG16") }
        reject { precision().put("format", "tiff16") }
        reject { precision().put("format", 4) }
        reject { precision().put("bytes", "864") }
        reject { precision().put("sha256", "invalid") }
        reject { put("link", JSONObject()) }

        val regular = requireNotNull(state.regular)
        assertThrows(IllegalArgumentException::class.java) { regular.copy(precision = null) }
        assertThrows(IllegalArgumentException::class.java) {
            NativeWorkCodec(files).encode(state.copy(link = NativeWorkLink()))
        }
        val bad = regular.copy(history = EditHistory(redo = listOf(EditDocument(quarterTurns = 1))))
        assertThrows(IllegalArgumentException::class.java) { NativeWorkCodec(files).encode(state.copy(regular = bad)) }
    }

    private fun current(): NativeWorkState {
        val neutral = EditDocument()
        val reduced = EditDocument(grade = Grade(exposure = -1f))
        val increased = EditDocument(grade = Grade(exposure = 1f))
        val regular = NativeRegularState(
            "tiff-owner", "tiff-source", 8, 11, URI, reduced, neutral, neutral, neutral,
            EditHistory(undo = listOf(neutral), redo = listOf(increased)), null, TIFF, RegularPrecisionFormat.TIFF16
        )
        return NativeWorkState("tiff-work", NativeWorkMode.REGULAR, regular, null, null)
    }

    private fun JSONObject.precision(): JSONObject = getJSONObject("regular").getJSONObject("precisionSource")

    private fun putManifest(files: NativeWorkFiles, data: ByteArray): NativeManifestRef =
        NativeManifestRef(sha256(data)).also { files.put(files.manifest(it.sha), data, NativeWorkFiles.MAX_INDEX_BYTES) }

    private fun manifestBytes(files: NativeWorkFiles, ref: NativeManifestRef): ByteArray {
        val file = files.manifest(ref.sha)
        return files.read(file, file.length(), NativeWorkFiles.MAX_INDEX_BYTES)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun withStorage(test: (Context, NativeWorkFiles) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "tiff-native-codec-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        try {
            test(isolated, NativeWorkFiles(isolated))
        } finally {
            root.deleteRecursively()
        }
    }

    private companion object {
        val URI: Uri = Uri.parse("content://com.greenezone.gzphotoeditor.fixture/tiff-source")
        val PNG = RegularPrecisionSource.Identity("0".repeat(64), 103L, 3, 1)
        val DNG = RegularPrecisionSource.Identity(
            "9a99a34bbe477222463334344e368e561328a2014c082a0980e54606d99565f0", 498L, 3, 4
        )
        val TIFF = RegularPrecisionSource.Identity(
            "d4ed899d20ab09a6329aa210b9d4c62ce7d00682207c7de11a0f3934e5d0d00c", 864L, 2, 2
        )
    }
}
