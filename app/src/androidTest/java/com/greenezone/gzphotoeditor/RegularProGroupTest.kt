package com.greenezone.gzphotoeditor

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionRefinement
import com.greenezone.gzphotoeditor.editor.ProAuthoredSelectionStep
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCanvasSetup
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProEffectInstance
import com.greenezone.gzphotoeditor.editor.ProEffectOwner
import com.greenezone.gzphotoeditor.editor.ProEffectScope
import com.greenezone.gzphotoeditor.editor.ProEffectStack
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPixelEffect
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPrecisionBridge
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RegularProGroupTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun maskedEffectKeepsEditableProWorkWhenPrecisionBringIsUnavailable() {
        assertUnavailablePrecisionBring(refinedSelection = false)
    }

    @Test fun refinedEffectSelectionKeepsEditableProWorkWhenPrecisionBringIsUnavailable() {
        assertUnavailablePrecisionBring(refinedSelection = true)
    }

    private fun assertUnavailablePrecisionBring(refinedSelection: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val size = ProPixelSize(96, 64)
        val profile = RegularWorkingProfile.DISPLAY_P3
        val icc = PrecisionWorkingProfiles.bytes(profile.space)
        val name = "Typed group filter " + UUID.randomUUID().toString().take(8)

        fun tiff(red: Float): ByteArray = ByteArrayOutputStream().also { output ->
            PrecisionTiff16.writeLinearRgb(size.width, size.height, output, profile.space, icc, hasAlpha = true) { _, row ->
                for (x in 0 until size.width) {
                    val start = x * 4
                    row[start] = red
                    row[start + 1] = .3f
                    row[start + 2] = .5f
                    row[start + 3] = .75f
                }
            }
        }.toByteArray()

        fun layer(uri: Uri, label: String, bytes: ByteArray): ProLayer {
            val identity = RegularPrecisionSource.Identity(
                NativeWorkFiles.digest(bytes), bytes.size.toLong(), size.width, size.height
            )
            return ProImageGeometry.recordImport(
                ProLayer(uri.toString(), name = label, layerId = UUID.randomUUID().toString(),
                    precisionPng16 = ProPrecisionBridge.photoRef(identity, profile,
                        RegularProfileEdits(), RegularPrecisionFormat.TIFF16)),
                size
            )
        }

        fun tap(label: String) {
            val node = compose.onNodeWithText(label, substring = false)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }

        fun chooseWorkspace(label: String) {
            val picker = compose.onNode(hasContentDescription("Choose editing workspace", substring = false) and isEnabled())
            compose.waitUntil(15_000) { picker.isDisplayed() }
            picker.performTouchInput { click(center) }
            tap(label)
        }

        RegularDngWorkspace.providerBacked(context).use { fixture ->
            val lowerBytes = tiff(.12f)
            val upperBytes = tiff(.72f)
            val lowerUri = fixture.tiff("group-filter-lower", lowerBytes)
            val upperUri = fixture.tiff("group-filter-upper", upperBytes)
            val layers = listOf(layer(lowerUri, "Lower original", lowerBytes), layer(upperUri, "Upper original", upperBytes))
            val groupId = UUID.randomUUID().toString()
            val paintedMask = ProGroupMask(
                UUID.randomUUID().toString(), groupId, size,
                coverage = ProMaskCoverage(listOf(ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .12f, 0)))
            )
            val mask = if (refinedSelection) {
                paintedMask.copy(
                    placement = ProGroupMaskPlacement(x = .125, linked = true),
                    selection = ProCompoundSelection(
                        listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
                            ProSelectionShape.Rectangle(.25, .25, .75, .75))),
                        ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 4)
                    )
                )
            } else {
                paintedMask
            }
            val stack = ProEffectStack(
                ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId),
                listOf(ProEffectInstance(UUID.randomUUID().toString(), ProPixelEffect.INVERT,
                    maskId = mask.id, groupMask = mask))
            )
            val group = ProLayerNode.Group(groupId, "Filter group",
                layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) }, effectStack = stack)
            val canvas = ProDocument(layers = layers, background = ProBackground.TRANSPARENT,
                sourceAspectRatio = size.aspect, canvasSize = size, layerTree = ProLayerTree(listOf(group)))
            val seed = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
            val version = if (refinedSelection) 138 else 136
            assertEquals(version, JSONObject(ProStore.encode(seed)).getInt("version"))
            Closeable {
                ProStore.deletionTarget(fixture.storage, name)?.let { target ->
                    assertTrue(ProStore.deleteNamed(fixture.storage, target))
                }
            }.use {
                assertTrue(ProStore.save(fixture.storage, name, seed, seed))
                val saved = requireNotNull(ProStore.loadNamed(fixture.storage, name))
                fixture.withProviderEditor(compose, lowerUri, aliases = setOf(upperUri)) { editor ->
                    chooseWorkspace("Photo editing Pro")
                    editor.waitText("Photo Pro ▾")
                    compose.onNodeWithTag("workspace-options").assertIsEnabled().performTouchInput { click(center) }
                    tap("Open project…")
                    editor.waitText(name)
                    tap(name)
                    val before = editor.awaitPro { it.saveTarget.savedRef == saved.project }
                    assertEquals(seed, before.document)
                    chooseWorkspace("Photo editing")
                    editor.waitText("Bring to Regular is unavailable for layered 16-bit projects with group effects. You can keep editing in Pro.")
                    compose.onNodeWithText("Bring current work", substring = false).assertIsNotEnabled()
                    compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsEnabled().performTouchInput { click(center) }
                    editor.waitText("Photo Pro ▾")
                    val after = editor.awaitPro { it.saveTarget.savedRef == saved.project }
                    assertEquals(before.document, after.document)
                    assertEquals(before.ownerId, after.ownerId)
                    assertEquals(before.contentRevision, after.contentRevision)
                    assertEquals(before.history, after.history)
                    assertEquals(saved.content, requireNotNull(ProStore.loadNamed(fixture.storage, name)).content)
                    assertArrayEquals(lowerBytes, fixture.read(lowerUri))
                    assertArrayEquals(upperBytes, fixture.read(upperUri))
                }
            }
        }
    }
}
