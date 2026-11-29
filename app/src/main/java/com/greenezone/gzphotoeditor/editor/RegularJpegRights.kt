package com.greenezone.gzphotoeditor.editor

/** Selected IPTC Core values represented in the JPEG's standard XMP packet. */
internal data class RegularJpegRights(val creditLine: String? = null, val usageTerms: String? = null) {
    init {
        require(creditLine != null || usageTerms != null)
        require(creditLine?.let(::validCredit) != false && usageTerms?.let(::validTerms) != false) {
            "Invalid credit line or rights usage terms."
        }
    }

    companion object {
        const val MAX_CREDIT = 160
        const val MAX_TERMS = 600

        fun validCredit(value: String): Boolean = valid(value, MAX_CREDIT, allowNewline = false)

        fun validTerms(value: String): Boolean = valid(value, MAX_TERMS, allowNewline = true)

        private fun valid(value: String, limit: Int, allowNewline: Boolean): Boolean =
            value.length in 1..limit && value.trim() == value &&
                value.all { it == '\n' && allowNewline || !it.isISOControl() && it !in '\uFFFE'..'\uFFFF' } &&
                Charsets.UTF_8.newEncoder().canEncode(value)
    }
}
