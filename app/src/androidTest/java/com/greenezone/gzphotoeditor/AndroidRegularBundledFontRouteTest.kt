package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularBundledTypeface
import com.greenezone.gzphotoeditor.editor.TextArc
import com.greenezone.gzphotoeditor.editor.TextDirection
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.TextParagraph
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularBundledFontRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualFontSelectionChangesExportAndColdNamedReopenRetainsItsExactIdentity() =
        verifySelectedFont(Bundled, CAPTION, PROJECT, TextDirection.RTL, expectsDifferentPixels = true)

    @Test fun devanagariFontKeepsShapedTextThroughNamedReopenAndPng() =
        verifySelectedFont(Devanagari, "ईँ क्षि त्र ज्ञ\nCafé 日本語", "Bundled Devanagari",
            TextDirection.LTR, expectsDifferentPixels = false)

    private fun verifySelectedFont(
        font: TextFont, text: String, project: String, direction: TextDirection, expectsDifferentPixels: Boolean
    ) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val originalBytes = source()
        val untouched = byteArrayOf(14, 54, 26, 78)
        RegularDngWorkspace(target).use { fixture ->
            val input = fixture.png("font-original", originalBytes)
            val systemOutput = fixture.png("font-system", untouched)
            val bundledOutput = fixture.png("font-bundled", untouched)
            lateinit var saved: NativeRegularState
            fixture.withEditor(compose) { editor ->
                editor.openOrdinary(input)
                val entry = editor.awaitRegular { it.uri == input }
                compose.onNodeWithTag("photo-tools").performScrollToNode(hasText("Text", substring = false))
                tap("Text")
                tap("+ Add text")
                val caption = hasSetTextAction() and hasAnyAncestor(isDialog())
                compose.onNode(caption).performTextInput(text)
                compose.onNodeWithText("Apply", substring = false).assertIsEnabled().performClick()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document.creative.text.singleOrNull()?.content == text }
                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(13)
                tap("Paragraph")
                val directionLabel = if (direction == TextDirection.RTL) "Right to left" else "Left to right"
                compose.onNodeWithTag("regular-text-paragraph-directions")
                    .performScrollToNode(hasText(directionLabel, substring = false))
                tap(directionLabel)
                val system = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.paragraph == TextParagraph(direction) }
                assertEquals(TextFont.SANS, system.document.creative.text.single().font)
                editor.sendOrdinaryPng(systemOutput) { assertArrayEquals(untouched, fixture.read(systemOutput)) }
                editor.waitText("Saved 360 × 320", substring = true)

                compose.onNodeWithTag("regular-text-controls").performScrollToIndex(0)
                tap("Font")
                compose.onNodeWithTag("regular-text-fonts").performScrollToIndex(TextFont.entries.indexOf(font))
                tap(font.label)
                val chosen = editor.awaitRegular { it.ownerId == entry.ownerId &&
                    it.document.creative.text.singleOrNull()?.font == font }
                assertEquals(system.document.copy(creative = system.document.creative.copy(
                    text = listOf(system.document.creative.text.single().copy(font = font))
                )), chosen.document)
                assertEquals(system.history.undo.size + 1, chosen.history.undo.size)
                assertEquals(system.document, chosen.history.undo.last())
                editor.undo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == system.document }
                editor.redo()
                editor.awaitRegular { it.ownerId == entry.ownerId && it.document == chosen.document }
                editor.saveProject(project)
                val named = requireNotNull(ProjectStore.loadNamed(fixture.storage, project))
                assertEquals(project, named.project.name)
                assertEquals(chosen.document, named.content.document)
                saved = editor.awaitRegular { it.ownerId == entry.ownerId && it.savedRef == named.project &&
                    it.document == chosen.document && it.clean == chosen.document }
            }
            fixture.withEditor(compose) { editor ->
                val cold = editor.awaitRegular { it.ownerId == saved.ownerId && it.savedRef == saved.savedRef &&
                    it.uri == input && it.document == saved.document }
                editor.openProject(project)
                val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.savedRef == cold.savedRef &&
                    it.uri == input && it.document == cold.document }
                assertEquals(font, reopened.document.creative.text.single().font)
                editor.sendOrdinaryPng(bundledOutput) { assertArrayEquals(untouched, fixture.read(bundledOutput)) }
                editor.waitText("Saved 360 × 320", substring = true)
            }
            val system = pixels(fixture.read(systemOutput))
            val bundled = pixels(fixture.read(bundledOutput))
            assertEquals(Base, system.first())
            assertEquals(Base, bundled.first())
            assertTrue(system.count { it != Base } > 50)
            assertTrue(bundled.count { it != Base } > 50)
            if (expectsDifferentPixels) {
                assertTrue("The bundled Arabic face changes this rendered reference.",
                    system.indices.count { system[it] != bundled[it] } > 50)
            }
            assertArrayEquals(originalBytes, fixture.read(input))
        }
    }

    @Test fun installedApkContainsExactLicensedFontsAndEveryTextLayoutUsesTheFace() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        ZipFile(target.applicationInfo.sourceDir).use { apk ->
            expectResource(apk, "NotoNaskhArabic-Regular.ttf", 291980,
                "c9a039ce48a477243c1eb7d561b13de115cfd651d8a83fa42e2f4d63c2e11b00")
            expectResource(apk, "NotoNaskhArabic-Bold.ttf", 325232,
                "d328b92b6bb762fd61d6438dddb7b00dd0663115afb292a358101808efe117b2")
            expectResource(apk, "OFL.txt", 4382,
                "a7a5a25eb188bf1cd96982030d53e23c33485c69b1044a562254226857ee13af")
            expectResource(apk, "NotoDeva-Regular.ttf", 243520,
                "4e3c66638958c3e2ab5d37f47a8deb89fffeb7be9985c665a519bbc7ba762313", directory = "noto_sans_deva_2_007")
            expectResource(apk, "NotoDeva-Bold.ttf", 250176,
                "6a09c8d797cfc803d32cdc731e809424d74cbaff59f503de34ade421a08e5bc2", directory = "noto_sans_deva_2_007")
            expectResource(apk, "OFL.txt", 4386,
                "a216f6f8d85c7228093e0ee5e258d9d377e6671f68acb4db1930b29583d0f331", directory = "noto_sans_deva_2_007")
        }

        val basic = TextOverlay(content = "العربية مرحبا", width = .82f, height = .48f, size = .14f)
        val variants = listOf(basic, basic.copy(paragraph = TextParagraph(TextDirection.RTL)),
            basic.copy(arc = TextArc(85f, -.12f)))
        for (layer in variants) {
            val modern = render(layer)
            val bundled = render(layer.copy(font = Bundled))
            assertTrue(bundled.count { it != Base } > 100)
            assertTrue(modern.indices.count { modern[it] != bundled[it] } > 100)
        }
        val normal = render(basic.copy(font = Bundled))
        val bold = render(basic.copy(font = Bundled, bold = true))
        assertTrue(normal.indices.count { normal[it] != bold[it] } > 100)
        val glyphs = Paint().apply {
            typeface = RegularBundledTypeface.get(Bundled, isBold = false, isItalic = false)
        }
        assertTrue(glyphs.hasGlyph("é"))
        assertTrue(glyphs.hasGlyph("日"))
        val fallback = render(basic.copy(font = Bundled, content = "日本語",
            paragraph = TextParagraph(TextDirection.LTR)))
        assertTrue(fallback.count { it != Base } > 100)

        val indic = basic.copy(font = Devanagari, content = "ईँ क्षि त्र ज्ञ",
            paragraph = TextParagraph(TextDirection.LTR))
        val indicRegular = render(indic)
        val indicBold = render(indic.copy(bold = true))
        assertTrue(indicRegular.count { it != Base } > 100)
        assertTrue(indicBold.count { it != Base } > 100)
        assertTrue(indicRegular.indices.count { indicRegular[it] != indicBold[it] } > 100)
    }

    private fun tap(label: String) = compose.onNodeWithText(label, substring = false)
        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

    private fun expectResource(
        apk: ZipFile, name: String, length: Int, digest: String, directory: String = "noto_naskh_arabic_2_021"
    ) {
        val entry = requireNotNull(apk.getEntry("gz_fonts/" + directory + "/" + name))
        assertEquals(length.toLong(), entry.size)
        val hash = MessageDigest.getInstance("SHA-256")
        apk.getInputStream(entry).use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        assertEquals(digest, hash.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })
    }

    private fun source(): ByteArray = newBitmap().let { bitmap ->
        try {
            ByteArrayOutputStream().use { bytes ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private fun pixels(bytes: ByteArray): IntArray {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        return try {
            assertEquals(360, bitmap.width)
            assertEquals(320, bitmap.height)
            bitmapPixels(bitmap)
        } finally { bitmap.recycle() }
    }

    private fun render(text: TextOverlay): IntArray {
        val bitmap = newBitmap()
        return try {
            CreativeRaster.drawInto(bitmap, CreativeDocument(text = listOf(text)))
            bitmapPixels(bitmap)
        } finally { bitmap.recycle() }
    }

    private fun newBitmap() = Bitmap.createBitmap(360, 320, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(Base) }

    private fun bitmapPixels(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

    private companion object {
        val Base = Color.rgb(22, 39, 66)
        val Bundled = TextFont.NOTO_NASKH_ARABIC_2_021
        val Devanagari = TextFont.NOTO_SANS_DEVANAGARI_2_007
        const val CAPTION = "سلام العربية ٤٢\nCafé 日本語"
        const val PROJECT = "Bundled Arabic font"
    }
}
