package com.greenezone.gzphotoeditor

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularAssignedSourceRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun assignsUntaggedPng16AfterCancelAndExportsItsExactProfileAfterNamedReopen() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        val tagged = independentlyPackedDisplayP3Png16(profile)
        val untagged = untaggedPng16(samples)
        val proof = RegularPrecisionSource.Identity(
            sha256(untagged), untagged.size.toLong(), 3, 2,
            assignedSourceProfile = RegularWorkingProfile.DISPLAY_P3
        )
        val sentinel = byteArrayOf(29, 67, 113)
        val neutral = EditDocument()
        val outgoingEdit = EditDocument(grade = Grade(exposure = -1f))
        RegularDngWorkspace(target).use { fixture ->
            val outgoing = fixture.png("assignment-outgoing", tagged)
            val source = fixture.png("assignment-untagged", untagged)
            val output = fixture.pngInDownloads("assignment-p3-output", sentinel)
            val journal = PendingExportJournal(fixture.storage.filesDir)
            lateinit var saved: NativeRegularState

            withPicker(fixture) { editor, picker ->
                editor.openPrecisionPng(outgoing, scrollToCommand = true)
                val opened = editor.awaitRegular { it.uri == outgoing && it.precision != null && it.document == neutral }
                editor.setExposure(-1f, "-1.00")
                val edited = editor.awaitRegular { it.ownerId == opened.ownerId && it.document == outgoingEdit }

                openAssignment(editor, picker, source)
                assertEquals(edited, editor.awaitRegular { it.ownerId == edited.ownerId })
                dialogAction("Cancel")
                editor.exposureValue("-1.00")
                assertEquals(edited, editor.awaitRegular { it.ownerId == edited.ownerId })
                assertArrayEquals(tagged, fixture.read(outgoing))
                assertArrayEquals(untagged, fixture.read(source))

                openAssignment(editor, picker, source)
                dialogAction("Display P3")
                val assigned = editor.awaitRegular { it.ownerId != edited.ownerId && it.uri == source && it.precision == proof }
                assertEquals(RegularPrecisionFormat.PNG16, assigned.precisionFormat)
                assertEquals(neutral, assigned.document)
                assertEquals(neutral, assigned.entry)
                assertTrue(assigned.history.undo.isEmpty())
                assertAssignedProfile()
                editor.saveProject(Project, scrollToCommand = true)
                val record = requireNotNull(ProjectStore.loadNamed(fixture.storage, Project))
                assertEquals(source, record.content.image)
                assertEquals(neutral, record.content.document)
                assertNotNull(record.content.linkedWork)
                saved = editor.awaitRegular {
                    it.ownerId == assigned.ownerId && it.savedRef == record.project && it.precision == proof
                }
                editor.assertLaunchCounts(dng = 0, ordinary = 3, destination = 0)
            }

            fixture.withEditor(compose) { editor ->
                editor.awaitRecreatedPrecisionPhoto()
                editor.awaitRegular { it.ownerId == saved.ownerId && it.precision == proof && it.savedRef == saved.savedRef }
                editor.openProject(Project, restoredPhoto = true)
                val reopened = editor.awaitRegular {
                    it.ownerId != saved.ownerId && it.uri == source && it.savedRef == saved.savedRef &&
                        it.precision == proof && it.document == neutral
                }
                assertAssignedProfile()

                editor.openMountedPhotoOption("Export Display P3 16-bit PNG…")
                editor.deliverPngExport(output) {
                    assertArrayEquals(sentinel, fixture.read(output))
                    val record = requireNotNull(journal.read(ExportWorkspace.PHOTO))
                    val request = requireNotNull(PhotoExportRequest.decode(record))
                    assertEquals(reopened.ownerId, record.nativeOwnerId)
                    assertEquals(source, request.source)
                    assertEquals(proof, request.precision)
                    assertEquals(RegularPrecisionFormat.PNG16, request.precisionFormat)
                    assertEquals(neutral, request.edits)
                    assertTrue(request.displayP3Png)
                    assertEquals(record.recipe, request.encode())
                }
                compose.waitUntil(30_000) {
                    journal.read(ExportWorkspace.PHOTO) == null && fixture.read(output).size > sentinel.size
                }
                val decoded = independentlyReadProfilePng16(fixture.read(output), profile)
                assertEquals(samples.size, decoded.size)
                for (i in samples.indices) {
                    if (i % 4 == 3) assertEquals("Straight alpha sample $i", samples[i], decoded[i])
                    else assertEquals("Unsigned RGB sample $i", samples[i].toDouble(), decoded[i].toDouble(), 1.0)
                }
                assertEquals(reopened, editor.awaitRegular { it.ownerId == reopened.ownerId })
                assertEquals(saved.savedRef, ProjectStore.loadNamed(fixture.storage, Project)?.project)
            }
            assertArrayEquals(tagged, fixture.read(outgoing))
            assertArrayEquals(untagged, fixture.read(source))
        }
    }

    private fun openAssignment(editor: RegularDngEditor, picker: RegularDngPickers, source: Uri) {
        editor.openMountedPhotoOption("Open 16-bit PNG…")
        editor.waitText("Unsaved changes")
        dialogAction("Discard")
        compose.waitUntil(15_000) { picker.inputReady }
        compose.runOnIdle { picker.deliverInput(source, RegularFixtureInput.ORDINARY) }
        editor.waitText("Assign source profile")
        compose.onNodeWithText("Assign source profile", substring = false).assertIsDisplayed()
    }

    private fun dialogAction(label: String) {
        val action = compose.onNode(hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(isDialog()))
        compose.waitUntil(15_000) { action.isDisplayed() }
        action.assertIsEnabled().performTouchInput { click(center) }
    }

    private fun assertAssignedProfile() {
        val tools = compose.onNodeWithTag("regular-develop-tools")
        compose.waitUntil(15_000) { tools.isDisplayed() }
        val profile = hasText("Color profile", substring = false)
        tools.performScrollToNode(profile)
        val action = compose.onNode(profile and isEnabled())
        compose.waitUntil(15_000) { action.isDisplayed() }
        action.performTouchInput { click(center) }
        val state = compose.onNode(hasTestTag("regular-working-profile-state") and hasText(ProfileSummary, substring = false))
        compose.waitUntil(15_000) { state.isDisplayed() }
        state.assertIsDisplayed()
    }

    private fun withPicker(
        fixture: RegularDngWorkspace,
        test: (RegularDngEditor, RegularDngPickers) -> Unit
    ) {
        val picker = RegularDngPickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val context = object : ContextWrapper(activity) {
                    override fun getFilesDir() = fixture.storage.filesDir
                    override fun getCacheDir() = fixture.storage.cacheDir
                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                        fixture.storage.getSharedPreferences(name, mode)
                }
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides picker) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            PhotoEditorScreen(recoverStandaloneRegular = true)
                        }
                    }
                }
            }
            test(RegularDngEditor(compose, picker, fixture.store), picker)
        }
    }

    private fun untaggedPng16(samples: IntArray): ByteArray {
        val rows = ByteBuffer.allocate(2 * (1 + 3 * 8))
        repeat(2) { y ->
            rows.put(0)
            for (index in y * 12 until (y + 1) * 12) rows.putShort(samples[index].toShort())
        }
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(rows.array()) }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { png ->
            fun chunk(type: String, bytes: ByteArray) {
                val name = type.encodeToByteArray()
                png.writeInt(bytes.size)
                png.write(name)
                png.write(bytes)
                val crc = CRC32().apply {
                    update(name)
                    update(bytes)
                }
                png.writeInt(crc.value.toInt())
            }
            png.writeLong(0x89504E470D0A1A0AUL.toLong())
            chunk("IHDR", ByteBuffer.allocate(13).putInt(3).putInt(2).put(16).put(6).put(0).put(0).put(0).array())
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", ByteArray(0))
        }
        return output.toByteArray()
    }

    private companion object {
        const val Project = "Assigned untagged PNG16"
        const val ProfileSummary = "Source · Untagged · Assigned Display P3   Interpreted · Display P3   Working · Automatic"

        val samples = intArrayOf(
            61_101, 8_077, 20_003, 11_111, 3_801, 47_321, 9_101, 65_535, 32_000, 32_001, 32_004, 54_321,
            10_433, 50_211, 42_629, 0, 46_731, 31_991, 1_023, 32_768, 53_207, 29_991, 47_331, 19_919
        )

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
