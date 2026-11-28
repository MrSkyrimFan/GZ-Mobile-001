package com.greenezone.gzphotoeditor

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class AndroidProAtomicStoreTest {
    private fun denseDrawing(strokeCount: Int = 160): ProDocument {
        val points = List(500) { index ->
            val a = 0.00012345678f
            val b = 0.00045678912f
            if (index % 2 == 0) BrushPoint(a, b) else BrushPoint(b, a)
        }
        val edits = EditDocument(creative = CreativeDocument(strokes = List(strokeCount) { InkStroke(points) }))
        return ProDocument(listOf(ProLayer("", edits = edits, name = "Dense QA ink", kind = ProLayerKind.DRAWING)))
    }

    private fun coordinateText(drawing: ProDocument): String =
        drawing.layers.single().edits.creative.strokes.first().points.joinToString(";") { "${it.x},${it.y}" }

    private fun writeLegacyDrawing(file: File, drawing: ProDocument) {
        val envelope = JSONObject(file.readText())
        val layer = envelope.getJSONArray("layers").getJSONObject(0)
        val strokes = drawing.layers.single().edits.creative.strokes
        val stroke = strokes.first()
        val neutral = layer.getString("edits")
        val recipe = neutral.replace("creative.ink.count=0", "creative.ink.count=${strokes.size}")
        assertNotEquals(neutral, recipe)
        val placeholder = "gz-audit-legacy-recipe"
        layer.put("edits", placeholder)
        val outside = envelope.toString()
        val field = JSONObject.quote(placeholder)
        val coordinates = coordinateText(drawing)
        assertTrue(coordinates.length * strokes.size > 2_000_000)
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(outside.substringBefore(field))
            writer.write(JSONObject.quote(recipe).dropLast(1))
            repeat(strokes.size) { index ->
                val key = "creative.ink.$index."
                writer.write("\\n${key}color=${stroke.color}\\n${key}opacity=${stroke.opacity}")
                writer.write("\\n${key}width=${stroke.thickness}\\n${key}erase=${stroke.erase}")
                writer.write("\\n${key}points=")
                writer.write(coordinates)
            }
            writer.write('"'.code)
            writer.write(outside.substringAfter(field))
        }
    }

    private fun fileSha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val chunk = ByteArray(8192)
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                digest.update(chunk, 0, read)
            }
        }
        return digest.digest()
    }

    private fun projectFile(root: File, name: String): File {
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(root, "gz_pro_projects/$id.gzpro")
    }

    @Test fun legacyCanonicalWriterBytesAndAmbiguousShapeSelectionSurvive() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for (version in 5..7) {
            val expected = assets.open("pro02-legacy/prostore-v$version.json").use { it.readBytes() }
            val text = expected.toString(Charsets.UTF_8)
            assertEquals(version, JSONObject(text).getInt("version"))
            val recovered = requireNotNull(ProStore.decode(text))
            assertTrue(recovered.layers.all { it.layerId == null })
            assertArrayEquals(expected, ProStore.encode(recovered).toByteArray(Charsets.UTF_8))
            when (version) {
                5 -> {
                    val reopened = requireNotNull(ProStore.decode(text))
                    assertEquals(recovered.layers[0], recovered.layers[1])
                    assertNotSame(recovered.layers[0], recovered.layers[1])
                    assertEquals(1, ProHistoryEntry(recovered, selectedLayer = 1)
                        .selectionAfter(ProHistoryEntry(reopened, selectedLayer = 1)))
                }
                6 -> {
                    assertEquals(12f, requireNotNull(recovered.sourceAspectRatio), 0f)
                    assertNull(recovered.canvasSize)
                    assertNull(recovered.layers.single().sourceSize)
                }
                7 -> {
                    assertEquals(ProPixelSize(320, 240), recovered.canvasSize)
                    assertEquals(ProPixelSize(320, 240), recovered.layers.single().sourceSize)
                    assertEquals("golden-v7-placement", recovered.layers.single().nativePlacementId)
                }
            }
        }
    }

    @Test fun identifiedAndLegacyLayersKeepTheirExactIdentityThroughNamedSave() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Layer identity " + System.nanoTime().toString().takeLast(10)
        val legacy = ProLayer("", name = "Same paint", kind = ProLayerKind.DRAWING)
        val first = legacy.withNewLayerId()
        val second = legacy.withNewLayerId()
        val document = ProDocument(listOf(first, legacy, second))
        val reset = document.copy(layers = listOf(first))
        assertNotEquals(first.layerId, second.layerId)

        val encoded = ProStore.encode(document)
        assertEquals(8, JSONObject(encoded).getInt("version"))
        assertEquals(document, ProStore.decode(encoded))
        assertEquals(encoded, ProStore.encode(requireNotNull(ProStore.decode(encoded))))
        try {
            assertTrue(ProStore.save(context, name, document, reset))
            val bytes = projectFile(context.filesDir, name).readBytes()
            val reopened = requireNotNull(ProStore.loadProject(context, name))
            assertEquals(document, reopened.document)
            assertEquals(reset, reopened.resetDocument)
            assertFalse(ProStore.save(context, name, document.copy(layers = listOf(first, first)), reset))
            assertArrayEquals(bytes, projectFile(context.filesDir, name).readBytes())
        } finally {
            ProStore.delete(context, name)
        }
    }

    @Test fun v8RejectsInvalidLayerIdentityWithoutChangingLegacyRows() {
        val legacy = ProLayer("", name = "Paint", kind = ProLayerKind.DRAWING)
        val first = legacy.withNewLayerId()
        val second = legacy.withNewLayerId()
        val encoded = ProStore.encode(ProDocument(listOf(first, second)))
        for (badId in listOf(JSONObject.NULL, 12, "broken", "00000000-0000-0000-0000-000000000000", first.layerId)) {
            val invalid = JSONObject(encoded)
            invalid.getJSONArray("layers").getJSONObject(1).put("layerId", badId)
            assertNull(ProStore.decode(invalid.toString()))
        }
        val identityless = JSONObject(encoded)
        identityless.getJSONArray("layers").getJSONObject(0).remove("layerId")
        identityless.getJSONArray("layers").getJSONObject(1).remove("layerId")
        assertNull(ProStore.decode(identityless.toString()))

        val v5 = ProDocument(listOf(legacy))
        val legacyWithUnknownKey = JSONObject(ProStore.encode(v5))
        legacyWithUnknownKey.getJSONArray("layers").getJSONObject(0).put("layerId", first.layerId)
        assertEquals(v5, ProStore.decode(legacyWithUnknownKey.toString()))
    }

    @Test fun legacyV7ParentStagesRegularFinishOnlyForExactPinnedRevision() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val store = NativeWorkStore(context)
        val earlierLeases = store.outstandingStageLeasesForTest()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gz-layer-identity-" + System.nanoTime() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        try {
            val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                requireNotNull(resolver.openOutputStream(uri)).use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                image.recycle()
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))

            val golden = instrumentation.context.assets.open("pro02-legacy/prostore-v7.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val fixtureUri = JSONObject.quote("content://fixture/legacy/pixel")
            assertEquals(2, golden.split(fixtureUri).size)
            val exact = golden.replace(fixtureUri, JSONObject.quote(uri.toString()))
            val parent = requireNotNull(ProStore.decode(exact))
            assertEquals("golden-v7-placement", parent.layers.single().nativePlacementId)
            assertNull(parent.layers.single().layerId)
            assertEquals(exact, ProStore.encode(parent))
            val bytes = exact.toByteArray(Charsets.UTF_8)

            val derivative = when (val result = store.stageDerivative(parent)) {
                is NativeWorkResult.Ok -> result.value
                is NativeWorkResult.Failed -> error("Legacy derivative preparation failed: " + result.reason)
            }
            try {
                assertEquals(NativeWorkFiles.digest(bytes), derivative.parent.sha)
                assertEquals(bytes.size.toLong(), derivative.parent.bytes)
                val regular = EditDocument(grade = Grade(exposure = .1f))
                val returned = when (val result = store.stageFinish(parent, derivative, regular)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> error("Legacy linked return failed: " + result.reason)
                }
                try {
                    assertEquals(derivative.parent.sha, returned.proParentSha)
                    val wrong = parent.copy(layers = listOf(parent.layers.single().withNewLayerId()))
                    val reset = requireNotNull(ProImageGeometry.reset(wrong)).layers.single()
                    assertEquals(wrong.layers.single().layerId, reset.layerId)
                    assertEquals(wrong.layers.single().sourcePlacement, reset.sourcePlacement)
                    val rejected = store.stageFinish(wrong, derivative, regular)
                    if (rejected is NativeWorkResult.Ok) store.release(rejected.value)
                    assertEquals(NativeWorkResult.Failed(NativeWorkFailure.STALE), rejected)
                } finally {
                    store.release(returned)
                }
            } finally {
                store.release(derivative)
            }
            assertEquals(earlierLeases, store.outstandingStageLeasesForTest())
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun oversizedCurrentOrResetRecipeCannotReplaceAHealthyNamedProject() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Dense guard " + System.nanoTime().toString().takeLast(10)
        val healthy = ProDocument(listOf(ProLayer("", name = "Healthy", kind = ProLayerKind.DRAWING)))
        val reset = healthy.copy(layers = listOf(healthy.layers.single().copy(name = "Prior baseline")))
        val dense = denseDrawing()
        val file = projectFile(context.filesDir, name)
        try {
            assertTrue(ProMath.valid(dense))
            val strokes = dense.layers.single().edits.creative.strokes
            assertTrue(coordinateText(dense).length * strokes.size > 2_000_000)
            assertTrue(ProStore.save(context, name, healthy, reset))
            val priorBytes = file.readBytes()

            assertFalse("Oversized current recipe was reported saved", ProStore.save(context, name, dense, reset))
            assertArrayEquals(priorBytes, file.readBytes())
            assertFalse("Oversized reset recipe was reported saved", ProStore.save(context, name, healthy, dense))
            assertArrayEquals(priorBytes, file.readBytes())
            val recovered = requireNotNull(ProStore.loadProject(context, name))
            assertEquals(healthy, recovered.document)
            assertEquals(reset, recovered.resetDocument)
        } finally {
            ProStore.delete(context, name)
        }
    }

    @Test fun loadRecoversAnOlderOversizedRecipeWithinTheExistingProjectBudget() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Legacy ink " + System.nanoTime().toString().takeLast(10)
        val dense = denseDrawing(strokeCount = 154)
        val skeleton = dense.copy(layers = listOf(dense.layers.single().copy(edits = EditDocument())))
        val file = projectFile(context.filesDir, name)
        try {
            assertTrue(ProStore.save(context, name, skeleton))
            writeLegacyDrawing(file, dense)
            assertTrue(file.length() < 3_000_000)
            assertTrue(file.length() <= Runtime.getRuntime().maxMemory() / 8L)
            val before = fileSha256(file)

            val recovered = ProStore.load(context, name)
            assertArrayEquals(before, fileSha256(file))
            val budget = "fileBytes=${file.length()}, heapMax=${Runtime.getRuntime().maxMemory()}"
            assertNotNull("Readable legacy project failed to recover ($budget)", recovered)
            // Comparing the complete model keeps every field/point in the oracle.
            // Avoid JUnit formatting a multi-megabyte model if equality fails.
            assertTrue("Recovered legacy project differs ($budget)", dense == recovered)
        } finally {
            ProStore.delete(context, name)
        }
    }

    @Test fun namedLoadPreservesEscapedMetadataNestedMasksAndResetDocument() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "JSON recovery " + System.nanoTime().toString().takeLast(10)
        val layer = ProLayer(
            uri = "content://qa/quoted\"source",
            name = "Snow \u2744 \" \\ \n \uD83D\uDE80",
            edits = EditDocument(grade = Grade(exposure = .00012345678f)),
            mask = ProSelection(
                ProSelectionKind.LASSO,
                points = listOf(BrushPoint(.1f, .2f), BrushPoint(.8f, .2f), BrushPoint(.7f, .9f)),
                inverted = true, feather = .03f,
                anchor = ProMaskAnchor(.5f, .5f, 1f, 0f, 1f, 1f)
            ),
            retouches = listOf(ProRetouchMark(ProRetouchKind.CLONE, .2f, .3f, .6f, .7f)),
            visible = false
        )
        val document = ProDocument(listOf(layer, ProLayer("", name = "Ink", kind = ProLayerKind.DRAWING)))
        val reset = document.copy(layers = listOf(layer.copy(name = "Before \t edit", visible = true)))
        val file = projectFile(context.filesDir, name)
        try {
            assertTrue(ProStore.save(context, name, document, reset))
            val before = fileSha256(file)
            val recovered = requireNotNull(ProStore.loadProject(context, name))
            assertEquals(document, recovered.document)
            assertEquals(reset, recovered.resetDocument)
            assertArrayEquals(before, fileSha256(file))
        } finally {
            ProStore.delete(context, name)
        }
    }

    @Test fun malformedNamedJsonDoesNotMutateTheStoredFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "JSON rejection " + System.nanoTime().toString().takeLast(10)
        val document = ProDocument(listOf(ProLayer("", name = "Keep me", kind = ProLayerKind.DRAWING)))
        val file = projectFile(context.filesDir, name)
        try {
            assertTrue(ProStore.save(context, name, document))
            val healthy = file.readText()
            val malformed = listOf(
                healthy.dropLast(1),
                healthy + "{}",
                "{\"ignored\":" + "[".repeat(40) + "0" + "]".repeat(40) + "," + healthy.drop(1)
            )
            malformed.forEachIndexed { index, text ->
                file.writeText(text)
                val before = fileSha256(file)
                assertNull("Malformed project $index was accepted", ProStore.load(context, name))
                assertArrayEquals(before, fileSha256(file))
            }
            file.writeText(healthy)
            assertEquals(document, ProStore.load(context, name))
        } finally {
            ProStore.delete(context, name)
        }
    }

    @Test fun twoProjectSavesRemainReadableAndLatestWins() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "qa-atomic-pro-write"
        val first = ProDocument(listOf(ProLayer(uri = "content://qa/example", name = "First")))
        val second = first.copy(layers = listOf(first.layers[0].copy(
            name = "After edit", x = .75f, opacity = .6f)))
        try {
            assertTrue(ProStore.save(context, name, first))
            assertEquals(first, ProStore.load(context, name))
            assertTrue(ProStore.save(context, name, second))
            assertEquals(second, ProStore.load(context, name))
            assertTrue(ProStore.names(context).contains(name))
        } finally { ProStore.delete(context, name) }
    }

    @Test fun recoverProjectFromLegacyBackupAfterInterruptedWrite() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "qa-backup-recovery"
        val project = ProDocument(listOf(ProLayer(
            uri = "content://qa/project", name = "Recover me",
            kind = ProLayerKind.IMAGE)))
        val id = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(name.toByteArray(StandardCharsets.UTF_8))
        val dir = File(context.filesDir, "gz_pro_projects")
        val base = File(dir, "$id.gzpro")
        val backup = File(dir, "$id.gzpro.bak")
        try {
            assertTrue(ProStore.save(context, name, project))
            backup.writeBytes(base.readBytes())
            assertTrue(base.delete())
            assertTrue(ProStore.names(context).contains(name))
            assertEquals(project, ProStore.load(context, name))
        } finally {
            ProStore.delete(context, name)
            backup.delete()
            base.delete()
        }
    }

    @Test fun invalidProjectDataFailsSafelyWithoutAffectingOtherProjects() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "qa-invalid-bounds"
        val otherName = "qa-untouched"
        val project = ProDocument(listOf(ProLayer(uri = "content://qa/existing", name = "Valid")))
        val id = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(name.toByteArray(StandardCharsets.UTF_8))
        val file = File(File(context.filesDir, "gz_pro_projects"), "$id.gzpro")
        try {
            assertTrue(ProStore.save(context, otherName, project))
            assertTrue(ProStore.save(context, name, project))
            // Stream oversize input rather than allocating a multi-MB String
            // inside the deliberately small API29 instrumentation heap.
            file.outputStream().buffered().use { out ->
                val chunk = ByteArray(4096) { 'x'.code.toByte() }
                repeat(1024) { out.write(chunk) }
            }
            assertNull(ProStore.load(context, name))
            assertEquals(project, ProStore.load(context, otherName))
        } finally {
            ProStore.delete(context, name)
            ProStore.delete(context, otherName)
        }
    }

    @Test fun backupOnlyProjectCanBeOverwrittenWhenAllTwelveSlotsAreOccupied() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val isolated = Files.createTempDirectory(target.cacheDir.toPath(), "pro-slot-").toFile()
        val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = isolated
        }
        val project = ProDocument(listOf(ProLayer(uri = "content://qa/image")))
        val edited = project.copy(layers = listOf(project.layers.single().copy(name = "New edit")))
        try {
            for (slot in 1..12) assertTrue(ProStore.save(context, "Slot $slot", project))
            val id = Base64.getUrlEncoder().withoutPadding().encodeToString("Slot 1".toByteArray())
            val file = File(isolated, "gz_pro_projects/$id.gzpro")
            assertTrue(file.renameTo(File(file.path + ".bak")))
            assertFalse(ProStore.save(context, "Extra", project))
            assertTrue(ProStore.save(context, "Slot 1", edited))
            assertEquals(edited, ProStore.load(context, "Slot 1"))
            assertEquals(12, ProStore.names(context).size)
        } finally {
            isolated.deleteRecursively()
        }
    }
}

