package com.greenezone.gzphotoeditor.editor

/** Exact PSD copyright metadata owned by a populated native document. */
class ProPsdCopyright private constructor(
    private val name: ByteArray,
    val copyrighted: Boolean
) {
    val nameByteCount: Int get() = name.size

    fun copyNameBytes(): ByteArray = name.copyOf()

    override fun equals(other: Any?): Boolean =
        other is ProPsdCopyright && copyrighted == other.copyrighted && name.contentEquals(other.name)

    override fun hashCode(): Int = 31 * name.contentHashCode() + copyrighted.hashCode()

    companion object {
        const val RESOURCE_ID = 1034
        const val MAX_NAME_BYTES = 255

        /** Empty names and a false flag stay present; caller-owned arrays never become retained state. */
        fun fromBytes(name: ByteArray, copyrighted: Boolean): ProPsdCopyright {
            require(name.size <= MAX_NAME_BYTES) { "The PSD copyright resource name exceeds 255 bytes." }
            return ProPsdCopyright(name.copyOf(), copyrighted)
        }
    }
}
