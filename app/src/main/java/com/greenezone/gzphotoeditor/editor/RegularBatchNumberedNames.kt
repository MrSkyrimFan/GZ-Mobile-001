package com.greenezone.gzphotoeditor.editor

import java.text.Normalizer

/** One owner-confirmed prefix. Ordinals are bound to the frozen catalog selection order. */
@JvmInline
internal value class RegularBatchNumberedNames private constructor(val prefix: String) {
    fun stem(ordinal: Int): String {
        require(ordinal in 1..RegularBatchExport.MAX_ITEMS)
        return prefix + "-" + ordinal.toString().padStart(3, '0')
    }

    fun fileName(ordinal: Int, format: ImageExportFormat): String =
        stem(ordinal) + "." + format.extension

    companion object {
        const val MAX_PREFIX_BYTES = 120

        fun fromInput(value: String): RegularBatchNumberedNames? {
            if (value.length > MAX_PREFIX_BYTES + 16) return null
            val prefix = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
            if (prefix.isBlank() || prefix.startsWith('.') || prefix.endsWith('.') ||
                prefix.any { it.isISOControl() || it in "<>:\"/\\|?*" } ||
                prefix.codePoints().anyMatch { Character.getType(it) == Character.FORMAT.toInt() } ||
                !Charsets.UTF_8.newEncoder().canEncode(prefix) ||
                prefix.toByteArray(Charsets.UTF_8).size > MAX_PREFIX_BYTES) return null
            return RegularBatchNumberedNames(prefix)
        }

        fun readCanonical(prefix: String): RegularBatchNumberedNames? =
            fromInput(prefix)?.takeIf { it.prefix == prefix }
    }
}
