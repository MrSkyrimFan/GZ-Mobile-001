package com.greenezone.gzphotoeditor.editor

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Builds the exact shipped version for all Regular render paths, including Collage children. */
internal object RegularBundledTypeface {
    private const val ASSET_ROOT = "/gz_fonts/noto_naskh_arabic_2_021/"

    private val family by lazy {
        FontFamily.Builder(
            loadFont("NotoNaskhArabic-Regular.ttf", 291980,
                "c9a039ce48a477243c1eb7d561b13de115cfd651d8a83fa42e2f4d63c2e11b00")
        ).addFont(
            loadFont("NotoNaskhArabic-Bold.ttf", 325232,
                "d328b92b6bb762fd61d6438dddb7b00dd0663115afb292a358101808efe117b2")
        ).build()
    }

    private val regular by lazy { face(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_UPRIGHT) }
    private val bold by lazy { face(FontStyle.FONT_WEIGHT_BOLD, FontStyle.FONT_SLANT_UPRIGHT) }
    private val italic by lazy { face(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_ITALIC) }
    private val boldItalic by lazy { face(FontStyle.FONT_WEIGHT_BOLD, FontStyle.FONT_SLANT_ITALIC) }

    fun notoNaskhArabic(isBold: Boolean, isItalic: Boolean): Typeface = when {
        isBold && isItalic -> boldItalic
        isBold -> bold
        isItalic -> italic
        else -> regular
    }

    fun verifyNotoNaskhArabic(isBold: Boolean, isItalic: Boolean) {
        notoNaskhArabic(isBold, isItalic)
    }

    private fun face(weight: Int, slant: Int): Typeface = Typeface.CustomFallbackBuilder(family)
        .setStyle(FontStyle(weight, slant))
        .setSystemFallback("sans-serif")
        .build()

    private fun loadFont(name: String, length: Int, sha256: String): Font {
        val bytes = ByteArray(length)
        val stream = checkNotNull(RegularBundledTypeface::class.java.getResourceAsStream(ASSET_ROOT + name)) {
            "The bundled Noto Naskh Arabic font is unavailable."
        }
        DataInputStream(stream).use {
            it.readFully(bytes)
            check(it.read() == -1) { "The bundled Noto Naskh Arabic font has an unexpected length." }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        check(digest == sha256) { "The bundled Noto Naskh Arabic font could not be verified." }
        val direct = ByteBuffer.allocateDirect(length)
        direct.put(bytes)
        direct.flip()
        return Font.Builder(direct).build()
    }
}
