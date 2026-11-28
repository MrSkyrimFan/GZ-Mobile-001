package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkLink
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPrecisionNativeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = Uri.parse("content://precision/fixture")

    @Test fun freshNativeReaderRetainsTypedSourceAndBothExposureHistoryBranches() {
        val identity = RegularPrecisionSource.Identity("f".repeat(64), 257L, 27, 13)
        val state = work(identity)
        val writer = NativeWorkCodec(NativeWorkFiles(context))
        val legacy = writer.encode(work(null))
        val boundary = writer.encode(state)
        assertNotEquals(legacy.manifest, boundary.manifest)
        val reader = NativeWorkCodec(NativeWorkFiles(context))
        assertEquals(1, reader.open(legacy.manifest).getInt("version"))
        assertFalse(reader.open(legacy.manifest).getJSONObject("regular").has("precisionSource"))
        assertEquals(work(null), reader.decode(legacy.manifest))
        assertEquals(2, reader.open(boundary.manifest).getInt("version"))
        assertEquals(state, reader.decode(boundary.manifest))
    }

    @Test fun precisionManifestRejectsUnimplementedRecipeAndLinkedByteDowngrade() {
        val identity = RegularPrecisionSource.Identity("a".repeat(64), 257L, 27, 13)
        val state = work(identity)
        val codec = NativeWorkCodec(NativeWorkFiles(context))
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(state.copy(link = NativeWorkLink()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(state.copy(regular = requireNotNull(state.regular).copy(
                document = EditDocument(grade = Grade(contrast = .25f))
            )))
        }
    }

    private fun work(identity: RegularPrecisionSource.Identity?): NativeWorkState {
        val clean = EditDocument()
        val edit = EditDocument(grade = Grade(exposure = .75f))
        val redo = EditDocument(grade = Grade(exposure = 1.5f))
        return NativeWorkState("regular-precision-test", NativeWorkMode.REGULAR, NativeRegularState(
            ownerId = "precision-editor", sourceId = "precision-input",
            sourceRevision = 7L, contentRevision = 11L, uri = source,
            document = edit, entry = clean, clean = clean, reset = clean,
            history = EditHistory(listOf(clean), listOf(redo)), savedRef = null, precision = identity
        ), pro = null, link = null)
    }
}
