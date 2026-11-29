package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularComponentCurveRecipeTest {
    @Test fun persistedPendingRecipeKeepsTypedComponentsAndRejectsIncompatibleWire() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = Base64.getDecoder().decode(STOCK_PNG)
        val identity = bytes.inputStream().use { RegularPrecisionSource.open(it).identity }
        val components = RegularPrecisionChannelCurvesEdits(red = RegularPrecisionCurveEdits(.5f, .5f, .75f))
        val document = EditDocument(precisionComponentCurves = components,
            precisionSaturation = RegularPrecisionSaturationEdits(.5f))
        RegularDngWorkspace(context).use { fixture ->
            val uri = fixture.png("component-native-wire", bytes)
            val settings = ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT)
            val exact = PhotoExportRequest(uri, settings, document, precision = identity)
            val began = PendingExportJournal(fixture.storage.filesDir).begin(ExportWorkspace.PHOTO,
                exact.mime, "component-proof.png", exact.encode(), nativeOwnerId = OWNER)
            val reopened = PendingExportJournal(fixture.storage.filesDir)
            val read = requireNotNull(reopened.read(ExportWorkspace.PHOTO))
            assertEquals(began, read)
            assertEquals(exact, PhotoExportRequest.decode(read))
            val returned = reopened.retry(read)
            assertNotEquals(read.id, returned.id)
            assertEquals(OWNER, returned.nativeOwnerId)
            assertEquals(exact.encode(), returned.recipe)
            assertEquals(exact, PhotoExportRequest.decode(returned))
            assertEquals("073c2f94886a1e4e22aeb680172812b19ac490435d0f231b55815c252fd0b66f", exact.precision?.sha256)
            assertThrows(IllegalArgumentException::class.java) { exact.copy(precision = null) }

            val wire = "1056964608,1056964608,1061158912|-|-"
            val wrapper = requireNotNull(PendingImageRecipe.decode(read.recipe))
            assertEquals(wire, JSONObject(wrapper.payload).getString("componentCurves"))
            assertNull(PhotoExportRequest.decode(editedPayload(read) { it.put("componentCurves", "-|-|-") }))
            assertNull(PhotoExportRequest.decode(editedPayload(read) { it.put("componentCurves", 21) }))
            assertNull(PhotoExportRequest.decode(editedPayload(read) { it.put("componentCurves", "$wire|-") }))

            val ordinary = PhotoExportRequest(uri, ExportSettings(), EditDocument())
            val legacy = read.copy(mime = ordinary.mime, recipe = ordinary.encode())
            assertEquals(ordinary, PhotoExportRequest.decode(legacy))
            assertNull(PhotoExportRequest.decode(editedPayload(legacy) { it.put("componentCurves", wire) }))
            val unchanged = exact.copy(edits = document.copy(precisionComponentCurves = RegularPrecisionChannelCurvesEdits()))
            val olderTyped = read.copy(recipe = unchanged.encode())
            assertEquals(unchanged, PhotoExportRequest.decode(olderTyped))
            assertArrayEquals(bytes, fixture.read(uri))
        }
    }

    @Test fun ordinaryNativeStateRejectsComponentCurvesInEveryPersistedRecipeSlot() {
        val ordinary = NativeRegularState(ownerId = OWNER, sourceId = OWNER, sourceRevision = 1,
            contentRevision = 1, uri = Uri.parse("content://fixture/photo"), document = EditDocument(),
            entry = EditDocument(), clean = EditDocument(), reset = EditDocument(),
            history = EditHistory(), savedRef = null)
        val components = EditDocument(precisionComponentCurves = RegularPrecisionChannelCurvesEdits(
            blue = RegularPrecisionCurveEdits(.125f, .5f, .75f)
        ))
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(document = components) }
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(entry = components) }
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(clean = components) }
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(reset = components) }
        assertThrows(IllegalArgumentException::class.java) {
            ordinary.copy(history = EditHistory(undo = listOf(components)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ordinary.copy(history = EditHistory(redo = listOf(components)))
        }
    }

    private fun editedPayload(source: PendingExport, edit: (JSONObject) -> Unit): PendingExport {
        val wrapper = requireNotNull(PendingImageRecipe.decode(source.recipe))
        val json = JSONObject(wrapper.payload)
        edit(json)
        return source.copy(recipe = wrapper.copy(payload = json.toString()).encode())
    }

    private companion object {
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val STOCK_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABEAYAAACksqPJAAAAAXNSR0IArs4c6QAAABdJREFUeJxjSGAAwfr/hwNeJUhHMDAAAC7WBW8LS5BnAAAAAElFTkSuQmCC"
    }
}
