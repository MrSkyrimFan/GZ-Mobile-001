package com.greenezone.gzphotoeditor

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularPhotoPackageProcessTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val root get() = File(context.cacheDir, "gz-regular-package-process-editor")
    private val witness get() = File(context.filesDir, "regular-package-process-fixture.json")
    private val exported get() = File(context.filesDir, "regular-package-process-export.png")

    @Test fun seedLinkedCameraWorkWithOnlyItsPrivateOriginalRemaining() {
        check(InstrumentationRegistry.getArguments().getString("regularPhotoPackageProcess") == "seed")
        assertFalse(root.exists())
        assertFalse(witness.exists())
        assertTrue(root.mkdir())
        val expected = RegularDngTestBytes.supported()
        val receiving = RegularDngWorkspace(context, root)
        lateinit var saved: NativeRegularState
        RegularDngWorkspace(context).use { source ->
            val original = source.sensor("external-process-original", expected)
            val archive = source.photoPackage("external-process-link-only")
            source.withEditor(compose) { editor ->
                editor.openDng(original)
                editor.awaitRegular { it.uri == original }
                editor.setExposure(-1f, "-1.00")
                editor.awaitRegular { it.document.grade.exposure == -1f }
                editor.sendPhotoPackage(archive, withOriginal = false)
                editor.waitText("Photo package saved")
                assertArrayEquals(expected, source.read(original))
            }
            source.removeOwned(original)
            val exact = receiving.sensor("external-process-matching", expected)
            receiving.withEditor(compose) { editor ->
                editor.openPhotoPackage(archive)
                editor.waitText("Original photo needed")
                editor.choosePackageOriginal(exact)
                editor.waitText("Photo package opened")
                val mounted = editor.awaitRegular {
                    it.precisionFormat == RegularPrecisionFormat.DNG && it.document.grade.exposure == -1f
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

    @Test fun freshProcessRestoresNamedAndCurrentDngAndExportsExactNativeSamples() {
        check(InstrumentationRegistry.getArguments().getString("regularPhotoPackageProcess") == "reopen")
        val evidence = JSONObject(witness.readText())
        assertNotEquals(evidence.getInt("pid"), Process.myPid())
        assertTrue(root.isDirectory)
        val expected = RegularDngTestBytes.supported()
        val expectedUri = Uri.parse(evidence.getString("privateOriginal"))
        val expectedOwner = evidence.getString("ownerId")
        assertEquals(evidence.getString("sha256"), sha(expected))
        try {
            RegularDngWorkspace(context, root).use { workspace ->
                val destination = workspace.png("external-process-native-export", byteArrayOf(9, 14, 32))
                workspace.withEditor(compose) { editor ->
                    editor.exposureValue("-1.00")
                    val current = editor.awaitRegular { it.ownerId == expectedOwner && it.savedRef?.name == NAME }
                    assertEquals(expectedUri, current.uri)
                    assertTrue(current.history.undo.isNotEmpty())
                    assertArrayEquals(expected, workspace.read(current.uri))
                    editor.undo()
                    editor.exposureValue("+0.00")
                    editor.redo()
                    editor.exposureValue("-1.00")
                    editor.openProject(NAME)
                    val named = editor.awaitRegular { it.savedRef?.name == NAME && it.document == current.document }
                    assertEquals(expectedUri, named.uri)
                    assertEquals(current.precision, named.precision)
                    editor.sendExport(destination) {}
                    editor.waitText("Saved 3 × 4 · 16-bit PNG", substring = true)
                    val png = workspace.read(destination)
                    RegularDngTestBytes.assertNativePngAtMinusOneEv(png)
                    assertArrayEquals(expected, workspace.read(named.uri))
                    exported.writeBytes(png)
                    Log.i(TAG, "reopen pid=${Process.myPid()} owner=${named.ownerId} sourceSha=${sha(expected)} pngSha=${sha(png)}")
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

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val NAME = "Cold linked camera work"
        private const val TAG = "GzRegularPhotoPackageProcess"
    }
}
