package com.greenezone.gzphotoeditor.editor

import java.util.Base64
import org.json.JSONObject

internal object ProImportedPixelMaskCodec {
    const val FIELD = "importedPixelMask"
    private const val VERSION = 1

    fun encode(mask: ProImportedPixelMask): JSONObject =
        JSONObject().put("version", VERSION).put("outside", mask.outside)
            .put("alpha", Base64.getEncoder().encodeToString(mask.copySamples()))

    fun validateBudget(json: JSONObject, size: ProPixelSize): Long {
        require(json.length() == 3 && ProImportedPixelMask.supports(size))
        require(exactInteger(json.get("version")) == VERSION)
        val outside = exactInteger(json.get("outside"))
        require(outside == 0 || outside == 255)
        val encoded = json.get("alpha") as String
        require(encoded.length.toLong() == ((size.pixelCount + 2) / 3) * 4)
        return size.pixelCount
    }

    fun decodeAfterPreflight(json: JSONObject, size: ProPixelSize): ProImportedPixelMask {
        validateBudget(json, size)
        val encoded = json.get("alpha") as String
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size.toLong() == size.pixelCount && Base64.getEncoder().encodeToString(bytes) == encoded)
        return ProImportedPixelMask(size, exactInteger(json.get("outside")), bytes)
    }

    private fun exactInteger(value: Any): Int {
        require(value is Int || value is Long)
        val integral = (value as Number).toLong()
        require(integral in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
        return integral.toInt()
    }
}
