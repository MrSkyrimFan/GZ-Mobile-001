package com.greenezone.gzphotoeditor

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.RegularStickerLibrary
import com.greenezone.gzphotoeditor.editor.RegularStickerRef
import com.greenezone.gzphotoeditor.ui.RegularStickerBrowser
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularStickerLibraryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun buriedPackageBytesPinnedSourceSampleAndAlphaStayAvailableOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sha = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        context.assets.open(RegularStickerLibrary.PACK_ASSET).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                bytes += read
                assertTrue(bytes <= 16_401_054)
                sha.update(buffer, 0, read)
            }
        }
        assertEquals(16_401_054L, bytes)
        assertEquals(PACK_SHA, sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) })

        val deck = RegularStickerLibrary.load(context)
        assertEquals(500, deck.entries.size)
        assertEquals(listOf(109, 104, 98, 65, 124), deck.categories.map { deck.query("", it).size })
        assertEquals(500, deck.entries.map { it.ref }.distinct().size)
        assertTrue(deck.attributionText().contains("Copyright (c) Microsoft Corporation."))
        val avocado = deck.query("avocádo", "Food & Drink").single()
        assertEquals(RegularStickerRef("fluent-3d-v1", "1f951"), avocado.ref)
        val actual = deck.bitmap(avocado.ref, thumbnail = false)
        val small = deck.bitmap(avocado.ref, thumbnail = true)
        assertEquals(256, actual.width)
        assertEquals(64, small.width)
        assertTrue(actual.hasAlpha())
        assertEquals(0, Color.alpha(actual.getPixel(0, 0)))
        assertEquals(255, Color.alpha(actual.getPixel(128, 128)))
        assertTrue(deck.query("avocado", "Objects").isEmpty())
    }

    @Test fun actualPickerSearchChoosesVerifiedThumbnailAndShowsBundledLicense() {
        val choice = AtomicReference<RegularStickerRef?>()
        compose.setContent {
            MaterialTheme {
                RegularStickerBrowser(onDismiss = {}) { asset -> choice.set(asset.ref); true }
            }
        }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("regular-sticker-query").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("regular-sticker-query").assertIsDisplayed().performTextInput("avocado")
        val match = hasTestTag("regular-sticker-1f951") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(match).assertIsDisplayed().performClick()
        assertEquals(RegularStickerRef("fluent-3d-v1", "1f951"), choice.get())
        compose.onNodeWithText("Sticker credits").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Copyright (c) Microsoft Corporation.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Back to stickers").assertIsDisplayed().performClick()
        compose.onNodeWithTag("regular-sticker-query").assertIsDisplayed()
    }

    private companion object {
        const val PACK_SHA = "57bc0947397650ff3b8a75cee93ef147b13056450d7e37c445293a050ef28bcf"
    }
}
