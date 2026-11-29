package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrMotionRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualBracketMotionChoiceChangesNativePixelsAndSurvivesNamedReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val created = linkedSetOf<Uri>()
        try {
            RegularDngWorkspace(context).use { baseline ->
                RegularDngWorkspace(context).use { protected ->
                    val referenceBytes = bracket(false)
                    val shortBytes = bracket(true)
                    val reference = baseline.png("motion-reference", referenceBytes)
                    val short = baseline.png("motion-short", shortBytes)
                    val selection = listOf(reference, short)
                    var first: RegularHdrSource? = null
                    baseline.withEditor(compose) { editor ->
                        enterBracket(editor, selection)
                        compose.onNodeWithText("Balanced").performScrollTo().assertIsDisplayed().assertIsSelected()
                        submit()
                        val balanced = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                        created += balanced.uri
                        val bytes = baseline.read(balanced.uri)
                        assertEquals(1, ByteBuffer.wrap(bytes).getShort(4).toInt())
                        val actual = RegularHdrSource.open(bytes.inputStream(), balanced.precision)
                        assertEquals(RegularHdrMerge.MotionProtection.BALANCED, actual.recipe.motionProtection)
                        assertEquals(0, actual.count(RegularHdrMerge.Decision.MOTION_REFERENCE))
                        assertSamples(actual, .42f)
                        first = actual
                    }

                    val balanced = requireNotNull(first)
                    var retained: Uri? = null
                    protected.withEditor(compose) { editor ->
                        enterBracket(editor, selection)
                        compose.onNodeWithText("Strong").performScrollTo().assertIsDisplayed().assertIsEnabled()
                            .performTouchInput { click(center) }
                        compose.onNodeWithText("Strong").assertIsSelected()
                        submit()
                        val adopted = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                        created += adopted.uri
                        val bytes = protected.read(adopted.uri)
                        assertEquals(2, ByteBuffer.wrap(bytes).getShort(4).toInt())
                        assertEquals(1, bytes[6].toInt())
                        val actual = RegularHdrSource.open(bytes.inputStream(), adopted.precision)
                        assertTrue(actual.count(RegularHdrMerge.Decision.MOTION_REFERENCE) >= 20)
                        assertEquals(RegularHdrMerge.MotionProtection.STRONG, actual.recipe.motionProtection)
                        assertEquals(balanced.recipe.inputs, actual.recipe.inputs)
                        assertEquals(balanced.recipe.crop, actual.recipe.crop)
                        assertEquals(balanced.recipe.referenceSha256, actual.recipe.referenceSha256)
                        assertEquals(sha(referenceBytes), actual.recipe.referenceSha256)
                        assertEquals(listOf(sha(shortBytes), sha(referenceBytes)), actual.recipe.inputs.map { it.identity.sha256 })
                        assertNotEquals(balanced.identity, actual.identity)
                        assertSamples(actual, .40f)
                        editor.saveProject(PROJECT)
                        editor.awaitRegular { it.ownerId == adopted.ownerId && it.savedRef != null }
                        retained = adopted.uri
                    }

                    protected.withEditor(compose) { editor ->
                        val cold = editor.awaitRegular { it.uri == retained && it.savedRef != null }
                        editor.openProject(PROJECT)
                        val reopened = editor.awaitRegular { it.ownerId != cold.ownerId && it.uri == retained &&
                            it.precision == cold.precision && it.savedRef == cold.savedRef }
                        val actual = RegularHdrSource.open(protected.read(reopened.uri).inputStream(), reopened.precision)
                        assertEquals(RegularHdrMerge.MotionProtection.STRONG, actual.recipe.motionProtection)
                        assertSamples(actual, .40f)
                        enterBracket(editor, selection)
                        compose.onNodeWithText("Cancel", substring = false).performScrollTo()
                            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                        val afterCancel = editor.awaitRegular { it.ownerId == reopened.ownerId && it.uri == reopened.uri }
                        assertEquals(reopened, afterCancel)
                    }
                    assertArrayEquals(referenceBytes, baseline.read(reference))
                    assertArrayEquals(shortBytes, baseline.read(short))
                }
            }
        } finally {
            val directory = File(context.applicationContext.filesDir, "regular-hdr-v1")
            for (uri in created) uri.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}\\.gzhdr")) }
                ?.let { File(directory, it).delete() }
        }
    }

    private fun enterBracket(editor: RegularDngEditor, photos: List<Uri>) {
        editor.chooseHdrBracket(photos)
        editor.waitText("Exposure stops for photo 2")
        compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 1"))
            .performScrollTo().performTextReplacement("0")
        compose.onNode(hasSetTextAction() and hasText("Exposure stops for photo 2"))
            .performScrollTo().performTextReplacement("-1")
    }

    private fun submit() {
        compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun assertSamples(source: RegularHdrSource, contested: Float) {
        assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), source.recipe.crop)
        val row = FloatArray(61 * 3)
        source.readLinearRow(26, row)
        assertEquals(contested, row[31 * 3], .00006f)
        assertEquals(contested * .85f, row[31 * 3 + 1], .00006f)
        assertEquals(contested * .70f, row[31 * 3 + 2], .00006f)
        source.readLinearRow(17, row)
        assertEquals(.30f, row[13 * 3], .00006f)
        assertEquals(.255f, row[13 * 3 + 1], .00006f)
        assertEquals(.21f, row[13 * 3 + 2], .00006f)
    }

    private fun bracket(short: Boolean): ByteArray {
        val dx = if (short) 3 else 0
        val dy = if (short) -2 else 0
        val exposure = if (short) .5f else 1f
        val bytes = ByteArrayOutputStream()
        PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, rgb ->
            for (x in 0 until 64) {
                val rx = x - dx
                val ry = y - dy
                val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                val scene = when {
                    rx in 30..33 && ry in 26..30 -> if (short) .44f else .40f
                    rx in 12..15 && ry in 18..21 -> .30f
                    else -> .14f + (hash and 127) * .004f
                }
                val red = scene * exposure
                rgb[x * 3] = red
                rgb[x * 3 + 1] = red * .85f
                rgb[x * 3 + 2] = red * .70f
            }
        }
        return bytes.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val PROJECT = "HDR motion protection"
    }
}
