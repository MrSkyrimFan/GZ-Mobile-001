package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.File
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCanonPackageProcessTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val root get() = File(context.cacheDir, "gz-regular-canon-package-process-editor")
    private val witness get() = File(context.filesDir, "regular-canon-package-process-fixture.json")
    private val exported get() = File(context.filesDir, "regular-canon-package-process-export.png")

    @Test fun seedCanonCameraProjectAfterRemovingTheSuppliedProviders() {
        check(InstrumentationRegistry.getArguments().getString("regularCanonPackageProcess") == "seed")
        assertFalse(root.exists())
        assertFalse(witness.exists())
        assertTrue(root.mkdir())
        val expected = cameraOriginal(instrumentation.context)
        val receiving = RegularDngWorkspace(context, root)
        lateinit var saved: NativeRegularState
        RegularDngWorkspace(context).use { source ->
            val original = source.cr2("external-process-original", expected)
            val archive = source.photoPackage("external-process-link-only")
            source.withEditor(compose) { editor ->
                editor.openCanonCr2(original)
                editor.awaitRegular { it.uri == original }
                editor.setExposure(.5f, "+0.50")
                editor.awaitRegular { it.document.grade.exposure == .5f }
                editor.sendPhotoPackage(archive, withOriginal = false)
                editor.waitText("Photo package saved")
                assertArrayEquals(expected, source.read(original))
            }
            source.removeOwned(original)
            val exact = receiving.cr2("external-process-matching", expected)
            receiving.withEditor(compose) { editor ->
                editor.openPhotoPackage(archive)
                editor.waitText("Original photo needed")
                editor.choosePackageOriginal(exact)
                editor.waitText("Photo package opened")
                val mounted = editor.awaitRegular {
                    it.precisionFormat == RegularPrecisionFormat.CANON_350D_CR2 && it.document.grade.exposure == .5f
                }
                assertNotEquals(exact, mounted.uri)
                assertArrayEquals(expected, receiving.read(mounted.uri))
                receiving.removeOwned(exact)
                source.removeOwned(archive)
                editor.saveProject(NAME)
                saved = editor.awaitRegular { it.savedRef?.name == NAME }
                assertEquals(mounted.ownerId, saved.ownerId)
                assertEquals(mounted.history, saved.history)
            }
        }
        val evidence = JSONObject().put("pid", Process.myPid()).put("privateOriginal", saved.uri.toString())
            .put("ownerId", saved.ownerId).put("sha256", sha(expected))
        FileOutputStream(witness).use { file ->
            file.write(evidence.toString().toByteArray(Charsets.UTF_8))
            file.fd.sync()
        }
        Log.i(TAG, "seed pid=${Process.myPid()} owner=${saved.ownerId} sha=${sha(expected)}")
    }

    @Test fun freshProcessRestoresPrivateCanonCr2AndExportsNativeSamples() {
        check(InstrumentationRegistry.getArguments().getString("regularCanonPackageProcess") == "reopen")
        val evidence = JSONObject(witness.readText())
        assertNotEquals(evidence.getInt("pid"), Process.myPid())
        assertTrue(root.isDirectory)
        val expected = cameraOriginal(instrumentation.context)
        val expectedUri = Uri.parse(evidence.getString("privateOriginal"))
        val expectedOwner = evidence.getString("ownerId")
        assertEquals(evidence.getString("sha256"), sha(expected))
        try {
            RegularDngWorkspace(context, root).use { workspace ->
                val destination = workspace.png("external-process-native-export", byteArrayOf(9, 14, 32))
                workspace.withEditor(compose) { editor ->
                    editor.exposureValue("+0.50")
                    val current = editor.awaitRegular { it.ownerId == expectedOwner && it.savedRef?.name == NAME }
                    assertEquals(expectedUri, current.uri)
                    assertTrue(current.history.undo.isNotEmpty())
                    assertArrayEquals(expected, workspace.read(current.uri))
                    editor.undo()
                    editor.exposureValue("+0.00")
                    editor.redo()
                    editor.exposureValue("+0.50")
                    editor.openProject(NAME)
                    val named = editor.awaitRegular {
                        it.ownerId != current.ownerId && it.savedRef?.name == NAME && it.document == current.document
                    }
                    assertEquals(current.history, named.history)
                    assertEquals(current.reset, named.reset)
                    assertEquals(expectedUri, named.uri)
                    assertEquals(current.precision, named.precision)
                    editor.sendExport(destination) {}
                    compose.waitUntil(75_000) {
                        compose.onAllNodesWithText("Saved 3456 × 2304 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    assertArrayEquals(expected, workspace.read(named.uri))
                    val digest = MessageDigest.getInstance("SHA-256")
                    FileOutputStream(exported).use { writer ->
                        val stream = requireNotNull(context.contentResolver.openInputStream(destination))
                        DigestInputStream(stream, digest).use { it.copyTo(writer) }
                        writer.fd.sync()
                    }
                    Log.i(TAG, "reopen pid=${Process.myPid()} owner=${named.ownerId} sourceSha=${sha(expected)} " +
                        "pngSha=${digest.digest().toHexString()}")
                }
            }
        } finally {
            val segments = expectedUri.pathSegments
            check(expectedUri.authority == context.packageName + ".nativework" && segments.size == 3 &&
                segments.first() == "regular-package-sources" && segments.last() == "original.photo")
            val id = java.util.UUID.fromString(segments[1]).toString()
            check(id == segments[1])
            val directory = File(context.filesDir, "regular-package-sources-v1/$id")
            check(requireNotNull(directory.listFiles()).all { it.name in setOf("original.photo", "original.sha256") })
            assertTrue(File(directory, "original.photo").delete())
            assertTrue(File(directory, "original.sha256").delete())
            assertTrue(directory.delete())
        }
    }

    private fun cameraOriginal(resources: Context): ByteArray =
        resources.assets.open("raw_samples/canon_350d_raw_pixls_758.cr2").use { it.readBytes() }.also { bytes ->
            assertEquals(10_586_467, bytes.size)
            assertEquals("8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38", sha(bytes))
        }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val NAME = "Cold linked Canon RAW"
        private const val TAG = "GzRegularCanonPackageProcess"
    }
}
