package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class AndroidProMaterialRetextureModelTest {
    @Test fun postWarpTexturePreservesAlphaAndStrictCanonicalNativeRecipe() {
        val width = 96
        val height = 64
        val size = ProPixelSize(width, height)
        val source = ProMaskSourceRef("1".repeat(64), 9L, size)
        val stroke = ProLiquifyStroke("e9d2640f-76e4-4518-985d-678b2f26e623", .19f, 85,
            listOf(ProMaskPoint(.48f, .5f)), ProLiquifyMode.EXPAND)
        val deformed = ProLiquifyRecord("2a4fd81d-97ab-4e20-9949-ad4d198e7aa8", "placed", source, listOf(stroke))
        val coverage = ProMaterialRetexture(period = 12, relief = 80)
            .addStroke(listOf(ProMaskPoint(.48f, .5f)), .22f, paints = true)
        val material = ProLiquifyRecord(deformed.layerId, deformed.placementId, source, listOf(stroke), coverage)

        val old = ProLiquifyCodec.encode(deformed)
        assertEquals(2, old.getInt("version"))
        assertFalse(old.has("material"))
        val oldRestored = ProLiquifyCodec.decode(old, 50)
        assertEquals(old.toString(), ProLiquifyCodec.encode(oldRestored).toString())
        assertEquals(deformed, oldRestored)

        val native = ProLiquifyCodec.encode(material)
        assertEquals(3, native.getInt("version"))
        assertEquals("AFTER_WARP_LAYER", native.getJSONObject("material").getString("frame"))
        val restored = ProLiquifyCodec.decode(native, 50, allowMaterial = true, remainingMaterialPoints = 50)
        assertEquals(material, restored)
        assertEquals(native.toString(), ProLiquifyCodec.encode(restored).toString())
        assertThrows(IllegalArgumentException::class.java) { ProLiquifyCodec.decode(native, 50) }
        assertThrows(IllegalArgumentException::class.java) {
            ProLiquifyCodec.decode(native, 50, allowMaterial = true, remainingMaterialPoints = 0)
        }
        fun reject(mutate: (JSONObject) -> Unit) {
            val invalid = JSONObject(native.toString())
            mutate(invalid.getJSONObject("material"))
            assertThrows(IllegalArgumentException::class.java) {
                ProLiquifyCodec.decode(invalid, 50, allowMaterial = true, remainingMaterialPoints = 50)
            }
        }
        reject { it.put("frame", "UNWARPED") }
        reject { it.put("period", 12.75) }
        reject { it.put("extra", true) }
        reject { it.getJSONArray("strokes").getJSONObject(0).put("target", 127) }
        reject { it.getJSONArray("strokes").getJSONObject(0).put("target", 0) }

        val raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height) { index ->
            if (index % width < 4) 0 else Color.argb(128, 80 + index % width / 2, 90 + index / width / 2, 112)
        }
        raw.setPixels(pixels, 0, width, 0, 0, width, height)
        val before = ProLiquifyRaster.render(raw, deformed)
        val after = ProLiquifyRaster.render(raw, restored)
        try {
            var changed = 0
            for (row in 0 until height) for (column in 0 until width) {
                val original = before.getPixel(column, row)
                val woven = after.getPixel(column, row)
                assertEquals(Color.alpha(original), Color.alpha(woven))
                if (column < 20 || row < 12 || row >= 52 || column > 71) assertEquals(original, woven)
                if (woven != original) changed++
            }
            assertTrue(changed > 200)
            val center = before.getPixel(40, 36)
            val woven = after.getPixel(40, 36)
            // Exact full brush coverage. The chosen warp/weft crossings yield a tone of 1/6.
            val lift = (.35 * .80) / 6
            fun expected(channel: Int) = (channel + (255 - channel) * lift).roundToInt()
            assertEquals(128, Color.alpha(woven))
            assertEquals(expected(Color.red(center)).toDouble(), Color.red(woven).toDouble(), 1.0)
            assertEquals(expected(Color.green(center)).toDouble(), Color.green(woven).toDouble(), 1.0)
            assertEquals(expected(Color.blue(center)).toDouble(), Color.blue(woven).toDouble(), 1.0)

            var calls = 0
            assertThrows(CancellationException::class.java) {
                ProLiquifyRaster.render(raw, restored) { if (++calls == 5) throw CancellationException() }.recycle()
            }
            assertFalse(raw.isRecycled)
            assertEquals(0, raw.getPixel(0, 0))
        } finally {
            raw.recycle()
            before.recycle()
            after.recycle()
        }
    }
}
