package com.greenezone.gzphotoeditor.editor

/** Opaque bytes for the one admitted ORA metadata member, owned by a populated document. */
class ProOraExternalText private constructor(private val bytes: ByteArray) {
    val byteCount: Int get() = bytes.size

    fun copyBytes(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean =
        other is ProOraExternalText && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    companion object {
        const val PATH = "metadata/external.txt"
        const val MAX_BYTES = 262_144

        /** Empty members stay distinct from absence; caller-owned arrays never become retained state. */
        fun fromBytes(bytes: ByteArray): ProOraExternalText {
            require(bytes.size <= MAX_BYTES) { "ORA external metadata exceeds 256 KiB." }
            return ProOraExternalText(bytes.copyOf())
        }
    }
}
