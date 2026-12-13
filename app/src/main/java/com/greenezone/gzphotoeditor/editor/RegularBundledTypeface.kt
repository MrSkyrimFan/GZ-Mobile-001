package com.greenezone.gzphotoeditor.editor

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Builds the exact shipped versions for Regular and Collage text. */
internal object RegularBundledTypeface {
    private data class Face(val filename: String, val length: Int, val sha256: String)

    private class Family(private val label: String, directory: String, normal: Face, strong: Face) {
        private val root = "/gz_fonts/" + directory + "/"
        private val family by lazy {
            FontFamily.Builder(load(normal)).addFont(load(strong)).build()
        }
        private val regular by lazy { styled(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_UPRIGHT) }
        private val bold by lazy { styled(FontStyle.FONT_WEIGHT_BOLD, FontStyle.FONT_SLANT_UPRIGHT) }
        private val italic by lazy { styled(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_ITALIC) }
        private val boldItalic by lazy { styled(FontStyle.FONT_WEIGHT_BOLD, FontStyle.FONT_SLANT_ITALIC) }

        fun get(isBold: Boolean, isItalic: Boolean): Typeface = when {
            isBold && isItalic -> boldItalic
            isBold -> bold
            isItalic -> italic
            else -> regular
        }

        private fun styled(weight: Int, slant: Int): Typeface = Typeface.CustomFallbackBuilder(family)
            .setStyle(FontStyle(weight, slant))
            .setSystemFallback("sans-serif")
            .build()

        private fun load(face: Face): Font {
            val bytes = ByteArray(face.length)
            val stream = checkNotNull(RegularBundledTypeface::class.java.getResourceAsStream(root + face.filename)) {
                "The bundled " + label + " font is unavailable."
            }
            DataInputStream(stream).use {
                it.readFully(bytes)
                check(it.read() == -1) { "The bundled " + label + " font has an unexpected length." }
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            check(digest == face.sha256) { "The bundled " + label + " font could not be verified." }
            val direct = ByteBuffer.allocateDirect(face.length)
            direct.put(bytes)
            direct.flip()
            return Font.Builder(direct).build()
        }
    }

    private val arabic = Family(
        TextFont.NOTO_NASKH_ARABIC_2_021.label, "noto_naskh_arabic_2_021",
        Face("NotoNaskhArabic-Regular.ttf", 291980,
            "c9a039ce48a477243c1eb7d561b13de115cfd651d8a83fa42e2f4d63c2e11b00"),
        Face("NotoNaskhArabic-Bold.ttf", 325232,
            "d328b92b6bb762fd61d6438dddb7b00dd0663115afb292a358101808efe117b2")
    )
    private val devanagari = Family(
        TextFont.NOTO_SANS_DEVANAGARI_2_007.label, "noto_sans_deva_2_007",
        Face("NotoDeva-Regular.ttf", 243520, "4e3c66638958c3e2ab5d37f47a8deb89fffeb7be9985c665a519bbc7ba762313"),
        Face("NotoDeva-Bold.ttf", 250176, "6a09c8d797cfc803d32cdc731e809424d74cbaff59f503de34ade421a08e5bc2")
    )

    private val thai = Family(
        TextFont.NOTO_SANS_THAI_2_002.label, "noto_sans_thai_2_002",
        Face("NotoThai-Regular.ttf", 37780, "61cf814eec46b294d6ea4401ac295d0cecd5207bd2331dcc5a15e7301d30ee44"),
        Face("NotoThai-Bold.ttf", 37824, "2ac6c6e8a478e23b15f76e4894af1fa2210f8f350e4e6e54aad530bec03efbfb")
    )

    fun verify(font: TextFont, isBold: Boolean, isItalic: Boolean) {
        get(font, isBold, isItalic)
    }

    fun get(font: TextFont, isBold: Boolean, isItalic: Boolean): Typeface = when (font) {
        TextFont.NOTO_NASKH_ARABIC_2_021 -> arabic.get(isBold, isItalic)
        TextFont.NOTO_SANS_DEVANAGARI_2_007 -> devanagari.get(isBold, isItalic)
        TextFont.NOTO_SANS_THAI_2_002 -> thai.get(isBold, isItalic)
        else -> error("A bundled Regular typeface is required.")
    }
}
