package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularHdrRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun bracketPickerBuildsSceneLinearFloatAndReopensTheExactNamedWork() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var ownedNative: Uri? = null
        try {
            RegularDngWorkspace(target).use { workspace ->
                val referenceBytes = bracket(0.0, 0, 0)
                val shortBytes = bracket(-1.0, 3, -2)
                val reference = workspace.png("hdr-reference", referenceBytes)
                val short = workspace.png("hdr-short", shortBytes)
                val project = "Scene-linear bracket fixture"
                workspace.withEditor(compose) { editor ->
                    editor.chooseHdrBracket(listOf(reference, short))
                    fun stops(label: String, value: String) = compose.onNode(hasSetTextAction() and hasText(label))
                        .performScrollTo().performTextReplacement(value)
                    editor.waitText("Exposure stops for photo 2")
                    stops("Exposure stops for photo 1", "0")
                    stops("Exposure stops for photo 2", "-1")
                    compose.onNodeWithTag("regular-hdr-merge-submit").performScrollTo()
                        .assertIsEnabled().performClick()
                    editor.waitText("Scene-linear HDR · SDR preview")
                    val opened = editor.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT }
                    ownedNative = opened.uri
                    assertEquals(EditDocument(), opened.document)
                    assertEquals(target.packageName + ".hdrmerge", opened.uri.authority)
                    val decoded = requireNotNull(target.contentResolver.openInputStream(opened.uri)).use {
                        RegularHdrSource.open(it, opened.precision)
                    }
                    assertEquals(RegularHdrAlignment.Crop(0, 2, 61, 62), decoded.recipe.crop)
                    assertEquals(listOf(sha(shortBytes), sha(referenceBytes)),
                        decoded.recipe.inputs.map { it.identity.sha256 })
                    assertEquals(listOf(-1.0, 0.0), decoded.recipe.inputs.map { it.stops })
                    assertEquals(listOf(RegularHdrAlignment.Offset(3, -2), RegularHdrAlignment.Offset(0, 0)),
                        decoded.recipe.inputs.map { it.offset })
                    assertEquals(sha(referenceBytes), decoded.recipe.referenceSha256)
                    val row = FloatArray(61 * 3)
                    decoded.readLinearRow(26, row)
                    assertEquals(1.25f, row[31 * 3], .00015f)
                    editor.setExposure(-1f, "-1.00")
                    editor.saveProject(project)
                    editor.awaitRegular { it.savedRef != null && it.document.grade.exposure == -1f }
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
                workspace.withEditor(compose) { fresh ->
                    fresh.waitText("Options")
                    fresh.openProject(project)
                    val loaded = fresh.awaitRegular { it.precisionFormat == RegularPrecisionFormat.HDR_FLOAT &&
                        it.savedRef != null && it.document.grade.exposure == -1f }
                    assertEquals(ownedNative, loaded.uri)
                    assertEquals(61, loaded.precision?.width)
                    assertEquals(62, loaded.precision?.height)
                    assertArrayEquals(referenceBytes, workspace.read(reference))
                    assertArrayEquals(shortBytes, workspace.read(short))
                }
            }
        } finally {
            ownedNative?.lastPathSegment?.takeIf {
                it.matches(Regex("[0-9a-f-]{36}\\.gzhdr"))
            }?.let { name -> File(File(target.applicationContext.filesDir, "regular-hdr-v1"), name).delete() }
        }
    }

    private fun bracket(stops: Double, dx: Int, dy: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val exposure = 2.0.pow(stops).toFloat()
        PrecisionPng16.writeLinearSrgb(64, 64, bytes) { y, row ->
            for (x in 0 until 64) {
                val rx = x - dx
                val ry = y - dy
                val hash = (rx * 73 + ry * 197 + rx * ry * 23) xor (rx * 17 + ry * 31)
                val red = (if (rx in 30..33 && ry in 26..30) 1.25f else .14f + (hash and 127) * .004f) * exposure
                row[x * 3] = red
                row[x * 3 + 1] = red * .85f
                row[x * 3 + 2] = red * .70f
            }
        }
        return bytes.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
