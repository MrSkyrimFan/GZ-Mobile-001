package com.greenezone.gzphotoeditor.editor

/** The two RGB profiles with verified native sample and color transforms in Regular. */
enum class RegularWorkingProfile(val label: String, internal val token: String) {
    SRGB("sRGB", "sRGB"),
    DISPLAY_P3("Display P3", "displayP3");

    internal val space: PrecisionTiff16.ColorSpace
        get() = when (this) {
            SRGB -> PrecisionTiff16.ColorSpace.SRGB
            DISPLAY_P3 -> PrecisionTiff16.ColorSpace.DISPLAY_P3
        }

    internal companion object {
        fun fromToken(value: String): RegularWorkingProfile? = entries.singleOrNull { it.token == value }
    }
}

/** Source interpretation and working representation are independent, undoable decisions. */
data class RegularProfileEdits(
    val assignedSource: RegularWorkingProfile? = null,
    val convertedTo: RegularWorkingProfile? = null
) {
    val isNeutral: Boolean get() = assignedSource == null && convertedTo == null

    fun interpretation(input: RegularWorkingProfile): RegularWorkingProfile = assignedSource ?: input

    fun working(input: RegularWorkingProfile): RegularWorkingProfile = convertedTo ?: interpretation(input)

    internal fun wire(): String = (assignedSource?.token ?: "-") + "," + (convertedTo?.token ?: "-")

    internal companion object {
        fun read(value: String): RegularProfileEdits? {
            if (value.length !in 5..19) return null
            val pair = value.split(',')
            if (pair.size != 2) return null
            val assigned = RegularWorkingProfile.fromToken(pair[0])
            val converted = RegularWorkingProfile.fromToken(pair[1])
            val edits = RegularProfileEdits(assigned, converted)
            return edits.takeIf { !it.isNeutral && it.wire() == value }
        }
    }
}

internal fun RegularPrecisionFormat.supportsWorkingProfile(): Boolean =
    this == RegularPrecisionFormat.PNG16 || this == RegularPrecisionFormat.TIFF16

/** Defaults follow the source format's verified declaration. */
internal fun RegularDevelopSource.inputWorkingProfile(): RegularWorkingProfile? = when (this) {
    is RegularPrecisionSource -> colorSpace.asWorkingProfile()
    is RegularTiffSource -> colorSpace.asWorkingProfile()
    else -> null
}

private fun PrecisionTiff16.ColorSpace.asWorkingProfile(): RegularWorkingProfile = when (this) {
    PrecisionTiff16.ColorSpace.SRGB -> RegularWorkingProfile.SRGB
    PrecisionTiff16.ColorSpace.DISPLAY_P3 -> RegularWorkingProfile.DISPLAY_P3
}

/** Both supported encodings share a transfer curve, so assignment changes interpretation only. */
internal fun RegularDevelopSource.profiledRows(edits: RegularProfileEdits, checkActive: () -> Unit): RegularLinearRows {
    val input = requireNotNull(inputWorkingProfile()) { "This source cannot use a working-profile edit." }
    val raw = linearRows(input.space, checkActive)
    return raw.retarget(edits.interpretation(input).space, edits.working(input).space, checkActive)
}

internal fun RegularLinearRows.retarget(
    source: PrecisionTiff16.ColorSpace, target: PrecisionTiff16.ColorSpace, checkActive: () -> Unit
): RegularLinearRows = if (source == target) this else RegularLinearRows(hasAlpha) { y, row ->
    read(y, row)
    convertLinearWorkingRgbRow(row, if (hasAlpha) 4 else 3, source, target, checkActive)
}
