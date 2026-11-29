package com.greenezone.gzphotoeditor.editor

internal data class RegularStickerChoice(
    val ref: RegularStickerRef,
    val sha256: String,
    val name: String,
    val width: Int,
    val height: Int,
    val category: String
)

internal fun RegularStickerLibrary.Entry.choice(): RegularStickerChoice =
    RegularStickerChoice(ref, sha256, name, width, height, category)
