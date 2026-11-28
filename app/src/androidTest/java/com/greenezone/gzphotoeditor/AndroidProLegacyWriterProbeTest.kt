package com.greenezone.gzphotoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerKind
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProSourcePlacement
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ShapeOverlay
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProLegacyWriterProbeTest {
    @Test fun captureCanonicalLegacyWriterBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(context.filesDir, "pro02-fixtures")
        assertTrue(output.isDirectory || output.mkdirs())

        val shape = ProLayer(
            uri = "",
            name = "Golden shape",
            kind = ProLayerKind.SHAPE,
            edits = EditDocument(creative = CreativeDocument(shapes = listOf(
                ShapeOverlay(width = .4f, height = .25f, filled = true)
            )))
        )
        val v5 = ProDocument(layers = listOf(shape, shape.copy()))
        val v6 = ProDocument(
            layers = listOf(ProLayer(
                uri = "content://fixture/legacy/wide", name = "Golden wide", aspect = 12f
            )),
            sourceAspectRatio = 12f
        )
        val size = ProPixelSize(320, 240)
        val v7 = ProDocument(
            layers = listOf(ProLayer(
                uri = "content://fixture/legacy/pixel", name = "Golden pixels", aspect = size.aspect,
                sourceSize = size, sourcePlacement = ProSourcePlacement("golden-v7-placement", .5f, .5f, 1f)
            )),
            sourceAspectRatio = size.aspect,
            canvasSize = size
        )

        for ((version, expected) in listOf(5 to v5, 6 to v6, 7 to v7)) {
            val encoded = ProStore.encode(expected)
            val root = JSONObject(encoded)
            assertEquals(version, root.getInt("version"))
            val decoded = requireNotNull(ProStore.decode(encoded))
            assertEquals(expected, decoded)
            assertEquals(encoded, ProStore.encode(decoded))
            if (version == 5) {
                val layers = root.getJSONArray("layers")
                assertEquals(layers.getJSONObject(0).toString(), layers.getJSONObject(1).toString())
                assertNotSame(decoded.layers[0], decoded.layers[1])
            }
            File(output, "prostore-v$version.json").writeBytes(encoded.toByteArray(Charsets.UTF_8))
        }
    }
}
